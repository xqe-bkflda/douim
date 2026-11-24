# 抖音逆向：七项补充（头像修正 / IP / 退群 / 隐私群 / 取关 / 群创建时间 / 个人信息清单）

---

## 0. 先纠正上一轮的错误

**上一轮给的头像方案有误。** 我写的是：

```python
q["user_id"] = uid          # 对
q["sec_user_id"] = ""       # 错——空串会导致查不到
```

实测 `smali28/X/0wvH.smali:1340-1344` 里，`profile/other` 的参数是：

```
user_id      int64   数字 uid
sec_user_id  string  加密 id（aBogus... 那种）
```

**两个都给才能稳定拿到数据，其中 `sec_user_id` 才是真正的主键。**
只给 `user_id` 时，很多风控场景会返回空头像或 `user: null`。

### 正确用法

```
GET https://api3-core-c.amemv.com/aweme/v1/user/profile/other/
    ?user_id=1234567890
    &sec_user_id=MS4wLjABAAAA...
    &aid=1128&device_platform=android&version_code=300904&...
```

`sec_user_id` 从哪来：
- 从消息里 `MessageBody.sec_sender`（field 14）
- 从会话列表 `ConversationInfoWithMsg.user_info.sec_uid`
- 从任何返回 `User` 对象的接口里的 `sec_uid`

**只看头像的话**，更省的办法是用 IM 侧的 `v1/profile/get_info`（cmd 607），
它只吃数字 `userid`，返回 `Profile.protrait`，不校验 sec_uid。

---

## ① 获取别人的 IP —— 拿不到

### 结论

**抖音 API 不下发任何用户的真实 IP。**

我把所有 dex 的字面量都扫了，跟 IP 相关的只有两个字段，都在 `User` 模型里
（`smali28/.../profile/model/User.smali`）：

```java
@SerializedName("ip_location")
public String ipLocation;        // 例如 "广东"、"浙江"

@SerializedName("ip_location_v2")
public ... ipLocationV2;         // 更细的结构，仍是归属地
```

**`ip_location` 是「IP 归属地」，一个省/市级别的字符串，不是 IP 地址。**
这是国内平台合规要求展示的，跟「你在哪"两码事——它取的是运营商出口 IP 的注册地。

### 扫过的关键字

```
ip_addr / user_ip / client_ip / last_ip / login_ip / ip_address
→ 全 dex 零命中（除了 SDK 内部网络层的本机 IP 获取）
```

客户端本地有 `NetworkUtils.getLocalIpAddress()` 之类，但那是**取自己的网卡 IP**，
跟别人的 IP 无关，也上不了服务端。

### 想拿到 IP 的可行路径（都不走官方 API）

| 方法 | 说明 | 限制 |
|---|---|---|
| 发带外链的消息 | 对方点开 → 你的服务器记 `X-Forwarded-For` | 对方得点，且抖音会拦裸链接 |
| 视频/图片托管在自己的 CDN | 对方加载时记 IP | 抖音会代理图片，拿到的可能是抖音的 IP |
| WebRTC（语音/视频通话） | SDP 里可能带候选地址 | 抖音走私有协议，且做了中继 |
| 钓鱼页面 | 完全脱离抖音 | 与逆向无关 |

**这些都不是「逆向接口」能解决的**，是社工/基础设施层面的事。
从 APK 里挖不出「查某人 IP」的接口，因为服务端压根不存这个映射给前端用。

---

## ② 退群接口

### 主动退群（普通成员）

```
cmd  = 652  LEAVE_CONVERSATION
path = v1/conversation/leave
```

请求 `ConversationLeaveRequestBody`（`smali47/com/bytedance/im/core/proto/`）：
```protobuf
string conversation_id       = 1;
int64  conversation_short_id = 2;
int32  conversation_type     = 3;
```

字段号（编码器实测，按顺序）：`1` / `2` / `3`。

### 解散群（群主）

```
cmd  = 614  DISSOLVE_CONVERSATION
path = v1/conversation/dissolve
```

请求 `DissolveConversationRequestBody`：
```protobuf
string conversation_id             = 1;
int64  conversation_short_id       = 2;
int32  conversation_type           = 3;
string dissolve_history_invisible  = 4;   // 解散后聊天记录是否对成员不可见
map<string,string> ext             = 5;
```

