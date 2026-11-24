# sessionid 当 im_token 用：能力边界实测

测试账号：uid `<UID>`，`sessionid=<SESSIONID_REDACTED>`（32 字符）
测试日期：2026-11-18

---

## 一句话结论

**sessionid 永远进不去 protobuf IM 网关（`imapi.douyin.com`），但它在 REST 侧的 269 条 `aweme/v1/im/*` 接口里能打通 100 多条 —— 会话列表、好友推荐、在线状态、群配置、表情资源、widget 全都能读，只是读不到「消息内容」。**

---

## 一、protobuf 网关：sessionid 一个都进不去

`POST https://imapi.douyin.com/v1/conversation/list`，把 sessionid 填进 proto field 4：

```
sc=1  msg=crc32 check not pass for <SESSIONID_REDACTED>
```

8 个端点全试（`v1/conversation/list`、`v1/profile/get_info`、`v1/client/unread_count`、`v1/message/get_by_user`、`v1/config/get`、`v1/conversation/get_list`、`v2/conversation/get_info`、`v1/conversation/get_core_info`），两个宿主（`imapi.douyin.com` / `imapi.snssdk.com`）—— 全是同一句 `crc32 check not pass`。

**为什么**：IM token 走的是 `base64 → 24 字节 → 前 20 字节 payload + 后 4 字节 CRC32`，CRC 掺服务端密钥。sessionid 是 32 位 hex 字符串，被当成 base64 解出 24 字节，CRC 段对不上 → 卡在第二关。

**同族候选全部失败**（13 个，都返回 `crc32 check not pass`）：
`sessionid` / `sessionid_ss` / `sid_tt` / `uid_tt` / `uid_tt_ss` / `n_mh` / `odin_tt` / `d_ticket` / `UIFID` / `x_tt_token` / `x_tt_token[2:34]` / `sessionid` 大写 / `base64(sessionid)` / `sid_guard` 首段。

---

## 二、REST 侧：sessionid 就是钥匙，但域名叫 aweme 不叫 im

真因：**IM 有两套通道**。
- 语义通道（会话/消息/资料）走 protobuf + im_token → `imapi.douyin.com`
- 功能通道（推荐/配置/资源/状态）走 REST + cookie → `aweme.snssdk.com/aweme/v1/im/*`

App 里 `/aweme/v1/im/*` 有 269 条，实测 **183 条不返回 `url doesn't match`**，其中 **100+ 条直接 `status_code:0` 返回业务数据**，全靠 cookie（sessionid）。

**关键验证**：去掉 cookie 后同一批接口全部变 `{"status_code":8,"status_msg":"用户未登录"}`。所以 sessionid 确实是这些接口的唯一钥匙。

---

## 三、sessionid 能拿到什么（真数据实测）

### 3.1 会话列表 —— 100 个聊天对象（含 uid + sec_uid）

`GET https://aweme.snssdk.com/aweme/v1/im/user/chat/recommend/?aid=1128`

```json
{"status_code":0,"sorted_conv":[
 {"conv_id":"0:1:<UID>:4187359965669612","conv_type":1,
  "sec_uid":"MS4wLjABAAAA4OpiaR02ygYgRzyB5D_V7jc6iqJNt9BTzCsPBXfyyJo-...","active_time":1794995276}
 ... 共 100 条]}
```

- **conv_id 格式 `0:<type>:<uidA>:<uidB>`，直接拆出对端 uid**
- 100 条 = 服务端硬上限，`limit`/`count`/`cursor` **全部无效**（试了 5/10/20/500 和 cursor=0/100，永远 100 条）
- 去重后 100 个不同的对端 uid
- 最近的 `active_time` 精确到秒（1794995276 = 刚刚），说明这是实时活跃时间

### 3.2 好友推荐 —— 20 个带头像 + 昵称

`GET /aweme/v1/im/user/friend/recommend/?aid=1128`

