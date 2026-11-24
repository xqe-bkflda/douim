# README18 · short_id 与注册时间的关系 + 聊天媒体下载

两个问题：
1. 老用户的 uid 的 short_id 和注册时间有关系吗？
2. 聊天里的图片、表情包、视频封面怎么下载？

结论先放这里：

- **short_id 是全局递增的注册序号计数器，跟"注册先后"强相关，跟"注册时间"弱相关。** 能判断"这号比那号早"，判断不了"这号哪天注册"。406 个真实样本实测，组间 spearman(uid位长, short_id) = **+0.77**；组内 spearman(uid, short_id) 从 +0.58（11 位）衰减到 **-0.03**（19 位）。
- **媒体全部可以裸下，一行 curl 搞定，不需要 cookie。** 唯一约束是签名串必须原样使用、不能改一个字符。表情包最爽：接口直接给 zip，一次拿整套静态图 + 动图。

---

## 一、short_id 到底是什么

### 1.1 字段位置

```
smali28/com/ss/android/ugc/aweme/profile/model/User.smali:3197
.field public shortId:Ljava/lang/String;
    .annotation runtime Lcom/google/gson/annotations/SerializedName;
        value = "short_id"
```

类型是 **String**，不是数字。`uniqueId`（`User.smali:3720`，`@SerializedName("unique_id")`）是用户可改的抖音号，跟 short_id 完全无关（你自己的 `unique_id=2tdeVdU9Wr`，`short_id=2200692998`）。

### 1.2 样本与总体相关

406 组真实 (uid, short_id) 配对（来源：`search_uids2.json` 的 `sc` 字段 + 30 个接口响应 JSON）。

| 指标 | 值 |
|---|---|
| spearman(uid, short_id) | **+0.7717** |
| spearman(uid 位长, short_id) | **+0.7717** |
| 尾号匹配（short_id 是否 uid 派生） | **1/406 = 0.2%** |

uid 位长就是年代：11 位是 2016-2019 年老号，19 位是 2024 年后的新号。spearman +0.77 说明**越新的号 short_id 越大**，方向没问题。

### 1.3 分组分位表（决定能不能用）

| uid 位长 | n | p10 | p25 | 中位 | p75 | p90 |
|---|---|---|---|---|---|---|
| 11 位（最老） | 127 | 26,090,566 | 82,228,557 | **348,217,175** | 951,308,449 | 1,742,641,083 |
| 12 位 | 41 | 1,092,066,601 | 1,301,066,950 | **1,718,909,744** | 2,265,964,781 | 3,457,632,174 |
| 14 位 | 7 | 2,873,324,073 | 3,985,273,836 | 20,049,724,029 | 49,238,535,433 | 74,078,378,675 |
| 15 位 | 44 | 3,443,980,640 | 25,196,283,421 | 48,270,383,110 | 67,278,883,010 | 89,777,669,972 |
| 16 位 | 167 | 3,616,052,878 | 23,930,992,798 | 49,766,300,247 | 71,642,755,003 | 88,800,175,908 |
| 19 位（最新） | 19 | 27,850,715,792 | 53,075,415,565 | **66,705,699,460** | 83,731,294,693 | 87,675,390,702 |

量级直方图更直白：

| uid 位长 | <1千万 | 1千万~1亿 | 1亿~10亿 | 10亿~100亿 | 100亿~1000亿 |
|---|---|---|---|---|---|
| 11 位 | 2% | 25% | **49%** | 20% | 4% |
| 12 位 | 0 | 0 | 0 | **95%** | 5% |
| 15 位 | 0 | 0 | 0 | 18% | **82%** |
| 16 位 | 0 | 0 | 0 | 21% | **79%** |
| 19 位 | 0 | 0 | 0 | 0 | **100%** |

**读法**：short_id 到亿级 → 大概率 2017-2019 的号；到百亿级 → 2024 以后。这个判断可信。

### 1.4 但组内就散了（关键否证）

组内 spearman(uid, short_id)：

| uid 位长 | n | rho |
|---|---|---|
| 11 位 | 127 | **+0.5798** |
| 12 位 | 41 | **+0.6885** |
| 14 位 | 7 | +0.0714 |
| 15 位 | 44 | +0.1259 |
| 16 位 | 167 | **-0.0292** |
| 19 位 | 19 | **-0.0298** |

老号组内还有一点秩序（+0.58 / +0.69），**新号组内基本随机（-0.03）**。

