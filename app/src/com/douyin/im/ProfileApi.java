package com.douyin.im;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 账号资料接口（都在 App 侧，不走 IM 网关）。
 *
 * 1) 个人信息清单 —— https://aweme.snssdk.com/privacy/info/query
 *    catalog_id=101 REGISTER_TIME  → data.register_time
 *    catalog_id=201 AUTH_INFO      → data.identity_name / data.identity_code
 *    catalog_id=100 ACCOUNT_MOBILE → data.mobile
 *    ★ aid=1128 必带，少了服务端回 param error。
 *
 * 2) 账号归属地 —— https://api3-core-c.amemv.com/aweme/v1/user/profile/self|other/
 *    字段 store_region，值是 ISO 3166-2:CN（cn-yn）。老的 ip_location 服务端已经不发了。
 *    profile/other 带 user_id 就够，sec_user_id 可带可不带。
 *
 * 这几个接口都不校验 x-security-argus，cookie 有效就行。限流大约 8~10 次后
 * 开始回 status_code 8，所以调用方要缓存结果（AppState 里已经落盘）。
 */
public final class ProfileApi {

    private ProfileApi() { }

    private static final String UA =
            "com.ss.android.ugc.aweme/300904 (Linux; U; Android 14; zh_CN; "
                    + "Pixel 7; Build/UQ1A.240105.004; Cronet/TTNetVersion:1c8c5c4b 2024-01-01)";

    private static final String REF =
            "https://api.amemv.com/ucenter_web/app/aweme/personal_information_v2";

    /** cn-xx → 省份名。注意 cn-sx 是山西、cn-sn 是陕西，容易混。 */
    public static String regionName(String code) {
        if (code == null) return "";
        String c = code.trim().toLowerCase();
        if (c.isEmpty()) return "";
        String[] map = {
                "cn-bj", "北京", "cn-tj", "天津", "cn-he", "河北", "cn-sx", "山西",
                "cn-nm", "内蒙古", "cn-ln", "辽宁", "cn-jl", "吉林", "cn-hl", "黑龙江",
                "cn-sh", "上海", "cn-js", "江苏", "cn-zj", "浙江", "cn-ah", "安徽",
                "cn-fj", "福建", "cn-jx", "江西", "cn-sd", "山东", "cn-ha", "河南",
                "cn-hb", "湖北", "cn-hn", "湖南", "cn-gd", "广东", "cn-gx", "广西",
                "cn-hi", "海南", "cn-cq", "重庆", "cn-sc", "四川", "cn-gz", "贵州",
                "cn-yn", "云南", "cn-xz", "西藏", "cn-sn", "陕西", "cn-gs", "甘肃",
                "cn-qh", "青海", "cn-nx", "宁夏", "cn-xj", "新疆", "cn-tw", "台湾",
                "cn-hk", "香港", "cn-mo", "澳门",
        };
        for (int i = 0; i + 1 < map.length; i += 2) {
            if (map[i].equals(c)) return map[i + 1];
        }
        // 海外账号可能是 us / jp 这种，没有 cn- 前缀，原样显示更好过显示空
        return c;
    }

    // ------------------------------------------------------------------ HTTP

