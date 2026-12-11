package com.douyin.im;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.net.URLEncoder;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Timer;
import java.util.TimerTask;

/**
 * 各类登录机制的实现 —— 不是「打开一个网页」能解决的，所以单独一层。
 *
 * 查过 xdpool 的 vendor/channel-pack/pack.js（七万行）之后，各家的登录
 * 其实分成三类，只有第一类能靠 WebView 打开固定页完成：
 *
 * ┌────────────────┬──────────────────────────────────────────────┐
 * │ ticket 回调     │ 生成 ticket，本机起 HTTP 服务当回调口，      │
 * │ 华为 CodeArts   │ 授权页 302 回本地带 secret，再拿 ticket      │
 * │ / WorkBuddy     │ + secret 去换凭据。**必须有本地端口**        │
 * ├────────────────┼──────────────────────────────────────────────┤
 * │ device code     │ POST 换 device_code + user_code，给用户看码， │
 * │ Cline (WorkOS)  │ App 轮询拿 token。不需要本地端口            │
 * │ Qoder           │                                              │
 * ├────────────────┼──────────────────────────────────────────────┤
 * │ 网页 cookie     │ 打开厂商页面登录，把 cookie 罐取回来         │
 * │ 豆包 / 魔法师…  │ 这一类才是 LoginRunner 干的事                │
 * └────────────────┴──────────────────────────────────────────────┘
 *
 * 之前我把所有平台都当第三类处理，所以 workbuddy / codearts 点开只有一个
 * 营销页 —— 它们本来就没有「一个固定的登录页」，登录页是按下按钮那一刻
 * 带着 ticket / code_challenge 现拼出来的。
 */
public final class LoginFlows {

    private LoginFlows() { }

    /** 统一回调 */
    public interface Cb {
        /**
         * @param step  done / code（等用户授权）/ fail
         * @param text  给用户看的文字
         * @param value step=done 时是凭据
         */
        void onStep(String step, String text, String value);
    }

    // ================================================================ ticket 回调（华为系）

    /**
     * 华为 CodeArts / 腾讯 WorkBuddy 的 ticket 回调登录。
     *
     * 流程（每一步都有必要，少一步就换不到凭据）：
     *   1. 生成 ticketId（uuid）与 secret（32 字节 hex）
     *   2. 在本机 127.0.0.1:随机端口 起一个 HTTP 服务，路径 /authentication
     *      —— 这个端口就是 auth_callback_url，授权页会 302 回来
     *   3. 打开 auth.huaweicloud.com 的授权页，service 参数里套着
     *      devcloud 的 doer/redirect，再套着我们的回调地址和 ticket
     *   4. 用户登录成功后，浏览器被 302 到本地端口，带 secret
     *   5. 拿 ticket_id + secret 去 snap-manager 换凭据（可能要轮询几次）
     *
     * 为什么必须起服务：回调是**浏览器发起的 HTTP 请求**，没有服务就没人接。
     * 这也是为什么这些平台「没有单独的登录页」—— 登录页是现拼的。
     */
    public static final class TicketFlow {

        private static final String CODEARTS_LOGIN_BASE =
                "https://devcloud.cn-north-4.huaweicloud.com/doer/redirect";
        private static final String HUAWEI_AUTH_BASE =
                "https://auth.huaweicloud.com/authui/login.html";

        private ServerSocket server;
        private volatile boolean stopped;

        /** 起流程；cb 会被多次调用（先给登录地址，成功后给凭据） */
        public void start(final Cb cb) {
            new Thread(new Runnable() {
                public void run() {
                    try {
                        String ticketId = uuid();
                        String secret = hex(32);
                        int port = listen();
                        if (port <= 0) { cb.onStep("fail", "本机端口起不来", null); return; }

                        String callback = "http://127.0.0.1:" + port + "/authentication";
                        String redirect = CODEARTS_LOGIN_BASE
                                + "?IdeaType=jetbrains"
                                + "&auth_callback_url=" + enc(callback)
                                + "&plugin-name=snap_jetbrains"
                                + "&plugin-version=26.3.3"
                                + "&ticket_id=" + enc(ticketId);
                        final String loginUrl = HUAWEI_AUTH_BASE + "?service=" + enc(redirect);

                        cb.onStep("code", loginUrl, null);

                        // 等浏览器回调（最多 3 分钟）
                        final String[] got = new String[1];
                        Thread waiter = new Thread(new Runnable() {
                            public void run() { got[0] = acceptCallback(); }
                        }, "ticket-cb");
                        waiter.setDaemon(true);
                        waiter.start();
                        waiter.join(180000L);
                        if (got[0] == null) { cb.onStep("fail", "等登录超时", null); close(); return; }
                        if (!got[0].equals(secret)) {
                            cb.onStep("fail", "回调里的 secret 不匹配", null); close(); return;
                        }

                        // 拿 ticket + secret 换凭据（服务端可能还没准备好，轮询）
                        String cred = pollCredential(ticketId, secret);
                        close();
                        if (cred == null) {
                            cb.onStep("fail", "授权过了，但没换到凭据", null);
                        } else {
                            cb.onStep("done", "登录成功", cred);
                        }
                    } catch (Throwable e) {
                        close();
                        cb.onStep("fail", String.valueOf(e), null);
                    }
                }
            }, "ticket-flow").start();
        }