`dissolve_history_invisible` 是给群主的选项——解散后成员还能不能看到历史消息。

### 从会话列表删除（不退出）

```
cmd  = —   v1/conversation/delete
```
只删本地/列表，人还在群里。**别和 leave 搞混。**

### 踢人（管理员）

```
cmd 2020  BLOCK_CONVERSATION       → v1/conversation/block_conversation
cmd 2019  BLOCK_MEMBERS            → v1/conversation/block_member
cmd 20006 GET_BLOCK_CONVERSATION_WHITE_MEMBER_LIST
cmd 20007 BATCH_UPDATE_BLOCK_CONVERSATION_WHITE_MEMBER_LIST
```

### 调用示例

```python
# LEAVE_CONVERSATION
body = (pb_str(1, conversation_id) +
        pb_i64(2, conversation_short_id) +
        pb_i32(3, conversation_type))
req = im_envelope(pb_msg(<LEAVE_body_field>, body), cmd=652)
POST https://imapi.snssdk.com/v1/conversation/leave
```

---

## ③ 取关接口

```
POST /aweme/v1/commit/follow/user/
```

同一个接口同时管**关注**和**取关**，靠 `type` 参数区分。

### 参数（`smali28/X/0wvH.smali:1340` 实测）

```
user_id       int64    目标 uid
sec_user_id   string   目标加密 id
type          int      1=关注  0=取关
```

### 接口签名（实测）

`smali28/com/ss/android/ugc/aweme/userservice/CommonFollowApi$FollowService.smali:55-75`：

```java
@GET("/aweme/v1/commit/follow/user/")
ListenableFuture<FollowStatus> follow(@QueryMap Map<String,String> params);
```

**全部参数走 QueryMap**，没有固定字段。这就意味着键名和取值都在调用方动态组装——
所以静态分析看不到 `type` 的具体值。

对比：f2f 接口（`/aweme/v3/f2f/follow/`）参数是显式的：
```
user_id      string
action_type  int
from / from_pre / no_notice / is_24h / user_type
```

### `type` 的取值 —— `1 = 关注`（已实证）

在红包场景的调用点找到了硬编码证据。

`smali47/X/1WuX.smali:161` 的接口定义（显式参数，不是 QueryMap）：
```java
@GET("/aweme/v1/commit/follow/user/")
Observable commitFollowUser(
    @Query("sec_user_id") String secUid,
    @Query("type")        int type,        // ← 就是这个
    @Query("from")        int from,
    @Query("from_pre")    int fromPre,
    @Query("from_action") int fromAction,
    @Query("channel_id")  int channelId);
```

调用点 `smali47/.../fund/redpacket/viewmodel/RedPacketFollowViewModel.smali:137-250`：

```java
const/4  v4, 0x1        // ← type = 1
const/16 v5, 0xbf       // from = 191
const/16 v6, 0x1b       // from_pre = 27
const    v8, 0x49446    // channel_id = 300102
...
commitFollowUser(secUid, v4, v5, v6, v7, v8)
                          ↑ type=1
```

**所以 `type=1` 是关注，这个确定。**

### 那取关呢

`type=0` 是**推断**，不是实证：

- `type=1` 已确认为「关注」
- 同一字段的取关值必然是另一个常量
- 抖音系一贯用 0/1 做这种开关

但我在整个 APK 里**没找到取关场景的硬编码调用点**——主流程走 `@QueryMap`，
参数在 ViewModel 里动态拼，静态看不到。

**要 100% 确定就抓一次包**：点取关，看 query 里 `type` 是几。30 秒的事。

### 注意 `from` 参数

主流程和红包场景的 `from` 值不同（红包是 `0xbf`=191）。
这个值影响风控判定，随便填容易被拦。正常客户端从哪个入口点的关注，
`from` 就是那个入口的编号。建议直接抄真实请求。

### 其他相关

| 接口 | 用途 |
|---|---|
| `/aweme/v1/commit/follow/user/` | 关注/取关（主） |
| `/aweme/v3/f2f/follow/` | 面对面关注 |
| `/webcast/user/relation/update/` | 直播场景的关注关系 |
| `/aweme/v1/user/following/update/` | 关注列表更新 |
| `/aweme/v1/user/block/list/` | 拉黑列表（不是取关） |

