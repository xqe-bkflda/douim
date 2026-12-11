package com.douyin.im;

import android.content.Context;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * 平台 / 模型目录（API 页的数据源）。
 *
 * 数据来自 xdpool 的 providers-registry.json（82 家平台、552 个模型），
 * 已经抽成 assets/providers.json 打进包里；免密钥那一家（opencode）的
 * 实时模型表另存 assets/free-models.json。
 *
 * 为什么打进包而不是运行时去拉：
 *   ① 用户第一次打开 API 页时还没选平台，此时一个请求都不该发；
 *   ② 平台清单是「选型用的」，不是「实时数据」，几个月才变一次；
 *   ③ 目录在本地，断网也能把平台和模型全看见，选完再联网。
 *
 * 这里只做「读 + 解析成对象」，不发任何请求。请求在 ApiClient 里。
 */
public final class ApiCatalog {

    private ApiCatalog() { }

    /** 一家平台 */
    public static final class Platform {
        public String id = "";
        public String name = "";
        /** apikey / free-tier / free / local / oauth */
        public String cat = "";
        /** apiKey / none / oauth / adc */
        public String auth = "";
        public String env = "";
        /** 去哪拿 key */
        public String keyUrl = "";
        public String base = "";
        /** openai-chat / openai-responses / anthropic-messages */
        public String fmt = "openai-chat";
        public String modelsUrl = "";
        public String notes = "";
        public String web = "";
        public boolean local;
        public boolean custom;
        /** 平台自带的请求头（xdpool registry 的 headers 字段） */
        public final List<String[]> headers = new ArrayList<String[]>();
        public final List<Model> models = new ArrayList<Model>();

        /** 真正免密钥：不用填 key 就能用 */
        public boolean keyless() {
            return "none".equals(auth);
        }

        public String badge() {
            if (local) return "本地";
            if (keyless()) return "免密钥";
            if ("free-tier".equals(cat)) return "有免费额度";
            if ("oauth".equals(cat)) return "要授权";
            if ("adc".equals(auth)) return "要授权";
            return "要 Key";
        }
    }

    /** 一个模型 */
    public static final class Model {
        public String id = "";
        public String name = "";
        /** 输入模态里有 image 就是能收图 */
        public boolean vision;
        public long ctx;
        public double price = -1;
        /** 走哪条 wire：openai-chat / anthropic-messages / openai-responses */
        public String wire = "openai-chat";
        public boolean free;
    }

    private static List<Platform> cache;

    /** 全部平台（首次调用时从 assets 解析，之后走内存） */
    public static synchronized List<Platform> platforms(Context c) {
        if (cache != null) return cache;
        List<Platform> out = new ArrayList<Platform>();
        String json = readAsset(c, "providers.json");
        if (json != null) {
            try { parsePlatforms(json, out); } catch (Throwable ignored) { }
        }
        cache = out;
        return out;
    }

    /** 免密钥那一家（opencode）；目录里没有就返回 null */
    public static Platform keyless(Context c) {
        for (Platform p : platforms(c)) {
            if (p.keyless() && !p.local) return p;
        }
        return null;
    }

    /** 本地三种（llama.cpp / LM Studio / Ollama），都免密钥 */
    public static List<Platform> locals(Context c) {
        List<Platform> out = new ArrayList<Platform>();
        for (Platform p : platforms(c)) {
            if (p.local) out.add(p);
        }
        return out;
    }

    /**
     * 免密钥那家平台的模型表。
     *
     * 优先用包里的实时快照（free-models.json，76 个可对话的），
     * 拿不到就退回 providers.json 里登记的那几个。
     */
    public static List<Model> keylessModels(Context c) {
        List<Model> out = new ArrayList<Model>();
        String json = readAsset(c, "free-models.json");
        if (json != null) {
            try { parseFreeModels(json, out); } catch (Throwable ignored) { }
        }
        if (out.isEmpty()) {
            Platform p = keyless(c);
            if (p != null) out.addAll(p.models);
        }
        return out;
    }

