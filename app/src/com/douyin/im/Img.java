package com.douyin.im;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.util.LruCache;
import android.view.View;
import android.widget.TextView;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 极简图片加载器：内存 LRU + 磁盘缓存 + 3 线程池。
 *
 * 这个工程不引第三方库（andtool 只给 android.jar，没有 glide / coil），
 * 但头像必须显示真图，所以自己写一个够用的：
 *   1. 内存 LruCache 先命中，列表滑动时不发请求；
 *   2. 磁盘按 url 的 hashCode 存一个文件，重启后还是秒出；
 *   3. 同一个 url 的并发请求合并成一个（WAIT 表）。
 *
 * 落点是 TextView 而不是 ImageView：会话行的头像是「首字渐变圆」，
 * 图回来后直接换成圆形位图背景，字清掉，视觉上无缝。ListView 复用是最大的坑 ——
 * 图片回来时必须确认「这个 view 现在还要这张图」，所以每个 view 上都打了 tag。
 */
public final class Img {

    private Img() { }

    /** 一次最多缓存 120 张头像（每张 64×64 左右，够用又不占内存）。 */
    private static final LruCache<String, Bitmap> MEM =
            new LruCache<String, Bitmap>(120) {
                protected int sizeOf(String k, Bitmap b) {
                    return b == null ? 0 : b.getByteCount() / 1024;
                }
            };

    private static final HashMap<String, ArrayList<View>> WAIT =
            new HashMap<String, ArrayList<View>>();

    private static final ExecutorService POOL = Executors.newFixedThreadPool(3);

    private static File dir() {
        File d = new File(AppCtx.get().getCacheDir(), "img");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    /** 清空内存里的头像缓存（设置页清缓存时一起清，不然界面上还是旧图） */
    public static void clearMem() {
        try { MEM.evictAll(); } catch (Throwable ignored) { }
    }

    /** 头像磁盘缓存占了多少（算进设置页显示的总缓存大小） */
    public static long diskBytes() {
        long n = 0;
        File[] fs = dir().listFiles();
        if (fs == null) return 0;
        for (File f : fs) n += f.length();
        return n;
    }

    /** 头像磁盘缓存占了多少个文件 */
    public static int diskCount() {
        File[] fs = dir().listFiles();
        return fs == null ? 0 : fs.length;
    }

    /** 删掉全部头像文件（设置页「清空全部缓存」） */
    public static void clearDisk() {
        File[] fs = dir().listFiles();
        if (fs == null) return;
        for (File f : fs) {
            try { f.delete(); } catch (Throwable ignored) { }
        }
        clearMem();
    }

    private static File fileOf(String url) {
        return new File(dir(), Integer.toHexString(url.hashCode()) + ".img");
    }

    /**
     * 把 url 的圆形图贴到 v 上（v 通常是个 TextView 头像）。
     * url 为空 / 下载失败时什么都不做 —— v 自己保留首字渐变兜底。
     */
    public static void into(final View v, final String url) {
        if (v == null) return;
        final String key = url == null ? "" : url.trim();
        v.setTag(R.id.img_key, key);
        if (key.isEmpty()) return;
        Bitmap b = MEM.get(key);
        if (b != null) { apply(v, b); return; }
        final File f = fileOf(key);
        if (f.exists() && f.length() > 0) {
            Bitmap d = decode(f);
            if (d != null) { MEM.put(key, d); apply(v, d); return; }
        }
        ArrayList<View> list = WAIT.get(key);
        if (list != null) { list.add(v); return; }
        list = new ArrayList<View>();
        list.add(v);
        WAIT.put(key, list);
        POOL.execute(new Runnable() {
            public void run() {
                Bitmap got = null;
                try {
                    got = download(key);
                    if (got != null) save(f, got);
                } catch (Throwable ignored) { }
                final Bitmap fin = got;
                if (fin != null) MEM.put(key, fin);
                ArrayList<View> vs = WAIT.remove(key);
                if (vs == null) return;
                for (final View iv : vs) {
                    if (iv == null) continue;
                    final Object tag = iv.getTag(R.id.img_key);
                    if (!(tag instanceof String) || !key.equals(tag)) continue;
                    iv.post(new Runnable() {
                        public void run() { apply(iv, fin); }
                    });
                }
            }
        });
    }

    /** 把圆形位图当背景贴上去，同时把首字清掉（不然字会压在图上）。 */
    private static void apply(View v, Bitmap b) {
        if (v == null || b == null) return;
        v.setBackground(new CircleBitmap(b));
        if (v instanceof TextView) ((TextView) v).setText("");
    }

    private static Bitmap decode(File f) {
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inPreferredConfig = Bitmap.Config.ARGB_8888;
            return BitmapFactory.decodeFile(f.getAbsolutePath(), o);
        } catch (Throwable e) {
            return null;
        }
    }

    private static void save(File f, Bitmap b) {
        try {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            b.compress(Bitmap.CompressFormat.PNG, 92, bo);
            FileOutputStream out = new FileOutputStream(f);
            out.write(bo.toByteArray());
            out.close();
        } catch (Throwable ignored) { }
    }

    private static Bitmap download(String url) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(8000);
            c.setReadTimeout(10000);
            c.setRequestProperty("User-Agent", ImClient.uaDesktop());
            c.setRequestProperty("Referer", "https://www.douyin.com/");
            c.connect();
            if (c.getResponseCode() != 200) return null;
            InputStream in = c.getInputStream();
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            int guard = 0;
            while ((n = in.read(buf)) > 0) {
                bo.write(buf, 0, n);
                guard += n;
                if (guard > 3 * 1024 * 1024) break;   // 头像不该有这么大，防跑飞
            }
            in.close();
            byte[] data = bo.toByteArray();
            return BitmapFactory.decodeByteArray(data, 0, data.length);
        } catch (Throwable e) {
            return null;
        } finally {
            if (c != null) try { c.disconnect(); } catch (Throwable ignored) { }
        }
    }

    /**
     * 圆形裁切的位图 Drawable：把 bitmap 当 shader，等比铺满后圆形裁出来。
     * （用 shader 而不是 clipPath，能省一层 saveLayer，列表滑动更稳。）
     */
    static final class CircleBitmap extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Bitmap src;
        private final BitmapShader shader;
        private final Matrix mtx = new Matrix();

        CircleBitmap(Bitmap b) {
            src = b;
            shader = new BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            paint.setShader(shader);
        }

        public void draw(Canvas canvas) {
            Rect b = getBounds();
            if (b.width() <= 0 || b.height() <= 0) return;
            canvas.drawCircle(b.exactCenterX(), b.exactCenterY(),
                    Math.min(b.width(), b.height()) / 2f, paint);
        }

        protected void onBoundsChange(Rect b) {
            // 等比铺满：取大的缩放比，保证圆里没有空白边
            if (src == null || src.getWidth() <= 0 || src.getHeight() <= 0) return;
            float s = Math.max((float) b.width() / src.getWidth(),
                    (float) b.height() / src.getHeight());
            mtx.reset();
            mtx.setScale(s, s);
            mtx.postTranslate((b.width() - src.getWidth() * s) / 2f,
                    (b.height() - src.getHeight() * s) / 2f);
            shader.setLocalMatrix(mtx);
        }

        public void setAlpha(int alpha) { paint.setAlpha(alpha); }

        public void setColorFilter(ColorFilter cf) { paint.setColorFilter(cf); }

        public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
}