字段：`uid` / `sec_uid` / `name` / `url`(头像) / `conversation_id` / `is_active` / `active_time` / `conv_type` / `story_ring_info.version`

### 3.3 私聊隐私设置（读 + 写）

`GET /aweme/v1/im/get/stranger_priv/` → `{"open":0,"protect_days":0}`
`GET /aweme/v1/im/set/chatpriv/` → `{"chat_set_v2":{"friend":true,"follow":true,"mayfriend":true,"stranger":true,"mate":false}}`
（注意 `set/chatpriv` 用 GET 是**读**，POST 才是写）

### 3.4 账号状态

| 接口 | 返回 |
|---|---|
| `/aweme/v1/im/punish/ban_info/` | `{"is_punished":false}` |
| `/aweme/v1/im/punish/emergency_forbid_status/` | `status_code:0` |
| `/aweme/v1/im/user/active/config/get` | `{"status_switch":1}` |
| `/aweme/v1/im/cloud/token/` | `{"data":{"token":"<SESSIONID_REDACTED>"}}` ← **直接回显你的 sessionid** |

### 3.5 表情 / 素材资源库（全公开）

- `/aweme/v1/im/config/` → `easy_emoji` 全套（light_id + png + 尺寸）
- `/aweme/v1/im/resources/list/aggregation/` → 表情包合集列表（含 id/display_name/version/icon_url）
- `/aweme/v1/im/resources/gagas_sticker/meta/` → `preset_labels`（AI 视频表情动作标签，如「犹豫」「生日快乐」「打call」+ 中文描述）
- `/aweme/v1/im/resources/emoticon/search/` → 搜索干预词表 `query_filter`（含审核词：义勇军进行曲/共产党/军人…）

### 3.6 群相关配置

- `/aweme/v1/im/group/settings/words/` → 群体升级规则文案（100→200 人群条件）
- `/aweme/v1/im/group/settings/entry_limit/` → `audit_switch`
- `/aweme/v1/im/group_v2/auto_create_info/get` → 自动建群策略
- `/aweme/v1/im/group_v2/group_feature_config/get` → 全量 `feature_bundle_map`（每个功能号 × 角色权限矩阵）
- `/aweme/v1/im/group_v2/tag/application/list` → 群标签分类
- `/aweme/v1/im/group/invite/fans_list` → `{"invite_num_left":50}`

### 3.7 桌面小组件 / 工作台（含好友 uid + sec_uid + 头像）

- `/aweme/v1/im/widget/info` → 小组件要展示的会话列表
- `/aweme/v1/im/widget/setting` → **好友 uid/sec_uid/name 列表**
- `/aweme/v1/im/work/space/` → 商单任务卡片（含 unread 数）

### 3.8 策略树

`/aweme/v1/im/strategy/config/` → `decision_trees` 全量（火焰成就、连续聊天的判定规则，`hit_node`/`node_attribute`/`node_operation`/`node_value`）

---

## 四、sessionid 拿不到什么

| 想要 | 为什么不行 |
|---|---|
| 聊天消息内容 | 只在 protobuf `v1/message/get_by_user`，要 im_token |
| 会话完整详情（成员/公告/未读） | 同上，`get_core_info`/`get_member_list` REST 版报 `url doesn't match` |
| 好友精确在线状态 | REST 版 `user/group/online` 缺 protobuf 参数；`user/active/status` 服务器不认 |
| 完整会话列表（>100） | 100 硬上限，无分页 |
| 别人的会话/消息 | 接口无 user_id 参数，只认 cookie 身份 |

---

## 五、脚本

`sessionid_probe.py` —— 一键跑完上面全部探测（约 40 秒）：

```
python3 sessionid_probe.py c6.txt
```

输出分段：① protobuf 网关校验（sessionid 会卡在哪一步）② REST 全会话列表 ③ 好友推荐 ④ 账号状态 ⑤ 资源库 ⑥ 群配置。
