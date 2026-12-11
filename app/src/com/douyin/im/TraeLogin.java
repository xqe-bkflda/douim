package com.douyin.im;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.security.MessageDigest;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * TRAE（字节跳动）的登录 —— 本机收 OAuth 回调那一套。
 *
 * 为什么不能像豆包那样「开网页取 cookie」
 * --------------------------------------
 * TRAE 不靠 cookie 认证。它的登录是：
 *
 *   1. 本机监听 127.0.0.1:18080 当回调端
 *   2. 打开 consoleHost/authorization?<参数>，其中 auth_callback_url
 *      指向上面的本机端口
 *   3. 用户登录完，TRAE 把结果 302 回本机，**参数在 query 里**：
 *        userInfo={"UserID":"…","ScreenName":"…","TenantID":"…"}
 *        userJwt={"Token":"…","RefreshToken":"…"}
 *        refreshToken=…
 *   4. 拿 RefreshToken 去 oauthHost 换正式 access_token
 *   5. 之后所有对话带一整套 Cloud-IDE 专有头
 *
 * 这套参数是照 xdpool 的 vendor/channel-pack/src/trae.ts 移植的，
 * 包括那些看起来莫名其妙的固定值（x_os_version=1.0、x_app_type=stable、
 * ClientSecret="-"），它们都是对端校验过的，不能省。
 *
 * 注意：登录成功后存进 AppState 的是「token|uid」拼起来的字符串，
 * ApiClient 的 trae 分支再按这个格式拆开拼专有头。
 */
public final class TraeLogin {

    /** 回调端口。pack 里写死 18080；占用了就顺延。 */
    private static final int PREFERRED_PORT = 18080;

    /** 控制台（拼授权页用） */
    private static final String CONSOLE_HOST = "https://www.trae.cn";
    /** OAuth 服务（换 token / 取用户信息） */
    private static final String OAUTH_HOST = "https://api.trae.com.cn";

    private static final String EXCHANGE_PATH = "/cloudide/api/v3/trae/oauth/ExchangeToken";
    private static final String USER_INFO_PATH = "/cloudide/api/v3/trae/GetUserInfo";

    /** 客户端固定标识，来自 TRAE 桌面端 */
    private static final String CLIENT_ID = "en1oxy7wnw8j9n";
    private static final String APP_ID = "6eefa01c-1036-4c7e-9ca5-d891f63bfcd8";
    private static final String IDE_VERSION = "0.1.52";
    private static final String IDE_VERSION_CODE = "20260811";
    private static final String PLUGIN_VERSION = "2.3.62834";
    private static final String USER_AGENT = "Trae/0.1.52";

    private final java.lang.ref.WeakReference<android.app.Activity> actRef;

    private volatile ServerSocket server;
    private volatile boolean done;

    public interface Done {
        /** ok=true 时 value 是 "accessToken|uid"；失败时 reason 是给用户看的话 */
        void onDone(boolean ok, String value, String reason);
    }

    public TraeLogin(android.app.Activity a) {
        actRef = new java.lang.ref.WeakReference<android.app.Activity>(a);
    }

    public boolean isRunning() {
        return server != null && !done;
    }

    public void cancel() {
        done = true;
        closeServer();
    }

    /**
     * 开始登录。
     *
     * 返回的 loginUrl 要交给界面去打开（WebView 或系统浏览器都行）——
     * 回调走本机端口，所以**必须在同一个进程里能收到**。
     */
    public String start(final Done cb) {
        done = false;
        // 机器 / 设备 id：登录后不能变，一变服务端就当新设备
        final String machineId = stableId("machine");
        final String deviceId = stableId("device");

        int port;
        try {
            port = listen();
        } catch (Throwable e) {
            if (cb != null) cb.onDone(false, null, "本机 18080 端口起不来：" + e);
            return "";
        }
        final int boundPort = port;
        final String callbackUrl = "http://127.0.0.1:" + boundPort + "/authorize";
        final String loginUrl = buildLoginUrl(machineId, deviceId, callbackUrl);

        Thread t = new Thread(new Runnable() {
            public void run() {
                acceptLoop(machineId, deviceId, cb);
            }
        }, "trae-login");
        t.setDaemon(true);
        t.start();
        return loginUrl;
    }

    // ================================================================ 授权地址

