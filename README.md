# 抖IM · DouIM

> 抖音私信的第三方 Android 客户端。接 DSH 或外部 API 做 AI 代聊，带防撤回、账号资料查询、卡片发包。
>
> **v3.5.26** · 纯 aapt2 + javac 构建，零第三方依赖

---

## 界面

| 仪表盘 | 聊天 |
|---|---|
| ![仪表盘](docs/screenshots/01-dashboard.jpg) | ![聊天](docs/screenshots/02-chat.jpg) |

| 发送 | 日志 |
|---|---|
| ![发送](docs/screenshots/03-send.jpg) | ![日志](docs/screenshots/04-log.jpg) |

| 设置 |
|---|
| ![设置](docs/screenshots/05-settings.jpg) |

界面是一套自己画的设计系统（`Palette` / `Squircle` / `Dock` / `Ic`），
没有引 Compose、AndroidX 或任何 UI 库：

- **表面四级** —— page / card / block / inset，层次靠「亮一档」，
  不用描边、不用投影、不用半透明叠半透明
- **超椭圆圆角** —— 四个角按参数方程采样，再用「过中点的二次贝塞尔」抹平，
  接缝处一阶连续（`Path.addRoundRect` 的圆弧在接缝处会折一下，看得出来）
- **底部导航** —— 选中托板用 Overshoot 弹性滑过去，图标和标签颜色按位置插值，
  不是到位瞬间跳色；支持按住拖动跟手、甩动吸附
- **按下去不缩放** —— 只铺一层 10% 墨色（FlClash 的 `PressLook.ink`），
  整块缩小再弹回来那套是游戏语汇，不适合系统控件
- **配色是一套蓝** —— 种子色只出现在「选中 / 开启 / 出错 / 唯一主操作」上，
  表面一律压成低彩度近灰