        public void close() {
            stopped = true;
            try { if (server != null) server.close(); } catch (Throwable ignored) { }
            server = null;
        }

        private int listen() {
            try {
                server = new ServerSocket(0, 8, java.net.InetAddress.getByName("127.0.0.1"));
                return server.getLocalPort();
            } catch (Throwable e) {
                return 0;
            }
        }

        /** 阻塞等一次回调，返回 query 里的 secret */
        private String acceptCallback() {
            try {
                while (!stopped) {
                    Socket s = server.accept();
                    try {
                        String head = readHead(s.getInputStream());
                        String secret = query(head, "secret");
                        String code = query(head, "code");
                        String out = "<html><body style=\"background:#0E1621;color:#F2F6FB;"
                                + "font:16px -apple-system;text-align:center;padding-top:40vh\">"
                                + "授权完成，可以回到抖IM 了</body></html>";
                        byte[] b = out.getBytes("UTF-8");
                        OutputStream os = s.getOutputStream();
                        os.write(("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\n"
                                + "Content-Length: " + b.length + "\r\nConnection: close\r\n\r\n").getBytes("UTF-8"));
                        os.write(b);
                        os.flush();
                        if (secret != null) return secret;
                        /*
                         * 有些流程回的是 code 而不是 secret（OAuth 那条）。
                         * 这里只认 secret，因为它才是 ticket 流程的凭据；
                         * code 那条要先换 token，属于另一套，不在这个类里。
                         */
                        if (code != null) return null;
                    } catch (Throwable ignored) {
                    }
                }
            } catch (Throwable ignored) { }
            return null;
        }

        /**
         * 拿 ticket_id + secret 去换凭据。
         *
         * 服务端在用户授权后还要处理一下，前几次可能返回空 —— 所以要轮询。
         * 上面那行 buildLoginUrl 里的 CREDENTIAL_ENDPOINT 就是这个地址。
         */
        private String pollCredential(String ticketId, String secret) {
            String url = "https://snap-access.cn-north-4.myhuaweicloud.com/snap-manager/v1/login/ticket"
                    + "?ticket_id=" + enc(ticketId) + "&secret=" + enc(secret);
            for (int i = 0; i < 60; i++) {
                if (stopped) return null;
                if (i > 0) try { Thread.sleep(1000L); } catch (Throwable ignored) { }
                Map<String, String> h = new LinkedHashMap<String, String>();
                h.put("Content-Type", "application/json;charset=UTF-8");
                h.put("plugin-name", "snap_jetbrains");
                h.put("plugin-version", "26.3.3");
                Resp r = http("GET", url, null, h);
                if (r.code != 200 || r.body == null) continue;
                // 凭据在 credential.access / securitytoken 里，原样存整段 JSON
                if (r.body.indexOf("securitytoken") >= 0 || r.body.indexOf("securityToken") >= 0) {
                    return r.body;
                }
            }
            return null;
        }
    }

    // ================================================================ device code（Cline / Qoder）

    /**
     * 标准设备码授权（RFC 8628），WorkOS 那套。
     *
     * 流程：
     *   1. POST authorize/device（带 client_id）→ 拿 device_code + user_code + 验证地址
     *   2. 把 user_code 显示给用户，并打开验证地址让他授权
     *   3. App 每隔 interval 秒 POST authenticate，问「授权了没」
     *      - authorization_pending → 还没，继续等
     *      - slow_down            → 太快了，拉长间隔
     *      - 200 + access_token   → 成功
     *
     * 这一类**不需要本地端口**，所以比 ticket 那套简单得多。
     */
    public static final class DeviceFlow {

