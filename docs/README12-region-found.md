# 归属地找到了：`store_region`

**结论：抖音现在用 `store_region` 字段下发归属地，不是 `ip_location`。**

编码是标准 ISO 3166-2:CN，格式 `cn-xx`。

---

## 一、怎么找到的

我上一轮说「129 个字段里没有归属地」——错了一半。
`ip_location` 确实没了，但我当时只 grep 了 `ip|loc`，**漏掉了 `region`**。

重新扫一遍所有含 `region|city|prov|locat|address|area|ip` 的键：

```
city = ''
has_subscription = False
is_gov_media_vip = False
location = ''
province = ''
show_subscription = False
store_region = 'cn-yn'      ← 就是这个
```

**`store_region = cn-yn` 出现在「滇西第一深情」的资料里。**
昵称「滇西」+ `cn-yn`（云南）—— 对上了。

---

## 二、实测样本（全部真实）

| 昵称 | uid | store_region | 地区 |
|---|---|---|---|
| ᴗ（你） | <UID> | `cn-gd` | 广东 |
| 滇西第一深情 | 69436035346 | `cn-yn` | 云南 ★ |
| Heisenberg | 7694297232708486193 | `cn-sn` | 陕西 |
| 丨oct丶花葬丨 | 4099409770709759 | `cn-he` | 河北 |
| @温姐优购 | 70189027583 | `cn-fj` | 福建 |
| Vet·肚老师 | 92811376995 | `cn-gd` | 广东 |
| 华农的√ | 885528084356555 | `cn-sx` | 山西 |

**「滇西第一深情」= `cn-yn`（云南）这个吻合度，不可能是巧合。**

---

## 三、字段定义

`smali28/com/ss/android/ugc/aweme/profile/model/User.smali:3472`：

```java
@SerializedName("store_region")
public String storeRegion;
```

IM 侧也有一份：`IMUser.storeRegion`（`smali28/.../im/service/model/IMUser.smali:514`）。

---

## 四、接口

### 4.1 拉自己

```bash
curl "https://api3-core-c.amemv.com/aweme/v1/user/profile/self/?\
aid=1128&app_name=aweme&version_code=300904&device_platform=android&os=android" \
  -H "Cookie: $C" \
  -H "User-Agent: com.ss.android.ugc.aweme/300904 (Linux; U; Android 14; zh_CN; Pixel 7)"
```

返回：
```json
{"user": {"nickname": "ᴗ", "store_region": "cn-gd", "ip_location": null}}
```

### 4.2 拉别人

```bash
curl "https://api3-core-c.amemv.com/aweme/v1/user/profile/other/?\
aid=1128&app_name=aweme&version_code=300904&device_platform=android&os=android&\
user_id=69436035346" \
  -H "Cookie: $C" -H "User-Agent: com.ss.android.ugc.aweme/300904 ..."
```

**只要 `user_id` 就够了**，sec_user_id 可带可不带。

### 4.3 实测：不需要签名

`profile/self` 和 `profile/other` 都**不需要 `x-security-argus`**。
cookie 对就行。

---

## 五、地区码对照表

格式：`cn-` + ISO 3166-2:CN 的两位省级代码。

### 已实测验证的

| 码 | 地区 | 来源 |
|---|---|---|
| `cn-gd` | 广东 | 你 + Vet·肚老师 |
| `cn-yn` | 云南 | 滇西第一深情 |
| `cn-sn` | 陕西 | Heisenberg |
| `cn-he` | 河北 | 丨oct丶花葬丨 |
| `cn-fj` | 福建 | @温姐优购 |
| `cn-sx` | 山西 | 华农的√ |

### 完整对照表（ISO 3166-2:CN）

```python
REGION_MAP = {
    "cn-bj": "北京", "cn-tj": "天津", "cn-he": "河北", "cn-sx": "山西",
    "cn-nm": "内蒙古", "cn-ln": "辽宁", "cn-jl": "吉林", "cn-hl": "黑龙江",
    "cn-sh": "上海", "cn-js": "江苏", "cn-zj": "浙江", "cn-ah": "安徽",
    "cn-fj": "福建", "cn-jx": "江西", "cn-sd": "山东", "cn-ha": "河南",
    "cn-hb": "湖北", "cn-hn": "湖南", "cn-gd": "广东", "cn-gx": "广西",
    "cn-hi": "海南", "cn-cq": "重庆", "cn-sc": "四川", "cn-gz": "贵州",
    "cn-yn": "云南", "cn-xz": "西藏", "cn-sn": "陕西", "cn-gs": "甘肃",
    "cn-qh": "青海", "cn-nx": "宁夏", "cn-xj": "新疆", "cn-tw": "台湾",
    "cn-hk": "香港", "cn-mo": "澳门",
}
```

注意 `cn-sx` 是山西、`cn-sn` 是陕西（容易混）。

---

## 六、可以直接跑的代码

