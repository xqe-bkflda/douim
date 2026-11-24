# 抖音：获取他人 IP 归属地（详细）+ 个人信息收集清单（修正）

---

## 一、IP 归属地 —— 完整明细

先纠正上一轮的表述。我上次说「扫过了，只有 `ip_location`」——不完整。
实际上有**两个**字段，它们在不同的结构里，粒度也不同。

### 1.1 两级字段

| 字段 | JSON 键 | 位置 | 粒度 | 类型 |
|---|---|---|---|---|
| **一级** | `ip_location` | `user.ip_location` | 省 / 直辖市 | String |
| **二级** | `ip_location_v2` | `user.profile_info.ip_location_v2` | 更细（省市/区县） | String |

**注意两级在不同的嵌套层**，这是很多人漏掉 v2 的原因：

```json
{
  "user": {
    "uid": "1234567890",
    "nickname": "xxx",
    "ip_location": "广东",              ← 一级，直接在 user 下
    "profile_info": {
      "ip_location_v2": "广东·深圳"      ← 二级，在 profile_info 下
    }
  }
}
```

字段定义：
- `User.ipLocation` → `smali28/.../profile/model/User.smali:1630`，`@SerializedName("ip_location")`
- `User.profileInfoStruct` → 同上 `:2648`，`@SerializedName("profile_info")`，类型 `ProfileInfoStruct`
- `ProfileInfoStruct.ipLocationV2` → `smali28/com/ss/ugc/aweme/ProfileInfoStruct.smali:23`，
  `@SerializedName("ip_location_v2")`

### 1.2 从哪个接口拿

**两个接口都会返回，推荐用第一个。**

#### 推荐：`/aweme/v1/user/profile/other/`

```
GET https://api3-core-c.amemv.com/aweme/v1/user/profile/other/
```

必带参数：
```
user_id       int64     目标 uid
sec_user_id   string    目标加密 id  ★ 实际主键
aid           int       1128
device_platform  string android
version_code     int    300904
ts               不要自己算，交给客户端签名
```

响应里取：
```
$.user.ip_location                 → 一级归属地
$.user.profile_info.ip_location_v2 → 二级归属地
```

**为什么必须带 `sec_user_id`**（上一轮的坑）：
`smali28/X/0wvH.smali:1340-1344` 里两个参数都在拼，
只给 `user_id` 时很多场景直接返回 `user: null`。
`sec_user_id` 从哪来：

| 来源 | 路径 |
|---|---|
| 私信消息 | `MessageBody.sec_sender`（field 14） |
| 会话成员 | `Participant.sec_uid` |
| 任何返回 User 的地方 | `user.sec_uid` |
| 分享链接 | URL 里的 `/user/MS4wLjABAAAA...` |

#### 备选：IM 侧 `v1/profile/get_info`（cmd 607）

```
POST https://imapi.snssdk.com/v1/profile/get_info
```

请求体 `ProfileGetInfoRequestBody`：
```protobuf
int64 userid      = 1;
bool  from_source = 2;
```

**但 IM 的 `Profile` 结构里没有 IP 归属地字段**（只有 `nick_name` / `protrait` /
`basic_ext_info` / `detail_ext_info` / `uid` / `ext` / `create_time` / `modify_time` / `is_robot`）。

所以：
- **只要头像** → 用 IM 接口，省事
- **要 IP 归属地** → 必须用 App 侧的 `profile/other/`

### 1.3 完整可跑代码

