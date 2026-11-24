# 合并转发卡片：能不能自定义里面的消息？

**能，但只能自定义「引用哪几条消息」，不能自定义「消息内容」——内容由服务端按 msg_id 重新下发。**

下面是证据链。

---

## 一、结论先行

| 你想做的 | 能不能 | 原因 |
|---|---|---|
| 自己挑选要打包哪几条消息 | ✅ 能 | 卡片里存的是 `msg_ids` 数组，你选什么就是什么 |
| 改卡片的标题 | ✅ 能 | `title` 是本地填的客户端字符串，不在服务端校验范围 |
| 改预览那三行文字 | ✅ 能（仅影响预览） | `list_content` 只用于折叠态预览 |
| 伪造某条消息的内容 | ❌ 做不到 | 卡片不存内容，只存 id；点开由服务端重取 |
| 塞入别人的消息 id | ⚠️ 有前置条件 | 服务端会校验会话权限和 index 范围 |
| 自己编 `inline_content` | ❌ 无效 | 发送侧根本不填这个字段，填了也被覆盖/忽略 |

---

## 二、关键证据：`inline_content` 在发送时是空的

这是整个问题的核心，我把三条证据列出来。

### 证据 1：`ShareMergeContent` 的构造器不初始化它

`smali21/.../chat/model/ShareMergeContent.smali` 的 `<init>`：

```java
public ShareMergeContent() {
    super();                                  // BaseContent
    this.msgids    = Collections.emptyList();  // ← 只初始化了这三个
    this.title     = "";
    this.coverItem = Collections.emptyList();
    return;                                    // inlineContent / sKey / uploadKeyList 都没碰
}
```

`inlineContent`、`sKey`、`uploadKeyList` 在构造后都是 `null`。

### 证据 2：类里没有 `inlineContent` 的 setter

`ShareMergeContent` 的全部 setter（`LJJL` / `LJJLIIIIJ` / `LJJLIIIJ` / `LJJLIIIJILLIZJL` / `LJJLIIIJJI`）：
```java
LJJL(List)       → this.coverItem        = list;    // list_content
LJJLIIIIJ(0QLQ)  → this.groupShareInfo   = obj;     // group_share_info
LJJLIIIJ(List)   → this.msgids           = list;    // msg_ids  ★
LJJLIIIJILLIZJL()→ this.newMrShareVersion= 2;
LJJLIIIJJI(long) → this.originConvId     = id;
setTitle(String) → this.title            = s;
```

**没有一个是写给 `inlineContent` 的。**

### 证据 3：`sKey` 全工程只有 getter，零写入

```bash
grep -rn "iput-object.*sKey"  →  无结果（除了 bduploader 里一个同名但无关的字段）
```

`ShareMergeContent.sKey` 只有 `:645` 那一处 `iget-object`（读），没有任何写入点。

**这说明 `sKey` 和 `inlineContent` 一样，是「服务端下发 → gson 反序列化」的字段，
客户端发送时不会填。**

### 证据 4：真正构造卡片的地方，只填元数据

`smali21/X/0m77.smali` 是发送入口（`new-instance ShareMergeContent` 唯一出现的位置）。
它的循环体（`~line 631-800`）：

```java
for (Message m : selectedMessages) {
    long   id      = m.getMsgId();
    int    type    = m.getMsgType();
    BaseContent c  = ContentParser.parse(m);      // 只为拿 awe_type
    int    aweType = (c != null) ? c.LJJ() : 0;
    boolean flag   = checkSomething(m);
    long   sender  = m.getSender();
    String secUid  = m.getSecSender();
    long   createAt= m.getCreatedAt();
    boolean inRange= /* 比较 ref_msg_index_in_conv_v1 和 conv.minIndex */;

    msgIds.add(new LX/0md3(id, type, aweType, flag, sender, secUid, createAt, inRange));
    //                                 ↑ 只塞元数据，没有 content
}
content.LJJLIIIJJI(firstMsg.getConversationShortId());   // origin_conv_id
content.setTitle(getString(0x7f11523e));                 // "群聊的聊天记录"
content.LJJLIIIJ(msgIds);                                // ★ 只设置了 msg_ids
```

**整个构造过程从未碰 `inline_content`。**

---

## 三、那 `list_content` 呢？它也被填了

虽然 `inlineContent` 不填，但 `coverItem`（`list_content`）是**会填的**——
它给折叠预览用，只取前 N 条。

同一文件后面：
```java
List preview = CollectionsKt.take(selectedMessages, N);   // take 前 N 条
List<LX/0m78> cover = new ArrayList<>();
for (Message m : preview) {
    cover.add(new LX/0m78(
        contentText,      // text
        String.valueOf(m.getMsgId()),   // msgid
        nickName          // nick_name
    ));
}
```

`LX/0m78` 三个字段：`text` / `msgid` / `nick_name`（`smali21/X/0m78.smali` 实测）。

**所以：**
- 折叠预览（那三行「A: xxx / B: yyy」）可以自定义
- 点开之后的完整内容，客户端说了不算

---

## 四、`msg_ids` 里的元数据是干嘛的

`LX/0md3` 八个字段（`smali21/X/0md3.smali` 实测）：

