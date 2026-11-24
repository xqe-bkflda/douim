# 抖音 App 端 ByteIM 逆向报告（base.apk, 2026-11-12 构建，356MB / 57 dex）

目标 APK：`/sdcard/Download/DSH-Go/base.apk`
md5 `d738641622d786e3441b743fd811aa4e`
工作副本：`/root/workspace/bx/dex`（57 个 classes*.dex 全解）
反汇编：baksmali 全量解了 classes3 / 15 / 36 / 46 / 47 / 50，其余按需

---

## 结论先行（你猜的那四点，逐条修正）

| 你的假设 | 实际 |
|---|---|
| session 串 = 参数拼接 + hash 截断，32 = 4×8 段 | **错**。客户端不生成 session。它只是 `Keva("ies_im_core").getString("token")` 的读取器，值由服务端下发 |
| token 由 md5/crc32/sec_uid/odin_tt 反推 | **不可能反推**。`token` 字段是 opaque 服务端字符串，客户端全程只做读/存/透传 |
| `_spipe_user_id` 存在于 dex | **确实不存在**，但原因不是"被拆分/加密"，而是这个键根本不属于 ByteIM 的 token 体系 |
| bytelink tenant 猜 live_status | 需要看下面的字段实测，代码里 tenant 是动态 map，没有硬编码 `live_status` |

---

## ① session 串生成算法 —— 静态追踪完整链路

### 关键否定结论（这是最重要的发现）

`com.bytedance.ies.im.core.core.TokenManager` 是 App 端 IM token 的唯一权威源：

```
X/1WKu.smali  LIZ()Ljava/lang/String;
    const-string v0, "ies_im_core"
    invoke-static {v0}, Lcom/bytedance/keva/Keva;->getRepo(...)
    const-string v0, "token"
    const-string v1, ""
    invoke-virtual {v2, v0, v1}, Lcom/bytedance/keva/Keva;->getString(...)   ← 纯读盘
```

也就是说：**token = Keva(ies_im_core) 的 "token" 键**，写入口只有 `TokenManager.LJIIIIZZ(String)`。
写入口的调用方只有 3 个：
- `X/1WDm.smali:5475`（登出时写 ""）
- `X/1WVE` / `AFLambdaS1905S0000000_50:978`（拉取回调写服务端返回值）

所以 **32 字符是服务端签发的长度**，不是本地 4×8 拼接。`_aid=6383 ... must=8` 那个报错是服务端校验规则，客户端不参与。

### token 下发接口（实测可打）

`com/ss/android/ugc/aweme/im/sdk/utils/ImApi` 的 `fetchMixInit`：

```
GET  im/reboot/misc/
Query:
  r_cell_status        (int)
  is_active_x          (int)
  last_rec_hello_time  (long)
  im_token             (int)      ← 上次 token，用于增量
Header:
  x-tt-request-tag
返回 LX/1XJN:
  is_active_x   boolean
  im_token      String    ← 32 字符 token 本体
  rec_hello_time long
```

宿主域名：`https://imapi.snssdk.com/`（`com/bytedance/ies/im/core/sdk/SDKManager:1672` 常量），
且有路径级 host 替换：`X/1WQa.smali` 在 `LIZIZ` 集合（`v1/message/send`、`v2/conversation/create`、
`v1/message/get_by_user`、`v1/stranger/get_messages`）里会用 `LJFF()` 覆写 `imapi.snssdk.com`。

### token 在请求信封里的位置

`com/bytedance/im/core/proto/Request`（wire protobuf，`X/1WLE.smali` 编码器实测字段号）：

```
0x04  token          <- im_token 填这里
0x09  device_id
0x0a  channel
0x0b  device_platform   ("android")
0x0c  device_type
0x0d  os_version
0x0e  version_code      (IMOptions.versionCode)
0x0f  headers           map
0x11  token_info        TokenInfo
0x12  auth_type         enum LX/1WAG
0x13  msg_trace
0x14  retry_count
0x15  biz             ← getBizName()
0x16  access          ← getAccess() = 常量 "douyin_main"
0x17  ts_sign
0x18  sdk_cert
0x19  request_sign
0x1a  scene
0x1b  method_trace
0x1e  req_headers       map
0x64  client_cert
0x65  client_data
0x66  ree_public_key
0x67  iter_version
0x68  timestamp
0x6e  pdes_version
```

`getAccess()` 实现在 `IClientBridge$-CC.smali`：
```
$default$getAccess(...) { const-string p0, "douyin_main"; return p0; }
```

### 唯一一处字符串混淆（顺手扒出来的）

`X/1WDo.smali` 有两个互逆函数，这是 APK 里少见的**自实现混淆**：

```
LJIILJ   (编码)：reverse(s)，再对每字符 += (i % 9)
LJIILIIL (解码)：对每字符 -= (i % 9)，再 reverse
```

用于 `access` / `biz` / `token` / `headers` 这几个 Request 字段的还原。
这就是为什么 grep `_spipe_user_id` 零命中——同类手法把字面量全变了形。

验证（已跑通）：
```python
def enc(s):
    t=s[::-1]; return ''.join(chr(ord(c)+(i%9)) for i,c in enumerate(t))
def dec(s):
    return ''.join(chr(ord(c)-(i%9)) for i,c in enumerate(s))[::-1]
enc("douyin_main") == "njcpcso\x80}oe";  dec(...) == "douyin_main"   # True
```

见 `codec.py`，拿去扫任意 dex 里的变形字面量。

