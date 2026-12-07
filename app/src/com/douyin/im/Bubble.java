package com.douyin.im;

/**
 * 聊天气泡（README-bubble.md / README-others-bubble.md）。
 *
 * 网页端发消息时，如果我自己佩戴了气泡装扮，会往消息 ext 里塞一个键：
 *
 * <pre>
 *   "a:chat_bubble" = "{\"bubble_id\":\"7517495429685069350\",\"bubble_source\":\"0\"}"
 * </pre>
 *
 * 注意值是**字符串套 JSON** —— 外层是 map&lt;string,string&gt; 的 value，
 * 不是 protobuf 子消息。写成子消息服务端只当未知字段丢掉，对面看到的还是默认气泡。
 *
 * 三个来源字段在 profile/self 的 user 里：
 *   im_bubble_id      佩戴中的气泡 id，"0" 或空 = 没佩戴
 *   im_bubble_source  渠道，0=活动 1=直播/其他
 *   im_bubble_exp     过期时间，秒或毫秒都出现过，&lt; 1e11 当秒（见 normExp）
 *
 * 只有 11 种消息类型会画气泡：TEXT / VOICE / IM_ENCRYPT_VOICE / ENCRYPT_VOICE /
 * TEXT_ONCE_VIEW / STORY_PICTURE_ONCE_VIEW / STORY_VIDEO_ONCE_VIEW / REF_MSG /
 * SHARE_COMMENT / SHARE_CHAPTER / COMMENT_PAGE_SHARE。图片、视频、表情、红包、
 * 卡片都不画 —— 所以这里不用判断，注入了也只对文字生效。
 *
 * 另外：「默认气泡」不是某个 id，而是 **ext 里根本没有 a:chat_bubble 这个键**。
 * 客户端 getBubbleId() 读到 undefined 就走普通 CSS 蓝色圆角；读到 "-1" 也降级。
 * 所以想「强制不带气泡」最干净的做法就是不写这个 key，而不是写 0。
 */
public final class Bubble {

    private Bubble() { }

    /** 气泡 ext 的 key（原样抄网页端） */
    public static final String EXT_KEY = "a:chat_bubble";

    /**
     * 当前该发的气泡 ext 值；不该发返回 null。
     *
     * 判断顺序：蓝字模式 → 佩戴中的 id → 是否为空/0/-1 → 是否过期。
     *
     * 蓝字模式（用户 m07035-4/5）：蓝字卡是靠 richTextInfos 改字色的，
     * 气泡是靠 ext 画的边框 —— 两套同时挂时客户端只画其中一个，看起来像气泡丢了。
     * 所以蓝字开着就不注入气泡（用户的原话就是「把气泡 id 变成 0」）。
     */
    public static String current() {
        // m02622：蓝字卡和气泡同时挂，客户端只画一个。所以只要任一蓝字开着
        // 就不注入气泡 —— 「我发的」看 blueSelf，「AI 发的」看 blueReply。
        // 这里只影响气泡装饰，不碰字色本身，不算两个开关串味。
        if (AppState.blueSelf() || AppState.blueReply()) return null;
        /*
         * 用户手填的气泡 id 优先（m07035-7）。
         *
         * 填了就用填的 —— 不校验归属，服务端也不校验：客户端拿 id 去
         * detail_list 拉九宫格图，拉不到就退默认气泡，消息本身照样发得出去。
         * 填 0 / -1 是「明确不要气泡」，直接不发。
         */
        String custom = AppState.customBubble();
        if (custom != null && !custom.isEmpty()) {
            if ("0".equals(custom) || "-1".equals(custom)) return null;
            return "{\"bubble_id\":\"" + custom + "\",\"bubble_source\":\"0\"}";
        }
        String id = AppState.bubbleId == null ? "" : AppState.bubbleId.trim();
        if (id.isEmpty() || "0".equals(id) || "-1".equals(id)) return null;
        long exp = normExp(AppState.bubbleExp);
        if (exp > 0 && exp < System.currentTimeMillis()) {
            // 过期了就清掉，别每条消息都白算一次
            AppState.bubbleId = "";
            AppState.bubbleSource = "";
            AppState.bubbleExp = 0L;
            AppState.save("bubbleId", "");
            AppState.save("bubbleSource", "");
            AppState.sp().edit().putLong("bubbleExp", 0L).apply();
            return null;
        }
        String src = AppState.bubbleSource == null || AppState.bubbleSource.isEmpty()
                ? "0" : AppState.bubbleSource.trim();
        return "{\"bubble_id\":\"" + id + "\",\"bubble_source\":\"" + src + "\"}";
    }

    /** 当前在用的气泡 id（给设置页显示用，没佩戴返回空串） */
    public static String currentId() {
        if (AppState.blueSelf() || AppState.blueReply()) return "";
        String custom = AppState.customBubble();
        if (custom != null && !custom.isEmpty()) {
            return ("0".equals(custom) || "-1".equals(custom)) ? "" : custom;
        }
        String id = AppState.bubbleId == null ? "" : AppState.bubbleId.trim();
        if ("0".equals(id) || "-1".equals(id)) return "";
        return id;
    }

