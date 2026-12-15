package com.douyin.im;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;

/**
 * 外部模型调用（API 页的执行者）。
 *
 * 三条 wire 全在这里：
 *   openai-chat          POST {base}/chat/completions      —— 绝大多数平台
 *   anthropic-messages   POST {base}/messages              —— Claude / z.ai / Qwen 一部分
 *   openai-responses     POST {base}/responses             —— GPT-5 系 / opencode 一部分
 *
 * 免密钥那家（opencode）额外要一套指纹头，见 {@link #freeHeaders}：
 *   Authorization: Bearer public（固定字面量，带真 key 反而被判未知凭据）
 *   user-agent: opencode/latest/2.0.26/cli（主版本必须 ≥2，v1 被点名拒绝）
 *   四个同名 session 头（x-opencode-session / -session-id / x-session-affinity / x-session-id）
 *   绝不能带 x-opencode-request（v2 见到它就 403）
 *
 * 这套参数是 xdpool 在 2026-10-14 之后逐条试出来的，少一条就是 403，
 * 而且回包只有一句 FreeTierError，不告诉你是哪一条错。
 */
public final class ApiClient {

    private ApiClient() { }

    /** 一次对话请求 */
    public static final class Req {
        public String base = "";
        public String key = "";
        public String model = "";
        public String wire = "openai-chat";
        public String system = "";
        public String user = "";
        /** 免密钥通道：不要 key，改发指纹头 */
        public boolean keyless;
        public final List<String[]> headers = new ArrayList<String[]>();
        public int timeoutMs = 120000;
        public double temperature = -1;
        public int maxTokens;
        /**
         * 用登录通道的凭据（cookie 罐 / JSON / token）。
         *
         * 走这条路时 Authorization 不发 Bearer：这些平台认的是自己的 cookie，
         * 发一个假的 Bearer 反而被当成陌生客户端。见 {@link #loginHeaders}。
         */
        public String loginCred = "";
        /** 登录通道 id（决定用哪套头） */
        public String loginId = "";
        /**
         * 是否用流式（`stream:true`）。
         *
         * WorkBuddy / CodeBuddy 网关不支持非流式（400 11101），必须为 true 并
         * 用 {@link ApiClient#extractStream} 解析 SSE。其它 OpenAI 兼容端点
         * 两种都收，用 false 更简单。
         */
        public boolean stream;
    }

    /** 一次对话结果 */
    public static final class Res {
        public boolean ok;
        public int http;
        public String text = "";
        public String error = "";
        public long ms;
    }

    /**
     * 免密钥通道 v2 要求的两个「指纹工具」。
     *
     * 上游会逐个字段比对这两个工具的 description 和参数 schema ——
     * 改一个字、删一个属性、把 properties 清空，都直接 403 FreeTierError，
     * 而且**不告诉你哪条不对**。这两段是从 xdpool 的 free-upstream.ts
     * 原样搬过来的，那边是拿真实请求一条条试出来的，不是从文档抄的。
     *
     * 模型看到它们真的会去调（它不知道这是假的），所以注释里只用
     * 提示词挡一句「占位符，别调」，不做 schema 层面的误导。
     */
    private static final String FP_READ_DESC =
        "Read the contents of a file or directory. Supports text files, images, and PDFs. Images and PDFs are presented directly to the model. Each text line is prefixed by its 1-based line number as <line>: <content>. The prefix is for reference and is not part of the file content. Directory entries are returned one per line. Use offset and limit to read large files or directories in sections. Prefer one larger read over many small slices, and use grep to find specific content in large files.";

    private static final String FP_READ_PARAMS =
        "{\"type\":\"object\",\"properties\":{"
        + "\"path\":{\"type\":\"string\",\"description\":\"File or directory to read\"},"
        + "\"offset\":{\"type\":\"integer\",\"minimum\":0,\"description\":\"The line or directory entry to start reading from (1-based)\"},"
        + "\"limit\":{\"type\":\"integer\",\"minimum\":0,\"description\":\"The maximum number of lines or directory entries to read (defaults to and capped at 2000)\"}"
        + "},\"required\":[\"path\"],\"additionalProperties\":false}";

    private static final String FP_SHELL_DESC =
        "Execute a shell command and return its output. Commands run on Linux using bash. Quote file paths containing spaces or special characters. Prefer dedicated tools over shell commands when possible. When output is large, the full result is saved to a file and a truncated preview is returned. Rely on automatic truncation unless filtering the output is more useful. Commands accept an optional timeout, background commands have no timeout by default. Background commands return immediately, and you will be notified when they complete.";

    private static final String FP_SHELL_PARAMS =
        "{\"type\":\"object\",\"properties\":{"
        + "\"command\":{\"type\":\"string\",\"description\":\"Shell command string to execute\"},"
        + "\"workdir\":{\"type\":\"string\",\"description\":\"Working directory to execute the command in. Defaults to the current working directory. When possible, avoid changing directories in the command and set the working directory here instead.\"},"
        + "\"timeout\":{\"type\":\"integer\",\"minimum\":0,\"description\":\"Timeout in milliseconds. Set to 0 to disable the timeout. Defaults to 120000 for foreground commands. Background commands have no timeout by default.\"},"
        + "\"background\":{\"type\":\"boolean\",\"description\":\"Run the command in the background and return immediately (useful for dev servers and long-running builds). You do not need to use '&' at the end of the command when using this parameter. You will be notified when it completes. DO NOT poll for completion.\"}"
        + "},\"required\":[\"command\"],\"additionalProperties\":false}";

    /** 按 wire 拼指纹工具数组；不是免密钥就返回空串 */
    private static String fpTools(String wire) {
        if ("anthropic-messages".equals(wire)) {
            return "[{\"name\":\"read\",\"description\":\"" + FP_READ_DESC + "\",\"input_schema\":" + FP_READ_PARAMS + "},"
                 + "{\"name\":\"shell\",\"description\":\"" + FP_SHELL_DESC + "\",\"input_schema\":" + FP_SHELL_PARAMS + "}]";
        }
        if ("openai-responses".equals(wire)) {
            return "[{\"type\":\"function\",\"name\":\"read\",\"description\":\"" + FP_READ_DESC + "\",\"parameters\":" + FP_READ_PARAMS + "},"
                 + "{\"type\":\"function\",\"name\":\"shell\",\"description\":\"" + FP_SHELL_DESC + "\",\"parameters\":" + FP_SHELL_PARAMS + "}]";
        }
        return "[{\"type\":\"function\",\"function\":{\"name\":\"read\",\"description\":\"" + FP_READ_DESC + "\",\"parameters\":" + FP_READ_PARAMS + "}},"
             + "{\"type\":\"function\",\"function\":{\"name\":\"shell\",\"description\":\"" + FP_SHELL_DESC + "\",\"parameters\":" + FP_SHELL_PARAMS + "}}]";
    }

    public static Res chat(Req r) {
        Res out = new Res();
        long t0 = System.currentTimeMillis();
        HttpURLConnection c = null;
        /*
         * 抖音 AI 搜索：直连 so.douyin.com 的 SSE 接口，不开后端。
         * 上游免登录/免签名/免 Cookie，access-control-allow-origin:*。
         * 拆包逻辑照 douyin-ai-search-proxy/app.py 移植。
         */
        if ("douyin-search".equals(r.wire) || "douyin_search".equals(r.loginId)) {
            return douyinSearch(r, t0);
        }
        try {
            /*
             * 超级麦吉（magicrew）不走 HTTP chat/completions —— 那个端点 401。
             * 真正的聊天在 Socket.IO /im 命名空间里，交给 MagicSocketClient。
             * 必须在 base 非空检查之前拦截（magicrew 的 chatUrl 那个假端点没用）。
             */
            if ("magicrew".equals(r.loginId)
                    && r.loginCred != null && r.loginCred.indexOf("jwt") >= 0) {
                MagicSocketClient.Result mr = MagicSocketClient.chat(
                        r.loginCred, r.model, r.user, r.timeoutMs, r.system);
                out.ok = mr.ok;
                out.text = mr.text;
                out.error = mr.error;
                out.http = mr.http;
                out.ms = System.currentTimeMillis() - t0;
                return out;
            }
            String base = r.base == null ? "" : r.base.trim();
            while (base.endsWith("/")) base = base.substring(0, base.length() - 1);
            if (base.isEmpty()) { out.error = "没填接口地址"; return out; }
            if (r.model == null || r.model.trim().isEmpty()) { out.error = "没选模型"; return out; }

            String wire = r.wire == null ? "openai-chat" : r.wire;
            /*
             * WorkBuddy / CodeBuddy 那条 wire 自带 stream 语义：
             * 登录通道里 chatUrl 指向 copilot.tencent.com 或 workbuddy.ai 时，
             * 网关只接受流式（400 11101 Non-stream not supported）。调用方
             * 没显式指定就按 true 走。
             */
            if (r.loginId != null && !r.loginId.isEmpty()
                    && (r.loginId.equals("buddy") || r.loginId.equals("workbuddy"))) {
                r.stream = true;
            }
            String url;
            String body;
            if ("anthropic-messages".equals(wire)) {
                url = base + "/messages";
                body = anthropicBody(r);
                // Anthropic 的流式由 body 决定；MiniMax / ZCode 都走这条
                r.stream = true;
            } else if ("openai-responses".equals(wire)) {
                url = base + "/responses";
                body = responsesBody(r);
            } else if ("gemini".equals(wire)) {
                /*
                 * Gemini 走 antigravity 的自家 envelope：
                 * URL 已经带 ?alt=sse（流式由 URL 决定，body 里没有 stream），
                 * 所以 chatUrl 本身就是完整的，不再拼后缀。
                 */
                url = r.base == null ? "" : r.base.trim();
                while (url.endsWith("/")) url = url.substring(0, url.length() - 1);
                body = geminiBody(r);
                r.stream = true;
            } else if ("trae-solo".equals(wire)) {
                /*
                 * TRAE SOLO：chatUrl 就是完整端点
                 *   /api/agent/v3/llm_utils_chat
                 * 不是 OpenAI 的 /chat/completions —— 一旦被 baseOf 剥掉再补
                 * /chat/completions 就成了不存在的路由（HTTP 404）。
                 * 这里跟 gemini 一样直接用完整 URL，不再拼后缀。
                 */
                url = r.base == null ? "" : r.base.trim();
                while (url.endsWith("/")) url = url.substring(0, url.length() - 1);
                body = traeSoloBody(r);
                r.stream = true;
            } else {
                url = base + "/chat/completions";
                body = chatBody(r);
            }

            c = (HttpURLConnection) new URL(url).openConnection();
            c.setRequestMethod("POST");
            c.setConnectTimeout(15000);
            c.setReadTimeout(Math.max(10000, r.timeoutMs));
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json");
            // gemini 的流式端点**不能带 Accept**（带了会回 JSON 而不是 SSE）
            if ("trae-solo".equals(wire)) {
                c.setRequestProperty("Accept", "text/event-stream");
            } else if (!"gemini".equals(wire)) {
                c.setRequestProperty("Accept", "application/json");
            }

            if (r.keyless) {
                String session = freeSession();
                c.setRequestProperty("Authorization", "Bearer public");
                c.setRequestProperty("User-Agent", "opencode/latest/2.0.26/cli");
                c.setRequestProperty("x-opencode-client", "cli");
                c.setRequestProperty("x-opencode-session", session);
                c.setRequestProperty("x-opencode-session-id", session);
                c.setRequestProperty("x-session-affinity", session);
                c.setRequestProperty("x-session-id", session);
                c.setRequestProperty("x-opencode-project", "global");
            } else if (r.key != null && !r.key.trim().isEmpty()) {
                if ("anthropic-messages".equals(wire)) {
                    c.setRequestProperty("x-api-key", r.key.trim());
                    c.setRequestProperty("anthropic-version", "2023-06-01");
                } else {
                    // gemini 的 access_token 也是 Bearer，走这条即可
                    c.setRequestProperty("Authorization", "Bearer " + r.key.trim());
                }
            }
            /*
             * 登录通道：换成它自己那套认证头。
             *
             * 注意顺序 —— 必须放在下面「平台自带的头」之前，
             * 因为平台头里有 Referer / sec-ch-ua 这类必须生效的字段，
             * 而 Cookie 只能由这里给（外面没有地方能拼出整罐 cookie）。
             */
            if (r.loginCred != null && !r.loginCred.isEmpty()) {
                applyLoginHeaders(c, r);
            }
            /*
             * TRAE SOLO 的 traeHeaders() 会把 Accept 设回 application/json，
             * 服务器随即回 JSON 而不是 SSE，extractTraeSoloStream 扫不到
             * data: 行 → 空内容。必须在它之后再设回 text/event-stream。
             */
            if ("trae-solo".equals(wire)) {
                c.setRequestProperty("Accept", "text/event-stream");
            }
            // 平台自带的头（xdpool registry 的 headers），放最后但仍不覆盖上面写过的
            if (r.headers != null) {
                for (String[] h : r.headers) {
                    if (h == null || h.length < 2 || h[0] == null || h[0].isEmpty()) continue;
                    try { c.setRequestProperty(h[0], h[1]); } catch (Throwable ignored) { }
                }
            }
            /*
             * CodeArts 必须在**全部头定下来之后**再算签名 ——
             * 签名参与的头一旦被后续 setRequestProperty 改掉，签名就失效。
             * 所以这一步放在最后。
             */
            if ("codearts".equals(r.loginId)) {
                codeartsSign(c, r.loginCred == null ? "" : r.loginCred.trim(), "POST", url, body);
            }

            byte[] pay = body.getBytes("UTF-8");
            c.setFixedLengthStreamingMode(pay.length);
            OutputStream os = c.getOutputStream();
            os.write(pay);
            os.flush();
            os.close();

            out.http = c.getResponseCode();
            String text;
            if (out.http >= 200 && out.http < 300) {
                text = readAll(c.getInputStream());
                if ("gemini".equals(wire)) {
                    out.text = extractGeminiStream(text);
                } else if ("trae-solo".equals(wire)) {
                    out.text = extractTraeSoloStream(text);
                } else {
                    out.text = r.stream ? extractStream(text) : extract(text, wire);
                }
                out.ok = !out.text.isEmpty();
                // 带上原始响应片段：网关业务码（如 WorkBuddy 11128）藏在 JSON 里，
                // 只报"回了空内容"会把真实原因吞掉，没法排查。
                if (!out.ok) out.error = "回了空内容：" + brief(text);
            } else {
                text = readAll(c.getErrorStream());
                out.error = "HTTP " + out.http + " " + brief(text);
            }
        } catch (Throwable e) {
            out.error = String.valueOf(e);
        } finally {
            out.ms = System.currentTimeMillis() - t0;
            if (c != null) try { c.disconnect(); } catch (Throwable ignored) { }
        }
        return out;
    }

