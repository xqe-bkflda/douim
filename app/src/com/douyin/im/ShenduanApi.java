package com.douyin.im;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 书生·端砚的两条通道 —— 模型列表和聊天。
 *
 * 为什么之前拉不到模型列表
 * ------------------------
 * 我原来只按「平台 + /models」的通用套路去拉（`ApiClient.models`），
 * 但端砚有两套完全不同的门：
 *
 * | 通道 | 地址 | 认什么 | 能看到几个模型 |
 * |---|---|---|---|
 * | 网页体验版 | chat.intern-ai.org.cn/puyu/* | cookie 里的 uaa-token | **1 个**（intern-s2-0911-web） |
 * | 科研模型 | discovery-api.intern-ai.org.cn/v1 | sk-… API Key | **11 个** |
 *
 * 模型**清单**又在第三个地方：`discovery.intern-ai.org.cn/api/tokenplan/v1/models`
 * （要 `page` 参数，否则回 `field "page" is not set`）。
 * 所以「登录后只拿一个模型」不是我偷懒，是走错了门 —— 网页 cookie 只够开体验版。
 *
 * 现在两条都实现：
 *   · 有 API Key → 科研模型，11 个模型，标准 OpenAI 协议
 *   · 只有 cookie → 体验版，1 个模型，走 /puyu 的 chats + generate（SSE）
 * 并且「拉模型列表」优先打 tokenplan，把 11 个都列出来。
 */
public final class ShenduanApi {

    private ShenduanApi() { }

    /** 网页站点 */
    private static final String SITE = "https://chat.intern-ai.org.cn";
    private static final String WEB_BASE = SITE + "/puyu";
    /** 网页体验版唯一的模型 */
    public static final String WEB_MODEL = "intern-s2-0911-web";
    /** 科研模型的 OpenAI 根 */
    private static final String SCIENCE_API = "https://discovery-api.intern-ai.org.cn/v1";
    /** 模型清单（要 page 参数） */
    private static final String TOKENPLAN = "https://discovery.intern-ai.org.cn/api/tokenplan/v1";
    /** 对空 UA 会拒 */
    private static final String UA = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 "
            + "(KHTML, like Gecko) Chrome/153.0.0.0 Safari/537.36";

    // ================================================================ 凭据

    /** 从 cookie 里抠 uaa-token（网页版令牌） */
    public static String tokenOf(String cookie) {
        if (cookie == null) return "";
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("(?:^|;\\s*)uaa-token=([^;]+)").matcher(cookie);
        return m.find() ? m.group(1) : "";
    }

    /** 凭据里有没有 sk-… 这种科研模型 Key（用户自己建过） */
    public static String scienceKey(String cred) {
        if (cred == null) return "";
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("(sk-[A-Za-z0-9_-]{16,})").matcher(cred);
        return m.find() ? m.group(1) : "";
    }

    /**
     * 登录后自动建一个科研模型 sk- Key（xdpool 在登录那一步就做这件事）。
     *
     * 为什么必须做：网页登录只给 uaa-token，它只能调体验版 intern-s2；
     * 科研那 11 个模型要 sk-。凭据里没 sk-，用户选了 deepseek-v4.1-flash 也
     * 只会走体验版，或者干脆 404。
     *
     * 两个坑（xdpool 试出来的）：
     *   1. 建 key 必须带 Idempotency-Key（UUID），否则回 -15100；
     *   2. 完整 sk- 只在创建响应里给一次，列表只有掩码 —— 所以每次登录直接建新的。
     * 额度按账号算不按 key 算，多建不额外花钱。
     */
    public static String ensureApiKey(String cookie) {
        String token = tokenOf(cookie);
        if (token.isEmpty()) return "";
        Map<String, String> h = new LinkedHashMap<String, String>();
        h.put("Authorization", "Bearer " + token);
        h.put("User-Agent", UA);
        h.put("Content-Type", "application/json");
        h.put("Accept", "application/json");
        h.put("Idempotency-Key", java.util.UUID.randomUUID().toString());
        String name = "douim-" + new java.text.SimpleDateFormat("yyyyMMdd",
                java.util.Locale.US).format(new java.util.Date());
        Resp r = http("POST", TOKENPLAN + "/keys", "{\"name\":\"" + name + "\"}", h, 25000);
        String sk = str(r.body, "key");
        if (sk.startsWith("sk-")) return sk;
        LogStore.add("端砚: 自动建科研 key 失败 HTTP " + r.code + " " + brief(r.body));
        return "";
    }

