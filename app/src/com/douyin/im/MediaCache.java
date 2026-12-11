package com.douyin.im;

import android.graphics.Bitmap;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 媒体缓存：把聊到过的图片、视频封面、表情包存到本地。
 *
 * 用户 m02102 第 4 条要的是三件事：
 *   1) 视频封面 / 图片 / 表情包都缓存下来（以前只有头像走 Img，正文里的图每次现下）；
 *   2) 要有开关，要有最大容量，满了自动删旧的 —— 而且优先删图片；
 *   3) 设置里能看到当前占了多少、能一键清空。
 *
 * 实现上刻意做得很土：
 *   - 缓存目录 getCacheDir()/media/，文件名 = 内容 hash + 后缀；
 *   - 索引写在同目录的 index.txt，一行「时间|字节|类型|文件名|原链接」；
 *   - 超容量时按「先图片、再其他；同类里先旧的」顺序删文件。
 *
 * 不引数据库、不引第三方库 —— 这个工程的构建链只有 android.jar，
 * 而且索引文件小到几百行，整读整写就够了。
 */
public final class MediaCache {

    private MediaCache() { }

    /** 类型：删的时候按这个排序，图片先走 */
    public static final int KIND_IMAGE = 0;   // 聊天气泡里的图片
    public static final int KIND_COVER = 1;   // 视频封面
    public static final int KIND_EMOJI = 2;   // 表情包

    private static final String INDEX = "index.txt";

    /** 一条缓存记录 */
    private static final class Rec {
        long at;        // 最近一次用到的时间（删除顺序靠它）
        long size;
        int kind;
        String name;
        String url;
    }

    private static final Object LOCK = new Object();
    private static final Map<String, Rec> RECS = new HashMap<String, Rec>();
    private static boolean loaded = false;

    private static final ExecutorService POOL = Executors.newFixedThreadPool(2);

