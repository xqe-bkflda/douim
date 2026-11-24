package com.douyin.im;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * 抖音私信图片解密（网页版 imageDecryptor 的 Java 复刻）。
 *
 * 逆向来源见工作区 imgdec/README-img-decrypt.md，
 * 原算法在 pcim/static/js/async/3650.*.js：
 *
 * <pre>
 *   let n = {name:"AES-GCM", iv: e};                       // e = 密文前 12 字节
 *   let o = await crypto.subtle.importKey("raw", r, n, !1, ["decrypt"]);
 *   return crypto.subtle.decrypt(n, o, t);
 *
 *   async function v(t, r, e) {                            // t=decrypt, r=密文, e=skey
 *     let o = e.match(/[\da-f]{2}/gi);
 *     if (!o) return Promise.resolve(r);                   // skey 不是 hex → 原样返回
 *     let i = new Uint8Array(o.map(t => parseInt(t, 16)));
 *     return t(r.slice(12), i.buffer, r.slice(0, 12));
 *     //        ↑密文去前12   ↑key        ↑IV
 *   }
 * </pre>
 *
 * 也就是说：
 *   · 算法 AES-256-GCM，key = bytes.fromhex(skey)（64 位 hex = 32 字节）
 *   · IV / nonce = 密文前 12 字节
 *   · 待解密数据 = 密文 [12:]，tag 是 GCM 标准 16 字节（在尾部）
 *   · skey 不是 hex 就等于没加密，原样当图片用
 *
 * 四个尺寸（origin / large / medium / thumb）**各自独立加密**，同一把 skey、不同 IV，
 * 所以要显示原图必须取 origin_url_list[0]，不能拿 thumb 凑。
 *
 * 解密后的真实格式：origin 是 **HEIC**（`ftyp heic`），large/medium/thumb 是 WebP。
 * 这两个格式 Android 9 以下都不认，所以 {@link #decode} 里还有一层兜底：
 * 先把首字节交给 BitmapFactory，失败再交给 {@link Heic#decode} 走软解。
 */
public final class ImgDec {

    private ImgDec() { }

    /** GCM 的 IV 长度，网页端写死 12 */
    private static final int IV_LEN = 12;

    /** 解密后可能是这几种；顺序按实测频率排 */
    public static final String FMT_HEIC = "heic";
    public static final String FMT_WEBP = "webp";
    public static final String FMT_JPEG = "jpg";
    public static final String FMT_PNG = "png";

    private static final String UA = ImClient.uaDesktop();

    // ------------------------------------------------------------- 加解密

    /**
     * 网页端 `ax(cipher, skey)` 的等价实现。
     *
     * skey 不是 hex（或为空）时**原样返回** —— 这正是网页端的行为：
     * `if (!o) return Promise.resolve(r)`。有些图片消息压根没加密，
     * 统一走这里就不用在外面再判一次。
     */
    public static byte[] aesGcmDecrypt(byte[] cipher, String skey) {
        if (cipher == null || cipher.length == 0) return cipher;
        if (!isHex(skey)) return cipher;
        byte[] key = fromHex(skey);
        if (key.length != 32) return cipher;            // 不是 256 位，别猜，原样放行
        if (cipher.length < IV_LEN + 16) return cipher;  // 短于 IV+tag，解不出来
        try {
            byte[] iv = new byte[IV_LEN];
            System.arraycopy(cipher, 0, iv, 0, IV_LEN);
            byte[] body = new byte[cipher.length - IV_LEN];
            System.arraycopy(cipher, IV_LEN, body, 0, body.length);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"),
                    new GCMParameterSpec(128, iv));
            return c.doFinal(body);
        } catch (Throwable e) {
            /*
             * 标签校验失败 = 这把 skey 对不上这条密文（换了图 / 换了尺寸）。
             * 不抛给上层 —— 上层只有「显示不显示」两种结果，抛异常还得再包一层。
             */
            return null;
        }
    }

    /** skey 必须是偶数长度的纯 hex（网页端正则 `[\da-f]{2}` 全局匹配）。 */
    public static boolean isHex(String s) {
        if (s == null) return false;
        int n = s.length();
        if (n == 0 || (n & 1) != 0) return false;
        for (int i = 0; i < n; i++) {
            char ch = s.charAt(i);
            boolean hex = (ch >= '0' && ch <= '9') || (ch >= 'a' && ch <= 'f') || (ch >= 'A' && ch <= 'F');
            if (!hex) return false;
        }
        return true;
    }

    private static byte[] fromHex(String s) {
        int n = s.length() / 2;
        byte[] out = new byte[n];
        for (int i = 0; i < n; i++) {
            out[i] = (byte) Integer.parseInt(s.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }

    // ------------------------------------------------------------- 取图

    /**
     * 下一张密文图（CDN 裸链，不需要 cookie，但 UA 必须是桌面 Chrome，
     * 签名参数一个都不能动 —— README「前提」第 3 条）。
     */
    public static byte[] fetch(String url) {
        if (url == null || !url.startsWith("http")) return null;
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(8000);
            c.setReadTimeout(20000);
            c.setRequestProperty("User-Agent", UA);
            c.setRequestProperty("Referer", "https://www.douyin.com/");
            c.connect();
            if (c.getResponseCode() != 200) return null;
            InputStream in = c.getInputStream();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                if (out.size() > 24 * 1024 * 1024) break;   // 原图也不会超过这个数
            }
            in.close();
            return out.toByteArray();
        } catch (Throwable e) {
            return null;
        } finally {
            if (c != null) try { c.disconnect(); } catch (Throwable ignored) { }
        }
    }

    /**
     * 一条消息 → 解密后的原图字节。全流程：拉密文 → AES-GCM → 得到真图片字节。
     *
     * url 为空时返回 null（不会去猜 oid，那要走 batch_build_image，得有 cookie）。
     */
    public static byte[] pull(String url, String skey) {
        byte[] raw = fetch(url);
        if (raw == null || raw.length == 0) return null;
        byte[] plain = aesGcmDecrypt(raw, skey);
        if (plain == null || plain.length == 0) return null;
        return plain;
    }

    // ------------------------------------------------------------- 认格式

    /** 按文件头认真实格式（解密后才知道是不是 HEIC）。 */
    public static String sniff(byte[] b) {
        if (b == null || b.length < 12) return "";
        if ((b[0] & 0xff) == 0xff && (b[1] & 0xff) == 0xd8) return FMT_JPEG;
        if ((b[0] & 0xff) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G') return FMT_PNG;
        if (b[0] == 'G' && b[1] == 'I' && b[2] == 'F') return "gif";
        if (b[0] == 'R' && b[1] == 'I' && b[2] == 'F' && b[3] == 'F'
                && b[8] == 'W' && b[9] == 'E' && b[10] == 'B' && b[11] == 'P') return FMT_WEBP;
        // ISO-BMFF：前 4 字节是 box 长度，5..8 是 "ftyp"，9..12 是 brand
        if (b[4] == 'f' && b[5] == 't' && b[6] == 'y' && b[7] == 'p') {
            String brand = new String(b, 8, 4);
            if (brand.equals("heic") || brand.equals("heix") || brand.equals("hevc")
                    || brand.equals("heim") || brand.equals("heis")
                    || brand.equals("mif1") || brand.equals("msf1")) {
                return FMT_HEIC;
            }
            if (brand.equals("avif") || brand.equals("avis")) return "avif";
        }
        return "";
    }

    /** 给缓存文件挑后缀（MediaCache 用得到）。 */
    public static String extOf(String fmt) {
        if (fmt == null || fmt.isEmpty()) return ".img";
        if (fmt.equals(FMT_JPEG)) return ".jpg";
        return "." + fmt;
    }

    // ------------------------------------------------------------- 落成位图

    /**
     * 字节 → Bitmap。
     *
     * 顺序：
     *   ① BitmapFactory 直接解（JPEG / PNG / 4.4+ 的 WebP 都走这条）；
     *   ② 还是解不出来（HEIC，或者 API 21 上的新 WebP）→ 交 {@link Heic} 软解；
     *   ③ 都不行返回 null，上层显示占位。
     *
     * 采样：长边超过 maxSide 就 inSampleSize 减半 —— 详情页大图给 2048，
     * 一张 720×1600 的 HEIC 也就 1MB 出头，不用更狠。
     */
    public static android.graphics.Bitmap decode(byte[] raw, int maxSide) {
        if (raw == null || raw.length == 0) return null;
        try {
            android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            android.graphics.BitmapFactory.decodeByteArray(raw, 0, raw.length, o);
            int w = o.outWidth, h = o.outHeight;
            int sample = 1;
            if (maxSide > 0 && w > 0 && h > 0) {
                while (w / sample > maxSide || h / sample > maxSide) sample *= 2;
            }
            o = new android.graphics.BitmapFactory.Options();
            o.inSampleSize = sample;
            o.inPreferredConfig = android.graphics.Bitmap.Config.ARGB_8888;
            android.graphics.Bitmap b = android.graphics.BitmapFactory.decodeByteArray(raw, 0, raw.length, o);
            if (b != null) return b;
        } catch (Throwable ignored) { }
        try {
            return Heic.decode(raw, maxSide);
        } catch (Throwable e) {
            return null;
        }
    }

    /** 校验解密结果对不对：data_size 就是解密后的字节数（README 实测表）。 */
    public static boolean sizeMatches(byte[] plain, long dataSize) {
        if (dataSize <= 0) return true;
        return plain != null && plain.length == dataSize;
    }

    /** 一小段可读的 sha1，用来当缓存 key（原图 URL 每次签名都变）。 */
    public static String hashOf(byte[] b) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-1");
            byte[] d = md.digest(b);
            StringBuilder sb = new StringBuilder();
            for (byte x : d) {
                int v = x & 0xff;
                if (v < 16) sb.append('0');
                sb.append(Integer.toHexString(v));
            }
            return sb.toString();
        } catch (Throwable e) {
            return Integer.toHexString(b == null ? 0 : b.length);
        }
    }
}