        private static final String WORKOS_BASE = "https://api.workos.com";
        private static final String CLINE_CLIENT_ID = "client_01K3A541FN8TA3EPPHTD2325AR";

        private volatile boolean stopped;
        private Timer timer;

        public void start(final Cb cb) {
            new Thread(new Runnable() {
                public void run() {
                    try {
                        Map<String, String> h = new LinkedHashMap<String, String>();
                        h.put("Content-Type", "application/x-www-form-urlencoded");
                        Resp r = http("POST", WORKOS_BASE + "/user_management/authorize/device",
                                "client_id=" + enc(CLINE_CLIENT_ID), h);
                        if (r.code != 200) {
                            cb.onStep("fail", "申请设备码失败（HTTP " + r.code + "）", null);
                            return;
                        }
                        String deviceCode = field(r.body, "device_code");
                        String userCode = field(r.body, "user_code");
                        String verifyUrl = field(r.body, "verification_uri_complete");
                        if (verifyUrl.isEmpty()) verifyUrl = field(r.body, "verification_uri");
                        if (deviceCode.isEmpty() || userCode.isEmpty()) {
                            cb.onStep("fail", "设备码响应缺字段", null);
                            return;
                        }
                        int interval = 5;
                        try { interval = Integer.parseInt(field(r.body, "interval")); } catch (Throwable ignored) { }
                        if (interval < 1) interval = 5;
                        if (interval > 30) interval = 30;

                        // 让界面显示 user_code，并打开授权页
                        cb.onStep("code", userCode + "\n" + verifyUrl, null);

                        poll(deviceCode, interval, cb);
                    } catch (Throwable e) {
                        cb.onStep("fail", String.valueOf(e), null);
                    }
                }
            }, "device-flow").start();
        }

        public void close() {
            stopped = true;
            if (timer != null) { timer.cancel(); timer = null; }
        }

        private void poll(String deviceCode, int intervalSec, Cb cb) {
            long deadline = System.currentTimeMillis() + 300000L;   // 5 分钟
            int sec = intervalSec;
            while (!stopped && System.currentTimeMillis() < deadline) {
                try { Thread.sleep(sec * 1000L); } catch (Throwable ignored) { return; }
                if (stopped) return;
                Map<String, String> h = new LinkedHashMap<String, String>();
                h.put("Content-Type", "application/x-www-form-urlencoded");
                String body = "grant_type=" + enc("urn:ietf:params:oauth:grant-type:device_code")
                        + "&device_code=" + enc(deviceCode)
                        + "&client_id=" + enc(CLINE_CLIENT_ID);
                Resp r = http("POST", WORKOS_BASE + "/user_management/authenticate", body, h);
                if (r.code == 200) {
                    String token = field(r.body, "access_token");
                    String refresh = field(r.body, "refresh_token");
                    if (!token.isEmpty()) {
                        // 存成 token|refresh，调用时用前半段
                        cb.onStep("done", "登录成功", refresh.isEmpty() ? token : (token + "|" + refresh));
                        return;
                    }
                    cb.onStep("fail", "token 响应缺字段", null);
                    return;
                }
                String err = field(r.body, "error");
                if ("authorization_pending".equals(err)) continue;
                if ("slow_down".equals(err)) { sec = Math.min(30, sec + 2); continue; }
                if ("access_denied".equals(err)) { cb.onStep("fail", "授权被拒绝", null); return; }
                if ("expired_token".equals(err)) { cb.onStep("fail", "设备码过期，请重试", null); return; }
                // 其它错误：连续失败就放弃
                cb.onStep("fail", "轮询失败：" + (err.isEmpty() ? ("HTTP " + r.code) : err), null);
                return;
            }
            if (!stopped) cb.onStep("fail", "等授权超时", null);
        }
    }


    // ================================================================ 服务端下发登录地址（腾讯 CodeBuddy / WorkBuddy）