设计参数大量参考了 [FlClash](https://github.com/chen08209/FlClash) 的
`prism_ui`（表面四级、超椭圆圆角、字阶、dock 的弹簧参数、折线图的高斯模糊
与 Catmull-Rom 斜率钳制）。

---

## 想接 DSH？先装插件

App 自己**不会**调用模型。要让它接上 DSH 做 AI 代聊，需要装一个 DSH 插件：

### 👉 [xqe-bkflda/douyinIM_for_dsh](https://github.com/xqe-bkflda/douyinIM_for_dsh)

```bash
# 1. 插件目录放进 dsh-go
cp -r douyinIM_for_dsh ~/.dsh/dsh-go/plugins/local-douyin-im

# 2. 装进 web profile
dsh plugin --profile web add ~/.dsh/dsh-go/plugins/local-douyin-im

# 3. 重启引擎
```

装好之后：

- DSH 的「插件」页会出现一张 **抖音IM 代聊** 卡片
- 面板能看到 App 连接状态、代聊轮次、收件箱、用的哪个模型
- 每个抖音会话会自动映射一条 DSH 会话，直接跟那条会话说话就行

**如果你只装了插件、没装这个 App**，插件会自动把 APK 下到
`/sdcard/Download/DSH-Go/` 并提示你安装。

> 两者是**配对**关系：
> ```
> 抖音 ←→ 抖IM App（跑 IM 协议）←→ 127.0.0.1:8791 ←→ 插件 ←→ DSH
> ```
> 只装一个都跑不起来。

### 不想用 DSH 也行

设置里可以切成**外部 API 模式**，填任意 OpenAI 兼容的地址和 key，
这时候**不需要**插件 —— App 自己会调那个 API。

---

## 功能

### 代聊

- **两种后端**：本机 DSH（默认）或任意 OpenAI 兼容的外部 API
  （切换后需要重启 App —— 后端在引擎启动那一刻就固化进配置了）
- 智能限速 —— 按群的聊天节律自动调节回复间隔，降低风控概率
- 分段回复 —— 模型可以用 `[fd]` 把一条拆成几条发
- 蓝字回复 —— AI 的回复渲染成蓝色气泡（开启时会自动关掉气泡，两者会打架）
- 读通知 —— 抖音一推通知就去拉那个会话，平时完全不请求
- 白名单 / 黑名单，按 `conversation_id` 过滤
- **隐藏会话** —— 纯本地过滤，聊天列表里不显示某个人，
  不取关不拉黑，服务端完全不知道，设置里可一键恢复
- **只填人设的提示词** —— 输入框里只写「你是什么样的人、怎么说话」，
  聊天记录格式、`{{now}}`、@ 语法、卡片协议全部由引擎自己拼，
  不怕改坏人设以外的部分

### 防撤回

服务端会把撤回过的消息改写成 `{"recalled":true}` 空壳下发，本地原文就没了。

这个 App 在每条消息第一次读到时就记进原文表，**并落盘到 `files/archive/orig.txt`**。
之后哪怕服务端只回来空壳，也能把原文顶回去 —— 重启、杀进程、甚至群解散之后都还在。

撤回的图片照样显示（`rawKeep` 里 `resource_url` 和 `skey` 是全的，图能解密出来）。

### 悄悄看

有些消息对方发出来，本意就是让你「看不到」。这些都能看：

- **已被撤回的消息** —— 需要软件在后台运行（收到时就先把原文存下来）
- **别人分享的视频封面** —— 哪怕那个视频已经不可见了，封面还在
- **别人发的卡片的 JSON** —— 原始结构直接摊开
- **以图换图** —— 不用真拿图去换，直接看
- **交换位置** —— 不用真交换位置，直接看对方的位置卡片
- **默契问答** —— 直接查看那张卡片的 JSON，原文就在里面
- **仅看一次的消息** —— 看过一次也还能翻出来

交换位置（对方的位置卡片 + 解出来的卡片 JSON）：

| 位置卡片 | 卡片 JSON |
|---|---|
| ![交换位置](docs/screenshots/06-change-view-map.jpg) | ![卡片JSON](docs/screenshots/07-change-view-json.jpg) |

### 资料查询

| 能查 | 说明 |
|---|---|
| **加好友时间** | 会话建立时间（`ConversationCoreInfo.create_time`） |
| **对方注册时间** | 从 uid 推断年代（519 个真实样本拟合，见 `docs/`） |
| **群创建时间** | 群聊的 `create_time` |
| 归属地 | `store_region` 字段，ISO 3166-2:CN 格式 |
| 头像 / 昵称 / 抖音号 | IM 通道 + App 侧双路兜底 |
| 在线状态 | `cmd 20034 friend_online` |
| 未读数 | `cmd 2030 client/unread_count` |

### 发数据包

发卡页可以直接发任意抖音 IM 卡片，JSON 可手动改：

- 文本、图片、表情、视频、直播、音乐、链接、商品、Poi、榜单、优惠券
- 引用回复（`ref_msg_info`，field 11）
- @ 人（`richTextInfos` + `mentioned_users`）
- 原生图片 / 文件 / 视频上传（走抖音自己的 TOS 通道，不是外部图床）

### 其他

- **本地消息缓存** —— 会话和消息落盘，群解散了也能翻记录（手动退群的不保留）
- **全屏看图** —— 点图片进全屏，双指缩放、拖动漫游、双击切换、下滑关闭、存相册
- **图片解密** —— 抖音私信图片是 AES-256-GCM 密文，密钥是消息里的 `skey`，本地解密
- **多引擎混合轮询** —— 全局流 + 逐会话扫描 + 焦点探针，按流量成本分级

---

## 安装

```bash
# 直接装 v3.5.26
adb install douim-v3.5.26.apk
```

或者把 APK 传到手机上点安装。

要求：Android 5.0（API 21）以上。

---

## 自己编译

这个项目**不用 Gradle**，只用 Android SDK 的三件套：`aapt2` / `javac` / `d8`。
好处是没有依赖地狱，改一行代码几秒钟就出包；代价是要自己配一下 SDK 路径。

```bash
# 1. 准备 SDK
#    aapt2 / zipalign / apksigner 在 PATH 里
#    android.jar（javac 用）
#    d8.jar（dex 用）

# 2. 改 env.sh 指向你的路径
export ANDROID_JAR=/path/to/android.jar
export ANDROID_D8=/path/to/d8.jar
export ANDROID_AAPT2=aapt2
export ANDROID_ZIPALIGN=zipalign
export ANDROID_APKSIGNER=apksigner
export ANDROID_KS=/path/to/debug.keystore
export ANDROID_MIN_SDK=21
export ANDROID_TARGET_SDK=34

# 3. 编
bash build.sh
```

`build.sh` 的六步：`aapt2 compile` → `aapt2 link` → `javac` → `d8` →
`package + zipalign` → `apksigner sign`。

> 一个坑：`aapt2` 的版本必须能读你那份 `android.jar` 的资源表。
> 如果报 `entry offsets overlap actual entry data`，说明 aapt2 太老或
> jar 太新，换一份匹配的（或像本项目一样，link 阶段单独用 `framework-res.apk`）。

---

## 架构

```
app/src/com/douyin/im/
├── MainActivity.java      主壳：五页 + 底部胶囊导航 + 左右滑
├── ImClient.java          抖音 Web IM 直连（protobuf over HTTP）
├── AutoReply.java         代聊引擎：轮询 / 限速 / 撤回 / 白黑名单
├── LocalApi.java          本地 HTTP 接口，给 dsh / astrbot 插件用
├── Archive.java           本地存档：会话、消息、防撤回原文
├── Cards.java             卡片消息模板库
├── MsgCard.java           消息 → 人看得懂的卡片
├── Palette.java           设计令牌：表面四级 / 字阶 / 圆角阶梯 / 配色
├── Squircle.java          超椭圆圆角（参数方程采样 + 过中点二次贝塞尔）
├── Glass.java             表面绘制：按 kind 填分层色 + 超椭圆，去掉了取样/折射
├── Dock.java              底部导航：弹性托板 + 颜色插值 + 拖动吸附
├── Segment.java           分段控件：实心滑块滑动切换
├── Switch.java            iOS 规格开关
├── Spark.java             迷你折线（高斯模糊 + Catmull-Rom，照 prism_ui）
├── Press.java             按下反馈：10% 墨色，不缩放
├── Ic.java                Canvas 线条图标库（20+ 个，不依赖字体）
├── Stats.java             消息计数落盘（今日 + 累计 + 每小时分布）
├── MediaCache.java        媒体缓存 + 加密原图解密
├── Uploader.java          原生媒体上传（TOS 通道 + AWS V4 签名）
├── ImageZoom.java         全屏看图
├── Heat.java              群聊节律统计
└── Page*.java             五个页面
```

### 协议层

抖音 Web IM 是 protobuf over HTTP，接口在 `imapi.douyin.com`。
所有 cmd 号都是读前端 JS + smali 实测出来的，不是猜的：

| cmd | path | 用途 |
|---|---|---|
| 100 | `v1/message/send` | 发消息 |
| 200 | `v1/message/get_by_user` | 首屏全量 |
| 301 | `v1/message/get_by_conversation` | 会话内消息 |
| 605 | `v1/conversation/participants_list` | 群成员 |
| 901 | `v1/conversation/get_core_info` | 会话详情 |
| 2006 | `v1/conversation/list` | 会话列表 |
| 12048 | `v3/message/get_user_message` | 增量同步 |

两个容易踩的坑：

- **`limit` 上限是 50**。51 的时候 `status_code` 依然是 0、`msg` 还是 `OK`，但 body 只有 7 字节 —— 静默空。
- **`body`(field 8) 里装的不是业务 body**，而是一层 `RequestBody` 包装，真正的业务体在它的子字段里（`send_message_body=100`、`get_conversation_list_body=2006`…）。漏掉这层服务端回 `status_code=4 invalid request`。

### 本地接口

`LocalApi` 只 bind `127.0.0.1`，给 proot 里的 dsh / astrbot 插件用。

```
GET  /handshake              拿密钥（不校验 key，因为只有本机能连）
GET  /ping  /status  /convs  /msgs  /history  /inbox  /members
POST /send                   发消息（文本 / 卡片 / 引用 / @）
POST /sendmedia              发原生图片 / 文件 / 视频
POST /config                 改配置
```

所有请求带 `X-DouIM-Key`。密钥每个 App 实例随机生成，存在 sp 里，
`/handshake` 时交给插件，设置页可以随时「换一把」。

---

## 关于本仓库

这份代码是**协议研究 + 个人自用工具**，不是官方客户端。

逆向过程中整理的报告在 [`docs/`](docs/) 里，包含：

- 抖音 App 端 ByteIM 的 token 体系（结论：服务端签发，客户端只读盘）
- 引用消息的 `ReferenceInfo` 结构
- 合并转发卡片的三个 HTTP 接口 + `ShareMergeContent` 结构
- 图片 / 语音 / 视频 / 文件的完整上传链路（STS → Apply → Put → Commit）
- 私信图片的 AES-256-GCM 解密算法
- uid → 注册时间的推断方法（519 样本）

---

## License

仅供学习研究。使用本工具产生的任何后果由使用者自行承担。