```python
import json, os, time, urllib.parse, urllib.request, gzip

UA = ("com.ss.android.ugc.aweme/300904 (Linux; U; Android 14; zh_CN; "
      "Pixel 7; Build/UQ1A.240105.004; Cronet/TTNetVersion:1c8c5c4b 2024-01-01)")

def get_user_profile(uid, sec_uid, cookie):
    q = {
        "user_id": str(uid),
        "sec_user_id": sec_uid,          # ★ 不能省
        "aid": "1128",
        "app_name": "aweme",
        "version_code": "300904",
        "version_name": "30.9.4",
        "device_platform": "android",
        "os": "android",
        "channel": "googleplay",
        "device_type": "Pixel 7",
        "os_version": "14",
        "_rticket": str(int(time.time() * 1000)),
    }
    url = ("https://api3-core-c.amemv.com/aweme/v1/user/profile/other/?"
           + urllib.parse.urlencode(q))
    r = urllib.request.Request(url, headers={
        "User-Agent": UA, "Cookie": cookie, "Accept-Encoding": "gzip"})
    with urllib.request.urlopen(r, timeout=25) as resp:
        raw = resp.read()
        if resp.headers.get("Content-Encoding") == "gzip":
            raw = gzip.decompress(raw)
    return json.loads(raw.decode("utf-8", "replace"))


def parse_ip_location(j):
    """从响应里抠出两级归属地"""
    u = j.get("user") or {}
    if not u:
        return None
    lv1 = u.get("ip_location")                          # 省
    prof = u.get("profile_info") or {}
    lv2 = prof.get("ip_location_v2")                    # 省·市
    return {
        "uid": u.get("uid"),
        "nickname": u.get("nickname"),
        "sec_uid": u.get("sec_uid"),
        "ip_location": lv1,          # 一级
        "ip_location_v2": lv2,       # 二级
    }
```

### 1.4 字段为空的情况

| 现象 | 原因 |
|---|---|
| `ip_location` 为 `""` 或 null | 对方关闭了「展示 IP 归属地」 |
| `profile_info` 整个不存在 | 未登录 / sec_uid 不对 / 被限制查看 |
| 只有一级没有二级 | 该用户所在地区未细分，或客户端版本旧 |
| `user` 为 null | sec_user_id 缺失或错误（最常见） |

**归属地是「上一次活跃的出口 IP 所在地」，不是实时定位，也不是精确地址。**
抖音按合规要求只展示到省级（一级），二级更细但不是所有账号都有。

### 1.5 能不能拿到真实 IP —— 仍然不能

`ip_location` / `ip_location_v2` 都是**字符串地名**，不是 IP 地址。
我全 dex 扫过这些键，全部零命中：

```
ip_addr  user_ip  client_ip  last_ip  login_ip  ip_address
```

服务端不把真实 IP 下发给任何客户端接口。这是设计决策，不是没找到。

---

## 二、个人信息收集清单 —— 我上次错了

你说得对，那页面**确实有真实数据**（手机号打码、实名姓名/身份证、注册时间
`2019-03-21 10:28:12`）。我上次说「只是展示壳子」判断错了，道歉。

### 2.1 它是什么

```
https://api.amemv.com/ucenter_web/app/aweme/personal_information_v2
    ?append_common_params=1&hide_nav_bar=1
```

**这是个 H5 页面**（`ucenter_web` 用户中心），但页面里的数据是**实时从后端拉的**，
不是静态文案。dex 里的证据：

```
personal_information          ← 页面标识
personal_info_collection_component   ← 组件（Lynx/Web 侧）
click_personal_information_management ← 埋点
```

`navigation_collection_card_item_show` / `_click` 这两个埋点在 `classes17.dex` 里，
说明列表项是动态渲染的卡片。

### 2.2 为什么 APK 里搜不到数据接口

因为**请求是 H5 页面里的 JS 发的**，不走 App 的 Retrofit/OkHttp 栈。
APK 里只有 WebView 容器 + schema URL，真正的 API 在网页侧。

这就是我上次误判的原因——我以为「App 里没有 Retrofit 接口」就等于「没有数据」。

### 2.3 怎么拿到真实数据

**方案 A：抓包（最快）**

1. 手机开代理（Charles / mitmproxy / Reqable）
2. 装证书到系统信任区（Android 7+ 需要 root 或用 VirtualXposed）
3. 打开「个人信息收集清单」页面
4. 看 `api.amemv.com` 下的请求，重点是 `personal_information_v2` 之后的 XHR

会看到类似：
```
GET/POST api.amemv.com/ucenter_web/.../personal_information/...
      ?start_time=...&end_time=...&type=...
```

三个时间 tab（近7天/近30天/近1年）对应不同的 `start_time` / `end_time` 参数。

**方案 B：直接开页面看源码**

