package com.douyin.im;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URL;
import java.security.SecureRandom;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * 超级麦吉（letsmagic.cn）真实聊天通道。
 *
 * 网页版根本不走 /v1/chat/completions —— 那个端点会回 401。真正的聊天走
 * Socket.IO（Engine.IO v4 over WebSocket）连到 /im 命名空间：
 *
 *   wss://i-magic-service.letsmagic.cn/socket.io/?EIO=4&transport=websocket
 *
 * 帧序列（2026-12-10 真实抓包）：
 *   0{...}                              服务端 open
 *   → 40/im                             连命名空间
 *   40/im{"sid":...}                    确认
 *   → 42/im,1["login",{context,data}]   认证（Bearer jwt 放 context.authorization）
 *   43/im,1[{code:1000,...}]            login ack
 *   → 42/im,2["chat",{context,data,conversation_id}]
 *   42/im,["intermediate",{seq:{message:{super_magic_chunk:{choices:[{delta:{content}}]}}}}]
 *   42/im,["intermediate",...finish_reason:"stop"]   结束
 *
 * 会话 id（conversation_id / topic_id）必须先 POST /api/v1/super-agent/topics
 * 创建拿到。组织码头必须是小写 organization-code（大写 X-Organization-Code
 * 会回 2182 用户所在组织不存在）。
 *
 * 这里不依赖任何第三方库，手写 RFC6455 帧 + TLS/SNI，跟 ImClient 的写法一致。
 */
public final class MagicSocketClient {
    private MagicSocketClient() { }

    static final String HOST = "i-magic-service.letsmagic.cn";
    static final String WS_PATH = "/socket.io/?EIO=4&transport=websocket";
    static final String API = "https://i-magic-service.letsmagic.cn";
    static final String ORIGIN = "https://www.letsmagic.cn";

    public static final class Result {
        public boolean ok;
        public String text = "";
        public String error = "";
        public int http;
    }

    /** 主入口：cred 是 magicrewRead() 抓回来的 JSON（jwt/org/user_id/magic_id/project_id） */
    public static Result chat(String cred, String model, String user, int timeoutMs, String system) {
        Result out = new Result();
        try {
            String jwt = js(cred, "jwt");
            String org = js(cred, "org");
            String uid = js(cred, "user_id");
            String mid = js(cred, "magic_id");
            String pid = js(cred, "project_id");
            String tid = js(cred, "topic_id");
            if (jwt.isEmpty()) { out.error = "凭据里没有 jwt（请重新取凭据）"; return out; }
            if (org.isEmpty()) { out.error = "凭据里没有 organization_code"; return out; }

            if (pid.isEmpty()) {
                String pj = fetchCurrentProject(jwt, org);
                pid = js(pj, "id");
                if (tid.isEmpty()) tid = js(pj, "current_topic_id");
            }

            // 1) 建一个 topic，拿 conversation_id / chat_topic_id
            String name = "DSH-" + System.currentTimeMillis();
            String tj = createTopic(jwt, org, pid, name);
            String convId = js(tj, "chat_conversation_id");
            String topicId = js(tj, "chat_topic_id");
            if (convId.isEmpty()) convId = js(cred, "conversation_id");
            if (topicId.isEmpty()) topicId = tid;
            if (convId.isEmpty() || topicId.isEmpty()) {
                out.error = "建会话失败：" + brief(tj);
                return out;
            }

            // 2) WebSocket 上 login → chat → 收流
            String answer = wsChat(jwt, org, uid, mid, model, user, system, convId, topicId, timeoutMs);
            if (answer == null) { out.error = "连接或认证失败"; return out; }
            if (answer.startsWith("ERR:")) { out.error = answer.substring(4); return out; }
            out.text = answer;
            out.ok = !answer.isEmpty();
            if (!out.ok) out.error = "没收到回复";
            out.http = 101;
        } catch (Throwable e) {
            out.error = brief(String.valueOf(e));
        }
        return out;
    }

    /** 取当前项目页地址，供界面上的「打开项目页」按钮跳转 */
    public static String projectPageUrl(String cred) {
        if (cred == null) return "";
        String jwt = js(cred, "jwt");
        String org = js(cred, "org");
        String pid = js(cred, "project_id");
        String tid = js(cred, "topic_id");
        if (jwt.isEmpty() || org.isEmpty()) return "";
        if (pid.isEmpty()) {
            String pj = fetchCurrentProject(jwt, org);
            pid = js(pj, "id");
            if (tid.isEmpty()) tid = js(pj, "current_topic_id");
        }
        if (pid.isEmpty()) return "";
        String url = ORIGIN + "/global/super/" + pid;
        if (!tid.isEmpty()) url += "/" + tid;
        return url;
    }