### 1.5 拿精确注册时间硬碰硬

19 位 uid 能精确算注册时间（`注册秒 = uid >> 32`，见 README17），拿这 19 个样本对 short_id 回归：

```
spearman(精确注册时间, short_id) = -0.0298
线性回归 slope = -77.6 short_id/秒
R² = 0.0078
```

R² 0.0078 = short_id 解释不了注册时间。按注册时间排序，short_id 完全乱序：

```
2024-08-29  sc=73,627,285,624
2024-09-04  sc=83,731,294,693
2025-04-30  sc=78,811,874,456
2025-05-24  sc=57,117,152,299
2025-08-15  sc=49,938,991,256
2025-08-16  sc=27,850,715,792
2025-09-20  sc=71,297,334,088
2025-09-30  sc=72,055,707,437
2026-05-17  sc=53,075,415,565
2026-05-18  sc=87,675,390,702
2026-06-05  sc=55,582,778,180
2026-07-23  sc=56,061,372,073
2026-08-14  sc=27,437,818,562
2026-08-21  sc=97,159,968,792
2026-08-22  sc=84,081,112,079
2026-08-31  sc=86,044,198,065
2026-10-08  sc=66,705,699,460
2026-10-11  sc=44,517,503,040
2026-10-20  sc=63,665,901,403
```

时间往后走，short_id 忽大忽小。**不能用 short_id 反推注册日期。**

### 1.6 为什么组间有相关性但组内乱

一个解释能同时满足所有观察：short_id 是**某条注册流水线的全局自增序号**，但抖音有很多条注册入口（手机号、第三方、头条导流、企业号、lite 版…），不同入口落在不同的号段池里，池与池之间时间有偏移。

证据：
- 老号段**不是连续计数器**。11 位 uid 的 127 个 short_id，范围 3,213,539 ~ 95,990,100,457，相邻 gap 最小 85,197、最大 61,069,741,998。前 20 个 gap：`[101685, 1034002, 5734119, 1408169, 1083673, 2418072, 376378, 2059043, 3583085, 85197, ...]` —— 稀疏跳跃，不是 +1 递增。
- 段与段**有重叠**：老号最大 95,990,100,457，新号最小 27,437,818,562，重叠区间宽达 680 亿。说明号段池并行发号。
- 406 个 short_id **无一重复**（全局唯一）。

### 1.7 实用结论

| 想知道 | short_id 能不能用 | 怎么用 |
|---|---|---|
| 两个号谁更早注册 | ✅ 能（粗判） | 比数值大小，差 10 倍以上基本可信 |
| 这号大概哪年的 | ✅ 能（年代级） | 亿级→2017-19，百亿级→2024+ |
| 这号具体哪天注册 | ❌ 不能 | 19 位 uid 用 `uid>>32`；老号只能查自己 |
| 这号是不是买的/老号新用 | ⚠️ 部分能 | short_id 小但 uid 是 19 位 → 异常 |

你自己：`short_id=2200692998`（22 亿），`uid=<UID>`（16 位），`register_time=1553135293`（2019-03-21）。short_id 落在 11 位 uid 组（2016-2019）的 p75 附近，和真实注册年份对得上。

---

## 二、媒体下载

### 2.1 总原则

**CDN 直链裸下，不需要 cookie，不需要任何请求头（`User-Agent: Mozilla/5.0` 就够）。** 实测带 cookie 与不带 cookie，字节数完全相同。

**签名必须原样使用。** 签名串在 query 里（`x-signature` + `x-expires` + `lk3s`），任何改动都 403。不能自己拼 URL。

```
✅ curl -O 'https://p9-sign.douyinpic.com/tos-cn-i-0629/xxx~tplv-dy-aweme-images:q75.webp?lk3s=...&x-expires=1796212800&x-signature=...'
❌ 改 x-signature 一位        → 403
❌ 删 x-signature             → 403
❌ 删 x-expires               → 403
❌ x-expires 改成 2000 或 2099 → 403
❌ 裸 uri 拼 https://p3.douyinpic.com/<uri> → 400 Bad Request
```

过期时间：**视频封面/图片 14 天**（实测 `x-expires=1796212800` = 2026-12-02 20:00），**表情包有效期 1 年**（`x-expires=1826542202` = 2027-11-18）。过期就重新调接口拿新 URL。

### 2.2 表情包（最好拿，一次整套）

