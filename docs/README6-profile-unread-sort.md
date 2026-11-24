# 抖音 IM：头像 / 未读 / 会话排序 / 注册时间 / 最后消息时间 / 在线状态

APK：`base.apk` md5 `d738641622d786e3441b743fd811aa4e`（57 dex）
反汇编：`/root/workspace/bx/smali{0,3,6,14,15,20,21,28,30,31,32,36,46,47,50,54}/`

六项需求的接口 + 字段号，全部实测。

---

## 总表

| 需求 | 接口 | cmd | 关键字段 |
|---|---|---|---|
| 用户头像 | `v1/profile/get_info`（IM）/ `aweme/v1/user/profile/self` | 607 | `protrait` |
| 群头像 | `v1/conversation/get_core_info` | 901 | `icon` (7) |
| 未读数 | `v1/client/unread_count` | 2030 | `get_total` |
| 会话排序 | 本地算 `sortOrder` | — | `max(updatedTime, draftTime) [+10^13 if 置顶]` |
| 注册时间 | `User.registerTime` | — | `register_time` (JSON) |
| 最后消息时间 | `ConversationInfoWithMsg.last_msg_body` | — | `create_time` (10) |
| 在线状态 | `im/user/group/online/` | 20034 | `is_online` |

---

## ① 获取头像

### 用户头像（IM 通道）

```
cmd  = 607  GET_PROFILE_INFO
path = v1/profile/get_info
```

请求体 `ProfileGetInfoRequestBody`（`X/1WSW.smali` 实测）：
```protobuf
int64 userid       = 1;
bool  from_source  = 2;
```

响应 `Profile`（`X/1WWW.smali` 实测字段号）：
```protobuf
string nick_name      = 1;
string protrait       = 2;   // ★ 头像 URL（注意拼写就是 protrait，不是 portrait）
string basic_ext_info = 3;
string detail_ext_info= 4;
int64  uid            = 5;
map<string,string> ext= 6;
int64  create_time    = 7;   // 资料创建时间（不等于注册时间，见 ④）
int64  modify_time    = 8;
bool   is_robot       = 9;
```

批量版：`ProfileBatchGetInfoRequestBody { repeated int64 userids = 1; }`（`X/1WSA.smali`）。

**注意 `protrait` 这个拼写**——字节跳动自家代码就写成这样，你要是按 `portrait` 找会找不到。

### 用户头像（App 侧）

```
GET /aweme/v1/user/profile/self/    // 自己
GET /aweme/v1/user/profile/other/   // 别人
```

返回 `User` 对象，头像字段：
```
avatar_larger  { uri, url_list[] }
avatar_thumb   { uri, url_list[] }
avatar_medium  { uri, url_list[] }
avatar_168x168 / avatar_300x300
```

TTNet 路由表确认（`CronetDepeendAdapter.smali:2392` 的配置 JSON）：
```json
{ "host_replace": "api3-core-c.amemv.com",
  "pattern_group": ["/aweme/v\\d+/user/",
                    "/aweme/v\\d+/user/profile/other/",
                    "/aweme/v\\d+/user/profile/self/"] }
```
所以这三个路径实际打到 `api3-core-c.amemv.com`，不是 `aweme.snssdk.com`。

### 群头像

群/会话头像在 `ConversationCoreInfo` 里，字段名是 **`icon`**：

```
cmd  = 901  GET_CONVERSATION_CORE_INFO
path = v1/conversation/get_core_info
```

`ConversationCoreInfo`（`X/1WKz.smali` 实测字段号）：
```protobuf
string conversation_id       = 1;
int64  conversation_short_id = 2;
int32  conversation_type     = 3;
int64  info_version          = 4;
string name                  = 5;
string desc                  = 6;
string icon                  = 7;    // ★ 群头像 URL
int32  inbox_type            = 8;
string notice                = 9;
map<string,string> ext       = 11;
int64  owner                 = 12;
```

批量：`v1/conversation/get_core_info_ext`（cmd 12051）
响应字段 `ConversationCoreInfoExt`。

群头像的 `ext` 里可能还有 `a:avatar_url`、`a:avatar_url_list`、`a:ext_avatar_urls`
（dex 字面量实测），是多分辨率版本，`icon` 是主图。

---

## ② 获取未读消息