    /**
     * 某个登录通道的内置模型表。
     *
     * 为什么必须有这份：xdpool 那十几家登录通道里，只有少数几个真的提供了
     * 一个能列出模型的接口（端砚的 tokenplan、WorkBuddy 的企业模型表、
     * Cline 的 /api/v1/models、Loomy 的 /api/v1/models、MiniMax 的 /v1/models）。
     * 其余平台（TRAE、Qoder、豆包、魔法师……）根本没有「列模型」这个接口，
     * 它们的可用模型是写死在客户端里的 —— xdpool 自己也是这么做的，
     * 每个产品旁边挂一张 FALLBACK_MODELS 表。
     *
     * 所以这里的顺序是：先打接口，接口给了就用接口的；接口不给（404、
     * 401、空表），用这张表。这样即使平台把接口关了，选择器也不会是空的。
     */
    public static List<Model> channelModels(Context c, String platformId) {
        List<Model> out = new ArrayList<Model>();
        if (platformId == null || platformId.isEmpty()) return out;
        String json = readAsset(c, "channel-models.json");
        if (json == null) return out;
        int pi = json.indexOf("\"platforms\"");
        if (pi < 0) return out;
        // 只解析这个平台的那一段，别把别家的模型混进来
        int k = json.indexOf("\"" + platformId + "\"", pi);
        if (k < 0) return out;
        int arr = json.indexOf('[', k);
        if (arr < 0) return out;
        for (String obj : splitObjects(json, arr)) {
            Model m = new Model();
            m.id = str(obj, "id");
            if (m.id.isEmpty()) continue;
            m.name = str(obj, "name");
            if (m.name.isEmpty()) m.name = m.id;
            m.ctx = num(obj, "ctx");
            m.vision = bool(obj, "vision");
            m.free = bool(obj, "free");
            out.add(m);
        }
        return out;
    }

    // ------------------------------------------------------------ 解析

    private static void parsePlatforms(String json, List<Platform> out) {
        int i = json.indexOf("\"providers\"");
        if (i < 0) return;
        int arr = json.indexOf('[', i);
        if (arr < 0) return;
        for (String obj : splitObjects(json, arr)) {
            Platform p = new Platform();
            p.id = str(obj, "id");
            p.name = str(obj, "name");
            p.cat = str(obj, "cat");
            p.auth = str(obj, "auth");
            p.env = str(obj, "env");
            p.keyUrl = str(obj, "keyUrl");
            p.base = str(obj, "base");
            p.fmt = str(obj, "fmt");
            if (p.fmt.isEmpty()) p.fmt = "openai-chat";
            p.modelsUrl = str(obj, "modelsUrl");
            p.notes = str(obj, "notes");
            p.web = str(obj, "web");
            p.local = bool(obj, "local");
            p.custom = bool(obj, "custom");
            parseHeaders(obj, p);
            int mi = obj.indexOf("\"models\"");
            if (mi >= 0) {
                int ma = obj.indexOf('[', mi);
                if (ma >= 0) {
                    for (String mo : splitObjects(obj, ma)) {
                        Model m = new Model();
                        m.id = str(mo, "id");
                        if (m.id.isEmpty()) continue;
                        m.name = str(mo, "name");
                        if (m.name.isEmpty()) m.name = m.id;
                        m.vision = "true".equals(boolStr(mo, "vision"));
                        m.ctx = num(mo, "ctx");
                        if (p.keyless() || m.id.endsWith("-free") || m.name.toLowerCase().endsWith("free")) {
                            m.free = true;
                        }
                        p.models.add(m);
                    }
                }
            }
            if (!p.id.isEmpty()) out.add(p);
        }
    }

    private static void parseHeaders(String obj, Platform p) {
        int hi = obj.indexOf("\"headers\"");
        if (hi < 0) return;
        int ob = obj.indexOf('{', hi);
        if (ob < 0) return;
        int end = matchEnd(obj, ob);
        String body = obj.substring(ob + 1, Math.max(ob + 1, end));
        int i = 0;
        while (true) {
            int q1 = body.indexOf('"', i);
            if (q1 < 0) break;
            int q2 = body.indexOf('"', q1 + 1);
            if (q2 < 0) break;
            int colon = body.indexOf(':', q2 + 1);
            if (colon < 0) break;
            int v1 = body.indexOf('"', colon + 1);
            if (v1 < 0) break;
            int v2 = body.indexOf('"', v1 + 1);
            if (v2 < 0) break;
            p.headers.add(new String[]{body.substring(q1 + 1, q2), body.substring(v1 + 1, v2)});
            i = v2 + 1;
        }
    }

    private static void parseFreeModels(String json, List<Model> out) {
        int mi = json.indexOf("\"models\"");
        if (mi < 0) return;
        int ma = json.indexOf('[', mi);
        if (ma < 0) return;
        for (String obj : splitObjects(json, ma)) {
            Model m = new Model();
            m.id = str(obj, "id");
            if (m.id.isEmpty()) continue;
            m.name = str(obj, "name");
            if (m.name.isEmpty()) m.name = m.id;
            m.wire = str(obj, "wire");
            if (m.wire.isEmpty()) m.wire = "openai-chat";
            m.ctx = num(obj, "ctx");
            String pr = raw(obj, "price");
            if (!pr.isEmpty() && !"null".equals(pr)) {
                try { m.price = Double.parseDouble(pr); } catch (Throwable ignored) { }
            }
            int mods = obj.indexOf("\"mods\"");
            if (mods >= 0 && obj.indexOf("\"image\"", mods) > 0
                    && obj.indexOf("\"image\"", mods) < mods + 200) {
                m.vision = true;
            }
            m.free = m.price == 0;
            out.add(m);
        }
    }