    private static String get(String url, String cookie) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setRequestMethod("GET");
        c.setConnectTimeout(8000);
        c.setReadTimeout(10000);
        c.setRequestProperty("User-Agent", UA);
        c.setRequestProperty("Referer", REF);
        if (cookie != null && !cookie.trim().isEmpty()) {
            c.setRequestProperty("Cookie", cookie);
        }
        int code = c.getResponseCode();
        InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        if (in != null) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            in.close();
        }
        return new String(bo.toByteArray(), "UTF-8");
    }

    private static String str(String json, String key) {
        if (json == null) return "";
        Matcher m = Pattern.compile("\"" + Pattern.quote(key) + "\"\\s*:\\s*\"([^\"]*)\"")
                .matcher(json);
        return m.find() ? unesc(m.group(1)) : "";
    }

    private static String unesc(String s) {
        return s.replace("\\/", "/").replace("\\\"", "\"").replace("\\n", " ");
    }

    // ------------------------------------------------------- 个人信息清单

    /**
     * catalog_id 101 = 注册时间（"2019-03-21 10:28:12"）
     * catalog_id 201 = 实名（identity_name / identity_code，都是打码的）
     * catalog_id 100 = 手机号（"188******90"）
     */
    public static String privacy(String cookie, int catalogId, String catalogType) {
        String url = "https://aweme.snssdk.com/privacy/info/query?catalog_id=" + catalogId
                + "&catalog_type=" + catalogType + "&aid=1128";
        try {
            String body = get(url, cookie);
            if (catalogId == 101) return str(body, "register_time");
            if (catalogId == 201) {
                String name = str(body, "identity_name");
                String idc = str(body, "identity_code");
                if (name.isEmpty() && idc.isEmpty()) return "";
                return name + "\n" + idc;
            }
            if (catalogId == 100) return str(body, "mobile");
            return "";
        } catch (Throwable e) {
            return "";
        }
    }

    /** 实名拆两半，界面上分两行显示。 */
    public static String[] realNameAndId(String cookie) {
        String url = "https://aweme.snssdk.com/privacy/info/query?catalog_id=201"
                + "&catalog_type=AUTH_INFO&aid=1128";
        try {
            String body = get(url, cookie);
            return new String[]{str(body, "identity_name"), str(body, "identity_code")};
        } catch (Throwable e) {
            return new String[]{"", ""};
        }
    }

    /** 注册时间（"yyyy-MM-dd HH:mm:ss" 字符串），拿不到返回空串。 */
    public static String registerTimeText(String cookie) {
        return privacy(cookie, 101, "REGISTER_TIME");
    }

    public static String mobile(String cookie) {
        return privacy(cookie, 100, "ACCOUNT_MOBILE");
    }

    // ----------------------------------------------------------- 归属地

    private static String profileQuery(boolean self) {
        // _rticket 是文档实测脚本（probe_region.py）必带的毫秒时间戳。
        // 之前漏了它，App 端 profile/other 直接回 200 + 空 body，归属地永远拿不到。
        return "aid=1128&app_name=aweme&version_code=300904&version_name=30.9.4"
                + "&device_platform=android&os=android&channel=googleplay"
                + "&device_type=Pixel7&os_version=14"
                + "&_rticket=" + System.currentTimeMillis();
    }

    /**
     * 对端资料（会话信息面板用）。一次 profile/other 尽量把能拿的都拿回来：
     *   nickname      "nickname"
     *   uniqueId      "unique_id"（抖音号）
     *   registerTime  "register_time"（秒）
     *   region        "store_region"（cn-gd）
     *   ipLocation    "ip_location"（省，老字段，兜底）
     *   secUid        "sec_uid"
     * 注意 README9 说过：profile/other 有可能被 Argus 拦（status_code 2154 / 8）。
     * 所以这里任何一项拿空都不算失败，界面按「没有就不显示」处理。
     */
    public static final class PeerInfo {
        public String nickname = "";
        public String uniqueId = "";
        public long registerTime;
        public String region = "";
        public String ipLocation = "";
        /** 二级归属地（省·市），来自 profile_info.ip_location_v2（README8） */
        public String ipLocationV2 = "";
        public String secUid = "";
        /** 头像直链（avatar_larger.url_list[0]），用户第 7 条指定的正确拿法 */
        public String avatar = "";
        public String raw = "";
    }

    /** 归属地/资料缓存：写 SharedPreferences，按 uid 分 key。值与字段用 \u0001 分隔。 */
    private static void savePeerCache(long uid, PeerInfo p) {
        android.content.SharedPreferences sp = AppState.sp();
        if (sp == null || uid <= 0) return;
        String v = p.nickname + "\u0001" + p.uniqueId + "\u0001" + p.registerTime + "\u0001"
                + p.region + "\u0001" + p.ipLocation + "\u0001" + p.ipLocationV2 + "\u0001"
                + p.secUid + "\u0001" + p.avatar + "\u0001" + System.currentTimeMillis();
        sp.edit().putString("peerCache_" + uid, v).apply();
    }

    /**
     * 新鲜缓存直出：12 小时内已拿到过归属地就直接返回缓存，不再打接口。
     * profile/other 限流很凶（8~10 次就空 body），属地又是注册地基本不变，
     * 12 小时内反复开资料卡没必要每次都问服务端。
     */
    private static PeerInfo freshPeerCache(long uid) {
        android.content.SharedPreferences sp = AppState.sp();
        if (sp == null || uid <= 0) return null;
        String v = sp.getString("peerCache_" + uid, "");
        if (v == null || v.isEmpty()) return null;
        String[] f = v.split("\u0001", -1);
        if (f.length < 9) return null;                 // 老格式没时间戳，不当作可直出
        long ts;
        try { ts = Long.parseLong(f[8]); } catch (Throwable e) { return null; }
        if (System.currentTimeMillis() - ts > 12L * 3600 * 1000) return null;
        PeerInfo p = new PeerInfo();
        loadPeerCache(uid, p);
        if (p.ipLocation.isEmpty() && p.ipLocationV2.isEmpty() && p.region.isEmpty()) return null;
        return p;
    }

    /** 被限流时用缓存兜底；只补空字段，不覆盖本次拿到的真值。 */
    private static void loadPeerCache(long uid, PeerInfo out) {
        android.content.SharedPreferences sp = AppState.sp();
        if (sp == null || uid <= 0) return;
        String v = sp.getString("peerCache_" + uid, "");
        if (v == null || v.isEmpty()) return;
        String[] f = v.split("\u0001", -1);
        if (f.length < 8) return;
        if (out.nickname.isEmpty()) out.nickname = f[0];
        if (out.uniqueId.isEmpty()) out.uniqueId = f[1];
        if (out.registerTime == 0) {
            try { out.registerTime = Long.parseLong(f[2]); } catch (Throwable ignored) { }
        }
        if (out.region.isEmpty()) out.region = f[3];
        if (out.ipLocation.isEmpty()) out.ipLocation = f[4];
        if (out.ipLocationV2.isEmpty()) out.ipLocationV2 = f[5];
        if (out.secUid.isEmpty()) out.secUid = f[6];
        if (out.avatar.isEmpty()) out.avatar = f[7];
    }

    public static PeerInfo peerInfo(long uid, String secUid, String cookie) {
        PeerInfo out = new PeerInfo();
        if (uid <= 0 && (secUid == null || secUid.isEmpty())) return out;

        // ⓪ 12 小时内有缓存就直出，一次网络都不打，彻底避开限流
        PeerInfo cached = freshPeerCache(uid);
        if (cached != null) {
            LogStore.add("属地: 新鲜缓存直出 uid=" + uid + " " + cached.ipLocation
                    + "/" + cached.ipLocationV2 + "/" + cached.region);
            return cached;
        }

        // ① App 端 profile/other（README8 推荐，两级归属地都在这）
        StringBuilder url = new StringBuilder("https://api3-core-c.amemv.com/aweme/v1/user/profile/other/?")
                .append(profileQuery(false));
        if (uid > 0) url.append("&user_id=").append(uid);
        if (secUid != null && !secUid.isEmpty()) {
            try {
                url.append("&sec_user_id=").append(URLEncoder.encode(secUid, "UTF-8"));
            } catch (Throwable ignored) { }
        }
        try {
            String body = get(url.toString(), cookie);
            LogStore.add("属地: App端 uid=" + uid + " sec=" + (secUid == null ? "" : secUid.length())
                    + " len=" + (body == null ? -1 : body.length())
                    + " body=" + (body == null ? "null" : body.substring(0, Math.min(300, body.length()))));
            if (body != null && !body.isEmpty()) {
                out.raw = body;
                fillPeer(out, body, false);
            }
        } catch (Throwable e) {
            LogStore.add("属地: App端异常 " + e);
        }

        /*
         * ② App 端 profile/other 从 2026-12 起 HTTP 200 但 body 空（修头像时实测过），
         *    光靠它归属地一直是「（拿不到）」。修头像时在 ImClient 里加了 Web 兜底，
         *    唯独资料卡这条漏了 —— 这里补上：归属地全空就退到 Web 端再打一次。
         *    Web 端字段名一样，但 ip_location 的值带「IP属地：」前缀，见 cleanLoc。
         */
        if (out.ipLocation.isEmpty() && out.ipLocationV2.isEmpty() && out.region.isEmpty()) {
            try {
                String web = getUserProfileWeb(uid, secUid, cookie);
                LogStore.add("属地: Web端 uid=" + uid + " len=" + (web == null ? -1 : web.length())
                        + " body=" + (web == null ? "null" : web.substring(0, Math.min(300, web.length()))));
                if (web != null && !web.isEmpty()) {
                    fillPeer(out, web, true);
                    if (out.raw.isEmpty()) out.raw = web;
                }
            } catch (Throwable e) {
                LogStore.add("属地: Web端异常 " + e);
            }
        }
        LogStore.add("属地: 结果 uid=" + uid + " ip=" + out.ipLocation + " v2=" + out.ipLocationV2
                + " region=" + out.region);
        /*
         * 限流兜底：profile/other 约 8~10 次就 status_code 8 / 空 body。
         * 第一次拿到「广东」后存下来，后面被限流返回空时读缓存，
         * 界面就不会从「广东」翻回「（拿不到）」。归属地是注册地，基本不变。
         */
        if (!out.ipLocation.isEmpty() || !out.ipLocationV2.isEmpty() || !out.region.isEmpty()) {
            savePeerCache(uid, out);
        } else {
            loadPeerCache(uid, out);
            if (!out.ipLocation.isEmpty() || !out.ipLocationV2.isEmpty() || !out.region.isEmpty()) {
                LogStore.add("属地: 限流→缓存兜底 uid=" + uid + " " + out.ipLocation + "/"
                        + out.ipLocationV2 + "/" + out.region);
            }
        }
        return out;
    }

    /** 把一条资料 JSON 填进 PeerInfo；已有值不覆盖（App 端优先于 Web 端）。 */
    private static void fillPeer(PeerInfo out, String json, boolean web) {
        String nick = str(json, "nickname");
        if (nick.isEmpty()) nick = str(json, "nick_name");
        if (!nick.isEmpty() && out.nickname.isEmpty()) out.nickname = nick;
        if (out.uniqueId.isEmpty()) out.uniqueId = str(json, "unique_id");
        String region = str(json, "store_region");
        if (!region.isEmpty() && out.region.isEmpty()) out.region = region;
        // App 端 ip_location 是纯地名；Web 端是「IP属地：广东」，统一去掉前缀
        String loc = str(json, "ip_location");
        if (!loc.isEmpty() && out.ipLocation.isEmpty()) out.ipLocation = cleanLoc(loc);
        /*
         * README8：两级不在同一层 —— user.ip_location 是省，
         * user.profile_info.ip_location_v2 才是省·市。先切 profile_info 再取，避免串味。
         */
        String pi = seg(json, "profile_info");
        if (!pi.isEmpty() && out.ipLocationV2.isEmpty()) {
            out.ipLocationV2 = cleanLoc(str(pi, "ip_location_v2"));
        }
        if (out.secUid.isEmpty()) out.secUid = str(json, "sec_uid");
        if (out.avatar.isEmpty()) out.avatar = avatarOf(json);
        if (out.registerTime == 0) {
            String rt = num(json, "register_time");
            if (!rt.isEmpty()) {
                try { out.registerTime = Long.parseLong(rt); } catch (Throwable ignored) { }
            }
        }
    }

    /** 「IP属地：广东」/「IP属地:广东」→「广东」；本来就是纯地名则原样返回。 */
    private static String cleanLoc(String s) {
        if (s == null) return "";
        s = s.trim();
        int p = s.indexOf('：');
        if (p < 0) p = s.indexOf(':');
        if (p >= 0) s = s.substring(p + 1).trim();
        return s;
    }

    /**
     * 从头像对象里抠第一张图的直链。
     *
     * 抖音的 avatar_larger 长这样：
     *   "avatar_larger":{"uri":"...","url_list":["https://p3-sign...","https://p9-sign..."]}
     * 取 url_list 的第一个就够了（后面几个是同图的不同 CDN，Img 有磁盘缓存，不会重复下）。
     */
    public static String avatarOf(String json) {
        if (json == null || json.isEmpty()) return "";
        String big = seg(json, "avatar_larger");
        String u = firstUrl(big.isEmpty() ? seg(json, "avatar_thumb") : big);
        if (u.isEmpty()) u = firstUrl(seg(json, "avatar_medium"));
        return u;
    }

    /** 找 "url_list" 后面第一个 http(s) 字符串 */
    private static String firstUrl(String json) {
        if (json == null || json.isEmpty()) return "";
        int k = json.indexOf("url_list");
        int from = k < 0 ? 0 : k;
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("\"(https?://[^\"]+)\"")
                .matcher(json.substring(from));
        if (!m.find()) return "";
        return unesc(m.group(1));
    }

    /**
     * 取出 `"key":{ ... }` 这一段（花括号配对，跳过字符串内的括号）。
     * 用来分开读 profile_info 这种嵌套对象，避免和外层同名 key 串味。
     */
    private static String seg(String json, String key) {
        if (json == null) return "";
        String pat = "\"" + key + "\"";
        int k = json.indexOf(pat);
        if (k < 0) return "";
        int i = json.indexOf('{', k + pat.length());
        if (i < 0) return "";
        int depth = 0;
        boolean inStr = false;
        for (int p = i; p < json.length(); p++) {
            char c = json.charAt(p);
            if (inStr) {
                if (c == '\\') { p++; continue; }
                if (c == '"') inStr = false;
                continue;
            }
            if (c == '"') { inStr = true; continue; }
            if (c == '{') depth++;
            else if (c == '}') {
                depth--;
                if (depth == 0) return json.substring(i, p + 1);
            }
        }
        return "";
    }

    /** 只抠一个数字字段，找不到返回空串。 */
    private static String num(String json, String key) {
        if (json == null) return "";
        Matcher m = Pattern.compile("\"" + key + "\"\\s*:\\s*(\\d{4,20})").matcher(json);
        return m.find() ? m.group(1) : "";
    }

    /** 我自己的头像直链（profile/self 里的 avatar_larger.url_list[0]） */
    public static String selfAvatar(String cookie) {
        String url = "https://api3-core-c.amemv.com/aweme/v1/user/profile/self/?"
                + profileQuery(true);
        try {
            return avatarOf(get(url, cookie));
        } catch (Throwable e) {
            return "";
        }
    }

    /** 账号归属地（store_region，原样返回 "cn-gd"）。 */

    public static String selfRegion(String cookie) {
        String url = "https://api3-core-c.amemv.com/aweme/v1/user/profile/self/?"
                + profileQuery(true);
        try {
            return str(profileSelfUser(get(url, cookie)), "store_region");
        } catch (Throwable e) {
            return "";
        }
    }

    /**
     * 自己的二级归属地（省·市）。
     * README8 实测：它在 user.profile_info.ip_location_v2，不在 user 顶层 ——
     * 必须先切出 profile_info 那一段再读，否则会读到外层别的同名 key。
     */
    public static String selfRegionDetail(String cookie) {
        String url = "https://api3-core-c.amemv.com/aweme/v1/user/profile/self/?"
                + profileQuery(true);
        try {
            String body = get(url, cookie);
            String pi = seg(body, "profile_info");
            String v2 = pi.isEmpty() ? "" : str(pi, "ip_location_v2");
            if (!v2.isEmpty()) return v2;
            return str(profileSelfUser(body), "ip_location");
        } catch (Throwable e) {
            return "";
        }
    }

    /**
     * 别人的账号归属地。profile/other 只认 user_id，sec_user_id 带上是提高返回完整度。
     * 被限流时返回空串，调用方缓存住别再打。
     */
    public static String userRegion(long uid, String secUid, String cookie) {
        if (uid <= 0) return "";
        StringBuilder url = new StringBuilder("https://api3-core-c.amemv.com/aweme/v1/user/profile/other/?")
                .append(profileQuery(false))
                .append("&user_id=").append(uid);
        if (secUid != null && !secUid.isEmpty()) {
            try {
                url.append("&sec_user_id=").append(URLEncoder.encode(secUid, "UTF-8"));
            } catch (Throwable ignored) { }
        }
        try {
            String body = get(url.toString(), cookie);
            // profile/other 的 user 可能为 null，先取 user 对象再读字段
            String u = str(body, "store_region");
            if (!u.isEmpty()) return u;
        } catch (Throwable ignored) { }

        /*
         * App 端接口拿不到就退到 Web 端。
         *
         * 这是实测出来的差异（2026-12-10）：
         *   App 端  api3-core-c.amemv.com/…/profile/other/   → HTTP 200 但 body 空
         *   App 端  api3-core-c.amemv.com/…/profile/self/    → 有 store_region
         *   Web 端  www.douyin.com/aweme/v1/web/user/profile/other/ → 有 ip_location
         *
         * 也就是说「查别人的归属地」这条 App 接口已经不返回内容了，
         * 而 Web 端还在给，字段名也不一样：Web 端是 **ip_location**
         * （值形如「IP属地：广东」），不是 store_region。
         * 上一版只读 store_region、只打 App 端，所以归属地整个消失了。
         */
        try {
            String web = getUserProfileWeb(uid, secUid, cookie);
            String loc = str(web, "ip_location");
            if (!loc.isEmpty()) {
                // 「IP属地：广东」→ 广东（只留地区名）
                int p = loc.indexOf('：');
                if (p < 0) p = loc.indexOf(':');
                if (p >= 0) loc = loc.substring(p + 1).trim();
                return loc;
            }
        } catch (Throwable ignored) { }
        return "";
    }

    /**
     * Web 端的用户资料接口（游客态也能打，登录态字段更全）。
     *
     * 和 App 端那套的区别不只是域名：参数用的是 webapp 一组
     * （aid=6383 / device_platform=webapp），UA 必须是浏览器 UA，
     * 用 App 的 UA 打这个域名会回空。
     */
    public static String getUserProfileWeb(long uid, String secUid, String cookie) throws Exception {
        StringBuilder url = new StringBuilder("https://www.douyin.com/aweme/v1/web/user/profile/other/?")
                .append("device_platform=webapp&aid=6383&channel=channel_pc_web")
                .append("&publish_video_strategy_type=2&version_code=170400&version_name=17.4.0")
                .append("&cookie_enabled=true&platform=PC");
        // 这个接口认 sec_user_id 更准，没有就用 user_id（两个都带也能过）
        if (secUid != null && !secUid.isEmpty()) {
            url.append("&sec_user_id=").append(URLEncoder.encode(secUid, "UTF-8"));
        }
        if (uid > 0) url.append("&user_id=").append(uid);
        return getWeb(url.toString(), cookie);
    }

    /** Web 端请求：浏览器 UA + douyin Referer */
    private static String getWeb(String url, String cookie) throws Exception {
        java.net.HttpURLConnection c =
                (java.net.HttpURLConnection) new URL(url).openConnection();
        c.setRequestMethod("GET");
        c.setConnectTimeout(8000);
        c.setReadTimeout(12000);
        c.setRequestProperty("User-Agent",
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                        + "(KHTML, like Gecko) Chrome/147.0.0.0 Safari/537.36");
        c.setRequestProperty("Referer", "https://www.douyin.com/");
        c.setRequestProperty("Accept", "application/json, text/plain, */*");
        if (cookie != null && !cookie.trim().isEmpty()) {
            c.setRequestProperty("Cookie", cookie);
        }
        int code = c.getResponseCode();
        InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        if (in != null) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            in.close();
        }
        return new String(bo.toByteArray(), "UTF-8");
    }

    private static String profileSelfUser(String body) {
        return body == null ? "" : body;
    }

    // ------------------------------------------------------- 聊天气泡（README-bubble.md）

    /** 气泡三件套：{id, source, exp, host}。host 只用来写日志，方便定位是哪个域名给的。 */
    public static String[] selfBubble(String cookie) {
        String[] out = {"", "", "", ""};
        /*
         * 三个域名都试一遍，谁有值用谁的。
         *
         * web 那个（www.douyin.com）最贴 README，但它对 lib 里的签名器有依赖（a_bogus），
         * 原生请求经常被回 status_code=8；snssdk 那个是 App 自己的域名，cookie 有效就给数据；
         * api3-core 是资料接口的正式入口，字段最全（avatar/store_region 都在这里）。
         *
         * im_bubble_* 这三个字段不一定每个域名都下发 —— 实测过 web 侧有、api3-core 有时缺，
         * 所以不取第一个成功的，而是三个都打一次，谁给值算谁的。
         */
        String[][] hosts = {
                {"https://aweme.snssdk.com/aweme/v1/web/user/profile/self/?device_platform=webapp&aid=6383", "snssdk"},
                {"https://api3-core-c.amemv.com/aweme/v1/user/profile/self/?" + profileQuery(true), "api3"},
                {"https://www.douyin.com/aweme/v1/web/user/profile/self/?device_platform=webapp&aid=6383", "web"},
        };
        for (String[] h : hosts) {
            try {
                String body = get(h[0], cookie);
                if (body == null || body.isEmpty()) continue;
                String id = str(body, "im_bubble_id");
                if (id.isEmpty()) id = num(body, "im_bubble_id");
                if (id.isEmpty()) continue;
                String src = str(body, "im_bubble_source");
                if (src.isEmpty()) src = num(body, "im_bubble_source");
                String exp = str(body, "im_bubble_exp");
                if (exp.isEmpty()) exp = num(body, "im_bubble_exp");
                out[0] = id;
                out[1] = src;
                out[2] = exp;
                out[3] = h[1];
                return out;
            } catch (Throwable ignored) { }
        }
        return out;
    }

    /**
     * 这个 bubble_id 在服务端库里到底有没有？
     *
     * 为什么要查：服务端**不校验归属**（README-pure-python-send 实测过假 id 也照收），
     * 但客户端渲染时拿 id 去 detail_list 查九宫格贴图，查不到就静默降级成默认气泡 ——
     * 表现就是「发成功了、对方看到的是没气泡」。
     *
     * 更坑的一种：19 位 id 走 JS 的 JSON.parse 会丢精度（2^53 以上），
     * 7684478122070197812 会被读成 7684478122070198000，那个 id 当然查不到。
     * 所以这里直接看原始响应里有没有 bubble_list。
     */
    public static boolean bubbleExists(String cookie, String bubbleId) {
        if (bubbleId == null || bubbleId.isEmpty()) return false;
        String url = "https://www.douyin.com/aweme/v1/web/im/bubble/detail_list/"
                + "?device_platform=webapp&aid=6383&bubble_id=" + bubbleId
                + "&need_user_current_bubble=true";
        try {
            String body = get(url, cookie);
            if (body == null || body.isEmpty()) return false;
            return body.indexOf("\"bubble_list\"") >= 0 && body.indexOf("\"bubble_id\"") >= 0;
        } catch (Throwable e) {
            return false;
        }
    }
}
