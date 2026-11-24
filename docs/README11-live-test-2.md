# 新 Cookie 实测报告（第二次）

**测试时间**：2026-11-17 17:08–17:25
**账号**：uid `<UID>`，昵称 `ᴗ`，抖音号 `2tdeVdU9Wr`
**结论**：新 cookie 有效，**个人信息清单接口全部打通**，但归属地字段确认拿不到。

---

## 一、重大突破：个人信息清单全套接口打通

上一轮我卡在 `session expired`，这次全通了。**关键是补一个 `aid` 参数。**

### 1.1 注册时间 ✅

```bash
curl "https://aweme.snssdk.com/privacy/info/query?catalog_id=101&catalog_type=REGISTER_TIME&aid=1128" \
  -H "Cookie: $C" -H "User-Agent: Mozilla/5.0 (Linux; Android 14; Pixel 7)"
```

返回：
```json
{"errcode":0,"message":"success","data":{"register_time":"2019-03-21 10:28:12"}}
```

**和你截图完全一致：`2019-03-21 10:28:12`**

### 1.2 实名信息 ✅

```bash
curl "https://aweme.snssdk.com/privacy/info/query?catalog_id=201&catalog_type=AUTH_INFO&aid=1128"
```

返回：
```json
{"errcode":0,"message":"success",
 "data":{"identity_code":"4****************3","identity_name":"**愉"}}
```

**也和你截图一致：`**愉` / `4****************3`**

### 1.3 手机号 ✅

```bash
curl "https://aweme.snssdk.com/privacy/info/query?catalog_id=100&catalog_type=ACCOUNT_MOBILE&aid=1128"
```

返回：
```json
{"errcode":0,"message":"success","data":{"mobile":"188******90"}}
```

**和截图一致：`188******90`**

### 1.4 为什么上轮失败

| 上轮 | 本轮 | 差异 |
|---|---|---|
| `session expired` | `param error` | 换了新 cookie |
| `param error` | `success` | **补了 `aid=1128`** |

**两个问题叠加**：
1. 旧 cookie 的 passport 域失效 → `session expired`
2. `privacy/info/query` **必须要 `aid`** → 不加就是 `param error`

上一轮我只改 host 没加 aid，所以一直 `param error`（我当时误以为是路径不对）。

---

## 二、完整的 catalog 表（实测拉取）

`GET https://aweme.snssdk.com/ucenter_web/api/personal_information_detail?aid=1128`
（**这个也要 aid**，不加返回 `data: null`）

### 分类结构

| 分组 | id | type | resultType | 说明 |
|---|---|---|---|---|
| **个人信息** | 100 | `ACCOUNT_MOBILE` | api | 手机号 |
| | 202 | `BASIC_RECORDS` | text | 基本资料 |
| | 201 | `AUTH_INFO` | api | 实名信息 ★ |
| **钱包与交易** | 8 | `WALLET_EXCHANGE` | api | 钱包（需额外参数） |
| **通讯录** | 6 | `CONTRACT` | custom | 通讯录（走桥接） |
| **位置信息** | 20 | `LOCATION` | api | 位置（需时间参数） |
| **设备信息** | 1000 | `IDFA` | bridge | 设备标识 |
| | 1001 | `IMEI` | bridge | IMEI |
| | 9 | `OS` | text | 系统 |
| | 10 | `OS_VERSION` | text | 系统版本 |
| | 11 | `RESOLUTION` | text | 分辨率 |
| | 12 | `LANGUAGE` | text | 语言 |
| | 13 | `REGION` | text | 地区 |
| | 14 | `TZ_NAME` | text | 时区 |
| **其他** | 15 | `APP_NAME` | text | App 名 |
| | 16 | `APP_CHANNEL` | text | 渠道 |
| | 17 | `APP_VERSION` | text | 版本 |
| | 18 | `APP_LANGUAGE` | text | App 语言 |

### 各类型实测结果

| id | type | 结果 |
|---|---|---|
| 100 | ACCOUNT_MOBILE | ✅ `188******90` |
| 201 | AUTH_INFO | ✅ `**愉` / `4****************3` |
| 101 | REGISTER_TIME | ✅ `2019-03-21 10:28:12` |
| 8 | WALLET_EXCHANGE | ❌ param error |
| 20 | LOCATION | ❌ param error |
| 6 | CONTRACT | — custom，走 JS 桥 |
| 9-18 | 各种设备/App 信息 | — text 类型，直接显示文案 |
| 1000/1001 | IDFA/IMEI | — bridge 类型，要原生桥 |

**`resultType` 决定怎么取：**
- `api` → 调 `privacy/info/query`
- `text` → 页面直接显示说明文字，无数据
- `custom` → 走自定义逻辑（通讯录）
- `bridge` → 走 JSB 原生桥（设备标识）

---

## 三、采集开关（query_limit）

```bash
curl "https://aweme.snssdk.com/ucenter_web/api/personal_information_query_limit?aid=1128"
```

```json
{"status":0,"message":"success","data":{
  "enable_device_date_query": false,
  "enable_android_meid": false,
  "enable_android_id": false,
  "enable_android_iccid": false,
  "enable_android_sn": false,
  "enable_android_idfv": false,
  "enable_contacts": false,
  "enable_contacts_permission": false
}}
```

**全是 false。** 你这账号的设备标识和通讯录采集项都是关的。

