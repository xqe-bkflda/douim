# 有 Cookie 能做什么、不能做什么（实测清单）

手上有 `sessionid` cookie 的情况下，抖音这些接口哪些能直接打、哪些还要签名。
这一篇是操作手册，不是理论。

---

## 零、先搞清楚 cookie 里哪些是必需的

从浏览器 F12 → Application → Cookies → `.douyin.com` 拿到的，**真正有用的是这几个**：

| Cookie | 作用 | 必需 |
|---|---|---|
| `sessionid` | 主会话，身份凭证 | ★★★ 必须 |
| `sessionid_ss` | sessionid 的 secure 版本 | ★★ 建议 |
| `sid_tt` | 同 sessionid | ★★ 建议 |
| `uid_tt` / `uid_tt_ss` | 用户 id | ★ 建议 |
| `passport_csrf_token` | CSRF（部分写接口要） | ★ 写接口需要 |
| `ttwid` | 设备/游客标识 | ★★ 建议 |
| `msToken` | 反爬参数（时会话内有效） | ★ 部分接口 |
| `odin_tt` | 设备指纹 | 可选 |
| `s_v_web_id` | 验证码标识 | 可选 |

**最小可用集**：`sessionid` + `ttwid` + `msToken`

---

## 一、能做的（只要 cookie）

### 1.1 拉自己的完整资料 ★

```
GET https://api3-core-c.amemv.com/aweme/v1/user/profile/self/
```

带 `Cookie` 直接返回，包含：

```json
{
  "user": {
    "uid": "...",
    "nickname": "...",
    "sec_uid": "...",
    "unique_id": "抖音号",
    "signature": "签名",
    "avatar_larger": {"url_list": ["..."]},
    "register_time": 1553135292,          ← 注册时间（秒）
    "ip_location": "广东",                 ← 一级归属地
    "profile_info": {
      "ip_location_v2": "广东·深圳"        ← 二级归属地
    },
    "follower_count": 0,
    "following_count": 0,
    "aweme_count": 0,
    "mobile": "188******90",              ← 打码手机号
    ...
  }
}
```

**这一个接口就能拿到注册时间 + 两级 IP 归属地 + 头像 + 打码手机号。**

### 1.2 拉别人的公开资料 ★

```
GET https://api3-core-c.amemv.com/aweme/v1/user/profile/other/
    ?user_id=1234567890&sec_user_id=MS4wLjABAAAA...
```

同样返回 `ip_location` / `profile_info.ip_location_v2`。

**`sec_user_id` 必带**，只给 `user_id` 会返回 `user: null`。

`sec_user_id` 来源：
- 别人的主页 URL：`douyin.com/user/MS4wLjABAAAA...`
- 私信消息的 `sec_sender`
- 任何分享链接

### 1.3 IM 相关（要 im_token）

IM 接口走 `imapi.snssdk.com`，**需要 im_token 而不只是 cookie**。

im_token 拿法（见 README.md）：
```
GET https://imapi.snssdk.com/im/reboot/misc/
    ?r_cell_status=0&is_active_x=0&last_rec_hello_time=0&im_token=0
```
带 cookie 就能拿到 32 字符的 `im_token`。

**拿到 im_token 后能做的：**

| 功能 | 接口 |
|---|---|
| 会话列表 | `v1/conversation/get_list`（cmd 300） |
| 拉消息 | `v1/message/get_by_user` |
| 发消息 | `v1/message/send`（cmd 100） |
| 未读数 | `v1/client/unread_count`（cmd 2030） |
| 群信息/群创建时间 | `v1/conversation/get_core_info`（cmd 901） |
| 退群 | `v1/conversation/leave`（cmd 652） |
| 在线状态 | `im/user/group/online/` |
| 拉被引用消息 | `v1/message/get_message_by_server_id`（cmd 211） |
| 合并转发三件套 | `merge_msg_card/prepare|get|get_object_url` |

**IM 侧有个开关叫 `ImSdkGetUserMsgBypassCookieOpt`**
（`smali47/com/bytedance/ies/im/core/sdk/SDKManager.smali:3858`），
说明正常路径是需要 cookie 的——所以 cookie 也得带，不能只带 im_token。

### 1.4 关注/取关

```
GET https://api3-core-c.amemv.com/aweme/v1/commit/follow/user/
    ?user_id=...&sec_user_id=...&type=1
```

`type=1` 关注（已实证），`type=0` 取关（推断）。
可能需要 `passport_csrf_token`。

### 1.5 其他常规读接口

