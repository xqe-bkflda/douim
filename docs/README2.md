# 抖音 App 端 IM / 资料 接口逆向（base.apk 2026-11-12 / 57 dex）

目标：`/sdcard/Download/DSH-Go/base.apk`  md5 `d738641622d786e3441b743fd811aa4e`
反汇编：`/root/workspace/bx/smali{3,14,15,20,21,30,31,32,36,46,47,50}/`

六项需求全部落到具体接口 + 字段号，下面每一项都标了来源文件行号。

---

## 0. 一句话总表

| 需求 | 接口 | 方法 | 关键点 |
|---|---|---|---|
| 改名字 | `/aweme/v1/commit/user/` | POST form | `nickname` + `uid`，表单 `FieldMap` |
| 改头像 | `/aweme/v1/upload/image/` → `/aweme/v1/commit/user/` | POST 两步 | `avatar_uri` + `avatar_origin_uri` |
| 发语音 | `im/message/send`（IM 信封）| POST protobuf | `msg_type=17`，先 `GetUploadToken` |
| 表情类型 | `im/resources/emoji/` 等 | GET | `display_name` 就是 `[赞]` |
| 下语音 | `resource_url.url_list` | GET 直连 | 无专用 API，走 CDN |
| 下图片 | `resource_url.url_list` | GET 直连 | 同上 |
| 下视频 | `vid` + `tkey`/`skey` | GET 直连 | 加密视频走 `EncryptedVideoContent` |

---

## ① 改名字 / 改资料

### 接口定义（实测）

`smali20/com/ss/android/ugc/aweme/profile/api/EditUserApi$UserUpdateApi.smali`

```java
POST  FormUrlEncoded
@Url String url                        // 传 https://aweme.snssdk.com/aweme/v1/commit/user/
@FieldMap Map<String,String> fields
→ Call<UserResponse>
```

URL 常量在 `smali20/X/0kZD.smali:44`：
```
https://aweme.snssdk.com/aweme/v1/commit/user/
```

### 表单字段（`smali20/X/0kYC.smali` 的 `LIZ()Ljava/util/Map;` 实测）

| 键 | 说明 | 来源常量 |
|---|---|---|
| `uid` | 当前登录 uid，**自动注入** | `0kZD.smali:389` |
| `nickname` | 新昵称 | `0kYC` |
| `nickname_edit_method` | 改昵称来源标记 | `0kYC` |
| `signature` | 签名 | `0kYC` |
| `signature_edit_method` | 改签名来源标记 | `0kYC` |
| `gender` | 性别 | `0kYC` |
| `birthday` | 生日 | `0kYC` |
| `birthday_hide_level` | 生日隐藏级别（int） | `0kYC` |
| `unique_id` | 抖音号 | `0kYC:246` |
| `avatar_uri` | 头像 uri（上传后拿到的） | `0kYC:291` |
| `avatar_origin_uri` | 头像原图 uri | `0kYC:297` |
| `school_name` / `college_name` / `enroll_year` / `poi_id` | 教育/地点 | `0kYC` |

### 自动注入的两个字段（`smali20/X/0kZD.smali:355-470`）

```java
map.put("uid", IAccountUserService.getCurUserId());
map.putall(你的字段);
map.put("is_vcd", IVcdService.isEnabled() ? "1" : "0");
map.put("collection_tab_to_cards", "0");
```

**只改名字最小请求**：
```
POST https://aweme.snssdk.com/aweme/v1/commit/user/
Content-Type: application/x-www-form-urlencoded

uid=<uid>&nickname=<新名字>&is_vcd=0&collection_tab_to_cards=0
```

返回 `UserResponse.user` 是完整用户对象；`profile_completion` 字段会被加进比较集合里做本地 diff（`0kZD.smali:526`）。

---

## ② 改头像（两步）

### 第一步：上传图片拿 uri

端点常量（`smali20/X/0kG6.smali:73`、`smali36/.../app/api/Api.smali:95`）：
```
https://<API_HOST_I_SNSSDK>/aweme/v1/upload/image/
```
宿主取 `AppContextManager.getApiHost().API_HOST_I_SNSSDK`。

上传走 multipart `file`，返回里的 `uri` 就是第二步要的 `avatar_uri`。
另有 `/aweme/v1/upload/authkey/`（上传鉴权 key）在 `classes20` / `classes52`。