    /**
     * 拼授权地址。
     *
     * 参数名一个都不能改：
     *   `auth_callback_url` —— 不是 callback_url；pack 的注释专门强调过这条；
     *   `login_trace_id`     —— 由 machineId+deviceId 哈希出来，不是随机串；
     *   `x_os_version`       —— 固定 "1.0"（不是真的系统版本）。
     */
    static String buildLoginUrl(String machineId, String deviceId, String callbackUrl) {
        StringBuilder sb = new StringBuilder(CONSOLE_HOST).append("/authorization?");
        append(sb, "login_version", "1");
        append(sb, "auth_from", "solo");
        append(sb, "login_channel", "native_ide");
        append(sb, "plugin_version", PLUGIN_VERSION);
        append(sb, "auth_type", "local");
        append(sb, "client_id", CLIENT_ID);
        append(sb, "redirect", "0");
        append(sb, "login_trace_id", traceId(machineId, deviceId));
        append(sb, "auth_callback_url", callbackUrl);
        append(sb, "machine_id", machineId);
        append(sb, "device_id", deviceId);
        append(sb, "x_device_id", deviceId);
        append(sb, "x_machine_id", machineId);
        append(sb, "x_device_brand", "PC");
        append(sb, "x_device_type", "PC");
        append(sb, "x_os_version", "1.0");
        append(sb, "x_app_version", IDE_VERSION);
        append(sb, "x_app_type", "stable");
        // 去掉最后的 &
        if (sb.charAt(sb.length() - 1) == '&') sb.setLength(sb.length() - 1);
        return sb.toString();
    }

    private static void append(StringBuilder sb, String k, String v) {
        sb.append(enc(k)).append('=').append(enc(v)).append('&');
    }

    private static String traceId(String machineId, String deviceId) {
        return sha256(machineId + "|" + deviceId).substring(0, 32);
    }

    // ================================================================ 本机端口

    private int listen() throws Exception {
        ServerSocket ss = null;
        try {
            ss = new ServerSocket(PREFERRED_PORT, 4, InetAddress.getByName("127.0.0.1"));
        } catch (Throwable e) {
            // 首选端口被占，顺延到随机端口（回调 URL 会带上实际端口）
            ss = new ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"));
        }
        server = ss;
        return ss.getLocalPort();
    }

    private void closeServer() {
        ServerSocket ss = server;
        server = null;
        if (ss != null) try { ss.close(); } catch (Throwable ignored) { }
    }

    /** 等一次回调，收到就换 token */
    private void acceptLoop(String machineId, String deviceId, Done cb) {
        ServerSocket ss = server;
        if (ss == null) return;
        try {
            ss.setSoTimeout(10 * 60 * 1000); // 10 分钟，和 pack 一致
            while (!done) {
                Socket sock;
                try {
                    sock = ss.accept();
                } catch (Throwable e) {
                    break; // 超时或关闭
                }
                handleOne(sock, machineId, deviceId, cb);
                if (done) break;
            }
        } catch (Throwable ignored) {
        } finally {
            closeServer();
        }
    }

