package com.douyin.im;

import java.util.ArrayList;
import java.util.List;

/**
 * 登录通道表 —— 只做 browser（网页登录）和 oauth（授权码）两类。
 *
 * 来源：xdpool 的 channel-roster.ts（27 家）里筛出 login 为 browser / oauth 的 18 家，
 * 再加上各家 protocol 模块里的登录地址与凭据位置。
 *
 * 两种登录的差别，就在「凭据从哪儿拿」：
 *
 *   browser  打开平台的网页，用户扫码/短信登录。登录态落在 cookie 或 localStorage 里，
 *            登录完成后我们去取。取法有两种（见 {@link Channel#read}）：
 *              @cookie:<url>  用 CookieManager 按站点取整罐 cookie（豆包这种 HttpOnly 的）
 *              js:<脚本>      在页面里跑一段 JS 读 localStorage（魔法师 / 自动爪这种）
 *
 *   oauth    打开平台授权的地址，登录成功后平台会 302 到它自己登记的 redirect_uri，
 *            那串 URL 里带 code。WebView 在请求发出前把这次跳转拦下来，
 *            自己去后端用 code 换 token（腾讯 Marvis 就是这样）。
 *
 * 不做 apikey / paste / device：那三类要么是填 key、要么是让用户自己去开发者后台抄
 * 凭据，都算不上「登录」。
 */
public final class LoginChannels {

    private LoginChannels() { }

    /**
     * 登录机制。
     *
     * 这三种不是同一个东西。之前我把它们全当网页登录处理，所以华为系
     * 点开只有一个营销页 —— 它们根本没有「固定的登录页」。
     */
    public static final String KIND_BROWSER = "browser";   // 打开厂商页面，取 cookie
    public static final String KIND_OAUTH = "oauth";       // 授权码回调
    public static final String KIND_TICKET = "ticket";     // 本机起端口收回调（华为系）
    public static final String KIND_DEVICE = "device";     // 设备码 + 轮询（WorkOS）

    public static final class Channel {
        public String id = "";
        public String name = "";
        public String org = "";
        public String kind = KIND_BROWSER;
        /** 登录页地址 */
        public String loginUrl = "";
        /**
         * 这个地址要不要每次现加一个 state。
         *
         * codebuddy / workbuddy 的登录页要求带 `state=<uuid>` 防重放，
         * 而且**每次登录都要新的**。如果在类初始化时算一次就缓存下来，
         * 第二次登录会复用同一个 state，服务端当成重放。
         */
        public boolean loginUrlStateful;

        /** 实际要打开的地址（stateful 的现加 state） */
        public String urlForLogin() {
            if (!loginUrlStateful) return loginUrl;
            String sep = loginUrl.indexOf('?') >= 0 ? "&" : "?";
            return loginUrl + sep + "state=" + java.util.UUID.randomUUID().toString();
        }
        /**
         * 凭据取法：
         *   @cookie:<url>  按站点取 cookie 罐
         *   js:<脚本>      跑一段 JS，返回 JSON 字符串
         *   （空）         默认按 cookie 罐取，域名从 loginUrl 推
         */
        public String read = "";
        /** 登录完成后必须存在的 cookie / 字段，缺了就当还没登完 */
        public String[] need = new String[0];
        /** 请求时用的 UA */
        public String ua = "";
        /** 这个平台聊天接口的地址（登录后拿来问模型） */
        public String chatUrl = "";
        /**
         * 模型列表接口。空 = 用默认的 {base}/models。
         *
         * 不能统一用 /models —— 各家的模型表根本不在同一个地址：
         *   WorkBuddy 国内版 /v2/enterprises/personal/models
         *   WorkBuddy 国际版 /v3/config
         *   端砚          /api/tokenplan/v1/models?page=1&page_size=200
         * 这就是「xdpool 拉得到、我们拉不到」的根因。
         */
        public String modelsUrl = "";
        /** 模型表口径：workbuddy-cn / workbuddy-global / shenduan / generic / astudio / magicrew / builtin */
        public String modelsKind = "";
        /**
         * 走服务端下发的登录地址（腾讯 CodeBuddy / WorkBuddy）。
         *
         * 这两个平台的登录页**不是**一个固定 URL，而是先 POST
         * /v2/plugin/auth/state?platform=ide 让服务端下发 {state, authUrl}，
         * 再打开那个 authUrl，登录过程中轮询 /v2/plugin/auth/token?state=...
         * 换 token。自己用 UUID 造一个 state 服务端不认，登录页会直接
         * 报「登录失败，请返回客户端点击重新发起登录」（错误码 09c65c53）。
         */
        public String authStateKind = "";
        /** 请求体走哪条 wire */
        public String wire = "openai-chat";
        /** 额外要带的头（name, value 成对） */
        public final List<String[]> headers = new ArrayList<String[]>();
        /** 给用户看的一句话 */
        public String note = "";
        /** oauth 专用：回调路径片段 */
        public String callbackPath = "";
        /** oauth 专用：授权地址模板 */
        public String authorizeUrl = "";