```json
{
  "msg_id":            111,        // 服务端定位用，最关键
  "msg_type":          12,         // 冗余，方便预览渲染
  "awe_type":          0,          // 冗余，决定卡片样式
  "show_flag":         0,          // 范围校验标志位
  "uid":               123,        // 发送者
  "sec_uid":           "...",      // 发送者
  "create_time":       1700000000, // 排序/显示
  "ref_msg_invisible": 0           // 合并转发时该条引用是否隐藏
}
```

**只有 `msg_id` 是服务端认的。** 其余都是给客户端本地渲染预览用的冗余信息。

那个 `show_flag`（代码里 `v31`，0/1）来自这段判断：
```java
if (refMsgIndexInConvV1 != null && conv.minIndex != null
    && refMsgIndexInConvV1 != DEFAULT
    && refMsgIndexInConvV1 <= conv.minIndex) {
    flag = 1;
}
```
即「这条消息的引用索引早于会话最小索引」时置 1 —— 本质是**引用可能查不到了**的标记。

---

## 五、服务端点开卡片时怎么校验（`merge_msg_card/get/`）

你发出去的卡片里只有 id，对方点开时调：

```
POST /aweme/v1/im_communication/merge_msg_card/get/
{ "card_msg_id": ..., "conv_id": ..., "origin_convid": ..., "msg_ids": [...], "has_data": false }
```

返回 `{"info": [完整消息...], "use_hist": bool}`。

**这里是服务端按 `msg_ids` 重新查库**，不是读你发过去的 `inline_content`。
所以：

- 你就算在发送时硬塞一个 `inline_content`，对方看到的还是服务端查出来的真实内容
- 塞别人的 msg_id：服务端会校验你有没有 `origin_convid` 的访问权，没权就返回空/报错
- 塞不存在的 id：`info` 里对应位置缺失，客户端显示「消息不存在」

`use_hist: true` 表示这次走的是历史缓存（消息太老，可能内容不全）。

---

## 六、实际能自定义到什么程度

### 能做

1. **任选消息组合**——只要你有权限读那几条
2. **改标题**——`title` 是本地字符串，客户端不校验。想改成「2024年度总结」也行
3. **改预览文字**——`list_content[].text` 是本地拼的，可以随便写
4. **控制引用是否显示**——`ref_msg_invisible_in_mr_content_share` 置 1 就隐藏
5. **跨会话打包**——`origin_conv_id` 只填一个，但 `msg_ids` 里的消息理论上可以来自多处
   （服务端是否放行取决于 `access_chain` 校验）

### 做不到

1. **改消息内容本身**——卡片是「索引」，不是「副本」
2. **凭空造一条不存在的消息**——服务端查不到就是查不到
3. **越过权限读别人私聊**——`access_chain` 就是为了这个

### 边界情况

如果你**真的是在客户端内部**（有 Frida / 改包能力），能做的事会多一层：

- Hook `0m77` 里 `content.LJJLIIIJ(msgIds)` 之前，**替换 msgIds 列表** → 发送任意你有权限读的消息组合
- Hook `ShareMergeContent.setTitle` → 任意标题
- 但**不能**绕过服务端的内容校验——因为内容根本不经过你的手

---

## 七、想「真正自定义内容」怎么办

合并转发这条路走不通。替代方案：

### 方案 A：用 `MESSAGE_TYPE_CUSTOM`（10012）自己造卡片

不用 `ShareMergeContent`，自己定义 JSON 结构，`msg_type=10012`：
```json
{
  "aweType": 9999,
  "title": "我想要的样子",
  "items": [{"text": "完全自定义的内容", "nick": "张三"}],
  ...
}
```
但对方客户端不认识 `aweType=9999`，会降级成「暂不支持查看该消息」。
**只有你和对方都装了能解析这个 aweType 的客户端才有效。**

### 方案 B：用普通文本 + 引用

发一条 `msg_type=12` 的文本，content 里放排版好的多行文本，
再挂 `ref_msg_info` 指向某条消息。视觉上接近「引用」，但没有折叠展开。

### 方案 C：图文卡片（`aweType=26` 那类）

之前 README 里提过 `is_card: true` + `link_url` 的卡片，那个 aweType 是客户端认识的，
可以自定义标题和跳转链接，但内容形态是「一张卡片 + 一个链接」，不是列表。

---

## 八、一句话总结

> `ShareMergeContent` 是个**索引容器**，不是内容容器。
> 你能决定「引用哪几条」，服务端决定「那几条是什么」。

想验证的话，把 `probe_quote.py` 的 `cardsend` 跑一次，
在 `ShareMergeContent` 里故意塞一个假的 `inline_content`，
然后让对方点开——看到的仍是真实消息。

---

## 数据来源

| 结论 | 文件:行 |
|---|---|
| 构造器不初始化 inlineContent | `smali21/.../ShareMergeContent.smali:~100-120` |
| 无 inlineContent setter | 同上 `:763-840`（全部 setter） |
| `sKey` 零写入 | 同上 `:645`（仅 iget）+ 全工程 grep |
| 卡片构造循环只填元数据 | `smali21/X/0m77.smali:631-800` |
| `LJJLIIIJ` = setMsgIds | `ShareMergeContent.smali:797` |
| `LX/0md3` 八字段 | `smali21/X/0md3.smali` |
| `LX/0m78` 三字段 | `smali21/X/0m78.smali` |
| show_flag 的判定逻辑 | `0m77.smali:786-810` |
| get 接口服务端重查 | `ChatRoomApi.smali:2341` + README3 第三章 |