| 接口 | 用途 |
|---|---|
| `/aweme/v1/user/following/list/` | 关注列表 |
| `/aweme/v1/user/follower/list/` | 粉丝列表 |
| `/aweme/v1/aweme/post/` | 作品列表 |
| `/aweme/v1/comment/list/` | 评论 |
| `/aweme/v1/notice/count/` | 通知数 |
| `/aweme/v1/user/set/settings/` | 隐私设置（读） |

---

## 二、不能直接做的（要签名）

### 2.1 Argus 签名 —— 最大的门槛

抖音的网络层会给请求加 **`x-security-argus`** 头。

证据（dex 里的多处）：
```
smali47/.../commercialize/sse/CreateAdSseSourceMethod.smali:381
smali47/.../im/sdk/chat/platform/bullet/.../ImOpenSSEMethodIDL.smali:711
smali15/X/0c8t.smali:70
smali15/.../bullet/bridge/common/AccountFetchMethod.smali:106
```

构造方式（`smali15/X/0c8t.smali:50-58`）：
```java
String sig = LX/0U6s;->LIZLLL(IBDXBridgeContext);   // 原生层算
return new Pair("x-security-argus", sig);
```

**`LX/0U6s` 在没解出的 dex 里，实际算法在 libc（Argus 是 so 层实现的）**，
纯 Python 复刻不现实。

### 2.2 哪些接口真的要 Argus

不是全部。实测经验（结合代码结构判断）：

| 类型 | 要 Argus | 说明 |
|---|---|---|
| `profile/self/` | ⚠️ 看情况 | 老版本/简单请求常放行 |
| `profile/other/` | ⚠️ 看情况 | 同上，但比 self 严 |
| `commit/follow/user/` | ✅ 多半要 | 写操作，风控严 |
| IM 的 `v1/` 系列 | ❌ 不用 | 走 im_token + protobuf，不校验 Argus |
| `im/reboot/misc/` | ❌ 不用 | 拿 im_token 的入口，故意宽松 |
| `merge_msg_card/get/` | ❌ 不用 | 走 access_chain 而不是 Argus |

**这是好消息：IM 那一整套（会话、消息、群、未读、合并转发）都不需要 Argus。**

### 2.3 没有 Argus 会怎样

服务端返回的典型表现：
```json
{"status_code": 2154, "status_msg": "verify"}     // 需要验证
{"status_code": 8,    "status_msg": ""}           // 空响应
```
或者直接 `user: null`。

**所以「有 cookie 但资料返回空」八成就是缺签名，不是你 cookie 错了。**

---

## 三、个人信息收集清单 —— cookie 不够

那个页面是 H5：

```
https://api.amemv.com/ucenter_web/app/aweme/personal_information_v2
    ?append_common_params=1&hide_nav_bar=1
```

**它不是 API，是网页。** 数据由页面里的 JS 请求后端拿到。

### 怎么用 cookie 拿到

**方法 A：浏览器直接开（最简单）**

1. Chrome 登录抖音网页版
2. 地址栏打开上面那个 URL
3. F12 → Network → 筛 `Fetch/XHR`
4. 看 JS 请求了哪些接口

你会看到类似：
```
GET api.amemv.com/ucenter_web/app/aweme/xxx_info?start_time=...&end_time=...
```

三个 tab 对应不同时间范围：
- 近7天：`start_time = now - 7d`
- 近30天：`now - 30d`
- 近1年：`now - 365d`

**方法 B：curl 直接拿 HTML，看里面的接口路径**

```bash
curl 'https://api.amemv.com/ucenter_web/app/aweme/personal_information_v2?append_common_params=1&hide_nav_bar=1' \
  -H 'Cookie: sessionid=...; ttwid=...' \
  -H 'User-Agent: Mozilla/5.0 (Linux; Android 14)' \
  | grep -oE '"/[a-z_/]*(info|list|record)[a-z_/]*"' | sort -u
```

从 HTML/JS 里抠出来的路径，再用同样的 cookie 去打。

### 页面里的数据对应哪个接口

| 分块 | 大概率来源 |
|---|---|
| 手机号 | `profile/self/` 的 `mobile`（打码） |
| 基本资料 | `profile/self/` |
| 实名信息 | `/ucenter_auth/query_auth` |
| 注册时间 | `profile/self/` 的 `register_time` |
| 通讯录 | `/aweme/v1/upload/contacts/`（只上传，不返回） |
| 关注列表 | `/aweme/v1/user/following/list/` |
| 登录记录 | ucenter 侧接口（需抓包确定） |
| 我的钱包 | 钱包服务（独立鉴权） |