        public boolean oauth() { return KIND_OAUTH.equals(kind); }
    }

    private static List<Channel> cache;

    public static synchronized List<Channel> all() {
        if (cache != null) return cache;
        List<Channel> out = new ArrayList<Channel>();

        // ---------------------------------------------------------- 抖音 AI 搜索（免登录，默认）
        /*
         * 直连 so.douyin.com 的 AI 搜索 SSE，免登录/免签名/免 Cookie。
         * 移植自 xqe-bkflda/douyin-ai-search-proxy，Java 侧直接 GET，不开后端。
         */
        Channel dysearch = c("douyin_search", "抖音ai搜索反代", "抖音", KIND_BROWSER);
        dysearch.note = "免登录，直连抖音AI搜索反代。开箱即用";
        dysearch.wire = "douyin-search";
        dysearch.chatUrl = "https://so.douyin.com/aweme/v2/search/ai/stream/";
        out.add(dysearch);

        // ---------------------------------------------------------- 腾讯 WorkBuddy（两版）
        /*
         * WorkBuddy 是腾讯的，走自己那套网页登录。
         *
         * 上一版我把它设成 KIND_TICKET，而那个 ticket 流程的地址全是华为云的
         * （auth.huaweicloud.com / devcloud…huaweicloud.com / sts…myhuaweicloud.com
         *  / CLIENT_ID=codearts-agent）—— 所以点 WorkBuddy 跳到华为云，
         * 用户看着莫名其妙。那些常量来自 pack.js 的华为 CodeArts 通道，
         * 跟腾讯没有半点关系，是我套错了。
         */
        Channel buddy = c("buddy", "WorkBuddy 国内版", "腾讯", KIND_BROWSER);
        /*
         * 真正的登录页在 codebuddy.cn/login，**不是** copilot.tencent.com 的首页。
         *
         * 上一版打开 copilot.tencent.com 得到的是一个营销页（「CODE WHERE YOU BUILD」），
         * 上面根本没有登录框 —— 用户截图里就是这个。
         *
         * 这个地址带 platform=ide 和 state 两个参数：platform 决定登录后发给哪个客户端，
         * state 是防重放的随机串（服务端会带回校验）。state 每次现生成。
         */
        buddy.authStateKind = "codebuddy";
        buddy.read = "@cookie:https://copilot.tencent.com/";
        buddy.chatUrl = "https://copilot.tencent.com/v2/chat/completions";
        // 模型表不跟 chat 走同一个 /models，而是企业版的独立接口
        buddy.modelsUrl = "https://copilot.tencent.com/v2/enterprises/personal/models";
        buddy.modelsKind = "workbuddy-cn";
        buddy.note = "";
        out.add(buddy);

        /*
         * WorkBuddy 国际版。与国内版共用一套协议，但端点与 UA 都不同：
         *   endpoint   https://www.workbuddy.ai
         *   对话       /v2/chat/completions
         *   模型表     /v3/config                ← 国际版没有 scoped 端点
         *   UA         WorkBuddy/5.5.2 WorkBuddy AI/5.5.2 CLI/5.5.2
         *
         * ⚠️ 国际版网关只给 **桌面客户端形态** 的 UA 完整 roster，
         * 用 CLI 的 `CLI/2.63.2 CodeBuddy/2.63.2` 会拿到截断列表甚至 500。
         * 这是 xdpool 在 upstream.ts 里专门写注释强调的那条。
         *
         * 另外按模型前缀切换 UA：gpt-/gemini-/claude- 系走 INTL 形态，
         * glm-/hy/kimi-/minimax- 系走 CN 形态（pack.js 的 userAgentByModelFamily）。
         */
        Channel wb = c("workbuddy", "WorkBuddy 国际版", "腾讯", KIND_BROWSER);
        wb.authStateKind = "workbuddy";
        wb.read = "@cookie:https://www.workbuddy.ai/";
        wb.chatUrl = "https://www.workbuddy.ai/v2/chat/completions";
        wb.modelsUrl = "https://www.workbuddy.ai/v3/config";
        wb.modelsKind = "workbuddy-global";
        wb.ua = "WorkBuddy/5.5.2 WorkBuddy AI/5.5.2 CLI/5.5.2";
        wb.note = "";
        out.add(wb);

        // ---------------------------------------------------------- 字节
        Channel doubao = c("doubao", "豆包", "字节跳动", KIND_BROWSER);
        doubao.loginUrl = "https://www.doubao.com/chat/";
        doubao.read = "@cookie:https://www.doubao.com/";
        doubao.need = new String[]{"sessionid"};
        doubao.ua = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                + "(KHTML, like Gecko) Chrome/147.0.0.0 Safari/537.36 SamanthaDoubao/2.31.4";
        doubao.chatUrl = "https://www.doubao.com/chat/completion";
        doubao.headers.add(new String[]{"Referer", "chrome://doubao-chat/"});
        doubao.headers.add(new String[]{"agw-js-conv", "str"});
        doubao.headers.add(new String[]{"sec-ch-ua", "\"Chromium\";v=\"147\", \"Not.A/Brand\";v=\"8\""});
        doubao.headers.add(new String[]{"sec-ch-ua-mobile", "?0"});
        doubao.headers.add(new String[]{"sec-ch-ua-platform", "\"Windows\""});
        doubao.note = "会话是 HttpOnly 的 sessionid，页面 JS 读不到，必须用 CookieManager 取整罐";
        out.add(doubao);

        /*
         * TRAE（字节跳动）—— 不是「打开个网页取 cookie」就行。
         *
         * 真实机制（照 pack.js 的 trae.ts 移植）：
         *
         *   1. 本机监听 127.0.0.1:18080（TRAE_CALLBACK_PORT）
         *   2. 拼授权地址 consoleHost/authorization?<一堆参数>，其中
         *      auth_callback_url 指向上面的本机端口
         *   3. 用户在浏览器里登完，TRAE 把结果 302 回本机，
         *      **参数是 query 里的 userJwt / refreshToken / userInfo**
         *   4. 用 RefreshToken 调 oauthHost/cloudide/api/v3/trae/oauth/ExchangeToken
         *      换正式 access_token
         *   5. 之后所有对话都要带一整套 Cloud-IDE 专有头
         *
         * 上一版我填的是 www.trae.ai/login —— 那是营销页，不是授权页；
         * 而且 read 用的是取 cookie，TRAE 根本不靠 cookie 认证。
         * 用户给的那个 accounts.doubao.com/authorize 长链接就是第 2 步的产物
         * （TRAE 的登录走抖音账号体系，所以跳到 doubao 域）。
         */
        Channel trae = c("trae", "TRAE", "字节跳动", KIND_TICKET);
        trae.loginUrl = "https://www.trae.cn/authorization";
        trae.authStateKind = "trae";
        trae.note = "登录会打开字节账号授权页；需本机 18080 端口可监听";
        // 对话：agentHost + /api/agent/v3/llm_utils_chat（不是 www.trae.cn）
        trae.chatUrl = "https://trae-api-cn.mchost.guru/api/agent/v3/llm_utils_chat";
        // TRAE 不提供列模型接口，模型表来自客户端内置（pack 里 32 条）
        trae.modelsKind = "builtin";
        // SOLO 端点不是 OpenAI /chat/completions，走专用 wire（完整 URL + event-stream）
        trae.wire = "trae-solo";
        trae.ua = "Trae/0.1.52";
        out.add(trae);

        // ---------------------------------------------------------- 华为
        /*
         * CodeArts 不是「打开个网页登录」就行。
         *
         * 它的登录页是按下按钮那一刻现拼的：带 ticket_id、带本机回调地址，
         * 登完 302 回 127.0.0.1 的一个端口把 secret 交给你。
         * 没有一个固定的页面可以打开 —— 这是之前搞错的根本原因。
         */
        Channel codearts = c("codearts", "CodeArts", "华为云", KIND_TICKET);
        codearts.loginUrl = "https://auth.huaweicloud.com/authui/login.html";
        codearts.note = "";
        // 华为的模型表在 snap-access 的 builtin
        codearts.modelsUrl = "https://snap-access.cn-north-4.myhuaweicloud.com/v1/model/builtin";
        codearts.modelsKind = "builtin";
        /*
         * CodeArts 的对话端点在 /api/v2 下，并且**每个请求都要做华为签名**
         * （SDK-HMAC-SHA256，签名头 x-sdk-date / x-sdk-content-sha256 /
         * x-security-token，Authorization: SDK-HMAC-SHA256 Access=...）。
         * 另外 UA 必须是 CodeArts-Agent/1.0，用别的 UA 网关直接 403。
         */
        codearts.chatUrl = "https://snap-access.cn-north-4.myhuaweicloud.com/api/v2/chat/completions";
        codearts.ua = "CodeArts-Agent/1.0 (Windows NT 10.0; Win64; x64)";
        codearts.note = "需要华为签名（AK/SK/ST）；没有凭据时只能列模型";
        out.add(codearts);

        // ---------------------------------------------------------- 阿里
        Channel qoder = c("qoder", "Qoder 国际版", "阿里云", KIND_BROWSER);
        qoder.loginUrl = "https://qoder.com/";
        qoder.read = "@cookie:https://qoder.com/";
        qoder.modelsKind = "builtin";
        out.add(qoder);

        Channel qodercn = c("qodercn", "Qoder 国内版", "阿里云", KIND_BROWSER);
        qodercn.loginUrl = "https://qoder.com.cn/";
        qodercn.read = "@cookie:https://qoder.com.cn/";
        qodercn.modelsKind = "builtin";
        out.add(qodercn);

        /*
         * 千问（阿里云百炼 / DashScope）。
         *
         * 这家和别的通道**机制不同**：对话不靠 cookie，靠一串 `sk-` 开头的
         * API Key，而那个 key 在阿里云控制台的「API-KEY」页里。
         *
         * 端点是 OpenAI 兼容线路：
         *   https://dashscope.aliyuncs.com/compatible-mode/v1
         * 对话 /compatible-mode/v1/chat/completions
         * 模型 /compatible-mode/v1/models（只回 id 列表，不含窗口与视觉能力）
         *
         * 所以这里的 read 取的是控制台 cookie（留着以后重建 key 用），
         * 真正的凭据必须由用户填 Key。
         */
        Channel qwen = c("qwen", "千问", "阿里云 · 百炼", KIND_BROWSER);
        qwen.loginUrl = "https://bailian.console.aliyun.com/";
        qwen.read = "@cookie:https://bailian.console.aliyun.com/";
        qwen.modelsUrl = "https://dashscope.aliyuncs.com/compatible-mode/v1/models";
        qwen.modelsKind = "generic";
        qwen.chatUrl = "https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions";
        qwen.note = "百炼走 API Key；登录只拿控制台 cookie，对话前要填 sk- Key";
        out.add(qwen);

        // ---------------------------------------------------------- 智谱

        // ---------------------------------------------------------- 讯飞

        Channel astudio = c("astudio", "AStudio", "科大讯飞", KIND_BROWSER);
        astudio.loginUrl = "https://agent.xfyun.cn/";
        astudio.read = "@cookie:https://agent.xfyun.cn/";
        astudio.need = new String[]{"ssoSessionId"};
        astudio.note = "";
        astudio.modelsUrl = "https://agent.xfyun.cn/api/v1/model-manager/models";
        astudio.modelsKind = "astudio";
        /*
         * 对话不在 agent.xfyun.cn，而在讯飞的模型网关。
         *
         * pack.js 的 astudio-models.ts 写得很清楚：网关是
         *   https://astronstudio-api-volces-prod.xf-yun.com
         * 对话走 /model-gateway/v1/chat/completions（也支持 /responses）。
         * 另外 web 会话 cookie 只能读积分，**对话要的是 bearer-token**，
         * 那是另一套（/auth/bearer-token 用 cookie 换），两者不通用。
         */
        astudio.chatUrl = "https://astronstudio-api-volces-prod.xf-yun.com/model-gateway/v1/chat/completions";
        astudio.note = "AStudio 的 cookie 只能读积分；对话走讯飞模型网关";
        out.add(astudio);

        // ---------------------------------------------------------- 商汤 / MiniMax / 有道 / Cline / Google

        /*
         * MiniMax Code。真实机制（pack.js 的 minimax 产品 + MINIMAX_DEVICE_CODE_PATH）：
         *   accountHost  https://account.minimax.cn   （OAuth 设备码在这里）
         *   apiHost      https://agent.minimax.cn
         *   设备码       /oauth2/device/code
         *   换 token     /oauth2/token
         *   模型表       /mavis/api/v1/models
         *   client_id    mcode-public，audience agent-backend，scope agent.default
         *
         * 上一版填的是 platform.minimaxi.com（那是控制台，不是这个 OAuth 体系）。
         */
        Channel minimax = c("minimax", "MiniMax Code", "MiniMax", KIND_BROWSER);
        minimax.loginUrl = "https://account.minimax.cn/";
        minimax.read = "@cookie:https://agent.minimax.cn/";
        minimax.modelsUrl = "https://agent.minimax.cn/mavis/api/v1/models";
        minimax.modelsKind = "generic";
        /*
         * ⚠️ MiniMax 用的是 **Anthropic Messages** 协议，不是 OpenAI chat：
         *   POST https://agent.minimax.cn/mavis/api/v1/llm/v1/messages
         * body 是 {model, messages, system(顶层字符串), max_tokens, stream}，
         * 思考档位走 thinking:{type:"disabled"|"adaptive"} + output_config.effort。
         * 用 /chat/completions 会 404。
         */
        minimax.chatUrl = "https://agent.minimax.cn/mavis/api/v1/llm/v1/messages";
        minimax.wire = "anthropic-messages";
        minimax.note = "MiniMax 走的是 OAuth 设备码；网页登录拿到的是 account 域 cookie";
        out.add(minimax);

        /*
         * LobsterAI（有道）。真实端点来自 pack.js 的 lobsterai-product.ts：
         *   portalBase  https://lobsterai.youdao.com     （网页，登录在这里）
         *   apiBase     https://lobsterai-server.youdao.com
         *   模型表       /api/models/available
         *   对话         /api/proxy/v1/chat/completions   ← 注意是 /api/proxy 前缀
         * UA 是 LobsterAI/0.1.0，服务端按它认客户端。
         *
         * 上一版只填了 modelsUrl，chatUrl 是空的 —— 于是这家永远聊不了。
         */
        Channel lobster = c("lobsterai", "LobsterAI", "有道", KIND_BROWSER);
        lobster.loginUrl = "https://lobsterai.youdao.com/";
        lobster.read = "@cookie:https://lobsterai.youdao.com/";
        lobster.ua = "LobsterAI/0.1.0";
        lobster.modelsUrl = "https://lobsterai-server.youdao.com/api/models/available";
        lobster.modelsKind = "generic";
        lobster.chatUrl = "https://lobsterai-server.youdao.com/api/proxy/v1/chat/completions";
        lobster.headers.add(new String[]{"Origin", "https://lobsterai.youdao.com"});
        lobster.headers.add(new String[]{"Referer", "https://lobsterai.youdao.com/"});
        lobster.note = "";
        out.add(lobster);

        /*
         * Cline。设备码（WorkOS device flow）登录，凭据前缀 `workos:`。
         * 端点（pack.js 的 cline-product.ts）：
         *   apiBase  https://api.cline.bot
         *   对话     /api/v1/chat/completions
         *   模型表   /api/v1/ai/cline/recommended-models（注意不是 /api/v1/models）
         * 另外要带四个客户端头，缺了会被当成陌生客户端。
         *
         * 上一版模型地址填的是 /api/v1/models —— 那个路径不存在。
         */
        Channel cline = c("cline", "Cline", "Cline Bot", KIND_DEVICE);
        cline.loginUrl = "https://app.cline.bot/";
        cline.modelsUrl = "https://api.cline.bot/api/v1/ai/cline/recommended-models";
        cline.modelsKind = "generic";
        cline.chatUrl = "https://api.cline.bot/api/v1/chat/completions";
        cline.headers.add(new String[]{"HTTP-Referer", "https://cline.bot"});
        cline.headers.add(new String[]{"X-Title", "Cline"});
        cline.headers.add(new String[]{"X-IS-MULTIROOT", "false"});
        cline.headers.add(new String[]{"X-CLIENT-TYPE", "cline-sdk"});
        cline.note = "";
        out.add(cline);

        Channel gemini = c("gemini", "Gemini Code Assist", "Google", KIND_BROWSER);
        gemini.loginUrl = "https://aistudio.google.com/";
        gemini.read = "@cookie:https://aistudio.google.com/";
        /*
         * Gemini 走的是 antigravity 网关，**自家 envelope**，不是 OpenAI：
         *   POST https://daily-cloudcode-pa.googleapis.com/v1internal:streamGenerateContent?alt=sse
         * body 外层包 {model, project, request:{contents, generationConfig, systemInstruction}}，
         * 而 max_tokens 在 generationConfig.maxOutputTokens。
         * 固定身份头：User-Agent: antigravity/4.3.0 (cmdc-pak) 等五条。
         * 这个结构 ApiClient 的通用 body 拼不出来，需要 wire="gemini" 专门处理。
         */
        gemini.modelsKind = "builtin";
        gemini.chatUrl = "https://daily-cloudcode-pa.googleapis.com/v1internal:streamGenerateContent?alt=sse";
        gemini.wire = "gemini";
        gemini.headers.add(new String[]{"x-client-name", "antigravity"});
        gemini.headers.add(new String[]{"x-client-version", "4.3.0"});
        gemini.headers.add(new String[]{"x-machine-id", "cmdc-pak"});
        gemini.headers.add(new String[]{"x-vscode-sessionid", "proxy"});
        gemini.ua = "antigravity/4.3.0 (cmdc-pak)";
        gemini.note = "";
        out.add(gemini);

        // ---------------------------------------------------------- 魔法师（token 在 localStorage）
        Channel magicrew = c("magicrew", "超级麦吉", "Magicrew", KIND_BROWSER);
        magicrew.loginUrl = "https://www.letsmagic.cn/";
        // ⚠️ API 在 i-magic-service 子域，www 的返回的是网页 HTML（我填错过一次）
        // 实测：flows/models 回 6008「当前套餐不支持」，真正能列的是这个 POST 接口
        magicrew.modelsUrl = "https://i-magic-service.letsmagic.cn/api/v1/service-providers/available-models";
        magicrew.modelsKind = "magicrew";
        // 推理走网关的 /v1/chat/completions（flows/chat 不存在，实测 404）
        magicrew.chatUrl = "https://i-magic-service.letsmagic.cn/v1/chat/completions";
        magicrew.read = "js:" + magicrewRead();
        magicrew.need = new String[]{};
        // 网关校验来源，缺 Origin 会被当成陌生客户端
        magicrew.headers.add(new String[]{"Origin", "https://www.letsmagic.cn"});
        magicrew.headers.add(new String[]{"Referer", "https://www.letsmagic.cn/"});
        magicrew.note = "";
        out.add(magicrew);

        /*
         * MagiCrew 国际站。host 是 **magic-service.magicrew.ai**，
         * 不是 api.magicrew.ai（那是 teamshare 网关，对 /api/v1/* 一律回
         * "not match rule path"）。而且国际站**强制要求 organization-code**，
         * 缺了回 {"code":2182,"message":"用户所在组织不存在"}。
         */
        Channel magicrewIntl = c("magicrew-intl", "MagiCrew 国际", "Magicrew", KIND_BROWSER);
        magicrewIntl.loginUrl = "https://www.magicrew.ai/";
        magicrewIntl.read = "js:" + magicrewRead();
        magicrewIntl.need = new String[]{};
        magicrewIntl.modelsUrl = "https://magic-service.magicrew.ai/api/v1/flows/models";
        magicrewIntl.modelsKind = "magicrew";
        magicrewIntl.chatUrl = "https://magic-service.magicrew.ai/v1/chat/completions";
        magicrewIntl.headers.add(new String[]{"Origin", "https://www.magicrew.ai"});
        magicrewIntl.headers.add(new String[]{"Referer", "https://www.magicrew.ai/"});
        magicrewIntl.note = "国际站必须带组织码，缺了回 2182";
        out.add(magicrewIntl);

        // ---------------------------------------------------------- 上海 AI Lab
        Channel shenduan = c("shenduan", "书生·端砚", "上海人工智能实验室", KIND_BROWSER);
        shenduan.loginUrl = "https://chat.intern-ai.org.cn/";
        shenduan.read = "@cookie:https://chat.intern-ai.org.cn/";
        shenduan.need = new String[]{"uaa-token"};
        // 端砚真正的模型表在 discovery 的 tokenplan，不在 chat 站点的 /models
        shenduan.modelsUrl = "https://discovery.intern-ai.org.cn/api/tokenplan/v1/models?page=1&page_size=200";
        /*
         * 端砚的聊天地址。
         *
         * 之前这里是空的 —— 空 base 一进 ApiClient.chat 就被判成「没填接口地址」，
         * 用户看到的报错就是这个。科研模型（tokenplan 列出来的那 11 个）走
         * discovery-api 的标准 OpenAI 端点，不是 chat.intern-ai.org.cn 的网页版
         * （网页版只有 intern-s2-0911-web 一个模型，且要 POST /puyu/chats 建会话）。
         */
        shenduan.chatUrl = "https://discovery-api.intern-ai.org.cn/v1/chat/completions";
        shenduan.modelsKind = "shenduan";
        shenduan.note = "";
        out.add(shenduan);

        // ---------------------------------------------------------- 补齐的三家（xdpool 有、之前漏了）

        /*
         * Loomy（科大讯飞）。端点在 pack.js 的 loomy-product.ts：
         *   apiBase     https://loomyad.xunfei.cn/api/v1
         *   accountBase https://account.xfinfr.com
         *   对话        {apiBase}/chat/completions
         *   模型表      {apiBase}/models
         * 登录可能走微信扫码（长轮询拿 code），这里用网页登录 + 取 cookie。
         */
        Channel loomy = c("loomy", "Loomy", "科大讯飞", KIND_BROWSER);
        loomy.loginUrl = "https://loomy.xunfei.cn/";
        loomy.read = "@cookie:https://loomy.xunfei.cn/";
        loomy.modelsUrl = "https://loomyad.xunfei.cn/api/v1/models";
        loomy.modelsKind = "generic";
        loomy.chatUrl = "https://loomyad.xunfei.cn/api/v1/chat/completions";
        loomy.note = "";
        out.add(loomy);

        /*
         * Raccoon（商汤）。pack.js 的 raccoon-product.ts：
         *   apiBase        https://xiaohuanxiong.com
         *   llm 前缀       /api/web/llm/v2
         *   模型目录       /api/web/llm/v2/model_catalog
         *   对话           /api/web/llm/v2/chat/completions
         * UA 必须是 Raccoon Work/1.0.35 (Windows)。
         */
        Channel raccoon = c("raccoon", "Raccoon", "商汤", KIND_BROWSER);
        raccoon.loginUrl = "https://xiaohuanxiong.com/";
        raccoon.read = "@cookie:https://xiaohuanxiong.com/";
        raccoon.ua = "Raccoon Work/1.0.35 (Windows)";
        raccoon.modelsUrl = "https://xiaohuanxiong.com/api/web/llm/v2/model_catalog";
        raccoon.modelsKind = "generic";
        raccoon.chatUrl = "https://xiaohuanxiong.com/api/web/llm/v2/chat/completions";
        raccoon.note = "商汤的模型列表在 model_catalog，不是 /models";
        out.add(raccoon);

        /*
         * ZCode（智谱）。它有点特殊：凭据来自官方客户端的
         * ~/.zcode/v2/credentials.json，网页登录不一定拿得到。
         * 这里按网页登录处理，模型表走 z.ai 的 anthropic 兼容线。
         */
        Channel zcode = c("zcode", "ZCode", "智谱", KIND_BROWSER);
        zcode.loginUrl = "https://zcode.z.ai/";
        zcode.read = "@cookie:https://zcode.z.ai/";
        /*
         * ZCode 走的是 z.ai 的 coding-plan 线路，也是 Anthropic Messages：
         *   POST https://zcode.z.ai/api/v1/zcode-plan/anthropic/v1/messages
         *   （channel==="coding-plan" 时才用 https://api.z.ai/api/anthropic/v1/messages）
         * 模型目录在 client/configs 的 builtinModels：
         *   GET https://zcode.z.ai/api/v1/client/configs
         * 必须带的客户端头见下方 headers；缺了会被当成陌生客户端。
         */
        zcode.modelsUrl = "https://zcode.z.ai/api/v1/client/configs";
        zcode.modelsKind = "generic";
        zcode.chatUrl = "https://zcode.z.ai/api/v1/zcode-plan/anthropic/v1/messages";
        zcode.wire = "anthropic-messages";
        zcode.headers.add(new String[]{"anthropic-version", "2023-06-01"});
        zcode.headers.add(new String[]{"X-Release-Channel", "stable"});
        zcode.headers.add(new String[]{"X-Client-Language", "zh-CN"});
        zcode.headers.add(new String[]{"X-Client-Timezone", "Asia/Shanghai"});
        zcode.headers.add(new String[]{"X-Platform", "win32"});
        zcode.headers.add(new String[]{"X-Os-Category", "windows"});
        zcode.headers.add(new String[]{"HTTP-Referer", "https://zcode.z.ai"});
        zcode.headers.add(new String[]{"X-ZCode-App-Version", "3.14.3"});
        zcode.note = "";
        out.add(zcode);

        // ---------------------------------------------------------- 腾讯 Marvis（oauth）
        Channel marvis = c("marvis", "腾讯 Marvis", "腾讯 · 应用宝 AI", KIND_OAUTH);
        marvis.callbackPath = "marvis_client_login/marvis_oauth";
        /*
         * QQ 授权地址必须带齐这几个参数，少一个就回「参数错误」。
         *
         * 上一版这里只写了 `https://graph.qq.com/oauth2.0/authorize` ——
         * 裸地址点开是 QQ 的登录首页，不是这个应用的授权页，也永远拿不到 code。
         *
         * 两个坑（xdpool 实测的，不是我猜的）：
         *   · redirect_uri 是腾讯那边登记死的，多带 `?login_type=QC`
         *     用来区分这是哪个应用换 code；
         *   · state 必须是**小数**（客户端发 Math.random()*100），
         *     取整会被判成无效参数。
         */
        marvis.loginUrl = qqAuthorizeUrl();
        marvis.authorizeUrl = "https://graph.qq.com/oauth2.0/authorize";
        marvis.ua = "AsyncOpenAI/Python 2.32.0";
        marvis.chatUrl = "https://yybadaccess.3g.qq.com/v1/chat/completions";
        /*
         * Marvis **没有列模型接口** —— 模型表是客户端的固定 8 条
         * （main-auto / deepseek-v4-pro-external / hy3-preview-agent ×2 /
         * claude-sonnet-4-6 / claude-opus-4-6 / gpt-5.4 / hunyuan-turbos-vision）。
         * 所以 modelsUrl 故意留空，靠 assets 里的内置表；这不是漏配。
         */
        marvis.note = "";
        out.add(marvis);

        cache = out;
        return out;
    }