### 单个会话未读

```
cmd  = 2030  GET_UNREAD_COUNT
path = v1/client/unread_count
```

请求 `MarkMsgGetUnreadCountRequestBody`（`X/1WTb.smali` 实测）：
```protobuf
int32  conversation_type     = 2;
int64  conversation_short_id = 3;
bool   get_total             = 4;   // true = 只要总数
string conversation_id       = 5;
repeated int64 tags          = 6;   // 按标签过滤
```

响应 `ConvUnread`（`X/1WL8.smali`）：
```protobuf
int32 badge_count      = 1;   // 红点数
int32 read_badge_count = 2;   // 已读红点
```

多会话合并响应 `ConvUnreadUnion`（`X/1WKj.smali`）：
```protobuf
map<string, ConvUnread> ConvUnreadInfo = 1;
```

### 总未读

```
cmd  = 2075  GET_TOTAL_UNREAD_COUNT
```
同样走 `v1/client/unread_count`，`get_total=true`。

### 未读上报（不是查询）

```
cmd  = 2018  UNREAD_COUNT_REPORT
path = v1/client/unread_count
```
⚠️ 这个和查询**共用同一个路径**，靠 cmd 区分。发查询时 cmd 必须是 2030/2075。

### 审核未读（企业号场景）

```
cmd 2028  GET_CONVERSATION_AUDIT_UNREAD   → v1/conversation/get_audit_unread
cmd 2042  BATCH_GET_CONVERSATION_AUDIT_UNREAD → v1/conversation/batch_get_audit_unread
cmd 2029  CLEAR_CONVERSATION_AUDIT_UNREAD → v1/conversation/clear_audit_unread
```

### 未读的本地计算

不查服务端时，客户端用 `UnreadCountCalculator`（`com/bytedance/im/core/client/`）：
- `s:unread_v2` 增量计算
- `BizUnreadQueryRequest` / `UnreadCandidateQueryParam` 走 SQL
- `UnreadCountAction$LoadDbBizUnreadSnapshot`

`Conversation.badgeCount` 是内存里的值，`ConvUnread.badge_count` 是服务端值，两者可能不一致
（有 `not_consistent_server_sort_order` 这种日志就是处理这个的）。

---

## ③ 聊天排序方式（核心）

### 算法本体

`smali47/X/1WFd.smali` 的 `G2(Conversation)` —— 方法名混淆成 G2，实际是
`generateConversationSortOrder`：

```java
public long generateSortOrder(Conversation c) {
    // 1. 基准时间：最后更新时间 与 草稿时间 取大
    long base = Math.max(c.getUpdatedTime(), c.getDraftTime());

    // 2. 置顶加权
    if (c.isStickTop()) {
        base = (long) (Math.pow(10.0, 13.0) + base);
    }

    // 3. 异常保护
    if (base <= 0) {
        logi("PigeonIMConversationDao generateConversationSortOrder, sortOrder abnormal: " + base);
    }

    c.setSortOrder(base);
    return base;
}
```

**这就是全部逻辑。** 换算成公式：

```
sortOrder = max(updatedTime, draftTime) + (isStickTop ? 10^13 : 0)
```

`10^13 = 10000000000000`。当前毫秒时间戳约 `1.7×10^12`，
所以 `10^13` 远大于任何真实时间戳 —— **置顶会话必然排在所有非置顶之前**，
且置顶之间仍按时间先后排。这是个很干净的设计，不需要额外字段。

### 字段定义

`Conversation`（`smali47/com/bytedance/im/core/model/Conversation.smali`）：
```java
long sortOrder;      // :221  排序值
long updatedTime;    // 最后更新时间
long draftTime;      // 草稿时间
boolean isStickTop;  // 是否置顶
```

### 服务端也下发排序

`ConversationInfoWithMsg` 有 `last_message_indexv2`（field 52），
服务端返回列表时按这个降序，客户端再本地用 `sortOrder` 校正。

`IMInitHandler_updateConversationSortOrder` / `IMInitHandlerV2_...` 这两个日志点就是干这个的。

### 相关扩展