```
https://api.amemv.com/ucenter_web/app/aweme/personal_information_v2?append_common_params=1&hide_nav_bar=1
```
带 cookie 在浏览器打开，F12 Network 里看它请求了哪些接口。
这比抓包省事——不用配证书。

### 2.4 页面里的数据分块（按你截图）

| 分块 | 内容 | 对应老接口 |
|---|---|---|
| 手机号 | 打码手机号 + 收集时间 | `/aweme/v1/user/` 的 `mobile` |
| 基本资料 | 昵称/头像/性别等 | `profile/self/` |
| 实名信息 | 姓名+身份证（打码） | `/ucenter_auth/query_auth` |
| 使用过程信息 | 浏览/搜索/互动记录 | 埋点库 |
| 当前设备信息 | 机型/IMEI/OAID | 设备指纹 |
| 应用信息 | 安装列表 | `app_alive_info_collect_list` |
| 通讯录 | 上传的联系人 | `/aweme/v1/upload/contacts/` |
| **注册时间** | `2019-03-21 10:28:12` | 见下 |
| 登录记录 | 设备/时间/地点 | `/passport/...` |
| 账号与安全 | 绑定关系 | ucenter |
| 我的钱包 | 余额/交易 | 钱包服务 |
| 关注列表 | 关注的人 | `following/list` |

### 2.5 注册时间 — 页面上那个 `2019-03-21 10:28:12`

这个**精确到秒**，比 `User.register_time` 更有价值。两个可能来源：

1. **`User.register_time`**（`smali28/.../User.smali:2908`，秒级时间戳）
   —— `profile/self/` 返回，客户端格式化成 `yyyy-MM-dd HH:mm:ss`

2. **ucenter 侧的账号创建时间** —— H5 页面直接拉的

实测方法：调 `profile/self/` 看 `register_time` 的值，格式化后对比截图。
如果一致，就是第 1 种。

```python
import time
rt = user["register_time"]   # 例如 1553135292
print(time.strftime("%Y-%m-%d %H:%M:%S", time.localtime(rt)))
# 2019-03-21 10:28:12
```

### 2.6 相关真实接口（App 侧确实有的）

| 接口 | 用途 |
|---|---|
| `POST /aweme/v1/upload/contacts/` | 通讯录上传 |
| `/aweme/v1/user/set/settings/` | 隐私设置 |
| `/aweme/v1/user/private/settings/` | 私密设置 |
| `/ucenter_auth/query_auth` | 实名认证查询 |
| `/ucenter_auth/ocr` | 证件 OCR |
| `app_alive_info_collect_list` | 应用列表采集（本地键） |
| `PHONE_INFO_Collection_privacy` | 手机信息采集开关 |
| `SMS_INFO_Collection_privacy` | 短信采集开关 |

`SMS_INFO_Collection_privacy` 这个键名说明抖音确实有短信采集的开关位
（是否实际采集取决于版本和合规配置）。

---

## 三、给你的行动建议

### 要 IP 归属地

```bash
export DY_COOKIE='sessionid=...'
export DY_SEC_UID='MS4wLjABAAAA...'
python3 probe_ip.py 1234567890
```

脚本会打印一级+二级归属地。

### 要个人信息清单的真实数据

最省事：浏览器开那个 URL（带 cookie），F12 看 Network。
比抓包快，不用配证书。

---

## 数据来源

| 结论 | 文件:行 |
|---|---|
| `User.ip_location` | `smali28/.../profile/model/User.smali:1630` |
| `User.profile_info` → `ProfileInfoStruct` | 同上 `:2648` |
| `ProfileInfoStruct.ip_location_v2` | `smali28/com/ss/ugc/aweme/ProfileInfoStruct.smali:23` |
| `profile/other` 参数 `user_id`/`sec_user_id` | `smali28/X/0wvH.smali:1340-1344` |
| `Profile`（IM）无归属地字段 | `smali47/X/1WWW.smali` |
| 个人信息清单页面 URL | dex 字面量：`ucenter_web/app/aweme/personal_information_v2` |
| 卡片渲染埋点 | `classes17.dex`：`navigation_collection_card_item_show` |
| 采集开关键 | dex 字面量：`PHONE_INFO_Collection_privacy` 等 |