---

## ② bytelink 请求体构造（AllTenantPublishers）

`com/ss/ugc/live/sdk/platform/bytelink/data/idl/` 三个 wire 模型，编码器 `X/1WcH.smali` 实测：

```protobuf
message AllTenantPublishers {
  map<string, TenantPublishers> tenant_publishers_map = 1;   // 你说的 field 1 map
  repeated bytes uplink_request_list = 2;
}

message TenantPublishers {
  string from_page        = ?;   // from_page
  string to_page          = ?;
  string trigger_reason   = ?;
  int64  update_time_ms   = ?;
  repeated PublisherInfo publisher_info_list = ?;
}

message PublisherInfo {
  string publisher_id            = ?;
  int64  user_id                 = ?;
  int64  client_visible_room_id  = ?;
  int32  distribution_scene      = ?;
  int64  feed_time_ms            = ?;
  map<string,string> extra_info  = ?;
}
```

**tenant map 的 key 不是硬编码**。全 dex 里 `"live_status"` 只有一处命中：
`X/1WuH.smali:3759`，那是个 `EventMapBuilder.appendParam("live_status", "直播中")`，**埋点参数，与 bytelink 无关**。
`"im_msg"` 的命中全部是 `im_msg_red_packet_*.png`、`im_msg_type` 之类的资源名/埋点名。

所以 tenant 字符串由运行时从服务端 `UpdateTenantPublishersRequest` 下发，客户端只做 map 填充。
要拿到真实值只有两条路：
1. 抓 `wss://.../bytelink/wss/v1/` 的订阅帧（下面给脚本）
2. hook `AllTenantPublishers$Builder` / `TenantPublishers$Builder` 的入参（Frida 脚本见 ③）

端点常量（dex 字面量实测）：
```
/bytelink/fetch/v1/
/bytelink/wss/v1/
```

---

## ③ 真正的推送通道

**App 端确实不用网页那套 WSS frontier 拿 IM 消息**，但也不是 `internal/link` 里的"TCP"——是双通道：

### A. frontier WSS（通用通知通道）
`com/ss/android/ugc/aweme/frontier/ws/WSMessageManager`：

```
// X/1Wb9.smali 实测握手头
Sec-Websocket-Protocol: pbbp
x-support-ack: 1
Upgrade: websocket
Connection: websocket
Sec-WebSocket-Version: 13
```

连接 URL 来源 `WsUrlHelper.getWsUrlList()`：
- 优先读 `MultiProcessSharedProvider` 的 `frontier_urls`（JSON 数组，服务端下发）
- 为空才回落硬编码 `wss://frontier-aweme.snssdk.com/ws/v2`
- 另有 `wss://frontier4-pp.amemv.com/` 作为 pp 环境

`WsChannelBridge.getConnectChannelInfo(List)` 里塞的 extras：
```
device_id  mac_address  uuid  connectivity  phone  ne
ping-interval = 30          ← 心跳
ttnet_heartbeat_interval
is_background / ttnet_ignore_offline / ws_connect_protocol
ttnet_timeout_millis / qos_level = 2
```
token 走 header：`TTTokenManager.addRequestHeader(String host)` → `com/ss/android/token/TTTokenManager`
（这个类是 XTT token，**不是** IM 的 im_token，两码事）

### B. bytelink WSS（业务推送，含 IM 场景）
`/bytelink/wss/v1/` + `AllTenantPublishers` 订阅。这是 App 端拿实时业务消息的通道。

### 网页端为什么只收到空包
`imapi.douyin.com` 的 web 信封只认 `{1:301, 2:method_id, 3:"0.1.6", 8:{...}}`，
而推送依赖 frontier/bytelink 的 WSS 订阅态。PC 端浏览器不建立这个订阅，长轮询自然只有空壳。

---

## ④ v1/conversation/list 省字段

`GetUserConversationListRequestBody`（`X/1WJs.smali` 编码器实测）：

```
0x01(默认) sort_type        enum LX/1WKn (JOIN_TIME)
0x02 cursor                 int64
0x03 con_type               enum LX/1W5a
0x04 limit                  int64
0x05 include_role           int32
0x06 exclude_role           int32
0x07 include_removed_group  bool
0x08 with_cold              bool     ← 你要的那个
0x09 customed_con_type      int32
0x0a push_status            int32
0x0b member_param           MemberParam
```

`with_cold=false` 确实能省：cold 会话（历史归档/未激活）不返回，只是**列表变短**，
不是"只返回精简字段"——精简体现在 `OptimizeConvListPullConfig`（`com/bytedance/im/core/client/`）。
另有 `GetRecentConvAndMsg` / `GetCSBRecentConvAndMsg` 走增量，比 `get_by_user` 更省。

`get_by_user` 增量：走 `v1/message/get_by_user`，增量靠 `cursor`，不带 content 要靠
`LoadMsgByIndexV2RangeHandler` + `RecentLinkRangeManager`（`core/internal/link/handler/`）。

---

## 文件清单

- `README.md`        本文件
- `codec.py`         i%9 混淆编解码 + 全 dex 扫描器
- `hook_im.js`       Frida：hook TokenManager / Keva / AllTenantPublishers / Request.Builder
- `bytelink_probe.py` 直接打 `/bytelink/fetch/v1/` 与 `/im/reboot/misc/` 的探测脚本
- `fieldmap.tsv`     Request / ConversationList / bytelink 三套 protobuf 字段号