| 东西 | 说明 |
|---|---|
| `v2/conversation/get_by_top` | 单独拉置顶会话（cmd 612） |
| `v2/conversation/get_by_favorite` | 收藏会话（cmd 611） |
| `conversation/list`（`v1/conversation/list` / `get_list`） | 主列表 |
| `GetUserConversationListRequestBody.sort_type` | 服务端排序方式枚举（`LX/1WKn`，默认 `JOIN_TIME`） |
| `Csb_Box_sortOrder`（`X/1WFK.smali`） | 客服会话独立排序 |
| `participant_conversation_sort_order_index` | 成员维度的排序索引 |

`sort_type` 枚举 `LX/1WKn` 的值没在本轮实测（类在别的 dex），
已知代码里用了 `JOIN_TIME` 作为默认值。

---

## ④ 获取注册时间

### 字段

`smali28/com/ss/android/ugc/aweme/profile/model/User.smali:2908`：

```java
@SerializedName("register_time")
public long registerTime;
```

**键名 `register_time`，类型 long（秒级时间戳）。**

### 从哪拿

`User` 对象由这些接口返回：
```
GET /aweme/v1/user/profile/self/      // 自己
GET /aweme/v1/user/profile/other/     // 别人
GET /aweme/v1/user/                   // 用户详情
```

走 `api3-core-c.amemv.com`（见 ① 的路由表）。

### 关于 IM 的 `Profile.create_time`

IM 侧的 `Profile`（`v1/profile/get_info`）有 `create_time = 7`，但**别把它当注册时间**。
那是「这条 IM 资料的创建时间」，用户第一次收到私信才会生成，和账号注册无关。

判定方法：
- `User.registerTime` 键名叫 `register_time` — 明确
- `Profile.create_time` 只是通用 create_time — 语义模糊

要注册时间就用 App 侧的 `User.register_time`。

### 拿不到的情况

`registerTime == 0` 表示：
- 对方关了这个信息的展示
- 或者是很老的账号，服务端没回填

---

## ⑤ 获取会话最后一条消息的时间

### 结构

会话列表接口返回的是 `ConversationInfoWithMsg`（`X/1WOJ.smali` 实测字段号）：

```protobuf
message ConversationInfoWithMsg {
  string conversation_id       = 1;
  int64  conversation_short_id = 2;
  int32  conversation_type     = 3;
  string ticket                = 4;
  ParticipantsPage first_page_participants = 6;
  int32  participants_count    = 7;
  bool   is_participant        = 8;
  int32  inbox_type            = 9;
  int32  badge_count           = 10;   // 未读数
  repeated MuteBadgeCountInfo mute_badge_count_infos = 11;
  int32  status                = 12;
  int64  version               = 13;
  Participant user_info        = 20;
  ConversationCoreInfo conversation_core_info = 50;   // 含 icon/name
  int64  last_message_indexv2  = 52;   // ★ 最后消息的会话内索引
  MessageBody last_msg_body    = 80;   // ★★ 最后一条消息本体
}
```

**`last_msg_body`（field 80）就是最后一条消息的完整 MessageBody。**

### 取时间

`MessageBody.create_time = 10`（`X/1WJG.smali` 实测，见 README4）。

```python
import time
def last_msg_time(info_with_msg):
    f = pb_parse(info_with_msg)
    if 80 not in f:
        return None                      # 空会话，从没发过消息
    mb = pb_parse(f[80][0])
    t = mb.get(10, [0])[0]              # create_time
    return t
```

**注意：这是「最后一条消息的时间」，不是「最后活跃时间」。**
两者可能差很久（会话里有系统消息、撤回消息时）。

### 相关接口

| 用途 | 接口 | cmd |
|---|---|---|
| 会话列表（带最后消息） | `v1/conversation/get_list` / `v1/conversation/list` | 300 |
| 最近消息 | `v1/message/get_recent_message/` | — |
| 最近会话+消息 | `GetRecentConvAndMsg` | — |
| 消息时间范围 | `GetRecentMsgRange` | — |
| 按时间拉消息 | `v1/message/get_from_conversation_by_time` | 310 |

`ConversationRecentMessage` 结构里有 `messages[]`、`msg_range`、`min_index_v2`，
比 `last_msg_body` 信息更全，用于「最近消息」场景。

### 排序里的用法

`sortOrder` 用的 `updatedTime` 通常就等于 `last_msg_body.create_time`，
但有三种情况会更大：
1. 有草稿（`draftTime`）
2. 服务端推了更新（`update_time`）
3. 有新的系统/命令消息