    /**
     * 腾讯那两家的真实登录流程 —— 登录页地址是**服务端下发**的。
     *
     * 之前我以为是「打开 codebuddy.cn/login?platform=ide 再加个随机 state」，
     * 结果登录页直接报「登录失败，请返回客户端点击『重新发起登录』重试」
     * （错误码 09c65c53）。因为 state 是服务端签发并与 authUrl 绑定的，
     * 客户端自己 UUID 造一个，服务端查不到这个 state，当场拒。
     *
     * 真实流程（对照 pack.js 的 buddy.ts，逐字段）：
     *   1. POST {endpoint}/v2/plugin/auth/state?platform=ide
     *      头：X-Domain / X-No-Authorization / X-No-User-Id /
     *          X-No-Enterprise-Id / X-No-Department-Info / User-Agent
     *      → { data: { state, authUrl } }   ← 这两个值都由服务端给
     *   2. 打开 authUrl（WorkBuddy 国际版还要再追加 version 和 loginSessionId）
     *   3. GET {endpoint}/v2/plugin/auth/token?state=xxx
     *      → data.accessToken / refreshToken / domain …
     *      未就绪时回 code 11217，继续轮询（1 秒一次，最多 5 分钟）
     *   4. GET {endpoint}/v2/plugin/login/account?state=xxx（Bearer token）
     *      → data.uid / nickname / enterpriseId / type，
     *        未就绪时回 code 12151，继续轮询
     *   5. 拼成凭据 JSON 存下来
     */
    public static final class AuthStateFlow {

        private volatile boolean stopped;

        /** 国内版 / 国际版的产品常量（pack.js 的 CODEBUDDY / WORKBUDDY） */
        private final String endpoint;
        private final String apiDomain;
        private final String platform;
        private final String productCode;
        private final String userAgent;
        private final boolean appendSessionParams;

        private AuthStateFlow(String endpoint, String apiDomain, String platform,
                              String productCode, String userAgent, boolean appendSessionParams) {
            this.endpoint = endpoint;
            this.apiDomain = apiDomain;
            this.platform = platform;
            this.productCode = productCode;
            this.userAgent = userAgent;
            this.appendSessionParams = appendSessionParams;
        }

        public static AuthStateFlow codebuddy() {
            return new AuthStateFlow("https://copilot.tencent.com", "copilot.tencent.com",
                    "ide", "codebuddy", "CodeBuddyIDE/1.106.1", false);
        }

        public static AuthStateFlow workbuddy() {
            return new AuthStateFlow("https://www.workbuddy.ai", "www.workbuddy.ai",
                    "workbuddy-ai", "workbuddy",
                    "WorkBuddy/5.5.2 WorkBuddy AI/5.5.2 CLI/5.5.2", true);
        }

        public void close() { stopped = true; }