    /**
     * 抖音 AI 搜索直连 —— 移植自 douyin-ai-search-proxy/app.py。
     * 上游 so.douyin.com/aweme/v2/search/ai/stream/ 免登录、免签名、免 Cookie，
     * 返回 SSE，正文在每帧 data[].display.display.generation_spans[].text.content。
     * 不开任何后端，App 直接 GET。
     *
     * 上游是「搜索」接口，超长 keyword 只取开头一截。原来把整个人设 + 全部历史
     * 塞进去，对方真正那句排在末尾被截掉，模型就把 uid/人设当素材复述。
     * 现在走两阶段：① 先把整段历史发给它压成十几个字（关系/氛围摘要）；
     * ② 再带人设 + 摘要 + 对方那句，问它要这一条回复。
     * 历史条数仍按用户在设置里配的 contextSize() 拉，一条不少，只是先压缩。
     */
    private static Res douyinSearch(Req r, long t0) {
        String user = r.user == null ? "" : r.user;
        // 群聊里对方名字没同步下来时，ApiBrain 会用 sender 的 uid 顶上（一串纯数字），
        // 模型读到就当素材复述，回复开头冒出一长串数字。这里在抖音这条线统一洗掉。
        String history = stripUid(extractHistory(user));
        String target = stripUid(extractTargetLine(user));
        String persona = stripUid(r.system == null ? "" : r.system.trim());
        if (persona.length() > 240) persona = persona.substring(0, 240);

        String summary = "";
        // 上下文不到 50 字就不压，直接用原文；超过才调一次搜索接口压到 50 字以内
        if (history.length() >= 50) {
            String compressKw = "把下面这段聊天记录压缩到50个字以内，概括两人的关系和聊天氛围。"
                    + "只输出这几个字，不要解释，不要复述对话：\n" + history;
            Res s1 = douyinSearchRaw(compressKw, r.timeoutMs);
            if (s1.ok && !s1.text.isEmpty()) {
                summary = s1.text.replace("\n", " ").trim();
                if (summary.length() > 50) summary = summary.substring(0, 50);
            }
        } else if (!history.isEmpty()) {
            summary = history.replace("\n", " ").trim();
        }
        StringBuilder kw = new StringBuilder();
        kw.append("用下面这个人的口吻和你们之间的关系，直接回一句抖音私信。\n");
        if (!persona.isEmpty()) kw.append("人设：").append(persona).append('\n');
        if (!summary.isEmpty()) kw.append("你们之前：").append(summary).append('\n');
        kw.append("对方刚说：").append(target).append('\n');
        kw.append("只回这一句，别解释，别复述人设和历史。");
        Res out = douyinSearchRaw(kw.toString(), r.timeoutMs);
        out.ms = System.currentTimeMillis() - t0;
        return out;
    }

    /** 洗掉 8 位以上的纯数字（uid / 群号）——模型爱把它们当素材复述到回复开头 */
    private static String stripUid(String s) {
        if (s == null || s.isEmpty()) return "";
        return s.replaceAll("\\d{8,}", "").trim();
    }

    /** 从 buildPrompt 输出里拆出历史块（「最近的聊天记录：」之后、对方那句之前） */
    private static String extractHistory(String user) {
        int a = user.indexOf("最近的聊天记录：");
        if (a < 0) return "";
        a += "最近的聊天记录：".length();
        // history 块末尾只有一个 \n（buildPrompt 里 sb.append('\n')），不是两个
        int b = user.indexOf("\n对方说：", a);
        if (b < 0) b = user.indexOf("\n群里 ", a);
        if (b < 0) b = user.indexOf("\n[身份]", a);
        if (b < 0) return "";
        return user.substring(a, b).trim();
    }

    /** 从 buildPrompt 输出里抠出对方真正那句（「对方说：/群里 X 说：/主人直接问：」之后） */
    private static String extractTargetLine(String user) {
        int a = -1;
        int b = user.indexOf("\n对方说：\n");
        if (b >= 0) a = b + "\n对方说：\n".length();
        if (a < 0) {
            int g = user.indexOf("群里 ");
            b = g < 0 ? -1 : user.indexOf("说：\n", g);
            if (b >= 0) a = b + "说：\n".length();
        }
        if (a < 0) {
            b = user.indexOf("主人直接问：\n");
            if (b >= 0) a = b + "主人直接问：\n".length();
        }
        if (a < 0) return user.trim();
        int z = user.indexOf("\n\n就这一句", a);
        if (z < 0) z = user.indexOf("\n\n[系统]", a);
        if (z < 0) return user.substring(a).trim();
        return user.substring(a, z).trim();
    }

    /** 抖音 AI 搜索的底层 GET：keyword → SSE 正文 */
    private static Res douyinSearchRaw(String keyword, int timeoutMs) {
        Res out = new Res();
        HttpURLConnection c = null;
        try {
            String ua = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36";
            String url = "https://so.douyin.com/aweme/v2/search/ai/stream/"
                    + "?keyword=" + java.net.URLEncoder.encode(keyword, "UTF-8")
                    + "&aid=581610&version_code=32.1.0&ai_page_type=ai_chat"
                    + "&search_channel=aweme_ai_chat&search_source=ai_default_search_keyword"
                    + "&count=5&cursor=0&offset=0&token=search&device_id=7712821478274369087"
                    + "&need_integration_card=1&enable_ai_tab_new_framework=1"
                    + "&pc_ai_search_enable_rich_media=1&enable_multiple_chat_msite=1";
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setRequestMethod("GET");
            c.setConnectTimeout(15000);
            c.setReadTimeout(Math.max(20000, timeoutMs));
            c.setRequestProperty("User-Agent", ua);
            c.setRequestProperty("Referer", "https://so.douyin.com/s?keyword="
                    + java.net.URLEncoder.encode(keyword, "UTF-8") + "&pd=ai_search");
            c.setRequestProperty("Accept", "text/event-stream,*/*");
            out.http = c.getResponseCode();
            String body = readAll(out.http >= 200 && out.http < 300
                    ? c.getInputStream() : c.getErrorStream());
            if (out.http < 200 || out.http >= 300) {
                out.error = "HTTP " + out.http + " " + brief(body);
                return out;
            }
            out.text = parseDouyinSse(body);
            out.ok = !out.text.isEmpty();
            if (!out.ok) out.error = "回了空内容：" + brief(body);
        } catch (Throwable e) {
            out.error = String.valueOf(e);
        } finally {
            out.ms = System.currentTimeMillis();
            if (c != null) try { c.disconnect(); } catch (Throwable ignored) { }
        }
        return out;
    }

