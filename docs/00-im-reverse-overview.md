# ByteIM 逆向笔记

base.apk，2026-11-12 构建，356MB / 57 dex。md5 `d738641622d786e3441b743fd811aa4e`，解包在 `/root/workspace/bx/dex`。baksmali 全解 classes3/15/36/46/47/50，其余按需。

## token

客户端不生成 session。`com.bytedance.ies.im.core.core.TokenManager` 只读 `Keva("ies_im_core").getString("token")`（X/1WKu.LIZ）；唯一写入口 `LJIIIIZZ(String)` 的调用方三处：X/1WDm:5475（登出写空）、X/1WVE / AFLambdaS1905S0000000_50:978（拉取回调写服务端值）。32 字符是服务端签发长度，不是本地拼接。`_aid=6383 … must=8` 那个报错是服务端校验，客户端不参与。

下发接口 `ImApi.fetchMixInit`：

```
GET im/reboot/misc/
Query  r_cell_status / is_active_x / last_rec_hello_time / im_token(上次值，增量)
Header x-tt-request-tag
返回   LX/1XJN.im_token   ← 32 字符本体
```

宿主 `https://imapi.snssdk.com/`（SDKManager:1672）。X/1WQa 对 v1/message/send、v2/conversation/create、v1/message/get_by_user、v1/stranger/get_messages 做路径级 host 覆写。

Request wire protobuf（X/1WLE 编码器实测字段号）：

```
0x04 token        0x09 device_id    0x0a channel     0x0b device_platform
0x0c device_type   0x0d os_version   0x0e version_code 0x0f headers
0x11 token_info    0x12 auth_type    0x13 msg_trace  0x14 retry_count
0x15 biz           0x16 access       0x17 ts_sign    0x18 sdk_cert
0x19 request_sign  0x1a scene        0x1b method_trace 0x1e req_headers
0x64 client_cert   0x65 client_data  0x66 ree_public_key 0x67 iter_version
0x68 timestamp     0x6e pdes_version
```

`getAccess()` = 常量 `"douyin_main"`（IClientBridge$-CC.smali）。

X/1WDo 有两只互逆函数：`LJIILJ` 编码 = reverse 后每字符 += i%9；`LJIILIIL` 解码 = 每字符 -= i%9 后 reverse。用于 access/biz/token/headers。全 dex 搜不到 `_spipe_user_id` 就是这个原因。codec.py 里有编解码和全 dex 扫描器。

## bytelink

三个 wire 模型，编码器 X/1WcH：

```protobuf
message AllTenantPublishers {
  map<string, TenantPublishers> tenant_publishers_map = 1;
  repeated bytes uplink_request_list = 2;
}
message TenantPublishers {
  string from_page; string to_page; string trigger_reason;
  int64 update_time_ms; repeated PublisherInfo publisher_info_list;
}
message PublisherInfo {
  string publisher_id; int64 user_id; int64 client_visible_room_id;
  int32 distribution_scene; int64 feed_time_ms; map<string,string> extra_info;
}
```

tenant key 不硬编码。全 dex `"live_status"` 只 X/1WuH:3759 一处，是埋点 `appendParam("live_status", "直播中")`，跟 bytelink 无关；`"im_msg"` 命中都是 `im_msg_red_packet_*.png` / `im_msg_type` 这类资源名。真实 key 由服务端 `UpdateTenantPublishersRequest` 下发。端点：`/bytelink/fetch/v1/`、`/bytelink/wss/v1/`。

## 推送通道

两条，不是网页那套：

**A. frontier WSS**（通用通知）— WSMessageManager，握手头 `Sec-Websocket-Protocol: pbbp` / `x-support-ack: 1` / `Sec-WebSocket-Version: 13`。URL 优先读 `MultiProcessSharedProvider` 的 `frontier_urls`（服务端下发），空才回落 `wss://frontier-aweme.snssdk.com/ws/v2`，pp 环境 `frontier4-pp.amemv.com`。心跳 `ping-interval=30`，`qos_level=2`。token 头走 `TTTokenManager`（XTT token，不是 im_token）。

**B. bytelink WSS**（业务推送）— `/bytelink/wss/v1/` + AllTenantPublishers 订阅，实时消息走这条。

网页 `imapi.douyin.com` 信封只认 `{1:301, 2:method_id, 3:"0.1.6", 8:{...}}`，浏览器不建 frontier/bytelink 订阅，所以长轮询只有空壳。

## conversation/list

GetUserConversationListRequestBody（X/1WJs）：

```
0x01 sort_type(LX/1WKn JOIN_TIME)  0x02 cursor   0x03 con_type(LX/1W5a)
0x04 limit   0x05 include_role   0x06 exclude_role  0x07 include_removed_group
0x08 with_cold   0x09 customed_con_type  0x0a push_status  0x0b member_param
```

`with_cold=false` 只让 cold 会话不返回，列表变短，不是"精简字段"；精简在 `OptimizeConvListPullConfig`。增量另走 GetRecentConvAndMsg / GetCSBRecentConvAndMsg，比 get_by_user 省。`get_by_user` 增量靠 cursor，不带 content 靠 LoadMsgByIndexV2RangeHandler + RecentLinkRangeManager（core/internal/link/handler/）。

## 文件

| 文件 | 内容 |
|---|---|
| `codec.py` | i%9 混淆编解码 + 全 dex 扫描 |
| `hook_im.js` | Frida：TokenManager / Keva / AllTenantPublishers / Request.Builder |
| `bytelink_probe.py` | 打 `/bytelink/fetch/v1/` 与 `/im/reboot/misc/` |
| `fieldmap.tsv` | Request / ConversationList / bytelink 三套字段号 |