        /** 起流程；cb 先给「去这个地址登录」，成功后给凭据 */
        public void start(final Cb cb) {
            new Thread(new Runnable() {
                public void run() {
                    try {
                        Map<String, String> h = new LinkedHashMap<String, String>();
                        h.put("X-Domain", apiDomain);
                        h.put("X-No-Authorization", "true");
                        h.put("X-No-User-Id", "true");
                        h.put("X-No-Enterprise-Id", "true");
                        h.put("X-No-Department-Info", "true");
                        h.put("User-Agent", userAgent);

                        Resp st = http("POST",
                                endpoint + "/v2/plugin/auth/state?platform=" + enc(platform), "", h);
                        if (st.code < 200 || st.code >= 300) {
                            cb.onStep("fail", "拿不到登录地址（HTTP " + st.code + "）", null);
                            return;
                        }
                        String state = field(st.body, "state");
                        String authUrl = field(st.body, "authUrl");
                        if (state.isEmpty() || authUrl.isEmpty()) {
                            cb.onStep("fail", "登录地址响应不完整", null);
                            return;
                        }
                        if (appendSessionParams) {
                            authUrl = appendSession(authUrl, "5.5.2");
                        }
                        cb.onStep("code", authUrl, null);

                        // ---- 轮询 token
                        long deadline = System.currentTimeMillis() + 300000L;
                        String access = "";
                        String refresh = "";
                        String domain = "";
                        while (!stopped && System.currentTimeMillis() < deadline) {
                            Thread.sleep(1000L);
                            Resp t = http("GET",
                                    endpoint + "/v2/plugin/auth/token?state=" + enc(state), null, h);
                            if (t.code == 200) {
                                access = field(t.body, "accessToken");
                                if (!access.isEmpty()) {
                                    refresh = field(t.body, "refreshToken");
                                    domain = field(t.body, "domain");
                                    break;
                                }
                            }
                        }
                        if (stopped) { cb.onStep("fail", "已取消", null); return; }
                        if (access.isEmpty()) { cb.onStep("fail", "登录超时（5 分钟）", null); return; }

                        // ---- 轮询账号信息
                        String uid = "";
                        String nickname = "";
                        String enterprise = "";
                        String accountType = "";
                        while (!stopped && System.currentTimeMillis() < deadline) {
                            Map<String, String> ah = new LinkedHashMap<String, String>();
                            ah.put("X-Domain", domain.isEmpty() ? apiDomain : domain);
                            ah.put("X-No-User-Id", "true");
                            ah.put("X-No-Enterprise-Id", "true");
                            ah.put("Authorization", "Bearer " + access);
                            ah.put("User-Agent", userAgent);
                            Resp a = http("GET",
                                    endpoint + "/v2/plugin/login/account?state=" + enc(state), null, ah);
                            if (a.code == 200) {
                                uid = field(a.body, "uid");
                                nickname = field(a.body, "nickname");
                                enterprise = field(a.body, "enterpriseId");
                                accountType = field(a.body, "type");
                                if (!uid.isEmpty() || !nickname.isEmpty()) break;
                            }
                            Thread.sleep(1000L);
                        }

                        /*
                         * 字段名跟 GeoSeek 的 BuddyLogin 对齐：主字段写 accessToken / uid，
                         * 同时保留 access_token / user_id 的旧写法做兼容。
                         * ApiClient.buddyHeaders 和 GeoSeek 的 XdPool.putAuth 都做双字段读取，
                         * 只要任意一边拿到 token 就能过鉴权。之前只写 access_token，
                         * 而兜底分支把整个 JSON 串当 Bearer 发，openresty 直接 401。
                         */
                        StringBuilder cred = new StringBuilder();
                        cred.append("{\"accessToken\":\"").append(esc(access)).append("\"");
                        cred.append(",\"access_token\":\"").append(esc(access)).append("\"");
                        if (!refresh.isEmpty()) {
                            cred.append(",\"refreshToken\":\"").append(esc(refresh)).append("\"");
                            cred.append(",\"refresh_token\":\"").append(esc(refresh)).append("\"");
                        }
                        if (!domain.isEmpty()) cred.append(",\"domain\":\"").append(esc(domain)).append("\"");
                        if (!uid.isEmpty()) {
                            cred.append(",\"uid\":\"").append(esc(uid)).append("\"");
                            cred.append(",\"user_id\":\"").append(esc(uid)).append("\"");
                        }
                        if (!nickname.isEmpty()) cred.append(",\"nickname\":\"").append(esc(nickname)).append("\"");
                        if (!enterprise.isEmpty()) cred.append(",\"enterprise_id\":\"").append(esc(enterprise)).append("\"");
                        if (!accountType.isEmpty()) cred.append(",\"account_type\":\"").append(esc(accountType)).append("\"");
                        cred.append("}");
                        cb.onStep("done", nickname.isEmpty() ? "登录成功" : ("登录成功 · " + nickname),
                                cred.toString());
                    } catch (Throwable e) {
                        if (!stopped) cb.onStep("fail", String.valueOf(e), null);
                    }
                }
            }, "auth-state-flow").start();
        }

        /** WorkBuddy 国际版要在 authUrl 上补 version 和 loginSessionId（pack.js 的 decorateLoginUrl） */
        private static String appendSession(String url, String version) {
            try {
                String u = url;
                u += (u.indexOf('?') >= 0 ? "&" : "?") + "version=" + enc(version);
                u += "&loginSessionId=" + enc(uuid());
                return u;
            } catch (Throwable e) {
                return url;
            }
        }

        private static String esc(String s) {
            if (s == null) return "";
            return s.replace("\\", "\\\\").replace("\"", "\\\"");
        }
    }

    // ================================================================ 公共

    static final class Resp {
        int code;
        String body = "";
    }

