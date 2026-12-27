package com.douyin.im;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 抖音 Web IM 直连通道（imapi.douyin.com，protobuf over HTTP）
 * 协议字段全部来自 PC 端 lf-douyin-pc-web 前端 im sdk 逆向。
 */
public final class ImClient {

    private static final String UA_DESKTOP =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
            + "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36";

    /**
     * aweme.snssdk.com 上的 /aweme/v1/commit/user/ 和 /aweme/v1/upload/image/
     * 是 Android 客户端的接口。用桌面 Chrome UA 去打会直接 403 ——
     * 这就是「上传拿到 uri 了、改头像却 403」的原因。必须用 App 的 UA。
     */
    private static final String UA_ANDROID =
            "com.ss.android.ugc.aweme/300904 (Linux; U; Android 14; zh_CN; "
            + "Pixel 7; Build/UQ1A.240105.004; Cronet/TTNetVersion:1c8c5c4b 2024-01-01)";

    /** Img 下载头像时复用同一个 UA，别在外面再抄一份字符串。 */
    static String uaDesktop() { return UA_DESKTOP; }

    public static final String API_URL = "https://imapi.douyin.com";
    /** 头像 / 在线状态 / 未读的 IM 命令号（README6 实测值）。 */
    /*
     * cmd 编号的铁证：抖音前端 JS 里的 i={...} 表直接列出了 cmd → path，
     *   ...
     *   2006: "v1/conversation/list",
     *   2015: "v1/profile/get_info",     ← 头像/昵称接口是 2015，不是 607
     *   ...
     * 又和 smali 对上了：ResponseBody.profile_get_info 的 encodeWithTag 是
     * `const/16 v1, 0x7df`（0x7df = 2015）。以前这里写 607，服务端根本不认
     * 这个 field，返回体里啥都没有 —— 表现就是「有些头像获取不到」。
     */
    public static final int CMD_GET_PROFILE_INFO = 2015;
    public static final int CMD_GET_CORE_INFO = 901;
    public static final int CMD_UNREAD_COUNT = 2030;
    public static final int CMD_FRIEND_ONLINE = 20034;
    public static final int CMD_SEND_MESSAGE = 100;
    /**
     * 增量同步。path 是 v3/message/get_user_message，**cmd 号是 12048**，不是 200。
     * 200 是 v1/message/get_by_user（首屏全量、按游标翻历史），两者语义不同。
     * 2026-11-21 实测：同一个 path 上发 200 只回 50 字节空壳，发 12048 才有数据。
     */
    public static final int CMD_GET_USER_MESSAGE = 12048;
    public static final int CMD_GET_CONV_LIST = 2006;
    public static final int CMD_GET_TICKET = 2005;
    public static final int CMD_CREATE_CONV = 609;
    public static final int CMD_GET_CONV_INFO = 608;

    private static final AtomicLong SEQ = new AtomicLong(System.currentTimeMillis() % 100000);

    public final String token;
    public final String deviceId;
    /** douyin.com 的 cookie，取昵称用 */
    public String cookie = "";
    /** 自己的昵称（用户名片里显示），外部按需填 */
    public String selfName = "";
    /** 进程内缓存自己的昵称：AutoReply 新建的 ImClient 也能拿到 */
    public static String selfNameCache = "";
    public static String selfSecUidCache = "";
    /** 自己的 sec_uid，从会话参与者里顺手抓到（用户名片 / 昵称都靠它） */
    public String selfSecUid = "";

    public ImClient(String token, String deviceId) {
        this.token = token == null ? "" : token;
        this.deviceId = deviceId == null ? "" : deviceId;
    }

    public ImClient(String token, String deviceId, String cookie) {
        this(token, deviceId);
        this.cookie = cookie == null ? "" : cookie;
    }

    // ---------------------------------------------------------------- envelope

    /** 当前使用的 inbox_type（可切换，默认 1） */
    public int inboxType = 1;

    private byte[] buildRequest(int cmd, Pb.W body) {
        return buildRequest(cmd, body, inboxType);
    }

    private byte[] buildRequest(int cmd, Pb.W body, int inbox) {
        Pb.W w = new Pb.W();
        w.vintForce(1, cmd);
        w.vintForce(2, SEQ.incrementAndGet());
        w.str(3, "1.0.0");
        w.str(4, token);
        w.vintForce(5, 3);          // Refer.PC
        w.vintForce(6, inbox);      // inbox_type
        w.str(7, "douyin_pc");
        if (body != null) w.sub(8, body);
        w.str(9, deviceId);
        w.str(10, "channel_pc_web");
        w.str(11, "douyin_pc");
        w.str(12, "web");
        w.str(13, "Windows 10");
        w.str(14, "1.0.0");
        w.vintForce(18, 1);         // AuthType.SESSION_AUTH
        w.str(21, "douyin_web");
        w.str(22, "web_sdk");
        return w.toByteArray();
    }

    public static final class Resp {
        public int cmd;
        public int statusCode;
        public String errorDesc = "";
        public String logId = "";
        public byte[] body;
        public byte[] rawBody;
        public String raw = "";
        public boolean ok() { return statusCode == 0; }
    }

    /** imapi.douyin.com 的真实节点 IP。系统 DNS 抽风时直接连这些 IP，靠 SNI 过证书校验。 */
    /* ---------- 流量统计（用户抱怨「一天好几 G」时用来定位到底是哪条通道在烧） ---------- */
    public static final java.util.concurrent.atomic.AtomicLong NET_IN = new java.util.concurrent.atomic.AtomicLong();
    public static final java.util.concurrent.atomic.AtomicLong NET_OUT = new java.util.concurrent.atomic.AtomicLong();
    public static final java.util.concurrent.atomic.AtomicLong NET_REQ = new java.util.concurrent.atomic.AtomicLong();
    public static final java.util.concurrent.ConcurrentHashMap<String, long[]> NET_BY_PATH =
            new java.util.concurrent.ConcurrentHashMap<String, long[]>();

    /*
     * 全局请求闸门。
     *
     * 2026-11-20 用户被风控了（发消息失败）。回头看日志：聊天页 ticker 1.2 秒一轮、
     * AutoReply 快档 80ms 一轮、扫会话 6 线程并发，瞬时能堆出十几个
     * get_by_conversation 挤在同一秒里 —— 这不是「流量大」，是机器节奏太像脚本：
     * 真人不会一秒发十几次请求到同一个接口。
     *
     * 这里在**唯一的出口** post() 上加一道最小间隔：不管上层怎么排，
     * 同一台手机对外打 imapi 的请求间隔至少 REQ_GAP_MS，天然不会形成爆发。
     * 代价是轮询最坏慢几百毫秒，人眼看不出来。
     */
    private static final Object REQ_LOCK = new Object();
    private static long LAST_REQ_AT = 0L;
    /**
     * 两次请求之间的**基准**间隔。
     *
     * 用户 m05903-2 要求改成 50ms（原来是 800ms）。50ms 已经是「同一个出口
     * 每秒最多 20 个请求」的量级，靠它单独挡风控并不现实 —— 真正挡风控的是
     * 上面那套节律：省请求开着的时候，50ms 会再乘 Heat.rateNow()
     * （热闹时段 0.45 倍、冷清时段 2.2 倍），加上 AutoReply 每会话的
     * MIN_GAP_* / backoffFor 分档，实际对外密度远低于 20/秒。
     */
    public static volatile long REQ_GAP_MS = 400L;