```
GET https://aweme.snssdk.com/aweme/v1/im/resources/list/aggregation/?aid=1128
Cookie: <你的 cookie>
```

返回 11 个区块：`store_resources` / `interactive_resources` / `xmoji_list` / `emoticon_data` / `stickers` / `recommend_resources` / `error_scenes` / `banner` / `hot_keywords` / `avatar_emoji_list` / `custom_sticker_page_list`。

`store_resources[]` 每个表情包：

| 字段 | 说明 |
|---|---|
| `id` / `id_str` | 包 id |
| `display_name` | 包名（如「线条小狗第7弹」） |
| `icon_url` | 封面图，webp 360x360 |
| **`resource_url`** | **整包 zip 直链** |
| `author` | `{sec_uid, name, description, avatar_url}` |
| `copyright` / `sticker_type` / `activity_schema` | 杂项 |

**`resource_url` 直接就是 zip**，裸下即得：

```bash
curl -o 线条小狗第7弹.zip 'https://lf26-faceu-file-sign.bytecdn.com/tos-cn-v-436d67/01cd368b...?biz_tag=aweme_im&s=im_122&sc=file&x-expires=1826542202&x-signature=...'
unzip 线条小狗第7弹.zip
```

实测「线条小狗第7弹」646,586 B，「敷衍熊」1,499,806 B。解压后 49 个文件：

```
<package_id>/static/<sticker_id>.png   24 个（静态图）
<package_id>/animate/<sticker_id>.gif  24 个（动图）
<package_id>/xxx.json                  1 个（元数据）
```

**一次就把整套静态 + 动图全拿到。**

单个表情在 `stickers.resources[0].stickers[]`：

| 字段 | 说明 |
|---|---|
| `id` / `display_name` / `width` / `height` | 基础 |
| `static_type` / `static_url{uri,url_list}` | 静态图（webp） |
| `animate_type` / `animate_url{uri,url_list}` | 动图（webp） |

`static_url.url_list[0]` 裸下 200，3452 B webp。

**一个有意思的点**：`stickers.resources[0].id == -<UID> == -uid`。这个包是「我的自定义表情」，id 就是你的 uid 取负。要查别人的自定义表情包，把 uid 取负——但接口只返自己的，这个 id 只是标记。

表情图的签名绑定 `resize` 参数：`resize:0:0` 有效，改 360:360 / 720:720 / 1080:1080 全 403。去 query 也 403。要别的尺寸只能重新调接口。

### 2.3 聊天里的图片

消息类型 `IMAGE`（14，新）/ `IMAGE`（3，旧）对应内容类 `OnlyPictureContent`：

```
smali32/com/ss/android/ugc/aweme/im/sdk/chat/model/OnlyPictureContent.smali
  resource_url:LX/15pg;     → {"uri": "...", "url_list": ["https://...", ...]}
  local_path / compress_path / cover_width / cover_height / mime / send_raw
```

拿 `resource_url.url_list[0]` 直连下载。图片 CDN 通常是 `p3-sign.douyinpic.com` / `p9-sign.douyinpic.com`，签名同上，14 天。

`SharePictureContent` / `StoryPictureContent` / `ExchangePictureContent` 是同族变体，字段大同小异。

### 2.4 聊天里的视频封面

两条路：

**路 A：分享视频卡片（最常用）**

`ShareAwemeContent`（`smali32/.../im/sdk/chat/model/ShareAwemeContent.smali`）：

```
cover_url:LX/15pg;        ← 封面，直接用
content_thumb:LX/15pg;    ← 缩略图
mask_url:LX/15pg;
itemId:String;            ← = aweme_id
long_video_info:LX/15Hd;
profile_uid / profile_sec_uid
```

卡片里就有 `cover_url.url_list`，直接下。

**路 B：只有 itemId（aweme_id），没有 URL**

```
GET https://aweme.snssdk.com/aweme/v1/aweme/detail/?aid=1128&aweme_id=<itemId>
```

实测 `sc=0`，返回 `aweme_detail.video` 里全都有：

| 字段 | URL 数 | uri 前缀 |
|---|---|---|
| `cover` | 3 | `tos-cn-i-dy/...` |
| `dynamic_cover` | 3 | 同 cover 的 uri（动图版） |
| `origin_cover` | 3 | `tos-cn-p-0015/...`（原图，最高清） |
| `play_addr` / `play_addr_h264` / `download_addr` | 各 4 | `v0300fg...` |
| `bit_rate` | 3 档 | 各档码率 |