    // ================================================================ 模型列表

    /**
     * 拉模型列表。
     *
     * 先打 tokenplan（11 个，需要 Bearer token），
     * 失败就退回「体验版那 1 个」—— 至少让用户能选一个用起来。
     *
     * @param cred 登录存下来的凭据（cookie 或含 sk- 的 JSON）
     */
    public static List<ApiCatalog.Model> listModels(String cred) {
        List<ApiCatalog.Model> out = new ArrayList<ApiCatalog.Model>();
        String token = tokenOf(cred);
        if (token.isEmpty()) token = scienceKey(cred);

        if (!token.isEmpty()) {
            Map<String, String> h = new LinkedHashMap<String, String>();
            h.put("Authorization", "Bearer " + token);
            h.put("User-Agent", UA);
            h.put("Accept", "application/json");
            if (cred != null && cred.indexOf('=') >= 0) h.put("Cookie", cred);
            Resp r = http("GET", TOKENPLAN + "/models?page=1&page_size=200", null, h, 30000);
            if (r.code == 200) {
                parseModels(r.body, out);
            }
        }
        if (out.isEmpty()) {
            // 兜底：体验版那一个
            ApiCatalog.Model m = new ApiCatalog.Model();
            m.id = WEB_MODEL;
            m.name = "Intern S2（网页体验版）";
            m.ctx = 262144;
            m.wire = "shenduan-web";
            out.add(m);
        }
        return out;
    }

    /** 解析 tokenplan 的 models 数组：id / display_name / context_length / input_types */
    private static void parseModels(String json, List<ApiCatalog.Model> out) {
        int at = json.indexOf("\"models\"");
        if (at < 0) return;
        int arr = json.indexOf('[', at);
        if (arr < 0) return;
        int i = arr + 1;
        int depth = 0;
        boolean inStr = false;
        int start = -1;
        while (i < json.length()) {
            char c = json.charAt(i);
            if (inStr) {
                if (c == '\\') { i += 2; continue; }
                if (c == '"') inStr = false;
                i++;
                continue;
            }
            if (c == '"') { inStr = true; i++; continue; }
            if (c == '{') { if (depth == 0) start = i; depth++; }
            else if (c == '}') {
                depth--;
                if (depth == 0 && start >= 0) {
                    String obj = json.substring(start, i + 1);
                    String id = str(obj, "id");
                    if (!id.isEmpty()) {
                        ApiCatalog.Model m = new ApiCatalog.Model();
                        m.id = id;
                        String dn = str(obj, "display_name");
                        m.name = dn.isEmpty() ? id : dn;
                        long ctx = num(obj, "context_length");
                        if (ctx > 0) m.ctx = ctx;
                        m.wire = "openai-chat";   // 科研模型是标准协议
                        m.vision = obj.indexOf("\"image\"") > 0;
                        out.add(m);
                    }
                    start = -1;
                }
            } else if (c == ']' && depth == 0) {
                break;
            }
            i++;
        }
    }

    // ================================================================ 聊天

    /**
     * 问一句，返回回复文本。
     *
     * 两条路自动选：
     *   有 sk- Key → 科研模型（openai-chat，非流式更简单）
     *   只有 cookie → 体验版两步走：POST /chats 建会话 → POST /chats/{id}/records/generate（SSE）
     */
    public static Result chat(String cred, String model, String system, String user) {
        String sk = scienceKey(cred);
        if (!sk.isEmpty()) return scienceChat(sk, model, system, user);
        return webChat(cred, system, user);
    }

    public static final class Result {
        public boolean ok;
        public String text = "";
        public String error = "";
    }

