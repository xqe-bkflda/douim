# 抖IM · DouIM

> 抖音私信的第三方 Android 客户端。接 DSH 或外部 API 做 AI 代聊，带防撤回、资料查询、卡片发包。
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

| 设置 · 外部 API 模式 | 设置 · DSH 模式 |
|---|---|
| ![设置-外部API](docs/screenshots/05-settings.jpg) | ![设置-DSH](docs/screenshots/05-settings-dsh.jpg) |

登录页（一键登录 / 注入 Cookie）：

![登录页](docs/screenshots/13-login.jpg)

---

## 功能

**代聊**
- 两种后端：本机 DSH 或任意 OpenAI 兼容的外部 API（默认外部 API，切换后需重启 App）
- 智能限速、分段回复 `[fd]`、蓝字回复、读通知
- 白名单 / 黑名单、隐藏会话（纯本地，服务端不知情）
- 只填人设提示词，其余协议由引擎拼

**防撤回** —— 每条消息第一次读到就记原文并落盘，撤回后用原文顶回去；重启、杀进程都还在，图片照样显示。

**悄悄看** —— 已被撤回的消息（需后台运行）、别人分享的视频封面（视频不可见也能看）、卡片 JSON、以图换图、交换位置、默契问答、仅看一次消息。

交换位置（位置卡片 + 卡片 JSON）：

| 位置卡片 | 卡片 JSON |
|---|---|
| ![交换位置](docs/screenshots/06-change-view-map.jpg) | ![卡片JSON](docs/screenshots/07-change-view-json.jpg) |

以图换图（原图）：

![以图换图](docs/screenshots/08-origin-image.jpg)

默契问答（问 / 答）：

![默契问答](docs/screenshots/09-quiz-qa.jpg)

仅看一次消息：

![仅看一次](docs/screenshots/10-once-message.jpg)

资料查询 —— 加好友时间、对方注册时间、群创建时间、IP 归属地、头像 / 昵称 / 抖音号、在线状态、未读数。

单聊资料卡（IP 归属地）：

| 对话资料 |
|---|
| ![对话资料](docs/screenshots/11-profile-single.jpg) |

群聊资料卡：

| 群聊资料 |
|---|
| ![群聊资料](docs/screenshots/12-profile-group.jpg) |

**发数据包** —— 文本 / 图片 / 表情 / 视频 / 直播 / 音乐 / 链接 / 商品 / Poi / 榜单 / 优惠券，支持引用回复、@ 人、原生媒体上传。

**其他** —— 本地消息缓存、全屏看图、图片 AES-256-GCM 解密、多引擎混合轮询。

---

## 安装

去 [Releases](https://github.com/xqe-bkflda/douim/releases) 下最新的 APK，传到手机点安装。Android 5.0+。

---

## 关于风控 / 发消息失败（错误码 8610）

本 APP 不会导致账号封号或风控。如果出现发消息失败，日志里提示 `checkCode=2`，并带下面这段返回：

```
{"status_code":8610,"tips":"","status_msg":{"msg_type":2,"msg_content":{"tips":"","template":[]}},"decision_type":"","raw_check_code":2,"extra":"","decision_conf":"","popup_conf":"","identity_verification_decision":""}
```

这是错误码 **8610**。含义是被风控了，但和普通风控不同：

- 不会导致抖音 APP 端 / 抖音网页端任何功能无法使用
- 不会影响防撤回等功能
- 出现后建议关闭代聊功能，养号一天再开

---

## 接 DSH（可选）

App 自己不调模型。要用本机 DSH 代聊，需装配对插件
[xqe-bkflda/douyinIM_for_dsh](https://github.com/xqe-bkflda/douyinIM_for_dsh)：

```bash
cp -r douyinIM_for_dsh ~/.dsh/dsh-go/plugins/local-douyin-im
dsh plugin --profile web add ~/.dsh/dsh-go/plugins/local-douyin-im
# 重启引擎
```

链路：`抖音 ←→ 抖IM App ←→ 127.0.0.1:8791 ←→ 插件 ←→ DSH`，两者配对使用。
不想用 DSH 就在设置里切外部 API 模式，填任意 OpenAI 兼容地址和 key，不需要插件。

---

## 自己编译

不用 Gradle，只用 Android SDK 的 `aapt2` / `javac` / `d8`。配好 `env.sh` 里的 SDK 路径后：

```bash
bash build.sh
```

六步：`aapt2 compile` → `aapt2 link` → `javac` → `d8` → `package + zipalign` → `apksigner sign`。

> 坑：aapt2 版本要能读你的 `android.jar`，报 `entry offsets overlap actual entry data` 就是版本不匹配。

---

## 关于本仓库

协议研究 + 个人自用工具，非官方客户端。逆向报告在 [`docs/`](docs/)：
ByteIM token 体系、引用消息结构、合并转发卡片、上传链路、私信图片解密、uid → 注册时间推断等。

## License

仅供学习研究。使用本工具产生的任何后果由使用者自行承担。
