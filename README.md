> [!WARNING]
> **本项目不再更新。** 抖音更换了签名，如果出现「代聊 AI 在日志里能说话、抖音里却没看到消息」，就是这个问题。目前暂时没有解决办法；继续找签名机制太麻烦，没时间搞这种。
>
> **本次更新（v3.5.54）**：新增「导出聊天记录」和聊天页显示更多聊天类型，修复会话拉取上限为 50 的问题。作者账号里的会话不够多，这些功能**没有经过真实账号的完整测试**，只做了协议解析和样例验证。导出格式参考 [TeamBreakerr/douyin-chat-export](https://github.com/TeamBreakerr/douyin-chat-export)。

---

<div align="center">

<img src="app/res/mipmap-xxxhdpi/ic_launcher.png" width="112" alt="DouIM" />

# 抖IM · DouIM

**抖音私信的第三方 Android 客户端**

防撤回 - 无需交换获得交换图片 - ai代聊等

[![Release](https://img.shields.io/github/v/release/xqe-bkflda/douim?style=flat-square&label=release)](https://github.com/xqe-bkflda/douim/releases)
[![License](https://img.shields.io/github/license/xqe-bkflda/douim?style=flat-square)](LICENSE)
[![Android](https://img.shields.io/badge/Android-5.0%2B-3ddc84?style=flat-square&logo=android&logoColor=white)](#安装)
[![Downloads](https://img.shields.io/github/downloads/xqe-bkflda/douim/total?style=flat-square)](https://github.com/xqe-bkflda/doui/releases)
[![Build](https://img.shields.io/badge/build-aapt2%20%2B%20javac-8a2be2?style=flat-square)](#自己编译)

[下载](#安装) · [功能](#功能) · [协议逆向](#协议逆向研究) · [编译](#自己编译) 

</div>

---

## 它是什么

DouIM 是一个不依赖官方 App 的抖音私信客户端。它直接对接抖音的 IM 协议，把聊天、收发消息、会话资料这些事放回你自己手里，再往上加一层普通客户端没有的能力：**消息落盘、撤回可查、卡片可读、AI代聊**。

单 APK，无 Gradle，无第三方依赖，Android 5.0 起可用。

---

## 界面

<p align="center">
  <img src="docs/screenshots/01-dashboard.jpg" width="30%" alt="仪表盘" />
  <img src="docs/screenshots/02-chat.jpg" width="30%" alt="聊天" />
  <img src="docs/screenshots/03-send.jpg" width="30%" alt="发送" />
</p>

<p align="center">
  <img src="docs/screenshots/05-settings.jpg" width="30%" alt="设置 · 外部 API" />
  <img src="docs/screenshots/13-login.jpg" width="30%" alt="登录" />
  <img src="docs/screenshots/04-log.jpg" width="30%" alt="日志" />
</p>

---

## 功能

### 防撤回

每条消息**第一次读到**就把原文落盘，撤回后用原文顶回去。重启、杀进程都还在，图片照样显示。

### 悄悄看

- 已被撤回的消息（后台运行时持续抓取）
- 别人分享的视频封面（视频不可见也能看）
- 卡片 JSON 原文
- 以图换图的原图
- 交换位置的位置卡片与坐标
- 默契问答的答案
- 仅看一次消息

<p align="center">
  <img src="docs/screenshots/08-origin-image.jpg" width="24%" alt="以图换图" />
  <img src="docs/screenshots/06-change-view-map.jpg" width="24%" alt="交换位置" />
  <img src="docs/screenshots/07-change-view-json.jpg" width="24%" alt="卡片 JSON" />
  <img src="docs/screenshots/09-quiz-qa.jpg" width="24%" alt="默契问答" />
</p>

### 资料查询

加好友时间、对方注册时间、群创建时间、IP 归属地、头像 / 昵称 / 抖音号、在线状态、未读数。

<p align="center">
  <img src="docs/screenshots/11-profile-single.jpg" width="30%" alt="对话资料" />
  <img src="docs/screenshots/12-profile-group.jpg" width="30%" alt="群聊资料" />
</p>

### AI 代聊

两种后端，设置里一键切换：

- **抖音 AI 反代** — 免登录，直连抖音 AI 搜索，开箱即用
- **外部 API** — 任意 OpenAI 兼容地址与 key
- **本机 DSH** — 配对插件后走本地引擎（见下文）

支持智能限速、分段回复 `[fd]`、蓝字回复、读通知、白名单 / 黑名单、隐藏会话。只填人设提示词，协议由引擎拼。

其他登录通道：WorkBuddy 国内版 / 国际版、TRAE、书生·端砚、超级麦吉。

### 发数据包

文本 / 图片 / 表情 / 视频 / 直播 / 音乐 / 链接 / 商品 / Poi / 榜单 / 优惠券，支持引用回复、@ 人、原生媒体上传。发送页可以手写 JSON，想怎么拼就怎么拼。

### 聊天记录导出与更多消息类型

- **导出聊天记录**：长按会话 → 查看资料 → 底部「导出聊天」，按 ChatLab v0.0.2 JSONL 格式导出到手机 `Download/`。一条会话一个 `.jsonl`，导出全部会话时打包成 zip。
- **更多消息类型**：聊天页可显示并播放语音消息，也能渲染用户名片、系统消息、文件、红包、位置卡；纯文字消息不再被误判成位置。
- **会话拉取补全**：修复会话列表只拿到前 50 条的问题，多个 inbox / sort 组合的结果会合并，并通过 `cmd 200` 按游标翻历史消息补全会话。
- 导出格式与思路参考 [TeamBreakerr/douyin-chat-export](https://github.com/TeamBreakerr/douyin-chat-export)。

> **注意**：我自己账号里的会话不够多，这次改动（导出、更多消息类型、会话翻页）还没有在真实账号上完整测试过，只做了协议解析和样例验证；遇到问题欢迎反馈。

### 其他

本地消息缓存、全屏看图、图片 AES-256-GCM 解密、多引擎混合轮询。

---

## 安装

去 [Releases](https://github.com/xqe-bkflda/douim/releases) 下载最新的 APK，传到手机点安装。Android 5.0+。

---

## 协议逆向研究

抖音网页端接口协议与 SSO 签名校验的完整逆向分析在独立仓库：

**[xqe-bkflda/douyin-web-reverse](https://github.com/xqe-bkflda/douyin-web-reverse)**

本仓库 [`docs/`](docs/) 里放的是 App 侧相关的逆向笔记（ByteIM token 体系、引用消息结构、合并转发卡片、上传链路、私信图片解密、uid → 注册时间推断等），两个仓库互为补充。

---

## 接 DSH（可选）

App 自己不调模型。要用本机 DSH 代聊，需装配对插件 [xqe-bkflda/douyinIM_for_dsh](https://github.com/xqe-bkflda/douyinIM_for_dsh)：

```bash
cp -r douyinIM_for_dsh ~/.dsh/dsh-go/plugins/local-douyin-im
dsh plugin --profile web add ~/.dsh/dsh-go/plugins/local-douyin-im
# 重启引擎
```

链路：`抖音 ←→ 抖IM App ←→ 127.0.0.1:8791 ←→ 插件 ←→ DSH`，两者配对使用。不想用 DSH 就在设置里切外部 API 模式，填任意 OpenAI 兼容地址和 key，不需要插件。

---

## 自己编译

不用 Gradle，只用 Android SDK 的 `aapt2` / `javac` / `d8`。配好 `build.sh` 里的 SDK 路径后：

```bash
bash build.sh
```

六步：`aapt2 compile` → `aapt2 link` → `javac` → `d8` → `package + zipalign` → `apksigner sign`。

> 坑：aapt2 版本要能读你的 `android.jar`，报 `entry offsets overlap actual entry data` 就是版本不匹配。

---

## 目录结构

```text
app/
  AndroidManifest.xml      清单与权限
  assets/                  渠道模型表、内置资源
  res/                     图标与样式
  src/com/douyin/im/       全部 Java 源码
build.sh                   六步构建脚本
docs/                      App 侧逆向笔记与截图
product.html               产品介绍页
```

---

## 关于风控 / 发消息失败（错误码 8610）

本 App 不会导致账号封号或风控。如果出现发消息失败，日志里提示 `checkCode=2`，并带下面这段返回：

```json
{"status_code":8610,"tips":"","status_msg":{"msg_type":2,"msg_content":{"tips":"","template":[]}},"decision_type":"","raw_check_code":2,"extra":"","decision_conf":"","popup_conf":"","identity_verification_decision":""}
```

这是错误码 **8610**。含义是被风控了，但和普通风控不同：

- 不会导致抖音 App 端 / 网页端任何功能无法使用
- 不会影响防撤回等功能
- 出现后建议关闭代聊功能，养号一天再开

---

**DouIM** is a third-party Android client for Douyin (TikTok China) private messages. It talks to Douyin's IM protocol directly and adds what the official app doesn't give you: local message persistence, recall recovery, readable card payloads, and pluggable AI auto-reply (built-in Douyin AI reverse proxy, any OpenAI-compatible API, or local DSH). Single APK, no Gradle, no third-party dependencies, Android 5.0+.

> Protocol research on Douyin web endpoints and SSO signature validation lives in [xqe-bkflda/douyin-web-reverse](https://github.com/xqe-bkflda/douyin-web-reverse).

---

## License

[MIT](LICENSE) · 仅供学习研究，使用本工具产生的任何后果由使用者自行承担。