    /** 科研模型：标准 OpenAI，非流式 */
    private static Result scienceChat(String key, String model, String system, String user) {
        Result out = new Result();
        StringBuilder body = new StringBuilder(128);
        body.append("{\"model\":\"").append(esc(model)).append("\",\"messages\":[");
        if (system != null && !system.isEmpty()) {
            body.append("{\"role\":\"system\",\"content\":").append(q(system)).append("},");
        }
        body.append("{\"role\":\"user\",\"content\":").append(q(user == null ? "" : user));
        body.append("}],\"stream\":false}");
        Map<String, String> h = new LinkedHashMap<String, String>();
        h.put("Authorization", "Bearer " + key);
        h.put("User-Agent", UA);
        h.put("Content-Type", "application/json");
        Resp r = http("POST", SCIENCE_API + "/chat/completions", body.toString(), h, 180000);
        if (r.code != 200) {
            out.error = "HTTP " + r.code + " " + brief(r.body);
            return out;
        }
        String t = ApiClient.extract(r.body, "openai-chat");
        out.text = t == null ? "" : t.trim();
        out.ok = !out.text.isEmpty();
        if (!out.ok) out.error = "回了空内容";
        return out;
    }

    /**
     * 网页体验版：两步。
     *
     * 第一步建会话，model_id 必须和第二步一致，否则回
     * 「-20013 模型已下架，请新开会话」。
     */
    private static Result webChat(String cred, String system, String user) {
        Result out = new Result();
        String token = tokenOf(cred);
        if (token.isEmpty()) { out.error = "凭据里没有 uaa-token"; return out; }
        Map<String, String> h = webHeaders(token, cred);

        String prompt = (system == null || system.isEmpty()) ? (user == null ? "" : user)
                : (system + "\n\n" + (user == null ? "" : user));
        if (prompt.trim().isEmpty()) { out.error = "没有内容"; return out; }

        // ① 建会话
        Resp created = http("POST", WEB_BASE + "/chats",
                "{\"title\":\"\",\"model_id\":\"" + esc(WEB_MODEL) + "\"}", h, 20000);
        if (created.code != 200) {
            out.error = "建会话失败 HTTP " + created.code + " " + brief(created.body);
            return out;
        }
        String chatId = str(created.body, "id");
        if (chatId.isEmpty()) { out.error = "没给出会话 id"; return out; }

        // ② generate（chatId 不能 URL 编码：里面带 = 和 /，编码了会 405）
        String url = WEB_BASE + "/chats/" + chatId + "/records/generate";
        String body = "{\"prompt\":" + q(prompt) + ",\"model_id\":\"" + esc(WEB_MODEL) + "\"}";
        Resp gen = httpStream("POST", url, body, h, 180000);
        if (gen.code != 200) {
            out.error = "生成失败 HTTP " + gen.code + " " + brief(gen.body);
            return out;
        }
        // SSE：每行 data: {...}，从 data.response[].delta.content 拼正文，并记下 usage
        StringBuilder text = new StringBuilder();
        parseSse(gen.body, text, out);
        out.text = text.toString().trim();
        out.ok = !out.text.isEmpty();
        if (!out.ok && out.error.isEmpty()) out.error = "没有产出文字";
        return out;
    }

    /** 解析 SSE：data: {...} 里的 data.response[].delta.content */
    private static void parseSse(String raw, StringBuilder text, Result out) {
        if (raw == null) return;
        for (String line : raw.split("\n")) {
            String t = line.trim();
            if (!t.startsWith("data:")) continue;
            String payload = t.substring(5).trim();
            if (payload.isEmpty() || "[DONE]".equals(payload)) continue;
            int di = payload.indexOf("\"delta\"");
            if (di >= 0) {
                int ci = payload.indexOf("\"content\"", di);
                if (ci > 0) {
                    int q1 = payload.indexOf('"', payload.indexOf(':', ci) + 1);
                    if (q1 > 0) {
                        int q2 = payload.indexOf('"', q1 + 1);
                        if (q2 > q1) {
                            String piece = unesc(payload.substring(q1 + 1, q2));
                            if (!piece.isEmpty()) text.append(piece);
                        }
                    }
                }
            }
            // 顺手把 finish_reason 记进 error（失败时有用）
            if (payload.indexOf("\"error\"") > 0 && out.error.isEmpty()) {
                String e = str(payload, "message");
                if (!e.isEmpty()) out.error = e;
            }
        }
    }

