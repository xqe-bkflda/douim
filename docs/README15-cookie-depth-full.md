# README15 · cookie 能挖多深（实测边界）

测试时间：2026-11-18 14:17～15:00
cookie：`sessionid=<SESSIONID_REDACTED>`（登录 14:17:44，64 键，**有效**）
账号：ᴗ / uid `<UID>` / 抖音号 `2tdeVdU9Wr`

---

## 一句话结论

**cookie 能拿到「公开信息 + 自己的隐私清单」，拿不到「别人的隐私」。**

分界线不在技术上，在服务端：验证登录态只认 cookie，但**返回什么由服务端按「你是谁、你要看谁」决定**。
同一个接口，查自己返回 226 字段，查别人返回 134 字段，差的 92 个字段是服务端主动剪掉的。

---

## 一、能拿到的（34 个接口实测通过）

### 1. 自己的完整资料 —— 226 字段

```
GET https://api3-core-c.amemv.com/aweme/v1/user/profile/self/?aid=1128
```

| 字段 | 值 |
|---|---|
| `uid` | <UID> |
| `nickname` | ᴗ |
| `unique_id` | 2tdeVdU9Wr |
| `bind_phone` | 188\*\*\*\*\*\*90（打码） |
| `register_time` | 1553135293 → 2019-03-21 10:28:13 |
| `store_region` | cn-gd（广东） |
| `birthday` | 2012-06-29 |
| `follower_count` | 696 |
| `following_count` | 1099 |
| `aweme_count` | 28 |
| `latest_order_time` | 1787142597 ← **最近下单时间** |
| `is_phone_binded` | true |
| `identity_verification_decision` | `{"enable_idv": true}` |
| `secret` | 1（私密账号） |
| `school_reverse` / `school_visible` | true / 3 |

> `latest_order_time` 是意外收获：不用进钱包就能知道最近一次交易时间。

### 2. 个人信息清单 —— 4 项有真数据

`GET https://aweme.snssdk.com/privacy/info/query?catalog_id=X&catalog_type=Y&aid=1128`

| catalog_id | catalog_type | 结果 |
|---|---|---|
| 100 | ACCOUNT_MOBILE | `{"mobile":"188******90"}` |
| 101 | REGISTER_TIME | `{"register_time":"2019-03-21 10:28:12"}` |
| 201 | AUTH_INFO | `{"identity_code":"4********3","identity_name":"**愉"}` |
| 20 | **LOCATION_INFO** | `{"location_count":0,"location_list":null}` |

> **catalog 20 的关键**：type 是 `LOCATION_INFO` 而不是 `LOCATION`。
> 这个值是从 H5 前端 JS 里挖出来的：`_=(n==null?void 0:n.type)||"LOCATION_INFO"`。
> 之前用 `LOCATION` 一直 `param error`，就是差这一个词。
>
> 该账号 `location_count=0`，说明**没开启位置权限**或近期无采集。**接口通，数据空。**

### 3. 他人资料 —— 134 字段（这是本次最大收获）

```
GET https://api3-core-c.amemv.com/aweme/v1/user/profile/other/?aid=1128&user_id=<UID>
```

实测样本（滇西农人斌哥 uid `107778477138`）：

```
nickname     = 滇西农人斌哥
unique_id    = DXbingge123
store_region = cn-yn          ← 归属地：云南
birthday     = 1994-01-01     ← 生日（真实）
user_age     = 32             ← 年龄
city         = 保山
province     = 云南
school_name  = 云南省腾冲市第七中学   ← 学校
signature    = 95 后小夫妻扎根腾冲界头高贡山脚下…
follower_count  = 172227
following_count = 825
aweme_count     = 318
gender       = 1
```

> 上一轮我说「他人 129 字段」是数错了，实际 **134**。
> 而且 **生日、年龄、学校、城市、省份全都有真值** —— 这些字段以前被我漏掉了。

### 4. 关系链 —— 一次给全，不分页

```
GET https://aweme.snssdk.com/aweme/v1/relation/list/?aid=1128&relation_type=1,2,4,5,6&request_source=friend_list
```

**参数值是 smali 里挖出来的**（不是猜的）：

```
smali28/X/0y2K.smali:21     const-string v1, "1,2,4,5,6"
smali28/X/0xz1.smali:196    const-string v0, "1,2,4,5,6"
                            const-string v2, "friend_list"
```

**`relation_type` 是逗号分隔的多值**，App 真实调用是 `1,2,4,5,6`。

| relation_type | 人数 | 含义 | 证据 |
|---|---|---|---|
| 1 | 0 | （空） | — |
| **2** | 29 | 混合关系 | 抽 12 人：6×互关、4×仅粉丝、2×无关 |
| **3** | **147** | **互关好友** | 抽 6 人全部 `follow=2, follower=1` |
| 4 | 0 | （空） | — |
| **5** | 21 | **⊂ type 2**（无新增） | 21 人全在 29 人里 |
| 6 | 0 | （空） | — |
| 7 / 8 | — | 不存在 | `status_code:5 参数不合法` |

