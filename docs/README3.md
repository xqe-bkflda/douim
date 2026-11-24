# 抖音 IM：引用消息拉取 + 合并转发卡片 逆向

APK：`/sdcard/Download/DSH-Go/base.apk` md5 `d738641622d786e3441b743fd811aa4e`（57 dex）
反汇编：`/root/workspace/bx/smali{0,14,15,20,21,30,31,32,36,46,47,50,54}/`

两项需求的完整链路，全部字段号都是读 protobuf 编码器实测的，不是猜的。

---

## 总表

| 需求 | 走哪 | 关键 id |
|---|---|---|
| 拉被引用消息 | IM 信封 `cmd=211` → `v1/message/get_message_by_server_id` | `server_message_id` |
| 批量拉 | `cmd=212` → `v1/message/get_messages_by_server_id_list` | id 列表 |
| 合并转发**准备** | `POST /aweme/v1/im_communication/merge_msg_card/prepare/` | `msg_id_list` |
| 合并转发**查询** | `POST /aweme/v1/im_communication/merge_msg_card/get/` | `card_msg_id` |
| 合并转发**取对象URL** | `POST /aweme/v1/im_communication/merge_msg_card/get_object_url/` | 懒加载附件 |
| 合并转发**发送** | IM 信封 `cmd=100` → `v1/message/send`，`msg_type=10012` | `ShareMergeContent` |

---

## ① 引用消息的引用结构（ReferenceInfo）

`smali47/com/bytedance/im/core/proto/ReferenceInfo.smali`，编码器 `X/1WJJ.smali` 实测：

```protobuf
message ReferenceInfo {
  int64  referenced_message_id            = 1;   // 被引用消息的 server_message_id  ★
  string hint                             = 2;   // "引用了消息" 之类
  int64  ref_message_type                 = 3;   // 被引用消息的 msg_type
  MessageStatus referenced_message_status = 4;   // 被引用消息当前状态
  int64  root_message_id                  = 5;   // 根源消息（多级引用时）
  int64  root_message_conv_index          = 6;
  map<string,string> ext                  = 7;
  int64  ref_msg_index_in_conv_v1         = 8;
  int64  ref_msg_index_in_conv_v2         = 9;
  int32  ref_msg_invisible_in_mr_content_share = 10;
}
```

**你想拿的那条“被引用的消息”，就是 `referenced_message_id`（field 1）。**

`MessageStatus` 枚举（`proto/MessageStatus.smali` 实测）：
```
0 AVAILABLE   1 NOT_EXIST   2 INVISIBLE   3 RECALLED   4 DELETED
```

老的窄版结构 `ReferencedMessageInfo`（`X/1WJH.smali`）只有 5 个字段：
```protobuf
int64 referenced_message_id=1; string hint=2; int64 root_message_id=3;
int64 root_message_conv_index=4; map<string,string> ext=5;
```

### 消息体里引用挂在哪

`Message` 的 `ref_msg_info`（gson 键 `ref_msg_info`，类型 `LX/1WHd`，见 `X/1WHc.smali` 的 `p` 字段）。

---

## ② 拉被引用消息本体

### 接口

```
cmd 211 = IMCmd.GET_MESSAGE_INFO_BY_SERVER_ID
path    = v1/message/get_message_by_server_id
```
（cmd 数值来自 `proto/IMCMD.smali`；路径映射在 `X/1W9x.smali:1919` 附近）

### 请求体（`GetMessageByIdRequestBody`，编码器 `X/1WJm.smali`）

```protobuf
int32  conversation_type        = 2;
int64  conversation_short_id    = 3;
string conversation_id          = 4;   // security uid 关时用这个
int64  server_message_id        = 5;   // ★ 填 referenced_message_id
bool   only_status              = 6;   // true 只回状态，不回内容
string security_conversation_id = 10;  // security uid 开时用这个
```