    // ------------------------------------------------------------ HTTP 建会话

    /**
     * 凭据里没带 project_id 时，从服务端拿当前项目。
     * GET /api/v1/super-agent/projects/queries
     *   → {"code":1000,"data":{"list":[{"id":"...","current_topic_id":"..."}]}}
     * 只认 jwt + organization-code，不依赖页面 URL / localStorage。
     */
    private static String fetchCurrentProject(String jwt, String org) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(API + "/api/v1/super-agent/projects/queries")
                    .openConnection();
            c.setRequestMethod("GET");
            c.setConnectTimeout(12000);
            c.setReadTimeout(15000);
            c.setRequestProperty("Authorization", "Bearer " + jwt);
            c.setRequestProperty("organization-code", org);   // 必须小写
            c.setRequestProperty("language", "zh_CN");
            c.setRequestProperty("Accept", "application/json");
            c.setRequestProperty("Referer", ORIGIN + "/");
            c.setRequestProperty("Origin", ORIGIN);
            InputStream in = c.getResponseCode() < 400 ? c.getInputStream() : c.getErrorStream();
            return readAll(in);
        } catch (Throwable e) {
            return "";
        } finally {
            if (c != null) try { c.disconnect(); } catch (Throwable ignored) { }
        }
    }

    private static String createTopic(String jwt, String org, String pid, String name) throws Exception {
        String url = API + "/api/v1/super-agent/topics";
        String body = "{\"project_id\":\"" + esc(pid) + "\",\"topic_name\":\""
                + esc(name) + "\",\"project_mode\":\"general\"}";
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setRequestMethod("POST");
        c.setConnectTimeout(15000);
        c.setReadTimeout(20000);
        c.setDoOutput(true);
        c.setRequestProperty("Content-Type", "application/json");
        c.setRequestProperty("Authorization", "Bearer " + jwt);
        c.setRequestProperty("organization-code", org);   // 必须小写
        c.setRequestProperty("language", "zh_CN");
        c.setRequestProperty("Referer", ORIGIN + "/");
        c.setRequestProperty("Origin", ORIGIN);
        OutputStream os = c.getOutputStream();
        os.write(body.getBytes("UTF-8"));
        os.flush();
        os.close();
        InputStream in = c.getResponseCode() < 400 ? c.getInputStream() : c.getErrorStream();
        String s = readAll(in);
        try { c.disconnect(); } catch (Throwable ignored) { }
        return s;
    }

    // ------------------------------------------------------------ WebSocket 主流程

    private static String wsChat(String jwt, String org, String uid, String mid,
                                 String model, String user, String system, String convId, String topicId,
                                 int timeoutMs) throws Exception {
        if (timeoutMs < 10000) timeoutMs = 30000;

        Socket plain = new Socket();
        plain.setTcpNoDelay(true);
        plain.connect(new InetSocketAddress(HOST, 443), 15000);
        plain.setSoTimeout(timeoutMs);
        SSLSocketFactory f = (SSLSocketFactory) SSLSocketFactory.getDefault();
        SSLSocket s = (SSLSocket) f.createSocket(plain, HOST, 443, true);
        if (android.os.Build.VERSION.SDK_INT >= 24) {
            SSLParameters p = s.getSSLParameters();
            p.setEndpointIdentificationAlgorithm("HTTPS");
            s.setSSLParameters(p);
        }
        s.startHandshake();
        InputStream in = s.getInputStream();
        OutputStream out = s.getOutputStream();

        try {
            // ---- HTTP Upgrade ----
            byte[] rk = new byte[16];
            new SecureRandom().nextBytes(rk);
            String key = android.util.Base64.encodeToString(rk, android.util.Base64.NO_WRAP);
            String req = "GET " + WS_PATH + " HTTP/1.1\r\n"
                    + "Host: " + HOST + "\r\n"
                    + "Upgrade: websocket\r\n"
                    + "Connection: Upgrade\r\n"
                    + "Sec-WebSocket-Key: " + key + "\r\n"
                    + "Sec-WebSocket-Version: 13\r\n"
                    + "Origin: " + ORIGIN + "\r\n\r\n";
            out.write(req.getBytes("UTF-8"));
            out.flush();
            String handshake = readHttpHeaders(in);
            if (!handshake.contains(" 101")) {
                return "ERR:WS升级失败 " + brief(handshake.replace("\r", " ").replace("\n", " "));
            }

            // ---- Engine.IO open: 0{...} ----
            String f0 = readFrame(in);
            if (f0 == null || !f0.startsWith("0")) {
                return "ERR:没收到 open 帧 " + brief(String.valueOf(f0));
            }

            // ---- connect to namespace: 40/im ----
            sendText(out, "40/im");
            String f40 = readUntil(in, "40/im", timeoutMs);
            if (f40 == null) return "ERR:命名空间连接超时";

            // ---- login (ack id 1) ----
            long ts = System.currentTimeMillis();
            String loginCtx = "{\"timestamp\":" + ts
                    + ",\"authorization\":\"" + esc(jwt) + "\""
                    + ",\"organization_code\":\"" + esc(org) + "\""
                    + ",\"language\":\"zh_CN\",\"signature\":\"\"}";
            String loginFrame = "42/im,1[\"login\",{\"context\":" + loginCtx + ",\"data\":{}}]";
            sendText(out, loginFrame);
            String loginAck = readUntil(in, "43/im,1", timeoutMs);
            if (loginAck == null) return "ERR:login 未确认";

            // ---- chat (ack id 2) ----
            String payload = buildChatPayload(jwt, org, uid, model, user, system, convId, topicId, mid);
            sendText(out, "42/im,2" + payload);

            // ---- 收流：intermediate 里的 super_magic_chunk ----
            StringBuilder answer = new StringBuilder();
            long deadline = System.currentTimeMillis() + timeoutMs;
            while (System.currentTimeMillis() < deadline) {
                String fr = readFrame(in);
                if (fr == null) break;                    // close / EOF
                if (fr.equals("2")) { sendText(out, "3"); continue; }   // ping → pong
                /*
                 * chat 的错误 ack：43/im,2[{"code":3007,"message":"参数 ... 错误"}]。
                 * 之前这帧被当成普通 ack 忽略，一直读到超时 → 用户只看到 Read timed out，
                 * 真正的 3007 原因丢了。现在 code != 1000 立即带原文返回。
                 */
                if (fr.startsWith("43/im,2")) {
                    String cc = jsNum(fr, "code");   // code 是数字，不能用 js()
                    // 取不到 code 时不当成错误（比如 ack 形状不同），继续等正文
                    if (!cc.isEmpty() && !"1000".equals(cc)) {
                        return "ERR:chat 被拒 code=" + cc + " " + brief(js(fr, "message"));
                    }
                    continue;
                }
                if (!fr.startsWith("42/im")) continue;    // 其它 ack / 40 / 控制帧忽略
                if (fr.indexOf("intermediate") < 0) continue;
                String chunk = chunkContent(fr);
                if (chunk != null) answer.append(chunk);
                if (isStop(fr)) break;
            }
            if (answer.length() == 0) return "ERR:没收到正文（可能模型仍在生成，稍后再试）";
            return answer.toString();
        } finally {
            try { s.close(); } catch (Throwable ignored) { }
            try { plain.close(); } catch (Throwable ignored) { }
        }
    }

    /** 只要有内容就返回，否则一直读到超时（用于 open/connect 确认） */
    private static String readUntil(InputStream in, String prefix, int timeoutMs) throws Exception {
        long deadline = System.currentTimeMillis() + Math.min(timeoutMs, 15000);
        while (System.currentTimeMillis() < deadline) {
            String fr = readFrame(in);
            if (fr == null) return null;
            if (fr.equals("2")) { continue; }
            if (fr.startsWith(prefix)) return fr;
        }
        return null;
    }

    // ------------------------------------------------------------ chat payload

    private static String buildChatPayload(String jwt, String org, String uid, String model,
                                           String user, String system, String convId, String topicId, String mid) {
        long ts = System.currentTimeMillis();
        String id = randId();
        /*
         * 超级麦吉的 Socket.IO 协议没有独立的 role:system 通道，
         * 只能把人设拼进正文最前面。用【】包一下，明确告诉模型：
         * 前半段是说话设定（照着做，别念出来），后半段才是要回的消息。
         * 之前 system 参数一路传进来却被 wsChat/buildChatPayload 丢掉，
         * 模型只看到裸的「你好」，于是回成「这条可以根据口吻选择…」的顾问腔。
         */
        String text;
        if (system != null && !system.trim().isEmpty()) {
            text = "【说话设定，照着做，不要念出来】\n" + system.trim()
                 + "\n\n【对方的消息，直接回这一句】\n" + (user == null ? "" : user);
        } else {
            text = user == null ? "" : user;
        }
        // rich_text.content 本身是一个 JSON 字符串，要再转义一层放进 message
        String doc = "{\"type\":\"doc\",\"content\":[{\"type\":\"paragraph\",\"attrs\":"
                + "{\"suggestion\":\"\",\"wechatMediaState\":null,\"wechatInstruction\":false},"
                + "\"content\":[{\"type\":\"text\",\"text\":\"" + esc(text) + "\"}]}]}";
        String modelObj = "{\"model_id\":\"" + esc(model) + "\",\"model_name\":\"" + esc(model)
                + "\",\"model_icon\":\"\"}";
        String imageObj = "{\"model_id\":\"doubao-seedream-5-0-lite\","
                + "\"model_name\":\"Seedream 5.0 Lite\",\"model_icon\":\"\"}";
        String msg = "{\"type\":\"rich_text\",\"rich_text\":{"
                + "\"content\":" + q(doc)
                + ",\"instructs\":[{\"value\":\"normal\"}]"
                + ",\"extra\":{\"super_agent\":{\"mentions\":[],\"chat_mode\":\"normal\""
                + ",\"topic_pattern\":\"general\",\"model\":" + modelObj
                + ",\"enable_web_search\":true,\"image_model\":" + imageObj
                + ",\"dynamic_params\":{\"message_version\":\"v2\"}}}}"
                + ",\"app_message_id\":\"" + id + "\",\"super_message_id\":\"" + id + "\"}";
        // conversation_id 必须放在 data 里；放顶层服务器回 3007「参数 data.conversation_id 错误」
        String data = "{\"message\":" + msg
                + ",\"send_timestamp\":" + ts + ",\"send_time\":" + ts
                + ",\"sender_id\":\"" + esc(uid) + "\""
                + ",\"app_message_id\":\"" + id + "\",\"message_id\":\"" + id + "\""
                + ",\"topic_id\":\"" + esc(topicId) + "\""
                + ",\"conversation_id\":\"" + esc(convId) + "\"}";
        String ctx = "{\"timestamp\":" + ts
                + ",\"authorization\":\"" + esc(jwt) + "\""
                + ",\"organization_code\":\"" + esc(org) + "\""
                + ",\"language\":\"zh_CN\",\"signature\":\"\"}";
        return "[\"chat\",{\"context\":" + ctx + ",\"data\":" + data + "}]";
    }

    // ------------------------------------------------------------ RFC6455 帧

    private static void sendText(OutputStream out, String text) throws Exception {
        byte[] data = text.getBytes("UTF-8");
        ByteArrayOutputStream f = new ByteArrayOutputStream();
        f.write(0x81);                              // FIN + text
        int len = data.length;
        if (len < 126) {
            f.write(0x80 | len);
        } else if (len < 65536) {
            f.write(0x80 | 126);
            f.write((len >>> 8) & 0xff);
            f.write(len & 0xff);
        } else {
            f.write(0x80 | 127);
            for (int i = 7; i >= 0; i--) f.write((int) ((len >>> (i * 8)) & 0xff));
        }
        byte[] mask = new byte[4];
        new SecureRandom().nextBytes(mask);
        f.write(mask, 0, 4);
        for (int i = 0; i < data.length; i++) f.write(data[i] ^ mask[i % 4]);
        out.write(f.toByteArray());
        out.flush();
    }

    /** 读一帧 WebSocket text，返回 Engine.IO payload（如 "42/im,[...]"）；close 返回 null */
    private static String readFrame(InputStream in) throws Exception {
        int b0 = in.read();
        if (b0 < 0) return null;
        int b1 = in.read();
        if (b1 < 0) return null;
        int opcode = b0 & 0x0f;
        boolean masked = (b1 & 0x80) != 0;
        long len = b1 & 0x7f;
        if (len == 126) {
            int h = in.read(), l = in.read();
            if (h < 0 || l < 0) return null;
            len = (h << 8) | l;
        } else if (len == 127) {
            len = 0;
            for (int i = 0; i < 8; i++) {
                int b = in.read();
                if (b < 0) return null;
                len = (len << 8) | (b & 0xff);
            }
        }
        byte[] mask = null;
        if (masked) {
            mask = new byte[4];
            if (readN(in, mask) < 4) return null;
        }
        if (len > 8L * 1024 * 1024) return "";       // 异常大帧，跳过内容
        byte[] data = new byte[(int) len];
        if (readN(in, data) < data.length) return null;
        if (masked) for (int i = 0; i < data.length; i++) data[i] ^= mask[i % 4];
        if (opcode == 0x8) return null;              // close
        if (opcode == 0x9) return "2";               // 服务端 ping 当心跳
        return new String(data, "UTF-8");
    }

    private static int readN(InputStream in, byte[] buf) throws Exception {
        int off = 0;
        while (off < buf.length) {
            int n = in.read(buf, off, buf.length - off);
            if (n < 0) break;
            off += n;
        }
        return off;
    }

    private static String readHttpHeaders(InputStream in) throws Exception {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        int prev = -1;
        while (true) {
            int b = in.read();
            if (b < 0) break;
            bo.write(b);
            if (prev == '\r' && b == '\n') {
                byte[] arr = bo.toByteArray();
                int n = arr.length;
                if (n >= 4 && arr[n - 4] == '\r' && arr[n - 3] == '\n'
                        && arr[n - 2] == '\r' && arr[n - 1] == '\n') break;
            }
            prev = b;
        }
        return new String(bo.toByteArray(), "UTF-8");
    }

    // ------------------------------------------------------------ 解析 chunk

    /** 从 intermediate 帧里取 super_magic_chunk.choices[0].delta.content；没有 content 返回 null */
    private static String chunkContent(String frame) {
        int c = frame.indexOf("\"super_magic_chunk\"");
        if (c < 0) return null;
        int p = frame.indexOf("\"content\"", c);
        if (p < 0) return null;                      // role-only 帧
        return valueAt(frame, p);
    }

    private static boolean isStop(String frame) {
        return frame.contains("\"finish_reason\":\"stop\"")
                || frame.contains("\"finish_reason\": \"stop\"");
    }

    // ------------------------------------------------------------ 小工具

    private static String js(String json, String key) {
        if (json == null) return "";
        int k = json.indexOf("\"" + key + "\"");
        if (k < 0) return "";
        return valueAt(json, k);
    }

    /** 取数字值：code 是数字（1000/3007），js() 只认带引号的字符串，会取空 */
    private static String jsNum(String json, String key) {
        if (json == null) return "";
        int k = json.indexOf("\"" + key + "\"");
        if (k < 0) return "";
        int colon = json.indexOf(':', k);
        if (colon < 0) return "";
        int i = colon + 1;
        while (i < json.length() && Character.isWhitespace(json.charAt(i))) i++;
        int j = i;
        while (j < json.length() && json.charAt(j) >= '0' && json.charAt(j) <= '9') j++;
        return j > i ? json.substring(i, j) : "";
    }

    /** 从一个 key 的引号位置开始，取它后面冒号的值（字符串） */
    private static String valueAt(String s, int keyQuote) {
        int colon = s.indexOf(':', keyQuote);
        if (colon < 0) return "";
        int i = colon + 1;
        while (i < s.length() && Character.isWhitespace(s.charAt(i))) i++;
        if (i >= s.length() || s.charAt(i) != '"') return "";
        i++;
        StringBuilder sb = new StringBuilder();
        while (i < s.length()) {
            char c = s.charAt(i);
            if (c == '\\') {
                char n = i + 1 < s.length() ? s.charAt(i + 1) : 0;
                if (n == 'n') sb.append('\n');
                else if (n == 't') sb.append('\t');
                else if (n == 'r') sb.append('\r');
                else if (n == 'u') {
                    try {
                        sb.append((char) Integer.parseInt(s.substring(i + 2, i + 6), 16));
                        i += 6;
                        continue;
                    } catch (Throwable e) { }
                } else sb.append(n);
                i += 2;
                continue;
            }
            if (c == '"') break;
            sb.append(c);
            i++;
        }
        return sb.toString();
    }

    private static String q(String s) { return "\"" + esc(s) + "\""; }

    private static String esc(String s) {
        if (s == null) return "";
        StringBuilder b = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"') b.append("\\\"");
            else if (c == '\\') b.append("\\\\");
            else if (c == '\n') b.append("\\n");
            else if (c == '\r') b.append("\\r");
            else if (c == '\t') b.append("\\t");
            else if (c < 0x20) b.append(String.format("\\u%04x", (int) c));
            else b.append(c);
        }
        return b.toString();
    }

    private static String readAll(InputStream in) throws Exception {
        if (in == null) return "";
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
        return new String(bo.toByteArray(), "UTF-8");
    }

    private static String brief(String s) {
        if (s == null) return "";
        s = s.trim();
        return s.length() > 300 ? s.substring(0, 300) + "…" : s;
    }

    private static String randId() {
        final String cs = "abcdefghijklmnopqrstuvwxyz0123456789";
        SecureRandom r = new SecureRandom();
        StringBuilder b = new StringBuilder(18);
        for (int i = 0; i < 18; i++) b.append(cs.charAt(r.nextInt(cs.length())));
        return b.toString();
    }
}