**登录记录、钱包这两个 cookie 未必够**，它们有额外的二次校验。

---

## 四、实操：最小可跑脚本

### 4.1 自己的全部资料（含注册时间 + 归属地）

```bash
export DY_COOKIE='sessionid=xxx; ttwid=yyy; msToken=zzz'
python3 probe_ip.py --self
```

### 4.2 别人的归属地

```bash
export DY_COOKIE='...'
export DY_SEC_UID='MS4wLjABAAAA...'
python3 probe_ip.py 1234567890
```

### 4.3 拿 im_token，然后打 IM

```bash
python3 bytelink_probe.py token       # 拿到 im_token
export DY_IM_TOKEN='32字符'
python3 probe_quote.py ref ...        # 之后 IM 接口随便打
```

### 4.4 完整验证脚本

```python
#!/usr/bin/env python3
import os, json, gzip, time, urllib.request, urllib.parse

UA = ("com.ss.android.ugc.aweme/300904 (Linux; U; Android 14; zh_CN; "
      "Pixel 7; Build/UQ1A.240105.004)")
COOKIE = os.environ["DY_COOKIE"]

def get(url):
    r = urllib.request.Request(url, headers={
        "User-Agent": UA, "Cookie": COOKIE, "Accept-Encoding": "gzip"})
    with urllib.request.urlopen(r, timeout=25) as resp:
        raw = resp.read()
        if resp.headers.get("Content-Encoding") == "gzip":
            raw = gzip.decompress(raw)
    return json.loads(raw.decode("utf-8", "replace"))

q = {
    "aid": "1128", "app_name": "aweme", "version_code": "300904",
    "version_name": "30.9.4", "device_platform": "android", "os": "android",
    "channel": "googleplay", "device_type": "Pixel 7", "os_version": "14",
    "_rticket": str(int(time.time() * 1000)),
}
j = get("https://api3-core-c.amemv.com/aweme/v1/user/profile/self/?"
        + urllib.parse.urlencode(q))

u = j.get("user") or {}
if not u:
    print("失败:", j.get("status_code"), j.get("status_msg"))
    print("→ 多半是缺 Argus 签名，或者 cookie 过期")
else:
    print("昵称     :", u.get("nickname"))
    print("抖音号   :", u.get("unique_id"))
    print("注册时间 :", time.strftime("%Y-%m-%d %H:%M:%S",
                                     time.localtime(u["register_time"])))
    print("一级归属 :", u.get("ip_location"))
    print("二级归属 :", (u.get("profile_info") or {}).get("ip_location_v2"))
    print("手机号   :", u.get("mobile"))
```

---

## 五、失败排查表

| 现象 | 原因 | 解法 |
|---|---|---|
| `user: null` | ① sec_uid 没带 ② 缺 Argus ③ cookie 过期 | 按顺序试 |
| `status_code: 2154` | 风控要验证 | 换 IP / 降频 / 补签名 |
| `status_code: 8` | 空响应，常为签名缺失 | 补 Argus |
| `user` 里有数据但 `ip_location` 空 | 对方关了展示 | 换人试 |
| `profile_info` 整个缺失 | sec_uid 不对 | 重新取 sec_uid |
| IM 接口 401 | 缺 im_token | 先打 `im/reboot/misc/` |
| IM 接口返回空 | cookie 没带（IM 也要 cookie） | 补 Cookie 头 |

---

## 六、一句话结论

| 想做的事 | cookie 够吗 |
|---|---|
| 自己的完整资料（注册时间/归属地/手机号） | ✅ 大概率够 |
| 别人的头像/归属地 | ⚠️ 可能要补 Argus |
| 别人的昵称/签名/作品 | ⚠️ 同上 |
| IM 全部功能（会话/消息/群/未读） | ✅ 够（再补 im_token） |
| 合并转发卡片 | ✅ 够（再补 im_token） |
| 个人信息收集清单 | ⚠️ 要开网页看 JS 请求 |
| 关注/取关 | ⚠️ 要 Argus + csrf |

**IM 那一整套是 cookie 友好的**，因为它是 protobuf + im_token 体系，
不跟 App 侧的 Argus 风控绑在一起。这也是为什么前面几轮 IM 的接口能写得很细。

---

## 附：cookie 过期表现

`sessionid` 一般 30 天左右，但**每次使用会刷新有效期**。
过期后：
- `profile/self/` 返回 `user: null`
- 登录态相关接口返回 `status_code: 10008` / `8`

判断方法：随便打个 `profile/self/`，能拿到 `user.uid` 就是活的。