注意 `conversation_id`(4) 与 `security_conversation_id`(10) 是**二选一**，
由 `IABDepend.enableSecurityUid()` 决定走哪个（`X/1VvN.smali:744` 的分支）。

### 在 RequestBody 里的位置

```
RequestBody.get_message_by_id_body = 0xd3 (211)
```
（`X/1WRn.smali` 编码器实测）

### 完整调用（`X/1VvN.smali` 的 `o3(J, Conversation)`）

```java
GetMessageByIdRequestBody.Builder b = new GetMessageByIdRequestBody.Builder();
if (ABDepend.enableSecurityUid())
    b.security_conversation_id = conv.getConversationId();
else
    b.conversation_id = conv.getConversationId();
b.conversation_short_id = conv.getConversationShortId();
b.conversation_type     = conv.getConversationType();
b.server_message_id     = 目标消息id;
RequestBody body = new RequestBody.Builder().get_message_by_id_body = b.build();
send(inboxType, body);   // 走 IM 信封
```

### 批量版

```
cmd 212 = GET_MESSAGES_INFO_BY_SERVER_ID_LIST
path    = v1/message/get_messages_by_server_id_list
RequestBody.get_messages_by_server_id_list_body = 0xd4 (212)
```
`GetMessagesByIdListRequestBody`，引用了多条时用它一次拉完更省。

### 其他相关

| 用途 | cmd | 路径 | 请求体 |
|---|---|---|---|
| 按索引区间拉 | 2035/2041/12064 | `v1/message/get_message_by_index_v2_range/` | `GetMessageInfoByIndexV2RangeRequestBody` |
| 会话内消息 | — | `messages_in_conversation_body`=0x12d | `MessagesInConversationRequestBody`（0x02 type / 0x03 short_id / 0x04 direction / 0x05 anchor_index / 0x06 limit / 0x07 max_index / 0x08 index_skip_ranges / 0x0a index_in_conversation_v2） |
| 指定消息列表 | 12050 | — | `GetConversationSpecifiedMessageListRequestBody`（0x02 short_id / 0x03 offset / 0x04 count） |
| 按时间 | 310 | — | `GetConversationMessagesByTimeRequestBody` |

**建议**：引用消息通常只有 1 条，直接用 cmd 211；一次引用多条（合并转发预览里点某条）用 212。

---

## ③ 合并转发卡片 —— 三个 HTTP 接口

全部在 `smali47/.../im/business/chat/root/roomapi/ChatRoomApi.smali`。

### 3.1 prepare（发送前准备）

```
POST /aweme/v1/im_communication/merge_msg_card/prepare/
Body: LX/03J7
```

`smali0/X/03J7.smali` 实测字段：

```json
{
  "origin_conv_short_id": 1234567890,        // 来源会话 short id
  "msg_id_list":          [111, 222, 333],   // 要打包的消息 server_message_id
  "generated_content":    "..."              // 可选，预生成内容
}
```

返回 `LX/15oz`。

### 3.2 get（查卡片内容）

```
POST /aweme/v1/im_communication/merge_msg_card/get/
Body: LX/0mnO
```

`smali21/X/0mnO.smali` 实测：

```json
{
  "origin_convid": 0,          // 原始会话 id
  "msg_ids":       [111,222],  // 消息 id 列表
  "conv_id":       0,          // 当前会话 id
  "card_msg_id":   0,          // 卡片消息 id ★ 点开卡片时主要用这个
  "has_data":      false,
  "access_chain":  []          // 转发链（谁转给谁）
}
```

返回 `LX/0mKB`（`smali21/X/0mKB.smali` 实测）：

```json
{
  "info":     [ /* 内联消息列表 LX/1WHc */ ],
  "use_hist": false            // 是否用了历史缓存
}
```

**`info` 里的元素就是 `LX/1WHc`，和内联内容同一套结构**（见 3.4）。

### 3.3 get_object_url（懒加载附件地址）