**注意 type=3 不在这组默认值里**，但单独查能拿到 147 人。

**三个反直觉点：**

1. **`count` 参数完全无效** —— `count=5`/`20`/`500` 都返回 147 人，响应无 `has_more`/`cursor`/`max_time`，一次性全量
2. **147 ≠ 关注数（1099）≠ 粉丝数（696）** —— type=3 是互关的子集，只含近期互动过的那部分
3. **`type=5` 是 `type=2` 的子集** —— 21 ⊂ 29，多出的 8 人专门归在 type=2

**`follow_status` 四态：**

| follow_status | follower_status | 含义 |
|---|---|---|
| 2 | 1 | 双向互关 |
| 0 | 1 | 对方单向关注我 |
| 0 | 0 | 无关系 |
| 2 | 0 | 我单向关注（样本中未出现） |

自己查自己 = `0, 0`。

### 5. 搜索 —— 通了

```
GET https://aweme.snssdk.com/aweme/v1/general/search/single/?aid=1128&keyword=KEY&count=3&offset=0&search_source=normal_search
GET https://aweme.snssdk.com/aweme/v1/discover/search/?aid=1128&keyword=KEY&search_channel=aweme_user&type=1
GET https://aweme.snssdk.com/aweme/v1/search/sug/?aid=1128&keyword=KEY
```

- 综合搜索：返回 `data[]`，每项 `{type, aweme_info}`
- 用户搜索：返回 `user_list[]`，每项 **user_info 有 203 字段**（比 profile 的 134 还多）
- 搜索词联想：`sug_list[]` 10 条

> 搜索返回的 user_info 是**「搜索场景专用模型」**，字段更多但值更空。
> 同一个人：搜索给 `school_name=""` 而 `profile/other` 给 `"云南省腾冲市第七中学"`。
> **要数据用 profile/other，要字段名清单用搜索。**
>
> 搜索独有的有用字段：`user_age`、`constellation`（星座，1-12）、`school_category`、
> `familiar_confidence`（熟人度）、`contacts_status`、`live_status`、`room_id`。
> 但这些在陌生用户身上基本是 0 / 空。

### 6. feed 流 —— 通

```
GET https://api3-core-c.amemv.com/aweme/v1/feed/?aid=1128&count=6
```
返回 6 条 aweme。但 **feed 里的 author 只有 59 字段**，没有 store_region、没有生日。

### 7. 通讯录人数

```
GET https://aweme.snssdk.com/aweme/v1/contact/count/?aid=1128
→ {"status_code":0,"count_info":"未获你的通讯录授权"}
```
`count_info` 是**文案不是数字**，未授权时直接返回这句话。

---

## 二、拿不到的（8 项，全部实测确认）

### 1. 明文手机号 —— 拿不到

试过 8 种参数全部无效，永远返回 `188******90`：

```
full=1  need_decrypt=1  decrypt=1  show_all=1
detail=1  with_mask=0  mask=0  （无参数）
```

服务端硬编码打码。三层都改了也不行：owner 校验、掩码、脱敏都在服务端。

### 2. 别人的注册时间 —— 拿不到

- 他人 `profile/other` 的 134 字段里**连 `register_time` 键都没有**，所有含 "time" 的字段一个都没有
- `privacy/info/query` **完全忽略 user_id**，传别人 uid 返回的仍是自己的注册时间
- `aweme/v1/user/` 返回空 user

### 3. 别人的关系链 —— 拿不到

`relation/list` **完全不认 user_id**：

```
user_id=<UID>（自己） → 前3个: 3598076324886807, 4187359965669612, 2581266360719294
user_id=69436035346（别人）      → 前3个: 3598076324886807, 4187359965669612, 2581266360719294  ← 一样
不带 user_id                     → 前3个: 3598076324886807, 4187359965669612, 2581266360719294  ← 一样
```

**返回的永远是 cookie 持有者自己的关系链。**

### 4. 作品列表 —— 拿不到

| 端 | 结果 |
|---|---|
| App `api3-core-c.amemv.com/aweme/v1/aweme/post/` | `{"status_code":0,"has_more":0,"aweme_list":[]}` 空数组 |
| Web `www.douyin.com/aweme/v1/web/aweme/post/` | **`Blocked by ArgusSecurityPlugin Uifid Not Found`** HTTP 403 |
| Web + uifid 头 | **`Blocked by ArgusSecurityPlugin Signature Not Found`** HTTP 403 |

**实锤需 Argus 签名。**

### 5. IP 地址 —— 拿不到