    /**
     * im_bubble_exp 有两种量级：秒（如 1796379280）和毫秒（如 1796379280000）。
     * 一律归一到毫秒。< 1e11 当秒（1e11 秒 ≈ 公元 5138 年，不可能是秒）。
     */
    public static long normExp(long e) {
        if (e <= 0) return 0L;
        return e < 100000000000L ? e * 1000L : e;
    }

    /** 把 profile/self 里读到的三个值写进 AppState（空 id 会顺手清空） */
    public static void remember(String id, String source, long exp) {
        String v = id == null ? "" : id.trim();
        if (v.isEmpty() || "0".equals(v) || "-1".equals(v)) {
            AppState.bubbleId = "";
            AppState.bubbleSource = "";
            AppState.bubbleExp = 0L;
            AppState.save("bubbleId", "");
            AppState.save("bubbleSource", "");
            AppState.sp().edit().putLong("bubbleExp", 0L).apply();
            return;
        }
        AppState.bubbleId = v;
        AppState.bubbleSource = source == null ? "" : source.trim();
        AppState.bubbleExp = exp;
        AppState.save("bubbleId", v);
        AppState.save("bubbleSource", AppState.bubbleSource);
        AppState.sp().edit().putLong("bubbleExp", exp).apply();
    }

    /** 设置页显示用：「麦田黄」那种名字 web 侧拿不到，只能显示 id 尾号 */
    public static String describe() {
        if (AppState.blueSelf()) return "我的蓝字开着，气泡先不用";
        if (AppState.blueReply()) return "AI 蓝字回复开着，气泡先不用";
        String custom = AppState.customBubble();
        if (custom != null && !custom.isEmpty()) {
            if ("0".equals(custom) || "-1".equals(custom)) return "自定义 id 是 " + custom + "，不发气泡";
            String t0 = custom.length() > 6 ? "…" + custom.substring(custom.length() - 6) : custom;
            return "自定义 " + t0 + "（自己佩戴的是 "
                    + (AppState.bubbleId == null || AppState.bubbleId.isEmpty() ? "无" : "…"
                    + (AppState.bubbleId.length() > 6
                    ? AppState.bubbleId.substring(AppState.bubbleId.length() - 6) : AppState.bubbleId))
                    + "）";
        }
        String id = currentId();
        if (id.isEmpty()) return "没佩戴气泡";
        long exp = normExp(AppState.bubbleExp);
        String tail = id.length() > 6 ? "…" + id.substring(id.length() - 6) : id;
        if (exp <= 0) return "佩戴中 " + tail;
        return "佩戴中 " + tail + "（到期 " + MainActivity.fmtDay(exp / 1000L) + "）";
    }

    /**
     * 兜底：直接从消息的原始 content 字符串里找 {@code a:chat_bubble}。
     *
     * 正常情况气泡在 ext map 里（{@link #peerBubbleOf}）。但服务端有几种下发方式
     * 会把 ext 整段塞进 ext_data 那段 JSON 字符串，这时候 field 9 是空的，
     * 只有 content 里还看得见这个键 —— 用户 m07182 报「不管有没有气泡都看不到」
     * 就是这个：他那些消息走的是 ext_data 这条路。
     */
    public static String peerBubbleOfContent(String content) {
        if (content == null || content.isEmpty()) return "";
        int p = content.indexOf(EXT_KEY);
        if (p < 0) return "";
        int q = content.indexOf("\"bubble_id\"", p);
        if (q < 0) return "";
        int c = content.indexOf(':', q);
        if (c < 0) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = c + 1; i < content.length(); i++) {
            char ch = content.charAt(i);
            if (ch == '"') continue;
            if (ch >= '0' && ch <= '9') sb.append(ch);
            else if (sb.length() > 0) break;
        }
        String id = sb.toString();
        if (id.isEmpty() || "0".equals(id) || "-1".equals(id) || "1".equals(id)) return "";
        return id;
    }

    /**
     * 从一条消息的 ext（map<string,string> 的原始 protobuf 列表）里抠出对方的气泡 id。
     *
     * README-others-bubble 的结论：别人的气泡就明明白白写在消息里，
     * ext["a:chat_bubble"] 的值是字符串套 JSON。所以只要看得到这个会话，就能看到他用的气泡。
     *
     * 返回空串表示「没有气泡」（默认 CSS 气泡），"-1" 是显式降级，也当没有。
     */
    public static String peerBubbleOf(java.util.List<Pb.F> extList) {
        if (extList == null) return "";
        for (Pb.F f : extList) {
            if (f.field != 5 && f.field != 9) continue;   // 兼容两种 ext 号
            String k = f.asMapKey();
            if (!EXT_KEY.equals(k)) continue;
            String v = f.asMapValue();
            if (v == null || v.isEmpty()) continue;
            int i = v.indexOf("\"bubble_id\"");
            if (i < 0) continue;
            int c = v.indexOf(':', i);
            if (c < 0) continue;
            StringBuilder sb = new StringBuilder();
            for (int p = c + 1; p < v.length(); p++) {
                char ch = v.charAt(p);
                if (ch == '"') continue;
                if (ch >= '0' && ch <= '9') sb.append(ch);
                else if (sb.length() > 0) break;
            }
            String id = sb.toString();
            if (id.isEmpty() || "0".equals(id) || "-1".equals(id) || "1".equals(id)) return "";
            return id;
        }
        return "";
    }
}
