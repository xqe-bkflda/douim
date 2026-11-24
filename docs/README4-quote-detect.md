# 抖音 IM：怎么判断一条消息是「引用了别的消息」

上一轮给了引用结构长什么样，但没说**从哪看它存在**。这篇补上判定链路。

一句话：**看 `MessageBody.reference_info`（字段 18）在不在，且里面 `referenced_message_id > 0`。**

---

## 一、服务端下发：`MessageBody.reference_info`

服务端推来的每条消息是 `com/bytedance/im/core/proto/MessageBody`，
编码器 `X/1WJG.smali` 实测字段号：

```protobuf
message MessageBody {
  string conversation_id       = 1;
  int32  conversation_type     = 2;
  int64  server_message_id     = 3;
  int64  index_in_conversation = 4;
  int64  conversation_short_id = 5;
  int32  message_type          = 6;
  int64  sender                = 7;
  string content               = 8;
  map<string,string> ext       = 9;
  int64  create_time           = 10;
  int64  version               = 11;
  int32  status                = 12;
  int64  order_in_conversation = 13;
  string sec_sender            = 14;
  repeated PropertyItem property_list = 15;
  UserProfile user_profile     = 16;
  int64  index_in_conversation_v2 = 17;
  ReferenceInfo reference_info = 18;   // ★★ 引用就在这里
  int64  index_in_conversation_v1 = 19;
  int64  sub_conversation_short_id = 20;
  int64  cmd_message_index     = 21;
}
```

**判定方法（最直接）：**

```python
# 收到一条 MessageBody 的原始 protobuf，解析后：
if 18 in fields:                      # reference_info 存在
    ref = parse_reference_info(fields[18][0])
    if ref.get(1, 0) > 0:             # referenced_message_id > 0
        # 这条消息是「引用消息」，被引用的是 ref[1]
```

**没有 field 18，或者 field 18 里 field 1 是 0 或负数 → 不是引用。**

---

## 二、客户端 SDK 层：`Message.setRefMsg`

`smali47/com/bytedance/im/core/model/Message.smali:7944` 的 `setRefMsg(ReferenceInfo)`，
这是客户端把 proto 转成内部模型的入口，判定逻辑很明确：

```java
public void setRefMsg(ReferenceInfo ref) {
    if (ref != null && ref.referenced_message_id > 0) {
        this.referenceInfo = ref.newBuilder().build();
        // 同时往 localExt 塞一个便于查询的标记
        this.localExt.put("s:sdk_ref_msg_id", String.valueOf(ref.referenced_message_id));
        return;
    }
    // 否则清空 —— 这里是重点
    this.referenceInfo = null;
    this.localExt.remove("s:sdk_ref_msg_id");
}
```

**两个条件都得满足：**
1. `ReferenceInfo` 对象非 null
2. `referenced_message_id > 0`

只满足第 1 条也不行。所以有些消息 `reference_info` 字段存在但里面是空的，
客户端会当成「没有引用」处理。

### 读回判定

```java
Message msg = ...;
ReferenceInfo ref = msg.getReferenceInfo();    // Message.smali:6524
boolean isQuote = ref != null && ref.getReferenced_message_id() > 0;
```

或者查本地标记（DB 里能直接 SQL 查）：
```sql
-- 查所有引用消息
SELECT * FROM <msg_table> WHERE ext LIKE '%"s:sdk_ref_msg_id"%';
```
`X/1WFb.smali:31238` 里就有这个 `LIKE '%"s:sdk_ref_msg_id"%'` 的查询拼装，
说明客户端自己也是这么批量捞引用消息的。

### 专注一个易错点

`referenceInfo` 这个字段是 `Message` 的实例字段（`Message.smali:194`），
**不是** `content` 里 JSON 的一部分。想从消息 JSON 里找引用会找不到——
必须看 proto 层的 field 18。

---

## 三、UI 上报层：怎么确认渲染成引用样式

`smali32/X/14uk.smali` 是引用消息的埋点构造器，里面能看到渲染分支的真实判断：

```java
ReferenceInfo r = msg.getReferenceInfo();
String quoteId = (r != null && r.referenced_message_id != null)
                 ? r.referenced_message_id.toString() : "";

String quoteType = (r != null && r.ref_message_type != null)
                   ? r.ref_message_type.toString() : "";
```

上报字段名就是 `quote_message_id` / `quote_message_type`，
空字符串表示「不是引用」。这是最直白的业务层判据。

同一个文件里还有个 `instanceof RefContent` 的分支，上报 `reply_message_id`。
见下面第五节，那是另一种东西。

---

## 四、批量判断：不要一条条拉

如果你手上有一批消息要筛出「哪些是引用」，**别对每条都发 cmd 211**。三条路：

### 4.1 拉消息时直接看 field 18（最优）

`v1/message/get_by_user`、`messages_in_conversation_body`、`get_message_by_index_v2_range`
返回的都是 `MessageBody`，每条都自带 `reference_info`。
**一次拉取，本地过滤，零额外请求。**

### 4.2 查本地库（离线/历史）