```
POST /aweme/v1/im_communication/merge_msg_card/get_object_url/
Body: LX/0AVf
```

`smali54/X/0AVf.smali` 实测字段：

```json
{
  "uri":          "tos-cn-...",   // 卡片里存的资源 uri
  "access_chain": []              // 转发链鉴权
}
```

返回 `LX/0ASg`（`smali54/X/0ASg.smali` 实测）：

```json
{ "url": "https://p3-....douyinpic.com/..." }
```

用途确认：**卡片里被折叠的图片/视频，本体只保存 `uri` 不给直链**，
点开看大图/播视频时才调这个接口，带上 `access_chain` 校验转发权限，换回一次性 `url`。
收到 403 一般是 `access_chain` 不对（不在转发链上）。

---

## ④ 合并转发卡片的发送（真身）

### 4.1 消息体 `ShareMergeContent`

`smali21/com/ss/android/ugc/aweme/im/sdk/chat/model/ShareMergeContent.smali` 实测：

```json
{
  "title":              "群聊的聊天记录",     // 卡片标题
  "origin_conv_id":     1234567890,
  "new_mr_share_version": 1,
  "skey":               "...",               // 加密 key
  "list_content": [                          // 折叠预览（3行那种）
     { "text": "...", "msgid": "...", "nick_name": "..." }
  ],
  "msg_ids": [                               // ★ 真正打包的消息
     { "msg_id": 111, "msg_type": 12, "awe_type": 0,
       "show_flag": 0, "uid": 0, "sec_uid": "...",
       "create_time": 0, "ref_msg_invisible": 0 }
  ],
  "inline_content": [ /* LX/1WHc 内联消息体，见下 */ ],
  "upload_key_list": [ {"key": "...", "count": 0} ],
  "group_share_info": {}
}
```

各子结构（都是 gson，键名即字段名）：

`msg_ids[]` 元素（`X/0md3.smali`）：
```
msg_id, msg_type, awe_type, show_flag, uid, sec_uid, create_time, ref_msg_invisible
```

`list_content[]` 元素（`X/0m78.smali`）：
```
text, msgid, nick_name
```

`upload_key_list[]` 元素（`X/0mkL.smali`）：
```
key, count
```

`inline_content[]` 元素（`smali47/X/1WHc.smali`）—— 完整内联消息：
```json
{
  "server_message_id": 111,
  "message_type": 12,
  "content": "...",              // 消息内容 JSON 字符串
  "ext": {},
  "sender": 0,
  "sec_sender": "...",
  "status": 0,
  "create_time": 0,
  "version": 0,
  "index_in_conversation_v2": 0,
  "degrade_info": "...",
  "conversation_short_id": 0,
  "conversation_id": "...",
  "conversation_type": 0,
  "ref_msg_info": { /* ReferenceInfo，见 ① */ }
}
```

### 4.2 怎么发出去

**合并转发不是独立接口，是一次普通 IM 发消息。**

```
cmd      = 100 (SEND_MESSAGE)
path     = v1/message/send
msg_type = 10012 (MESSAGE_TYPE_CUSTOM)
content  = ShareMergeContent 的 JSON 序列化
```

`SendMessageRequestBody` 实测字段号（编码器 `X/1WJH.smali`）：

```protobuf
string conversation_id          = 1;
int32  conversation_type        = 2;
int64  conversation_short_id    = 3;
string content                  = 4;    // ★ ShareMergeContent JSON
map<string,string> ext          = 5;
int32  message_type             = 6;    // ★ 10012
string ticket                   = 7;
string client_message_id        = 8;
repeated int64 mentioned_users  = 9;
bool   ignore_badge_count       = 10;
ReferenceInfo ref_msg_info      = 11;   // ★ 带引用就填这里
string client_ext               = 12;
int64  sub_conversation_short_id= 14;
int64  server_message_id        = 15;
int32  priority                 = 16;
int64  parent_conv_short_id     = 17;
int64  root_message_id          = 18;
string root_client_message_id   = 19;
map properties                  = 30;
string ordered_message          = 31;
string ai_chat_context          = 32;
int64  to_user_id               = 33;
string security_conversation_id = 50;
repeated security_mentioned_users = 51;
int64  security_to_user_id      = 52;
```