    public static Channel byId(String id) {
        if (id == null) return null;
        for (Channel c : all()) {
            if (c.id.equals(id)) return c;
        }
        return null;
    }

    public static List<Channel> browsers() {
        List<Channel> out = new ArrayList<Channel>();
        for (Channel c : all()) {
            if (!c.oauth()) out.add(c);
        }
        return out;
    }

    public static List<Channel> oauths() {
        List<Channel> out = new ArrayList<Channel>();
        for (Channel c : all()) {
            if (c.oauth()) out.add(c);
        }
        return out;
    }

    /**
     * 拼 QQ 授权的完整地址。
     *
     * 每次都重新拼：state 是随机小数，服务端拿它和回调里的 state 比对，
     * 复用同一个值也能过，但换一个更接近真实客户端的行为。
     */
    static String qqAuthorizeUrl() {
        String redirect = "https://yybadaccess.3g.qq.com/marvis_client_login/marvis_oauth";
        double state = Math.random() * 100;
        return "https://graph.qq.com/oauth2.0/authorize"
                + "?which=Login"
                + "&display=pc"
                + "&response_type=code"
                + "&client_id=1903794758"
                + "&redirect_uri=" + enc(redirect + "?login_type=QC")
                + "&state=" + state;
    }

    private static String enc(String s) {
        try { return java.net.URLEncoder.encode(s, "UTF-8"); } catch (Throwable e) { return s; }
    }