    private void handleOne(Socket sock, String machineId, String deviceId, Done cb) {
        String path = "/";
        try {
            sock.setSoTimeout(15000);
            InputStream in = sock.getInputStream();
            ByteArrayOutputStream head = new ByteArrayOutputStream();
            int prev3 = 0, prev2 = 0, prev1 = 0, c;
            while ((c = in.read()) >= 0) {
                head.write(c);
                if (prev3 == '\r' && prev2 == '\n' && prev1 == '\r' && c == '\n') break;
                prev3 = prev2; prev2 = prev1; prev1 = c;
                if (head.size() > 16384) break;
            }
            String requestLine = head.toString("UTF-8").split("\r\n")[0];
            int sp = requestLine.indexOf(' ');
            if (sp >= 0) {
                int sp2 = requestLine.indexOf(' ', sp + 1);
                path = sp2 > sp ? requestLine.substring(sp + 1, sp2) : requestLine.substring(sp + 1);
            }
        } catch (Throwable ignored) {
        }

        if (!path.startsWith("/authorize")) {
            reply(sock, 404, "not found");
            return;
        }

        Map<String, String> q = parseQuery(path);
        String refreshToken = q.get("refreshToken");
        if (refreshToken == null) refreshToken = "";
        String userJwt = q.get("userJwt");
        String userInfo = q.get("userInfo");
        String uid = jsonStr(userInfo, "UserID");
        String nick = jsonStr(userInfo, "ScreenName");
        String tenant = jsonStr(userInfo, "TenantID");
        if (refreshToken.isEmpty()) refreshToken = jsonStr(userJwt, "RefreshToken");
        String jwtToken = jsonStr(userJwt, "Token");

        String access;
        String finalUid = uid;
        if (!refreshToken.isEmpty()) {
            String[] ex = exchangeToken(refreshToken);
            if (ex == null) {
                reply(sock, 500, "TRAE 换 token 失败");
                done = true;
                if (cb != null) cb.onDone(false, null, "TRAE 换 token 失败");
                return;
            }
            access = ex[0];
            if (finalUid.isEmpty()) finalUid = ex[1];
            if (finalUid.isEmpty()) finalUid = fetchUid(access);
        } else if (!jwtToken.isEmpty()) {
            access = jwtToken;
        } else {
            reply(sock, 400, "回调里没有 token");
            done = true;
            if (cb != null) cb.onDone(false, null, "TRAE 回调里没有 token，可能登录没走完");
            return;
        }

        reply(sock, 200, "TRAE 登录成功" + (nick.isEmpty() ? "" : "：" + nick) + "，可以关掉这个页面了。");
        done = true;
        closeServer();
        String value = access + "|" + finalUid;
        AppState.setAccountName(AppState.activeAccount(), nick.isEmpty() ? "" : nick);
        if (cb != null) cb.onDone(true, value, null);
    }

    /** POST ExchangeToken，返回 [accessToken, uid]；失败 null */
    private String[] exchangeToken(String refreshToken) {
        String body = "{\"ClientID\":\"" + esc(CLIENT_ID) + "\",\"RefreshToken\":\""
                + esc(refreshToken) + "\",\"ClientSecret\":\"-\",\"UserID\":\"\"}";
        String resp = post(OAUTH_HOST + EXCHANGE_PATH, body);
        if (resp == null) return null;
        String access = jsonStr(resp, "Token");
        if (access.isEmpty()) access = jsonStr(resp, "token");
        if (access.isEmpty()) access = jsonStr(resp, "accessToken");
        if (access.isEmpty()) return null;
        String uid = jsonStr(resp, "UserID");
        if (uid.isEmpty()) uid = jsonStr(resp, "UserId");
        return new String[]{access, uid};
    }

    /** 用 access token 再问一次 uid（回调里没带时兜底） */
    private String fetchUid(String access) {
        String body = "{\"ReqSource\":\"IDE\",\"IDEVersion\":\"" + esc(IDE_VERSION) + "\"}";
        Map<String, String> h = new LinkedHashMap<String, String>();
        h.put("Content-Type", "application/json");
        h.put("Accept", "application/json");
        h.put("User-Agent", USER_AGENT);
        h.put("X-Cloudide-Token", access);
        String resp = post(OAUTH_HOST + USER_INFO_PATH, body, h);
        if (resp == null) return "";
        String uid = jsonStr(resp, "UserID");
        if (uid.isEmpty()) uid = jsonStr(resp, "UserId");
        return uid;
    }

    private String post(String url, String body) {
        Map<String, String> h = new LinkedHashMap<String, String>();
        h.put("Content-Type", "application/json");
        h.put("Accept", "application/json");
        h.put("User-Agent", USER_AGENT);
        return post(url, body, h);
    }