### 第二步：提交

```
POST /aweme/v1/commit/user/
avatar_uri=<第一步的 uri>
avatar_origin_uri=<原图 uri>
uid=<uid>
```

`avatar_origin_uri` 是可选的，但**只有 `avatar_uri` 非空时才一起发**（`0kYC.smali:291-300` 的嵌套判断）。

### 头像数据结构

`smali20/com/ss/android/ugc/aweme/profile/model/AvatarUri.smali`：
```json
{
  "uri": "tos-cn-...",
  "url_list": ["https://p3.douyinpic.com/..."],
  "secure_frame_uri": "...",
  "update_avatar_extra_param": {}
}
```

### 隐私头像另有一条

`smali20/.../api/BuildImageUrLApi$RealApi.smali`：
```
GET /aweme/privacy/build_privacy_image/
    ?uri=&appid=&format=&tpl=&image_expire_second=
```

---

## ③ 发语音

### 消息类型（`smali47/com/bytedance/im/core/proto/MessageType.smali` 实测数值）

```
 3  LEGACY_MESSAGE_TYPE_IMAGE
 4  LEGACY_MESSAGE_TYPE_AUDIO
 5  LEGACY_MESSAGE_TYPE_VIDEO
 6  LEGACY_MESSAGE_TYPE_EMOJI
 7  LEGACY_MESSAGE_TYPE_FILE
 8  LEGACY_MESSAGE_TYPE_TEXT
12  MESSAGE_TYPE_TEXT
13  MESSAGE_TYPE_STICKER      ← 表情
14  MESSAGE_TYPE_IMAGE
15  MESSAGE_TYPE_VIDEO
16  MESSAGE_TYPE_FILE
17  MESSAGE_TYPE_AUDIO        ← 语音用这个
21  MESSAGE_TYPE_GSDK_AUDIO
10012 MESSAGE_TYPE_CUSTOM
10013 MESSAGE_TYPE_CUSTOM_P2P
10014 MESSAGE_TYPE_VIDEO_V2
```

### 发送接口

```
POST https://imapi.snssdk.com/v1/message/send
```
（路径常量 `smali47/X/1WQa.smali:58`，且该路径在 host 覆写集合里）

### 语音消息体（`smali32/com/ss/android/ugc/aweme/im/sdk/chat/model/AudioContent.smali`）

```json
{
  "resource_url": {          // LX/15pg extends UrlModel
      "uri":  "tos-cn-...",
      "url_list": ["https://..."]
  },
  "md5":                "文件 md5",
  "duration":           毫秒数,
  "voice_wave":         [波形采样数组],
  "audio_content_type": "类型标记",
  "ai_audio_text":      "AI 转写文本（可空）"
}
```
字段号来自 `SerializedName`：`resource_url` / `md5` / `duration` / `voice_wave` / `audio_content_type` / `ai_audio_text`。

### 加密语音（`EncryptAudioNewContent`）

```json
{ "skey": "...", "tkey": "...", "expire_time": 0 }
```
新的端到端加密路径；`tkey`/`skey` 服务端下发，有时效。

### 上传流程：先拿 token

IM 媒体上传不是直接 POST 文件，是先走 protobuf 的 `GetUploadTokenRequestBody` / `GetUploadTokenResponseBody`（`smali47/com/bytedance/im/core/proto/`），拿到 TOS 上传凭证再传。

```
im/upload/config/v2          ← 上传配置（classes47.dex 字面量）
```

### 语音转文字（顺带）

`smali32/com/ss/android/ugc/aweme/im/business/chat/feature/audio/AudioToTextApi.smali`：
```
POST im/message/audio/recognition/
Content-Type: application/json; charset=utf-8
Body: LX/15N3
```

---

## ④ 所有表情类型

### 名字怎么来的（这是关键）

`smali30/com/ss/android/ugc/aweme/emoji/smallemoji/online/model/OnlineSmallEmoji.smali`：

```json
{
  "uri":               "表情资源 uri",
  "display_name":      "赞",              ← 注意：不带方括号
  "display_name_lang": {"zh": "赞", "en": "like"},
  "width": 0, "height": 0,
  "hide": 0,
  "show_name": "...",
  "is_system_emoji": 0/1,
  "time_limited": 0/1,
  "start_timestamp": 0,
  "end_timestamp": 0,
  "visible_appid": [1128, ...]
}
```