```sql
SELECT server_message_id, ext
FROM <msg_table>
WHERE ext LIKE '%"s:sdk_ref_msg_id"%';
```

### 4.3 已知是引用，再按需拉被引用消息

确定 `referenced_message_id` 之后，才走 cmd 211 去拉那一条的内容：
```
cmd 211 → v1/message/get_message_by_server_id
GetMessageByIdRequestBody{ 5: server_message_id }
```
多条引用同一个 id 时，本地做个 id→消息 的 map 缓存，别重复拉。

---

## 五、别搞混：两种「引用」

抖音里有两套东西都叫「引用」，判定方式完全不同：

| | `ReferenceInfo` | `RefContent` |
|---|---|---|
| 在哪 | `MessageBody.reference_info`（proto field 18） | `content` JSON 里的 `ref_message_id` |
| 是什么 | **消息级引用**——这条消息回复了另一条 | **内容级引用**——内容本身引用了别的东西（评论、视频） |
| 字段 | `referenced_message_id`(1) 等 10 个 | `ref_message_id`, `ref_uid`, `comment_id`, `itemId`, `media_id`, `cover_url` |
| 类 | `com/bytedance/im/core/proto/ReferenceInfo` | `com/ss/android/ugc/aweme/im/sdk/chat/model/RefContent` |
| 判定 | `getReferenceInfo() != null && id > 0` | `content instanceof RefContent` |
| 埋点 | `quote_message_id` / `quote_message_type` | `reply_message_id` |

`RefContent.refMegId` 的 gson 键是 `ref_message_id`（注意类里字段名叫 `refMegId`，是拼写遗留，
但 JSON 键是 `ref_message_id`）。

**如果你要的是「回复/引用某条消息」，看 `ReferenceInfo`。
如果是「这条卡片里嵌了条评论/视频」，看 `RefContent`。**

---

## 六、还有一种：合并转发里的引用隐藏开关

`ReferenceInfo.ref_msg_invisible_in_mr_content_share`（field 10，int32）：

```
0 / 不设置  → 合并转发时，这条消息的引用照常显示
1           → 合并转发时，隐藏这条消息的引用
```

打包合并转发前要按这个字段过滤 `inline_content`，否则对方点开卡片会看到
本来不该露出来的引用上下文。

---

## 七、状态判定（引用是否还有效）

拿到 `referenced_message_id` 后，被引用的那条可能已经被删/撤回。
`ReferenceInfo.referenced_message_status`（field 4）：

```
0 AVAILABLE   正常，可以正常显示
1 NOT_EXIST   服务端没有这条了
2 INVISIBLE   不可见（对方设了权限/拉黑等）
3 RECALLED    已撤回，客户端显示「消息已撤回」
4 DELETED     已删除
```

客户端逻辑（`X/1WHb.smali:380` 附近）：status 是 `INVISIBLE` / `DELETED` / `NOT_EXIST`
时走降级分支，把 `ext` 里的 `merge_msg_card_model` 换成 `"{}"` 清掉缓存。

**实战建议**：本地渲染前先核 status，
`0` 才去拉内容；非 0 直接显示占位文案，省一次 cmd 211 请求。

---

## 八、最小可跑判定代码

```python
def is_quote(message_body_bytes: bytes):
    """返回 (是否引用, 被引用消息id, 引用状态)"""
    f = pb_parse(message_body_bytes)
    if 18 not in f:
        return False, 0, None
    ref = pb_parse(f[18][0])
    rid = ref.get(1, [0])[0]          # referenced_message_id
    status = ref.get(4, [0])[0]       # referenced_message_status
    if rid is None or rid <= 0:
        return False, 0, None         # 字段在但值为 0 → 不算引用
    return True, rid, status


# 用法
for m in messages:
    ok, rid, st = is_quote(m.raw)
    if ok:
        print(f"msg {m.id} 引用了 {rid}，状态 {st}")
        if st == 0:
            fetch_by_server_id(conv_short, conv_type, rid)   # cmd 211
```

---

## 数据来源

| 结论 | 文件:行 |
|---|---|
| `MessageBody.reference_info` = field 18 | `smali47/X/1WJG.smali`（编码器） |
| `setRefMsg` 的 `>0` 判定 | `smali47/com/bytedance/im/core/model/Message.smali:7944` |
| `getReferenceInfo()` | 同上 `:6524` |
| `referenceInfo` 实例字段 | 同上 `:194` |
| `s:sdk_ref_msg_id` 本地标记 | 同上 `:7949`（写）/ `:6461`（读） |
| DB 里 LIKE 查引用 | `smali47/X/1WFb.smali:31238` |
| UI 埋点判定 | `smali32/X/14uk.smali:107-190` |
| `RefContent` 结构 | `smali32/.../chat/model/RefContent.smali:83` |
| `MessageStatus` 降级 | `smali47/X/1WHb.smali:355-400` |
| `ref_msg_invisible_in_mr_content_share` | `smali47/X/1WJJ.smali`（ReferenceInfo 编码器） |