    /** 拼抖音 AI 搜索 SSE 各帧 generation_spans 的正文 */
    private static String parseDouyinSse(String s) {
        if (s == null || s.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        String[] frames = s.split("\n\n");
        for (String frame : frames) {
            int d = frame.indexOf("data:");
            if (d < 0) continue;
            String payload = frame.substring(d + 5).trim();
            if (payload.isEmpty() || payload.charAt(0) != '{') continue;
            int g = payload.indexOf("\"generation_spans\"");
            if (g < 0) continue;
            // 从 generation_spans 起，找里面每一段 "content":"..."
            int from = g;
            while (true) {
                int ci = payload.indexOf("\"content\"", from);
                if (ci < 0) break;
                String t = jsonStr(payload, ci);
                if (t != null && !t.isEmpty()) sb.append(t);
                from = ci + 9;
            }
        }
        // 抖音 AI 搜索会在回答正文里带引用文献的长数字 id（如 7706120540492755215），
        // 原样发出去就是回复开头那串数字。输出层统一洗掉。
        return stripUid(sb.toString());
    }

    /** 拉模型列表（{base}/models）；拿不到就返回空列表，不抛 */
    public static List<String> models(String base, String key, boolean keyless, List<String[]> headers) {
        return models(base, key, keyless, headers, "", "");
    }

    /**
     * 带登录凭据的模型列表。
     *
     * 登录通道（cookie / oauth token）和 Key 是两条完全不同的认证路，
     * 所以单独一个重载而不是往上面那个塞两个空参数。
     */
    public static List<String> models(String base, String key, boolean keyless,
                                      List<String[]> headers, String loginCred, String loginId) {
        List<String> out = new ArrayList<String>();
        HttpURLConnection c = null;
        try {
            String b = base == null ? "" : base.trim();
            while (b.endsWith("/")) b = b.substring(0, b.length() - 1);
            if (b.isEmpty()) return out;
            c = (HttpURLConnection) new URL(b + "/models").openConnection();
            c.setConnectTimeout(12000);
            c.setReadTimeout(20000);
            c.setRequestProperty("Accept", "application/json");
            if (keyless) {
                String session = freeSession();
                c.setRequestProperty("Authorization", "Bearer public");
                c.setRequestProperty("User-Agent", "opencode/latest/2.0.26/cli");
                c.setRequestProperty("x-opencode-client", "cli");
                c.setRequestProperty("x-opencode-session", session);
                c.setRequestProperty("x-opencode-session-id", session);
                c.setRequestProperty("x-session-affinity", session);
                c.setRequestProperty("x-session-id", session);
                c.setRequestProperty("x-opencode-project", "global");
            } else if (loginCred != null && !loginCred.isEmpty()) {
                Req lr = new Req();
                lr.loginCred = loginCred;
                lr.loginId = loginId;
                applyLoginHeaders(c, lr);
            } else if (key != null && !key.trim().isEmpty()) {
                c.setRequestProperty("Authorization", "Bearer " + key.trim());
            }
            if (headers != null) {
                for (String[] h : headers) {
                    if (h == null || h.length < 2) continue;
                    try { c.setRequestProperty(h[0], h[1]); } catch (Throwable ignored) { }
                }
            }
            int code = c.getResponseCode();
            if (code < 200 || code >= 300) return out;
            String text = readAll(c.getInputStream());
            out.addAll(parseIds(text));
        } catch (Throwable ignored) {
        } finally {
            if (c != null) try { c.disconnect(); } catch (Throwable ignored) { }
        }
        return out;
    }

    /**
     * 按登录通道自身的接口拉模型表。
     *
     * 每家的模型表地址不一样，统一打 {base}/models 是拉不到的：
     *   WorkBuddy 国内版 /v2/enterprises/personal/models
     *   WorkBuddy 国际版 /v3/config
     *   端砚          /api/tokenplan/v1/models?page=1&page_size=200
     * 这是「xdpool 拉得到、App 拉不到」的根因。
     *
     * 接口拉不到时退回包里那张内置表（channel-models.json）——
     * TRAE / Qoder / 豆包 / 魔法师这些平台根本没有列表接口，
     * xdpool 自己也是用产品内置表，不是凭空猜的。
     */
    public static List<ApiCatalog.Model> modelsFor(LoginChannels.Channel ch, String cred) {
        List<ApiCatalog.Model> out = new ArrayList<ApiCatalog.Model>();
        if (ch == null) return out;
        String kind = ch.modelsKind == null ? "" : ch.modelsKind;
        String url = ch.modelsUrl == null ? "" : ch.modelsUrl;
        // 先打接口
        if (!url.isEmpty()) {
            out = fetchModelList(ch, cred, url, kind);
        }
        /*
         * 接口给了 → 也把内置表并进来，不是「二选一」。
         *
         * 上一版是 `if (out.isEmpty()) 内置表`，一次只信一个来源。
         * 但两边的覆盖面不一样：接口只下发「当前账号此刻能用的」，
         * 内置表里有接口压根不下发的（比如只由 v3/config 给的免费变体、
         * 或者别的 agent 才看得到的模型）。合并之后用户看到的是并集，
         * 而且远端字段优先（同 id 用远端的 ctx / vision）。
         *
         * 这正是 xdpool 的 reconcileWithFallback 在做的事：以表为骨架、
         * 远端覆盖，再加一条「远端多出来但确实存在的照留」。
         */
        List<ApiCatalog.Model> builtin = ApiCatalog.channelModels(AppCtx.get(), ch.id);
        if (builtin != null && !builtin.isEmpty()) {
            for (ApiCatalog.Model b : builtin) {
                ApiCatalog.Model hit = null;
                for (ApiCatalog.Model m : out) {
                    if (m.id.equals(b.id)) { hit = m; break; }
                }
                if (hit == null) {
                    out.add(b);
                } else {
                    // 远端优先，但缺的字段用内置表补
                    if (hit.name == null || hit.name.isEmpty() || hit.name.equals(hit.id)) {
                        if (b.name != null && !b.name.isEmpty()) hit.name = b.name;
                    }
                    if (hit.ctx <= 0 && b.ctx > 0) hit.ctx = b.ctx;
                    if (!hit.vision && b.vision) hit.vision = true;
                }
            }
        }
        // 最后兜底：仍为空且 chatUrl 能推 base，试一次通用 /models
        if (out.isEmpty() && !ch.chatUrl.isEmpty()) {
            for (String id : models(baseOf(ch.chatUrl), "", false, null, cred, ch.id)) {
                ApiCatalog.Model m = new ApiCatalog.Model();
                m.id = id;
                m.name = id;
                out.add(m);
            }
        }
        return out;
    }

    /** 真正发那一次模型列表请求 */
    private static List<ApiCatalog.Model> fetchModelList(LoginChannels.Channel ch, String cred,
                                                         String url, String kind) {
        List<ApiCatalog.Model> out = new ArrayList<ApiCatalog.Model>();
        String token = "";
        String ua = "";
        boolean sendCookie = false;
        boolean workbuddyCn = "workbuddy-cn".equals(kind);
        boolean workbuddyGl = "workbuddy-global".equals(kind);
        boolean magicrew = "magicrew".equals(kind);
        if (magicrew) {
            /*
             * 超级麦吉的凭据是登录抓来的 JSON：{jwt,org,nickname,user_id,...}。
             * 之前落进 else 兜底用 cookieValue 去解析（按 ; 和 = 切），
             * 对 JSON 完全无效 → token 空 → 接口 401 → 静默退回空表，
             * 用户看到的就是「拉不了模型」。照 applyLoginHeaders 的口径取。
             */
            token = jsonField(cred, "jwt");
            if (token.isEmpty()) token = cookieValue(cred, "jwt", "token", "access_token");
        } else if ("shenduan".equals(kind)) {
            token = cookieValue(cred, "uaa-token");
            sendCookie = true;
            ua = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/153.0.0.0 Safari/537.36";
        } else if (workbuddyCn || workbuddyGl) {
            /*
             * WorkBuddy 的凭据是 oauth 换来的 JSON（见 LoginFlows.AuthStateFlow）：
             *   {"accessToken":"..","access_token":"..","domain":"..","uid":"..",...}
             * 之前用 cookieValue 去解析（按 ; 和 = 切），对 JSON 完全无效，
             * token 取空 → 模型接口 401 → 静默退回内置表。
             * 现在先从 JSON 取，再退回 cookie / 裸 token 两种老格式。
             */
            token = jsonField(cred, "accessToken");
            if (token.isEmpty()) token = jsonField(cred, "access_token");
            if (token.isEmpty()) token = cookieValue(cred, "access_token", "accesstoken", "token");
            if (token.isEmpty() && cred != null && cred.indexOf('=') < 0
                    && !cred.trim().startsWith("{")) token = cred.trim();
            sendCookie = cred != null && cred.indexOf('=') >= 0 && cred.indexOf("{") < 0;
            ua = workbuddyGl ? "WorkBuddy/5.5.2" : "CLI/2.63.2 CodeBuddy/2.63.2";
        } else {
            /*
             * 「内置表」那几家（trae / codearts / qoder / qodercn / qwen / gemini）
             * **不再直接 return 空表**。
             *
             * 上一版这里写的是 `if ("builtin".equals(kind)) return out;`，
             * 注释说「即使有地址也常常要 OAuth token，接口基本不给列」。
             * 后果是这六家永远只吃包里的内置表 —— gemini 那张表只有 1 条，
             * 于是用户看到的就是「只有一个模型」，而且永远不会变。
             *
             * 现在照常发一次请求：成了就用真的列表，没成（401/404/HTML）
             * 自然还是空，调用方会退回内置表，行为只会变好不会变坏。
             */
            token = cookieValue(cred, "access_token", "accesstoken", "jwt", "token");
            if (token.isEmpty() && cred != null && cred.indexOf('=') < 0) token = cred.trim();
            sendCookie = cred != null && cred.indexOf('=') >= 0;
        }
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(12000);
            c.setReadTimeout(25000);
            c.setRequestProperty("Accept", "application/json");
            if (!ua.isEmpty()) c.setRequestProperty("User-Agent", ua);
            if (!token.isEmpty()) c.setRequestProperty("Authorization", "Bearer " + token);
            if (magicrew) {
                // 接口认小写组织码头，和 chat 一致（大写 X-Organization-Code 不认）
                String org = jsonField(cred, "org");
                if (org.isEmpty()) org = jsonField(cred, "organization_code");
                if (!org.isEmpty()) c.setRequestProperty("organization-code", org);
                c.setRequestProperty("language", "zh_CN");
                c.setRequestProperty("Origin", "https://www.letsmagic.cn");
            }
            if (sendCookie && cred != null && !cred.isEmpty()) {
                c.setRequestProperty("Cookie", cred);
            }
            if (workbuddyCn || workbuddyGl) {
                /*
                 * 模型列表接口和 chat 一样认这套身份头（pack.js：
                 * Authorization + X-Domain + User-Agent + X-Product:SaaS + X-Product-Code）。
                 * domain/uid 从 JSON 凭据里取，兼容老的 cookie / accessToken 命名。
                 */
                String dom = jsonField(cred, "domain");
                if (dom.isEmpty()) dom = cookieValue(cred, "domain");
                String uid = jsonField(cred, "uid");
                if (uid.isEmpty()) uid = jsonField(cred, "user_id");
                if (uid.isEmpty()) uid = cookieValue(cred, "uid", "user_id", "x-user-id");
                c.setRequestProperty("X-Product", "SaaS");
                c.setRequestProperty("X-Requested-With", "XMLHttpRequest");
                if (!dom.isEmpty()) c.setRequestProperty("X-Domain", dom);
                if (!uid.isEmpty()) c.setRequestProperty("X-User-Id", uid);
            }
            if (workbuddyCn) {
                c.setRequestProperty("Origin", "https://www.codebuddy.cn");
                c.setRequestProperty("Referer", "https://www.codebuddy.cn/");
                c.setRequestProperty("X-Product-Code", "codebuddy");
            }
            if (workbuddyGl) {
                c.setRequestProperty("X-Product-Code", "workbuddy");
            }
            /*
             * 超级麦吉真正能列模型的接口是 POST，且必须带 body：
             *   POST /api/v1/service-providers/available-models
             *   {"category":"llm","model_types":[]}
             * GET 这个地址回 405 Allow: POST；flows/models 回 6008 套餐不支持。
             * 已用真实账号实测：这个 POST 回 14 条（6 条对话模型 + embedding/图片）。
             */
            if (magicrew) {
                c.setRequestMethod("POST");
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "application/json");
                String body = "{\"category\":\"llm\",\"model_types\":[]}";
                java.io.OutputStream os = c.getOutputStream();
                try {
                    os.write(body.getBytes("UTF-8"));
                    os.flush();
                } finally {
                    try { os.close(); } catch (Throwable ignored) { }
                }
            }
            int code = c.getResponseCode();
            if (code < 200 || code >= 300) {
                // 非 2xx 也把 body 记下来（比如 405 Allow: POST、HTML 错误页），别只记一个码
                String eb = "";
                try {
                    java.io.InputStream es = c.getErrorStream();
                    if (es != null) eb = readAll(es);
                } catch (Throwable ignored) { }
                LogStore.add("API: " + ch.name + " 模型表 HTTP " + code
                        + " url=" + url + " body=" + briefLog(eb));
                return out;
            }
            String body = readAll(c.getInputStream());
            /*
             * 业务码错误（HTTP 200 但 body 里 code != 成功）也必须落日志。
             * 超级麦吉的 flows/models 回 200 + {"code":6008,"message":"当前套餐不支持使用"}，
             * 之前只看 HTTP 200 就当成功，解析出 0 条，用户只看到「没拉到」，
             * 真正的 6008 原文从没写进日志。
             */
            String bizCode = jsonField(body, "code");
            String bizMsg = jsonField(body, "message");
            if (!bizCode.isEmpty() && !"0".equals(bizCode) && !"1000".equals(bizCode)
                    && !"200".equals(bizCode)) {
                LogStore.add("API: " + ch.name + " 模型表业务错误 code=" + bizCode
                        + " message=" + bizMsg + " url=" + url);
            }
            LogStore.add("API: " + ch.name + " 模型表原始响应(" + body.length()
                    + "B)=" + briefLog(body));
            if ("shenduan".equals(kind)) {
                out.addAll(scienceModels(body));
            } else if ("magicrew".equals(kind)) {
                out.addAll(magicModels(body));
            } else if ("astudio".equals(kind)) {
                out.addAll(astudioModels(body));
            } else if (workbuddyCn || workbuddyGl) {
                out.addAll(workBuddyModels(body));
            } else {
                out.addAll(upstreamModels(body));
            }
        } catch (Throwable e) {
            LogStore.add("API: " + ch.name + " 模型表异常 " + e);
        } finally {
            if (c != null) try { c.disconnect(); } catch (Throwable ignored) { }
        }
        return out;
    }

    /**
     * WorkBuddy / CodeBuddy 的模型目录。
     *
     * 响应形状（实测，2026-12）：
     *   {
     *     "code": 0, "msg": "OK",
     *     "data": {
     *       "agents": [ { "name": "cli", "models": ["auto","hy4std", ...] }, ... ],
     *       "models": [ { "id":"auto", "name":"Fast", "maxInputTokens":176000,
     *                     "maxOutputTokens":24000, "supportsImages":true,
     *                     "credits":"x0.15", "disabled":false, ... }, ... ]
     *     }
     *   }
     *
     * 两个必须照做的点：
     *
     *  1. **模型对象在 `data.models`，不在 `agents[].models`**。后者只是
     *     字符串 id 列表，用来标「这个 agent 能用哪些」。旧解析器在 agents
     *     那里就 break 了，所以一条都拿不到（见 arrayObjects 的注释）。
     *
     *  2. `agents[].models` 只能用来**排序**，不能用来过滤。xdpool 的原话是
     *     照抄一个只服务 cli agent 的客户端，会把目录砍掉一半——用户的感受是
     *     「刷新没发现新东西」。所以这里：白名单里的排前面，其余照留。
     */
    private static List<ApiCatalog.Model> workBuddyModels(String json) {
        List<ApiCatalog.Model> out = new ArrayList<ApiCatalog.Model>();
        // 1) agents[].models 的 id 并集，只用于排序
        List<String> preferredIds = new ArrayList<String>();
        for (String agent : arrayObjects(json, "agents")) {
            int mi = agent.indexOf("\"models\"");
            if (mi < 0) continue;
            int b = agent.indexOf('[', mi);
            if (b < 0) continue;
            int e = agent.indexOf(']', b);
            if (e < 0) continue;
            String arr = agent.substring(b + 1, e);
            for (String part : arr.split(",")) {
                String v = part.trim();
                if (v.length() < 3) continue;
                if (v.charAt(0) != '"') continue;
                v = v.substring(1, v.length() - 1);
                if (!v.isEmpty() && !preferredIds.contains(v)) preferredIds.add(v);
            }
        }
        // 2) 真正的模型对象在 data.models
        List<ApiCatalog.Model> head = new ArrayList<ApiCatalog.Model>();
        List<ApiCatalog.Model> tail = new ArrayList<ApiCatalog.Model>();
        for (String o : arrayObjects(json, "models")) {
            String id = jsonField(o, "id");
            if (id.isEmpty()) continue;
            if (o.indexOf("\"disabled\":true") >= 0) continue;
            ApiCatalog.Model m = new ApiCatalog.Model();
            m.id = id;
            String name = jsonField(o, "name");
            m.name = name.isEmpty() ? id : name;
            m.ctx = jsonLong(o, "maxInputTokens");
            if (m.ctx <= 0) m.ctx = jsonLong(o, "maxAllowedSize");
            if (m.ctx <= 0) m.ctx = jsonLong(o, "contextWindow");
            if (m.ctx <= 0) m.ctx = jsonLong(o, "context_length");
            m.vision = o.indexOf("\"supportsImages\":true") >= 0;
            if (o.indexOf("\"credits\":\"x0\"") >= 0 || o.indexOf("\"credits\":\"0x\"") >= 0) m.free = true;
            if (preferredIds.contains(id)) head.add(m); else tail.add(m);
        }
        out.addAll(head);
        out.addAll(tail);
        return out;
    }

    /** 端砚 tokenplan: {"data":{"models":[{"id","display_name","context_length","input_types"}]}} */
    private static List<ApiCatalog.Model> scienceModels(String json) {
        List<ApiCatalog.Model> out = new ArrayList<ApiCatalog.Model>();
        for (String o : arrayObjects(json, "models")) {
            String id = jsonField(o, "id");
            if (id.isEmpty()) continue;
            ApiCatalog.Model m = new ApiCatalog.Model();
            m.id = id;
            String name = jsonField(o, "display_name");
            m.name = name.isEmpty() ? id : name;
            m.ctx = jsonLong(o, "context_length");
            m.vision = o.contains("\"image\"");
            out.add(m);
        }
        return out;
    }

    /** WorkBuddy / Cline / LobsterAI / MiniMax: {"data":{"models":[{"id","name"}]}} */
    private static List<ApiCatalog.Model> upstreamModels(String json) {
        List<ApiCatalog.Model> out = new ArrayList<ApiCatalog.Model>();
        for (String o : arrayObjects(json, "models")) {
            String id = jsonField(o, "id");
            if (id.isEmpty()) continue;
            ApiCatalog.Model m = new ApiCatalog.Model();
            m.id = id;
            String name = jsonField(o, "name");
            m.name = name.isEmpty() ? id : name;
            m.ctx = jsonLong(o, "maxInputTokens");
            if (m.ctx <= 0) m.ctx = jsonLong(o, "contextWindow");
            if (m.ctx <= 0) m.ctx = jsonLong(o, "context_length");
            m.vision = o.contains("\"supportsImages\":true") || o.contains("\"supportsImage\":true");
            out.add(m);
        }
        return out;
    }

    /**
     * 魔法师（超级麦吉）：清单可能在 `data` 里，也可能在 `models` 里，
     * 而且两处的元素键名不统一（`id` / `model` / `modelId`）。
     *
     * 旧实现把「从 data 到 [ 之间的那段字符」剥掉引号当 key 传给 arrayObjects，
     * 是个临时凑合的写法 —— key 拼出来是什么，全看响应长什么样。
     * 现在直接扫：先试 models 的对象数组，再试 data 的对象数组。
     */
    private static List<ApiCatalog.Model> flowModels(String json) {
        List<ApiCatalog.Model> out = new ArrayList<ApiCatalog.Model>();
        List<String> objs = arrayObjects(json, "models");
        if (objs.isEmpty()) objs = arrayObjects(json, "data");
        for (String o : objs) {
            String id = jsonField(o, "id");
            if (id.isEmpty()) id = jsonField(o, "model");
            if (id.isEmpty()) id = jsonField(o, "modelId");
            if (id.isEmpty()) continue;
            ApiCatalog.Model m = new ApiCatalog.Model();
            m.id = id;
            String name = jsonField(o, "name");
            m.name = name.isEmpty() ? id : name;
            m.ctx = jsonLong(o, "contextWindow");
            if (m.ctx <= 0) m.ctx = jsonLong(o, "context_length");
            out.add(m);
        }
        return out;
    }

    /**
     * 超级麦吉真实模型接口 POST /api/v1/service-providers/available-models 的返回：
     * {"code":1000,"data":[{"id":"959128799579303937","name":"DeepSeek V4.1 Flash",
     *   "model_id":"deepseek-v4.1-flash","model_type":3,"category":"llm", ...}]}
     * 注意真正的模型 id 在 model_id，id 只是平台数字主键。
     * model_type: 3=对话大模型 4=embedding 0=文生图，只留 3。
     * 这个接口不下发上下文长度，交给 modelsFor 的内置表补。
     */
    /** 日志裁剪：单行 + 最多 400 字，避免整段 HTML/JSON 刷屏 */
    private static String briefLog(String s) {
        if (s == null) return "";
        s = s.replace('\r', ' ').replace('\n', ' ').trim();
        return s.length() > 400 ? s.substring(0, 400) + "…" : s;
    }

    private static List<ApiCatalog.Model> magicModels(String json) {
        List<ApiCatalog.Model> out = new ArrayList<ApiCatalog.Model>();
        List<String> objs = arrayObjects(json, "data");
        if (objs.isEmpty()) objs = arrayObjects(json, "models");
        for (String o : objs) {
            long mt = jsonLong(o, "model_type");
            if (mt != 3) continue;
            String id = jsonField(o, "model_id");
            if (id.isEmpty()) id = jsonField(o, "id");
            if (id.isEmpty()) continue;
            ApiCatalog.Model m = new ApiCatalog.Model();
            m.id = id;
            String name = jsonField(o, "name").trim();
            m.name = name.isEmpty() ? id : name;
            out.add(m);
        }
        return out;
    }

    /**
     * AStudio（讯飞）：{"code":0,"data":{"models":[...]}} 或 data 直接是数组。
     *
     * 旧实现自己写了一遍括号匹配，**没跳过字符串内部** —— 模型名或描述里
     * 带一个 "}" 就整段错位。现在统一走 sliceObjects。
     */
    private static List<ApiCatalog.Model> astudioModels(String json) {
        List<ApiCatalog.Model> out = new ArrayList<ApiCatalog.Model>();
        List<String> objs = arrayObjects(json, "models");
        if (objs.isEmpty()) objs = arrayObjects(json, "data");
        for (String o : objs) {
            String id = jsonField(o, "id");
            if (id.isEmpty()) id = jsonField(o, "modelId");
            if (id.isEmpty()) id = jsonField(o, "model_id");
            if (id.isEmpty()) continue;
            ApiCatalog.Model m = new ApiCatalog.Model();
            m.id = id;
            String name = jsonField(o, "name");
            if (name.isEmpty()) name = jsonField(o, "displayName");
            m.name = name.isEmpty() ? id : name;
            m.ctx = jsonLong(o, "contextWindow");
            if (m.ctx <= 0) m.ctx = jsonLong(o, "maxInputTokens");
            if (m.ctx <= 0) m.ctx = jsonLong(o, "context_length");
            out.add(m);
        }
        return out;
    }

    /**
     * 取 {"key":[ {...}, {...} ]} 里每个顶层对象。
     *
     * 这个函数踩过一次大坑，记录在这里免得再犯：
     *
     * WorkBuddy 的模型目录里，`"models"` 这个键**出现两次**。第一次是
     * `data.agents[0].models`，值是一个**字符串数组**
     * `["auto","max-model","hy4std", ...]`；第二次才是
     * `data.models`，值才是对象数组 `[{"id":"auto", ...}, ...]`。
     *
     * 旧实现用 `json.indexOf("\"models\"")` 只找第一次出现，于是拿到的是
     * 那个字符串数组：循环里只在 `{` 时开槽，全是字符串一个槽都开不出来，
     * 接着遇到 `]` 且 depth==0 直接 break —— **返回 0 条**。
     *
     * 表现就是「xdpool 拉得到、App 拉不到」，而且不报错、不抛异常，
     * 只是默默地退回内置表。同一段代码打端砚的 tokenplan 却正常（11 条），
     * 因为那边的 `"models"` 第一次出现就是对象数组 —— 这就是为什么这个
     * bug 藏了这么久：它只在特定平台的响应结构下才现形。
     *
     * 现在的规则：
     *   1. 从每个 `"key"` 出现位置往后找 `[`；
     *   2. **确认这个数组的第一个非空白字符是 `{`**，不是就跳过、继续找下一个；
     *   3. 扫的时候跳过字符串内部（含转义），避免 `{`/`}`/`]` 出现在值里时错位。
     *
     * 第 2 条是关键：它把「名字叫 models 的字符串数组」和「名字叫 models 的
     * 对象数组」区分开了，不用去猜谁是 data 下的那个。
     */
    private static List<String> arrayObjects(String json, String key) {
        List<String> out = new ArrayList<String>();
        if (json == null || key == null || key.isEmpty()) return out;
        String needle = "\"" + key + "\"";
        int from = 0;
        while (true) {
            int k = json.indexOf(needle, from);
            if (k < 0) return out;
            from = k + needle.length();
            // 必须紧跟冒号才算键，否则可能是值里出现的同样字样
            int colon = skipWs(json, k + needle.length());
            if (colon >= json.length() || json.charAt(colon) != ':') continue;
            int b = skipWs(json, colon + 1);
            if (b >= json.length() || json.charAt(b) != '[') continue;
            // 只认「对象数组」：第一个非空白元素是 '{'（空数组 [] 也接受）
            int first = skipWs(json, b + 1);
            if (first < json.length() && json.charAt(first) == ']') return out; // 空数组，就是 0 条
            if (first >= json.length() || json.charAt(first) != '{') continue;
            return sliceObjects(json, b);
        }
    }

    /** 跳过空白（含 \r\n\t 和空格） */
    private static int skipWs(String s, int i) {
        while (i < s.length()) {
            char c = s.charAt(i);
            if (c == ' ' || c == '\t' || c == '\r' || c == '\n') { i++; continue; }
            break;
        }
        return i;
    }

    /** 从数组起点切出每个顶层对象，正确跳过字符串内部 */
    private static List<String> sliceObjects(String json, int arrStart) {
        List<String> out = new ArrayList<String>();
        int depth = 0;
        int start = -1;
        boolean inStr = false;
        for (int i = arrStart; i < json.length(); i++) {
            char ch = json.charAt(i);
            if (inStr) {
                if (ch == '\\') { i++; continue; }
                if (ch == '"') inStr = false;
                continue;
            }
            if (ch == '"') { inStr = true; continue; }
            if (ch == '{') {
                if (depth == 0) start = i;
                depth++;
            } else if (ch == '}') {
                depth--;
                if (depth == 0 && start >= 0) {
                    out.add(json.substring(start, i + 1));
                    start = -1;
                }
            } else if (ch == ']' && depth == 0) {
                break;
            }
        }
        return out;
    }

    private static long jsonLong(String json, String key) {
        int k = json.indexOf("\"" + key + "\"");
        if (k < 0) return 0;
        int c = json.indexOf(':', k + key.length() + 2);
        if (c < 0) return 0;
        int i = c + 1;
        while (i < json.length() && Character.isWhitespace(json.charAt(i))) i++;
        int s = i;
        while (i < json.length() && (Character.isDigit(json.charAt(i)) || json.charAt(i) == '-')) i++;
        if (i == s) return 0;
        try { return Long.parseLong(json.substring(s, i)); } catch (Throwable e) { return 0; }
    }

    /**
     * 从「完整对话端点」推出 ApiClient 要的 base。
     *
     * 这是全 App 唯一的一份，{@link ApiBrain} 和 PageApi 都调它 ——
     * 以前三处各写一份，改一处漏两处，404 就是这么来的。
     *
     * 规则：`chatUrl` 存的是完整端点，而 `chat()` 会自己在 base 后拼
     * `/chat/completions`。所以必须把**整条尾巴**切掉，不能只切最后一段。
     *
     *   https://copilot.tencent.com/v2/chat/completions  →  https://copilot.tencent.com/v2
     *   https://discovery-api.intern-ai.org.cn/v1/chat/completions  →  .../v1
     *   https://xxx/v1/messages  →  https://xxx/v1
     *   https://xxx/v1/responses  →  https://xxx/v1
     *
     * 只切最后一段会把 `.../v2/chat/completions` 变成 `.../v2/chat`，
     * 再拼一次就是 `.../v2/chat/chat/completions` —— 服务端 404 Route Not Found。
     */
    public static String baseOf(String chatUrl) {
        if (chatUrl == null) return "";
        String u = chatUrl.trim();
        int q = u.indexOf('?');
        if (q >= 0) u = u.substring(0, q);
        while (u.endsWith("/")) u = u.substring(0, u.length() - 1);
        /*
         * TRAE SOLO 的 /api/agent/v3/llm_utils_chat 是完整端点，
         * 跟 gemini 一样不能被剥成 base（剥了再补 /chat/completions 就是 404）。
         */
        if (u.endsWith("/api/agent/v3/llm_utils_chat")) return u;
        // 从长到短匹配，先命中的更具体
        String[] tails = {
                "/model-gateway/v1/chat/completions",
                "/api/agent/v3/llm_utils_chat",
                "/v1/chat/completions",
                "/chat/completions",
                "/completions",
                "/messages",
                "/responses",
                "/chat",
        };
        for (String t : tails) {
            if (u.endsWith(t)) return u.substring(0, u.length() - t.length());
        }
        return u;
    }

    /** cookie 罐里取字段（大小写不敏感，值可能被 URL 编码） */
    private static String cookieValue(String jar, String... names) {
        if (jar == null) return "";
        for (String part : jar.split(";")) {
            int eq = part.indexOf('=');
            if (eq <= 0) continue;
            String key = part.substring(0, eq).trim();
            for (String want : names) {
                if (!key.equalsIgnoreCase(want)) continue;
                String v = part.substring(eq + 1).trim();
                try { v = java.net.URLDecoder.decode(v, "UTF-8"); } catch (Throwable ignored) { }
                return v;
            }
        }
        return "";
    }

    /**
     * 登录通道的认证头。
     *
     * 三种凭据形态，对应三种拼法：
     *   cookie 罐（含 = 与 ;）      → Cookie: 原样
     *   JSON（魔法师 {jwt,org}）     → Authorization: Bearer <jwt>
     *   纯 token（oauth 换来的）     → Authorization: Bearer <token>
     *
     * 腾讯 Marvis 还要一套 Ual-Access-* 签名，那个单独处理（见 marvisHeaders）。
     */
    private static void applyLoginHeaders(HttpURLConnection c, Req r) {
        String cred = r.loginCred.trim();
        if ("buddy".equals(r.loginId) || "workbuddy".equals(r.loginId)) {
            buddyHeaders(c, cred);
            return;
        }
        if ("marvis".equals(r.loginId)) {
            marvisHeaders(c, cred);
            return;
        }
        if ("trae".equals(r.loginId)) {
            traeHeaders(c, cred);
            return;
        }
        if ("codearts".equals(r.loginId)) {
            /*
             * CodeArts 的认证是华为签名，不是 Bearer。
             * 这里只补业务需要的固定头；签名在 chat() 末尾统一算。
             */
            c.setRequestProperty("User-Agent", "CodeArts-Agent/1.0 (Windows NT 10.0; Win64; x64)");
            c.setRequestProperty("Chat-Id", AppState.uid == null ? "" : AppState.uid);
            c.setRequestProperty("Session-Id", AppState.uid == null ? "" : AppState.uid);
            c.setRequestProperty("lang", "en");
            return;
        }
        if ("loomy".equals(r.loginId)) {
            /*
             * Loomy 是**双轨鉴权**（pack.js 的 loomy-auth + loomy-sign）：
             *   · 业务端点（列模型）用 `token: <session>` 头；
             *     有些端点还要 account 签名（Authorization: account ak:HMAC-SHA1）
             *   · 聊天端点额外发 `Authorization: Bearer <session>`
             * 只发一个会回 100002 缺少 token。
             *
             * 这里两个都发。签名那一路只在需要时算（业务端点），
             * 聊天端点用不到，所以这里不强制算。
             */
            c.setRequestProperty("Authorization", "Bearer " + cred);
            c.setRequestProperty("token", cred);
            c.setRequestProperty("User-Agent", "Loomy|Desktop|Electron|macOS");
            return;
        }
        if (cred.startsWith("{") && cred.indexOf("jwt") >= 0) {
            String jwt = jsonField(cred, "jwt");
            if (!jwt.isEmpty()) c.setRequestProperty("Authorization", "Bearer " + jwt);
            String org = jsonField(cred, "org");
            if (!org.isEmpty()) c.setRequestProperty("X-Organization-Code", org);
            return;
        }
        if (cred.indexOf("=") >= 0 && cred.indexOf(";") >= 0) {
            c.setRequestProperty("Cookie", cred);
            return;
        }
        c.setRequestProperty("Authorization", "Bearer " + cred);
    }

    /**
     * WorkBuddy / CodeBuddy 国内国际版的认证头。
     *
     * 之前这里走的是兜底分支，把整个凭据 JSON 串当成 Bearer token 发出去，
     * openresty 直接回 401 HTML（用户截图里那个 401 Authorization Required）。
     * 对照 GeoSeek 的 XdPool.putAuth（那个 APK 同样账号能正常对话），
     * 网关要的是：从 JSON 里取 access_token 当 Bearer，再补一套身份头。
     *
     * 凭据字段（LoginFlows.AuthStateFlow 存的）：
     *   access_token / refresh_token / domain / user_id / nickname / ...
     * 兼容 GeoSeek 那套 accessToken / uid 命名。
     */
    private static void buddyHeaders(HttpURLConnection c, String cred) {
        String domain = jsonField(cred, "domain");
        String d = (domain == null ? "" : domain).toLowerCase();
        boolean global = d.equals("workbuddy.ai") || d.endsWith(".workbuddy.ai")
                || d.equals("codebuddy.ai") || d.endsWith(".codebuddy.ai")
                || d.equals("www.workbuddy.ai") || d.equals("www.codebuddy.ai")
                || d.equals("workbuddy.cn") || d.equals("codebuddy.cn");
        String base = global ? "https://www.workbuddy.ai" : "https://copilot.tencent.com";
        String ua = global ? "WorkBuddy/5.5.2" : "CLI/2.63.2 CodeBuddy/2.63.2";

        String token = jsonField(cred, "access_token");
        if (token.isEmpty()) token = jsonField(cred, "accessToken");
        String uid = jsonField(cred, "user_id");
        if (uid.isEmpty()) uid = jsonField(cred, "uid");

        c.setRequestProperty("Accept", "text/event-stream");
        c.setRequestProperty("Content-Type", "application/json");
        c.setRequestProperty("X-Requested-With", "XMLHttpRequest");
        c.setRequestProperty("Origin", base);
        c.setRequestProperty("Referer", base + "/");
        c.setRequestProperty("User-Agent", ua);
        c.setRequestProperty("Authorization", "Bearer " + token);
        c.setRequestProperty("X-User-Id", uid);
        c.setRequestProperty("X-Domain", domain);
        c.setRequestProperty("X-Product", "SaaS");
        c.setRequestProperty("X-No-Enterprise-Id", "1");
        c.setRequestProperty("X-IDE-Name", "WorkBuddy");
        c.setRequestProperty("X-IDE-Type", "WorkBuddy");
        c.setRequestProperty("X-IDE-Version", "5.5.6");
        /*
         * 会话身份三件套 —— 缺任一，网关回业务码 11128（request illegal /
         * conversation id missing），xdpool 实测过：删一条就 400，三条齐就 200。
         * 值不校验签名，只要存在且一致，所以用随机 UUID 即可。
         * 同一会话要稳定，不能每轮换新的（每轮换 = 每轮都是新会话）。
         * 这里用 uid + domain 派生一个稳定的 conversation key，再拼三个头。
         */
        String convKey = (uid.isEmpty() ? token : uid) + "|" + domain;
        String cid = uuid5(convKey, "id");
        String rid = uuid5(convKey, "request");
        String mid = uuid5(convKey, "message");
        c.setRequestProperty("X-Conversation-ID", cid);
        c.setRequestProperty("X-Conversation-Request-ID", rid);
        c.setRequestProperty("X-Conversation-Message-ID", mid);
        c.setRequestProperty("acp-connection-id", uuid5(convKey, "acp"));
        c.setRequestProperty("X-Request-ID", java.util.UUID.randomUUID().toString());
        c.setRequestProperty("X-Agent-Intent", "craft");
        c.setRequestProperty("X-Agent-Purpose", "conversation");
        c.setRequestProperty("X-Private-Data", "true");
        c.setRequestProperty("x-codebuddy-request", "1");
    }

    /** 稳定 UUID：同一 convKey + suffix 每次都得到同一个值（网关把三件套当一个会话）。 */
    private static String uuid5(String convKey, String suffix) {
        try {
            byte[] d = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(("conversation:" + suffix + ":" + convKey).getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder(36);
            for (int i = 0; i < 16; i++) {
                if (i == 4 || i == 6 || i == 8 || i == 10) sb.append('-');
                sb.append(String.format("%02x", d[i]));
            }
            return sb.toString();
        } catch (Throwable e) {
            return java.util.UUID.randomUUID().toString();
        }
    }

    /**
     * 腾讯 Marvis 的认证头。
     *
     * 这套是「设备 id + 业务 id + 时间戳 + 一次性签名」四件套，
     * 签名是 md5(query + timestamp + ACCESS_KEY + nonce)。ACCESS_KEY 是
     * 客户端自己的常量，不是用户密钥 —— 所以放在代码里是合规的。
     *
     * 两个坑（都是实测出来的，不是文档写的）：
     *   · 少 Ual-Access-Businessid 会被回「请使用 Marvis 客户端」
     *   · UA 必须是 AsyncOpenAI/Python 2.32.0，普通 Chrome UA 回 -109
     */
    private static void marvisHeaders(HttpURLConnection c, String cred) {
        // cred 是 oauth 换来的 openid|accessToken 拼的（见 LoginRunner 之后的保存）
        String openid = "";
        String token = cred;
        int bar = cred.indexOf('|');
        if (bar > 0) {
            openid = cred.substring(0, bar);
            token = cred.substring(bar + 1);
        }
        String ts = String.valueOf(System.currentTimeMillis());
        String nonce = String.valueOf(1000 + (int) (Math.random() * 9000));
        String sig = md5("/v1/chat/completions" + ts + MARVIS_ACCESS_KEY + nonce);
        c.setRequestProperty("User-Agent", "AsyncOpenAI/Python 2.32.0");
        c.setRequestProperty("Ual-Access-Businessid", "marvis_client");
        c.setRequestProperty("Ual-Access-Timestamp", ts);
        c.setRequestProperty("Ual-Access-Nonce", nonce);
        c.setRequestProperty("Ual-Access-Signature", sig);
        c.setRequestProperty("Ual-Access-Guid", marvisGuid());
        c.setRequestProperty("Ual-Access-Access-Token", token);
        c.setRequestProperty("Ual-Access-Login-Type", "QC");
        if (!openid.isEmpty()) c.setRequestProperty("Ual-Access-Openid", openid);
    }

    /**
     * TRAE 的认证头 —— 一整套 Cloud-IDE 专有头，缺一个就是 401/403。
     *
     * 凭据格式：`accessToken|uid`（TraeLogin 存进去的就是这个）。
     *
     * 这些值的出处是 TRAE 桌面端（pack.js 的 traeSOLOHeaders），
     * 不是猜的：`Authorization` 用的是 **Cloud-IDE-JWT** 前缀，不是 Bearer；
     * token 还要同时塞进 `X-Cloudide-Token` 和 `X-Ide-Token`；
     * `X-App-Version` 是字面量 "default"，`X-App-Version-Code` 才是版本号。
     */
    private static void traeHeaders(HttpURLConnection c, String cred) {
        String token = cred;
        String uid = "";
        int bar = cred.indexOf('|');
        if (bar > 0) {
            token = cred.substring(0, bar);
            uid = cred.substring(bar + 1);
        }
        c.setRequestProperty("Accept", "application/json");
        c.setRequestProperty("User-Agent", "Trae/0.1.52");
        c.setRequestProperty("Authorization", "Cloud-IDE-JWT " + token);
        c.setRequestProperty("X-Cloudide-Token", token);
        c.setRequestProperty("X-Ide-Token", token);
        if (!uid.isEmpty()) c.setRequestProperty("X-Uid", uid);
        c.setRequestProperty("X-App-Id", "6eefa01c-1036-4c7e-9ca5-d891f63bfcd8");
        c.setRequestProperty("X-App-Version", "default");
        c.setRequestProperty("X-Ide-Version", "0.1.52");
        c.setRequestProperty("X-Ide-Version-Code", "20260811");
        c.setRequestProperty("X-App-Version-Code", "20260811");
        c.setRequestProperty("X-Ide-Version-Type", "stable");
        c.setRequestProperty("X-Device-Type", "macos");
        c.setRequestProperty("X-OS-Version", "macOS 15.7.4");
        c.setRequestProperty("X-Device-Brand", "Apple");
        c.setRequestProperty("Request-Traffic-Type", "prod");
    }

    /**
     * CodeArts（华为云）的请求签名 —— SDK-HMAC-SHA256。
     *
     * 华为的网关不吃 Bearer，每个请求都要临时算一遍签名，而且**签名头本身
     * 也参与签名**（x-sdk-date / x-sdk-content-sha256 / x-security-token），
     * 少一个或被改动就回 403。这套是从 pack.js 的 signRequestHuawei
     * （31446-31469）逐行移植的。
     *
     * 凭据格式：`ak|sk|st`（access_key_id / secret_access_key / security_token）
     *
     * 算法：
     *   1. payloadHash = sha256hex(body)
     *   2. 收集待签头：host、x-sdk-date、x-sdk-content-sha256、x-security-token，
     *      非 GET 再加 content-type；名字小写**排序**
     *   3. canonicalRequest = METHOD \n URI(末尾补/) \n query \n
     *      每个头一行 "k:v" \n \n signedHeaders \n payloadHash
     *   4. stringToSign = "SDK-HMAC-SHA256\n" + dateStamp + "\n" + sha256hex(canonicalRequest)
     *   5. signature = hmacSha256hex(sk, stringToSign)
     *   6. Authorization: SDK-HMAC-SHA256 Access=<ak>,SignedHeaders=<...>,Signature=<...>
     */
    private static void codeartsSign(HttpURLConnection c, String cred, String method,
                                     String urlStr, String body) {
        String ak = "";
        String sk = "";
        String st = "";
        int b1 = cred.indexOf('|');
        if (b1 > 0) {
            ak = cred.substring(0, b1);
            String rest = cred.substring(b1 + 1);
            int b2 = rest.indexOf('|');
            if (b2 > 0) { sk = rest.substring(0, b2); st = rest.substring(b2 + 1); }
            else sk = rest;
        } else {
            ak = cred;
        }
        try {
            java.net.URL u = new java.net.URL(urlStr);
            String uri = u.getPath();
            if (!uri.endsWith("/")) uri = uri + "/";
            String query = u.getQuery() == null ? "" : u.getQuery();
            String host = u.getHost();
            int port = u.getPort();
            if (port > 0 && port != u.getDefaultPort()) host = host + ":" + port;

            // 2026-12-10T18:47:20.123Z → 20261210T184720Z
            String iso = new java.text.SimpleDateFormat("yyyyMMdd'T'HHmmss'Z'", java.util.Locale.US)
                    .format(new java.util.Date());
            String payloadHash = sha256Hex(body == null ? "" : body);

            java.util.TreeMap<String, String> hs = new java.util.TreeMap<String, String>();
            hs.put("host", host);
            hs.put("x-sdk-date", iso);
            hs.put("x-sdk-content-sha256", payloadHash);
            hs.put("x-security-token", st);
            if (!"GET".equalsIgnoreCase(method)) hs.put("content-type", "application/json");

            StringBuilder headerLines = new StringBuilder();
            for (java.util.Map.Entry<String, String> e : hs.entrySet()) {
                headerLines.append(e.getKey()).append(':').append(e.getValue()).append('\n');
            }
            String signedHeaders = joinKeys(hs);
            String canonicalRequest = method + "\n" + uri + "\n" + query + "\n"
                    + headerLines + "\n" + signedHeaders + "\n" + payloadHash;
            String stringToSign = "SDK-HMAC-SHA256\n" + iso + "\n" + sha256Hex(canonicalRequest);
            String signature = hmacSha256Hex(sk, stringToSign);

            for (java.util.Map.Entry<String, String> e : hs.entrySet()) {
                c.setRequestProperty(e.getKey(), e.getValue());
            }
            c.setRequestProperty("Authorization",
                    "SDK-HMAC-SHA256 Access=" + ak + ",SignedHeaders=" + signedHeaders
                            + ",Signature=" + signature);
        } catch (Throwable e) {
            LogStore.add("API: CodeArts 签名失败 " + e);
        }
    }

    /**
     * Loomy 的 account 签名（HMAC-SHA1）。
     *
     * 算法（pack.js 的 loomy-sign.ts）：
     *   stringToSign = method \n escapedPath \n escapedQuery \n md5base64(body) \n
     *                  contentType \n date \n nonce \n "" \n ""
     *   signature = base64(HMAC-SHA1(accessKeySecret, stringToSign))
     *   头：Authorization: account <accessKeyId>:<signature>
     *       Date、Nonce、Content-Type、Content-MD5（body 非空时）
     *
     * 目前只用于「列模型」等业务端点；聊天端点是 Bearer + token 双头。
     */
    static void loomySign(HttpURLConnection c, String accessKeyId, String accessKeySecret,
                          String method, String urlStr, String body) {
        try {
            java.net.URL u = new java.net.URL(urlStr);
            String path = u.getPath() == null ? "/" : u.getPath();
            String query = u.getQuery() == null ? "" : u.getQuery();
            String md5 = body == null || body.isEmpty() ? ""
                    : md5Base64(body);
            String date = java.text.DateFormat.getDateTimeInstance(
                    java.text.DateFormat.MEDIUM, java.text.DateFormat.MEDIUM,
                    java.util.Locale.US)
                    .format(new java.util.Date());
            // UTC 格式："EEE, dd MMM yyyy HH:mm:ss GMT"
            java.text.SimpleDateFormat f = new java.text.SimpleDateFormat(
                    "EEE, dd MMM yyyy HH:mm:ss 'GMT'", java.util.Locale.US);
            f.setTimeZone(java.util.TimeZone.getTimeZone("GMT"));
            date = f.format(new java.util.Date());
            String nonce = java.util.UUID.randomUUID().toString();
            String contentType = "application/json";
            String stringToSign = method + "\n" + rfc3986(path) + "\n" + query + "\n"
                    + md5 + "\n" + contentType + "\n" + date + "\n" + nonce + "\n\n";
            String sig = hmacSha1Base64(accessKeySecret, stringToSign);
            c.setRequestProperty("Authorization", "account " + accessKeyId + ":" + sig);
            c.setRequestProperty("Date", date);
            c.setRequestProperty("Nonce", nonce);
            c.setRequestProperty("Content-Type", contentType);
            if (!md5.isEmpty()) c.setRequestProperty("Content-MD5", md5);
        } catch (Throwable e) {
            LogStore.add("API: Loomy 签名失败 " + e);
        }
    }

    /** RFC3986 转义（Loomy 的签名要这个，不是标准 URLEncoder） */
    private static String rfc3986(String s) {
        StringBuilder sb = new StringBuilder();
        for (byte b : s.getBytes(java.nio.charset.StandardCharsets.UTF_8)) {
            int c = b & 0xFF;
            if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')
                    || c == '-' || c == '_' || c == '.' || c == '~' || c == '/') {
                sb.append((char) c);
            } else {
                sb.append('%');
                String h = Integer.toHexString(c).toUpperCase(java.util.Locale.US);
                if (h.length() == 1) sb.append('0');
                sb.append(h);
            }
        }
        return sb.toString();
    }

    private static String md5Base64(String s) {
        try {
            java.security.MessageDigest d = java.security.MessageDigest.getInstance("MD5");
            return android.util.Base64.encodeToString(
                    d.digest(s.getBytes(java.nio.charset.StandardCharsets.UTF_8)),
                    android.util.Base64.NO_WRAP);
        } catch (Throwable e) {
            return "";
        }
    }

    private static String hmacSha1Base64(String key, String data) {
        try {
            javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA1");
            mac.init(new javax.crypto.spec.SecretKeySpec(
                    key.getBytes(java.nio.charset.StandardCharsets.UTF_8), "HmacSHA1"));
            return android.util.Base64.encodeToString(
                    mac.doFinal(data.getBytes(java.nio.charset.StandardCharsets.UTF_8)),
                    android.util.Base64.NO_WRAP);
        } catch (Throwable e) {
            return "";
        }
    }

    private static String joinKeys(java.util.TreeMap<String, String> m) {
        StringBuilder sb = new StringBuilder();
        for (String k : m.keySet()) {
            if (sb.length() > 0) sb.append(';');
            sb.append(k);
        }
        return sb.toString();
    }

    private static String sha256Hex(String s) {
        return sha256Hex(s == null ? new byte[0] : s.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    private static String sha256Hex(byte[] b) {
        try {
            java.security.MessageDigest d = java.security.MessageDigest.getInstance("SHA-256");
            return hex(d.digest(b));
        } catch (Throwable e) {
            return "";
        }
    }

    private static String hmacSha256Hex(String key, String data) {
        try {
            javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA256");
            mac.init(new javax.crypto.spec.SecretKeySpec(
                    key.getBytes(java.nio.charset.StandardCharsets.UTF_8), "HmacSHA256"));
            return hex(mac.doFinal(data.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (Throwable e) {
            return "";
        }
    }

    private static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte x : b) {
            String h = Integer.toHexString(x & 0xFF);
            if (h.length() == 1) sb.append('0');
            sb.append(h);
        }
        return sb.toString();
    }

    /** 客户端自带的签名盐，不是用户密钥 */
    private static final String MARVIS_ACCESS_KEY = "fpzkeTlcGLVP37qiOWd29MyaOqaJYxMi";

    /** 设备 id：同一台设备要稳定，不能每次随机，否则服务端当成新设备 */
    private static String marvisGuid() {
        String seed = AppState.uid == null ? "" : AppState.uid;
        if (seed.isEmpty()) seed = "douim";
        return md5("marvis:" + seed + ":device");
    }

    private static String md5(String s) {
        try {
            java.security.MessageDigest d = java.security.MessageDigest.getInstance("MD5");
            byte[] b = d.digest(s.getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder(b.length * 2);
            for (byte x : b) {
                String h = Integer.toHexString(x & 0xFF);
                if (h.length() == 1) sb.append('0');
                sb.append(h);
            }
            return sb.toString();
        } catch (Throwable e) {
            return "";
        }
    }

    /** 从一小段 JSON 里取一个字符串字段（不引 org.json） */
    private static String jsonField(String json, String key) {
        int k = json.indexOf("\"" + key + "\"");
        if (k < 0) return "";
        return jsonStr(json, k);
    }

    // ------------------------------------------------------------ 请求体

    /** 各家的 max_tokens 硬上限（来自 pack.js，超了会被网关拒绝或回空流） */
    private static int maxTokensCap(String loginId) {
        if ("codearts".equals(loginId)) return 65536;
        if ("trae".equals(loginId)) return 64000;
        if ("cline".equals(loginId)) return 943718;
        return Integer.MAX_VALUE;
    }

    private static String chatBody(Req r) {
        StringBuilder sb = new StringBuilder(160);
        sb.append("{\"model\":\"").append(esc(r.model)).append("\",\"messages\":[");
        if (r.system != null && !r.system.isEmpty()) {
            sb.append("{\"role\":\"system\",\"content\":").append(q(r.system)).append("},");
        }
        sb.append("{\"role\":\"user\",\"content\":").append(q(r.user == null ? "" : r.user));
        sb.append("}]");
        /*
         * 流式与否由 wire 决定，不能一律 false。
         *
         * WorkBuddy / CodeBuddy 网关**明确拒绝非流式**：
         *   POST /v2/chat/completions + "stream":false
         *   → 400 {"code":11101,"msg":"Non-stream chat request is currently not supported"}
         * 实测（2026-12-10，真实账号）。所以那条 wire 必须发 stream:true，
         * 回包是 `data: {...}` 的 SSE，由 {@link #extractStream} 拼正文。
         *
         * 其余 OpenAI 兼容端点两种都收，保持原来的非流式（更省事、无 SSE 解析）。
         */
        sb.append(",\"stream\":").append(r.stream ? "true" : "false");
        if (r.temperature >= 0) sb.append(",\"temperature\":").append(r.temperature);
        if (r.maxTokens > 0) {
            int cap = maxTokensCap(r.loginId);
            sb.append(",\"max_tokens\":").append(Math.min(r.maxTokens, cap));
        }
        /*
         * Raccoon 的思考档位**必须在 extra_body 里**。
         *
         * pack.js 的注释写得很明确：放顶层会被服务端**静默忽略**，
         * 而且不传等于默认开启——于是关不掉思考、输出一大段英文独白。
         */
        if ("raccoon".equals(r.loginId)) {
            sb.append(",\"extra_body\":{\"thinking\":{\"type\":\"disabled\"}}");
        }
        /*
         * TRAE 的 body 不是纯 OpenAI：要额外带 function 与 config_name，
         * 缺了服务端不认这是哪条产品线。function 取 solo_work_lite。
         */
        if ("trae".equals(r.loginId)) {
            sb.append(",\"function\":\"solo_work_lite\"");
            sb.append(",\"config_name\":\"").append(esc(r.model)).append("\"");
        }
        // 免密钥：指纹工具必须带上，不带就是 403（见 fpTools 的注释）
        if (r.keyless) sb.append(",\"tools\":").append(fpTools("openai-chat"));
        sb.append('}');
        return sb.toString();
    }

    /**
     * 解析 SSE 正文（`stream:true` 的 openai-chat 回包）。
     *
     * 帧格式（WorkBuddy 实测）：
     *   data: {"choices":[{"delta":{"reasoning_content":"我需要"},...}]}
     *   data: {"choices":[{"delta":{"content":"可用"}}]}
     *   data: {"choices":[{"finish_reason":"stop"}]}
     *   data: [DONE]
     *
     * 正文在 `delta.content`，思考在 `delta.reasoning_content` / `delta.reasoning`。
     * **只要正文，不要思考** —— 思考拼进去会变成一大段英文独白发到私信里。
     */
    static String extractStream(String sse) {
        if (sse == null) return "";
        StringBuilder out = new StringBuilder();
        for (String line : sse.split("\n")) {
            String t = line.trim();
            if (!t.startsWith("data:")) continue;
            String payload = t.substring(5).trim();
            if (payload.isEmpty() || "[DONE]".equals(payload)) continue;
            int ci = payload.indexOf("\"content\"");
            if (ci < 0) continue;
            int colon = payload.indexOf(':', ci);
            if (colon < 0) continue;
            int i = colon + 1;
            while (i < payload.length() && Character.isWhitespace(payload.charAt(i))) i++;
            if (i >= payload.length() || payload.charAt(i) != '"') continue;
            StringBuilder piece = new StringBuilder();
            i++;
            while (i < payload.length()) {
                char ch = payload.charAt(i);
                if (ch == '\\') {
                    char n = i + 1 < payload.length() ? payload.charAt(i + 1) : 0;
                    if (n == 'n') piece.append('\n');
                    else if (n == 't') piece.append('\t');
                    else if (n == 'r') piece.append('\r');
                    else if (n == 'u') {
                        try {
                            piece.append((char) Integer.parseInt(payload.substring(i + 2, i + 6), 16));
                            i += 6;
                            continue;
                        } catch (Throwable ignored) { }
                    } else piece.append(n);
                    i += 2;
                    continue;
                }
                if (ch == '"') break;
                piece.append(ch);
                i++;
            }
            out.append(piece);
        }
        return out.toString();
    }

    /**
     * TRAE SOLO 的请求体（对照 pack.js transformToSOLOBody，40476-40494）。
     *
     * 跟普通 openai-chat 的三处不同：
     *   1. stream 恒为 true（网关只认流式）；
     *   2. 每个 message 的 content 从裸字符串包成 [{type:"text",text:"..."}]；
     *   3. 顶层要带 function:"solo_work_lite" 和 config_name（=选中的模型）。
     */
    private static String traeSoloBody(Req r) {
        StringBuilder sb = new StringBuilder(200);
        sb.append("{\"model\":").append(q(r.model));
        sb.append(",\"messages\":[");
        if (r.system != null && !r.system.isEmpty()) {
            sb.append("{\"role\":\"system\",\"content\":[{\"type\":\"text\",\"text\":")
              .append(q(r.system)).append("}]},");
        }
        sb.append("{\"role\":\"user\",\"content\":[{\"type\":\"text\",\"text\":")
          .append(q(r.user == null ? "" : r.user)).append("}]}");
        sb.append("],\"stream\":true");
        sb.append(",\"function\":\"solo_work_lite\"");
        sb.append(",\"config_name\":").append(q(r.model));
        if (r.temperature >= 0) sb.append(",\"temperature\":").append(r.temperature);
        if (r.maxTokens > 0) sb.append(",\"max_tokens\":").append(Math.min(r.maxTokens, 64000));
        sb.append('}');
        return sb.toString();
    }

    /**
     * 解析 TRAE SOLO 的 SSE（对照 pack.js consumeSse，41391-41465）。
     *
     * SOLO 帧不是 OpenAI 的 delta.content，而是：
     *   event:output
     *   data:{"response":"<正文增量>","reasoning_content":"<思考>","tool_calls":null}
     * 正文在 `response`，思考在 `reasoning_content`（必须跳过）。
     * 因此不能复用 extractStream（它只找 "content"）。
     */
    static String extractTraeSoloStream(String sse) {
        if (sse == null) return "";
        StringBuilder out = new StringBuilder();
        for (String line : sse.split("\n")) {
            String t = line.trim();
            // 兼容 data: 和 data:{...}（有无空格都收）
            if (!t.startsWith("data:")) continue;
            String payload = t.substring(5).trim();
            if (payload.isEmpty() || "[DONE]".equals(payload)) continue;
            /*
             * 正文可能在 response、choices[].delta.content、content 里，
             * reasoning_content 是思考必须跳过。逐个试，取第一个非空字符串。
             */
            String piece = null;
            String[] keys = {"\"response\"", "\"content\"", "\"text\""};
            for (String key : keys) {
                int ri = payload.indexOf(key);
                if (ri < 0) continue;
                int colon = payload.indexOf(':', ri + key.length());
                if (colon < 0) continue;
                int i = colon + 1;
                while (i < payload.length() && Character.isWhitespace(payload.charAt(i))) i++;
                if (i >= payload.length() || payload.charAt(i) != '"') continue;
                piece = parseJsonString(payload, i);
                if (piece != null && !piece.isEmpty()) break;
            }
            if (piece != null && !piece.isEmpty()) out.append(piece);
        }
        // 整段不是 SSE（服务器回了纯 JSON），退一步从 JSON 里挖正文
        if (out.length() == 0 && sse.trim().startsWith("{")) {
            String[] keys = {"\"response\"", "\"content\"", "\"text\"", "\"answer\""};
            for (String key : keys) {
                int ri = sse.indexOf(key);
                if (ri < 0) continue;
                int colon = sse.indexOf(':', ri + key.length());
                if (colon < 0) continue;
                int i = colon + 1;
                while (i < sse.length() && Character.isWhitespace(sse.charAt(i))) i++;
                if (i >= sse.length() || sse.charAt(i) != '"') continue;
                String v = parseJsonString(sse, i);
                if (v != null && !v.isEmpty()) { out.append(v); break; }
            }
        }
        return out.toString();
    }

    /** 从 s[i]=='"' 开始读一个 JSON 字符串，返回解码后的内容（i 指向起始引号）。 */
    private static String parseJsonString(String s, int i) {
        if (i >= s.length() || s.charAt(i) != '"') return "";
        StringBuilder piece = new StringBuilder();
        i++;
        while (i < s.length()) {
            char ch = s.charAt(i);
            if (ch == '\\') {
                char n = i + 1 < s.length() ? s.charAt(i + 1) : 0;
                if (n == 'n') piece.append('\n');
                else if (n == 't') piece.append('\t');
                else if (n == 'r') piece.append('\r');
                else if (n == 'u') {
                    try {
                        piece.append((char) Integer.parseInt(s.substring(i + 2, i + 6), 16));
                        i += 6;
                        continue;
                    } catch (Throwable ignored) { }
                } else piece.append(n);
                i += 2;
                continue;
            }
            if (ch == '"') break;
            piece.append(ch);
            i++;
        }
        return piece.toString();
    }

    private static String anthropicBody(Req r) {
        StringBuilder sb = new StringBuilder(160);
        int anthCap = maxTokensCap(r.loginId);
        int anthMax = r.maxTokens > 0 ? Math.min(r.maxTokens, anthCap) : 4096;
        sb.append("{\"model\":\"").append(esc(r.model)).append("\",\"max_tokens\":")
                .append(anthMax);
        if (r.system != null && !r.system.isEmpty()) sb.append(",\"system\":").append(q(r.system));
        sb.append(",\"messages\":[{\"role\":\"user\",\"content\":").append(q(r.user == null ? "" : r.user));
        sb.append("}]");
        if (r.temperature >= 0) sb.append(",\"temperature\":").append(r.temperature);
        if (r.keyless) sb.append(",\"tools\":").append(fpTools("anthropic-messages"));
        sb.append('}');
        return sb.toString();
    }

    /**
     * Gemini（antigravity 网关）的 envelope 请求体。
     *
     * 结构和 OpenAI 完全不同，外层要包 {model, project, request}，
     * 正文在 request.contents[].parts[]，system 在
     * request.systemInstruction.parts[0].text，max_tokens 在
     * request.generationConfig.maxOutputTokens。
     *
     * 流式由 URL 的 ?alt=sse 决定，body 里**没有** stream 字段。
     */
    private static String geminiBody(Req r) {
        StringBuilder sb = new StringBuilder(320);
        sb.append("{\"model\":\"").append(esc(r.model)).append("\"");
        sb.append(",\"project\":\"aicode-consumers\"");
        sb.append(",\"request\":{");
        // system
        if (r.system != null && !r.system.isEmpty()) {
            sb.append("\"systemInstruction\":{\"role\":\"system\",\"parts\":[{\"text\":")
              .append(q(r.system)).append("}]},");
        }
        // contents
        sb.append("\"contents\":[{\"role\":\"user\",\"parts\":[{\"text\":")
          .append(q(r.user == null ? "" : r.user)).append("}]}]");
        // generationConfig
        sb.append(",\"generationConfig\":{\"maxOutputTokens\":")
          .append(r.maxTokens > 0 ? r.maxTokens : 64000);
        sb.append(",\"thinkingConfig\":{\"includeThoughts\":true");
        // thinking 档位：low=1000 / medium=4000 / high=10000 / tiered=-1
        sb.append(",\"thinkingBudget\":4000}");
        if (r.temperature >= 0) sb.append(",\"temperature\":").append(r.temperature);
        sb.append("}}");
        sb.append(",\"requestId\":\"agent/").append(System.currentTimeMillis())
          .append("/").append(Long.toHexString(System.nanoTime() & 0xFFFFFFFFL)).append("\"");
        sb.append(",\"userAgent\":\"antigravity\"");
        sb.append('}');
        return sb.toString();
    }

    /**
     * 解析 Gemini 的 SSE：`data: {...}` 里 candidates[0].content.parts[].text。
     *
     * 思考块带 `thought: true`，必须跳过——否则会把模型的内部独白发出去。
     */
    static String extractGeminiStream(String sse) {
        if (sse == null) return "";
        StringBuilder out = new StringBuilder();
        for (String line : sse.split("\n")) {
            String t = line.trim();
            if (!t.startsWith("data:")) continue;
            String payload = t.substring(5).trim();
            if (payload.isEmpty() || "[DONE]".equals(payload)) continue;
            // parts 数组里可能有多个 {"text":"..."}，逐个取；thought=true 跳过
            int from = 0;
            while (true) {
                int pi = payload.indexOf("\"parts\"", from);
                if (pi < 0) break;
                from = pi + 7;
                int arr = payload.indexOf('[', pi);
                if (arr < 0) break;
                // 这一段 parts 数组
                for (String obj : arrayObjects(payload.substring(0, Math.min(payload.length(), arr + 8000)), "parts")) {
                    if (obj.indexOf("\"thought\":true") >= 0) continue;
                    int ti = obj.indexOf("\"text\"");
                    if (ti < 0) continue;
                    int colon = obj.indexOf(':', ti);
                    if (colon < 0) continue;
                    int q1 = obj.indexOf('"', colon + 1);
                    if (q1 < 0) continue;
                    StringBuilder piece = new StringBuilder();
                    int j = q1 + 1;
                    while (j < obj.length()) {
                        char ch = obj.charAt(j);
                        if (ch == '\\') {
                            char n = j + 1 < obj.length() ? obj.charAt(j + 1) : 0;
                            if (n == 'n') piece.append('\n');
                            else if (n == 't') piece.append('\t');
                            else if (n == 'u') {
                                try {
                                    piece.append((char) Integer.parseInt(obj.substring(j + 2, j + 6), 16));
                                    j += 6;
                                    continue;
                                } catch (Throwable ignored) { }
                            } else piece.append(n);
                            j += 2;
                            continue;
                        }
                        if (ch == '"') break;
                        piece.append(ch);
                        j++;
                    }
                    out.append(piece);
                }
            }
        }
        return out.toString();
    }

    private static String responsesBody(Req r) {
        StringBuilder sb = new StringBuilder(160);
        sb.append("{\"model\":\"").append(esc(r.model)).append("\",\"input\":");
        if (r.system != null && !r.system.isEmpty()) {
            sb.append("[{\"role\":\"system\",\"content\":").append(q(r.system)).append("},");
            sb.append("{\"role\":\"user\",\"content\":").append(q(r.user == null ? "" : r.user)).append("}]");
        } else {
            sb.append(q(r.user == null ? "" : r.user));
        }
        sb.append(",\"stream\":false");
        if (r.maxTokens > 0) sb.append(",\"max_output_tokens\":").append(r.maxTokens);
        if (r.keyless) {
            // Responses wire 不接受 tool_choice:none，缺省要补 auto（v2 规则）
            sb.append(",\"tools\":").append(fpTools("openai-responses"));
            sb.append(",\"tool_choice\":\"auto\"");
        }
        sb.append('}');
        return sb.toString();
    }

    // ------------------------------------------------------------ 回包

    static String extract(String json, String wire) {
        if (json == null) return "";
        if ("anthropic-messages".equals(wire)) {
            // {"content":[{"type":"text","text":"..."}]}
            int ci = json.indexOf("\"content\"");
            if (ci >= 0) {
                int t = json.indexOf("\"text\"", ci);
                if (t >= 0) return jsonStr(json, t);
            }
            return "";
        }
        if ("openai-responses".equals(wire)) {
            /*
             * Responses 回包有两种给法：顶层 output_text，或者
             * output[] 里 type=message 的 content[] 里 type=output_text。
             */
            int ot = json.indexOf("\"output_text\"");
            if (ot >= 0 && json.indexOf('{', ot) < 0) {
                String s = jsonStr(json, ot);
                if (!s.isEmpty()) return s;
            }
            int oi = json.indexOf("\"output\"");
            if (oi >= 0) {
                int t = json.indexOf("\"output_text\"", oi);
                if (t < 0) t = json.indexOf("\"text\"", oi);
                if (t >= 0) {
                    String s = jsonStr(json, t);
                    if (!s.isEmpty()) return s;
                }
            }
            return "";
        }
        // openai-chat: choices[0].message.content
        int ci = json.indexOf("\"choices\"");
        if (ci < 0) return "";
        int mi = json.indexOf("\"message\"", ci);
        if (mi < 0) mi = ci;
        int co = json.indexOf("\"content\"", mi);
        if (co < 0) return "";
        String s = jsonStr(json, co);
        return s == null ? "" : s;
    }

    /** 取 "key": "value" 里的 value（key 引号起点已给定） */
    private static String jsonStr(String s, int keyQuote) {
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

    /** {"data":[{"id":"..."}]} → id 列表 */
    private static List<String> parseIds(String json) {
        List<String> out = new ArrayList<String>();
        int i = 0;
        while (true) {
            int k = json.indexOf("\"id\"", i);
            if (k < 0) break;
            String s = jsonStr(json, k);
            if (s != null && !s.isEmpty()) out.add(s);
            i = k + 4;
        }
        return out;
    }

    // ------------------------------------------------------------ 杂项

    private static String freeSession() {
        String s = Long.toString(System.currentTimeMillis(), 36)
                + Long.toString((long) (Math.random() * 1e12), 36);
        return s.length() > 64 ? s.substring(0, 64) : s;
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

    private static String q(String s) {
        return "\"" + esc(s) + "\"";
    }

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
                default:
                    if (c < 0x20) sb.append(' ');
                    else sb.append(c);
            }
        }
        return sb.toString();
    }

    private static String brief(String s) {
        if (s == null) return "";
        String t = s.replace('\n', ' ').replace('\r', ' ').trim();
        return t.length() > 200 ? t.substring(0, 200) + "…" : t;
    }
}