**要最高清封面取 `origin_cover.url_list[0]`。**

备选接口：`/aweme/v1/multi/aweme/detail/` → sc=0 但**没有封面**；`/aweme/v1/web/aweme/detail/` → sc=1 失败。只认 `/aweme/v1/aweme/detail/`。

**路 C：故事视频（StickerVideo）**

`StoryVideoContent`：

```
poster:EncryptUrlModel;    ← 封面（继承 UrlModel，含 origin_url_list/large_url_list/medium_url_list/thumb_url_list/still_url_list/long_url_list/oid/md5/skey）
video:EncryptedVideoContent;  ← {is_new_encrypt, vid, tkey, skey, md5, caption_status}
inline_pic / inline_sign / item_id / md5 / width / height / duration / use_origin_video / is_aigc
```

`EncryptUrlModel` 有多档尺寸，**要最清晰取 `origin_url_list[0]`**，要省流量取 `thumb_url_list[0]`。

### 2.5 语音

`AudioContent`（`smali32/.../im/sdk/chat/model/AudioContent.smali`）：

```
resource_url:LX/15pg;   ← 音频直链
md5 / duration / voice_wave / audio_content_type / ai_audio_text
```

普通语音：`resource_url.url_list[0]` 直下（通常是 `v*-cold.douyinvod.com` 或 `p*-sign` 系）。

**加密语音**（`EncryptAudioNewContent` extends AudioContent）：

```
skey / tkey / expire_time
```

要换播放地址：

```
GET https://aweme.snssdk.com/aweme/v1/im/message/audio_play_url/?aid=1128&tos_key=<tkey>
```

`tos_key` 传的是 **`tkey`**，不是 `uri`。证据：调用点 `smali32/X/15Il.smali:957` 传 `EncryptAudioNewContent.LJJJLZIJ()`，而这个 getter 的实现就是 `iget-object v0 → tkey`。

响应 `LX/03Ay`：`url_list` / `expire_time`。

**注意**：这个接口裸打（不带真 tkey）只回 `{"status_code":5,"status_msg":"参数不合法"}`，且从 REST 侧拿不到消息内容，所以**只有你手上有真实的 `tkey`（从客户端解出的消息体里）才能用**。同族的 `maya/story/video_play_url/`（`tos_key` → `LX/15Iz{err_no,message,err_tips,data}`）同理。

### 2.6 下载脚本

```bash
# 视频封面（最高清）
curl -O "$(echo "$json" | jq -r '.aweme_detail.video.origin_cover.url_list[0]')"

# 表情包整套
curl -O "$(curl -s 'https://aweme.snssdk.com/aweme/v1/im/resources/list/aggregation/?aid=1128' \
  -H "Cookie: $COOKIE" | jq -r '.store_resources[0].resource_url')"
```

`/sdcard/Download/DSH-Go/douyin-im-re/media_dl.py` 一次搞定三类，用法：

```bash
python3 media_dl.py --cookie c6.txt --stickers          # 全部表情包 zip
python3 media_dl.py --cookie c6.txt --aweme 7706007575518935657   # 视频 4 种封面
python3 media_dl.py --url 'https://p9-sign.douyinpic.com/...'     # 任意 CDN 直链
```

### 2.7 拿不到的

| 想要 | 状态 | 原因 |
|---|---|---|
| 聊天记录里的图片/视频原始 URL | ❌ REST 拿不到 | `/aweme/v1/im/message/info/other` → `url doesn't match`，消息体在 protobuf 网关，需要合法 im_token |
| 加密语音播放地址 | ⚠️ 有接口但需真 tkey | `audio_play_url` 只认真实 `tkey`，tkey 在消息体里 |
| 别人聊天里的媒体 | ❌ | 消息体接口不接受 conversation_id 参数绕过身份 |
| 改表情包尺寸 | ❌ 403 | 签名绑定 `resize` 参数 |
| 长期有效的直链 | ❌ | 封面 14 天，表情 1 年，过期重新拉 |

---

## 三、一句话总结

**short_id 是注册序号不是时间戳**：能分年代（亿级=2017-19，百亿级=2024+），不能算日期（R²=0.0078）。要精确注册时间，19 位 uid 用 `uid>>32`，老号查不到。

**媒体全是裸链**：不用 cookie，签名原样抄，14 天过期，表情包直接给 zip。
