package com.douyin.im;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UnsupportedEncodingException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.TreeMap;
import java.util.zip.CRC32;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * 抖音私信原生媒体上传（图片 / 文件 / 视频）。
 *
 * 依据工作区 douyin-im-re/README-send-media.md 的实测结论，全链路纯 HTTP：
 *
 * <pre>
 * ① GET  /aweme/v1/web/im/upload/config/v2/        ← 拿 STS 凭证
 * ② GET  vod.bytedanceapi.com?Action=ApplyUploadInner
 * ③ POST https://&lt;UploadHost&gt;/upload/v1/&lt;StoreUri&gt;   ← 传文件本体
 * ④ POST vod.bytedanceapi.com?Action=CommitUploadInner
 * ⑤ cmd 100 v1/message/send
 * </pre>
 *
 * 以前 uploadFile 走 catbox.moe 第三方图床，发出去是「链接」而不是原生文件。
 * 这份实现换成抖音自己的 TOS 通道，发出去的就是真正的图片/文件/视频消息。
 *
 * 三个必须照抄的细节（README 第八节「五个坑」）：
 *   · Content-CRC32 必须是 8 位**小写** hex，大写或 base64 直接 4007
 *   · 文件也必须走 FileType=image + public_image_config 的 space，
 *     因为 object 通道（aweme_im_files）commit 时不返回 Encryption，拿不到 skey
 *   · object / video 的 commit 必须把 EncryptionMode / EncryptionKey 放 **query**，
 *     否则返回里没有 Encryption
 */
public final class Uploader {

    private Uploader() { }

    private static final String VOD = "vod.bytedanceapi.com";
    private static final String CFG_URL =
            "https://www.douyin.com/aweme/v1/web/im/upload/config/v2/"
                    + "?device_platform=webapp&aid=6383";

    /** AWS V4 签名用 */
    private static final String SVC = "vod";
    private static final String REGION = "cn-north-1";

    /** STS 凭证缓存：有效期约 24 小时，按 uid 区分 */
    private static Sts cached;
    private static String cachedFor = "";

    /** 一套 STS 凭证 */
    public static final class Sts {
        public String accessKeyId = "";
        public String secretAccessKey = "";
        public String sessionToken = "";
        public String spaceName = "";
        public long expireAt;
    }

    /** 上传成功的产物 */
    public static final class Upper {
        public String uri = "";        // CommitUploadInner 的 Uri
        public String skey = "";       // SecretKey —— 消息 JSON 里的 skey
        public String md5 = "";        // SourceMd5（明文 md5）
        public String vid = "";        // 仅视频
        public long size;              // 明文字节数
        public boolean ok;
        public String error = "";
    }

    // ------------------------------------------------------------ STS 凭证