    /** 随机 uuid（授权地址里的 state） */
    private static String uuid() {
        return java.util.UUID.randomUUID().toString();
    }

    private static Channel c(String id, String name, String org, String kind) {
        Channel x = new Channel();
        x.id = id;
        x.name = name;
        x.org = org;
        x.kind = kind;
        return x;
    }

    /**
     * 魔法师的取法：token 在 localStorage.authorization。
     *
     * 这段和 xdpool 的 MAGICREW_READ 等价，但去掉了他那边的兜底分支 ——
     * 这边只认 jwt，拿不到就让用户重点一次登录，不去猜别的字段名。
     */
    private static String magicrewRead() {
        /*
         * 不认 key 名，只认「长得像 JWT 的值」。
         *
         * 之前只读 localStorage['authorization']，键名一变就取不到，
         * 于是用户明明已经登进页面、能正常聊天，点「取凭据」还是回一句
         * 「页面里没有登录凭据」。
         *
         * 现在按结构扫：先把 localStorage 里所有值过一遍，找形如
         *   eyJxxx.eyJyyy.zzz
         * 的字符串（JWT 的三段结构，header 一定是 eyJ 开头）。
         * 值本身是 JSON 时，也从里面把这段抠出来。
         * 键名换成 token / accessToken / __auth 都不影响。
         */
        return "(function(){"
                // ---- 先拆 {key,value} 包装（MAGIC:user:* 全是这个结构）
                + "function unw(s){try{var o=JSON.parse(s);return (o&&'value'in o)?o.value:o}catch(e){return s}}"
                + "var jwt='';"
                // 麦吉真实键：MAGIC:user:authorization，值是 {key,value}，value 是完整 JWT
                // （header 带 == padding，正则兜底会把它截掉导致 token 失效，所以优先精确取）
                + "try{var au=unw(localStorage.getItem('MAGIC:user:authorization')||'');"
                + "if(typeof au==='string'&&au.indexOf('eyJ')===0)jwt=au}catch(e){}"
                // ---- 常见键名再试一遍
                + "if(!jwt){try{"
                + "var keys=['authorization','Authorization','token','access_token','accessToken','jwt','auth','id_token'];"
                + "for(var i=0;i<keys.length;i++){var v=unw(localStorage.getItem(keys[i])||'');"
                + "if(v){if(typeof v==='string'&&/^Bearer\\s+/i.test(v))v=v.replace(/^Bearer\\s+/i,'');"
                + "if(typeof v==='string'&&v.indexOf('eyJ')===0){jwt=v;break;}}}"
                + "}catch(e){}}"
                // ---- 兜底：按 JWT 结构在全部值里扫
                + "if(!jwt){"
                + "try{"
                + "for(var j=0;j<localStorage.length;j++){"
                + "var k2=localStorage.key(j);var raw=localStorage.getItem(k2)||'';"
                + "if(!raw)continue;"
                + "var m=raw.match(/eyJ[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+/);"
                + "if(m){jwt=m[0];break;}"
                + "}"
                + "}catch(e){}"
                + "}"
                + "if(!jwt){"
                + "try{"
                + "for(var q2=0;q2<sessionStorage.length;q2++){"
                + "var k3=sessionStorage.key(q2);var r3=sessionStorage.getItem(k3)||'';"
                + "var m3=r3.match(/eyJ[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+/);"
                + "if(m3){jwt=m3[0];break;}"
                + "}"
                + "}catch(e){}"
                + "}"
                + "if(!jwt)return '';"
                // ---- 组织码 / user_id / magic_id / project_id / topic_id ----
                + "var ui={};try{ui=unw(localStorage.getItem('MAGIC:user:userInfo')||'{}')||{}}catch(e){}"
                + "var org='';try{org=unw(localStorage.getItem('MAGIC:user:organizationCode')||'')||''}catch(e){}"
                + "if(!org)org=ui.organization_code||ui.organizationCode||'';"
                + "var uid=ui.user_id||'';"
                + "var mid=ui.magic_id||'';"
                + "var pid='',tid='';"
                + "try{var pmap=unw(localStorage.getItem('MAGIC:super_magic/project_topic_map/'+uid+'/'+org)||'{}')||{};"
                + "for(var pk in pmap){pid=pk;tid=String(pmap[pk]);break}}catch(e){}"
                + "if(!pid){try{var mm=location.pathname.match(/\\/super\\/(\\d+)\\/(\\d+)/);if(mm){pid=mm[1];tid=mm[2]}}catch(e){}}"
                + "var nick=ui.nickname||ui.nickName||ui.name||'';"
                + "return JSON.stringify({jwt:jwt,org:org,nickname:nick,user_id:uid,magic_id:mid,project_id:pid,topic_id:tid});"
                + "})()";
    }
}