**`[赞]` 里的方括号是客户端加的，不是服务端字段。**
反证在 `smali30/X/11BE.smali` 的 `LJII(String)`：
```java
new Regex("[\\[\\]]").replace(input, "")   // 先去掉方括号
map.get(stripped)                          // 再查 display_name -> 资源
```
所以文本里的 `[赞]`、`[笑哭]` 对应 `display_name` = `赞`、`笑哭`。

### 实测提取到的全部 143 个表情名

直接从 `classes30.dex`（表情面板所在 dex）的 UTF-16 字符串表扒的：

```
[一头乱麻] [不你不想] [不是吧] [不看] [举手] [九转大肠] [你不大行] [做鬼脸]
[冷漠] [凋谢] [击掌] [加鸡腿] [发] [发呆] [发怒] [可怜] [叹气] [吃瓜群众]
[吐舌] [吐血] [呆无辜] [呲牙] [咒骂] [咖啡] [哈欠] [哭哭] [啤酒] [嘴唇]
[嘿哈] [噢买尬] [囧] [困] [坏笑] [大哭] [大笑] [太阳] [奸笑] [好开心]
[委屈] [宕机] [害羞] [小心心] [尬笑] [尴尬流汗] [屎] [巧克力] [平安果]
[庆祝] [弱] [强] [强壮] [得意] [微笑] [心碎] [快哭了] [思考] [恐惧]
[悠闲] [惊喜] [惊恐] [愉快] [感谢] [愤怒] [憨笑] [懵] [我想静静] [戒指]
[戳手手] [扎心] [打脸] [抓狂] [抠鼻] [抱抱你] [抱拳] [拳头] [捂脸]
[握手] [握爪] [摊手] [摸头] [撇嘴] [撒花] [擦汗] [斜眼] [无语流汗]
[暗中观察] [月亮] [机智] [棒棒糖] [比心] [气球] [求机位3] [泣不成声]
[泪奔] [派对] [流泪] [灵机一动] [炸弹] [点赞] [烟花] [热化了] [爱心]
[爱心手] [玫瑰] [白眼] [皱眉] [看] [眼含热泪] [石化] [碰拳] [礼物] [福]
[笑哭] [纸飞机] [给力] [给跪了] [绝] [绝望的凝视] [翻白眼] [耶] [胜利]
[胡瓜] [脸红] [苦涩] [蕉绿] [蛋糕] [衰] [裂开] [西瓜] [赞] [躺平] [送心]
[送花] [逞强落泪] [鄙视] [锦鲤] [闭嘴] [阴险] [难过] [雪花] [震惊]
[黑脸] [鼓掌] [龇牙]
```

（`[位置][图片][视频][语音][私信][群聊][中奖][抽奖][红包][表情]` 这类是富文本占位符，不是表情，已剔除）

### 表情接口全套（`smali30/X/115V.smali`、`114H`、`11Nf` 实测）

| 方法 | 端点 | 用途 |
|---|---|---|
| GET | `im/resources/` | 通用资源，参数 `resource_type` |
| GET | `im/resources/emoji/` | 小表情全量（`display_name` 就在这） |
| GET | `im/resources/sticker/list/` | 自己的贴纸 |
| GET | `im/resources/sticker/list/page/` | 分页，参数 `cursor` `page_size` |
| GET | `im/resources/sticker/get/` | 单个贴纸 |
| GET | `im/resources/sticker/existed/` | 是否已存在 |
| GET | `im/resources/sticker/top/` | 置顶 |
| GET | `im/resources/similar/` | 相似表情 |
| GET | `im/resources/emoticon/trending/` | 热门表情 |
| GET | `im/resources/vocabs/` | 搜索词库 |
| GET | `im/resources/xmoji/list/` | xmoji 列表 |
| GET | `im/resources/avatar_emoji/list/` | 头像表情 |
| GET | `im/resources/avatar_emoji/get/` | 单个头像表情 |
| POST | `im/resources/sticker/collect/` | 收藏（`action`/`sticker_ids`/`sticker_type`/`sticker_info_source`） |
| POST | `im/resources/sticker/create/` | 创建（`hash`/`animate_uri`/`static_uri`/`animate_type`/`static_type`/`width`/`height`/`sticker_info_source`/`favorite`） |
| POST | `im/resources/sticker/upload/` | 上传 |
| POST | `im/resources/sticker/batchcreate/` | 批量创建 |
| POST | `im/resources/xmoji/upload/face_image/` | xmoji 人脸图 |
| POST | `im/resources/xmoji/delete/` | 删 xmoji |
| GET | `im_communication/dirty_word_check/` | 脏词检查 |
| GET | `im_communication/aigc/sticker/get/` | AI 表情 |
| POST | `im_communication/aigc/sticker/batch_create/` | AI 批量建 |
| POST | `im_communication/aigc/face_image/upload/` | AI 人脸图 |
| POST | `/aweme/v1/im/resources/face_swap_sticker/detect/` | 换脸检测 |
| GET | `aweme/v1/im/resources/emoticon/search/` | GIF 表情搜索 |
| GET | `/aweme/v1/social/emoticon/recommend/` | 评论表情推荐 |
| POST | `/aweme/v1/im/resources/gagas_sticker/create/` | Gagas 表情创建 |
| GET | `/aweme/v1/im/resources/gagas_sticker/collection/` | Gagas 收藏列表 |