    private static Map<String, String> webHeaders(String token, String cred) {
        Map<String, String> h = new LinkedHashMap<String, String>();
        h.put("Authorization", "Bearer " + token);
        h.put("User-Agent", UA);
        h.put("Content-Type", "application/json");
        h.put("Accept", "application/json, text/event-stream");
        h.put("Origin", SITE);
        h.put("Referer", SITE + "/");
        if (cred != null && cred.indexOf('=') >= 0) h.put("Cookie", cred);
        return h;
    }

    // ================================================================ HTTP

    static final class Resp {
        int code;
        String body = "";
    }

    static Resp http(String method, String url, String body,
                     Map<String, String> headers, int timeoutMs) {
        return doHttp(method, url, body, headers, timeoutMs, false);
    }

    static Resp httpStream(String method, String url, String body,
                           Map<String, String> headers, int timeoutMs) {
        return doHttp(method, url, body, headers, timeoutMs, true);
    }

    private static Resp doHttp(String method, String url, String body,
                               Map<String, String> headers, int timeoutMs, boolean stream) {
        Resp r = new Resp();
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setRequestMethod(method);
            c.setConnectTimeout(15000);
            c.setReadTimeout(Math.max(10000, timeoutMs));
            c.setInstanceFollowRedirects(false);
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
            if (r.code >= 400) {
                r.body = readAll(c.getErrorStream());
                return r;
            }
            r.body = stream ? readAll(c.getInputStream()) : readAll(c.getInputStream());
            return r;
        } catch (Throwable e) {
            r.code = -1;
            r.body = String.valueOf(e);
            return r;
        } finally {
            if (c != null) try { c.disconnect(); } catch (Throwable ignored) { }
        }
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

    // ================================================================ 小件

    static String str(String json, String key) {
        if (json == null) return "";
        int k = json.indexOf("\"" + key + "\"");
        if (k < 0) return "";
        int colon = json.indexOf(':', k);
        if (colon < 0) return "";
        int i = colon + 1;
        while (i < json.length() && Character.isWhitespace(json.charAt(i))) i++;
        if (i >= json.length() || json.charAt(i) != '"') return "";
        int j = i + 1;
        StringBuilder sb = new StringBuilder();
        while (j < json.length()) {
            char ch = json.charAt(j);
            if (ch == '\\') {
                char nx = j + 1 < json.length() ? json.charAt(j + 1) : 0;
                if (nx == 'n') sb.append('\n');
                else if (nx == 't') sb.append('\t');
                else if (nx == 'r') sb.append('\r');
                else if (nx == 'u') {
                    try {
                        sb.append((char) Integer.parseInt(json.substring(j + 2, j + 6), 16));
                        j += 6;
                        continue;
                    } catch (Throwable ignored) { }
                } else sb.append(nx);
                j += 2;
                continue;
            }
            if (ch == '"') break;
            sb.append(ch);
            j++;
        }
        return sb.toString();
    }

    private static long num(String json, String key) {
        if (json == null) return 0;
        int k = json.indexOf("\"" + key + "\"");
        if (k < 0) return 0;
        int colon = json.indexOf(':', k);
        if (colon < 0) return 0;
        int i = colon + 1;
        while (i < json.length() && Character.isWhitespace(json.charAt(i))) i++;
        int j = i;
        while (j < json.length()) {
            char c = json.charAt(j);
            if (c == ',' || c == '}' || c == ']') break;
            j++;
        }
        try { return Long.parseLong(json.substring(i, j).trim()); }
        catch (Throwable e) { return 0; }
    }

    private static String q(String s) { return "\"" + esc(s) + "\""; }

    private static String esc(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(s.length() + 16);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default: sb.append(c < 0x20 ? ' ' : c);
            }
        }
        return sb.toString();
    }

    private static String unesc(String s) {
        if (s == null) return "";
        if (s.indexOf('\\') < 0) return s;
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c != '\\' || i + 1 >= s.length()) { sb.append(c); continue; }
            char n = s.charAt(++i);
            if (n == 'n') sb.append('\n');
            else if (n == 't') sb.append('\t');
            else if (n == 'r') sb.append('\r');
            else sb.append(n);
        }
        return sb.toString();
    }

    private static String brief(String s) {
        if (s == null) return "";
        String t = s.replace('\n', ' ').trim();
        return t.length() > 160 ? t.substring(0, 160) + "…" : t;
    }
}