    static Resp http(String method, String url, String body, Map<String, String> headers) {
        Resp r = new Resp();
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setRequestMethod(method);
            c.setConnectTimeout(15000);
            c.setReadTimeout(30000);
            c.setInstanceFollowRedirects(false);
            c.setRequestProperty("Accept", "application/json");
            c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/147 Mobile Safari/537.36");
            if (headers != null) {
                for (Map.Entry<String, String> e : headers.entrySet()) {
                    if (e.getKey() != null && e.getValue() != null) {
                        c.setRequestProperty(e.getKey(), e.getValue());
                    }
                }
            }
            if (body != null) {
                c.setDoOutput(true);
                byte[] b = body.getBytes("UTF-8");
                c.setFixedLengthStreamingMode(b.length);
                OutputStream os = c.getOutputStream();
                os.write(b);
                os.flush();
                os.close();
            }
            r.code = c.getResponseCode();
            r.body = readAll(c.getInputStream());
            if (r.body.isEmpty()) r.body = readAll(c.getErrorStream());
            return r;
        } catch (Throwable e) {
            r.code = -1;
            r.body = "";
            return r;
        } finally {
            if (c != null) try { c.disconnect(); } catch (Throwable ignored) { }
        }
    }

    private static String readHead(InputStream in) {
        try {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            int a = -1, b = -1, c = -1, d = -1;
            while (true) {
                int x = in.read();
                if (x < 0) break;
                bo.write(x);
                a = b; b = c; c = d; d = x;
                if (a == 13 && b == 10 && c == 13 && d == 10) break;
                if (bo.size() > 16384) break;
            }
            return new String(bo.toByteArray(), "UTF-8");
        } catch (Throwable e) {
            return "";
        }
    }

    private static String query(String head, String key) {
        if (head == null) return null;
        int sp = head.indexOf(' ');
        if (sp < 0) return null;
        int sp2 = head.indexOf(' ', sp + 1);
        if (sp2 < 0) return null;
        String target = head.substring(sp + 1, sp2);
        int q = target.indexOf('?');
        if (q < 0) return null;
        for (String kv : target.substring(q + 1).split("&")) {
            int e = kv.indexOf('=');
            if (e > 0 && kv.substring(0, e).equals(key)) {
                try { return java.net.URLDecoder.decode(kv.substring(e + 1), "UTF-8"); }
                catch (Throwable ignored) { return kv.substring(e + 1); }
            }
        }
        return null;
    }

    static String field(String json, String key) {
        if (json == null) return "";
        int k = json.indexOf("\"" + key + "\"");
        if (k < 0) return "";
        int colon = json.indexOf(':', k);
        if (colon < 0) return "";
        int i = colon + 1;
        while (i < json.length() && Character.isWhitespace(json.charAt(i))) i++;
        if (i >= json.length()) return "";
        if (json.charAt(i) == '"') {
            int j = i + 1;
            StringBuilder sb = new StringBuilder();
            while (j < json.length()) {
                char ch = json.charAt(j);
                if (ch == '\\') {
                    /*
                     * 必须处理反斜杠 u 的四位十六进制转义。
                     *
                     * auth/state 返回的 authUrl 里 & 是反斜杠 u0026 这种转义形式：
                     *   "...login?platform=ide\\u0026state=xxx"
                     * 之前这里只取反斜杠后一个字符，把那个转义硬拆成 "u0026"，
                     * 结果 URL 里两个查询参数粘成一坨、state 传不过去，
                     * 登录页报「登录链接不完整…错误码 22d8cbac」。
                     */
                    if (j + 1 < json.length() && json.charAt(j + 1) == 'u'
                            && j + 5 < json.length()) {
                        try {
                            sb.append((char) Integer.parseInt(json.substring(j + 2, j + 6), 16));
                            j += 6;
                            continue;
                        } catch (Throwable ignored) { }
                    }
                    sb.append(json.charAt(j + 1));
                    j += 2;
                    continue;
                }
                if (ch == '"') break;
                sb.append(ch);
                j++;
            }
            return sb.toString();
        }
        int j = i;
        while (j < json.length()) {
            char ch = json.charAt(j);
            if (ch == ',' || ch == '}' || ch == ']') break;
            j++;
        }
        return json.substring(i, j).trim();
    }

    private static String readAll(InputStream in) {
        if (in == null) return "";
        try {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            return new String(bo.toByteArray(), "UTF-8");
        } catch (Throwable e) {
            return "";
        } finally {
            try { in.close(); } catch (Throwable ignored) { }
        }
    }

    static String enc(String s) {
        try { return URLEncoder.encode(s == null ? "" : s, "UTF-8"); } catch (Throwable e) { return ""; }
    }

    static String uuid() {
        return java.util.UUID.randomUUID().toString();
    }

    static String hex(int bytes) {
        StringBuilder sb = new StringBuilder(bytes * 2);
        java.util.Random r = new java.util.Random();
        for (int i = 0; i < bytes; i++) {
            String h = Integer.toHexString(r.nextInt(256));
            if (h.length() == 1) sb.append('0');
            sb.append(h);
        }
        return sb.toString();
    }
}