    /**
     * 拿上传凭证。
     *
     * 返回 body 里有三套配置，它们共用同一套 AK/SK/SessionToken，
     * 只有 space_name 不同：
     *   inner_image_config  → maya_review（审核用图，不用）
     *   public_image_config → zhenzhen（图片/视频/文件都走这里）
     *   public_file_config  → aweme_im_files（纯文件，但拿不到 skey，见上）
     *
     * 所以统一用 public_image_config。
     */
    public static Sts creds(String cookie) throws Exception {
        String uid = AppState.uid == null ? "" : AppState.uid;
        if (cached != null && uid.equals(cachedFor)
                && (cached.expireAt == 0 || cached.expireAt * 1000L > System.currentTimeMillis())) {
            return cached;
        }
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(CFG_URL).openConnection();
            c.setRequestMethod("GET");
            c.setConnectTimeout(10000);
            c.setReadTimeout(20000);
            c.setRequestProperty("User-Agent", ImClient.uaDesktop());
            if (cookie != null && !cookie.isEmpty()) c.setRequestProperty("Cookie", cookie);
            c.connect();
            if (c.getResponseCode() != 200) throw new Exception("config HTTP " + c.getResponseCode());
            String body = readAll(c.getInputStream());

            String seg = seg(body, "public_image_config");
            if (seg == null) throw new Exception("没拿到 public_image_config");

            Sts s = new Sts();
            s.accessKeyId = pick(seg, "access_key_id");
            s.secretAccessKey = pick(seg, "secret_access_key");
            s.sessionToken = pick(seg, "session_token");
            s.spaceName = pick(seg, "space_name");
            try { s.expireAt = Long.parseLong(pick(seg, "expire_at")); } catch (Exception ignored) { }
            if (s.spaceName.isEmpty()) s.spaceName = "zhenzhen";
            if (s.accessKeyId.isEmpty() || s.sessionToken.isEmpty()) {
                throw new Exception("凭证字段不全（可能 cookie 失效）");
            }
            cached = s;
            cachedFor = uid;
            return s;
        } finally {
            if (c != null) try { c.disconnect(); } catch (Throwable ignored) { }
        }
    }

    // ------------------------------------------------------------ 上传主流程

    /**
     * 上传一张图片。
     *
     * @param data     原图字节
     * @param fileName 文件名（只用来判 gif）
     */
    public static Upper image(String cookie, byte[] data, String fileName) {
        return run(cookie, data, "image", isGif(fileName) ? "gif" : "image");
    }

    /**
     * 上传一个文件。
     *
     * ⚠ 必须走 FileType=image 而不是 object ——
     * object 通道（aweme_im_files）在 commit 时**不返回 Encryption**，
     * 拿不到 skey，消息发出去对方也解不开（README 坑 3）。
     */
    public static Upper file(String cookie, byte[] data, String fileName) {
        return run(cookie, data, "image", "image");
    }

    /** 上传一段视频（还需要单独上传一张封面，见 {@link #posterOf}）。 */
    public static Upper video(String cookie, byte[] data, String fileName) {
        return run(cookie, data, "video", "video");
    }

    private static Upper run(String cookie, byte[] data, String fileType, String funcKey) {
        Upper u = new Upper();
        u.size = data == null ? 0 : data.length;
        try {
            if (data == null || data.length == 0) {
                u.error = "空文件";
                return u;
            }
            Sts sts = creds(cookie);
            Apply a = apply(sts, fileType, data.length);
            if (a == null) { u.error = "ApplyUploadInner 失败"; return u; }

            if (!put(a, data)) { u.error = "上传本体失败（可能是 CRC32 不匹配）"; return u; }

            Commit cm = commit(sts, a, FUNCS(funcKey));
            if (cm == null) { u.error = "CommitUploadInner 失败"; return u; }

            u.uri = cm.uri;
            u.skey = cm.skey;
            u.md5 = cm.md5;
            u.vid = a.vid;
            u.ok = !u.uri.isEmpty() && !u.skey.isEmpty();
            if (!u.ok) u.error = "commit 没返回 Uri/SecretKey";
            return u;
        } catch (Throwable e) {
            u.error = String.valueOf(e);
            return u;
        }
    }

    // ------------------------------------------------------------ Apply

    /** ApplyUploadInner 的返回（image/object 与 video 结构不同，这里拉平） */
    private static final class Apply {
        String storeUri = "";
        String auth = "";
        String sessionKey = "";
        String host = "";
        String encKey = "";
        String vid = "";
    }

    private static Apply apply(Sts sts, String fileType, long size) throws Exception {
        Map<String, String> p = new TreeMap<String, String>();
        p.put("Action", "ApplyUploadInner");
        p.put("Version", "2020-11-19");
        p.put("SpaceName", sts.spaceName);
        p.put("FileType", fileType);
        p.put("IsInner", "1");
        p.put("NeedFallback", "true");
        p.put("FileSize", String.valueOf(size));
        p.put("OpenGcmEnc", "true");

        String body = vodGet(sts, p);
        if (body == null) return null;

        Apply a = new Apply();
        /*
         * 两种返回结构（README 坑 5）：
         *   image / object → Result.UploadAddress.{StoreInfos,UploadHosts,SessionKey}
         *   video          → Result.InnerUploadAddress.UploadNodes[0].{StoreInfos,UploadHost,Vid}
         * 取错就 NullPointer。
         */
        String uploadAddress = seg(body, "UploadAddress");
        String inner = seg(body, "InnerUploadAddress");
        String node = inner == null ? null : seg(inner, "UploadNodes");

        String src = uploadAddress;
        if (src == null) {
            // video：取 UploadNodes 数组里的第一个对象
            src = node == null ? null : firstObject(node);
        }
        if (src == null) return null;

        String storeInfos = seg(src, "StoreInfos");
        if (storeInfos != null) {
            String si = firstObject(storeInfos);
            if (si != null) {
                a.storeUri = pick(si, "StoreUri");
                a.auth = pick(si, "Auth");
            }
        }
        // UploadHosts 是数组；video 用的是单个 UploadHost
        String hosts = seg(src, "UploadHosts");
        if (hosts != null) a.host = firstString(hosts);
        if (a.host.isEmpty()) a.host = pick(src, "UploadHost");
        a.sessionKey = pick(src, "SessionKey");
        if (a.sessionKey.isEmpty() && inner != null) a.sessionKey = pick(inner, "SessionKey");
        a.vid = pick(src, "Vid");

        String adv = seg(body, "AdvanceOption");
        if (adv != null) a.encKey = pick(adv, "EncryptionKey");

        if (a.storeUri.isEmpty() || a.host.isEmpty()) return null;
        return a;
    }

    // ------------------------------------------------------------ PUT 本体

    private static boolean put(Apply a, byte[] data) throws Exception {
        String url = "https://" + a.host + "/upload/v1/" + a.storeUri;
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            // 注意是 POST 不是 PUT（README 第五节）
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setConnectTimeout(15000);
            c.setReadTimeout(180000);
            c.setRequestProperty("Authorization", a.auth);
            // 8 位小写 hex，大写会 4007（README 坑 1）
            c.setRequestProperty("Content-CRC32", crc32hex(data));
            c.setRequestProperty("Content-Type", "application/octet-stream");
            if (!a.encKey.isEmpty()) {
                c.setRequestProperty("X-Upload-Server-Gcm-Encryption-Mode", "aes-256-gcm");
                c.setRequestProperty("X-Upload-Server-Gcm-Encryption-Key", a.encKey);
            }
            OutputStream o = c.getOutputStream();
            o.write(data);
            o.flush();
            o.close();
            if (c.getResponseCode() != 200) return false;
            String r = readAll(c.getInputStream());
            // {"code":2000,"message":"Success",...}
            return r != null && r.contains("2000");
        } finally {
            if (c != null) try { c.disconnect(); } catch (Throwable ignored) { }
        }
    }

    // ------------------------------------------------------------ Commit

    private static final class Commit {
        String uri = "";
        String skey = "";
        String md5 = "";
    }

    private static Commit commit(Sts sts, Apply a, String funcsJson) throws Exception {
        Map<String, String> p = new TreeMap<String, String>();
        p.put("Action", "CommitUploadInner");
        p.put("Version", "2020-11-19");
        p.put("SpaceName", sts.spaceName);
        /*
         * object / video 必须把加密参数放 query，否则返回里没有 Encryption
         * （README 坑 4）。image 其实放了也无害，统一加上更稳。
         */
        if (!a.encKey.isEmpty()) {
            p.put("EncryptionMode", "3");
            p.put("EncryptionKey", a.encKey);
        }

        String payload = "{\"SessionKey\":" + q(a.sessionKey)
                + ",\"Functions\":" + funcsJson + "}";
        String body = vodPost(sts, p, payload);
        if (body == null) return null;

        String enc = seg(body, "Encryption");
        if (enc == null) return null;

        Commit cm = new Commit();
        cm.uri = pick(enc, "Uri");
        cm.skey = pick(enc, "SecretKey");
        cm.md5 = pick(enc, "SourceMd5");
        if (cm.uri.isEmpty()) return null;
        return cm;
    }

    /**
     * CommitUploadInner 的 Functions 参数。
     *
     * PolicyParams 里的 policy-set 决定服务端生成哪几档尺寸：
     *   图片 check,thumb,medium,large —— 对应解密后那四个 *_url_list
     *   gif   still + 480x480
     *   视频  medium
     */
    private static String FUNCS(String key) {
        if ("gif".equals(key)) {
            return "[{\"Name\":\"Encryption\",\"Input\":{\"Config\":{\"copies\":\"cipher_v2\"},"
                    + "\"PolicyParams\":{\"policy-set\":\"still\","
                    + "\"still-width\":\"480\",\"still-height\":\"480\"}}}]";
        }
        if ("video".equals(key)) {
            return "[{\"Name\":\"Encryption\",\"Input\":{\"Config\":"
                    + "{\"copies\":\"cipher_v2\",\"aes_chunk_size\":\"524288\"},"
                    + "\"PolicyParams\":{\"policy-set\":\"medium\"}}}]";
        }
        return "[{\"Name\":\"Encryption\",\"Input\":{\"Config\":{\"copies\":\"cipher_v2\"},"
                + "\"PolicyParams\":{\"policy-set\":\"check,thumb,medium,large\"}}}]";
    }

    // ------------------------------------------------------------ AWS V4 签名

    /**
     * AWS V4 签名（抖音版）。
     *
     * 和标准 S3 有三处不同，都踩过：
     *   · SignedHeaders 用 **分号** 拼（写成换行会 400 InvalidHeader）
     *   · service 名是 vod（不是 tos / imagex）
     *   · 签名头只有 host / x-amz-date / x-amz-security-token 三个
     */
    private static String[] sign(String host, String method, String path,
                                 Map<String, String> params, Sts sts, byte[] body)
            throws Exception {
        SimpleDateFormat f1 = new SimpleDateFormat("yyyyMMdd'T'HHmmss'Z'", Locale.US);
        SimpleDateFormat f2 = new SimpleDateFormat("yyyyMMdd", Locale.US);
        f1.setTimeZone(TimeZone.getTimeZone("UTC"));
        f2.setTimeZone(TimeZone.getTimeZone("UTC"));
        Date now = new Date();
        String amz = f1.format(now);
        String ds = f2.format(now);
        String payloadHash = sha256hex(body == null ? new byte[0] : body);

        TreeMap<String, String> h = new TreeMap<String, String>();
        h.put("host", host);
        h.put("x-amz-date", amz);
        h.put("x-amz-security-token", sts.sessionToken);

        // canonical query：key 排序 + RFC3986 编码
        StringBuilder cq = new StringBuilder();
        List<String> keys = new ArrayList<String>(params.keySet());
        Collections.sort(keys);
        for (String k : keys) {
            if (cq.length() > 0) cq.append('&');
            cq.append(rfc3986(k)).append('=').append(rfc3986(params.get(k)));
        }

        StringBuilder ch = new StringBuilder();
        StringBuilder sh = new StringBuilder();
        for (String k : h.keySet()) {
            ch.append(k).append(':').append(h.get(k).trim()).append('\n');
            if (sh.length() > 0) sh.append(';');
            sh.append(k);
        }

        String creq = method + "\n" + path + "\n" + cq + "\n" + ch + "\n"
                + sh + "\n" + payloadHash;
        String scope = ds + "/" + REGION + "/" + SVC + "/aws4_request";
        String stsStr = "AWS4-HMAC-SHA256\n" + amz + "\n" + scope + "\n"
                + sha256hex(creq.getBytes("UTF-8"));

        byte[] k = hmac(("AWS4" + sts.secretAccessKey).getBytes("UTF-8"), ds);
        k = hmac(k, REGION);
        k = hmac(k, SVC);
        k = hmac(k, "aws4_request");
        String sig = hex(hmac(k, stsStr));

        String auth = "AWS4-HMAC-SHA256 Credential=" + sts.accessKeyId + "/" + scope
                + ", SignedHeaders=" + sh + ", Signature=" + sig;
        return new String[]{auth, amz, sts.sessionToken};
    }

    private static String vodGet(Sts sts, Map<String, String> params) throws Exception {
        String[] sa = sign(VOD, "GET", "/", params, sts, new byte[0]);
        sa[2] = sts.sessionToken;
        String url = "https://" + VOD + "/?" + query(params);
        return http("GET", url, sa, null, null);
    }

    private static String vodPost(Sts sts, Map<String, String> params, String payload)
            throws Exception {
        byte[] body = payload.getBytes("UTF-8");
        String[] sa = sign(VOD, "POST", "/", params, sts, body);
        sa[2] = sts.sessionToken;
        String url = "https://" + VOD + "/?" + query(params);
        return http("POST", url, sa, "application/json", body);
    }

    private static String http(String method, String url, String[] sa,
                               String contentType, byte[] body) throws Exception {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setRequestMethod(method);
            c.setConnectTimeout(12000);
            c.setReadTimeout(60000);
            c.setRequestProperty("Authorization", sa[0]);
            c.setRequestProperty("x-amz-date", sa[1]);
            // session token 必须显式带上（签名里也签了它）
            if (sa.length > 2 && sa[2] != null) c.setRequestProperty("x-amz-security-token", sa[2]);
            if (contentType != null) c.setRequestProperty("Content-Type", contentType);
            if (body != null) {
                c.setDoOutput(true);
                OutputStream o = c.getOutputStream();
                o.write(body);
                o.flush();
                o.close();
            }
            int code = c.getResponseCode();
            InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            String r = in == null ? "" : readAll(in);
            if (code >= 400) return null;
            return r;
        } finally {
            if (c != null) try { c.disconnect(); } catch (Throwable ignored) { }
        }
    }

    private static String query(Map<String, String> p) throws Exception {
        StringBuilder sb = new StringBuilder();
        List<String> keys = new ArrayList<String>(p.keySet());
        Collections.sort(keys);
        for (String k : keys) {
            if (sb.length() > 0) sb.append('&');
            sb.append(java.net.URLEncoder.encode(k, "UTF-8")).append('=')
              .append(java.net.URLEncoder.encode(p.get(k), "UTF-8"));
        }
        return sb.toString();
    }

    // ------------------------------------------------------------ 小工具

    private static boolean isGif(String name) {
        return name != null && name.toLowerCase(Locale.US).endsWith(".gif");
    }

    /** 8 位小写 hex 的 CRC32 */
    static String crc32hex(byte[] b) {
        CRC32 c = new CRC32();
        c.update(b, 0, b.length);
        return String.format(Locale.US, "%08x", c.getValue());
    }

    static String sha256hex(byte[] b) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        return hex(md.digest(b));
    }

    static byte[] hmac(byte[] key, String msg) throws Exception {
        Mac m = Mac.getInstance("HmacSHA256");
        m.init(new SecretKeySpec(key, "HmacSHA256"));
        return m.doFinal(msg.getBytes("UTF-8"));
    }

    static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte x : b) sb.append(String.format(Locale.US, "%02x", x & 0xff));
        return sb.toString();
    }

    static String md5hex(byte[] b) {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            return hex(md.digest(b));
        } catch (Throwable e) {
            return "";
        }
    }

    private static String rfc3986(String s) throws UnsupportedEncodingException {
        return java.net.URLEncoder.encode(s, "UTF-8")
                .replace("+", "%20").replace("*", "%2A").replace("%7E", "~");
    }

    private static String readAll(InputStream in) throws Exception {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
        in.close();
        return new String(bo.toByteArray(), "UTF-8");
    }

    /**
     * 从 JSON 原文里取某个 key 的字符串值（不引 gson）。
     *
     * 只处理我们关心的两种情况：值是字符串、或值是数字（当字符串返回）。
     * 嵌套对象/数组返回 "" —— 需要它们的地方用 seg() 拿原文。
     */
    static String pick(String s, String key) {
        if (s == null || key == null) return "";
        String pat = "\"" + key + "\"";
        int i = s.indexOf(pat);
        if (i < 0) return "";
        int c = s.indexOf(':', i + pat.length());
        if (c < 0) return "";
        int p = c + 1;
        while (p < s.length() && Character.isWhitespace(s.charAt(p))) p++;
        if (p >= s.length()) return "";
        char ch = s.charAt(p);
        if (ch == '"') {
            int e = p + 1;
            StringBuilder sb = new StringBuilder();
            while (e < s.length()) {
                char x = s.charAt(e);
                if (x == '\\' && e + 1 < s.length()) { sb.append(s.charAt(e + 1)); e += 2; continue; }
                if (x == '"') break;
                sb.append(x);
                e++;
            }
            return sb.toString();
        }
        // 数字 / true / false
        int e = p;
        while (e < s.length() && ",}] \n\r\t".indexOf(s.charAt(e)) < 0) e++;
        String v = s.substring(p, e).trim();
        return "null".equals(v) ? "" : v;
    }

    /**
     * 取某个 key 对应的**原文片段**（对象或数组，含括号）。
     *
     * STS 凭证和 vod 返回里到处是嵌套结构，必须拿到完整片段才能继续往里抠。
     * 找不到返回 null。
     */
    static String seg(String s, String key) {
        if (s == null || key == null) return null;
        String pat = "\"" + key + "\"";
        int i = s.indexOf(pat);
        if (i < 0) {
            // 有些返回里 key 不带引号（数组元素），再试裸的
            i = s.indexOf(key);
            if (i < 0) return null;
        }
        int c = s.indexOf(':', i);
        if (c < 0) return null;
        int p = c + 1;
        while (p < s.length() && Character.isWhitespace(s.charAt(p))) p++;
        if (p >= s.length()) return null;
        char open = s.charAt(p);
        if (open != '{' && open != '[') return null;
        char close = open == '{' ? '}' : ']';
        int depth = 0;
        boolean inStr = false;
        for (int k = p; k < s.length(); k++) {
            char x = s.charAt(k);
            if (inStr) {
                if (x == '\\') { k++; continue; }
                if (x == '"') inStr = false;
                continue;
            }
            if (x == '"') { inStr = true; continue; }
            if (x == open) depth++;
            else if (x == close) {
                depth--;
                if (depth == 0) return s.substring(p, k + 1);
            }
        }
        return null;
    }

    /** JSON 字符串转义（带引号） */
    static String q(String v) {
        if (v == null) return "\"\"";
        StringBuilder sb = new StringBuilder("\"");
        for (int i = 0; i < v.length(); i++) {
            char c = v.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default: sb.append(c);
            }
        }
        return sb.append('"').toString();
    }

    /** 数组里第一个对象的原文 */
    private static String firstObject(String arr) {
        int a = arr.indexOf('{');
        if (a < 0) return null;
        int depth = 0;
        for (int i = a; i < arr.length(); i++) {
            char c = arr.charAt(i);
            if (c == '{') depth++;
            else if (c == '}') {
                depth--;
                if (depth == 0) return arr.substring(a, i + 1);
            }
        }
        return null;
    }

    /** 字符串数组里第一个元素 */
    private static String firstString(String arr) {
        int a = arr.indexOf('"');
        if (a < 0) return "";
        int b = arr.indexOf('"', a + 1);
        if (b < 0) return "";
        return arr.substring(a + 1, b);
    }
}