所以**排序时间 ≠ 最后消息时间**，别混用。

---

## ⑥ 获取别人在线状态

### 接口

```
POST https://<host>/im/user/group/online/
```
（`X/1Wxx.smali:1666` 和 `ImApi.smali:758` 两处定义）
同时有 IM 原生命令：`cmd 20034 GET_FRIEND_ONLINE_STATUS`。

### 请求

`GetFriendOnlineStatusRequestBody`（`X/1WSO.smali` 实测）：
```protobuf
int32  inbox_type             = 1;
repeated int64 friend_user_ids = 2;   // ★ 要查的 uid 列表
```

### 响应

`GetFriendOnlineStatusResponseBody`：
```protobuf
map<int64, OnlineStatus> friend_online_status = 1;
```

`OnlineStatus`（`X/1WTG.smali` 实测）：
```protobuf
bool is_online = 1;   // ★ 就这一个字段
```

所以返回结构是 `{uid: {is_online: true/false}}`。

**注意只有布尔值，没有「最后在线时间」。** 想看「上次活跃」得用别的：
- `v1/account/online`（自己的上下线）
- `aweme/v1/im/user/active/status/`（用户活跃状态）
- `aweme/v1/im/user/active/update/`（上报自己活跃）

### 群在线人数

```
cmd 20005  CONVERSATION_ONLINE_PARTICIPANTS
ConversationOnlineParticipantsRequestBody:
  int64 cursor          = 2;
  int32 limit           = 3;
  int32 conv_type       = 4;
  int64 conversation_short_id = 5;
  int64 mark_type       = 5;

ConversationOnlineParticipantsResponseBody:
  int64 next_cursor     = 2;
  bool  has_more        = 3;
  int64 conversation_short_id = 4;
  repeated ... online_participants = 4;
```

```
cmd 20008  BATCH_GET_CONVERSATION_ONLINE_COUNTS
BatchGetConversationOnlineCountRequestBody:
  repeated int64 conversation_short_ids = 1;
BatchGetConversationOnlineCountResponseBody:
  map<int64, int64> conversation_online_counts = 1;
```

群列表里 `ConversationInfoWithMsg.online_member_count`（字段竖直方向未标号，
是 `Long`）也直接给了在线人数。

### 隐私限制

`is_online=false` 不等于「人不在」——对方可能关了在线状态展示。
客户端拿到的就是 false，无法区分「真离线」和「隐藏了」。

---

## 数据来源对照

| 结论 | 文件:行 |
|---|---|
| `Profile.protrait = 2` | `smali47/X/1WWW.smali` |
| `ProfileGetInfoRequestBody` | `smali47/X/1WSW.smali` |
| `ConversationCoreInfo.icon = 7` | `smali47/X/1WKz.smali` |
| `MarkMsgGetUnreadCountRequestBody` | `smali47/X/1WTb.smali` |
| `ConvUnread` / `ConvUnreadUnion` | `smali47/X/1WL8.smali` / `X/1WKj.smali` |
| **排序算法 `G2`** | `smali47/X/1WFd.smali:~11063-11103` |
| `Conversation.sortOrder` | `smali47/com/bytedance/im/core/model/Conversation.smali:221` |
| **`User.registerTime`** | `smali28/.../profile/model/User.smali:2908` |
| `ConversationInfoWithMsg.last_msg_body = 80` | `smali47/X/1WOJ.smali:1284` |
| `MessageBody.create_time = 10` | `smali47/X/1WJG.smali` |
| 在线状态接口 | `smali47/X/1Wxx.smali:1666` / `ImApi.smali:758` |
| `GetFriendOnlineStatusRequestBody` | `smali47/X/1WSO.smali` |
| `OnlineStatus.is_online = 1` | `smali47/X/1WTG.smali` |
| TTNet host 路由 | `smali36/.../net/CronetDepeendAdapter.smali:2392` |
| IMCmd 数值表 | `smali47/com/bytedance/im/core/proto/IMCMD.smali` |

## 未坐实的一处

`GetUserConversationListRequestBody.sort_type` 的枚举 `LX/1WKn` 具体取值没实测
（类定义在还没解的 dex 里），只知道代码默认用 `JOIN_TIME`。需要的话再解一次。