    private static void paceRequest() {
        if (!AppState.slowPoll()) {
            // 省请求关掉 = 用户明确要「秒回 + 更快抓撤回」，
            // 这时候连闸门都不加，让上层自己决定节奏。
            synchronized (REQ_LOCK) { LAST_REQ_AT = System.currentTimeMillis(); }
            return;
        }
        /*
         * 省请求开着：基准 400ms 再按「现在这个时段群里热不热闹」缩放。
         * 只许变慢 —— 热闹时段最多回到 400ms，冷清时段才拉长。
         *
         * 原来是 50ms 基准再乘 rate，等于**每秒二十个请求**，比关限速还凶；
         * 用户 m08031 就是看着这个报的「开了智能限速反而更快」。
         */
        long gap = (long) (REQ_GAP_MS * Heat.rateNow());
        if (gap < REQ_GAP_MS) gap = REQ_GAP_MS;
        if (gap < 10L) gap = 10L;
        if (gap <= 0) return;
        synchronized (REQ_LOCK) {
            long now = System.currentTimeMillis();
            long wait = LAST_REQ_AT + gap - now;
            if (wait > 0 && wait < 5000L) {
                try { Thread.sleep(wait); } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                }
            }
            LAST_REQ_AT = System.currentTimeMillis();
        }
    }

    public static void countNet(String path, int in, int out) {
        NET_IN.addAndGet(in);
        NET_OUT.addAndGet(out);
        NET_REQ.incrementAndGet();
        String k = path == null ? "?" : path;
        long[] v = NET_BY_PATH.get(k);
        if (v == null) { v = new long[3]; long[] old = NET_BY_PATH.putIfAbsent(k, v); if (old != null) v = old; }
        synchronized (v) { v[0] += 1; v[1] += in; v[2] += out; }
        logNet(path, in, out, 0);
    }

    /**
     * 每个接口一行实时日志（用户 m07410「日志页根本没有关于网络的日志」）。
     *
     * 原来只有 netDelta() 在每 100 轮打一次「↓4.6M ↑132.7K」，
     * 那种累计数字看不出是哪条通道在动，而且 100 轮才一行，日志页自然一片安静。
     * 现在每次请求都留一行 NET:，LogCat 把它归到「扫描」那类，可以单独开关。
     */
    public static volatile boolean NET_LOG = true;
    private static long NET_LOG_AT = 0L;
    /** 同一毫秒内打太多行没意义，200ms 一条封顶 */
    private static final long NET_LOG_GAP = 200L;

    private static void logNet(String path, int in, int out, int status) {
        if (!NET_LOG) return;
        long now = System.currentTimeMillis();
        if (now - NET_LOG_AT < NET_LOG_GAP) return;
        NET_LOG_AT = now;
        String p2 = path == null ? "?" : path;
        if (p2.startsWith("v1/") || p2.startsWith("v2/") || p2.startsWith("v3/")) p2 = p2.substring(3);
        LogStore.add("NET: " + p2 + " ↓" + fmtBytes(in) + " ↑" + fmtBytes(out)
                + (status == 0 ? "" : " status=" + status));
    }

    /** 只要一行：↓4.6M ↑132.7K（时间戳由 LogStore 统一加） */
    public static String netSummary() {
        long in = NET_IN.get(), out = NET_OUT.get();
        return "↓" + fmtBytes(in) + " ↑" + fmtBytes(out);
    }

    private static long NET_LAST_IN = 0L;
    private static long NET_LAST_OUT = 0L;

    /**
     * 这一段时间的增量：↓12.3K ↑1.1K（累计 ↓8.9M ↑818.4K）
     *
     * 以前只打累计值，用户看到「↓2.3M → 2.4M → 2.5M」会以为流量一直在涨，
     * 其实那只是从开机到现在的总数。真正该看的是每段之间的差。
     */
    public static String netDelta() {
        long in = NET_IN.get(), out = NET_OUT.get();
        long di = in - NET_LAST_IN, dOut = out - NET_LAST_OUT;
        NET_LAST_IN = in;
        NET_LAST_OUT = out;
        return "↓" + fmtBytes(di) + " ↑" + fmtBytes(dOut);
    }

    /** 明细（按接口排行），只在「输出」页手动点开时用 */
    public static String netDetail() {
        long n = NET_REQ.get();
        StringBuilder sb = new StringBuilder();
        sb.append("累计 ").append(n).append(" 次请求");
        java.util.List<java.util.Map.Entry<String, long[]>> es = new java.util.ArrayList<>(NET_BY_PATH.entrySet());
        java.util.Collections.sort(es, new java.util.Comparator<java.util.Map.Entry<String, long[]>>() {
            public int compare(java.util.Map.Entry<String, long[]> a, java.util.Map.Entry<String, long[]> b) {
                long x = a.getValue()[1] + a.getValue()[2], y = b.getValue()[1] + b.getValue()[2];
                return y > x ? 1 : (y == x ? 0 : -1);
            }
        });
        int k = 0;
        for (java.util.Map.Entry<String, long[]> e : es) {
            if (k++ >= 8) break;
            long[] v = e.getValue();
            sb.append("\n").append(e.getKey()).append(" ×").append(v[0])
              .append(" ↓").append(fmtBytes(v[1])).append(" ↑").append(fmtBytes(v[2]));
        }
        return sb.toString();
    }

    // ---------------------------------------------------------- uid → 昵称

    /**
     * 数字 uid → 昵称。走网页端公开的 profile 接口，不需要登录。
     * 失败返回空串（调用方自己兜底成「uid 123」）。
     */
    public static String uidToName(String uid) {
        if (uid == null || uid.isEmpty() || "0".equals(uid)) return "";
        try {
            String q = "https://www.douyin.com/aweme/v1/web/user/profile/other/?device_platform=webapp"
                    + "&aid=6383&channel=channel_pc_web&publish_video_strategy_type=2"
                    + "&source=channel_pc_web&sec_user_id=&user_id=" + java.net.URLEncoder.encode(uid, "UTF-8");
            java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL(q).openConnection();
            c.setConnectTimeout(8000);
            c.setReadTimeout(10000);
            c.setRequestProperty("User-Agent", UA_DESKTOP);
            c.setRequestProperty("Referer", "https://www.douyin.com/");
            java.io.InputStream in = c.getInputStream();
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            byte[] b = new byte[4096];
            int n;
            while ((n = in.read(b)) > 0) bo.write(b, 0, n);
            in.close();
            String body = new String(bo.toByteArray(), "UTF-8");
            java.util.regex.Matcher m = java.util.regex.Pattern.compile(
                    "\"nickname\"\\s*:\\s*\"([^\"]*)\"")
                    .matcher(body);
            if (m.find()) return m.group(1);
        } catch (Throwable ignored) { }
        return "";
    }

    // ---------------------------------------------------------- 改昵称 / 头像

    private static final String COMMIT_USER = "https://aweme.snssdk.com/aweme/v1/commit/user/";
    /*
     * 上传图片拿 uri。三个 host 都试一遍：
     * API_HOST_I_SNSSDK 在不同版本/不同环境下指向不同域名，
     * 写死一个的话换环境就整条链断掉（而且服务端会返回 HTML 而不是 JSON，
     * 报错看起来像「响应里没有 uri」，很容易误判成参数错了）。
     */
    private static final String[] UPLOAD_IMAGE_HOSTS = {
            "https://aweme.snssdk.com/aweme/v1/upload/image/",
            "https://api.amemv.com/aweme/v1/upload/image/",
            "https://aweme-hl.snssdk.com/aweme/v1/upload/image/"
    };

    /** 返回响应前 300 字，方便直接看 status_code */
    public static String briefResp(String r) {
        if (r == null) return "(null)";
        return r.length() > 300 ? r.substring(0, 300) + "..." : r;
    }

    /** 提交资料：nickname 和 avatarUri 至少一个非空 */
    public static String commitUser(String uid, String nickname, String avatarUri, String cookie) throws Exception {
        StringBuilder f = new StringBuilder();
        f.append("uid=").append(java.net.URLEncoder.encode(uid == null ? "" : uid, "UTF-8"));
        if (nickname != null && nickname.length() > 0) {
            f.append("&nickname=").append(java.net.URLEncoder.encode(nickname, "UTF-8"));
            // 少这个字段服务端会当成「非法改名来源」拒掉
            f.append("&nickname_edit_method=edit_page");
        }
        if (avatarUri != null && avatarUri.length() > 0) {
            // 只发 avatar_uri。avatar_origin_uri 是「原图」的 uri，把同一个值塞进去
            // 服务端会当成无效组合静默忽略 —— 表现就是「返回 200 但头像没变」。
            f.append("&avatar_uri=").append(java.net.URLEncoder.encode(avatarUri, "UTF-8"));
        }
        f.append("&is_vcd=0&collection_tab_to_cards=0");
        return postForm(COMMIT_USER, f.toString(), cookie);
    }

    /** 上传图片拿 uri（multipart/form-data，字段名 file）——从 URL 下载后转传 */
    public static String uploadAvatar(String imageUrl, String cookie) throws Exception {
        java.net.HttpURLConnection g = (java.net.HttpURLConnection) new java.net.URL(imageUrl).openConnection();
        g.setConnectTimeout(10000);
        g.setReadTimeout(15000);
        g.setRequestProperty("User-Agent", UA_DESKTOP);
        java.io.InputStream in = g.getInputStream();
        java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
        byte[] b = new byte[8192];
        int n;
        while ((n = in.read(b)) > 0) bo.write(b, 0, n);
        in.close();
        return uploadImage(bo.toByteArray(), "avatar.jpg", cookie);
    }

    /** 上传图片拿 uri ——直接给字节（从相册选的图走这个，不经过图床） */
    public static String uploadImage(byte[] img, String fileName, String cookie) throws Exception {
        String lastErr = null;
        for (int i = 0; i < UPLOAD_IMAGE_HOSTS.length; i++) {
            try {
                return uploadImageTo(UPLOAD_IMAGE_HOSTS[i], img, fileName, cookie);
            } catch (Throwable e) {
                lastErr = "host" + i + "(" + UPLOAD_IMAGE_HOSTS[i] + ") " + e;
            }
        }
        throw new Exception("上传图片失败：" + lastErr);
    }

    private static String uploadImageTo(String url, byte[] img, String fileName, String cookie) throws Exception {
        String boundary = "----douim" + System.currentTimeMillis();
        java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
        c.setRequestMethod("POST");
        c.setDoOutput(true);
        c.setConnectTimeout(15000);
        c.setReadTimeout(60000);
        c.setRequestProperty("Content-Type", "multipart/form-data; boundary=" + boundary);
        c.setRequestProperty("User-Agent", UA_ANDROID);
        if (cookie != null && !cookie.isEmpty()) c.setRequestProperty("Cookie", cookie);
        java.io.OutputStream out = c.getOutputStream();
        String fn = (fileName == null || fileName.isEmpty()) ? "avatar.jpg" : fileName;
        // aid=1128 是 aweme 主端的 app id，upload/image 少了它会 403
        String head = "--" + boundary + "\r\n"
                + "Content-Disposition: form-data; name=\"aid\"\r\n\r\n1128\r\n"
                + "--" + boundary + "\r\n"
                + "Content-Disposition: form-data; name=\"file\"; filename=\"" + fn + "\"\r\n"
                + "Content-Type: application/octet-stream\r\n\r\n";
        out.write(head.getBytes("UTF-8"));
        out.write(img);
        out.write(("\r\n--" + boundary + "--\r\n").getBytes("UTF-8"));
        out.flush();
        out.close();
        int code = c.getResponseCode();
        java.io.InputStream rin = code >= 400 ? c.getErrorStream() : c.getInputStream();
        java.io.ByteArrayOutputStream ro = new java.io.ByteArrayOutputStream();
        byte[] b2 = new byte[4096];
        int n2;
        while (rin != null && (n2 = rin.read(b2)) > 0) ro.write(b2, 0, n2);
        if (rin != null) rin.close();
        String body = new String(ro.toByteArray(), "UTF-8");
        java.util.regex.Matcher m = java.util.regex.Pattern.compile(
                "\"uri\"\\s*:\\s*\"([^\"]+)\"")
                .matcher(body);
        if (m.find()) return m.group(1);
        throw new Exception("HTTP " + code + " 响应里没有 uri：" + briefResp(body));
    }

    // -------------------------------------------------------- 图床（改头像用）

    /**
     * 图床直链上传：先试 ImgBB（需 key），再试 catbox（免注册），
     * 最后试 sm.ms（需 token）。都失败就抛异常，界面会提示。
     */
    public static String hostImage(byte[] img, String fileName, String apiKey, String smToken) throws Exception {
        String last = null;
        // 0) 先拿一条能公网访问的直链（繁华的图床接口只吃 url，不吃文件字节）
        String direct = null;
        try {
            direct = catbox(img, fileName);
        } catch (Throwable e) { last = "catbox " + e; }
        if (direct == null || !direct.startsWith("http")) {
            // catbox 挂了就用 imgbb 换直链
            if (apiKey != null && !apiKey.isEmpty()) {
                try { direct = imgbb(img, apiKey); } catch (Throwable e) { last = "imgbb " + e; }
            }
            if (direct == null || !direct.startsWith("http")) {
                if (smToken != null && !smToken.isEmpty()) {
                    try { direct = smms(img, fileName, smToken); } catch (Throwable e) { last = "smms " + e; }
                }
            }
        }
        // 1) 有直链就走繁华的六个腾讯图床转存（国内访问快、不会被墙）
        if (direct != null && direct.startsWith("http")) {
            String fan = fanhua(direct);
            if (fan != null && fan.startsWith("http")) return fan;
            return direct;   // 转存失败就退回 catbox 直链，至少能用
        }
        throw new Exception("图床都失败了：" + (last == null ? "没有可用的 key" : last));
    }

    /** 繁华API 的六个腾讯图床上传（参数只有一个 url，POST + url 编码） */
    private static final String[] FANHUA = {
            "https://api.s01s.cn/API/hw_pic/",
            "https://api.s01s.cn/API/gd_pic/",
            "https://api.s01s.cn/API/txc_pic/",
            "https://api.s01s.cn/API/ug_pic/",
            "https://api.s01s.cn/API/vi_pic/",
            "https://api.s01s.cn/API/tuwen_pic/",
    };

    public static String fanhua(String imgUrl) {
        if (imgUrl == null || imgUrl.isEmpty()) return null;
        for (int i = 0; i < FANHUA.length; i++) {
            try {
                String form = "url=" + java.net.URLEncoder.encode(imgUrl, "UTF-8");
                String r = postForm(FANHUA[i], form, "");
                String u = firstUrl(r);
                if (u != null) return u;
            } catch (Throwable ignored) { }
        }
        return null;
    }

    /** 从响应里挖出第一个 http(s) 链接（繁华接口有时直接返回纯链接，有时包一层 JSON） */
    private static String firstUrl(String r) {
        if (r == null) return null;
        String t = r.trim();
        if (t.startsWith("http")) {
            int sp = t.indexOf(' ');
            return sp > 0 ? t.substring(0, sp).trim() : t;
        }
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("https?://[^ \t\r\n\"'<>\\\\]+").matcher(t);
        if (!m.find()) return null;
        String u = m.group();
        if (u.contains("s01s.cn") || u.contains("api.php")) return null;
        return u;
    }

    private static String catbox(byte[] img, String fileName) throws Exception {
        String boundary = "----douim" + System.currentTimeMillis();
        java.net.HttpURLConnection c = (java.net.HttpURLConnection)
                new java.net.URL("https://catbox.moe/user/api.php").openConnection();
        c.setRequestMethod("POST");
        c.setDoOutput(true);
        c.setConnectTimeout(15000);
        c.setReadTimeout(60000);
        c.setRequestProperty("Content-Type", "multipart/form-data; boundary=" + boundary);
        c.setRequestProperty("User-Agent", UA_DESKTOP);
        java.io.OutputStream out = c.getOutputStream();
        String fn = (fileName == null || fileName.isEmpty()) ? "avatar.jpg" : fileName;
        out.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"reqtype\"\r\n\r\nfileupload\r\n")
                .getBytes("UTF-8"));
        out.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"fileToUpload\"; filename=\"" + fn + "\"\r\n"
                + "Content-Type: application/octet-stream\r\n\r\n").getBytes("UTF-8"));
        out.write(img);
        out.write(("\r\n--" + boundary + "--\r\n").getBytes("UTF-8"));
        out.flush();
        out.close();
        java.io.InputStream in = c.getInputStream();
        java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
        byte[] b = new byte[2048];
        int n;
        while ((n = in.read(b)) > 0) bo.write(b, 0, n);
        in.close();
        String body = new String(bo.toByteArray(), "UTF-8").trim();
        return body.startsWith("http") ? body : null;
    }

    /**
     * 上传任意文件（音频用）到 catbox，拿公网直链。
     * catbox 是唯一一个「不需要注册、不限格式、直接给直链」的图床，
     * 语音消息只要能 GET 到音频就够了，所以先借它。
     */
    private static String brief(String s) {
        if (s == null) return "";
        String t = s.replace('\n', ' ').replace('\r', ' ').trim();
        return t.length() > 400 ? t.substring(0, 400) + "…" : t;
    }

    private static String readText(java.io.InputStream in) throws Exception {
        java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
        in.close();
        return new String(bo.toByteArray(), "UTF-8");
    }


    private static String md5Hex(byte[] data) {
        try {
            java.security.MessageDigest d = java.security.MessageDigest.getInstance("MD5");
            byte[] b = d.digest(data);
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < b.length; i++) {
                int v = b[i] & 0xFF;
                if (v < 16) sb.append('0');
                sb.append(Integer.toHexString(v));
            }
            return sb.toString();
        } catch (Throwable e) {
            return "";
        }
    }

    public static String uploadFile(byte[] data, String fileName) {
        try {
            return catbox(data, fileName);
        } catch (Throwable e) {
            return null;
        }
    }

    private static String imgbb(byte[] img, String key) throws Exception {
        String b64 = android.util.Base64.encodeToString(img, android.util.Base64.NO_WRAP);
        String form = "key=" + java.net.URLEncoder.encode(key, "UTF-8")
                + "&image=" + java.net.URLEncoder.encode(b64, "UTF-8");
        String r = postForm("https://api.imgbb.com/1/upload", form, "");
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("\"url\"\\s*:\\s*\"(https:[^\"]+)\"")
                .matcher(r);
        return m.find() ? m.group(1) : null;
    }

    private static String smms(byte[] img, String fileName, String token) throws Exception {
        String boundary = "----douim" + System.currentTimeMillis();
        java.net.HttpURLConnection c = (java.net.HttpURLConnection)
                new java.net.URL("https://sm.ms/api/v2/upload").openConnection();
        c.setRequestMethod("POST");
        c.setDoOutput(true);
        c.setConnectTimeout(15000);
        c.setReadTimeout(60000);
        c.setRequestProperty("Content-Type", "multipart/form-data; boundary=" + boundary);
        c.setRequestProperty("Authorization", token);
        c.setRequestProperty("User-Agent", UA_DESKTOP);
        java.io.OutputStream out = c.getOutputStream();
        String fn = (fileName == null || fileName.isEmpty()) ? "avatar.jpg" : fileName;
        out.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"smfile\"; filename=\"" + fn + "\"\r\n"
                + "Content-Type: application/octet-stream\r\n\r\n").getBytes("UTF-8"));
        out.write(img);
        out.write(("\r\n--" + boundary + "--\r\n").getBytes("UTF-8"));
        out.flush();
        out.close();
        java.io.InputStream in = c.getInputStream();
        java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
        byte[] b = new byte[2048];
        int n;
        while ((n = in.read(b)) > 0) bo.write(b, 0, n);
        in.close();
        String body = new String(bo.toByteArray(), "UTF-8");
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("\"url\"\\s*:\\s*\"(https:[^\"]+)\"")
                .matcher(body);
        return m.find() ? m.group(1) : null;
    }

    private static String postForm(String url, String form, String cookie) throws Exception {
        java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
        c.setRequestMethod("POST");
        c.setDoOutput(true);
        c.setConnectTimeout(10000);
        c.setReadTimeout(20000);
        c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
        c.setRequestProperty("User-Agent", UA_ANDROID);
        if (cookie != null && !cookie.isEmpty()) c.setRequestProperty("Cookie", cookie);
        java.io.OutputStream out = c.getOutputStream();
        out.write(form.getBytes("UTF-8"));
        out.flush();
        out.close();
        int code = c.getResponseCode();
        java.io.InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
        java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
        byte[] b = new byte[4096];
        int n;
        while (in != null && (n = in.read(b)) > 0) bo.write(b, 0, n);
        if (in != null) in.close();
        return "http=" + code + " " + new String(bo.toByteArray(), "UTF-8");
    }

    /**
     * 抖音号（unique_id）→ 数字 uid。
     *
     * 走网页端公开的搜索接口：/aweme/v1/web/discover/search/?keyword=<dy>&type=1
     * 返回里 users 列表的 uid 就是数字 uid。不需要登录态。
     */
    public static String uidByDouyinId(String dy) throws Exception {
        String q = "https://www.douyin.com/aweme/v1/web/discover/search/?device_platform=webapp"
                + "&aid=6383&channel=channel_pc_web&search_channel=aweme_user_web"
                + "&keyword=" + java.net.URLEncoder.encode(dy, "UTF-8")
                + "&search_source=normal_search&query_correct_type=1&is_filter_search=0&offset=0&count=10";
        java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL(q).openConnection();
        c.setRequestMethod("GET");
        c.setConnectTimeout(8000);
        c.setReadTimeout(10000);
        c.setRequestProperty("User-Agent",
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                + "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36");
        c.setRequestProperty("Referer", "https://www.douyin.com/");
        java.io.InputStream in = c.getInputStream();
        java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
        in.close();
        String body = new String(bo.toByteArray(), "UTF-8");
        // 优先精确匹配 unique_id/short_id 相同的那条
        java.util.regex.Matcher m = java.util.regex.Pattern.compile(
                "\"unique_id\"\\s*:\\s*\"([^\"]*)\"[\\s\\S]{0,600}?\"uid\"\\s*:\\s*\"?(\\d{5,25})")
                .matcher(body);
        String first = null;
        while (m.find()) {
            if (first == null) first = m.group(2);
            if (dy.equalsIgnoreCase(m.group(1))) return m.group(2);
        }
        return first;
    }

    public static String fmtBytes(long b) {
        if (b < 1024) return b + "B";
        if (b < 1024 * 1024) return String.format(java.util.Locale.US, "%.1fK", b / 1024.0);
        if (b < 1024L * 1024 * 1024) return String.format(java.util.Locale.US, "%.1fM", b / 1048576.0);
        return String.format(java.util.Locale.US, "%.2fG", b / 1073741824.0);
    }

    public static void resetNet() { NET_IN.set(0); NET_OUT.set(0); NET_REQ.set(0); NET_BY_PATH.clear(); }

    private static final String[] HOST_IPS = {
            "183.240.229.115", "120.232.88.177", "120.240.171.73", "183.232.70.106",
            "183.232.70.107", "183.232.70.105", "120.240.171.80", "120.240.171.72",
            "120.233.130.177", "120.240.170.94"
    };
    /** 备选域名（主域名解析失败时换这些再试） */
    private static final String[] ALT_HOSTS = {
            "imapi.douyin.com", "imapi.douyin.com.bytedns1.com", "imapi.douyin.com.c.dsa.cdnbuild.net"
    };
    private static volatile int dnsBadUntil = 0;   // DNS 坏掉的冷却截止时间戳
    private static volatile int ipIdx = 0;

    private Resp post(String path, byte[] payload) throws Exception {
        // 先过节流闸门：任何路径的请求都从这里出去，挡在这里才挡得全
        paceRequest();
        int now = (int) (System.currentTimeMillis() / 1000);
        if (now < dnsBadUntil) {
            // 刚刚域名解析失败过，直接走 IP，不再等 DNS 超时
            try {
                return postByIp(path, payload, new java.net.UnknownHostException("dns cooling down"));
            } catch (Exception e) {
                dnsBadUntil = now + 20;
                return postOnce(API_URL + "/" + path, payload);   // IP 也不行，回去试域名
            }
        }
        try {
            Resp r = postOnce(API_URL + "/" + path, payload);
            dnsBadUntil = 0;
            return r;
        } catch (java.net.UnknownHostException uhe) {
            dnsBadUntil = now + 120;
            return postByIp(path, payload, uhe);
        }
    }

    /** 直连 IP 通道：手工 TLS + HTTP/1.1，SNI 仍然是 imapi.douyin.com，证书能过。 */
    private Resp postByIp(String path, byte[] payload, Exception cause) throws Exception {
        Exception last = cause;
        for (int n = 0; n < HOST_IPS.length; n++) {
            String ip = HOST_IPS[(ipIdx + n) % HOST_IPS.length];
            try {
                byte[] raw = rawHttps(ip, "/" + path, payload);
                ipIdx = (ipIdx + n) % HOST_IPS.length;   // 记住能用的那个
                countNet(path, raw == null ? 0 : raw.length, payload == null ? 0 : payload.length);
                return parseResp(raw);
            } catch (Exception e) {
                last = e;
            }
        }
        throw last;
    }

    /*
     * 长连接：每个线程一条独立 TLS 连接（ThreadLocal）。
     * 以前是全局单条 + synchronized —— 不管开几个线程，所有请求都排在同一把锁后面串行跑，
     * 轮询一多就互相堵死，新消息永远排在过期请求后面。现在线程之间互不等待。
     */
    private static final class Conn {
        Socket plain;
        javax.net.ssl.SSLSocket sock;
        java.io.InputStream in;
        java.io.OutputStream out;
        String ip;
        long at;
    }

    private final ThreadLocal<Conn> connLocal = new ThreadLocal<Conn>() {
        @Override
        protected Conn initialValue() {
            return new Conn();
        }
    };
    private static final long KEEPALIVE_IDLE_MS = 25000L;   // 25 秒内复用，超时重连

    private void closeKeepAlive(Conn c) {
        if (c == null) return;
        try { if (c.sock != null) c.sock.close(); } catch (Exception ignored) { }
        try { if (c.plain != null) c.plain.close(); } catch (Exception ignored) { }
        c.sock = null; c.plain = null; c.in = null; c.out = null; c.ip = null;
    }

    private void ensureKeepAlive(Conn c, String ip) throws Exception {
        boolean reuse = c.sock != null && !c.sock.isClosed() && c.in != null && c.out != null
                && ip.equals(c.ip)
                && (System.currentTimeMillis() - c.at) < KEEPALIVE_IDLE_MS;
        if (reuse) return;
        closeKeepAlive(c);
        Socket plain = new Socket();
        plain.setTcpNoDelay(true);
        plain.connect(new InetSocketAddress(ip, 443), 8000);
        plain.setSoTimeout(15000);
        javax.net.ssl.SSLSocketFactory f =
                (javax.net.ssl.SSLSocketFactory) javax.net.ssl.SSLSocketFactory.getDefault();
        javax.net.ssl.SSLSocket s =
                (javax.net.ssl.SSLSocket) f.createSocket(plain, "imapi.douyin.com", 443, true);
        if (android.os.Build.VERSION.SDK_INT >= 24) {
            javax.net.ssl.SSLParameters p = s.getSSLParameters();
            p.setEndpointIdentificationAlgorithm("HTTPS");
            s.setSSLParameters(p);
        }
        s.startHandshake();
        c.plain = plain; c.sock = s; c.in = s.getInputStream(); c.out = s.getOutputStream(); c.ip = ip;
    }

    private byte[] rawHttps(String ip, String path, byte[] payload) throws Exception {
        Conn c = connLocal.get();
        ensureKeepAlive(c, ip);
        StringBuilder h = new StringBuilder();
        h.append("POST ").append(path).append(" HTTP/1.1\r\n");
        h.append("Host: imapi.douyin.com\r\n");
        h.append("Content-Type: application/x-protobuf;\r\n");
        h.append("Accept: application/x-protobuf\r\n");
        h.append("Content-Length: ").append(payload.length).append("\r\n");
        h.append("User-Agent: Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                + "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36\r\n");
        h.append("Referer: https://www.douyin.com/\r\n");
        h.append("Origin: https://www.douyin.com\r\n");
        h.append("Connection: keep-alive\r\n\r\n");
        try {
            c.out.write(h.toString().getBytes("UTF-8"));
            c.out.write(payload);
            c.out.flush();
            byte[] body = readOneResponse(c.in);   // 已只返回 body，不要再切一次
            c.at = System.currentTimeMillis();
            return body;
        } catch (Exception e) {
            // 复用的连接可能已被服务端关掉 → 丢掉重连一次
            closeKeepAlive(c);
            throw e;
        }
    }

    /**
     * 从 keep-alive 流里读一个完整响应，只返回 body。
     * 注意：chunk 长度行绝对不能写进 body —— 写进去就是坏数据，protobuf 直接解析失败。
     */
    private static byte[] readOneResponse(InputStream in) throws Exception {
        java.io.ByteArrayOutputStream hb = new java.io.ByteArrayOutputStream();
        int w0 = -1, w1 = -1, w2 = -1;
        String head = null;
        while (head == null) {
            int b = in.read();
            if (b < 0) throw new java.io.IOException("eof while reading header");
            hb.write(b);
            if (w0 == 13 && w1 == 10 && w2 == 13 && b == 10) {
                head = new String(hb.toByteArray(), "UTF-8").toLowerCase();
            }
            w0 = w1; w1 = w2; w2 = b;
        }
        boolean chunked = head.contains("transfer-encoding: chunked");
        int cl = -1;
        for (String ln : head.split("\r?\n")) {
            if (ln.startsWith("content-length:")) {
                try { cl = Integer.parseInt(ln.substring(15).trim()); } catch (Exception ignored) { }
            }
        }
        java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
        if (chunked) {
            while (true) {
                String ln = readLine(in);
                if (ln == null) break;
                int semi = ln.indexOf(';');
                if (semi >= 0) ln = ln.substring(0, semi);
                int len;
                try { len = Integer.parseInt(ln.trim(), 16); } catch (Exception e) { break; }
                if (len <= 0) {
                    readLine(in);   // 吃掉结尾的空行
                    break;
                }
                byte[] buf = new byte[len];
                int got = 0;
                while (got < len) {
                    int n = in.read(buf, got, len - got);
                    if (n < 0) break;
                    got += n;
                }
                bo.write(buf, 0, got);
                if (got < len) break;
                readLine(in);       // 吃掉 chunk 后面的 CRLF
            }
        } else if (cl >= 0) {
            byte[] buf = new byte[cl];
            int got = 0;
            while (got < cl) {
                int n = in.read(buf, got, cl - got);
                if (n < 0) break;
                got += n;
            }
            bo.write(buf, 0, got);
        } else {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
        }
        return bo.toByteArray();
    }

    /** 读一行（到 \n 为止，去掉尾部 \r），EOF 返回 null */
    private static String readLine(InputStream in) throws Exception {
        StringBuilder sb = new StringBuilder();
        int b;
        while ((b = in.read()) >= 0) {
            if (b == 10) return sb.toString();
            if (b != 13) sb.append((char) b);
        }
        return sb.length() == 0 ? null : sb.toString();
    }

    /** 从原始 HTTP 响应里切出 body（支持 Content-Length 与 chunked） */
    private static byte[] httpBody(byte[] all) throws Exception {
        int sep = -1;
        for (int i = 0; i + 3 < all.length; i++) {
            if (all[i] == 13 && all[i + 1] == 10 && all[i + 2] == 13 && all[i + 3] == 10) { sep = i; break; }
        }
        if (sep < 0) return all;
        String head = new String(all, 0, sep, "UTF-8").toLowerCase();
        int bodyStart = sep + 4;
        if (head.contains("transfer-encoding: chunked")) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            int p = bodyStart;
            while (p < all.length) {
                int e = p;
                while (e + 1 < all.length && !(all[e] == 13 && all[e + 1] == 10)) e++;
                String line = new String(all, p, e - p, "UTF-8").trim();
                int semi = line.indexOf(';');
                if (semi >= 0) line = line.substring(0, semi);
                if (line.isEmpty()) { p = e + 2; continue; }
                int len = Integer.parseInt(line, 16);
                if (len == 0) break;
                p = e + 2;
                out.write(all, p, Math.min(len, all.length - p));
                p += len + 2;
            }
            return out.toByteArray();
        }
        int cl = -1;
        for (String ln : head.split("\r?\n")) {
            if (ln.startsWith("content-length:")) {
                try { cl = Integer.parseInt(ln.substring(15).trim()); } catch (Exception ignored) { }
            }
        }
        if (cl >= 0 && bodyStart + cl <= all.length) {
            byte[] out = new byte[cl];
            System.arraycopy(all, bodyStart, out, 0, cl);
            return out;
        }
        byte[] out = new byte[all.length - bodyStart];
        System.arraycopy(all, bodyStart, out, 0, out.length);
        return out;
    }

    private static String pathOf(String fullUrl) {
        if (fullUrl == null) return "?";
        int i = fullUrl.indexOf("//");
        i = i < 0 ? 0 : fullUrl.indexOf('/', i + 2);
        return i < 0 ? fullUrl : fullUrl.substring(i + 1);
    }

    private Resp parseResp(byte[] all) {
        Resp r = new Resp();
        if (all == null || all.length == 0) {
            r.errorDesc = "empty response (ip channel)";
            return r;
        }
        java.util.List<Pb.F> fs = Pb.parse(all);
        r.cmd = (int) Pb.num(fs, 1);
        r.statusCode = (int) Pb.num(fs, 3);
        r.errorDesc = Pb.str(fs, 4);
        r.logId = Pb.str(fs, 7);
        Pb.F b = Pb.first(fs, 6);
        r.body = b == null ? null : b.b;
        r.rawBody = all;
        r.raw = "cmd=" + r.cmd + " status=" + r.statusCode + " desc=" + r.errorDesc + " logid=" + r.logId;
        return r;
    }

    private Resp postOnce(String fullUrl, byte[] payload) throws Exception {
        URL u = new URL(fullUrl);
        HttpURLConnection c = (HttpURLConnection) u.openConnection();
        c.setRequestMethod("POST");
        c.setDoOutput(true);
        c.setConnectTimeout(15000);
        c.setReadTimeout(20000);
        c.setRequestProperty("Content-Type", "application/x-protobuf;");
        c.setRequestProperty("Accept", "application/x-protobuf");
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36");
        c.setRequestProperty("Referer", "https://www.douyin.com/");
        c.setRequestProperty("Origin", "https://www.douyin.com");
        /*
         * 上行/下行各打一行（用户第 1 条要的 U: / D: 日志）。
         * 只打接口名和字节数 —— 把 payload 整个打出来会把输出页刷成 JSON 海洋。
         */
        OutputStream os = c.getOutputStream();
        os.write(payload);
        os.flush();
        os.close();
        int code = c.getResponseCode();
        InputStream is = code >= 400 ? c.getErrorStream() : c.getInputStream();
        byte[] all = readAll(is);
        countNet(pathOf(fullUrl), all == null ? 0 : all.length, payload == null ? 0 : payload.length);
        Resp r = new Resp();
        if (all == null || all.length == 0) {
            r.statusCode = code;
            r.errorDesc = "empty response http=" + code;
            return r;
        }
        java.util.List<Pb.F> fs = Pb.parse(all);
        r.cmd = (int) Pb.num(fs, 1);
        r.statusCode = (int) Pb.num(fs, 3);
        r.errorDesc = Pb.str(fs, 4);
        r.logId = Pb.str(fs, 7);
        Pb.F b = Pb.first(fs, 6);
        r.body = b == null ? null : b.b;
        r.rawBody = all;
        r.raw = "cmd=" + r.cmd + " status=" + r.statusCode + " desc=" + r.errorDesc + " logid=" + r.logId;
        return r;
    }

    private static byte[] readAll(InputStream is) throws Exception {
        if (is == null) return new byte[0];
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = is.read(buf)) > 0) bo.write(buf, 0, n);
        is.close();
        return bo.toByteArray();
    }

    // ---------------------------------------------------------------- body

    private static Pb.W sendMessageBody(String conversationId, int conversationType,
                                        long conversationShortId, String content,
                                        int messageType, String ticket, String clientMsgId) {
        return sendMessageBody(conversationId, conversationType, conversationShortId, content,
                messageType, ticket, clientMsgId, 0L);
    }

    /**
     * 带引用的发送。「引用」在协议里就是 SendMessageRequestBody 的 field 11
     * (`ref_msg_info`)，里面只有一个字段有用：
     *
     *   ReferenceInfo.referenced_message_id = 1  ← 被引用那条消息的 server_message_id
     *
     * 其余（hint / ref_message_type / root_message_id / ext / index_in_conv）
     * 服务端都会自己补，不发也能正常显示引用框。字段号来自
     * smali47/com/bytedance/im/core/proto/ReferenceInfo.smali 的编码器 X/1WJJ。
     *
     * refMsgId <= 0 时字段整个不写 —— 与不带引用完全一致，不影响老路径。
     */
    private static Pb.W sendMessageBody(String conversationId, int conversationType,
                                        long conversationShortId, String content,
                                        int messageType, String ticket, String clientMsgId,
                                        long refMsgId) {
        return sendMessageBody(conversationId, conversationType, conversationShortId, content,
                messageType, ticket, clientMsgId, refMsgId, null, 7);
    }

    private static Pb.W sendMessageBody(String conversationId, int conversationType,
                                        long conversationShortId, String content,
                                        int messageType, String ticket, String clientMsgId,
                                        long refMsgId, String refHint, int refType) {
        Pb.W sm = new Pb.W();
        sm.str(1, conversationId);
        sm.vintForce(2, conversationType);
        if (conversationShortId != 0) sm.vintForce(3, conversationShortId);
        sm.str(4, content);
        // field 5 = ext map<string,string>，网页端真实发送时一定带这几条
        long now = System.currentTimeMillis();
        /*
         * 气泡（README-bubble.md）：网页端把当前佩戴的气泡先铺进 ext，业务 ext 后盖。
         *
         * 值是「字符串套 JSON」，key 固定 a:chat_bubble。只有我自己佩戴了才会填，
         * 没佩戴/过期时 current() 返回 null，这里就一个字节都不多写。
         * 放在最前面是照抄网页端顺序（buildCurrentUserBubbleMessageExt 先合并），
         * 万一以后业务 ext 也用同名键，业务那份会覆盖掉气泡 —— 就是网页端的行为。
         */
        String bubble = com.douyin.im.Bubble.current();
        if (bubble != null) sm.mapStr(5, com.douyin.im.Bubble.EXT_KEY, bubble);
        sm.mapStr(5, "s:client_message_id", clientMsgId);
        sm.mapStr(5, "s:stime", String.valueOf(now));
        sm.mapStr(5, "s:mentioned_users", "");
        sm.mapStr(5, "a:enter_method", "click_message");
        sm.mapStr(5, "a:im_client_send_msg_time", String.valueOf(now));
        sm.vintForce(6, messageType);
        sm.str(7, ticket == null ? "" : ticket);
        sm.str(8, clientMsgId);
        if (refMsgId > 0) {
            /*
             * ===== 引用 =====
             *
             * 线上真正发的是 ReferencedMessageInfo（窄版 5 字段，
             * smali47/com/bytedance/im/core/proto/ReferencedMessageInfo.smali
             * + 编码器 X/1WJn.smali）：
             *   1 INT64  referenced_message_id   ← 必填，>0
             *   2 STRING hint                    ← 必填，客户端校验非空
             *   3 INT64  root_message_id
             *   4 INT64  root_message_conv_index
             *   5 map    ext
             *
             * 只给 field 1、不给 hint 的包服务端照收（status=0）但会静默丢掉整条引用 ——
             * 用户 m02557-12 看到「日志说成功、气泡里没有引用」就是这么来的。
             * hint 是 RefMsgHint 的 JSON（smali32/X/1526.smali 用 GsonUtil 生成）。
             */
            Pb.W ref = new Pb.W();
            ref.vintForce(1, refMsgId);
            ref.str(2, refHint == null || refHint.isEmpty() ? defaultRefHint(refMsgId, refType) : refHint);
            sm.sub(11, ref);        // field 11 = ref_msg_info
        }
        Pb.W body = new Pb.W();
        body.sub(100, sm);      // RequestBody.field 100 = send_message_body
        return body;
    }

    public static String newClientMsgId() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    /** 发一条消息。返回 {ok, serverMsgId, status, checkCode, checkMessage, raw} */
    /**
     * 撤回一条自己发的消息（cmd 702）。
     *
     * 字段号是从 APK 里反出来的（`smali47/X/1WJx.smali` 的 encode()）：
     *   1 conversation_id (string)
     *   2 conversation_short_id (int64)
     *   3 conversation_type (int32)
     *   4 server_message_id (int64)
     *   5 sub_conversation_short_id (int64)
     * 以前只试了 1+2+4 / 1+3+4 这种「漏字段」组合，服务端一律回
     * status=4 invalid reqBody；补齐 1+2+3+4 才是完整形态。
     * 另外一个坑：body 必须包一层 oneof（body.sub(702, req)），直接平铺字段同样 invalid。
     */
    public SendResult recallMessage(String conversationId, int conversationType, long shortId,
                                    long serverMsgId) throws Exception {
        Pb.W req = new Pb.W();
        req.str(1, conversationId);
        if (shortId != 0) req.vintForce(2, shortId);
        req.vintForce(3, conversationType);
        req.vintForce(4, serverMsgId);
        Pb.W body = new Pb.W();
        body.sub(702, req);
        Resp r = post("v1/message/recall", buildRequest(702, body));
        SendResult sr = new SendResult();
        sr.raw = r.raw;
        sr.httpStatus = r.statusCode;
        if (r.body != null) {
            java.util.List<Pb.F> fs = Pb.parse(r.body);
            Pb.F sb = Pb.first(fs, 702);
            if (sb != null) {
                java.util.List<Pb.F> s = sb.msg();
                sr.serverMsgId = Pb.num(s, 1);
                sr.status = (int) Pb.num(s, 3);
                sr.checkCode = Pb.num(s, 5);
                sr.checkMessage = Pb.str(s, 6);
            }
        }
        sr.ok = r.statusCode == 0 && sr.status == 0;
        return sr;
    }

    public SendResult sendMessage(String conversationId, int conversationType, long shortId,
                                  String content, int messageType, String ticket) throws Exception {
        return sendMessage(conversationId, conversationType, shortId, content, messageType, ticket, 0L);
    }

    /**
     * 发一条消息，可以顺带引用一条消息。
     *
     * refMsgId = 被引用那条的 serverMsgId（>0 才真的带引用）。
     * 协议细节见 sendMessageBody 的注释。
     */
    public SendResult sendMessage(String conversationId, int conversationType, long shortId,
                                  String content, int messageType, String ticket,
                                  long refMsgId) throws Exception {
        return sendMessage(conversationId, conversationType, shortId, content, messageType,
                ticket, refMsgId, null, 7);
    }

    /**
     * 发一条带引用的消息（可指定 hint 与被引用消息类型）。
     *
     * refHint 传 null 会按 refType 生成一个最小可用 hint；
     * 客户端真实行为就是这么干的（见 buildRefHint 注释）。
     */
    public SendResult sendMessage(String conversationId, int conversationType, long shortId,
                                  String content, int messageType, String ticket,
                                  long refMsgId, String refHint, int refType) throws Exception {
        String cid = newClientMsgId();
        Pb.W body = sendMessageBody(conversationId, conversationType, shortId, content,
                messageType, ticket, cid, refMsgId, refHint, refType);
        Resp r = post("v1/message/send", buildRequest(CMD_SEND_MESSAGE, body));
        SendResult sr = new SendResult();
        sr.raw = r.raw;
        sr.httpStatus = r.statusCode;
        if (r.body != null) {
            java.util.List<Pb.F> fs = Pb.parse(r.body);
            Pb.F sb = Pb.first(fs, 100);
            if (sb != null) {
                java.util.List<Pb.F> s = sb.msg();
                sr.serverMsgId = Pb.num(s, 1);
                sr.status = (int) Pb.num(s, 3);
                sr.clientMsgId = Pb.str(s, 4);
                sr.checkCode = Pb.num(s, 5);
                sr.checkMessage = Pb.str(s, 6);
            }
        }
        sr.ok = r.statusCode == 0 && sr.status == 0;
        return sr;
    }

    /**
     * 引用消息的 hint（RefMsgHint 的 JSON）。
     *
     * 来源：smali32/com/ss/android/ugc/aweme/im/sdk/chat/refactor/ref/model/RefMsgHint.smali
     * 的 @SerializedName 注释 + X/1526.smali 里 GsonUtil.LJIIIZ(RefMsgHint)。
     * 服务端只用它渲染「引用了一条 xxx」的预览；字段不全会退化成「未知消息」，
     * 但**不能为空** —— 空 hint 会被整条丢掉。
     */
    public static String buildRefHint(long refMsgId, int refType, String nickname,
                                      String content, long refUid, String refSecUid) {
        StringBuilder sb = new StringBuilder("{");
        sb.append("\"version\":1");
        sb.append(",\"refmsg_type\":").append(refType <= 0 ? 7 : refType);
        if (nickname != null && !nickname.isEmpty()) {
            sb.append(",\"nickname\":\"").append(escJson(nickname)).append('"');
        }
        if (content != null && !content.isEmpty()) {
            String one = content.length() > 60 ? content.substring(0, 60) + "…" : content;
            sb.append(",\"content\":\"").append(escJson(one)).append('"');
        }
        if (refUid > 0) sb.append(",\"refmsg_uid\":\"").append(refUid).append('"');
        if (refSecUid != null && !refSecUid.isEmpty()) {
            sb.append(",\"refmsg_sec_uid\":\"").append(escJson(refSecUid)).append('"');
        }
        sb.append('}');
        return sb.toString();
    }

    private static String defaultRefHint(long refMsgId, int refType) {
        return buildRefHint(refMsgId, refType, "", "", 0L, "");
    }

    private static String escJson(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"') sb.append("\\\"");
            else if (c == '\\') sb.append("\\\\");
            else if (c == '\n') sb.append("\\n");
            else if (c == '\r') sb.append("\\r");
            else if (c == '\t') sb.append("\\t");
            else if (c < 0x20) sb.append(' ');
            else sb.append(c);
        }
        return sb.toString();
    }

    public static final class SendResult {
        public boolean ok;
        public long serverMsgId;
        public int status;
        public long checkCode;
        public String checkMessage = "";
        public String clientMsgId = "";
        public int httpStatus;
        public String raw = "";

        public String pretty() {
            StringBuilder sb = new StringBuilder();
            sb.append(ok ? "✅ 发送成功" : "⚠️ 发送未确认").append('\n');
            sb.append("http_status=").append(httpStatus).append('\n');
            if (serverMsgId != 0) sb.append("server_message_id=").append(serverMsgId).append('\n');
            sb.append("send_status=").append(status).append('\n');
            if (checkCode != 0) sb.append("check_code=").append(checkCode).append(" (").append(checkMessage).append(")\n");
            sb.append("log: ").append(raw);
            return sb.toString();
        }
    }

    // ---------------------------------------------------------------- conversations

    public static final class Conv {
        public String conversationId = "";
        public long shortId;
        public int type = 1;
        public String ticket = "";
        public int inboxType;
        public long toUserId;
        public String secUid = "";
        public String name = "";
        public int badge;
        /** 群成员数（ConversationInfoV2 field 7 participants_count） */
        public int members;
        /** 群成员 sec_uid（用于群名兜底） */
        public java.util.List<String> memberSecs;
        /** 群名（core_info.name 单独存，避免被成员昵称覆盖） */
        public String groupName = "";
        /** 抖音号（unique_id，没有就用 short_id） */
        public String douyinId = "";
        /** 单方：对方只发了 <=3 条，且我第一条发的是「只能发一条」的提示卡 */
        public boolean oneSided;
        /** 备注名（本地） */
        public String alias = "";
        /** 最近一条消息 */
        public String lastText = "";
        public long lastTime;
        public boolean lastFromMe;
        /** 排序专用：max(最后更新时间, 草稿时间)，置顶另加 10^13（见 README6 ③） */
        public long sortTime;
        /** 是否置顶 */
        public boolean stickTop;
        /** 头像 URL：私聊=对端头像，群聊=群图标 */
        public String avatar = "";
        /** 服务端给的未读数（cmd 2030），0 表示已读 */
        public int unread;
        /** 会话创建时间（ConversationCoreInfo.create_time = 18）。群聊=建群时间，私聊=建立会话时间 */
        public long createTime;
        /** 群主 uid（ConversationCoreInfo.owner = 12） */
        public long ownerUid;
        /** 群主昵称（本地查表，查不到就空） */
        public String ownerName = "";
        /** 会话的 security id（ConversationCoreInfo.security_conversation_id = 30） */
        public String secConvId = "";

        /**
         * true = 这个会话是**从本地存档挂回来的**，服务端这次没返回它。
         *
         * 典型场景：群解散了（或被踢），cmd 2006 不再给这个会话，
         * 但本地存档里有聊天记录，于是 Archive.mergeGhosts 把它补进列表。
         * 界面据此显示「已解散 · 本地存档」的标记，且不往服务端发请求。
         */
        public boolean archived;

        /** 这个会话在本地存档里有多少条消息（懒加载，0 = 没查过）。 */
        public int archivedCount;

        /**
         * 从 conversation_id 里解出对方 uid。
         * 一对一会话格式固定是 `0:1:<uidA>:<uidB>`，其中一个是自己，
         * 把 selfUid 排除掉剩下的就是对方。
         */
        public void resolvePeer(long selfUid) {
            if (conversationId == null || conversationId.isEmpty()) return;
            String[] p = conversationId.split(":");
            long a = 0, b = 0;
            if (p.length >= 4) {
                a = parseLong(p[2]);
                b = parseLong(p[3]);
            } else if (p.length == 2) {
                a = parseLong(p[0]);
                b = parseLong(p[1]);
            }
            if (a == selfUid) toUserId = b;
            else if (b == selfUid) toUserId = a;
            else if (toUserId == 0) toUserId = b != 0 ? b : a;
        }

        private static long parseLong(String s) {
            try { return Long.parseLong(s.trim()); } catch (Exception e) { return 0; }
        }

        public String typeLabel() {
            switch (type) {
                case 1: return "单聊";
                case 2: return "群聊";
                case 3: return "直播";
                case 4: return "广播";
                case 17: return "AI";
                default: return "type" + type;
            }
        }

        public String pretty() {
            StringBuilder sb = new StringBuilder();
            sb.append('[').append(typeLabel()).append("] ");
            if (!alias.isEmpty()) sb.append(alias);
            else if (type == 2 && !groupName.isEmpty()) sb.append(groupName);
            else if (!name.isEmpty()) sb.append(name);
            else if (type == 2) {
                sb.append("群");
                if (members > 0) sb.append(members).append("人");
                if (shortId != 0) {
                    String sid = String.valueOf(shortId);
                    sb.append(" #").append(sid.substring(0, Math.min(6, sid.length())));
                }
            }
            else sb.append(toUserId == 0 ? "?" : String.valueOf(toUserId));
            if (type == 1 && !lastText.isEmpty()) {
                String t = lastText;
                int i = t.indexOf("\"text\":\"");
                if (i >= 0) {
                    int j = t.indexOf('"', i + 8);
                    if (j > i) t = t.substring(i + 8, j);
                }
                if (t.length() > 16) t = t.substring(0, 16) + "…";
                sb.append(lastFromMe ? " «我: " : " »").append(t);
            }
            if (badge > 0) sb.append("  (").append(badge).append(")");
            return sb.toString();
        }

        /** 选中后显示在下方，带完整 id 方便核对 */
        public String detail() {
            StringBuilder sb = new StringBuilder(pretty());
            sb.append("\n类型 = ").append(typeLabel()).append(" (type=").append(type).append(')');
            sb.append("\nconversation_id = ").append(conversationId);
            sb.append("\nshort_id = ").append(shortId);
            sb.append(ticket.isEmpty() ? "" : "   ticket = ✓");
            if (type == 1) sb.append("\n对方 uid = ").append(toUserId == 0 ? "?" : String.valueOf(toUserId));
            if (type == 2) sb.append("\n成员数 = ").append(members);
            if (!groupName.isEmpty()) sb.append("\n群名 = ").append(groupName);
            if (!name.isEmpty()) sb.append("\n会话名 = ").append(name);
            if (!secUid.isEmpty()) sb.append("\nsec_uid = ").append(secUid);
            return sb.toString();
        }

        /** 下拉框直接显示这个，保证「看到的」和「发到的」是同一个对象 */
        @Override
        public String toString() { return pretty(); }
    }

    /** 最近一次请求的原始诊断信息 */
    public String lastDiag = "";
    /** 上一次 cmd 301 响应里服务端明确给的 has_more（field 3） */
    public boolean lastHistoryHasMore = false;
    /** 上一次全局流响应的原始字节数（诊断 / 调 inbox_type 用） */
    public static int lastGlobalLen = 0;
    /**
     * 记住「每种 con_type 上一次哪个组合返回过数据」。
     * 网格有 8 个组合，每次 refresh 全跑一遍就是 8 × 64KB = 512KB，
     * 而实际上每个 con_type 只需要一个能用的组合。
     */
    private final java.util.HashMap<Integer, int[]> convHint = new java.util.HashMap<Integer, int[]>();

    public java.util.List<Conv> listConversations() throws Exception {
        int[] inboxes = {1, 0};
        /*
         * 先试 con_type = 0（= 不限制，单聊群聊一次全给）。
         *
         * 这个字段以前固定 {1, 2}，于是单聊拉一遍、群聊再拉一遍，两次结果
         * 顺序拼起来就是「所有单聊在前、所有群聊在后」—— 不管服务端各自
         * 内部多有序，合并后的整体顺序都不可能是按时间的。这才是用户反复
         * 说「会话还是没按时间排」的真正原因。
         * 0 能返回全部就一次搞定，服务端给的顺序直接就是全局顺序；
         * 不行再退回 {1, 2} 两个列表按时间交错合并。
         */
        /*
         * ===== 只用 1（单聊）和 2（群聊），不用 0 =====
         *
         * 注释里原来写「0 = 不限制，单聊群聊一次全给」，实测是错的：
         * con_type=0 只返回单聊，群聊一个都不给。
         * 而下面那句 `if (conType == 0 && merged.size() > 0) break;` 一命中就跳出，
         * 于是群聊压根没拉 —— 这正是「只拉了一部分会话」的主因。
         *
         * 实测（真账号）：con_type=0 回来 24 条全是单聊，4 个群一个没有；
         * 分开拉之后单聊 20+、群聊 4+，才是完整的。
         * 所以这里固定 {1, 2}，代价是多一次请求，换来的是不漏会话。
         */
        int[] conTypes = {1, 2};
        /*
         * SortType 枚举的 value（smali47/X/1WKn.smali 的 <clinit>）：
         *   1 = JOIN_TIME（入群时间）
         *   2 = CREATED_TIME
         *   3 = GROUP_NAME
         *   4 = ACTIVE_TIME（最近活跃）← 要的就是这个
         *
         * 以前写 {1, 4}，而下面只要有一个组合拿到数据就 break
         * （"这一类已经拿到数据，别再试剩下的组合"），sort=1 一命中
         * 就再也不试 sort=4 —— 客户端拿到的永远是「按入群时间」排的列表，
         * 用户看到的就是「根本没按时间排」。把 ACTIVE_TIME 顶到第一位，
         * 让服务端直接按最近活跃时间倒序给。
         */
        int[] sorts = {4, 1};
        StringBuilder diag = new StringBuilder();
        java.util.LinkedHashMap<String, Conv> merged = new java.util.LinkedHashMap<>();
        for (int conType : conTypes) {
            // 有记忆就直接用记下的那个组合，命中非空就跳过这一类的其余组合
            int[] hint = convHint.get(Integer.valueOf(conType));
            int hInbox = hint == null ? -1 : hint[0];
            int hSort = hint == null ? -1 : hint[1];
            int goodInbox = -1, goodSort = -1;
            for (int inbox : inboxes) {
                for (int sort : sorts) {
                    /*
                     * ===== 翻页 =====
                     *
                     * 以前这里 limit 写死 20、cursor 永远 0，而且**只拉一次**，
                     * 于是会话多的账号只能看到最近活跃的前 20 个 ——
                     * 用户看到的「只拉了一部分会话」就是这么来的（实测 24 个，
                     * 20 个单聊 + 4 个群，而账号实际远不止这些）。
                     *
                     * 现在：limit 提到 100（服务端一般按这个收），
                     * 然后按响应里的 has_more / next_cursor 一直翻到底，
                     * 上限 20 页（2000 个会话）兜住极端情况，别把手机流量吃光。
                     *
                     * 翻页字段（ConversationListResponseBody 的常见布局）：
                     *   1 repeated ConversationInfoV2
                     *   2 next_cursor
                     *   3 has_more
                     * 服务端不同版本可能只给 cursor 不给 has_more，
                     * 所以判定条件是「has_more 为真 或 cursor 变了 或 本页有数据」，
                     * 三者都不满足才停，避免死循环。
                     */
                    int n = 0;
                    long cursor = 0;   // 实测：服务端不吃 cursor，恒为 0
                    String tag = "inbox=" + inbox + " con=" + conType + " sort=" + sort;
                    for (int page = 0; page < 1; page++) {
                    Pb.W req = new Pb.W();
                    req.vintForce(1, sort);
                    req.vintForce(2, cursor);  // cursor：第一页 0，之后用服务端给的
                    req.vintForce(3, conType); // 1=单聊 2=群聊，两种都要拉，不能命中一个就停
                    /*
                     * limit 必须 <= 50。
                     *
                     * 实测（真账号，2026-11-24）：
                     *   limit=10 → 10 条
                     *   limit=20 → 20 条
                     *   limit=30 → 30 条
                     *   limit=50 → 50 条    ← 上限
                     *   limit=51 → 0 条（status_code 仍是 0、msg 仍是 OK，body 只有 4 字节）
                     *   limit=100 → 0 条（同上）
                     *
                     * 这就是 README 里写的「limit 上限 50，超了静默空」。
                     * 上一版我把它改成 100 想多拿点，结果整个接口返回空壳，
                     * 界面就成了「会话列表为空（token 可能失效）」。
                     */
                    req.vintForce(4, 50);
                    req.vintForce(8, 1);      // with_cold = true（手机端建的会话在 web 上属于冷会话）
                    Pb.W body = new Pb.W();
                    body.sub(2006, req);
                    Resp r = post("v1/conversation/list",
                            buildRequest(CMD_GET_CONV_LIST, body, inbox));
                    int pageN = 0;
                    long nextCursor = -1;
                    boolean hasMore = false;
                    if (r.body != null) {
                        java.util.List<Pb.F> fs = Pb.parse(r.body);
                        Pb.F lb = Pb.first(fs, 2006);
                        if (lb != null) {
                            /*
                             * 先读翻页字段，再遍历这一页的会话。
                             *
                             * 注意 has_more 在有的版本里是 field 3、有的是 field 4，
                             * next_cursor 同理 —— 所以两个都读，取到非零的那个。
                             * 读不到就靠「本页有没有数据」来推。
                             */
                            long c2 = Pb.num(lb.msg(), 2);
                            long c4 = Pb.num(lb.msg(), 4);
                            nextCursor = c2 > 0 ? c2 : c4;
                            hasMore = Pb.num(lb.msg(), 3) != 0 || Pb.num(lb.msg(), 5) != 0;
                            for (Pb.F item : Pb.all(lb.msg(), 1)) {
                                java.util.List<Pb.F> c = item.msg();
                                Conv cv = new Conv();
                                cv.conversationId = Pb.str(c, 1);
                                cv.shortId = Pb.num(c, 2);
                                cv.type = (int) Pb.num(c, 3);
                                cv.ticket = Pb.str(c, 4);
                                cv.badge = (int) Pb.num(c, 10);
                                cv.members = (int) Pb.num(c, 7);
                                cv.inboxType = (int) Pb.num(c, 9);
                                Pb.F ci = Pb.first(c, 50);
                                if (ci != null) {
                                    String freshName = Pb.str(ci.msg(), 5);
                                    if (!freshName.isEmpty()) cv.name = freshName;
                                    /*
                                     * 顺手把 create_time 也取出来（ConversationCoreInfo field 18）。
                                     * 以前只取了 name —— 于是「群创建时间」全是 0，
                                     * 资料卡上只能显示「拿不到」。
                                     *
                                     * 实测（2026-11-18，真账号 5 个群）：
                                     *   群 6672657342376444429  ct=1553599103  2019-03-26
                                     *   群 7604512787024429595  ct=1770563616  2026-02-08
                                     *   群 7664870892438258234  ct=1784616831  2026-07-21
                                     *   群 7671784292565008948  ct=1786226494  2026-08-09
                                     *   群 7672661217445413426  ct=1786430658  2026-08-11
                                     * 私聊 50/50 也都有值（= 建立会话/首次私信时间）。
                                     *
                                     * 也就是说根本不用另发 cmd 901：
                                     * get_core_info 现在返回 50 字节空壳
                                     * {"BaseResp":{},"Header":{},"Method":0,"Service":0}，
                                     * 这条路已经废了，字段就在 list 里现成的。
                                     */
                                    long cvct = Pb.num(ci.msg(), 18);
                                    if (cvct > 0) cv.createTime = cvct;
                                    long own = Pb.num(ci.msg(), 12);
                                    if (own > 0) cv.ownerUid = own;
                                }
                                // 会话的「最近消息时间」不在 ConversationInfoV2 的标量字段里，
                                // 而是随会话一起下发的 messages（field 50，repeated MessageBody）。
                                // 以前从来没给 cv.lastTime 赋过值，全是 0，
                                // 排序就退化成了按 conversationId 字典序 —— 用户看到的就是「没按时间排」。
                                // 注意这里的字段号是十进制：上面 Pb.first(c, 50) 用的 50 = 0x32 = conversation_core_info；
                                // messages 是 0x50 = 十进制 80。
                                for (Pb.F mm : Pb.all(c, 80)) {
                                    java.util.List<Pb.F> mb2 = mm.msg();
                                    long ct = Pb.num(mb2, 10);   // MessageBody field 10 = create_time
                                    if (ct > cv.lastTime) {
                                        cv.lastTime = ct;
                                        String tx = Pb.str(mb2, 8);
                                        if (tx != null && !tx.isEmpty()) cv.lastText = tx;
                                        long snd = Pb.num(mb2, 7);
                                        if (snd != 0) cv.lastFromMe = snd == selfUid();
                                    }
                                }
                                if (cv.lastTime == 0 && ci != null) {
                                    cv.lastTime = Pb.num(ci.msg(), 18);   // ConversationCoreInfo field 18 = create_time
                                }
                                // 再兜一层：会话自带 last_message_indexv2（0x34=52）不是时间，
                                // 但 ConversationInfoV2 的 0x46(70) conv_unread_union 里带 last_message_time；
                                // 都拿不到就退回「本地已有的旧值」，至少不会把顺序打乱成 0。
                                if (cv.lastTime == 0) cv.lastTime = lastTimeCache(cv.conversationId);
                                Pb.F ui = Pb.first(c, 20);
                                if (ui != null) cv.toUserId = Pb.num(ui.msg(), 1);
                                /*
                                 * 单聊：把这次解析到的名字存进持久化昵称表。
                                 * 会话列表每次刷新都新建 Conv、name 从接口取；接口某次返回空，
                                 * cv.name 就是空、列表退回 uid。存一份到 SP 后，displayName()
                                 * 在 name 空时能读回来，名字就不会「明明看过又变回 uid」。
                                 * 群聊有 groupName 兜底，不用存。
                                 */
                                if (cv.type != 2 && cv.toUserId != 0 && cv.name != null && !cv.name.isEmpty()) {
                                    AppState.putName(String.valueOf(cv.toUserId), AppState.cleanName(cv.name));
                                }
                                // sec_uid 在 Participant 的 field 5，优先 user_info，其次 first_page_participants
                                if (ui != null) cv.secUid = Pb.str(ui.msg(), 5);
                                if (cv.secUid.isEmpty()) {
                                    Pb.F pp = Pb.first(c, 6);
                                    if (pp != null) {
                                        for (Pb.F part : Pb.all(pp.msg(), 1)) {
                                            String su = Pb.str(part.msg(), 5);
                                            long uidOf = Pb.num(part.msg(), 1);
                                            // 参与者里有一个是我自己：他的 sec_uid 就是我的
                                            if (!su.isEmpty() && uidOf != 0 && uidOf == selfUid()) {
                                                selfSecUid = su;
                                                continue;
                                            }
                                            if (!su.isEmpty() && (cv.toUserId == 0 || uidOf != selfUid())) {
                                                cv.secUid = su;
                                                if (cv.toUserId == 0) cv.toUserId = uidOf;
                                            }
                                        }
                                    }
                                }
                                // 关键：从 conversation_id 里解出对方 uid
                                cv.resolvePeer(selfUid());
                                if (cv.type == 2 && ci != null) {
                                    String icon = Pb.str(ci.msg(), 7);
                                    if (!icon.isEmpty()) cv.avatar = icon;
                                }
                                /*
                                 * 54 = ConversationInfoV2.security_conversation_id
                                 * （adapter smali47/X/1WKy.smali 的 const/16 v1, 0x36）。
                                 * 会话列表这条路径上服务端有时会下发，先收着；
                                 * cmd 901 那条（CoreInfo 的 0x1e = 30）经常不下发。
                                 */
                                if (cv.secConvId == null || cv.secConvId.isEmpty()) {
                                    String sc2 = Pb.str(c, 54);
                                    if (!sc2.isEmpty()) cv.secConvId = sc2;
                                }
                                // 服务端 badge 先当初始值，hydrateConvUnread 再用 cmd 2030 校正
                                cv.unread = cv.badge;
                                /*
                                 * 排序值 = max(最后更新时间, 草稿时间) + (置顶 ? 10^13 : 0)
                                 * （README6 ③ 抄的官方 generateConversationSortOrder）。
                                 * 草稿我们拿不到，就按最后消息时间算；置顶服务端会先把
                                 * 置顶会话排在前面，这里再加固一层，保证置顶永远在最上。
                                 */
                                cv.sortTime = cv.lastTime + (cv.stickTop ? 10000000000000L : 0L);
                                rememberLastTime(cv.conversationId, cv.lastTime);
                                if (!merged.containsKey(cv.conversationId)) {
                                    merged.put(cv.conversationId, cv);
                                    if (n == 0) this.inboxType = inbox;
                                    n++;
                                }
                                pageN++;
                            }
                        }
                    }
                    /*
                     * 没有翻页。
                     *
                     * 实测结论（2026-11-24，真账号）：
                     *   · 响应顶层 field 2 恒为 1（不是 cursor）
                     *   · 响应顶层 field 3 = 本页实际条数（50 / 4），不是 has_more
                     *   · 把 field2 或 field5 当 cursor 传回去，返回的还是同一批
                     *   · 所以服务端**不支持 cursor 翻页**，一次最多给 50 个
                     *
                     * 想多拿只能换 sort 值碰运气：不同 sort 下服务端返回的
                     * 「前 50 个」未必是同一批，按 conversationId 合并后能多凑一些。
                     * 这是能做的极限了 —— 真要全量得走 200（get_by_user）那条路。
                     */
                    if (r.statusCode != 0) {
                        diag.append(tag).append(" → status=").append(r.statusCode)
                            .append(" desc=").append(r.errorDesc).append('\n');
                    }
                    }   // ← 单页结束（不再翻页）

                    if (n > 0 && goodInbox < 0) {
                        goodInbox = inbox;
                        goodSort = sort;
                    }
                    diag.append(tag).append(" 累计=").append(n).append(" 条\n");
                }
                // 不再「拿到数据就 break」：不同 inbox/sort 的组合返回的前 50 个
                // 不是同一批，全部合并才能尽量拿全。
            }
            if (goodInbox >= 0) {
                convHint.put(Integer.valueOf(conType), new int[]{goodInbox, goodSort});
            }
            /*
             * 以前这里有一句「con_type=0 已经把两种都拿到了就别再拉」，
             * 但 0 根本不给群聊，导致群聊永远缺失。现在固定按 {1, 2} 分别拉，
             * 不需要提前退出。
             */
        }
        /*
         * 用消息流补全会话。
         *
         * 2006 一次最多 50 个且不支持翻页（实测），会话多的账号必然缺。
         * 200（get_by_user）能覆盖更多，借它把缺的补出来。
         * 只补 conversationId 这些基本字段，昵称头像等 hydrateConvTimes /
         * fillAllNames 会再补一轮。
         */
        try {
            java.util.Set<String> have = new java.util.HashSet<String>(merged.keySet());
            java.util.List<Conv> extra = fillConvsFromMessages(have);
            for (Conv cv : extra) {
                if (!merged.containsKey(cv.conversationId)) {
                    merged.put(cv.conversationId, cv);
                }
            }
        } catch (Throwable e) {
            diag.append("补全会话失败：").append(e).append('\n');
        }
        /*
         * 再走 cmd 200 v1/message/get_by_user 按游标翻历史消息补会话：
         * 12048 首屏只给最近一批，200 能往回翻，覆盖到更多老会话。
         */
        try {
            java.util.Set<String> have2 = new java.util.HashSet<String>(merged.keySet());
            java.util.List<Conv> extra2 = fillConvsFromUserHistory(have2);
            for (Conv cv : extra2) {
                if (!merged.containsKey(cv.conversationId)) {
                    merged.put(cv.conversationId, cv);
                }
            }
        } catch (Throwable e) {
            diag.append("200 补全会话失败：").append(e).append('\n');
        }

        /*
         * 拉黑过的会话不再出现在列表里。
         *
         * 服务端拉黑只是「收不到新消息」，会话本身还会跟着 list 回来；
         * 用户要的是「拉黑了就别让我看见」，所以这里按本地黑名单过滤一道。
         * 黑名单同时管两件事：不显示 + 代聊不回应（AutoReply 那边有 isBlack 判断）。
         */
        java.util.List<Conv> out = new java.util.ArrayList<>();
        int blocked = 0;
        for (Conv cv : merged.values()) {
            if (com.douyin.im.AppState.isBlack(cv.conversationId)) { blocked++; continue; }
            out.add(cv);
        }
        if (blocked > 0) diag.append("按黑名单过滤掉 ").append(blocked).append(" 个\n");
        diag.append("合并后共 ").append(out.size()).append(" 个会话\n");
        lastDiag = diag.toString();
        return out;
    }

    /**
     * 从消息流里补全会话列表。
     *
     * 为什么需要这个：
     *   `cmd 2006 conversation/list` 一次最多给 50 个会话（limit 硬上限 50，
     *   51 就静默返回空 body），而且**服务端不支持 cursor 翻页** ——
     *   实测把响应的 field2 / field5 当 cursor 传回去，回来的还是同一批。
     *   所以会话超过 50 个的账号，列表永远缺一截。
     *
     *   `cmd 200 get_by_user` 是「首屏全量消息」，每个会话至少带一条消息，
     *   实测同一个账号能覆盖 75 个会话，比 2006 多得多。
     *   这里就借它把 2006 没给到的会话补出来 —— 只有 conversationId / shortId /
     *   conversationType，昵称头像这些等 hydrate 再补。
     *
     * @param known 已有的会话 id 集合，用来判断哪些是新的
     */
    public java.util.List<Conv> fillConvsFromMessages(java.util.Set<String> known) {
        java.util.List<Conv> out = new java.util.ArrayList<Conv>();
        if (known == null) known = new java.util.HashSet<String>();
        try {
            java.util.List<Msg> msgs = fetchAllMessages(0L, 50);
            if (msgs == null || msgs.isEmpty()) return out;
            java.util.LinkedHashMap<String, Conv> fresh = new java.util.LinkedHashMap<String, Conv>();
            long me = selfUid();
            for (Msg m : msgs) {
                if (m == null) continue;
                String cid = m.conversationId;
                if (cid == null || cid.isEmpty()) continue;
                if (known.contains(cid) || fresh.containsKey(cid)) continue;
                Conv cv = new Conv();
                cv.conversationId = cid;
                cv.shortId = m.shortId;
                cv.type = m.conversationType == 0 ? convTypeOf(cid) : m.conversationType;
                cv.inboxType = this.inboxType;
                cv.lastTime = m.createTime;
                cv.sortTime = cv.lastTime;
                cv.resolvePeer(me);
                cv.lastFromMe = (m.sender == me);
                fresh.put(cid, cv);
                out.add(cv);
            }
            if (!out.isEmpty()) {
                LogStore.add("conv: 2006 只给了 " + known.size()
                        + " 个，从消息流又补了 " + out.size() + " 个会话");
            }
        } catch (Throwable e) {
            LogStore.add("conv: 从消息流补全会话失败：" + e);
        }
        return out;
    }

    /**
     * 用 cmd 200（v1/message/get_by_user）按游标翻历史消息补全会话。
     *
     * 2006 一次最多 50 个、服务端还不认 cursor，会话多的账号必然缺；
     * 12048 首屏也只给最近一批。200 能一页页往回翻，
     * 把旧会话（每个会话至少有一条消息）翻出来建档。
     */
    public java.util.List<Conv> fillConvsFromUserHistory(java.util.Set<String> known) {
        java.util.List<Conv> out = new java.util.ArrayList<Conv>();
        if (known == null) known = new java.util.HashSet<String>();
        try {
            java.util.LinkedHashMap<String, Conv> fresh = new java.util.LinkedHashMap<String, Conv>();
            long me = selfUid();
            long cursor = 0;
            java.util.HashSet<Long> seenMsg = new java.util.HashSet<Long>();
            for (int round = 0; round < 12; round++) {
                Pb.W inner = new Pb.W();
                inner.vintForce(1, cursor);
                inner.vintForce(2, 50);
                Pb.W body = new Pb.W();
                body.sub(200, inner);
                Resp r = post("v1/message/get_by_user", buildRequest(200, body));
                if (r.body == null) break;
                Pb.F hb = Pb.first(Pb.parse(r.body), 200);
                if (hb == null) break;
                java.util.List<Pb.F> h = hb.msg();
                long newCur = Pb.num(h, 2);
                boolean more = Pb.num(h, 3) != 0;
                int n = 0;
                for (Pb.F item : Pb.all(h, 1)) {
                    Msg m = msgOfBody(item.msg());
                    if (m == null) continue;
                    if (m.serverMsgId != 0 && !seenMsg.add(Long.valueOf(m.serverMsgId))) continue;
                    n++;
                    String cid = m.conversationId;
                    if (cid == null || cid.isEmpty()) continue;
                    if (known.contains(cid) || fresh.containsKey(cid)) continue;
                    Conv cv = new Conv();
                    cv.conversationId = cid;
                    cv.shortId = m.shortId;
                    cv.type = m.conversationType == 0 ? convTypeOf(cid) : m.conversationType;
                    cv.inboxType = this.inboxType;
                    cv.lastTime = m.createTime;
                    cv.sortTime = cv.lastTime;
                    cv.resolvePeer(me);
                    cv.lastFromMe = (m.sender == me);
                    fresh.put(cid, cv);
                    out.add(cv);
                }
                if (n == 0 || !more || newCur <= 0 || newCur == cursor) break;
                cursor = newCur;
            }
            if (!out.isEmpty()) {
                LogStore.add("conv: 200 按历史翻页补了 " + out.size() + " 个会话");
            }
        } catch (Throwable e) {
            LogStore.add("conv: 200 翻历史补全会话失败：" + e);
        }
        return out;
    }

    /** 从 conversation_id 猜会话类型：`0:1:x:y` 是单聊，`0:2:...` 是群聊 */
    private static int convTypeOf(String cid) {
        if (cid == null) return 1;
        String[] p = cid.split(":");
        if (p.length >= 2) {
            try { return Integer.parseInt(p[1]); } catch (Throwable ignored) { }
        }
        // 纯数字 cid = 群聊（群的 short_id 就是 cid）
        return cid.indexOf(':') < 0 ? 2 : 1;
    }

    /** 会话最近活跃时间的本地缓存：服务端偶尔不给，就沿用上次拿到的值，别让它掉回 0。 */
    private static final java.util.HashMap<String, Long> LAST_TIME = new java.util.HashMap<>();

    private static long lastTimeCache(String convId) {
        if (convId == null) return 0L;
        Long v = LAST_TIME.get(convId);
        if (v != null) return v.longValue();
        /* 落盘过就直接用，别每次重启都重新拉一遍 */
        long disk = com.douyin.im.AppState.convTime(convId);
        if (disk > 0) LAST_TIME.put(convId, java.lang.Long.valueOf(disk));
        return disk;
    }

    private static void rememberLastTime(String convId, long t) {
        if (convId == null || t <= 0) return;
        Long old = LAST_TIME.get(convId);
        if (old == null || t > old.longValue()) {
            LAST_TIME.put(convId, java.lang.Long.valueOf(t));
            com.douyin.im.AppState.setConvTime(convId, t);
        }
    }

    /**
     * 给没有时间的会话补「最近一条消息的时间」。
     *
     * conversation/list 根本不下发这个标量（SortType 传 ACTIVE_TIME=4 也被服务端
     * 忽略，返回的永远是 conversation_short_id 降序 = 会话创建时间 = 加好友/进群
     * 的时间），所以「按最近聊天排」只能自己算：每个会话拉 1 条最新消息取
     * createTime。首次约 30 个会话、8 并发、每个 ~400ms，两秒左右；之后全部命中
     * 落盘缓存，一次网络都不发。
     */
    public void hydrateConvTimes(java.util.List<Conv> list) {
        if (list == null || list.isEmpty()) return;
        java.util.List<Conv> todo = new java.util.ArrayList<>();
        for (Conv cv : list) {
            if (cv == null || cv.conversationId == null) continue;
            if (cv.lastTime > 0) { rememberLastTime(cv.conversationId, cv.lastTime); continue; }
            long cached = lastTimeCache(cv.conversationId);
            if (cached > 0) { cv.lastTime = cached; continue; }
            todo.add(cv);
        }
        int total = todo.size();
        if (total == 0) return;
        final java.util.concurrent.atomic.AtomicInteger left =
                new java.util.concurrent.atomic.AtomicInteger(total);
        int threads = Math.min(8, total);
        for (int i = 0; i < threads; i++) {
            final int start = i;
            Thread t = new Thread(new Runnable() {
                public void run() {
                    for (int k = start; k < total; k += threads) {
                        Conv cv = todo.get(k);
                        try {
                            java.util.List<Msg> one = fetchMessages(
                                    cv.conversationId, cv.type == 0 ? 1 : cv.type, cv.shortId, 1);
                            if (one != null && !one.isEmpty()) {
                                Msg last = one.get(one.size() - 1);
                                long ct = last.createTime;
                                if (ct > 1 && ct < 100000000000L) ct = ct * 1000L;
                                if (ct > 0) {
                                    cv.lastTime = ct;
                                    cv.sortTime = ct + (cv.stickTop ? 10000000000000L : 0L);
                                    if (last.content != null && !last.content.isEmpty()) {
                                        cv.lastText = last.content;
                                    }
                                    cv.lastFromMe = last.sender != 0 && last.sender == selfUid();
                                    rememberLastTime(cv.conversationId, ct);
                                }
                            }
                        } catch (Throwable ignored) { }
                        left.decrementAndGet();
                    }
                }
            });
            t.setDaemon(true);
            t.start();
        }
        long deadline = System.currentTimeMillis() + 8000L;
        while (left.get() > 0 && System.currentTimeMillis() < deadline) {
            try { Thread.sleep(40L); } catch (InterruptedException e) { break; }
        }
    }

    private static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < b.length && i < 200; i++) sb.append(String.format("%02x", b[i]));
        return sb.toString();
    }

    /** 完整 hex（诊断用，最多 1500 字节）—— 用来直接看服务端到底发了哪些 field。 */
    public static String hexFull(byte[] b) {
        if (b == null) return "";
        StringBuilder sb = new StringBuilder();
        int n = Math.min(b.length, 1500);
        for (int i = 0; i < n; i++) sb.append(String.format("%02x", b[i]));
        if (b.length > n) sb.append("…(共").append(b.length).append("字节)");
        return sb.toString();
    }

    /**
     * 拉更早的历史消息。
     *
     * direction=1(OLDER) + anchor_index = 当前手里最老那条的 index_in_conversation，
     * 服务端就会从这个位置继续往前翻一页。
     */
    public java.util.List<Msg> fetchHistory(String conversationId, int conversationType,
                                            long shortId, long anchorIndex, int limit) throws Exception {
        java.util.List<Msg> out = new java.util.ArrayList<>();
        Pb.W mb = new Pb.W();
        mb.str(1, conversationId);
        mb.vintForce(2, conversationType);
        if (shortId != 0) mb.vintForce(3, shortId);
        mb.vintForce(4, 1);                 // Direction.OLDER
        if (anchorIndex > 0) mb.vintForce(5, anchorIndex);
        mb.vintForce(6, limit);
        Pb.W body = new Pb.W();
        body.sub(301, mb);
        Resp r = post("v1/message/get_by_conversation", buildRequest(301, body));
        lastDiag = r.raw;
        if (r.body == null) return out;
        Pb.F hb = Pb.first(Pb.parse(r.body), 301);
        if (hb == null) return out;
        lastHistoryHasMore = Pb.num(hb.msg(), 3) != 0;
        for (Pb.F item : Pb.all(hb.msg(), 1)) {
            java.util.List<Pb.F> m = item.msg();
            Msg g = new Msg();
            g.serverMsgId = Pb.num(m, 3);
            g.messageType = (int) Pb.num(m, 6);
            g.sender = Pb.num(m, 7);
            g.content = Pb.str(m, 8);
            g.createTime = Pb.num(m, 10);
            g.status = (int) Pb.num(m, 12);
            g.conversationId = Pb.str(m, 1);
            g.conversationType = (int) Pb.num(m, 2);
            g.shortId = Pb.num(m, 5);
            g.indexInConv = Pb.num(m, 4);
            applyExt(g, m);
            readRef(g, m);
            applyKeep(g);
            rememberLocalMessage(g);
            out.add(g);
        }
        return out;
    }

    // ---------------------------------------------------------------- 昵称

    /**
     * 用 web 接口批量查昵称：GET /aweme/v1/web/im/user/info/?sec_user_ids=[...]
     * 需要登录 cookie。返回 sec_uid → 昵称；失败返回空 map。
     */
    public java.util.Map<String, String> fetchNicknames(java.util.List<String> secUids) {
        java.util.Map<String, String> out = new java.util.HashMap<>();
        if (secUids == null || secUids.isEmpty()) return out;
        StringBuilder arr = new StringBuilder("[");
        for (int i = 0; i < secUids.size(); i++) {
            if (i > 0) arr.append(',');
            arr.append('"').append(secUids.get(i)).append('"');
        }
        arr.append(']');
        try {
            String q = java.net.URLEncoder.encode(arr.toString(), "UTF-8");
            String url = "https://www.douyin.com/aweme/v1/web/im/user/info/?sec_user_ids=" + q
                    + "&device_platform=webapp&aid=6383&channel=channel_pc_web";
            HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
            c.setRequestMethod("GET");
            c.setConnectTimeout(12000);
            c.setReadTimeout(12000);
            c.setRequestProperty("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36");
            c.setRequestProperty("Referer", "https://www.douyin.com/chat");
            if (!cookie.isEmpty()) c.setRequestProperty("Cookie", cookie);
            byte[] data = readAll(c.getResponseCode() >= 400 ? c.getErrorStream() : c.getInputStream());
            String body = new String(data, StandardCharsets.UTF_8);
            lastNickRaw = body.length() > 600 ? body.substring(0, 600) + "…" : body;
            // 极简 JSON 抓取：按 sec_uid / nickname 成对出现抓
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("\"sec_uid\"\\s*:\\s*\"([^\"]*)\"[\\s\\S]{0,400}?\"nickname\"\\s*:\\s*\"([^\"]*)\"")
                    .matcher(body);
            while (m.find()) out.put(m.group(1), m.group(2));
            if (out.isEmpty()) {
                // 兜底：只抓昵称，按顺序配回
                java.util.regex.Matcher m2 = java.util.regex.Pattern
                        .compile("\"nickname\"\\s*:\\s*\"([^\"]*)\"").matcher(body);
                int i = 0;
                while (m2.find() && i < secUids.size()) out.put(secUids.get(i++), m2.group(1));
            }
        } catch (Exception e) {
            lastNickRaw = "nickname err: " + e;
        }
        return out;
    }

    public String lastNickRaw = "";

    /** 最近一次 cmd 901 的原始响应（hex + 字段列表），诊断用 */
    public String lastCoreRaw = "";

    /**
     * cmd 901 原始响应抓取：不解析，只把服务端真实返回的字节摊开。
     *
     * 群主(12) / 建群时间(18) 一直拿不到，光看字段号没法定案 ——
     * 有可能服务端压根没下发，也可能响应结构不是 901 → 1。
     * 这个方法把 hex 和顶层字段号直接返回，一眼就能判断。
     */
    public String rawCoreInfo(Conv cv) {
        if (cv == null || cv.conversationId == null || cv.conversationId.isEmpty()) return "no conv";
        try {
            Pb.W req = new Pb.W();
            req.str(1, cv.conversationId);
            if (cv.shortId != 0) req.vintForce(2, cv.shortId);
            req.vintForce(3, cv.type);
            Pb.W body = new Pb.W();
            body.sub(901, req);
            Resp r = post("v1/conversation/get_core_info", buildRequest(901, body, cv.inboxType));
            StringBuilder sb = new StringBuilder();
            sb.append("http=").append(r.statusCode)
              .append(" status=").append(r.statusCode)
              .append(" bodyLen=").append(r.body == null ? 0 : r.body.length)
              .append("\nhex=").append(hexFull(r.body));
            // 顶层字段
            java.util.List<Pb.F> top = Pb.parse(r.body);
            sb.append("\ntop=[");
            for (int i = 0; i < top.size(); i++) {
                Pb.F f = top.get(i);
                if (i > 0) sb.append(',');
                sb.append(f.field);
                if (f.wireType == Pb.WT_VARINT) sb.append('=').append(f.v);
                else if (f.wireType == Pb.WT_LEN) sb.append(":len").append(f.b == null ? 0 : f.b.length);
            }
            sb.append(']');
            // 逐层展开 901 → 1
            Pb.F hb = Pb.first(top, 901);
            java.util.List<Pb.F> lv1 = hb == null ? top : hb.msg();
            sb.append("\nlv1(901内)=[");
            for (Pb.F f : lv1) {
                sb.append(f.field);
                if (f.wireType == Pb.WT_VARINT) sb.append('=').append(f.v);
                else if (f.wireType == Pb.WT_LEN) sb.append(":len").append(f.b == null ? 0 : f.b.length);
                sb.append(' ');
            }
            sb.append(']');
            Pb.F core = Pb.first(lv1, 1);
            if (core != null) {
                sb.append("\nlv2(coreInfo)=[");
                for (Pb.F f : core.msg()) {
                    sb.append(f.field);
                    if (f.wireType == Pb.WT_VARINT) sb.append('=').append(f.v);
                    else if (f.wireType == Pb.WT_LEN) {
                        String sv = f.s();
                        boolean printable = sv.length() > 0;
                        for (int k = 0; k < sv.length() && printable; k++) {
                            char ch = sv.charAt(k);
                            if (ch < 0x20 || ch == 0x7f) printable = false;
                        }
                        sb.append(printable && sv.length() < 120 ? "=\"" + sv + "\"" : ":len" + f.b.length);
                    }
                    sb.append(' ');
                }
                sb.append(']');
            }
            lastCoreRaw = sb.toString();
            return lastCoreRaw;
        } catch (Exception e) {
            lastCoreRaw = "err " + e;
            return lastCoreRaw;
        }
    }

    /**
     * 我自己的 uid。
     *
     * 以前只认构造参数 deviceId（登录时抓到的那个串），一旦它不是纯数字就返回 0；
     * 返回 0 的后果很隐蔽：fetchParticipants0 里 `if (uidOf == selfUid()) continue;`
     * 永远不成立，服务端又把「我」排在参与者第一位，于是每个群都把
     * 「我自己的 sec_uid」当成群成员的 sec_uid 存了进去 ——
     * 五个群看到的是同一个 MS4wLjABAAAAVtrz... 就是这个原因。
     */
    private long selfUid() {
        return com.douyin.im.Self.uid();
    }

    /** 尽量把昵称填上；失败不影响列表 */
    private void fillNicknames(java.util.List<Conv> list) {
        if (list.isEmpty()) return;
        java.util.List<String> secs = new java.util.ArrayList<>();
        for (Conv c : list) if (!c.secUid.isEmpty() && c.name.isEmpty()) secs.add(c.secUid);
        if (secs.isEmpty()) return;
        java.util.Map<String, String> m = fetchNicknames(secs);
        if (m.isEmpty()) return;
        for (Conv c : list) {
            String n = m.get(c.secUid);
            if (n != null && !n.isEmpty()) c.name = n;
        }
    }

    /**
     * 按对方 uid 建（或取回）一对一会话。返回的 Conv 里带 conversation_id / short_id / ticket，
     * 拿到就能直接发消息，不依赖会话列表。
     */
    public Conv createConversation(long toUserId) throws Exception {
        Pb.W cb = new Pb.W();
        cb.vintForce(1, 1);              // ConversationType.ONE_TO_ONE_CHAT
        cb.vintForce(2, toUserId);       // participants
        cb.vintForce(3, 1);              // persistent = true
        cb.str(4, newClientMsgId());     // idempotent_id
        Pb.W body = new Pb.W();
        body.sub(609, cb);
        Resp r = post("v2/conversation/create", buildRequest(CMD_CREATE_CONV, body));
        lastDiag = "create " + r.raw + " bodyLen=" + (r.body == null ? 0 : r.body.length)
                + (r.body != null && r.body.length < 400 ? " hex=" + hex(r.body) : "");
        Conv cv = new Conv();
        if (r.body == null) return cv;
        Pb.F cb2 = Pb.first(Pb.parse(r.body), 609);
        if (cb2 == null) return cv;
        java.util.List<Pb.F> c = cb2.msg();
        Pb.F conv = Pb.first(c, 1);
        if (conv == null) return cv;
        java.util.List<Pb.F> ci = conv.msg();
        cv.conversationId = Pb.str(ci, 1);
        cv.shortId = Pb.num(ci, 2);
        cv.type = (int) Pb.num(ci, 3);
        cv.ticket = Pb.str(ci, 4);
        Pb.F core = Pb.first(ci, 50);
        if (core != null) {
            String freshName = Pb.str(core.msg(), 5);
            if (!freshName.isEmpty()) cv.name = freshName;
        }
        cv.toUserId = toUserId;
        return cv;
    }

    /**
     * cmd 901：v1/conversation/get_core_info
     * 拿会话真实名字（群聊名 / 单聊备注名）。请求体：
     * 1 conversation_id / 2 conversation_short_id / 3 conversation_type
     * 响应：ResponseBody.901 → 1 conversation_core_info → 5 name
     */
    public void fillCoreInfo(Conv cv) {
        if (cv == null || cv.conversationId == null || cv.conversationId.isEmpty()) return;
        try {
            /*
             * ===== cmd 901 v1/conversation/get_core_info =====
             *
             * 请求体（网页端 protobuf 定义 /tmp/dyjs/3826.1b8f667d.js）：
             *   GetConversationCoreInfoRequestBody
             *     1 conversation_id      string
             *     2 conversation_short_id int64
             *     3 conversation_type    int32
             * 信封里用 field 901 包（网页端 uint32(7210).fork()，
             * 7210 = 901<<3|2，也就是 field=901 wiretype=2，与我们 body.sub(901,…) 同构）。
             *
             * 响应：
             *   ResponseBody.901 → GetConversationCoreInfoResponseBody
             *     1 conversation_core_info （ConversationCoreInfo）
             * ConversationCoreInfo 关心的字段（smali47/X/1WKz.smali 的 tag）：
             *     5 name / 6 desc / 7 icon / 11 ext / 12 owner / 17 creator_uid /
             *     18 create_time / 30 security_conversation_id
             */
            Pb.W req = new Pb.W();
            req.str(1, cv.conversationId);
            if (cv.shortId != 0) req.vintForce(2, cv.shortId);
            req.vintForce(3, cv.type);
            Pb.W body = new Pb.W();
            body.sub(901, req);
            Resp r = post("v1/conversation/get_core_info", buildRequest(901, body, cv.inboxType));
            if (r.body == null) return;
            java.util.List<Pb.F> top = Pb.parse(r.body);
            Pb.F hb = Pb.first(top, 901);
            java.util.List<Pb.F> inner = hb == null ? top : hb.msg();
            /*
             * 兜底：有的服务端把 core_info 直接放在 901 外面（不再包一层），
             * 所以 901 找不到或者里面没有 5/18 时，再按顶层 field 1 试一次。
             */
            Pb.F core = Pb.first(inner, 1);
            java.util.List<Pb.F> c = null;
            if (core != null) {
                java.util.List<Pb.F> t = core.msg();
                if (Pb.str(t, 5).length() > 0 || Pb.num(t, 18) > 0) c = t;
            }
            if (c == null) {
                Pb.F flat = Pb.first(top, 1);
                if (flat != null) c = flat.msg();
            }
            if (c == null) return;

            String nm = Pb.str(c, 5);
            if (!nm.isEmpty()) {
                if (cv.type == 2) cv.groupName = nm;
                if (cv.name.isEmpty() || cv.type == 2) cv.name = nm;
            }
            String desc = Pb.str(c, 6);
            if (!desc.isEmpty() && cv.name.isEmpty()) cv.name = desc;
            if (cv.type == 2) {
                String icon = Pb.str(c, 7);
                if (!icon.isEmpty()) cv.avatar = icon;
            }
            long ct = Pb.num(c, 18);                 // 群聊=建群时间，私聊=建会话时间
            if (ct > 0) cv.createTime = ct;
            long owner = Pb.num(c, 12);              // 群主 uid
            if (owner > 0) cv.ownerUid = owner;
            long creator = Pb.num(c, 17);            // 创建者 uid（兜底）
            if (cv.ownerUid == 0 && creator > 0) cv.ownerUid = creator;
            String sc = Pb.str(c, 30);               // security_conversation_id
            if (!sc.isEmpty()) cv.secConvId = sc;

            /*
             * 诊断日志：把响应里出现的所有字段号打出来。
             * 群主/建群时间拿不到时（服务端可能压根不下发 18/12），
             * 看这一行就知道到底有没有，别再靠猜。
             */
            StringBuilder fsb = new StringBuilder();
            for (Pb.F f : c) {
                if (fsb.length() > 0) fsb.append(',');
                fsb.append(f.field);
                if (f.wireType == Pb.WT_VARINT) fsb.append('=').append(f.v);
            }
            LogStore.add("sniff: core_info 901 " + cv.conversationId
                    + " fields=[" + fsb + "] name=" + (nm.isEmpty() ? "-" : nm)
                    + " create=" + cv.createTime + " owner=" + cv.ownerUid
                    + " sec=" + (cv.secConvId.isEmpty() ? "-" : cv.secConvId));
        } catch (Exception e) {
            // 忽略：拿不到名字不影响发消息
        }
    }

    /**
     * 头像批量补齐：
     *   私聊 → cmd 607 v1/profile/get_info，Profile.protrait（对，拼写就是 protrait）
     *   群聊 → ConversationCoreInfo.icon（fillCoreInfo 里已经顺带取了）
     *
     * 只对 avatar 为空的会话发请求，拿到就写回。8 并发，2 秒内能补完一屏。
     *
     * 不做「探测冷却」—— 这一条是踩过的：曾经加了一张 30 分钟的 AVATAR_TRIED 表
     * 来省流量，结果是「头像一直不出来，手动刷新也不出来」，因为在起线程之前
     * 就把整批会话标记成探过了。老版本没有这张表，头像一直是正常的。
     */
    public void hydrateConvAvatars(java.util.List<Conv> list) {
        hydrateConvAvatars(list, null);
    }

    /**
     * 带完成回调：头像全部补完后跑一次 after（通常是界面重绘）。
     *
     * 为什么要这个参数：不阻塞调用方之后，没人知道「补完了没有」。
     * 老版本靠 sleep 6 秒等，等不到就漏刷新 —— 头像拿到了但列表还是灰色的。
     * 现在由最后收尾的线程直接回调，一次不漏。
     */
    public void hydrateConvAvatars(java.util.List<Conv> list, final Runnable after) {
        if (list == null || list.isEmpty()) return;
        long nowMs = System.currentTimeMillis();
        java.util.List<Conv> todo = new java.util.ArrayList<>();
        for (Conv cv : list) {
            if (cv == null) continue;
            if (cv.conversationId == null || cv.conversationId.isEmpty()) continue;
            if (cv.type == 2) {
                /*
                 * 群聊：只要 core_info 还没跑过就必须跑一次。
                 *
                 * 以前这里的条件是「avatar 为空才查」，但群头像基本都能从
                 * 会话列表的 ConversationCoreInfo.icon(7) 直接拿到 —— 头像不为空，
                 * cmd 901 就永远不执行，于是群主(12) / 群创建时间(18) /
                 * security_conversation_id(30) 一直是空的。
                 * 用户 m16910-1/2 就是被这个短路坑的。
                 */
                if (cv.createTime <= 0 || cv.ownerUid <= 0 || cv.avatar == null || cv.avatar.isEmpty()) {
                    todo.add(cv);
                }
                continue;
            }
            if (cv.avatar != null && !cv.avatar.isEmpty()) continue;
            if (cv.toUserId <= 0) continue;
            todo.add(cv);
        }
        if (todo.isEmpty()) return;
        /*
         * 不要在这里预先写冷却表。
         *
         * 原来这里先给 todo 里每个会话打上「探过了」的时间戳，然后才起线程 ——
         * 可下面有个 6 秒的硬 deadline：网络慢一点、会话多一点，
         * 线程还没跑完就被放弃，**但那批会话已经被标记成探过了**。
         * 结果是：头像一直空着，重试又被冷却挡住，用户看到的就是
         * 「以前能拿到，现在一个头像都没有」。
         *
         * 现在改成只在「拿到头像」或「确实试过且没拿到」时记 ——
         * 也就是工作线程里逐个记，跳过的（第 30 行那种 continue）不记。
         */
        final int total = todo.size();
        int threads = Math.min(6, total);
        final java.util.concurrent.atomic.AtomicInteger left =
                new java.util.concurrent.atomic.AtomicInteger(total);
        for (int i = 0; i < threads; i++) {
            final int start = i;
            Thread t = new Thread(new Runnable() {
                public void run() {
                    for (int k = start; k < total; k += threads) {
                        Conv cv = todo.get(k);
                        try {
                            if (cv.type == 2) {
                                fillCoreInfo(cv);
                                /*
                                 * core_info 的 owner 字段号不可靠（m02557-11：
                                 * 自己建的群显示别人是群主），用参与者 role 校正。
                                 * 一个群只校正一次（30 分钟内），免得每次刷新都多打一轮请求。
                                 */
                                resolveOwnerOnce(cv);
                                /*
                                 * 群的 sec_uid 不在 core_info 里（那里只有
                                 * security_conversation_id=30，服务端基本不下发），
                                 * 得从参与者列表拿 —— 与发包页 detail() 同源。
                                 */
                                if (cv.secUid == null || cv.secUid.isEmpty()) {
                                    try {
                                        java.util.List<String> gs = fetchParticipants(cv, 2);
                                        if (gs != null && !gs.isEmpty()) cv.secUid = gs.get(0);
                                    } catch (Throwable ignored) { }
                                }
                                /*
                                 * 群主名：core_info 只给 owner 的 uid(12)，
                                 * 名字得自己查。先用本地昵称表，没有再去
                                 * profile/other（README7：必须 user_id + sec_user_id，
                                 * 但这里拿不到群主的 sec_uid，只能靠 user_id 单打，
                                 * 能出就出）。查不到就留空，UI 显示 uid。
                                 */
                                if (cv.ownerUid > 0 && (cv.ownerName == null || cv.ownerName.isEmpty())) {
                                    String nm = com.douyin.im.AppState.nameOf(String.valueOf(cv.ownerUid));
                                    if (nm != null && !nm.isEmpty() && !nm.startsWith("uid ")) {
                                        cv.ownerName = nm;
                                    } else {
                                        try {
                                            com.douyin.im.ProfileApi.PeerInfo op =
                                                    com.douyin.im.ProfileApi.peerInfo(cv.ownerUid, "",
                                                            com.douyin.im.AppState.cookie);
                                            if (op != null && op.nickname != null && !op.nickname.isEmpty()) {
                                                cv.ownerName = op.nickname;
                                            }
                                        } catch (Throwable ignored) { }
                                    }
                                }
                            } else {
                                /*
                                 * 私聊头像先走 App 的 profile/other（用户第 7 条给的
                                 * 正确方法：必须同时带 user_id + sec_user_id），
                                 * 拿不到再退回 IM 的 2015 profile/get_info。
                                 *
                                 * 之前只走 2015，一部分号（尤其是老号、sec_uid 不同步的）
                                 * 拿回来是空 —— 这就是「有些头像获取不了」。
                                 */
                                String u = "";
                                try {
                                    String sec = cv.secUid == null ? "" : cv.secUid;
                                    com.douyin.im.ProfileApi.PeerInfo pi =
                                            com.douyin.im.ProfileApi.peerInfo(cv.toUserId, sec,
                                                    com.douyin.im.AppState.cookie);
                                    if (pi != null) {
                                        if (pi.avatar != null && !pi.avatar.isEmpty()) u = pi.avatar;
                                        if (sec.isEmpty() && pi.secUid != null && !pi.secUid.isEmpty()) {
                                            cv.secUid = pi.secUid;   // 顺手把 sec_uid 补上
                                        }
                                    }
                                } catch (Throwable ignored) { }
                                if (u.isEmpty()) u = fetchAvatarUrl(cv.toUserId);
                                /*
                                 * App 端两条都拿不到时退到 Web 端。
                                 *
                                 * 实测（2026-12-10）：App 端 profile/other 现在
                                 * 回 HTTP 200 但 body 为空，而 Web 端还在给
                                 * avatar_larger.url_list。头像一直出不来，根子在这里 ——
                                 * 光加冷却、改刷新时机都治不了，因为请求本身没拿到东西。
                                 */
                                if (u == null || u.isEmpty()) {
                                    try {
                                        String web = com.douyin.im.ProfileApi.getUserProfileWeb(
                                                cv.toUserId, cv.secUid, com.douyin.im.AppState.cookie);
                                        int ai = web.indexOf("\"avatar_larger\"");
                                        if (ai >= 0) {
                                            int ul = web.indexOf("\"url_list\"", ai);
                                            if (ul >= 0) {
                                                int q1 = web.indexOf('"', web.indexOf('[', ul));
                                                if (q1 > 0) {
                                                    int q2 = web.indexOf('"', q1 + 1);
                                                    if (q2 > q1 + 10) {
                                                        String cand = web.substring(q1 + 1, q2)
                                                                .replace("\\/", "/");
                                                        if (cand.startsWith("http")) u = cand;
                                                    }
                                                }
                                            }
                                        }
                                    } catch (Throwable ignored) { }
                                }
                                if (u != null && !u.isEmpty()) cv.avatar = u;
                            }
                        } catch (Throwable ignored) { }
                        left.decrementAndGet();
                    }
                }
            });
            t.setDaemon(true);
            t.start();
        }
        /*
         * 不阻塞调用方，但**等最后一条线程跑完后刷新一次界面**。
         *
         * 老版本是 sleep 最多 6 秒等 left 归零，然后由调用方（cacheConvsOnce）
         * 自己 runOnUiThread 刷新。这样有两个毛病：
         *   · 6 秒到了就放弃，线程还在跑，但 caching 已被 finally 置回 false，
         *     下一轮 ticker 又起一批，两批同时打接口；
         *   · 会话多、网络慢的时候 6 秒根本不够，头像补完了界面却没收到通知，
         *     看起来就是「头像一直不出来」。
         *
         * 现在由最后收尾的那条线程负责刷新（left 减到 0 的那个），
         * 既不阻塞调用方，也不会漏刷新。
         */
        new Thread(new Runnable() {
            public void run() {
                while (left.get() > 0) {
                    try { Thread.sleep(120L); } catch (Throwable ignored) { return; }
                }
                try {
                    if (after != null) after.run();
                } catch (Throwable ignored) { }
            }
        }, "avatar-notify").start();
    }



    /**
     * cmd 607 v1/profile/get_info
     * 请求 ProfileGetInfoRequestBody：1 userid(int64) / 2 from_source(bool)
     * 响应 Profile：1 nick_name / 2 protrait(★头像) / 5 uid / 7 create_time
     */
    public String fetchAvatarUrl(long uid) {
        if (uid <= 0) return "";
        try {
            Pb.W req = new Pb.W();
            req.vintForce(1, uid);
            req.vintForce(2, 1);
            Pb.W body = new Pb.W();
            body.sub(CMD_GET_PROFILE_INFO, req);
            Resp r = post("v1/profile/get_info",
                    buildRequest(CMD_GET_PROFILE_INFO, body, 1));
            if (r.body == null) return "";
            Pb.F hb = Pb.first(Pb.parse(r.body), CMD_GET_PROFILE_INFO);
            if (hb == null) return "";
            Pb.F pf = Pb.first(hb.msg(), 1);   // ResponseBody.607 → 1 profile
            java.util.List<Pb.F> p = pf == null ? hb.msg() : pf.msg();
            String url = Pb.str(p, 2);          // protrait
            if (url.isEmpty()) url = Pb.str(p, 3);
            return url;
        } catch (Throwable e) {
            return "";
        }
    }

    /**
     * cmd 2030 v1/client/unread_count —— 服务端真实未读数。
     * 请求 MarkMsgGetUnreadCountRequestBody：
     *   2 conversation_type / 3 conversation_short_id / 4 get_total / 5 conversation_id
     * 响应 ConvUnread：1 badge_count / 2 read_badge_count
     *
     * 这个接口跟「未读上报」（cmd 2018）共用路径，靠 cmd 区分，别写错。
     */
    public int fetchUnread(Conv cv) {
        if (cv == null || cv.conversationId == null || cv.conversationId.isEmpty()) return 0;
        try {
            Pb.W req = new Pb.W();
            req.vintForce(2, cv.type);
            if (cv.shortId != 0) req.vintForce(3, cv.shortId);
            req.str(5, cv.conversationId);
            Pb.W body = new Pb.W();
            body.sub(CMD_UNREAD_COUNT, req);
            Resp r = post("v1/client/unread_count",
                    buildRequest(CMD_UNREAD_COUNT, body, cv.inboxType == 0 ? 1 : cv.inboxType));
            if (r.body == null) return 0;
            Pb.F hb = Pb.first(Pb.parse(r.body), CMD_UNREAD_COUNT);
            if (hb == null) return 0;
            Pb.F un = Pb.first(hb.msg(), 1);      // 1 = conv_unread
            java.util.List<Pb.F> u = un == null ? hb.msg() : un.msg();
            int badge = (int) Pb.num(u, 1);
            return badge < 0 ? 0 : badge;
        } catch (Throwable e) {
            return 0;
        }
    }

    /**
     * 退群：cmd 652 v1/conversation/leave
     * 请求 ConversationLeaveRequestBody{1 conversation_id / 2 conversation_short_id / 3 conversation_type}
     * 路径来自抖音前端 JS 的 cmd 表（652: "v1/conversation/leave"）。
     */
    public boolean leaveConversation(Conv cv) {
        if (cv == null || cv.conversationId == null || cv.conversationId.isEmpty()) return false;
        try {
            Pb.W req = new Pb.W();
            req.str(1, cv.conversationId);
            if (cv.shortId != 0) req.vintForce(2, cv.shortId);
            req.vintForce(3, cv.type);
            Pb.W body = new Pb.W();
            body.sub(652, req);
            Resp r = post("v1/conversation/leave", buildRequest(652, body, cv.inboxType));
            return r.body != null && r.ok();
        } catch (Throwable e) {
            return false;
        }
    }

    /**
     * 取关：/aweme/v1/commit/follow/user/，type=0 取关 / type=1 关注。
     * 需要 sec_user_id 才稳（README9：单给 user_id 会被 Argus 拦）。
     * 返回空串表示成功，否则是错误说明。
     */
    public static String unfollow(long uid, String secUid, String cookie) {
        if (uid <= 0) return "没有 uid";
        try {
            String url = "https://aweme.snssdk.com/aweme/v1/commit/follow/user/?aid=1128"
                    + "&user_id=" + uid
                    + (secUid == null || secUid.isEmpty() ? "" : "&sec_user_id=" + java.net.URLEncoder.encode(secUid, "UTF-8"))
                    + "&type=0";
            java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
            c.setRequestMethod("POST");
            c.setConnectTimeout(8000);
            c.setReadTimeout(10000);
            c.setDoOutput(true);
            c.setRequestProperty("User-Agent", UA_ANDROID);
            c.setRequestProperty("Referer", "https://www.douyin.com/");
            if (cookie != null && !cookie.isEmpty()) c.setRequestProperty("Cookie", cookie);
            c.getOutputStream().close();
            int code = c.getResponseCode();
            java.io.InputStream is = code >= 400 ? c.getErrorStream() : c.getInputStream();
            String body = is == null ? "" : new String(readAll(is), "UTF-8");
            c.disconnect();
            if (code / 100 != 2) return "http " + code + " " + briefResp(body);
            if (body.contains("\"status_code\":0")) return "";
            return briefResp(body);
        } catch (Throwable e) {
            return String.valueOf(e);
        }
    }

    /**
     * 拉黑 / 解除拉黑一个用户（私聊）。
     *
     * 为什么不用「取关」：`/aweme/v1/commit/follow/user/` 是**写操作**，
     * 抖音给它上了 Argus 签名（`x-security-argus`），而那个算法在 libc 里，
     * 纯 Java 复刻不了。没签名时服务端一律回 `status_code: 8`（空响应）——
     * 这就是用户看到的「取关谁都是 error 8」。
     * 详见工作区 douyin-im-re/README9-cookie-capability.md 第 2.2 / 315 行。
     *
     * 拉黑走的是 IM 侧的 web 接口 `/aweme/v1/im/set/chat_block/`，
     * 和 `im/user/info/` 同一类，只要 cookie + 正确 Referer 就能用，不需要 Argus。
     * 对用户来说效果也更直接：拉了黑，对方再发消息你就收不到了。
     *
     * @param toUid  对方的数字 uid（会话 id 里解出来的那个）
     * @param block  true = 拉黑，false = 解除
     * @return 空串表示成功，否则是失败原因
     */
    public static String setChatBlock(Conv cv, boolean block, String cookie) {
        if (cv == null) return "没有会话";
        try {
            /*
             * ===== 接口真身（从 smali 解出来的，不是猜的）=====
             *
             * 接口定义 `smali47/X/1Wxx.smali:425-433`：
             *
             *   @POST("/aweme/v1/im/set/chat_block/")
             *   @Headers({"Content-type:application/json;charset=UTF-8"})
             *   Observable block(@Body LX/0mvi body);
             *
             * 请求体 `smali21/X/0mvi.smali`（gson SerializedName 原文）：
             *
             *   conversation_short_id        Long
             *   conversation_type            Integer
             *   upsert_setting_biz_ext_req   List<LX/0PQw>   ← 可选扩展
             *
             * 我上一版发的是 `to_user_id=...&block_type=...` 的 form-urlencoded，
             * 参数名全错、Content-Type 也错，服务端拿到一个完全不认识的对象，
             * 处理不下去就 504 Gateway Time-out —— 那个错误码是这么来的，
             * 不是网络问题，也不是风控。
             *
             * 现在按真身发：JSON body + 两个必填字段。
             * `upsert_setting_biz_ext_req` 留空数组（它在客户端构造器里默认就是 null）。
             */
            String url = "https://www.douyin.com/aweme/v1/im/set/chat_block/"
                    + "?device_platform=webapp&aid=6383&channel=channel_pc_web";
            StringBuilder jb = new StringBuilder();
            jb.append("{");
            jb.append("\"conversation_short_id\":").append(cv.shortId);
            jb.append(",\"conversation_type\":").append(cv.type == 0 ? 1 : cv.type);
            jb.append(",\"upsert_setting_biz_ext_req\":[]");
            jb.append("}");
            String payload = jb.toString();

            HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
            c.setRequestMethod("POST");
            c.setConnectTimeout(12000);
            c.setReadTimeout(20000);
            c.setDoOutput(true);
            c.setRequestProperty("User-Agent", UA_DESKTOP);
            c.setRequestProperty("Referer", "https://www.douyin.com/chat");
            // 接口 @Headers 里写死的就是这个，少一个字都会 504
            c.setRequestProperty("Content-Type", "application/json;charset=UTF-8");
            if (cookie != null && !cookie.isEmpty()) c.setRequestProperty("Cookie", cookie);
            OutputStream o = c.getOutputStream();
            o.write(payload.getBytes(StandardCharsets.UTF_8));
            o.flush();
            o.close();
            int code = c.getResponseCode();
            InputStream is = code >= 400 ? c.getErrorStream() : c.getInputStream();
            String body = is == null ? "" : new String(readAll(is), StandardCharsets.UTF_8);
            c.disconnect();
            lastBlockRaw = "req=" + payload + " → " + (body.length() > 300
                    ? body.substring(0, 300) + "…" : body);
            if (code / 100 != 2) return "http " + code;
            if (body.contains("\"status_code\":0")) return "";
            return briefResp(body);
        } catch (Throwable e) {
            return String.valueOf(e);
        }
    }

    /** 最近一次拉黑请求的原始响应（排查用） */
    public static String lastBlockRaw = "";

    /** 群成员 sec_uid（cmd 605 v1/conversation/participants_list），用于群名兜底 */
    public java.util.List<String> fetchParticipants(Conv cv, int limit) {
        return fetchParticipants0(cv, limit);
    }

    /** 群成员的一条记录（给 astrbot 插件的 MessageMember 用）。 */
    public static final class Member {
        public long uid;
        public String secUid = "";
        public String name = "";
        /** Participant.role：0=普通成员，其它值是服务端定义的管理角色 */
        public int role;
        /** 是不是群主 */
        public boolean owner;
    }

    /**
     * 拉群成员完整信息（uid + sec_uid + 昵称 + 角色）。
     *
     * 和 {@link #fetchParticipants} 的区别：那个只收集 sec_uid 字符串（查昵称用），
     * 这个要 uid —— astrbot 的 At(qq=...) 需要数字 uid，只给 sec_uid 拼不出 @。
     *
     * 数据来源同一条接口（cmd 605 participants_list），
     * Participant 里 user_id(1) / sec_uid(5) / alias(4) / role(3) 都在，
     * 只是以前没必要同时取出来。
     *
     * 注意：接口里**没有** join_time，所以拿不到「入群时间」。
     */
    public java.util.List<Member> fetchMembers(Conv cv, int limit) {
        java.util.List<Member> out = new java.util.ArrayList<Member>();
        if (cv == null || cv.conversationId == null || cv.conversationId.isEmpty()) return out;
        try {
            Pb.W req = new Pb.W();
            req.str(1, cv.conversationId);
            if (cv.shortId != 0) req.vintForce(2, cv.shortId);
            req.vintForce(3, cv.type);
            req.vintForce(4, 0);
            req.vintForce(5, limit);
            Pb.W body = new Pb.W();
            body.sub(605, req);
            Resp r = post("v1/conversation/participants_list",
                    buildRequest(605, body, cv.inboxType));
            if (r.body == null) return out;
            Pb.F hb = Pb.first(Pb.parse(r.body), 605);
            if (hb == null) return out;
            Pb.F page = Pb.first(hb.msg(), 1);
            if (page == null) return out;

            long me = selfUid();
            for (Pb.F part : Pb.all(page.msg(), 1)) {
                java.util.List<Pb.F> pm = part.msg();
                long uid = Pb.num(pm, 1);
                if (uid == 0) continue;
                if (me > 0 && uid == me) continue;      // 自己不算
                Member m = new Member();
                m.uid = uid;
                m.secUid = Pb.str(pm, 5);
                if (m.secUid.isEmpty()) m.secUid = Pb.str(pm, 4);
                m.role = (int) Pb.num(pm, 3);
                m.owner = (cv.ownerUid > 0 && uid == cv.ownerUid);
                m.name = AppState.nameOf(String.valueOf(uid));
                if (m.name == null || m.name.isEmpty()) m.name = String.valueOf(uid);
                out.add(m);
                if (out.size() >= limit) break;
            }
        } catch (Exception ignored) { }
        return out;
    }

    /**
     * 批量刷真实未读：会话列表里的 badge_count(10) 有时是缓存值，
     * 单独问 cmd 2030 才是当前真值。只问 badge>0 的，省请求。
     */
    public void hydrateConvUnread(java.util.List<Conv> list) {
        if (list == null || list.isEmpty()) return;
        java.util.List<Conv> todo = new java.util.ArrayList<>();
        for (Conv cv : list) {
            if (cv == null || cv.badge <= 0) continue;
            if (cv.conversationId == null || cv.conversationId.isEmpty()) continue;
            todo.add(cv);
        }
        if (todo.isEmpty()) return;
        final int total = todo.size();
        int threads = Math.min(6, total);
        final java.util.concurrent.atomic.AtomicInteger left =
                new java.util.concurrent.atomic.AtomicInteger(total);
        for (int i = 0; i < threads; i++) {
            final int start = i;
            Thread t = new Thread(new Runnable() {
                public void run() {
                    for (int k = start; k < total; k += threads) {
                        Conv cv = todo.get(k);
                        try {
                            int real = fetchUnread(cv);
                            if (real >= 0) cv.unread = real;
                        } catch (Throwable ignored) { }
                        left.decrementAndGet();
                    }
                }
            });
            t.setDaemon(true);
            t.start();
        }
        long deadline = System.currentTimeMillis() + 5000L;
        while (left.get() > 0 && System.currentTimeMillis() < deadline) {
            try { Thread.sleep(40L); } catch (InterruptedException e) { break; }
        }
    }

    /**
     * cmd 605 里每个 Participant 带的 role（field 3），按 uid 记下来。
     *
     * 为什么要单独存：`ConversationCoreInfo` 里有两个 uid 字段
     * （creator_uid / owner），smali 里看得到名字、看不到 wire 号，
     * 之前把 12 当 owner、17 当 creator，结果用户自己建的群显示成别人当群主
     * （m02557-11）。Participant.role 是服务端直接给的成员角色，
     * 拿它跟 core_info 的 uid 对一下就知道谁是真群主。
     */
    private static final java.util.HashMap<Long, Long> ROLES = new java.util.HashMap<>();

    /**
     * 用参与者列表里的 role 校正群主。
     *
     * role 的数值语义在 smali 里没有常量名（Participant.DEFAULT_ROLE=0），
     * 所以不硬编码「1 是群主」：取所有 role>0 的成员里 role 最大的那个；
     * 全都一样大（或都没有 role）时不动，保留 core_info 的结论。
     * 只在「role 最大者唯一」时才覆盖 —— 宁可少显示，不要显示错人。
     */
    private static final java.util.HashMap<String, Long> OWNER_TRIED = new java.util.HashMap<>();

    /** resolveOwner 的限流壳：同一个群 30 分钟内只校正一次。 */
    public void resolveOwnerOnce(Conv cv) {
        if (cv == null || cv.conversationId == null) return;
        long now = System.currentTimeMillis();
        Long last = OWNER_TRIED.get(cv.conversationId);
        if (last != null && now - last < 1800000L) return;
        OWNER_TRIED.put(cv.conversationId, now);
        resolveOwner(cv);
    }

    public void resolveOwner(Conv cv) {
        if (cv == null || cv.type != 2) return;
        if (cv.conversationId == null || cv.conversationId.isEmpty()) return;
        try {
            ROLES.clear();
            fetchParticipants(cv, 100);
            if (ROLES.isEmpty()) return;
            long bestUid = 0, bestRole = -1;
            int bestCount = 0;
            for (java.util.Map.Entry<Long, Long> en : ROLES.entrySet()) {
                long u = en.getKey() == null ? 0L : en.getKey();
                long r = en.getValue() == null ? 0L : en.getValue();
                if (u <= 0 || r <= 0) continue;
                if (r > bestRole) { bestRole = r; bestUid = u; bestCount = 1; }
                else if (r == bestRole) { bestCount++; }
            }
            if (bestUid <= 0 || bestCount != 1) return;
            if (cv.ownerUid != bestUid) {
                LogStore.add("sniff: 群主校正 " + cv.conversationId
                        + " core_info=" + cv.ownerUid + " → role(" + bestRole + ")=" + bestUid);
                cv.ownerUid = bestUid;
                cv.ownerName = null;
            }
        } catch (Throwable ignored) { }
    }

    private java.util.List<String> fetchParticipants0(Conv cv, int limit) {
        java.util.List<String> out = new java.util.ArrayList<>();
        if (cv == null || cv.conversationId == null || cv.conversationId.isEmpty()) return out;
        try {
            /*
             * ===== cmd 605 v1/conversation/participants_list =====
             *
             * 请求（ConversationParticipantsListRequestBody）：
             *   1 conversation_id / 2 conversation_short_id / 3 conversation_type
             *   （4 cursor / 5 limit 是我们自己加的，服务端容忍）
             * 响应：ConversationParticipantsListResponseBody
             *   1 participants_page (ParticipantsPage{1 repeated Participant, 2 cursor, 3 has_more})
             *
             * Participant（/root/workspace/bx/smali47/com/bytedance/im/core/proto/Participant.smali）：
             *   1 user_id / 2 sort_order / 3 role / 4 alias / 5 sec_uid / 6 blocked /
             *   7 left_block_time / 8 ext / 9 version / 10 biz_role / 11 group_symbol /
             *   30 online_status / 40(0x28) avatar_url / 50(0x32) security_user_id
             *
             * 注意：这里**没有** join_time，所以「我入群时间」不可能从这条接口拿。
             */
            Pb.W req = new Pb.W();
            req.str(1, cv.conversationId);
            if (cv.shortId != 0) req.vintForce(2, cv.shortId);
            req.vintForce(3, cv.type);
            req.vintForce(4, 0);              // cursor
            req.vintForce(5, limit);          // limit
            Pb.W body = new Pb.W();
            body.sub(605, req);
            Resp r = post("v1/conversation/participants_list",
                    buildRequest(605, body, cv.inboxType));
            if (r.body == null) return out;
            Pb.F hb = Pb.first(Pb.parse(r.body), 605);
            if (hb == null) return out;
            Pb.F page = Pb.first(hb.msg(), 1);          // ParticipantsPage
            if (page == null) return out;
            long me = selfUid();
            StringBuilder dbg = new StringBuilder();
            for (Pb.F part : Pb.all(page.msg(), 1)) {
                java.util.List<Pb.F> pm = part.msg();
                long uidOf = Pb.num(pm, 1);
                String su = Pb.str(pm, 5);
                if (su.isEmpty()) su = Pb.str(pm, 4);
                long roleOf = Pb.num(pm, 3);          // Participant.role，0=服务端默认值
                if (roleOf > 0) ROLES.put(uidOf, roleOf);   // 留给 resolveOwner 用
                if (dbg.length() > 0) dbg.append(" | ");
                dbg.append(uidOf).append(':').append(su.isEmpty() ? "-" : su);
                if (roleOf > 0) dbg.append("(role=").append(roleOf).append(')');
                /*
                 * 跳过自己：以前只判 uidOf == selfUid()，而 selfUid() 在
                 * deviceId 不是纯数字时返回 0，结果「我」一直没被跳过，
                 * 所有群都存成我自己的 sec_uid。现在 selfUid() 已修，这里再补一层
                 * 「sec 等于 selfSecUid 也跳过」。
                 */
                if (me > 0 && uidOf == me) continue;
                if (!su.isEmpty() && !selfSecUid.isEmpty() && su.equals(selfSecUid)) continue;
                if (!su.isEmpty() && su.startsWith("MS4w")) out.add(su);
                if (out.size() >= limit) break;
            }
            LogStore.add("sniff: participants 605 " + cv.conversationId
                    + " me=" + me + " → " + (dbg.length() == 0 ? "(空)" : dbg));
        } catch (Exception ignored) { }
        return out;
    }

    /**
     * 给单聊补对方的 sec_uid。
     * conversation/list 里私聊的 sec_uid 基本是空的（只有群聊参与者带），
     * 而网页端查昵称只认 sec_uid —— 不补这一步，私聊永远只能显示 uid。
     */
    /**
     * 已经问过 participants 的会话 id。
     *
     * 每次「刷新」都对 20 个单聊逐个打 participants_list，一次 1~2KB，
     * 一轮就是 30KB；而且拿不到的会话下一轮还会再问 —— 这是刷新慢 + 流量涨的
     * 一个隐形大头。问过一次（不管有没有拿到）就记下来，30 分钟内不再问。
     */
    private static final java.util.HashMap<String, Long> PEER_SEC_TRIED = new java.util.HashMap<>();

    /**
     * 给群聊补 sec_uid。
     *
     * 群聊的 sec_uid 不在 ConversationCoreInfo 里（那里只有
     * security_conversation_id = 30，服务端基本不下发），而是在参与者列表里：
     * cmd 605 participants_list 返回的每个 Participant 都带 sec_uid(field 5)。
     * 取「不是我自己」的第一个 —— 与发包页 detail() 打印的是同一个来源。
     */
    public void fillGroupSec(java.util.List<Conv> list) {
        if (list == null) return;
        long now = System.currentTimeMillis();
        for (Conv cv : list) {
            if (cv == null || cv.type != 2) continue;
            if (cv.secUid != null && !cv.secUid.isEmpty()) continue;
            synchronized (PEER_SEC_TRIED) {
                java.lang.Long at = PEER_SEC_TRIED.get(cv.conversationId);
                if (at != null && now - at < 1800000L) continue;
                PEER_SEC_TRIED.put(cv.conversationId, java.lang.Long.valueOf(now));
            }
            try {
                java.util.List<String> got = fetchParticipants(cv, 2);
                if (got != null && !got.isEmpty()) {
                    cv.secUid = got.get(0);
                }
            } catch (Throwable ignored) { }
        }
    }

    public void fillPeerSec(java.util.List<Conv> list) {
        if (list == null) return;
        long now = System.currentTimeMillis();
        for (Conv cv : list) {
            if (cv == null || cv.type != 1) continue;
            if (cv.secUid != null && !cv.secUid.isEmpty()) continue;
            synchronized (PEER_SEC_TRIED) {
                java.lang.Long at = PEER_SEC_TRIED.get(cv.conversationId);
                if (at != null && now - at < 1800000L) continue;
                PEER_SEC_TRIED.put(cv.conversationId, java.lang.Long.valueOf(now));
            }
            try {
                java.util.List<String> got = fetchParticipants(cv, 2);
                if (got != null && !got.isEmpty()) {
                    cv.secUid = got.get(0);
                }
            } catch (Throwable ignored) { }
            if (cv.toUserId == 0) cv.resolvePeer(selfUid());
        }
    }

    /** 给会话补真实名字（全都问一次，单聊的 core_info.name 往往是空，群聊才有名字） */
    public void fillAllNames(java.util.List<Conv> list) {
        // 全部会话都补一次（原来限 20 个，排名靠后的群永远拿不到名字）
        for (Conv cv : list) {
            fillCoreInfo(cv);
        }
        // 私聊的 sec_uid 在 conversation/list 里是空的，不补这一步网页端查不了昵称，
        // 发包页/聊天页的单聊就永远只显示一串 uid。
        try { fillPeerSec(list); } catch (Throwable ignored) { }
        // 群聊的 sec_uid 同理（core_info 不下发，只能从参与者列表拿）
        try { fillGroupSec(list); } catch (Throwable ignored) { }
    }

    public static final class TicketResult {
        public boolean ok;
        public String ticket = "";
        public String raw = "";
    }

    // ---------------------------------------------------------------- 防撤回原文表

    /**
     * key = conversationId + ":" + serverMsgId，value = 原文 content
     *
     * 这张表就是「防撤回」的全部依据：服务端把撤回过的那条改写成
     * `{"recalled":true}` 之类的空壳之后，靠它把原文顶回去。
     *
     * 以前它只是个裸 HashMap —— App 一退出就全没了，重启后别人撤回过的消息
     * 照样只剩「Recall Content Hided」。现在每次写入都同步落盘到
     * {@link Archive#saveOrig}，启动时由 {@link #warmOrig} 读回来，
     * 所以重启、杀进程、甚至群解散之后，原文都还在。
     */
    private static final java.util.HashMap<String, String> ORIG = new java.util.HashMap<>();
    private static final int ORIG_MAX = 8000;

    /** 是否已经从磁盘预热过（只做一次）。 */
    private static boolean origWarmed = false;

    private static String origKey(String convId, long msgId) {
        return (convId == null ? "" : convId) + ":" + msgId;
    }

    /**
     * 从本地存档把防撤回原文表读回内存。
     *
     * 在 App 启动时调一次（MainActivity.onCreate 里）。读进来之后，
     * 老消息即使服务端只回来一个空壳，也能立刻显示原文 —— 不用等重新拉一遍
     * 完整历史（群解散了根本拉不到）。
     */
    public static void warmOrig() {
        if (origWarmed) return;
        origWarmed = true;
        try {
            java.util.Map<String, String> saved = Archive.loadOrig();
            if (saved != null && !saved.isEmpty()) {
                synchronized (ORIG) {
                    ORIG.putAll(saved);
                }
            }
        } catch (Throwable ignored) { }
    }

    /** 记一条原文（内存 + 磁盘各一份）。 */
    private static void keepOrig(String key, String content) {
        if (key == null || content == null || content.isEmpty()) return;
        synchronized (ORIG) {
            if (ORIG.size() > ORIG_MAX) {
                /*
                 * 超上限时不再整表 clear（老做法会把刚存的全丢掉），
                 * 改成先落盘、再清内存，下次用到会从磁盘重新读。
                 */
                Archive.saveOrig(ORIG);
                ORIG.clear();
            }
            ORIG.put(key, content);
        }
        Archive.saveOrigOne(key, content);
    }

    /** 这条 content 是不是「已经被撤回」的空壳 */
    public static boolean isRecalled(String content) {
        if (content == null) return false;
        String c = content.trim();
        if (c.isEmpty()) return false;
        return c.contains("\"recalled\"") || c.contains("recall_content")
                || c.contains("Recall Content Hided") || c.contains("recall_msg")
                || c.contains("\"is_recall\":true") || c.contains("\"is_recall\": true");
    }

    /**
     * 每条消息解析完都过一遍这里：
     *   - 是原文 → 记进表（只留第一次，防止后来的空壳覆盖）
     *   - 是撤回空壳 → 从表里把原文顶回来
     */
    private static void applyKeep(Msg g) {
        if (g == null || g.serverMsgId == 0) return;
        if (!origWarmed) warmOrig();
        String k = origKey(g.conversationId, g.serverMsgId);
        String known;
        synchronized (ORIG) { known = ORIG.get(k); }
        if (isRecalled(g.content)) {
            if (known != null && !known.isEmpty()) g.rawKeep = known;
            return;
        }
        boolean blank = g.content == null || g.content.trim().isEmpty()
                || "{}".equals(g.content.trim()) || "[]".equals(g.content.trim());
        if (!blank) {
            if (known == null || known.isEmpty()) {
                keepOrig(k, g.content);
            }
            g.rawKeep = g.content;
        } else if (known != null) {
            g.rawKeep = known;
        }
    }

    // ---------------------------------------------------------------- 读最近消息（发送后核对）

    public static final class Msg {
        public long serverMsgId;
        public long sender;
        public int messageType;
        public String content = "";
        public long createTime;
        public int status;
        public String conversationId = "";
        public int conversationType;
        public long shortId;
        /** MessageBody field 4：这条消息在会话里的序号，拉历史时当 anchor_index 用 */
        public long indexInConv;
        /**
         * 防撤回用的原文。
         *
         * 服务端把撤回过的消息改成 `{"recalled":true}` 这类空壳下发，原文就没了。
         * 所以每条消息第一次读到原文时就记进 ORIG 表，之后哪怕服务端只回来一个
         * 空壳，也能把原文顶回去 —— 用户要的就是「别人撤回了我也还能看见」。
         */
        public String rawKeep = "";

        /**
         * MessageBody field 18：引用信息（「引用回复」了哪一条）。
         *
         * 判定一条消息是不是引用，唯一标准是 refMsgId > 0 ——
         * `Message.smali:7944 setRefMsg` 里也是 `ref != null && ref.referenced_message_id > 0`，
         * 不满足就把 ref 置 null 并删掉 `s:sdk_ref_msg_id`。
         * 被引用那条的正文不在这个壳子里，要用 cmd 211 单独拉，见 fetchRefText()。
         */
        public long refMsgId;
        public int refMsgType;
        public int refStatus;
        public String refHint = "";
        /** 被引用那条的正文（拉到之后才填，拉不到就是空串） */
        public String refText = "";
        /** 被引用那条是谁说的，0 = 不知道 */
        public long refUid;
        /** ReferenceInfo field 5：根消息 id（引用链的起点） */
        public long refRootId;
        /** ReferenceInfo field 8/9：被引用那条在会话里的序号（id 对不上时用它反查） */
        public long refIndex;

        /**
         * 这条消息的发送者佩戴的气泡 id（MessageBody field 9 的 ext["a:chat_bubble"]）。
         *
         * 空串 = 默认气泡（ext 里根本没这个键，或者值是 0/1/-1）。
         * 见 Bubble.peerBubbleOf 与 README-others-bubble.md。
         */
        public String peerBubble = "";

        /**
         * 这条消息里「被提到的人」的原始串（ext["s:mentioned_users"] 或 content 里的 mention_users）。
         *
         * 用户 m07035-2：「别人艾特他他根本没反应」。
         * atMe() 只在 content 的 richTextInfos / mention_users / type 段里找我的 uid，
         * 而服务端有时只把被 @ 的人写在 ext 的 s:mentioned_users 里（逗号分隔）。
         * 那一类 @ 就完全看不见 —— 所以这里把 ext 里的原串也留一份，交给 atMe 一起判。
         */
        public String mentions = "";

        /** ext 里有几条键（只用于详情页排查：看到 0 就说明服务端压根没下发 ext） */
        public int extCount = 0;

        public String pretty() {
            String body = content;
            if (body.length() > 120) body = body.substring(0, 120) + "…";
            return "[" + createTime + "] sender=" + sender + " type=" + messageType + " " + body;
        }
    }

    /**
     * 从 MessageBody（读出来的字段列表）里抠 MessageBody field 18 = reference_info。
     *
     * ReferenceInfo 字段号（`smali47/X/1WJJ.smali:515-670`）：
     * 1 referenced_message_id / 2 hint / 3 ref_message_type / 4 referenced_message_status /
     * 5 root_message_id / 6 root_message_conv_index / 7 ext / 8 ref_msg_index_in_conv_v1 /
     * 9 ref_msg_index_in_conv_v2 / 10 ref_msg_invisible_in_mr_content_share。
     * referenced_message_status：0 AVAILABLE / 1 NOT_EXIST / 2 INVISIBLE / 3 RECALLED / 4 DELETED。
     */
    private static void readRef(Msg g, java.util.List<Pb.F> m) {
        Pb.F rf = Pb.first(m, 18);
        if (rf == null) return;
        java.util.List<Pb.F> r = rf.msg();
        long id = Pb.num(r, 1);
        if (id <= 0) return;             // 和客户端一样：没有 referenced_message_id 就当没引用
        g.refMsgId = id;
        g.refHint = Pb.str(r, 2);
        g.refMsgType = (int) Pb.num(r, 3);
        g.refStatus = (int) Pb.num(r, 4);
        /*
         * README4 的第 5/8/9 号字段：root_message_id 与两个 index。
         *
         * 这两个 index 是「被引用那条在会话里的序号」。当 referenced_message_id
         * 已经过期（服务端清过、或跨端 id 对不上）时，index 还能用来反查 ——
         * 301 请求的 anchor_index 直接吃它，比再猜 id 靠谱。
         */
        g.refRootId = Pb.num(r, 5);
        long i1 = Pb.num(r, 8);
        long i2 = Pb.num(r, 9);
        g.refIndex = i2 > 0 ? i2 : i1;
    }

    /**
     * README4：MessageStatus → 人话。
     * 0 AVAILABLE / 1 NOT_EXIST / 2 INVISIBLE / 3 RECALLED / 4 DELETED。
     * 只有 0 值得再去拉正文，其余直接给占位，省一次网络。
     */
    public static String refWhy(int status) {
        switch (status) {
            case 1: return "已不存在";
            case 2: return "不可见";
            case 3: return "已被撤回";
            case 4: return "已删除";
            default: return "";
        }
    }

    /** cmd 211：按 server_message_id 拉单条消息（用来取「被引用的那条」的正文）。 */
    public Msg fetchRefText(String conversationId, int conversationType, long shortId, long serverMessageId) {
        if (serverMessageId <= 0) return null;

        /*
         * 先看本地：被引用的那条十有八九就在刚才那几十条历史里。
         *
         * 以前一上来就发 cmd 211 去服务端要，而 211 的响应外面还套着
         * GetMessageByIdResponseBody 和 MessageInfo 两层，只要字段号错一位
         * 正文就是空 —— 用户看到的就是「引用的那条消息看不到内容」。
         * 本地能翻到就直接用，一条网络请求都不用发。
         */
        try {
            Msg local = findLocalMessage(conversationId, conversationType, shortId, serverMessageId);
            if (local != null && local.content != null && !local.content.isEmpty()) return local;
        } catch (Throwable ignored) { }

        try {
            Pb.W b = new Pb.W();
            b.vintForce(2, conversationType);
            if (shortId != 0) b.vintForce(3, shortId);
            b.str(4, conversationId);
            b.vintForce(5, serverMessageId);   // GetMessageByIdRequestBody field 5 = server_message_id
            Pb.W body = new Pb.W();
            body.sub(211, b);
            Resp r = post("v1/message/get_message_by_server_id", buildRequest(211, body));
            if (r.body == null) return null;
            java.util.List<Pb.F> root = Pb.parse(r.body);

            /*
             * 211 的响应结构有两种可能（不同版本 SDK / 服务端不一样）：
             *   A) ResponseBody{ 211: GetMessageByIdResponseBody{ 1: MessageInfo{1:status,2:body} } }
             *   B) ResponseBody{ 211: GetMessageByIdResponseBody{ 1: MessageBody } }（直接给）
             * 干脆把三种形状都试一遍，哪个解出来的 content 非空就用哪个。
             */
            Msg got = null;
            Pb.F hb = Pb.first(root, 211);
            if (hb != null) {
                java.util.List<Pb.F> hv = hb.msg();
                // A) 211 → 1 → 2 → MessageBody
                Pb.F info = Pb.first(hv, 1);
                if (info != null) {
                    Pb.F mb2 = Pb.first(info.msg(), 2);
                    if (mb2 != null) got = msgFromBody(mb2.msg());
                    // B) 211 → 1 → MessageBody
                    if (got == null || got.content.isEmpty()) {
                        Msg alt = msgFromBody(info.msg());
                        if (alt != null && !alt.content.isEmpty()) got = alt;
                    }
                }
                // C) 211 → 2 → MessageBody / 211 → MessageBody
                if (got == null || got.content.isEmpty()) {
                    java.util.List<Pb.F> all = Pb.all(hb.msg(), 2);
                    for (Pb.F one : all) {
                        Msg alt = msgFromBody(one.msg());
                        if (alt != null && !alt.content.isEmpty()) { got = alt; break; }
                    }
                }
            }
            // D) 响应体本身就是 MessageBody（没有 211 那层）
            if (got == null || got.content.isEmpty()) {
                Msg alt = msgFromBody(root);
                if (alt != null && !alt.content.isEmpty()) got = alt;
            }
            if (got == null) return null;
            if (!got.content.isEmpty()) rememberLocalMessage(got);
            return got;
        } catch (Throwable e) {
            return null;
        }
    }

    /** 从一段 MessageBody 的字段列表解出 Msg（211 的多种响应形状共用） */
    private static Msg msgFromBody(java.util.List<Pb.F> m) {
        if (m == null) return null;
        Msg g = new Msg();
        g.conversationId = Pb.str(m, 1);
        g.conversationType = (int) Pb.num(m, 2);
        g.serverMsgId = Pb.num(m, 3);
        g.shortId = Pb.num(m, 5);
        g.messageType = (int) Pb.num(m, 6);
        g.sender = Pb.num(m, 7);
        g.content = Pb.str(m, 8);
        g.createTime = Pb.num(m, 10);
        g.status = (int) Pb.num(m, 12);
        applyExt(g, m);
        return g;
    }

    /** 每会话最近 300 条消息的 key=serverMsgId，引用正文优先从这里取 */
    private static final java.util.LinkedHashMap<String, Msg> MSG_BY_ID =
            new java.util.LinkedHashMap<String, Msg>(512, 0.75f, true) {
                protected boolean removeEldestEntry(java.util.Map.Entry<String, Msg> e) {
                    return size() > 3000;
                }
            };

    private static String msgIdKey(String convId, long msgId) {
        return (convId == null ? "" : convId) + "#" + msgId;
    }

    private static void rememberLocalMessage(Msg g) {
        if (g == null || g.serverMsgId <= 0) return;
        if (g.content == null || g.content.isEmpty()) return;
        try { MSG_BY_ID.put(msgIdKey(g.conversationId, g.serverMsgId), g); } catch (Throwable ignored) { }
    }

    /** 先把整段历史灌进本地表，引用再查就基本不用联网 */
    private static void rememberLocalMessages(java.util.List<Msg> list) {
        if (list == null) return;
        for (Msg g : list) rememberLocalMessage(g);
    }

    /** 本地找不到就顺着历史往回翻几页，最后才认输 */
    private Msg findLocalMessage(String conversationId, int conversationType, long shortId, long serverMessageId) {
        Msg hit = MSG_BY_ID.get(msgIdKey(conversationId, serverMessageId));
        if (hit != null && hit.content != null && !hit.content.isEmpty()) return hit;
        long anchor = 0;
        for (int i = 0; i < 3; i++) {
            java.util.List<Msg> page;
            try {
                page = fetchHistory(conversationId, conversationType, shortId, anchor, 50);
            } catch (Throwable e) {
                return null;
            }
            if (page == null || page.isEmpty()) return null;
            rememberLocalMessages(page);
            hit = MSG_BY_ID.get(msgIdKey(conversationId, serverMessageId));
            if (hit != null && hit.content != null && !hit.content.isEmpty()) return hit;
            long minIdx = Long.MAX_VALUE;
            for (Msg g : page) if (g.indexInConv > 0 && g.indexInConv < minIdx) minIdx = g.indexInConv;
            if (minIdx == Long.MAX_VALUE) return null;
            anchor = minIdx;
        }
        return null;
    }

    /** cmd 301：读会话最近消息，用于确认刚才那条到底发进没发进这个会话 */
    public java.util.List<Msg> fetchMessages(String conversationId, int conversationType, long shortId) throws Exception {
        return fetchMessages(conversationId, conversationType, shortId, 50);
    }

    /** 带 limit 的版本：轮询只要几条就够，拉得越少越快 */
    public java.util.List<Msg> fetchMessages(String conversationId, int conversationType, long shortId, int limit) throws Exception {
        java.util.List<Msg> out = new java.util.ArrayList<>();
        Pb.W mb = new Pb.W();
        mb.str(1, conversationId);
        mb.vintForce(2, conversationType);
        if (shortId != 0) mb.vintForce(3, shortId);
        mb.vintForce(4, 3);      // Direction.FROM_LATEST：一定要从最新往回拉，1=OLDER 会拿到最老的那几条
        mb.vintForce(6, limit);  // /取信息 用 50 条回溯历史；轮询只用 8 条，快得多
        Pb.W body = new Pb.W();
        body.sub(301, mb);
        Resp r = post("v1/message/get_by_conversation", buildRequest(301, body));
        lastDiag = r.raw;
        if (r.body == null) return out;
        Pb.F hb = Pb.first(Pb.parse(r.body), 301);
        if (hb == null) return out;
        lastHistoryHasMore = Pb.num(hb.msg(), 3) != 0;
        for (Pb.F item : Pb.all(hb.msg(), 1)) {
            java.util.List<Pb.F> m = item.msg();
            Msg g = new Msg();
            g.serverMsgId = Pb.num(m, 3);
            g.messageType = (int) Pb.num(m, 6);
            g.sender = Pb.num(m, 7);
            g.content = Pb.str(m, 8);
            g.createTime = Pb.num(m, 10);
            g.status = (int) Pb.num(m, 12);
            g.conversationId = Pb.str(m, 1);
            g.conversationType = (int) Pb.num(m, 2);
            g.shortId = Pb.num(m, 5);
            g.indexInConv = Pb.num(m, 4);
            applyExt(g, m);
            readRef(g, m);
            applyKeep(g);
            rememberLocalMessage(g);
            out.add(g);
        }
        return out;
    }

    // ---------------------------------------------------------------- 全局消息流（cmd 200 v3/message/get_user_message）
    //
    // 这是网页端唯一的「主拉取入口」（README-im-mechanics.md）：
    //   POST https://imapi.douyin.com/v3/message/get_user_message   cmd 200
    // 一次就把「最近会话 + 每个会话最后几条消息」拿回来，增量时只回游标之后的 diff。
    //
    // 以前用的是 v1/message/get_by_user —— 那是 App 端的老接口，网页端根本不走，
    // 服务端对它的风控判定也更严（用户 m06498 被限流就是这个原因）。
    //
    // GetUserMessageRequestBody 字段号（smali47/X/1WJK.smali 的 packed-switch 实测）：
    //   1 version / 2 cmd_index / 3 stranger_version / 4 read_version / 5 source /
    //   6 consult_version / 17 notify_version / 18 get_recent_conv_and_msg
    //   GetRecentConvAndMsgRequestBody：1 left_side / 2 right_side / 3 direction（1=OLDER,2=NEWER,3=FROM_LATEST）
    //
    // GetUserMessageResponseBody 字段号（smali47/X/1WOR.smali）：
    //   1 messages(GetRecentMessageRespBody) / 2 cmd_messages(GetCmdMessageRespBody) /
    //   3 has_stranger_message / 4 read_info / 5 consult_messages / 16 notify_messages / 17 thread_messages ...
    //   GetRecentMessageRespBody：1 next_conversation_version / 3 messages(repeated ConversationRecentMessage) / 4 has_more
    //   GetCmdMessageRespBody：1 messages(repeated MessageBody) / 2 has_more / 3 next_cmd_index / 4 next_user_message_cursor
    //   ConversationRecentMessage：1 conversation_short_id / 2 messages(repeated MessageBody) / 3 version /
    //                              5 conversation_id / 11 conversation_type
    //
    // MessageBody 自己的字段号（smali47/X/1WJG.smali 的 encode 实测，1..22 连着排）：
    //   1 conversation_id / 2 conversation_type / 3 server_message_id / 4 index_in_conversation /
    //   5 conversation_short_id / 6 message_type / 7 sender / 8 content / 9 ext / 10 create_time /
    //   11 version / 12 status / 13 order_in_conversation / 14 sec_sender / 15 property_list /
    //   16 user_profile / 17 index_in_conversation_v2 / 18 reference_info / 19 index_in_conversation_v1 /
    //   20 sub_conversation_short_id / 21 cmd_message_index / 22 ext_data
    //   ★ GetRecentMessageRespBody 是 1=next_conversation_version / 2=messages / 3=has_more / 4=range；
    //     GetCmdMessageRespBody 是 1=messages / 2=has_more / 3=next_cmd_index / 4=next_user_message_cursor；
    //     ConversationRecentMessage 是 1=short_id / 2=messages / 3=version / 5=conversation_id / 11=conversation_type。
    //     —— 这三个都是「从 encode 里 ig-et/const 成对出现」的地方读的，不会再错位。

    /** 主游标（对应 cmd_index）。0 = 还没同步过，首屏要带 get_recent_conv_and_msg。 */
    public long msgCursor = com.douyin.im.AppState.msgCursor();
    /**
     * 首屏那坨「最近会话 + 每会话最后几条」只拉一次。
     *
     * 之前用 msgCursor==0 判断首屏，而首屏解析完又把 response 里的
     * next_conversation_version 塞进 msgCursor —— 那个是「会话版本号」，
     * 不是 get_user_message 的 cmd_index。拿它当游标发回去，服务端要么认不出、
     * 要么直接返回空，结果就是**一直拉不到新消息**（用户 m07410「别人和他说话他也没有回应」）。
     * 现在两条游标彻底分开：cmd_index 只认 cmd_messages 的 next_cmd_index，
     * 首屏是否已经拉过用独立标志记。
     */
    public boolean firstScreenDone = false;
    /** 连续多少轮「请求成功但一条消息都没有」，给 AutoReply 打诊断用 */
    public int emptyRounds = 0;
    /**
     * cmd 200（v3/message/get_user_message）是不是死的。
     *
     * 2026-11-21 拿用户真号实测（sessionid 当 token）：
     *   · cmd 2006 v1/conversation/list → 204617 字节，正常；
     *   · cmd 301  v1/message/get_by_conversation → 26093 字节 / 5 条，正常；
     *   · cmd 200  v3/message/get_user_message → **永远 50 字节**
     *     `{"BaseResp":{},"Header":{},"Method":0,"Service":0}`，
     *     inbox 0/1/2、请求体六种形态、信封三种风格、cmd 195~215 全扫都一样。
     * 也就是说这个接口不认 sessionid 换来的 token（大概要 WS 那套 access_key 凭据）。
     * 于是 v1.42.0「全部改用 cmd 200」把代聊彻底搞停了。
     *
     * 现在的策略：200 连续 {@link #MSG200_DEAD_ROUNDS} 轮 0 条就判死，
     * 自动回落到 301 逐会话探针（就是 v1.41 那套，慢一点但真能收到消息）；
     * 之后每 {@link #MSG200_RETRY_ROUNDS} 轮再试一次 200，活了就切回去。
     */
    public boolean msg200Dead = false;
    /** 连续空转多少轮判 cmd 200 死 */
    public static final int MSG200_DEAD_ROUNDS = 6;
    /** 判死之后每隔多少轮再试一次 */
    public static final int MSG200_RETRY_ROUNDS = 120;

    /**
     * cmd 12048（v3/message/get_user_message）的同步游标 = 响应里的
     * next_conversation_version。网页端就是靠它做增量：每次回包只带
     * 「这个版本之后变过的会话」。
     */
    public long syncVersion = com.douyin.im.AppState.cursorOf("syncVersion");
    /** 上一轮 has_more 还是真：说明还有更早的批次没追上，下一轮继续。 */
    public boolean syncMore = false;
    public long convVersion = com.douyin.im.AppState.cursorOf("convVersion");

    /** 已读游标，跟着主游标一起回传，服务端靠它算未读数。 */
    public long readVersion = com.douyin.im.AppState.cursorOf("readVersion");

    /** 通知游标，同上。 */
    public long notifyVersion = com.douyin.im.AppState.cursorOf("notifyVersion");

    /** 陌生人箱游标。 */
    public long strangerVersion = com.douyin.im.AppState.cursorOf("strangerVersion");

    /** 全局流用的 inbox_type（探到的可用值，默认 1） */
    public int msgInbox = 0;   // 实测只有 0 有数据（1 和 2 都返回 status=0 但 0 条）

    /** 首屏一次带多少个会话、每会话多少条 */
    private static final int RECENT_LEFT = 20;
    private static final int RECENT_RIGHT = 20;

    public java.util.List<Msg> fetchAllMessages(long cursor, int limit) throws Exception {
        return fetchAllMessages(cursor, limit, msgInbox);
    }

    /**
     * 拉「所有人发来的新消息」。
     *
     * cursor 传 0 表示首屏：会带上 get_recent_conv_and_msg，一次拿最近 20 个会话
     * 各 20 条；之后每次只传四个游标，服务端只回 diff（新消息 / 撤回 / 已读）。
     * 返回里已经按时间排好，调用方直接逐条 handle()。
     */
    public java.util.List<Msg> fetchAllMessages(long cursor, int limit, int inbox) throws Exception {
        return fetchAllMessages(cursor, limit, inbox, false);
    }

    /**
     * @param probe true = 只是探一口气（AutoReply.pickMsgInbox 用），不带首屏那坨
     *              最近会话，否则试 3 个 inbox_type 就等于把首屏拉了三遍。
     */
    public java.util.List<Msg> fetchAllMessages(long cursor, int limit, int inbox, boolean probe) throws Exception {
        java.util.List<Msg> out = new java.util.ArrayList<>();

        /*
         * 这里是整条链路上最关键的一处：**cmd 号必须是 12048**。
         *
         * 2026-11-21 拿用户真号实测（cookie 里的 sessionid 当 token）：
         *   · cmd 200   + v1/message/get_by_user      → 8737 B，正常（首屏全量，返回的是
         *                                                MessageBody 列表，语义是「按游标翻历史」）
         *   · cmd 200   + v3/message/get_user_message → **永远 50 字节空壳**
         *   · cmd 12048 + v3/message/get_user_message → 122355 B，10 个会话 65 条消息，正常
         *
         * 也就是说 v3/message/get_user_message 这个 path 上跑的是 **12048**，
         * 不是 200。之前几版一直发 200，服务端按「这个 method 没有对应 body」
         * 回了个空壳，于是代聊一条消息都收不到 —— 用户 m07584 的「还是不行」
         * 就是这个原因，跟 token、inbox、游标全都没关系。
         *
         * 语义（实测）：
         *   · 请求体 GetUserMessageRequestBody 只填 field 1 = version（= 上次的
         *     next_conversation_version），服务端只回「这个版本之后变过的会话」；
         *   · 响应 GetUserMessageResponseBody.field 1 是 GetRecentMessageRespBody：
         *       1 next_conversation_version
         *       2 repeated ConversationRecentMessage { 5 conversation_id,
         *                                            11 conversation_type,
         *                                            2 repeated MessageBody }
         *       3 has_more
         *   · 首次（version=1）会把**全部历史**分页吐出来（10 个会话一批，
         *     has_more=1 要一直翻到 has_more=0），之后才是纯增量。
         *   · 没有任何新消息时回 151 字节、has_more=0、0 个会话 —— 这就是
         *     「一轮只花 151 字节」的来源，比原来 200 那条路省得多。
         */
        /*
         * has_more=1 时要连续翻页：服务端按「版本」一批一批往前送，
         * 首次同步实测要 8 批才追到最新（65→66→66→…→has_more=0）。
         * 一轮只翻一批的话，8 个轮询周期才追上，用户看到的就是「发完等半天才回」。
         * 这里一轮最多翻 3 批（探活轮只翻 1 批），剩下的下一轮继续。
         */
        int maxBatch = probe ? 1 : 3;
        for (int batch = 0; batch < maxBatch; batch++) {
            Pb.W pb = new Pb.W();
            pb.vintForce(1, syncVersion > 0 ? syncVersion : 1L);
            if (readVersion > 0) pb.vintForce(4, readVersion);

            Pb.W body = new Pb.W();
            body.sub(CMD_GET_USER_MESSAGE, pb);

            Resp r = post("v3/message/get_user_message", buildRequest(CMD_GET_USER_MESSAGE, body, inbox));
            lastDiag = r.raw;
            lastGlobalLen = r.rawBody == null ? 0 : r.rawBody.length;
            if (r.body == null) break;

            Pb.F hb = Pb.first(Pb.parse(r.body), CMD_GET_USER_MESSAGE);
            if (hb == null) break;
            java.util.List<Pb.F> h = hb.msg();

            // ---- GetUserMessageResponseBody.field 1 = GetRecentMessageRespBody
            Pb.F rm = Pb.first(h, 1);
            if (rm != null) {
                java.util.List<Pb.F> rml = rm.msg();
                long nextVer = Pb.num(rml, 1);
                boolean more = Pb.num(rml, 3) != 0;
                for (Pb.F conv : Pb.all(rml, 2)) {
                    java.util.List<Pb.F> cvl = conv.msg();
                    String cid = Pb.str(cvl, 5);
                    int ctype = (int) Pb.num(cvl, 11);
                    for (Pb.F item : Pb.all(cvl, 2)) {
                        Msg g = msgOfBody(item.msg());
                        if (g.conversationId == null || g.conversationId.isEmpty()) g.conversationId = cid;
                        if (g.conversationType <= 0) g.conversationType = ctype;
                        out.add(g);
                    }
                }
                /*
                 * 游标只在「真的拿到新版本号」时推进。
                 *
                 * has_more=1 的时候**也要推进**：版本号单调递增，推着走才能翻到最新；
                 * 不推就会永远卡在同一批。但 probe 轮绝不能推 —— 它拿当前游标去试探，
                 * 推了等于把消息吃掉。
                 */
                if (nextVer != 0 && !probe) {
                    syncVersion = nextVer;
                    com.douyin.im.AppState.setCursorOf("syncVersion", nextVer);
                }
                syncMore = more;
                firstScreenDone = true;
                if (!more) break;   // 追平了，不再多打请求
            } else {
                syncMore = false;
                break;
            }

            // ---- field 4 = ConversationReadInfoRespBody，已读游标顺手记下
            Pb.F ri = Pb.first(h, 4);
            if (ri != null) {
                long nv = Pb.num(ri.msg(), 3);
                if (nv != 0 && !probe) {
                    readVersion = nv;
                    com.douyin.im.AppState.setCursorOf("readVersion", nv);
                }
            }
            if (out.isEmpty()) break;   // 这批一条没有，翻下去也没意义
        }

        emptyRounds = out.isEmpty() ? emptyRounds + 1 : 0;
        return out;
    }
    /**
     * 把一个 MessageBody 解成 Msg。
     *
     * MessageBody 在两个接口里是同一个 proto（都是 1 conversation_id / 3 server_message_id /
     * 8 content …），所以解的号和 301 那条路完全一致，不需要两套兜底。
     */
    /**
     * 把 MessageBody field 9 的 ext 里我们关心的两项抠出来。
     *
     * 这里独立成一个方法是因为 Msg 有四个构造点（cmd 200 的 msgOfBody、
     * cmd 301 的两处手写循环、cmd 211 的 msgFromBody），漏掉任何一处
     * 都会出现「有的消息能看气泡、有的看不到」这种玄学 ——
     * 用户 m07182 报的「不管有没有气泡都看不到对方气泡ID」就是 301 那两处漏了。
     */
    private static void applyExt(Msg g, java.util.List<Pb.F> m) {
        if (g == null || m == null) return;
        try {
            java.util.List<Pb.F> ext = Pb.all(m, 9);
            if (ext == null) ext = new java.util.ArrayList<Pb.F>();
            /*
             * ext 也可能挂在 field 15（property_list）里 —— 至少有一版服务端这么下发过。
             * 这里两处都扫，扫到就用，避免「有的消息有气泡、有的没有」。
             */
            java.util.List<Pb.F> ext2 = Pb.all(m, 15);
            if (ext2 != null) ext.addAll(ext2);
            if (!ext.isEmpty()) {
                g.extCount = ext.size();
                g.peerBubble = com.douyin.im.Bubble.peerBubbleOf(ext);
                for (Pb.F f : ext) {
                    String k = f.asMapKey();
                    if ("s:mentioned_users".equals(k) || "a:mentioned_users".equals(k)
                            || "s:mention_users".equals(k)) {
                        String v = f.asMapValue();
                        if (v != null && !v.isEmpty()) g.mentions = v;
                    }
                }
            }
            /*
             * 最后一道兜底：整条 content 里直接找 a:chat_bubble。
             * 少数消息的 ext 会被服务端塞进 ext_data 那段 JSON 里，
             * 那样 field 9 是空的，但 content 字符串里仍然能看到这个键。
             */
            if (g.peerBubble == null || g.peerBubble.isEmpty()) {
                String hit = com.douyin.im.Bubble.peerBubbleOfContent(g.content);
                if (hit != null && !hit.isEmpty()) g.peerBubble = hit;
            }
        } catch (Throwable ignored) {
            // ext 解析失败不影响这条消息本身
        }
    }

    private static Msg msgOfBody(java.util.List<Pb.F> m) {
        Msg g = new Msg();
        g.conversationId = Pb.str(m, 1);
        g.conversationType = (int) Pb.num(m, 2);
        g.serverMsgId = Pb.num(m, 3);
        g.indexInConv = Pb.num(m, 4);
        g.shortId = Pb.num(m, 5);
        g.messageType = (int) Pb.num(m, 6);
        g.sender = Pb.num(m, 7);
        g.content = Pb.str(m, 8);
        g.createTime = Pb.num(m, 10);
        g.status = (int) Pb.num(m, 12);
        applyExt(g, m);
        readRef(g, m);
        applyKeep(g);
        rememberLocalMessage(g);
        return g;
    }

    /** ticket 缓存：key=conversationId，value=[ticket, 拿到时的毫秒时间] */
    private final java.util.HashMap<String, String[]> ticketCache = new java.util.HashMap<>();
    private static final long TICKET_TTL_MS = 120000L;

    /** 拿缓存里的 ticket（还在 TTL 内才给） */
    public String cachedTicket(String conversationId) {
        String[] v = ticketCache.get(conversationId);
        if (v == null || v[0] == null || v[0].isEmpty()) return "";
        try {
            if (System.currentTimeMillis() - Long.parseLong(v[1]) > TICKET_TTL_MS) return "";
        } catch (Exception e) {
            return "";
        }
        return v[0];
    }


    public TicketResult getTicket(String conversationId, int conversationType, long shortId) throws Exception {
        Pb.W gt = new Pb.W();
        gt.vintForce(1, 1);
        gt.vintForce(2, conversationType);
        gt.str(3, conversationId);
        if (shortId != 0) gt.vintForce(5, shortId);
        Pb.W body = new Pb.W();
        body.sub(2005, gt);
        Resp r = post("v1/conversation/get_ticket", buildRequest(CMD_GET_TICKET, body));
        TicketResult t = new TicketResult();
        t.raw = r.raw;
        if (r.body != null) {
            Pb.F tb = Pb.first(Pb.parse(r.body), 2005);
            if (tb != null) t.ticket = Pb.str(tb.msg(), 1);
        }
        t.ok = !t.ticket.isEmpty();
        if (t.ok) {
            ticketCache.put(conversationId, new String[]{t.ticket, String.valueOf(System.currentTimeMillis())});
        }
        return t;
    }
}