    private String post(String url, String body, Map<String, String> headers) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setRequestMethod("POST");
            c.setConnectTimeout(15000);
            c.setReadTimeout(30000);
            c.setDoOutput(true);
            for (Map.Entry<String, String> e : headers.entrySet()) {
                c.setRequestProperty(e.getKey(), e.getValue());
            }
            byte[] b = body.getBytes("UTF-8");
            c.setFixedLengthStreamingMode(b.length);
            OutputStream os = c.getOutputStream();
            os.write(b);
            os.flush();
            os.close();
            int code = c.getResponseCode();
            InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            String text = readAll(in);
            if (code < 200 || code >= 300) {
                LogStore.add("API: TRAE " + url + " HTTP " + code + " " + clip(text, 160));
                return null;
            }
            return text;
        } catch (Throwable e) {
            LogStore.add("API: TRAE 请求异常 " + e);
            return null;
        } finally {
            if (c != null) try { c.disconnect(); } catch (Throwable ignored) { }
        }
    }

    private static String readAll(InputStream in) {
        if (in == null) return "";
        try {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            return new String(bo.toByteArray(), "UTF-8");
        } catch (Throwable e) {
            return "";
        } finally {
            try { in.close(); } catch (Throwable ignored) { }
        }
    }

    private static void reply(Socket sock, int code, String text) {
        try {
            String html = "<!doctype html><meta charset=utf-8><title>TRAE</title>"
                    + "<div style=\"font:16px sans-serif;padding:40px;text-align:center\">"
                    + esc(text) + "</div>";
            byte[] b = html.getBytes("UTF-8");
            OutputStream os = sock.getOutputStream();
            String head = "HTTP/1.1 " + code + " " + (code == 200 ? "OK" : "ERR") + "\r\n"
                    + "Content-Type: text/html; charset=utf-8\r\n"
                    + "Content-Length: " + b.length + "\r\n"
                    + "Connection: close\r\n\r\n";
            os.write(head.getBytes("UTF-8"));
            os.write(b);
            os.flush();
        } catch (Throwable ignored) {
        } finally {
            try { sock.close(); } catch (Throwable ignored) { }
        }
    }

    // ================================================================ 小件

    static Map<String, String> parseQuery(String path) {
        Map<String, String> out = new LinkedHashMap<String, String>();
        int q = path.indexOf('?');
        if (q < 0) return out;
        String qs = path.substring(q + 1);
        for (String part : qs.split("&")) {
            if (part.isEmpty()) continue;
            int eq = part.indexOf('=');
            if (eq <= 0) continue;
            try {
                String k = URLDecoder.decode(part.substring(0, eq), "UTF-8");
                String v = URLDecoder.decode(part.substring(eq + 1), "UTF-8");
                out.put(k, v);
            } catch (Throwable ignored) { }
        }
        return out;
    }

    private static String jsonStr(String json, String key) {
        if (json == null || json.isEmpty()) return "";
        int k = json.indexOf("\"" + key + "\"");
        if (k < 0) return "";
        int colon = json.indexOf(':', k + key.length() + 2);
        if (colon < 0) return "";
        int i = colon + 1;
        while (i < json.length() && Character.isWhitespace(json.charAt(i))) i++;
        if (i >= json.length() || json.charAt(i) != '"') return "";
        i++;
        StringBuilder sb = new StringBuilder();
        while (i < json.length()) {
            char ch = json.charAt(i);
            if (ch == '\\') { i += 2; continue; }
            if (ch == '"') break;
            sb.append(ch);
            i++;
        }
        return sb.toString();
    }

    /** 稳定的机器/设备 id：登录后不能变，否则服务端当新设备 */
    private static String stableId(String kind) {
        String seed = "";
        try {
            if (AppState.uid != null) seed = AppState.uid;
        } catch (Throwable ignored) { }
        if (seed.isEmpty()) seed = "douim";
        String h = sha256("trae:" + kind + ":" + seed);
        // 拼成 UUID 形状
        return h.substring(0, 8) + "-" + h.substring(8, 12) + "-" + h.substring(12, 16)
                + "-" + h.substring(16, 20) + "-" + h.substring(20, 32);
    }

    private static String sha256(String s) {
        try {
            MessageDigest d = MessageDigest.getInstance("SHA-256");
            byte[] b = d.digest(s.getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder(b.length * 2);
            for (byte x : b) {
                String h = Integer.toHexString(x & 0xFF);
                if (h.length() == 1) sb.append('0');
                sb.append(h);
            }
            return sb.toString();
        } catch (Throwable e) {
            return UUID.randomUUID().toString().replace("-", "");
        }
    }

    private static String enc(String s) {
        try { return URLEncoder.encode(s == null ? "" : s, "UTF-8"); }
        catch (Throwable e) { return s == null ? "" : s; }
    }

    private static String esc(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private static String clip(String s, int n) {
        if (s == null) return "";
        String t = s.replace('\n', ' ').trim();
        return t.length() <= n ? t : t.substring(0, n) + "…";
    }
}