这也解释了为什么 `IDFA`/`IMEI`（id 1000/1001）拿不到数据——开关关着。

---

## 四、归属地：确认拿不到（重要结论）

### 4.1 实测过程

拿真实用户测：

| uid | 昵称 | status | ip_location | profile_info |
|---|---|---|---|---|
| <UID> | ᴗ（你） | 0 | **null** | **null** |
| 7694297232708486193 | Heisenberg | 0 | **null** | null |
| 69436035346 | 滇西第一深情 | 0 | **null** | null |

**三个人全部 null。**

### 4.2 决定性证据

拉了完整字段列表：

```
字段数: 129
含 ip/loc 的键: ['has_subscription', 'is_block', 'is_blocked',
                'is_gov_media_vip', 'life_story_block',
                'location', 'show_subscription']
```

**129 个字段里根本没有 `ip_location` 这个键。**

`location` 是「所在城市」（用户自己填的），不是 IP 归属地。

### 4.3 结论

**当前版本的 `profile/other` 接口不返回 IP 归属地。**

不是因为：
- ❌ cookie 失效（其他接口都通）
- ❌ sec_uid 没带（带了一样）
- ❌ 用户关闭展示（`hide_location` 字段都不存在）

而是：
- ✅ **服务端这个接口压根不下发这个字段了**

### 4.4 归属地现在在哪

抖音把归属地移到了别处。可能的位置：

1. **评论区** —— 评论列表里每条评论带 `ip_label`（"广东"），静态拿
2. **视频详情** —— `aweme/detail` 的 author 可能带
3. **新版 profile 接口** —— 可能有 `profile/v2` 或别的路径
4. **Lynx 页面** —— 主页可能走 Lynx 而非原生

**我没有验证这四条**，因为需要具体的目标账号和更多测试。
如果你要，下一轮我专门挖这个。

---

## 五、其他接口状态

| 接口 | 结果 |
|---|---|
| `profile/self` | ✅ 完整（注册时间/粉丝/关注全对） |
| `profile/other` | ✅ 能拿到昵称等 129 字段，但无归属地 |
| `aweme/v1/feed` | ✅ 能拉到推荐流 |
| `personal_information_detail` | ✅ 完整 catalog 表 |
| `personal_information_query_limit` | ✅ 全 false |
| `privacy/info/query` × 3 | ✅ 手机号/实名/注册时间全拿到 |
| `im/reboot/misc` | ❌ 仍 `empty body`（要 App device_id） |

---

## 六、可直接跑的完整脚本

```bash
export C='<你的新cookie>'
UA_WEB='Mozilla/5.0 (Linux; Android 14; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36'
UA_APP='com.ss.android.ugc.aweme/300904 (Linux; U; Android 14; zh_CN; Pixel 7)'
REF='https://api.amemv.com/ucenter_web/app/aweme/personal_information_v2'

# ① 注册时间
curl -s "https://aweme.snssdk.com/privacy/info/query?catalog_id=101&catalog_type=REGISTER_TIME&aid=1128" \
  -H "Cookie: $C" -H "User-Agent: $UA_WEB" -H "Referer: $REF"

# ② 实名
curl -s "https://aweme.snssdk.com/privacy/info/query?catalog_id=201&catalog_type=AUTH_INFO&aid=1128" \
  -H "Cookie: $C" -H "User-Agent: $UA_WEB" -H "Referer: $REF"

# ③ 手机号
curl -s "https://aweme.snssdk.com/privacy/info/query?catalog_id=100&catalog_type=ACCOUNT_MOBILE&aid=1128" \
  -H "Cookie: $C" -H "User-Agent: $UA_WEB" -H "Referer: $REF"

# ④ 完整分类
curl -s "https://aweme.snssdk.com/ucenter_web/api/personal_information_detail?aid=1128" \
  -H "Cookie: $C" -H "User-Agent: $UA_WEB" -H "Referer: $REF"

# ⑤ 采集开关
curl -s "https://aweme.snssdk.com/ucenter_web/api/personal_information_query_limit?aid=1128" \
  -H "Cookie: $C" -H "User-Agent: $UA_WEB" -H "Referer: $REF"

# ⑥ 自己资料
curl -s "https://api3-core-c.amemv.com/aweme/v1/user/profile/self/?aid=1128&app_name=aweme&version_code=300904&device_platform=android&os=android" \
  -H "Cookie: $C" -H "User-Agent: $UA_APP"
```

---

## 七、这次学到的

| 点 | 教训 |
|---|---|
| `privacy/info/query` 必须带 `aid` | 三个接口都试了才找到 |
| `personal_information_detail` 也要 aid | 上一轮 `data:null` 就是缺它 |
| 归属地真的没了 | 129 个字段里没这键，不是 cookie 问题 |
| 新 cookie 的 passport 域有效 | 旧的是 `.douyin.com`，新的是带 ticket 的 |

---

## 八、还想拿归属地的话

我没法从现有接口拿到。建议下一轮：

1. **你给我一个具体的人的 sec_uid**（最好是发过视频/评论的）
2. 我测 `aweme/detail`、评论列表、Lynx 主页这几条路
3. 或者你截个图给我看「别人主页上归属地显示在哪」——从 UI 位置反推接口

现在这个结论是：**`profile/other` 这条路走不通了，得换路。**