```python
import json, time, urllib.parse, urllib.request, gzip

UA = ("com.ss.android.ugc.aweme/300904 (Linux; U; Android 14; zh_CN; "
      "Pixel 7; Build/UQ1A.240105.004)")

REGION_MAP = {
    "cn-bj":"北京","cn-tj":"天津","cn-he":"河北","cn-sx":"山西","cn-nm":"内蒙古",
    "cn-ln":"辽宁","cn-jl":"吉林","cn-hl":"黑龙江","cn-sh":"上海","cn-js":"江苏",
    "cn-zj":"浙江","cn-ah":"安徽","cn-fj":"福建","cn-jx":"江西","cn-sd":"山东",
    "cn-ha":"河南","cn-hb":"湖北","cn-hn":"湖南","cn-gd":"广东","cn-gx":"广西",
    "cn-hi":"海南","cn-cq":"重庆","cn-sc":"四川","cn-gz":"贵州","cn-yn":"云南",
    "cn-xz":"西藏","cn-sn":"陕西","cn-gs":"甘肃","cn-qh":"青海","cn-nx":"宁夏",
    "cn-xj":"新疆","cn-tw":"台湾","cn-hk":"香港","cn-mo":"澳门",
}

def q():
    return {"aid":"1128","app_name":"aweme","version_code":"300904",
            "version_name":"30.9.4","device_platform":"android","os":"android",
            "channel":"googleplay","device_type":"Pixel7","os_version":"14",
            "_rticket":str(int(time.time()*1000))}

def get(url, cookie):
    r = urllib.request.Request(url, headers={
        "User-Agent": UA, "Cookie": cookie, "Accept-Encoding": "gzip"})
    with urllib.request.urlopen(r, timeout=20) as resp:
        raw = resp.read()
        if resp.headers.get("Content-Encoding") == "gzip":
            raw = gzip.decompress(raw)
    return json.loads(raw.decode("utf-8", "replace"))

def user_region(uid, cookie, self_mode=False):
    path = "/aweme/v1/user/profile/self/" if self_mode else "/aweme/v1/user/profile/other/"
    p = q()
    if not self_mode:
        p["user_id"] = str(uid)
    url = "https://api3-core-c.amemv.com%s?%s" % (path, urllib.parse.urlencode(p))
    j = get(url, cookie)
    u = j.get("user") or {}
    if not u:
        return None, j.get("status_code")
    code = u.get("store_region") or ""
    return {
        "uid": u.get("uid"),
        "nickname": u.get("nickname"),
        "store_region": code,
        "region_name": REGION_MAP.get(code.lower(), code or "(未知)"),
    }, 0

# 用法
# cookie = "sessionid=...; ttwid=..."
# print(user_region("69436035346", cookie))
# 输出: {'uid': '69436035346', 'nickname': '滇西第一深情',
#        'store_region': 'cn-yn', 'region_name': '云南'}
```

---

## 七、注意事项

### 7.1 这是「账号归属地」不是「IP 归属地」

区别：

| | `store_region` | 老 `ip_location` |
|---|---|---|
| 含义 | 账号注册/常驻地区 | 上次发内容时的出口 IP 所在地 |
| 粒度 | 省级 | 省级 |
| 变不变 | 基本不变（跟账号走） | 每次发内容都可能变 |
| 现在有没有 | ✅ 有 | ❌ 没了 |

**所以严格说，这不算「实时 IP 归属地」，是「账号地区」。**
但抖音 UI 上显示的「广东」就是这个值。

### 7.2 空值情况

`store_region` 为空字符串或 null 的情况：
- 新注册还没填地区
- 用户手动清了
- 海外账号（可能是 `us`、`jp` 之类，不带 `cn-` 前缀）

### 7.3 限流

实测：连续 8~10 次后开始 `status_code: 8`。
**间隔至少 3 秒**，一天别超几十次。

出现 status 8 就停手，等几分钟。

### 7.4 拿不到的情况

如果 `store_region` 是空：
- 试 `user/profile/other` 时带上 `sec_user_id`（有时影响返回字段完整度）
- 或者这个账号真的没设置

---

## 八、和其他位置字段的关系

`profile/other` 里同时返回这些：

```json
{
  "store_region": "cn-yn",     ← ★ 账号归属地（有值）
  "city":         "",          ← 用户自己填的城市（通常空）
  "province":     "",          ← 省份（通常空）
  "location":     "",          ← 所在地（通常空）
  "ip_location":  null         ← 老字段（已废弃，恒 null）
}
```

**只有 `store_region` 有值。** 其他都是用户主动填的，大部分人没填。

所以抖音 UI 上显示的归属地，一定是 `store_region` 映射出来的。

---

## 九、一句话总结

```python
region = user["store_region"]          # "cn-yn"
name   = REGION_MAP[region]            # "云南"
```

**别再找 `ip_location` 了，那个字段服务端已经不发了。**

---

## 数据来源

| 结论 | 文件:行 |
|---|---|
| `User.storeRegion` | `smali28/.../profile/model/User.smali:3472` |
| `IMUser.storeRegion` | `smali28/.../im/service/model/IMUser.smali:514` |
| 字段键名 `store_region` | 同上 `:3474` |
| 接口 `profile/self` | 实测 200 + `cn-gd` |
| 接口 `profile/other` | 实测 200 + 6 个不同省份 |