---

## ④ 能不能拿到别人的不公开群聊？—— 不能

### 为什么不能

群聊的可见性由服务端在 `v1/conversation/get_list` / `conversation/list` 里**按你的 uid 过滤**。
你只能拿到「你是成员」的会话。

`ConversationInfoWithMsg` 里有个 `is_participant`（field 8）字段，
服务端返回非成员会话时会置 false 或直接不返回。

### 群搜索能搜到什么

```
cmd  = 2101  GLOBAL_GROUP_SEARCH
```

请求 `ConversationCoreSearchRequestBody`：
```protobuf
ConversationCoreSearchQuery search_query = ;
string scroll_id   = ;
int32  frag_size   = ;
```

查询条件 `ConversationCoreSearchQuery`（字段名实测）：
```
conv_name           string    群名关键词
conv_short_id       int64     会话 short id
conv_status         string    群状态
creat_start_time    int64     创建时间起
creat_end_time      int64     创建时间止
owner_id            int64     群主 uid
ext_list            repeated  扩展
```

**这个接口只返回「可被搜索到」的群**——即群主在设置里开了「允许被搜索」的公开群。
私密群（未开启搜索）不会出现在结果里，这是服务端过滤，客户端绕不过去。

### 能做的和不能做的

| | 能 | 不能 |
|---|---|---|
| 搜索公开群 | ✅ 按群名/群主/时间 | — |
| 加入公开群 | ✅ 走 `SEND_CONVERSATION_APPLY` (2024) | — |
| 看到别人的私密群 | ❌ | 服务端按成员身份过滤 |
| 看到群成员列表 | ⚠️ 仅限你在的群 | `get_member_list` 会校验 |
| 通过 short_id 猜群 | ⚠️ 知道 id 也进不去 | 需要 `is_convs_member` 通过 |

`v1/conversation/is_convs_member` 就是给这个用的——先问服务端「我是不是成员」，
不是就直接不返回内容。

### 需要注意的

`conversation_short_id` 是**递增数字**，理论上可以枚举。但：
1. 枚举到别人的群，`get_core_info` 会返回空或 403
2. 高频枚举会触发风控（`block_status` / `left_block_time` 字段就是干这个的）
3. 即使拿到 short_id，没有 `conversation_id`（加密串）也没法发消息

**结论：技术上不可行，不是「还没找到接口」，是服务端设计上就不给。**

---

## ⑤ 群创建时间 —— 直接有，不用反推

### 答案

`ConversationCoreInfo.create_time = 18`

```protobuf
message ConversationCoreInfo {
  string conversation_id       = 1;
  int64  conversation_short_id = 2;
  int32  conversation_type     = 3;
  int64  info_version          = 4;
  string name                  = 5;
  string desc                  = 6;
  string icon                  = 7;
  int32  inbox_type            = 8;
  string notice                = 9;
  map<string,string> ext       = 11;
  int64  owner                 = 12;    // 群主
  int64  creator_uid           = 17;    // 创建者
  int64  create_time           = 18;    // ★ 群创建时间
  string sec_owner             = ;
  string security_creator_uid  = ;
  string security_owner        = ;
  ...
}
```

**拿法：**
```
cmd  = 901   GET_CONVERSATION_CORE_INFO
path = v1/conversation/get_core_info
```
返回的 `ConversationCoreInfo.create_time` 就是建群时间（秒级时间戳）。

批量：`v1/conversation/get_core_info_ext`（cmd 12051），返回 `ConversationCoreInfoExt`。

### 如果拿不到（老群 / 权限不足）

反推路径，按可靠性排序：

**① 用群成员的最早加入时间**
`ConversationMemberList` / `BatchGetConversationMemberList`（cmd 12060/12061）
里每个成员有加入时间，取最小值 ≈ 建群时间（群主一般是首个成员）。

**② 用会话最小索引**
`Conversation.minIndex` 对应会话内第一条消息。如果群从建立就有系统消息
（「XX 创建了群聊」），那条的时间就是建群时间。
拉法：`MessagesInConversationRequestBody{4: direction=1, 5: anchor_index=minIndex, 6: limit=1}`。