在 RequestBody 里的位置：`send_message_body = 100`（编码器 `X/1WRn.smali` 实测）。

**注意 field 11 `ref_msg_info`**：如果这条合并转发卡片本身还引用了另一条消息，
引用结构就塞这里，不用另外开字段。

`MESSAGE_TYPE_CUSTOM = 10012`（`proto/MessageType.smali` 实测），
`MESSAGE_TYPE_CUSTOM_P2P = 10013` 是 P2P 变体。

卡片类型的区分靠 `BaseContent.aweType`（gson 键 `aweType`）——
`ShareMergeContent` 继承 `BaseContent`，这个字段决定客户端渲染成「合并转发卡片」。

### 4.3 完整发送时序

```
1. 用户在聊天里多选 N 条消息
2. POST merge_msg_card/prepare/        { origin_conv_short_id, msg_id_list:[...] }
   ← 拿到 LX/15oz（含 skey / upload_key 之类）
3. 组装 ShareMergeContent
     msg_ids           = 刚选的 N 条
     inline_content    = N 条的实际内容（可裁剪，服务端会校验）
     list_content      = 前 3 条做预览
     origin_conv_id    = 来源会话
     skey              = prepare 返回的
4. send: cmd=100, msg_type=10012, content=ShareMergeContent JSON
5. 对方收到后点开卡片 → POST merge_msg_card/get/  { card_msg_id, origin_convid, msg_ids }
   ← 返回 info[] 内联消息，直接渲染
6. 卡片里有图片/视频 → POST merge_msg_card/get_object_url/ 拿直链
```

---

## ⑤ 顺带：引用+转发组合场景

带引用的合并转发卡片，`inline_content[]` 里每条元素的 `ref_msg_info` 就是这个结构。
`ReferenceInfo.ref_msg_invisible_in_mr_content_share`（field 10）专门控制
「这条消息在被合并转发时，它的引用是否可见」——0/1 开关。

---

## 数据来源对照

| 结论 | 文件 |
|---|---|
| ReferenceInfo 10 字段 | `smali47/X/1WJJ.smali:515-670` |
| ReferencedMessageInfo 5 字段 | `smali47/X/1WJH.smali` |
| MessageStatus 枚举 | `smali47/com/bytedance/im/core/proto/MessageStatus.smali` |
| IMCmd 数值 | `smali47/com/bytedance/im/core/proto/IMCMD.smali` |
| cmd→path 映射 | `smali47/X/1W9x.smali:1919`（get_message_by_server_id） |
| GetMessageById 字段号 | `smali47/X/1WJm.smali` |
| 按 id 拉取调用链 | `smali47/X/1VvN.smali:738`（`o3` 方法） |
| RequestBody 0xd3 | `smali47/X/1WRn.smali` |
| prepare 接口 | `smali47/X/1Wxx.smali:723` |
| prepare 请求体 | `smali0/X/03J7.smali` |
| get 接口 + 请求体 | `ChatRoomApi.smali:2341` + `smali21/X/0mnO.smali` |
| get 响应 | `smali21/X/0mKB.smali` |
| ShareMergeContent | `smali21/.../chat/model/ShareMergeContent.smali` |
| inline_content 结构 | `smali47/X/1WHc.smali` |
| msg_ids 元素 | `smali21/X/0md3.smali` |
| list_content 元素 | `smali21/X/0m78.smali` |
| upload_key 元素 | `smali21/X/0mkL.smali` |

---

## 还没坐实的一处

无。`get_object_url` 的请求/响应体已在 `classes54.dex` 解出并补进 3.3 节。