    // ------------------------------------------------------------ 迷你 JSON

    /**
     * 从数组起点开始，切出每个顶层对象的原文。
     *
     * 不用 org.json：这个工程一行三方依赖都没有，全部手写（build.sh 也只
     * javac 一把）。目录是自家生成的、格式已知，够用。
     */
    private static List<String> splitObjects(String s, int arrStart) {
        List<String> out = new ArrayList<String>();
        int i = arrStart;
        int depth = 0;
        int start = -1;
        boolean inStr = false;
        while (i < s.length()) {
            char c = s.charAt(i);
            if (inStr) {
                if (c == '\\') { i += 2; continue; }
                if (c == '"') inStr = false;
                i++;
                continue;
            }
            if (c == '"') { inStr = true; i++; continue; }
            if (c == '{') {
                if (depth == 0) start = i;
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0 && start >= 0) {
                    out.add(s.substring(start, i + 1));
                    start = -1;
                }
            } else if (c == ']' && depth == 0) {
                break;
            }
            i++;
        }
        return out;
    }

    /**
     * 找 key 的位置，必须带冒号一起匹配。
     *
     * 这里踩过一次：只用 indexOf("\"local\"") 找，会先命中 `"cat":"local"`
     * 里的**值** "local"，然后把 auth 那个冒号当成 key 的冒号，解析出 "none"。
     * 于是 3 个本地平台全被当成非本地，界面把它们归进「免密钥」那一组。
     * 带上冒号就没有歧义了：`"local":` 只可能是 key。
     */
    private static int keyAt(String obj, String key) {
        int from = 0;
        String pat = "\"" + key + "\":";
        while (true) {
            int i = obj.indexOf(pat, from);
            if (i < 0) return -1;
            // 值里也可能出现同样的字样（"text":""local":"），但那种前面一定有反斜杠
            if (i > 0 && obj.charAt(i - 1) == '\\') { from = i + 1; continue; }
            return i;
        }
    }

    /** 对象内某个 key 的字符串值（只取顶层，不含嵌套对象里的同名 key 会误伤，够用） */
    private static String str(String obj, String key) {
        int i = keyAt(obj, key);
        if (i < 0) return "";
        int colon = obj.indexOf(':', i + key.length() + 2);
        if (colon < 0) return "";
        int q1 = obj.indexOf('"', colon + 1);
        if (q1 < 0) return "";
        int q2 = q1 + 1;
        StringBuilder sb = new StringBuilder();
        while (q2 < obj.length()) {
            char c = obj.charAt(q2);
            if (c == '\\') { sb.append(obj.charAt(q2 + 1)); q2 += 2; continue; }
            if (c == '"') break;
            sb.append(c);
            q2++;
        }
        return sb.toString();
    }

    /** 原样的字面值（数字 / true / false / null） */
    private static String raw(String obj, String key) {
        int i = keyAt(obj, key);
        if (i < 0) return "";
        int colon = obj.indexOf(':', i + key.length() + 2);
        if (colon < 0) return "";
        int j = colon + 1;
        while (j < obj.length() && (obj.charAt(j) == ' ')) j++;
        int k = j;
        while (k < obj.length()) {
            char c = obj.charAt(k);
            if (c == ',' || c == '}' || c == ']') break;
            k++;
        }
        return obj.substring(j, k).trim();
    }

    private static String boolStr(String obj, String key) {
        String v = raw(obj, key);
        return "true".equals(v) ? "true" : "false";
    }

    private static boolean bool(String obj, String key) {
        return "true".equals(boolStr(obj, key));
    }

    private static long num(String obj, String key) {
        String v = raw(obj, key);
        if (v.isEmpty() || "null".equals(v)) return 0;
        try { return Long.parseLong(v); } catch (Throwable ignored) { return 0; }
    }

    private static int matchEnd(String s, int open) {
        int depth = 0;
        boolean inStr = false;
        for (int i = open; i < s.length(); i++) {
            char c = s.charAt(i);
            if (inStr) {
                if (c == '\\') { i++; continue; }
                if (c == '"') inStr = false;
                continue;
            }
            if (c == '"') { inStr = true; continue; }
            if (c == '{') depth++;
            else if (c == '}') { depth--; if (depth == 0) return i; }
        }
        return s.length() - 1;
    }

    static String readAsset(Context c, String name) {
        if (c == null) return null;
        InputStream in = null;
        try {
            in = c.getAssets().open(name);
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            return new String(bo.toByteArray(), "UTF-8");
        } catch (Throwable e) {
            return null;
        } finally {
            try { if (in != null) in.close(); } catch (Throwable ignored) { }
        }
    }
}