**③ 从系统消息内容里抠**
群创建会生成 `MESSAGE_TYPE_GROUP_CARD` / 系统消息，`content` 里常带时间文本。

**④ 用 short_id 粗估**
`conversation_short_id` 是大致递增的。已知两个群的 short_id 和创建时间，
可以线性插值估第三个。**精度差（天级别），只能当参考。**

---

## ⑥ 个人信息收集清单

### 这是什么

抖音里「设置 → 隐私 → 个人信息收集清单」那个页面，展示的是抖音收集了你哪些类别的数据。
**它是前端展示页，不是数据接口。**

dex 里的证据：
```
personal_info_collection_component      ← 组件名，说明是前端渲染
teen_mode_info_collection_schema        ← schema 驱动
click_personal_information_management   ← 埋点
```

### 数据从哪来

页面内容由 **Lynx/WebView 的 schema 下发**，不是 App 自己算的。
也就是说：**没有「个人信息收集清单」的 REST 接口**，是打开一个 H5/Lynx 页面。

### 相关的真实接口

| 接口 | 用途 |
|---|---|
| `/aweme/v1/user/set/settings/` | 隐私设置读写 |
| `/aweme/v1/user/private/settings/` | 私密设置 |
| `/aweme/v1/user/profile/scene/` | 资料场景配置 |
| `privacy_check_user_list_intercept` | 隐私名单拦截（本地） |
| `aweme_local_data_privacy_check_user_list` | 本地隐私名单 |

### 想要「抖音存了我什么」的正确路径

| 方式 | 说明 |
|---|---|
| **数据副本下载** | 设置 → 账号 → 下载你的数据。抖音会打包发给你，这是最全的 |
| 个人信息收集清单页面 | 只有类别说明，不含实际数据 |
| 抓包那个 Lynx 页面 | 能看到 schema 里的 JSON，但内容仍是说明性的 |

**这个需求本质不是逆向能解决的**——数据在服务端，客户端只有展示壳子。

---

## 数据来源对照

| 结论 | 文件:行 |
|---|---|
| `profile/other` 真实参数 | `smali28/X/0wvH.smali:1340-1344` |
| `profile/other` 接口签名 | `smali44/.../TemplatePanelApi$Api.smali:540-556` |
| `User.ip_location` | `smali28/.../profile/model/User.smali:1630` |
| `LEAVE_CONVERSATION = 652` | `smali47/com/bytedance/im/core/proto/IMCMD.smali` |
| `DISSOLVE_CONVERSATION = 614` | 同上 |
| `ConversationLeaveRequestBody` | `smali47/com/bytedance/im/core/proto/` |
| `DissolveConversationRequestBody` | 同上 |
| `GLOBAL_GROUP_SEARCH = 2101` | 同上 |
| `ConversationCoreSearchQuery` | `smali47/com/bytedance/im/core/proto/` |
| **`ConversationCoreInfo.create_time = 18`** | `smali47/X/1WKz.smali` |
| `create_time`/`creator_uid`/`owner` 字段号 | 同上（18 / 17 / 12） |
| `commit/follow/user` 路径 | `smali15/.../account/service/BaseAccountService.smali:139` |
| 个人信息清单是组件 | dex 字面量 `personal_info_collection_component` |

## 未坐实的两处（不编）

1. **`commit/follow/user` 的 `type` 具体取值**（0/1 哪个是关注）——需要 HAR 对比确认
2. **`GLOBAL_GROUP_SEARCH` 的 HTTP 路径**——`X/1W9x.smali` 的 124 条字符串全查了，
   没有 search 相关的路径。可能：
   - 走 `ConversationCoreSearchRequestBody` 但路径在另一个 SparseArray 里
   - 或者建群搜索走的是 App 侧的 REST 而不是 IM 信封

   已知的是 cmd=2101 和请求体结构，路径待定。

`type` 现在已确认 `1=关注`（见 ③），`0=取关`仍是推断。

`GLOBAL_GROUP_SEARCH` 的 HTTP 路径还在找，要的话下轮补。