    private static File dir() {
        File d = new File(AppCtx.get().getCacheDir(), "media");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    private static File indexFile() {
        return new File(dir(), INDEX);
    }

    /**
     * 缓存文件名。
     *
     * 用 url 的 hashCode 不够 —— 抖音的签名直链每次参数都不一样，
     * 同一张图换个签名就会重复存一份。这里用「去掉 query 的路径部分」做 key，
     * 同一张图不管签名怎么变都落同一个文件。
     */
    private static String keyOf(String url) {
        String s = url == null ? "" : url;
        int q = s.indexOf('?');
        if (q > 0) s = s.substring(0, q);
        return Integer.toHexString(s.hashCode());
    }

    private static String extOf(String url) {
        String s = url == null ? "" : url;
        int q = s.indexOf('?');
        if (q > 0) s = s.substring(0, q);
        int dot = s.lastIndexOf('.');
        if (dot < 0 || dot < s.length() - 6) return ".img";
        String e = s.substring(dot).toLowerCase();
        if (e.length() > 6) return ".img";
        return e;
    }

    private static void load() {
        if (loaded) return;
        loaded = true;
        File f = indexFile();
        if (!f.exists()) return;
        try {
            java.io.BufferedReader r = new java.io.BufferedReader(
                    new java.io.InputStreamReader(new FileInputStream(f), "UTF-8"));
            String line;
            while ((line = r.readLine()) != null) {
                String[] p = line.split("\\|", 5);
                if (p.length < 5) continue;
                Rec rc = new Rec();
                try {
                    rc.at = Long.parseLong(p[0]);
                    rc.size = Long.parseLong(p[1]);
                    rc.kind = Integer.parseInt(p[2]);
                } catch (Exception e) {
                    continue;
                }
                rc.name = p[3];
                rc.url = p[4];
                RECS.put(rc.name, rc);
            }
            r.close();
        } catch (Throwable ignored) { }
    }

    private static void save() {
        try {
            FileOutputStream out = new FileOutputStream(indexFile());
            StringBuilder sb = new StringBuilder();
            for (Rec rc : RECS.values()) {
                sb.append(rc.at).append('|').append(rc.size).append('|').append(rc.kind)
                        .append('|').append(rc.name).append('|').append(rc.url).append('\n');
            }
            out.write(sb.toString().getBytes("UTF-8"));
            out.close();
        } catch (Throwable ignored) { }
    }

    /** 缓存目录当前占用（只算 media/ 目录） */
    public static long bytes() {
        long n = 0;
        File[] fs = dir().listFiles();
        if (fs == null) return 0;
        for (File f : fs) {
            if (f.getName().equals(INDEX)) continue;
            n += f.length();
        }
        return n;
    }

    /** 消息缓存的估算大小（内存里那些 Msg 的字符串） */
    public static long msgBytes() {
        return PageChats.msgCacheBytes();
    }

    /** 总占用 = 媒体缓存 + 消息缓存（用户要求「把消息的缓存大小也记进去」） */
    public static long totalBytes() {
        return bytes() + msgBytes();
    }

    /** 已存的文件（不含索引） */
    public static int count() {
        File[] fs = dir().listFiles();
        if (fs == null) return 0;
        int n = 0;
        for (File f : fs) if (!f.getName().equals(INDEX)) n++;
        return n;
    }

    /** 人话版大小 */
    public static String human(long n) {
        if (n < 1024) return n + " B";
        if (n < 1024 * 1024) return (n / 1024) + " KB";
        return String.format("%.1f MB", n / 1048576.0);
    }

    /**
     * 已经缓存过就直接返回本地文件，没有就返回 null。
     * 不看开关 —— 开关只管「要不要主动下新的」，已经下过的还是能用。
     */
    public static File cached(String url) {
        if (url == null || url.isEmpty()) return null;
        synchronized (LOCK) {
            load();
            String name = keyOf(url) + extOf(url);
            Rec rc = RECS.get(name);
            if (rc == null) return null;
            File f = new File(dir(), name);
            if (!f.exists() || f.length() <= 0) {
                RECS.remove(name);
                return null;
            }
            rc.at = System.currentTimeMillis();
            return f;
        }
    }

    /**
     * 后台把一条媒体拉进缓存。
     *
     * 开关关着就直接返回 —— 这是用户要的「开关」：关了之后不再偷偷吃流量。
     * 已在缓存里也直接返回，不重复下。
     */
    /**
     * 预热一张 data: 内嵌图（后台解码进内存表，不落盘）。
     *
     * 接到消息的那一刻就解一次，用户翻到这条时直接出图；
     * 失败就算了，反正 into() 里还会再试一次。
     */
    public static void warmData(final String dataUrl) {
        if (dataUrl == null || !dataUrl.startsWith("data:image")) return;
        if (dataMem(dataUrl) != null) return;
        POOL.execute(new Runnable() {
            public void run() {
                Bitmap b = decodeDataUrl(dataUrl);
                if (b != null) putDataMem(dataUrl, b);
            }
        });
    }

    public static void warm(final String url, final int kind) {
        if (url == null) return;
        final String u = url.trim();
        if (!u.startsWith("http")) return;
        if (!AppState.mediaCache()) return;
        /*
         * 注意：这个方法会被 UI 线程调到（PageChats.merge 里），
         * 所以「查有没有缓存」这件事不能在这儿做 —— cached() 要读 index.txt，
         * 第一次读是磁盘 IO。全部丢给线程池，调用方立刻返回。
         */
        POOL.execute(new Runnable() {
            public void run() {
                try {
                    if (cached(u) != null) return;
                    File f = new File(dir(), keyOf(u) + extOf(u));
                    long n = download(u, f);
                    if (n <= 0) {
                        f.delete();
                        return;
                    }
                    /*
                     * 认一下文件头：不是图片就把文件删掉，别往索引里记。
                     *
                     * 为什么要这一步：EncryptUrlModel 那几条 URL（origin/large/medium/thumb）
                     * 下下来是**密文**，Content-Type 是 application/octet-stream，
                     * 首字节 1d5b9dfb…，没有任何图片文件头。以前这种密文会被当成
                     * 「下好了的图」塞进 index.txt，之后 into() 命中缓存、
                     * decodeFile 返回 null，图框永远是灰的，而且缓存里还占着位置。
                     * 现在识别出来直接丢，交给 intoOrigin 那条解密通道。
                     */
                    if (ImgDec.sniff(readHead(f, 16)).isEmpty()) {
                        f.delete();
                        return;
                    }
                    synchronized (LOCK) {
                        load();
                        Rec rc = new Rec();
                        rc.at = System.currentTimeMillis();
                        rc.size = n;
                        rc.kind = kind;
                        rc.name = f.getName();
                        rc.url = u;
                        RECS.put(rc.name, rc);
                        save();
                    }
                    trim();
                } catch (Throwable ignored) { }
            }
        });
    }

    private static long download(String url, File to) {
        HttpURLConnection c = null;
        FileOutputStream out = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(8000);
            c.setReadTimeout(15000);
            // README18：CDN 直链不验 cookie，只认 UA；签名串原样带，别动参数
            c.setRequestProperty("User-Agent", ImClient.uaDesktop());
            c.setRequestProperty("Referer", "https://www.douyin.com/");
            c.connect();
            if (c.getResponseCode() != 200) return 0;
            InputStream in = c.getInputStream();
            out = new FileOutputStream(to);
            byte[] buf = new byte[8192];
            long total = 0;
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                total += n;
                // 单个文件 12MB 封顶，防止某个 4K 封面把缓存一次吃掉
                if (total > 12L * 1024 * 1024) break;
            }
            in.close();
            out.close();
            out = null;
            return total;
        } catch (Throwable e) {
            return 0;
        } finally {
            if (out != null) try { out.close(); } catch (Throwable ignored) { }
            if (c != null) try { c.disconnect(); } catch (Throwable ignored) { }
        }
    }

    /**
     * 超容量就删。
     *
     * 顺序：**先删图片（KIND_IMAGE），再删封面、表情包**，同类里删最久没用的。
     * 用户原话是「满了自动删除旧的，优先删除图片」—— 图片最不值钱，
     * 而且重下最快；封面和表情包留久一点，表情包还会被反复用到。
     */
    public static void trim() {
        long max = AppState.mediaCacheMaxBytes();
        if (max <= 0) return;
        List<Rec> all;
        synchronized (LOCK) {
            load();
            if (bytes() <= max) return;
            all = new ArrayList<Rec>(RECS.values());
        }
        Collections.sort(all, new Comparator<Rec>() {
            public int compare(Rec a, Rec b) {
                // 图片优先（排前面先被删）
                boolean ai = a.kind == KIND_IMAGE;
                boolean bi = b.kind == KIND_IMAGE;
                if (ai != bi) return ai ? -1 : 1;
                return a.at < b.at ? -1 : (a.at == b.at ? 0 : 1);
            }
        });
        /*
         * 逐条删的时候用累减算当前占用，不要在循环里反复调 bytes()：
         * bytes() 每次都要 listFiles 扫一遍目录，几千个文件就是几千次目录遍历，
         * 删到后半段会明显拖慢（还会跟下载线程抢磁盘）。
         */
        long cur = bytes();
        for (Rec rc : all) {
            if (cur <= max) break;
            File f = new File(dir(), rc.name);
            try {
                if (f.delete()) cur -= rc.size;
            } catch (Throwable ignored) { }
            synchronized (LOCK) { RECS.remove(rc.name); }
        }
        synchronized (LOCK) { save(); }
    }

    /**
     * 改容量上限之后要立刻收一次 —— 不然用户把 500MB 调到 50MB，
     * 界面上还显示占着 300MB，看着像没生效。
     */
    public static void onLimitChanged() {
        POOL.execute(new Runnable() {
            public void run() { trim(); }
        });
    }

    /** 清空全部缓存的媒体文件（设置页那个按钮） */
    public static void clearAll() {
        synchronized (LOCK) {
            /*
             * 递归删（和 Archive.clearAll 同一个理由）。
             *
             * 原来只删一层，遇到子目录就漏；而且 `INDEX` 那个跳过条件
             * 在递归里没有意义 —— 索引文件本来就要跟着重建，留着它反而
             * 让 recs() 以为还有些文件存在。
             */
            File[] fs = dir().listFiles();
            if (fs != null) {
                for (File f : fs) {
                    try {
                        if (f.isDirectory()) Archive.wipe(f);
                        f.delete();
                    } catch (Throwable ignored) { }
                }
            }
            RECS.clear();
            save();
        }
        // 加密原图那一份也要清（用户点「清空全部缓存」时不该留下一堆 HEIC）
        try { Archive.wipe(originDir()); } catch (Throwable ignored) { }
        synchronized (IMM) { IMM.clear(); }
        Img.clearMem();
    }

    // ---------------------------------------------------------- 贴图到 ImageView

    /** 主线程 Handler，下载完回主线程贴图 */
    private static final android.os.Handler UI =
            new android.os.Handler(android.os.Looper.getMainLooper());

    /**
     * 把一条媒体贴到 ImageView 上（方形铺满，不裁圆 —— 聊天气泡里的图是方的）。
     *
     * 顺序：磁盘缓存命中就直接用，没有就后台下完再贴。
     * 每个 ImageView 上打 tag，ListView 复用时认准「我现在还要这张图吗」，
     * 不然快速滑动会把上一行的图贴到这一行上。
     */
    public static void into(final android.widget.ImageView iv, final String url, final int kind) {
        if (iv == null) return;
        final String u = url == null ? "" : url.trim();
        iv.setTag(R.id.img_key, u);
        if (u.isEmpty()) return;

        /*
         * data:image/webp;base64,... 这种内嵌图必须先单独解码。
         *
         * 群里最常见的图片其实不是 msg_type=2，而是 27（故事图片/粘贴图）——
         * 这类消息**根本不带 URL**，整张图 base64 塞在 inline_pic 字段里
         * （AutoReply.imageOf 会包成 data:... 返回）。
         *
         * 以前这里直接拿 data: 串去 cached() / download()，
         * new URL("data:...") 会抛 MalformedURLException（unknown protocol: data），
         * 被 catch 吞掉 → 永远没图。用户 m06048「看不到群里的图片」就是这个。
         *
         * 处理：内存里直接 Base64 解码成 Bitmap，顺手落盘一份（key 用 hash），
         * 下次同一条消息就命中磁盘。data: 串本身很长（几十万字符），
         * 不能当 Rec.url 存（index.txt 会被撑爆），所以只记 local:<hash>。
         */
        if (u.startsWith("data:image")) {
            final String tag = u;   // 完整 data: 串太长，只用 hash 做 key
            Bitmap mem = dataMem(tag);
            if (mem != null) { iv.setImageBitmap(mem); return; }
            new Thread(new Runnable() {
                public void run() {
                    final Bitmap b = decodeDataUrl(tag);
                    if (b == null) return;
                    putDataMem(tag, b);
                    UI.post(new Runnable() {
                        public void run() {
                            Object t = iv.getTag(R.id.img_key);
                            if (!(t instanceof String) || !tag.equals(t)) return;
                            iv.setImageBitmap(b);
                        }
                    });
                }
            }).start();
            return;
        }

        File hit = cached(u);
        if (hit != null) {
            Bitmap b = decodeFile(hit);
            if (b != null) { iv.setImageBitmap(b); return; }
        }
        // 没命中：先占位，后台拉完再贴（下拉完 trim 一次，别让缓存无限涨）
        if (!AppState.mediaCache()) return;
        new Thread(new Runnable() {
            public void run() {
                File f = new File(dir(), keyOf(u) + extOf(u));
                long n = download(u, f);
                final Bitmap b;
                if (n <= 0) {
                    f.delete();
                    b = null;
                } else if (ImgDec.sniff(readHead(f, 16)).isEmpty()) {
                    /* 密文（EncryptUrlModel 那几条）不进缓存，见 warm() 里的说明 */
                    f.delete();
                    b = null;
                } else {
                    synchronized (LOCK) {
                        load();
                        Rec rc = new Rec();
                        rc.at = System.currentTimeMillis();
                        rc.size = n;
                        rc.kind = kind;
                        rc.name = f.getName();
                        rc.url = u;
                        RECS.put(rc.name, rc);
                        save();
                    }
                    b = decodeFile(f);
                }
                trim();
                if (b == null) return;
                UI.post(new Runnable() {
                    public void run() {
                        Object tag = iv.getTag(R.id.img_key);
                        if (!(tag instanceof String) || !u.equals(tag)) return;
                        iv.setImageBitmap(b);
                    }
                });
            }
        }).start();
    }

    // -------------------------------------------------- 加密原图（AES-GCM + HEIC）

    /*
     * 加密原图这条通道的所有入口，最终都汇到 resolveEncrypted()。
     *
     * 为什么要串成一条链而不是一个 URL：README 第四节实测表说得很清楚，
     * 同一条消息的四个尺寸是**各自独立加密、格式还不一样**：
     *
     *   origin  21228B → 21200B  HEIC  720×1600   ← 要 API 28+ 的 HEIF 解码器
     *   large   21812B → 21784B  WebP  461×1024   ← 任何版本都能解
     *   thumb    3290B →  3262B  WebP  ~160px      ← 最后手段
     *
     * 所以 origin 能下载、能解密、但**解不成位图**是常态（ROM 阉过 HEIF）。
     * 老代码那时直接退回 inline_pic，而像用户这次贴的那条消息，
     * inline_pic 本来就是空字符串 —— 结果就是一个灰框。
     * 现在顺着链往下试，第一档能出位图就用它。
     */

    /** 解出来的位图 + 它来自哪一档（给日志和 UI 说明用）。 */
    public static final class Decoded {
        public Bitmap bmp;
        public String url = "";
        public String fmt = "";
        public String error = "";
        public boolean ok() { return bmp != null; }
    }

    /**
     * 沿候选链逐档尝试：下载 → AES-GCM 解密 → 解码成位图。
     *
     * chain 由 {@link MsgCard#encryptedChain()} 给出（origin → large → thumb）。
     * 每一档失败都记下原因，最后把**最后一个**失败原因带回去 ——
     * 通常它对定位最有用（比如第一档是 HEIC 解不了，最后一档才是网络失败）。
     */
    public static Decoded resolveEncrypted(String[] chain, String skey) {
        Decoded d = new Decoded();
        if (chain == null || chain.length == 0) {
            d.error = "没有可解密的地址";
            return d;
        }
        for (String url : chain) {
            if (url == null || !url.startsWith("http")) continue;
            String tag = "origin:" + url.trim() + "#" + skey;
            Bitmap mem = immMem(tag);
            if (mem != null) {
                d.bmp = mem;
                d.url = url;
                d.fmt = "mem";
                return d;
            }
            byte[] raw = ImgDec.fetch(url);
            if (raw == null) {
                d.error = "下载失败（签名可能过期）";
                continue;
            }
            byte[] plain = ImgDec.aesGcmDecrypt(raw, skey);
            if (plain == null || plain.length == 0) {
                d.error = "解密失败（skey 对不上这条密文）";
                continue;
            }
            String fmt = ImgDec.sniff(plain);
            // 内存翻倍排查：原图长边 2048→1280。1280 足够详情/大图看，
            // 单张解码内存从约 16MB 降到约 6MB，是本轮内存涨到 400M 的主因之一。
            Bitmap b = ImgDec.decode(plain, 1280);
            if (b == null) {
                d.error = "解密成功但解不成位图，格式=" + (fmt.isEmpty() ? "未知" : fmt)
                        + (ImgDec.FMT_HEIC.equals(fmt) ? "（HEIC 需要 API 28+ 的 HEIF 解码器）" : "");
                continue;
            }
            // 落盘，下次直接命中
            try {
                File f = new File(originDir(), ImgDec.hashOf(raw) + ImgDec.extOf(fmt));
                if (!f.exists() || f.length() != plain.length) {
                    FileOutputStream o = new FileOutputStream(f);
                    o.write(plain);
                    o.close();
                }
            } catch (Throwable ignored) { }
            putImmMem(tag, b);
            d.bmp = b;
            d.url = url;
            d.fmt = fmt;
            d.error = "";
            return d;
        }
        return d;
    }

    /**
     * 把加密原图贴到 ImageView 上（列表 / 详情页用）。
     *
     * fallbackUrl 是最后的手段：整条链都失败时，退回普通直链那张
     * （可能是 inline_pic 内嵌图，也可能是帮不上忙的密文——
     * into() 里有文件头校验，是密文会自己删掉，不会留个坏文件）。
     */
    public static void intoOrigin(final android.widget.ImageView iv, final String[] chain,
                                  final String skey, final String fallbackUrl, final int kind) {
        if (iv == null) return;
        final String tag = "origin:" + (chain == null || chain.length == 0 ? "" : chain[0])
                + "#" + skey;
        iv.setTag(R.id.img_key, tag);

        if (chain != null) {
            for (String u : chain) {
                if (u == null || !u.startsWith("http")) continue;
                Bitmap mem = immMem("origin:" + u.trim() + "#" + skey);
                if (mem != null) { iv.setImageBitmap(mem); return; }
            }
        }

        new Thread(new Runnable() {
            public void run() {
                final Decoded d = resolveEncrypted(chain, skey);
                if (!d.ok()) {
                    /*
                     * 整条链失败 —— 打一条日志说明卡在哪一步，然后退缩略图。
                     * 日志是给「还是灰的 / 还是缩略图」这类报障用的：
                     * 拿到这一行就知道是下载、解密、还是 HEIC 解码的问题。
                     */
                    LogStore.add("ImgOrigin: " + d.error
                            + " chain=" + brief(chain == null || chain.length == 0 ? "" : chain[0])
                            + " skey=" + brief(skey));
                    fallbackTo(iv, tag, fallbackUrl, kind);
                    return;
                }
                final Bitmap b = d.bmp;
                UI.post(new Runnable() {
                    public void run() {
                        Object t = iv.getTag(R.id.img_key);
                        if (!(t instanceof String) || !tag.equals(t)) return;
                        iv.setImageBitmap(b);
                    }
                });
                trimOrigin();
            }
        }).start();
    }

    /**
     * 同步版：给「点开大图」用。
     *
     * 大图弹窗要的是「等一下也要出图」，不能像列表那样解不出就静默放弃，
     * 所以把结果（含失败原因）回给调用方，让弹窗自己说清楚。
     */
    public static Decoded originBitmap(String[] chain, String skey) {
        Decoded d = resolveEncrypted(chain, skey);
        if (!d.ok()) d.error = d.error.isEmpty() ? "解密失败" : d.error;
        return d;
    }

    /** 退回普通直链（inline_pic / thumb）。 */
    private static void fallbackTo(final android.widget.ImageView iv, final String tag,
                                   final String url, final int kind) {
        if (url == null || url.isEmpty()) return;
        UI.post(new Runnable() {
            public void run() {
                Object t = iv.getTag(R.id.img_key);
                if (t instanceof String && tag.equals(t)) into(iv, url, kind);
            }
        });
    }

    /** 原图落地目录（和 media/ 分开，容量单独算）。 */
    private static File originDir() {
        File d = new File(AppCtx.get().getCacheDir(), "origin");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    /** 原图缓存上限：media 上限的 1/4，最少 24MB。 */
    private static long originMaxBytes() {
        long m = AppState.mediaCacheMaxBytes();
        long cap = m <= 0 ? 24L * 1024 * 1024 : m / 4;
        return Math.max(24L * 1024 * 1024, cap);
    }

    /** 原图超限：按最后修改时间删最旧的。 */
    public static void trimOrigin() {
        try {
            File[] fs = originDir().listFiles();
            if (fs == null) return;
            long total = 0;
            for (File f : fs) total += f.length();
            long max = originMaxBytes();
            if (total <= max) return;
            java.util.Arrays.sort(fs, new java.util.Comparator<File>() {
                public int compare(File a, File b) {
                    return Long.compare(a.lastModified(), b.lastModified());
                }
            });
            for (File f : fs) {
                if (total <= max) break;
                long n = f.length();
                if (f.delete()) total -= n;
            }
        } catch (Throwable ignored) { }
    }

    /**
     * 原图解码后的内存缓存。
     *
     * 内存翻倍排查：原来是「最多 6 张 2048 长边」，一张约 16MB，光这格就能吃到
     * 96MB；而且消息一到就 warmOrigin 主动预热，等于常驻。现在改成双上限：
     * 张数 6→3、总字节封顶 24MB、解码长边 2048→1280（见 resolveEncrypted）。
     * accessOrder=true 让 get 也刷新顺序，淘汰时迭代 keySet 拿到的就是最久没用的。
     */
    private static final java.util.LinkedHashMap<String, Bitmap> IMM =
            new java.util.LinkedHashMap<String, Bitmap>(4, 0.75f, true);
    private static long immBytes = 0L;
    private static final long IMM_MAX_BYTES = 24L * 1024 * 1024;

    /** 位图占用字节数，老机型没有 getAllocationByteCount 就退到 getByteCount。 */
    private static long bmpBytes(Bitmap b) {
        if (b == null) return 0L;
        try { return b.getAllocationByteCount(); }
        catch (Throwable t) { return b.getByteCount(); }
    }

    private static Bitmap immMem(String tag) {
        synchronized (IMM) { return IMM.get(tag); }
    }

    private static void putImmMem(String tag, Bitmap b) {
        synchronized (IMM) {
            Bitmap old = IMM.remove(tag);          // 同 tag 重放：先扣掉旧的，避免计数虚高
            immBytes -= bmpBytes(old);
            IMM.put(tag, b);
            immBytes += bmpBytes(b);
            // 先按张数、再按总字节，从最老的开始淘汰；不 recycle，图可能还在 ImageView 上
            while (IMM.size() > 3 || immBytes > IMM_MAX_BYTES) {
                String eldest = null;
                for (String k : IMM.keySet()) { eldest = k; break; }
                if (eldest == null) break;
                Bitmap victim = IMM.remove(eldest);
                immBytes -= bmpBytes(victim);
            }
        }
    }

    /** 只留 url 的前 60 字和 host，日志里够定位了，不至于几千字刷屏。 */
    private static String brief(String s) {
        if (s == null) return "null";
        String t = s;
        int q = t.indexOf('?');
        String host = t;
        try {
            int h = t.indexOf("://");
            if (h > 0) {
                int e = t.indexOf('/', h + 3);
                host = e > 0 ? t.substring(h + 3, e) : t.substring(h + 3);
            }
        } catch (Throwable ignored) { }
        if (q > 0) t = t.substring(0, Math.min(q, 60)) + "…";
        return host + " | " + t;
    }

    /** 读文件头 n 字节，用来认格式（拿不到返回空数组）。 */
    private static byte[] readHead(File f, int n) {
        FileInputStream in = null;
        try {
            in = new FileInputStream(f);
            byte[] b = new byte[n];
            int got = 0;
            while (got < n) {
                int k = in.read(b, got, n - got);
                if (k <= 0) break;
                got += k;
            }
            if (got < n) {
                byte[] s = new byte[got];
                System.arraycopy(b, 0, s, 0, got);
                return s;
            }
            return b;
        } catch (Throwable e) {
            return new byte[0];
        } finally {
            if (in != null) try { in.close(); } catch (Throwable ignored) { }
        }
    }

    /**
     * 预热一条「加密原图」：拉密文 → 解密 → 落 origin/ 目录。
     *
     * 接到消息那一刻就跑，用户点开大图时直接命中，不用等解密。
     * 和 {@link #warm} 分开是因为这里的入参是两个（url + skey），
     * 而且失败率天然更高（skey 过期 / 图被删），不能影响普通缓存的统计。
     */
    public static void warmOrigin(final String[] chain, final String skey) {
        if (chain == null || chain.length == 0) return;
        if (!AppState.mediaCache()) return;
        POOL.execute(new Runnable() {
            public void run() {
                try {
                    /*
                     * 预热只解第一档能出位图的那一个 —— 走同一条 resolveEncrypted，
                     * 保证预热出来的东西和用户点开时拿到的是同一张，
                     * 不会出现「预热了 origin 但展示的是 large」这种错位。
                     */
                    Decoded d = resolveEncrypted(chain, skey);
                    if (d.ok()) trimOrigin();
                } catch (Throwable ignored) { }
            }
        });
    }

    private static Bitmap decodeFile(File f) {
        try {
            android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
            o.inPreferredConfig = Bitmap.Config.ARGB_8888;
            return android.graphics.BitmapFactory.decodeFile(f.getAbsolutePath(), o);
        } catch (Throwable e) {
            return null;
        }
    }

    // ------------------------------------------------------ data: 内嵌图

    /**
     * data:image/webp;base64,... 的内存缓存。
     *
     * 内存翻倍排查：原来「最多 30 张 1600 长边」常驻，30 张能到几十 MB。
     * 现在张数 30→12、总字节封顶 12MB、解码长边 1600→1000（见 decodeDataUrl）。
     * accessOrder 由 false 改 true，get 也刷新顺序，LRU 更符合实际使用。
     */
    private static final java.util.LinkedHashMap<String, Bitmap> DATA_MEM =
            new java.util.LinkedHashMap<String, Bitmap>(16, 0.75f, true);
    private static long dataBytes = 0L;
    private static final long DATA_MAX_BYTES = 12L * 1024 * 1024;

    private static Bitmap dataMem(String dataUrl) {
        synchronized (DATA_MEM) { return DATA_MEM.get(dataUrl); }
    }

    private static void putDataMem(String dataUrl, Bitmap b) {
        synchronized (DATA_MEM) {
            Bitmap old = DATA_MEM.remove(dataUrl);
            dataBytes -= bmpBytes(old);
            DATA_MEM.put(dataUrl, b);
            dataBytes += bmpBytes(b);
            while (DATA_MEM.size() > 12 || dataBytes > DATA_MAX_BYTES) {
                String eldest = null;
                for (String k : DATA_MEM.keySet()) { eldest = k; break; }
                if (eldest == null) break;
                Bitmap victim = DATA_MEM.remove(eldest);
                dataBytes -= bmpBytes(victim);
            }
        }
    }

    /** 把 data:image/xxx;base64,AAAA 解成位图。解不出来返回 null。 */
    private static Bitmap decodeDataUrl(String dataUrl) {
        try {
            int comma = dataUrl.indexOf(',');
            if (comma < 0) return null;
            String b64 = dataUrl.substring(comma + 1).trim();
            if (b64.isEmpty()) return null;
            byte[] raw = android.util.Base64.decode(b64, android.util.Base64.DEFAULT);
            if (raw == null || raw.length == 0) return null;
            android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
            // 先读尺寸：群里有人发原图（4000x3000），直接按原分辨率解会吃掉几十 MB 内存
            o.inJustDecodeBounds = true;
            android.graphics.BitmapFactory.decodeByteArray(raw, 0, raw.length, o);
            int w = o.outWidth, h = o.outHeight;
            int sample = 1;
            // 内存翻倍排查：内嵌图长边 1600→1000，配合 DATA_MEM 12 张 + 12MB 字节封顶
            while (w / sample > 1000 || h / sample > 1000) sample *= 2;
            o = new android.graphics.BitmapFactory.Options();
            o.inSampleSize = sample;
            o.inPreferredConfig = Bitmap.Config.ARGB_8888;
            return android.graphics.BitmapFactory.decodeByteArray(raw, 0, raw.length, o);
        } catch (Throwable e) {
            return null;
        }
    }
}