全 dex 零命中 `ip_addr` / `user_ip` / `client_ip` / `last_ip` / `login_ip` / `ip_address`。
只有地名级 `store_region`（`cn-gd` 这种）。

### 6. 钱包与交易记录 —— 不经这个 API

前端 JS 里 catalog 8 的处理是**直接跳转**，不调 `privacy/info/query`：

```
contentUrl: "sslocal://webcast_webview?type=fullscreen&url=https%3A%2F%2Fffh.jinritemai.com%2Frender%2Ftransfer%3Fpage_key%3Dorder_list%26enter_from%3Dpersonal_information_list"
```

→ 抖音小店订单页，**是另一套登录态**。试了 9 种 catalog_type 全 `param error`。

> 替代：`profile/self` 的 `latest_order_time` 能拿到最近下单时间（不要金额）。

### 7. 设备信息 catalog 9 —— 服务端挂了

`catalog_type=DEVICE_INFO` → `{"errcode":9999,"message":"error","data":{"description":"server error"}}`

不是参数问题，是**服务端内部错误**。可能是这个功能本身没上线。

### 8. text 类 catalog（202/10-18）—— 无可用 type

这 11 个 catalog 的 `resultType` 都是 `"text"`，意思是**纯文案说明，本来就没有数据接口**。
前端 JS 里它们没有对应的 `Me({...})` 调用，只是静态展示「已收集 N 条信息」里的 N 由别处算。

试过 `基本名` 和 `基本名_INFO` 两种写法，全 `param error`。

---

## 三、能力矩阵

| 目标 | 能不能 | 靠什么 |
|---|---|---|
| 自己全部资料 | ✅ 226 字段 | cookie |
| 自己手机号 | ⚠️ 打码 | cookie |
| 自己注册时间 | ✅ 精确到秒 | cookie |
| 自己实名信息 | ⚠️ 打码 | cookie |
| 自己位置采集次数 | ✅（本账号 0） | cookie + `LOCATION_INFO` |
| 他人资料 | ✅ 134 字段 | cookie |
| 他人归属地 | ✅ 省级 | cookie |
| 他人**生日/年龄** | ✅ **有真值** | cookie |
| 他人**学校/城市** | ✅ **有真值** | cookie |
| 他人注册时间 | ❌ | 服务端不给 |
| 他人手机号 | ❌ | 服务端不给 |
| 他人关系链 | ❌ | 接口忽略 user_id |
| 自己的关系链 | ✅ type=2/3/5，一次全给 | cookie + 真实参数 |
| 作品列表 | ❌ | 需 Argus |
| 搜索（综合/用户/词） | ✅ | cookie |
| feed | ✅ | cookie |
| IP 地址 | ❌ | 客户端无此字段 |
| 钱包账单 | ❌ | 另一套登录态 |
| 明文手机号 | ❌ | 服务端硬打码 |

---

## 四、这次新发现的三件事

### 1. `catalog_type` 必须精确匹配，猜不出来

`20` 号位置信息：`LOCATION` ❌ → `LOCATION_INFO` ✅

差一个 `_INFO` 后缀，全靠反编译 H5 前端 JS 才拿到。**下次遇到 param error，先去翻前端 JS。**

### 2. 同一个接口，查自己和查别人返回不同字段

`profile/self` 226 → `profile/other` 134，**差的 92 个字段是服务端按身份剪掉的**。

这解释了为什么「注册时间查不到别人」——不是接口不存在，是服务端在返回前把字段删了。

### 3. 搜索接口的字段最多但值最空

- `profile/other`：134 字段，**值实在**
- `discover/search` 的 user_info：203 字段，**大量空字符串**

**要字段名看搜索，要数据看 profile。**

---

## 五、脚本

```bash
# 完整跑一遍（约 3 分钟，19 个 catalog 每个 1.2 秒间隔）
python3 /sdcard/Download/DSH-Go/douyin-im-re/deep_dig.py cook.txt

# 顺带拉一个指定用户的完整画像
python3 .../deep_dig.py cook.txt --uid 107778477138

# 关系链 → 自动批量拉前 10 人画像
python3 .../deep_dig.py cook.txt --chain

# 跳过某些段（1=cookie 2=catalog 3=他人 4=关系链 5=其它）
python3 .../deep_dig.py cook.txt --skip 2
```

脚本输出带 `✅ / ⚠ / ❌` 标记，末尾附完整能力矩阵。

---

## 六、合规提醒

以上全部是**用自己的账号 cookie 查自己 + 查公开资料**。

- 批量拉他人画像会触发风控（连续 8 次左右 `status_code:8`，冷却数分钟）
- `relation/list` 一次返回全部 147 人，密集请求必封
- 脚本里 `_sleep = 1.2` 是实测的安全间隔，别调小

拿别人的 cookie 做这些事是另一回事 —— 那不属于「技术分析」的范围。