### 本地缓存与版本

`EmojiResHelper`（`smali30/.../smallemoji/utils/`）：
- SharedPreferences 键：`key_small_emoji_resource_id`（版本号，int）
- `key_system_small_emoji_loading_time`（加载耗时）
- 版本不一致会打 `[AnimationSmallEmojiManager] 小表情版本号未对齐`
- 走 `local_emoji` / `online_emoji` 两套 adapter，`source` + `md5` + `preload_state` 上报

---

## ⑤⑥ 下载语音 / 图片 / 视频

**没有下载专用 API。** 三类资源都靠消息体里的 `url_list` 直连 CDN，`uri` 只是 TOS 内部路径。

### 语音

`AudioContent.resource_url`（`LX/15pg` 继承 `UrlModel`）：
```json
"resource_url": {
   "uri": "tos-cn-i-.../xxx",
   "url_list": ["https://p3-sign.douyinpic.com/...", "https://p9-..."]
}
```
取 `url_list[0]`，带 `Range` 头直接 GET 二进制即可。
加密语音要先拿 `skey`/`tkey` 解密，`expire_time` 过了要重新拉。

### 图片

`OnlyPictureContent`（`smali32/.../chat/model/`）：
```json
{
  "resource_url": { "uri": "...", "url_list": [...] },
  "local_path":   "...",
  "compress_path":"...",
  "mime":         "image/jpeg",
  "cover_width":  0,
  "cover_height": 0,
  "send_raw":     0,
  "android_filter_min_version": 0
}
```

### 视频

`EncryptedVideoContent`：
```json
{
  "vid":  "v0200fg...",
  "tkey": "...",
  "skey": "...",
  "md5":  "...",
  "is_new_encrypt": 0,
  "caption_status": 0
}
```
视频不走 `url_list`，拿 `vid` 去播放地址接口换 `url_list`（`/aweme/v1/play/` 或 `aweme/v1/multi/aweme/detail/`）。
加密视频 `is_new_encrypt=1` 时用 `tkey`/`skey` 做 AES 解密。

### 通用 UrlModel

`url_list` 是数组，多个 CDN 备选，按顺序失败重试。
`uri` 是 TOS 对象名，拼 `https://<bucket>.tos-cn-....bytecdntp.com/<uri>` 也能取。

---

## 附：改资料相关的其他接口

| 端点 | 用途 | 来源 |
|---|---|---|
| `/aweme/v1/user/profile/self/` | 拉自己资料 | classes16 |
| `/aweme/v1/user/profile/other/` | 拉别人资料 | classes16/44 |
| `/aweme/v1/user/set/settings/` | 用户设置 | classes15 |
| `/aweme/v1/user/sync/key/` | 资料同步 key | classes15 |
| `/aweme/v1/upload/authkey/` | 上传鉴权 | classes20/52 |
| `//user/profile/edit/nickname/protect` | 昵称保护 | classes20 |
| `/aweme/v1/commit/follow/user/` | 关注 | classes15/16 |

---

## 文件

- `README.md` 本文件
- `fieldmap_im.tsv` 六项需求字段号速查
- `emoji_names.txt` 143 个表情名（纯文本，一行一个）
- `probe_profile.py` 改昵称/头像的可跑探测脚本
