package com.douyin.im;

import android.app.Dialog;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.lang.ref.WeakReference;

/**
 * 液态玻璃（liquid glass）绘制层。
 *
 * 为什么不用 RenderEffect：这个工程是纯 aapt2 + javac 构建，没有 AndroidX，
 * 最低 API 21，用不了 Compose 的 graphicsLayer + blur。所以玻璃靠自己画：
 *
 *   1. 窗口最底下铺一张高饱和「极光」位图（{@link AuroraView}）。
 *   2. 每块玻璃按自己在窗口里的位置，从同一张位图取样（放大 + 4% 透镜缩放），
 *      低分辨率位图放大本身就是磨砂，不用真模糊也够软。
 *   3. 叠：饱和度提升的取样 → 彩色染色 → 顶部镜面高光 → 边缘亮线
 *      → 边缘色散（红/青极细彩边）→ 底部内阴影 → 外部投影。
 *
 * 第 3 步里的「边缘亮线 + 镜面高光 + 外投影」是玻璃有没有厚度的关键，
 * 少了这三样，玻璃就只是一块半透明灰方块 —— 第一版正是栽在这里。
 *
 * 弹窗和悬浮球是另一套 Window，取样位置对不上，走 sample=false 的自带渐变分支。
 */
public final class Glass {

    /** 常规卡片 */
    public static final int CARD = 0;
    /** 卡片内部的深色凹槽（cookie / 预览区） */
    public static final int CARD_INNER = 1;
    /** 输入框 */
    public static final int FIELD = 2;
    /** 次要胶囊按钮 */
    public static final int PILL_GHOST = 3;
    /** 主胶囊按钮（抖音红渐变玻璃） */
    public static final int PILL_PRIMARY = 4;
    /** 底部导航容器 */
    public static final int NAV = 5;
    /** 弹窗 / 悬浮面板 */
    public static final int PANEL = 6;
    /** 对方气泡 */
    public static final int BUBBLE_OTHER = 7;
    /** 自己气泡 */
    public static final int BUBBLE_ME = 8;
    /** 小标签 */
    public static final int CHIP = 9;
    /** 首页头部大卡（红色玻璃） */
    public static final int HERO = 10;
    /** 提示条 */
    public static final int TIP = 11;
    /** 日志框 */
    public static final int LOG_BOX = 12;
    /** 导航里被选中的那一格 */
    public static final int NAV_TAB = 13;
    /** 状态胶囊（绿：「运行中」） */
    public static final int CHIP_OK = 14;
    /** 被撤回的消息气泡（墨绿玻璃 + 绿描边） */
    public static final int BUBBLE_RECALLED = 15;

    private static Bitmap backdrop;
    private static Bitmap backdropBlur;
    private static WeakReference<View> backdropHost = new WeakReference<View>(null);

    private Glass() { }

    /** 让 {root} 成为所有玻璃的取样底板（一般就是 AuroraView）。 */
    public static void bindBackdrop(View root) {
        backdropHost = new WeakReference<View>(root);
    }

    static View backdropHost() {
        return backdropHost.get();
    }

    public static Bitmap backdrop() {
        if (backdrop == null) backdrop = makeBackdrop();
        return backdrop;
    }

    /** 更糊的一版底板：玻璃取样用它，放大之后几乎没有细节，只剩色块。 */
    private static Bitmap blurBackdrop() {
        if (backdropBlur == null) {
            Bitmap src = backdrop();
            int w = Math.max(1, src.getWidth() / 3);
            int h = Math.max(1, src.getHeight() / 3);
            Bitmap small = Bitmap.createScaledBitmap(src, w, h, true);
            backdropBlur = Bitmap.createScaledBitmap(small, src.getWidth(), src.getHeight(), true);
            if (small != src && small != backdropBlur) small.recycle();
        }
        return backdropBlur;
    }

    /** 给某个 View 换一块玻璃背景（在窗口里，取样真实背景）。 */
    public static void apply(View v, int kind) {
        apply(v, kind, true);
    }

    public static void apply(View v, int kind, boolean sample) {
        v.setBackground(drawable(v.getContext(), kind, sample, v));
    }

    public static Drawable drawable(Context c, int kind) {
        return new GlassDrawable(c, kind, true, null);
    }

    public static Drawable drawable(Context c, int kind, boolean sample, View host) {
        return new GlassDrawable(c, kind, sample, host);
    }

    // ------------------------------------------------------------ 底板位图

    /**
     * 极光底板。
     *
     * 玻璃好不好看，八成看这张图：颜色要够饱和、明暗要有落差，玻璃后面才有东西可「透」。
     * 这里是几团很大的高饱和光晕叠在黑底上，再压一层底部的深色让内容区压得住。
     */
    private static Bitmap makeBackdrop() {
        /*
         * 背景：近黑，颜色只从边角漏进来。
         *
         * 上一版是四条彩色斜光带。带子方向明确，折射环压上去确实会「弯」，
         * 但整屏被人一眼看成彩色海报 —— 背景抢戏了，玻璃反而成了贴纸。
         * 现在的做法：底色直接压到近黑（中间是纯黑），只在左上、右侧、左下
         * 各留一团很淡的色温。文字区域永远是黑的，玻璃盖上去透出来的是
         * 一点点色偏而不是一大片颜色。
         *
         * 仍然要留色温，理由和上一版一样：玻璃后面必须是「有东西」的，
         * 全黑底上的玻璃只会是一块灰。
         */
        int sw = 210;
        int sh = 450;
        Bitmap small = Bitmap.createBitmap(sw, sh, Bitmap.Config.ARGB_8888);
        small.setDensity(Bitmap.DENSITY_NONE);
        Canvas c = new Canvas(small);

        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setShader(new LinearGradient(0, 0, 0, sh,
                new int[]{0xFF0A0A0D, 0xFF050507, 0xFF000000},
                new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, sw, sh, p);

        /*
         * 极淡的中性色温：只留一点「空气感」，不再上红下绿。
         *
         * 上一版是「左上红、右侧紫、左下青」三团彩色，结果整屏颜色被拉成
         * 一条竖直渐变（越上越红、越下越绿），玻璃盖上去也跟着染色 ——
         * 用户的原话是「就不能保持为透明吗」。
         *
         * 现在全部换成白色系，alpha 压到很低（0x12~0x1C），只做出一点明暗
         * 起伏让玻璃有东西可折射。颜色本身是中性灰白，所以整屏看着就是
         * 近黑的透明底，不会再有红绿方向感。
         */
        /*
         * 极光：三团高饱和色晕。
         *
         * 之前这里是「中性白 + alpha 0x1C/0x14/0x10」—— 玻璃后面基本是纯黑，
         * 取样出来一片深灰，卡片看着像实心灰方块，一点「液态」都没有。
         * 玻璃要像玻璃，后面必须有**颜色和明暗落差**可透。
         *
         * 现在换成抖音自己的品牌色系：
         *   左上 青 #25F4EE（和 Ui.ACCENT 同源）
         *   右上 品红 #FE2C55（抖音红）
         *   左下 紫 #7B61FF
         * alpha 给到 0x5A~0x78，足够浓但不至于把文字压住
         * —— 内容是深色卡 + 白字，玻璃会把这些颜色压暗再透出来。
         */
        blob(c, sw, sh, 0.10f, 0.02f, 1.35f, 0x7825F4EE, 0x00101A22);
        blob(c, sw, sh, 0.96f, 0.16f, 1.25f, 0x6AFE2C55, 0x00101A22);
        blob(c, sw, sh, 0.26f, 0.98f, 1.20f, 0x5A7B61FF, 0x00101A22);
        blob(c, sw, sh, 0.82f, 0.82f, 0.95f, 0x3A25F4EE, 0x00101A22);

        /*
         * 散景光点：玻璃的透镜放大要看得见，背景里就得有「边界清楚的小东西」。
         * 平淡的渐变放大 1.05 倍，肉眼分不出来；亮点被撑大、位置往外挪一点，
         * 边界一弯，眼睛立刻认定那是一块厚玻璃。
         */
        bokeh(c, sw, sh);

        int w = 420;
        int h = 900;
        Bitmap b = Bitmap.createScaledBitmap(small, w, h, true);
        if (b != small) small.recycle();
        b.setDensity(Bitmap.DENSITY_NONE);
        return b;
    }

    private static void blob(Canvas c, int w, int h, float cx, float cy,
                             float r, int inner, int outer) {
        float radius = r * (float) Math.hypot(w, h) * 0.55f;
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setShader(new RadialGradient(cx * w, cy * h, radius,
                new int[]{inner, outer}, new float[]{0f, 1f}, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, p);
    }

    /**
     * 散景光点：一堆大小不一的柔光圆点。
     *
     * 光点全铺在「会让玻璃压上去」的位置（四角、卡片区、dock 底下），
     * 中间正文区留得稀一点，避免影响读字。
     */
    private static void bokeh(Canvas c, int w, int h) {
        float[][] pts = {
                {0.08f, 0.05f, 9f}, {0.22f, 0.03f, 6f}, {0.34f, 0.10f, 7f},
                {0.62f, 0.04f, 5f}, {0.78f, 0.09f, 10f}, {0.93f, 0.20f, 7f},
                {0.05f, 0.30f, 6f}, {0.16f, 0.40f, 8f}, {0.45f, 0.34f, 5f},
                {0.70f, 0.52f, 9f}, {0.90f, 0.60f, 6f}, {0.12f, 0.70f, 8f},
                {0.38f, 0.78f, 6f}, {0.66f, 0.86f, 7f}, {0.86f, 0.92f, 9f},
                {0.24f, 0.94f, 5f}, {0.55f, 0.66f, 4f}
        };
        /*
         * 散景点也全部改成中性白。
         *
         * 原来是一把彩点（红/紫/青/橘），放大了以后整屏像撒了糖霜，
         * 而且颜色还会被玻璃采样带进卡片里，加重「越上越红越下越绿」的感觉。
         * 白光点同样能撑起折射边界，但颜色是干净的。
         */
        /*
         * 光点用青色和粉色交替 —— 中性白光点在深色底上只会是一团模糊亮斑，
         * 彩色点被玻璃透镜放大时边界 bends 得更明显，折射感才出得来。
         */
        int[] cols = {
                0x25F4EE, 0xFE2C55, 0x25F4EE, 0x7B61FF, 0x25F4EE, 0xFE2C55,
                0x7B61FF, 0x25F4EE, 0xFE2C55, 0x25F4EE, 0x7B61FF, 0x25F4EE,
                0xFE2C55, 0x25F4EE, 0x7B61FF, 0xFE2C55, 0x25F4EE
        };
        for (int i = 0; i < pts.length; i++) {
            dot(c, w, h, pts[i][0], pts[i][1], pts[i][2], cols[i], 0x44);
        }
    }

    private static void dot(Canvas c, int w, int h, float cx, float cy,
                            float r, int rgb, int alpha) {
        float rad = Math.max(3f, r * 1.6f * (w / 210f));
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setShader(new RadialGradient(cx * w, cy * h, rad,
                new int[]{(alpha << 24) | (rgb & 0x00FFFFFF), rgb & 0x00FFFFFF},
                new float[]{0f, 1f}, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, p);
    }

    /**
     * 一条斜向光带。
     *
     * 做法是在「垂直于光带」的方向上拉一条 LinearGradient：中间最亮、
     * 往两边各自衰减到全透明。位置由 (cx,cy) 和角度决定，halfw 是半宽
     * （按画布短边的比例算），所以换分辨率不会变形。
     */
    private static void band(Canvas c, int w, int h, float deg, float cx, float cy,
                             float halfw, int rgb, int alpha) {
        double rad = Math.toRadians(deg);
        float dx = (float) Math.cos(rad);
        float dy = (float) Math.sin(rad);
        float px = -dy;          // 垂直于光带的方向
        float py = dx;
        float R = (float) Math.hypot(w, h);      // 够长，保证整块画布都被覆盖
        float bx = cx * w;
        float by = cy * h;
        // halfw 是「占画布宽度的比例」，不是像素 —— 换算成像素再算渐变轴上的比例
        float hwPx = halfw * w;
        int solid = (rgb & 0x00FFFFFF) | (alpha << 24);
        int zero = rgb & 0x00FFFFFF;
        int a12 = (rgb & 0x00FFFFFF) | ((alpha * 12 / 100) << 24);
        int a45 = (rgb & 0x00FFFFFF) | ((alpha * 45 / 100) << 24);
        // 半宽换算到渐变轴上的比例：渐变轴总长 2R
        float t = Math.min(0.45f, hwPx / (2f * R));
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setShader(new LinearGradient(
                bx - px * R, by - py * R, bx + px * R, by + py * R,
                new int[]{zero, a12, a45, solid, a45, a12, zero},
                new float[]{0f, 0.5f - t, 0.5f - t * 0.55f, 0.5f,
                        0.5f + t * 0.55f, 0.5f + t, 1f},
                Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, p);
    }

    // ------------------------------------------------------------ 玻璃本体

    static final class GlassDrawable extends Drawable {

        private final int kind;
        private final boolean sample;
        private final float density;
        private final WeakReference<View> host;

        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint sheen = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint shadow = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint bevel = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint specPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final Path shadowPath = new Path();
        private final Path bevelPath = new Path();
        private final Path bandPath = new Path();
        private final Path innerPath = new Path();
        private final float[] innerRadii = new float[8];
        private final RectF rf = new RectF();
        private final RectF shf = new RectF();
        private final float[] radii = new float[8];
        private final float[] shRadii = new float[8];
        private final Matrix mtx = new Matrix();

        private BitmapShader shader;
        private Bitmap shaderBmp;
        private ColorMatrixColorFilter satFilter;

        GlassDrawable(Context c, int kind, boolean sample, View host) {
            this.kind = kind;
            this.sample = sample;
            this.density = c == null ? 3f : c.getResources().getDisplayMetrics().density;
            this.host = new WeakReference<View>(host);
        }

        private float dp(float v) {
            return v * density;
        }

        /** 只换 alpha，保留颜色。 */
        private static int withAlpha(int color, int alpha) {
            return (color & 0x00FFFFFF) | ((alpha & 0xFF) << 24);
        }

        /** 折射环的宽度：越大的面越厚。 */
        /**
         * 折射环的宽度。
         *
         * 上一版 10~14dp 太厚，整个边缘三分之一都是被放大的背景，
         * 在黑底上读起来像给卡片套了一圈粗玻璃框。收到 4~7dp，
         * 只剩边缘一点点「弯」，够了。
         */
        private float refractBand() {
            switch (kind) {
                case NAV: return 7f;
                case PANEL: return 6f;
                case CARD: return 5f;
                case PILL_PRIMARY: return 5f;
                case NAV_TAB: return 4f;
                case CHIP: return 0f;
                case CHIP_OK: return 0f;
                case HERO: return 7f;
                default: return 5f;
            }
        }

        /** 环带里背景被放大的倍数：越大越像厚透镜。 */
        private float bandScale() {
            switch (kind) {
                case NAV: return 1.10f;
                case PANEL: return 1.09f;
                case CARD: return 1.07f;
                case PILL_PRIMARY: return 1.07f;
                case HERO: return 1.10f;
                default: return 1.06f;
            }
        }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            if (b.width() <= 0 || b.height() <= 0) return;

            /*
             * 路径向内缩 0.75dp。
             *
             * 描边是沿路径居中的：路径正好压在 View 边界上时，线宽的一半落在
             * 边界外，被 View 自己的 canvas 裁掉 —— 左右两端还能看见弧线的内侧，
             * 上下两条直边就整根消失，看着就像「只中间是圆的，上下被切平」。
             * 内缩之后四条边都在界内，胶囊才是完整一圈。
             */
            float inset = dp(0.75f);
            rf.set(b.left + inset, b.top + inset, b.right - inset, b.bottom - inset);
            buildRadii(rf);
            path.reset();
            path.addRoundRect(rf, radii, Path.Direction.CW);

            // ---- 0. 外部投影：玻璃浮在背景上，底下一圈软阴影给它厚度
            drawDropShadow(canvas, rf);

            boolean painted = false;

            // ---- 1. 背景取样：放大 + 轻微透镜缩放，玻璃后面那层「被推远的东西」
            int alpha = backdropAlpha();
            if (sample && alpha > 0 && kind != CHIP_OK && kind != PILL_PRIMARY) {
                View h = host.get();
                View base = backdropHost();
                /*
                 * 弹层（Dialog / Spinner 下拉 / 悬浮球面板）是独立 Window，
                 * getLocationInWindow 的基准和 Activity 根视图不是同一个，
                 * 直接按偏移取样会取到画布外面 —— 于是整块落到 fallbackShader，
                 * 变成用户看到的那种「一大块黑」（第 8 条那张图）。
                 *
                 * 这里分两种情况：
                 *   sameWindow = true  → 老的精确取样（位置对得上）
                 *   sameWindow = false → 只按「屏幕相对位置」近似映射，
                 *                        取错一点点没关系，光雾本来就是模糊的，
                 *                        但至少是一块会透光、有色温的玻璃，
                 *                        而不是纯黑。
                 */
                boolean sameWindow = h != null && base != null && h.getRootView() == base.getRootView();
                if (h != null && base != null && base.getWidth() > 0 && !sameWindow) {
                    Bitmap bmp2 = backdrop();
                    int[] screen = new int[2];
                    h.getLocationOnScreen(screen);
                    android.util.DisplayMetrics dm = h.getResources().getDisplayMetrics();
                    int sw = dm.widthPixels <= 0 ? 1080 : dm.widthPixels;
                    int sh = dm.heightPixels <= 0 ? 1920 : dm.heightPixels;
                    mtx.reset();
                    float kx = (float) bmp2.getWidth() / sw;
                    float ky = (float) bmp2.getHeight() / sh;
                    mtx.setScale(kx, ky);
                    mtx.postTranslate(-screen[0] * kx, -screen[1] * ky);
                    float lens2 = lensScale();
                    mtx.postScale(lens2, lens2, rf.centerX(), rf.centerY());
                    if (shaderBmp != bmp2) {
                        shader = new BitmapShader(bmp2, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
                        shaderBmp = bmp2;
                    }
                    shader.setLocalMatrix(mtx);
                    if (satFilter == null) {
                        ColorMatrix cm = new ColorMatrix();
                        cm.setSaturation(1.10f);   // 提纯一点点就够，拉太狠就变成彩色塑料
                        satFilter = new ColorMatrixColorFilter(cm);
                    }
                    fill.setColorFilter(satFilter);
                    fill.setShader(shader);
                    fill.setAlpha(Math.max(alpha, 200));
                    canvas.drawPath(path, fill);
                    fill.setColorFilter(null);
                    painted = true;
                } else if (h != null && base != null && base.getWidth() > 0) {
                    Bitmap bmp = backdrop();
                    int[] vl = new int[2];
                    int[] al = new int[2];
                    h.getLocationInWindow(vl);
                    base.getLocationInWindow(al);
                    float offX = vl[0] - al[0];
                    float offY = vl[1] - al[1];
                    mtx.reset();
                    mtx.setScale((float) base.getWidth() / bmp.getWidth(),
                            (float) base.getHeight() / bmp.getHeight());
                    mtx.postTranslate(-offX, -offY);
                    // 透镜：以自身中心放大，边缘取样被拉开，像真玻璃的折射
                    float lens = lensScale();
                    mtx.postScale(lens, lens, rf.centerX(), rf.centerY());
                    if (shaderBmp != bmp) {
                        shader = new BitmapShader(bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
                        shaderBmp = bmp;
                    }
                    shader.setLocalMatrix(mtx);
                    if (satFilter == null) {
                        ColorMatrix cm = new ColorMatrix();
                        cm.setSaturation(1.10f);   // 提纯一点点就够
                        satFilter = new ColorMatrixColorFilter(cm);
                    }
                    fill.setColorFilter(satFilter);
                    fill.setShader(shader);
                    fill.setAlpha(alpha);
                    canvas.drawPath(path, fill);
                    fill.setColorFilter(null);
                    painted = true;
                }
            }

            /*
             * ---- 1.5 边缘折射环
             *
             * 这段才是「液态玻璃」和「毛玻璃」的分界线。
             *
             * 毛玻璃 = 把背后糊一层，边缘没有变化，看着像一张半透明纸。
             * 液态玻璃 = 边缘像一枚透镜：靠近边框的一圈里，背景被压弯、放大、
             *            往中心挤，于是边缘出现一道「厚玻璃的边」。
             *
             * 做法：把玻璃分成「外圈环带」和「内芯」两块，只在环带里把
             * 背景按 1.18 倍重新放大一次再盖上去 —— 环带里的背景相对内芯
             * 错开了一点点，交界处就凸起来一条棱，看上去就是折射。
             */
            float band = sample && painted ? dp(refractBand()) : 0f;
            if (band > 0) {
                RectF bi = new RectF(rf);
                bi.inset(band, band);
                if (bi.width() > dp(3) && bi.height() > dp(3)) {
                    bandPath.reset();
                    bandPath.addRoundRect(rf, radii, Path.Direction.CW);
                    innerPath.reset();
                    float ir = centerRadius() - band;
                    if (ir < dp(2)) ir = dp(2);
                    buildRadiiFor(innerRadii, ir);
                    innerPath.addRoundRect(bi, innerRadii, Path.Direction.CW);
                    // 外环 = 玻璃边界 减 内芯
                    bandPath.op(innerPath, Path.Op.DIFFERENCE);

                    canvas.save();
                    canvas.clipPath(bandPath);
                    mtx.postScale(bandScale(), bandScale(), rf.centerX(), rf.centerY());
                    shader.setLocalMatrix(mtx);
                    fill.setShader(shader);
                    fill.setAlpha(255);
                    canvas.drawPath(bandPath, fill);
                    canvas.restore();

                    // 环带内沿的一道亮线：这是整块玻璃最像「玻璃」的一条线
                    ring.setStyle(Paint.Style.STROKE);
                    ring.setStrokeWidth(dp(1.1f));
                    ring.setShader(null);
                    ring.setColor(withAlpha(rimTop(), 0x46));
                    canvas.drawPath(innerPath, ring);
                }
            }

            // ---- 2. 取不到背景（弹窗 / 悬浮窗）时的自带渐变
            if (!painted) {
                fill.setShader(fallbackShader(b));
                fill.setAlpha(255);
                canvas.drawPath(path, fill);
            }

            // ---- 3. 染色（决定这块玻璃偏冷还是偏红）
            int tint = tint();
            if (Color.alpha(tint) > 0) {
                fill.setShader(null);
                fill.setColor(tint);
                canvas.drawPath(path, fill);
            }

            // ---- 4. 顶部镜面高光：一条斜着扫过上半部分的光带
            boolean capsule = kind == PILL_GHOST || kind == PILL_PRIMARY
                    || kind == CHIP || kind == CHIP_OK || kind == NAV_TAB;
            if (capsule) {
                sheen.setShader(new LinearGradient(b.left, b.top, b.left, b.top + b.height() * 0.72f,
                        new int[]{sheenTop(), sheenMid(), 0x00FFFFFF},
                        new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
            } else {
                sheen.setShader(new LinearGradient(
                        b.left, b.top, b.left + b.width() * 0.55f, b.top + b.height() * 0.95f,
                        new int[]{sheenTop(), sheenMid(), 0x00FFFFFF},
                        new float[]{0f, 0.46f, 1f}, Shader.TileMode.CLAMP));
            }
            canvas.drawPath(path, sheen);

            /*
             * 4.1 左上角的一团反光。
             *
             * 真玻璃被灯照着，最亮的不是整条边，而是靠近上沿偏左的一小块圆形高光。
             * 少了这一团，玻璃看着还是「均匀的半透明色块」。
             */
            int spec = specColor();
            if (Color.alpha(spec) > 0) {
                /*
                 * 半径必须按「短边」算。
                 * 之前按长边算，一块 340dp 宽的卡片会得到一个 289dp 的光斑，
                 * 等于整块玻璃被刷成白的 —— 那张图就是这么来的。
                 */
                float sr = Math.min(b.width(), b.height()) * 0.62f;
                if (sr < dp(8)) sr = dp(8);
                float scx = b.left + b.width() * 0.26f;
                float scy = b.top + b.height() * 0.06f;
                specPaint.setShader(new RadialGradient(scx, scy, sr,
                        new int[]{spec, 0x00FFFFFF}, new float[]{0f, 1f}, Shader.TileMode.CLAMP));
                canvas.drawPath(path, specPaint);
            }

            /*
             * 4.2 内壁（斜切面）。
             *
             * 玻璃是有厚度的：上边缘往里有一圈 2~3dp 的亮带，下边缘对应一圈暗带，
             * 中间过渡。这一圈 bevel 是「厚玻璃」和「半透明色块」最大的区别。
             */
            float bw = dp(2.6f);
            bevel.setStyle(Paint.Style.STROKE);
            bevel.setStrokeWidth(bw);
            /*
             * 只在「上沿」有亮带，30% 处就消失。
             *
             * 上一版这条渐变一路到 100%（末尾还给一层 0x14000000 暗边），
             * 结果黑底上读出来是「整圈发亮 + 下半圈发灰」 —— 一块玻璃变成画框。
             * 真玻璃只在受光的那条棱上有亮线，其余部分必须干净。
             */
            bevel.setShader(new LinearGradient(b.left, b.top, b.left, b.top + b.height() * 0.34f,
                    new int[]{bevelTop(), bevelMid(), 0x00FFFFFF},
                    new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
            RectF bi = new RectF(rf);
            bi.inset(bw / 2f, bw / 2f);
            buildRadii(bi);
            bevelPath.reset();
            bevelPath.addRoundRect(bi, radii, Path.Direction.CW);
            /*
             * 只在路径内部画：clip 之后描边的一半被裁掉，剩下的正好贴在玻璃内沿，
             * 不会跑到外面去糊住外投影。
             */
            canvas.save();
            canvas.clipPath(path);
            canvas.drawPath(bevelPath, bevel);
            canvas.restore();

            // ---- 5. 边缘亮线：上边最亮往下渐暗，这是「玻璃有一层壳」的来源
            rim.setStyle(Paint.Style.STROKE);
            rim.setStrokeWidth(dp(1.2f));
            rim.setShader(new LinearGradient(b.left, b.top, b.left, b.bottom,
                    new int[]{rimTop(), rimMid(), rimBottom()}, new float[]{0f, 0.45f, 1f},
                    Shader.TileMode.CLAMP));
            canvas.drawPath(path, rim);

            // ---- 6. 边缘色散：上沿偏红、下沿偏青，极细一层，模拟折射彩边
            if (disperse()) {
                rim.setStrokeWidth(dp(1.6f));
                rim.setShader(new LinearGradient(b.left, b.top, b.right, b.bottom,
                        new int[]{0x33FF4D6D, 0x00000000, 0x3325F4EE},
                        new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
                canvas.drawPath(path, rim);
            }

            // ---- 7. 底部内阴影：玻璃下缘压在内容上
            int inSh = innerShadow();
            if (inSh != 0) {
                sheen.setShader(new LinearGradient(b.left, b.top + b.height() * 0.62f,
                        b.left, b.bottom,
                        new int[]{0x00000000, inSh}, new float[]{0f, 1f}, Shader.TileMode.CLAMP));
                canvas.drawPath(path, sheen);
            }

            // ---- 8. 输入框获得焦点时的红色呼吸边
            View h2 = host.get();
            if (kind == FIELD && h2 != null && h2.isFocused()) {
                rim.setShader(null);
                rim.setStyle(Paint.Style.STROKE);
                rim.setStrokeWidth(dp(1.8f));
                rim.setColor(0xA6FE2C55);
                canvas.drawPath(path, rim);
            }
        }

        /** 外投影：几圈逐渐变淡的圆角描边叠出来，比 setShadowLayer 便宜。 */
        private void drawDropShadow(Canvas canvas, RectF b) {
            float dy = shadowDy();
            if (dy == 0) return;
            shadow.setStyle(Paint.Style.STROKE);
            for (int i = 3; i >= 1; i--) {
                float grow = dp(i * 1.8f);
                shf.set(b.left - grow, b.top - grow + dy, b.right + grow, b.bottom + grow + dy);
                /*
                 * 圆角不能超过自身高度的一半。
                 * 以前这里写的是 centerRadius()（胶囊恒为 40dp），
                 * 一颗 34dp 高的「刷新」按钮，阴影圆角 40dp > 17dp —— 
                 * 路径自交，画出来就是上下两道横线，看着像被切平。
                 */
                /*
                 * 宽也要钳。原来只钳了 shf.height()/2f，窄而扁的按钮
                 * （「刷新」这种 2 个字 34dp 高、60dp 宽）宽度方向同样会自交。
                 */
                float sr = Math.min(centerRadius() + grow,
                        Math.min(shf.height(), shf.width()) / 2f);
                buildRadiiFor(shRadii, sr);
                shadowPath.reset();
                shadowPath.addRoundRect(shf, shRadii, Path.Direction.CW);
                shadow.setStrokeWidth(dp(1.5f));
                shadow.setShader(null);
                shadow.setColor(0x14000000);
                canvas.drawPath(shadowPath, shadow);
            }
        }

        private void buildRadii(RectF b) {
            /*
             * 圆角必须钳在「自身高度 / 宽度的一半」以内。
             *
             * Path.addRoundRect 遇到超过半高的圆角会自交：四段弧互相穿过，
             * 结果就是左右两端是圆的、上下各多出一条直线 ——
             * 看上去像按钮被切掉了上下两截。34dp 高的「刷新 / 搜索 / 会话」
             * 小胶囊正好踩在这条线上。
             */
            float r = Math.min(radiusPx(b), Math.min(b.height(), b.width()) / 2f - 0.5f);
            if (r < 1f) r = 1f;
            for (int i = 0; i < 8; i++) radii[i] = r;
            // radii 顺序：左上 右上 右下 左下（每个角两段）
            if (kind == BUBBLE_ME) {
                radii[2] = radii[3] = r * 0.55f;    // 自己的气泡，右上角收紧
            } else if (kind == BUBBLE_OTHER) {
                radii[0] = radii[1] = r * 0.55f;    // 对方气泡，左上角收紧
            } else if (kind == BUBBLE_RECALLED) {
                radii[2] = radii[3] = r * 0.55f;    // 撤回气泡沿用自己气泡的形态
            }
        }

        private void buildRadiiFor(float[] out, float r) {
            for (int i = 0; i < 8; i++) out[i] = r;
        }

        private float centerRadius() {
            switch (kind) {
                case PILL_GHOST:
                case PILL_PRIMARY:
                case CHIP:
                case NAV_TAB:
                case NAV: return dp(40);
                case HERO: return dp(30);
                case PANEL: return dp(28);
                case TIP: return dp(22);
                case BUBBLE_ME:
                case BUBBLE_OTHER:
                case BUBBLE_RECALLED: return dp(20);
                case FIELD:
                case CARD_INNER:
                case LOG_BOX: return dp(18);
                default: return dp(26);
            }
        }

        private float radiusPx(RectF b) {
            switch (kind) {
                case PILL_GHOST:
                case PILL_PRIMARY:
                case CHIP:
                case NAV_TAB:
                case CHIP_OK:
                case NAV:
                    return b.height() / 2f;
                case CARD_INNER:
                case LOG_BOX:
                case FIELD:
                    return dp(18);
                case HERO:
                    return dp(30);
                case TIP:
                    return dp(22);
                case BUBBLE_ME:
                case BUBBLE_OTHER:
                case BUBBLE_RECALLED:
                    return dp(20);
                case PANEL:
                    return dp(28);
                default:
                    return dp(26);
            }
        }

        private float shadowDy() {
            switch (kind) {
                case CARD:
                case HERO:
                case NAV:
                case PANEL:
                case TIP:
                case PILL_PRIMARY:
                case PILL_GHOST: return dp(3f);
                case BUBBLE_ME:
                case BUBBLE_OTHER: return dp(2f);
                default: return 0;
            }
        }

        /** 边缘色散：一圈极细的彩虹描边，真玻璃折光的招牌。 */
                /** 边缘色散：上一版在每条边都描了红/青两道，黑底上直接读成彩色画框，全关。 */
        private boolean disperse() {
            return false;
        }

        /** 透镜放大：越大越像一块厚玻璃，太大会把背景拉开成糊。 */
        private float lensScale() {
            switch (kind) {
                case NAV:
                case PILL_PRIMARY: return 1.09f;
                case PANEL: return 1.08f;
                case CARD: return 1.07f;
                case BUBBLE_ME:
                case BUBBLE_OTHER: return 1.035f;
                default: return 1.05f;
            }
        }

        /*
         * 取样不透明度。
         *
         * 以前只有 118~198，玻璃后面几乎什么都透不出来 —— 用户说的「顶多是毛玻璃」
         * 有一半是这里造成的。现在统一抬到 150~220：玻璃里能看见背景的颜色在流动，
         * 文字仍然压得住（靠下面的 tint 再压一层深色）。
         */
                /** 取样不透明度：低了看不出后面有东西，高了字发糊。 */
        private int backdropAlpha() {
            /*
             * 取样不透明度 = 玻璃把背景压暗多少。
             *
             * 原来是 172~196（67%~77%），玻璃几乎是实心的，后面的极光
             * 只能透出一点点灰 —— 那看起来不像玻璃，像一块磨砂塑料。
             *
             * 真正液态玻璃的观感是「背景清楚可见，只是被折射 + 压暗」，
             * 所以这里整体降一档（CARD 172→128），让底色透上来。
             * 同时 tint() 那边会补一层深色压字，正文可读性不受影响。
             */
            switch (kind) {
                case CARD: return 128;
                case CARD_INNER: return 150;
                case FIELD: return 140;
                case LOG_BOX: return 200;
                case PILL_GHOST: return 112;
                case PILL_PRIMARY: return 150;
                case NAV: return 132;
                case NAV_TAB: return 150;
                case PANEL: return 168;
                case BUBBLE_OTHER: return 160;
                case BUBBLE_ME: return 170;
                case BUBBLE_RECALLED: return 170;
                case HERO: return 0;
                case TIP: return 176;
                case CHIP: return 146;
                case CHIP_OK: return 150;
                default: return 190;
            }
        }

        /*
         * 染色。
         *
         * 这里已经不是「一层白」了，改成带色相的一层：
         * 内容卡压冷蓝黑（0x05060A），提示条压暖红黑，玻璃按钮压淡白。
         * 压色相是为了让玻璃透出来的颜色不是灰蒙蒙的一片。
         */
                /** 染色：卡片几乎不加白，凹槽压黑，按钮提白。 */
        private int tint() {
            switch (kind) {
                case CARD: return 0x2A0A1018;   // 略微压深，白字在彩色底上才压得住
                case CARD_INNER: return 0x46000000;
                case FIELD: return 0x3E000000;
                case LOG_BOX: return 0x78000000;
                case PILL_GHOST: return 0x0EFFFFFF;
                case PILL_PRIMARY: return 0x00000000;
                case NAV: return 0x0AFFFFFF;
                case NAV_TAB: return 0x18FFFFFF;
                case PANEL: return 0x0AFFFFFF;
                case BUBBLE_OTHER: return 0x0CFFFFFF;
                case BUBBLE_ME: return 0x12FFFFFF;
                case BUBBLE_RECALLED: return 0x2E1FBF6E;
                case HERO: return 0x00000000;
                case TIP: return 0x08FFFFFF;
                case CHIP: return 0x12FFFFFF;
                case CHIP_OK: return 0x00000000;
                default: return 0x0CFFFFFF;
            }
        }

                /** 顶部镜面高光起点。 */
        private int sheenTop() {
            switch (kind) {
                case PILL_PRIMARY: return 0x22FFFFFF;
                case NAV: return 0x14FFFFFF;
                case PANEL: return 0x12FFFFFF;
                case NAV_TAB: return 0x1CFFFFFF;
                case PILL_GHOST: return 0x16FFFFFF;
                case BUBBLE_ME: return 0x14FFFFFF;
                case CARD: return 0x0AFFFFFF;
                default: return 0x10FFFFFF;
            }
        }

                /** 镜面高光中段。 */
        private int sheenMid() {
            switch (kind) {
                case PILL_PRIMARY: return 0x0EFFFFFF;
                case NAV: return 0x08FFFFFF;
                case CARD: return 0x04FFFFFF;
                case BUBBLE_ME: return 0x08FFFFFF;
                default: return 0x08FFFFFF;
            }
        }

        /** 内壁（厚高光）上沿颜色，玻璃的厚度就靠这条。 */
                /** 内壁上沿：玻璃的厚度只靠这一条体现。 */
        private int bevelTop() {
            switch (kind) {
                case PILL_PRIMARY: return 0x28FFFFFF;
                case NAV: return 0x16FFFFFF;
                case PANEL: return 0x14FFFFFF;
                case NAV_TAB: return 0x22FFFFFF;
                case PILL_GHOST: return 0x1AFFFFFF;
                case BUBBLE_ME: return 0x12FFFFFF;
                case BUBBLE_OTHER: return 0x12FFFFFF;
                case CARD: return 0x0EFFFFFF;
                case CHIP: return 0x16FFFFFF;
                case FIELD: return 0x08FFFFFF;
                case CARD_INNER: return 0x06FFFFFF;
                case LOG_BOX: return 0x04FFFFFF;
                default: return 0x10FFFFFF;
            }
        }

                /** 内壁中段：几乎不留痕，否则整圈变成画框。 */
        private int bevelMid() {
            switch (kind) {
                case PILL_PRIMARY: return 0x0AFFFFFF;
                case NAV: return 0x06FFFFFF;
                case CARD: return 0x04000000;
                default: return 0x06000000;
            }
        }

        /** 高光斑：玻璃上沿那一小团被灯照亮的地方。 */
                /** 左上角那团反光。 */
        private int specColor() {
            switch (kind) {
                case PILL_PRIMARY: return 0x20FFFFFF;
                case NAV: return 0x14FFFFFF;
                case PILL_GHOST: return 0x14FFFFFF;
                case PANEL: return 0x12FFFFFF;
                case CARD: return 0x0EFFFFFF;
                case BUBBLE_ME: return 0x10FFFFFF;
                case CARD_INNER: return 0x08FFFFFF;
                case LOG_BOX: return 0x06FFFFFF;
                default: return 0x10FFFFFF;
            }
        }

                /** 顶边亮线：只在上沿亮，往下必须干净地消失。 */
        private int rimTop() {
            switch (kind) {
                case PILL_PRIMARY: return 0x96FFFFFF;
                case NAV: return 0x76FFFFFF;
                case NAV_TAB: return 0x96FFFFFF;
                case PANEL: return 0x6EFFFFFF;
                case PILL_GHOST: return 0x78FFFFFF;
                case BUBBLE_ME: return 0x6EFFFFFF;
                case CARD: return 0x68FFFFFF;
                case CHIP: return 0x70FFFFFF;
                case FIELD: return 0x3EFFFFFF;
                case CARD_INNER: return 0x3AFFFFFF;
                case TIP: return 0x50FFFFFF;
                case LOG_BOX: return 0x28FFFFFF;
                case BUBBLE_OTHER: return 0x60FFFFFF;
                default: return 0x50FFFFFF;
            }
        }

                /** 中段：0 表示顶边亮线到中段就没了 —— 整圈描边会变成画框。 */
        private int rimMid() {
            switch (kind) {
                case PILL_PRIMARY: return 0x0EFFFFFF;
                case NAV_TAB: return 0x0AFFFFFF;
                default: return 0x00000000;
            }
        }

                /** 底边：同样归零，黑底上不能有下半圈的亮线。 */
        private int rimBottom() {
            switch (kind) {
                case PILL_PRIMARY: return 0x0CFFFFFF;
                case BUBBLE_ME: return 0x0AFFFFFF;
                case BUBBLE_RECALLED: return 0x5537A86B;
                default: return 0x00000000;
            }
        }

                /** 底部内阴影：轻微的，只用来把玻璃「坐」在背景上。 */
        private int innerShadow() {
            switch (kind) {
                case CARD: return 0x12000000;
                case PANEL: return 0x14000000;
                case NAV: return 0x12000000;
                case FIELD: return 0x1E000000;
                case CARD_INNER: return 0x22000000;
                case LOG_BOX: return 0x32000000;
                default: return 0;
            }
        }

        private Shader fallbackShader(Rect b) {
            if (kind == PILL_PRIMARY) {
                /*
                 * 主按钮：一块「白玻璃」。
                 *
                 * 先后试过：抖音红（太冲）→ 青色玻璃（像塑料按钮）→ 现在这个。
                 * 现在这块是接近白的冷灰，配深色文字，在近黑背景上是整屏最亮的一块，
                 * 但因为它仍然带渐变 + 顶棱高光，读起来是「透光」而不是「涂了白色」。
                 * 取不到背景（悬浮球、弹窗）时用这套实心渐变，保证一定看得见。
                 */
                return new LinearGradient(b.left, b.top, b.left, b.bottom,
                        new int[]{0xFFF2F4F9, 0xFFDCE1EC, 0xFFBFC6D6},
                        new float[]{0f, 0.52f, 1f}, Shader.TileMode.CLAMP);
            }
            if (kind == CHIP_OK) {
                return new LinearGradient(b.left, b.top, b.left, b.bottom,
                        new int[]{0xFF2FC574, 0xFF1E9A57},
                        new float[]{0f, 1f}, Shader.TileMode.CLAMP);
            }
            if (kind == BUBBLE_ME) {
                return new LinearGradient(b.left, b.top, b.left, b.bottom,
                        new int[]{0x3AFFFFFF, 0x1AFFFFFF},
                        new float[]{0f, 1f}, Shader.TileMode.CLAMP);
            }
            if (kind == BUBBLE_RECALLED) {
                return new LinearGradient(b.left, b.top, b.left, b.bottom,
                        new int[]{0xFF1E3A2A, 0xFF14261C},
                        new float[]{0f, 1f}, Shader.TileMode.CLAMP);
            }
            /*
             * 其余（弹窗、悬浮面板、悬浮球）：同族的冷灰。
             * 比以前的 0xFF2A2D38 亮一点，因为在近黑底上「太深的玻璃」等于没有。
             */
            return new LinearGradient(b.left, b.top, b.left, b.bottom,
                    new int[]{0xFF31353F, 0xFF23262E, 0xFF191B21},
                    new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP);
        }

        @Override
        public void setAlpha(int alpha) {
            fill.setAlpha(alpha);
        }

        @Override
        public void setColorFilter(ColorFilter cf) {
            fill.setColorFilter(cf);
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    // ------------------------------------------------------------ 对话框

    /** 弹窗统一：背景透明 + 31+ 真背景模糊，让玻璃弹窗底下是虚的。 */
    public static void styleDialog(android.app.Dialog d) {
        if (d == null || d.getWindow() == null) return;
        d.getWindow().setBackgroundDrawable(
                new android.graphics.drawable.ColorDrawable(0x00000000));
        d.getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        android.view.WindowManager.LayoutParams lp = d.getWindow().getAttributes();
        lp.dimAmount = 0.55f;
        d.getWindow().setAttributes(lp);
        if (Build.VERSION.SDK_INT >= 31) {
            try {
                d.getWindow().addFlags(
                        android.view.WindowManager.LayoutParams.FLAG_BLUR_BEHIND);
                d.getWindow().setBackgroundBlurRadius((int) dp(d.getContext(), 22));
            } catch (Throwable ignored) {
                // 系统没开背景模糊（部分 ROM 关闭了 surface_flinger blur），忽略
            }
        }
    }

    static float dp(android.content.Context c, float v) {
        return v * c.getResources().getDisplayMetrics().density;
    }

    /** 造一块玻璃面板（弹窗内容用）。 */
    public static android.widget.LinearLayout panel(Context c) {
        android.widget.LinearLayout box = new android.widget.LinearLayout(c);
        box.setOrientation(android.widget.LinearLayout.VERTICAL);
        // sample=true：弹层是独立窗口，会走「跨窗口近似取样」那条路，
        // 取到的是屏幕相对位置的一块光雾 —— 比纯色兜底好看得多。
        box.setBackground(new GlassDrawable(c, PANEL, true, box));
        int p = (int) dp(c, 20);
        box.setPadding(p, p, p, (int) dp(c, 16));
        return box;
    }

    /** 给已经存在的容器套一层玻璃（保留它自己的 padding）。 */
    public static void wrap(View v) {
        v.setBackground(new GlassDrawable(v.getContext(), PANEL, true, v));
    }

    // ---------------------------------------------------------------- 玻璃弹窗

    /** 玻璃弹窗：系统 AlertDialog 的底板改不动，这里自己拼一块 PANEL 玻璃。 */
    public static Sheet sheet(Context c, String title) {
        return new Sheet(c, title);
    }

    public static final class Sheet {
        private final android.app.Dialog dialog;
        private final Context ctx;
        private final LinearLayout panel;
        private final LinearLayout actions;
        private final LinearLayout outer;
        private final MaxScroll vscroll;
        private boolean shown;

        Sheet(Context c, String title) {
            ctx = c;
            dialog = new android.app.Dialog(c,
                    android.R.style.Theme_DeviceDefault_Dialog_NoActionBar);
            dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);

            outer = new LinearLayout(c);
            outer.setOrientation(LinearLayout.VERTICAL);
            /*
             * 水平居中。用户 m03733 图三说「还不居中」。
             *
             * 内容是宽度 MATCH_PARENT 的，本来应该撑满窗口；但内容短的时候
             * MaxScroll 会用 AT_MOST 重新量一次，某些 ROM 上量出来的宽度
             * 会小于窗口宽，看起来就偏在一边。这里让 outer 自己居中兜底。
             */
            outer.setGravity(android.view.Gravity.CENTER_HORIZONTAL);
            outer.setPadding((int) dp(c, 8), (int) dp(c, 8), (int) dp(c, 8), (int) dp(c, 8));

            panel = new LinearLayout(c);
            panel.setOrientation(LinearLayout.VERTICAL);
            panel.setBackground(new GlassDrawable(c, PANEL, true, panel));
            panel.setPadding((int) dp(c, 20), (int) dp(c, 18),
                    (int) dp(c, 20), (int) dp(c, 18));
            /*
             * 面板外面套一层 ScrollView，动作按钮放在 ScrollView 外面。
             *
             * 早先直接把按钮加进 panel，装「完整 JSON」这种长内容时，
             * panel 被内容撑到超过一屏，底部那行动作按钮就被裁到屏幕外 ——
             * 用户看到的是「这个页没有完成和复制按钮」。
             *
             * 现在：内容在 ScrollView 里滚，按钮永远钉在面板底部。
             * 内容短的时候 ScrollView 只占内容那么高，按钮紧跟着它，
             * 视觉上和以前一样。
             */
            /*
             * 高度自适应（用户 m03733 图一/图二/图三）。
             *
             * 上一版给 vscroll 设了 weight=1，于是它把对话框剩下的高度全吃掉 ——
             * 内容是「改昵称」这种三行小东西时，底下就拖出一大片空白，
             * 按钮被压到屏幕最底、下巴还被窗口边缘切掉。
             *
             * 现在换成 MaxScroll：高度 = min(内容高, 屏高 62%)，按钮紧跟其后。
             */
            vscroll = new MaxScroll(c);
            vscroll.setFillViewport(false);
            vscroll.setVerticalScrollBarEnabled(true);
            vscroll.setScrollBarStyle(android.view.View.SCROLLBARS_INSIDE_OVERLAY);
            vscroll.setClipToPadding(false);
            outer.addView(vscroll, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT));
            vscroll.addView(panel, new android.widget.FrameLayout.LayoutParams(
                    android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                    android.widget.FrameLayout.LayoutParams.WRAP_CONTENT));
            dialog.setContentView(outer);
            styleDialog(dialog);

            if (title != null && !title.isEmpty()) {
                TextView t = Ui.tv(c);
                t.setText(title);
                t.setTextSize(17);
                Ui.bold(t);
                t.setTextColor(0xFFF4F6FA);
                panel.addView(t, new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT));
            }

            actions = new LinearLayout(c);
            actions.setOrientation(LinearLayout.HORIZONTAL);
            actions.setGravity(android.view.Gravity.CENTER_VERTICAL);
            /*
             * 下边距给足。用户 m03733 图二说的「下巴被截断」就是按钮行贴到了
             * 对话框底边：面板圆角在底部收进去，按钮却画到了圆角外面，
             * 看起来像被切掉一块。这里把按钮行整体往上抬一点。
             */
            actions.setPadding((int) dp(c, 20), (int) dp(c, 14), (int) dp(c, 20), (int) dp(c, 6));
        }

        public Sheet message(String s) {
            TextView v = Ui.tv(ctx);
            v.setText(s);
            v.setTextSize(13);
            v.setTextColor(0xFFA6AEBF);
            v.setLineSpacing((int) dp(ctx, 3), 1f);
            v.setPadding(0, (int) dp(ctx, 12), 0, 0);
            panel.addView(v, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT));
            return this;
        }

        public Sheet view(View v) {
            if (v.getParent() instanceof android.view.ViewGroup) {
                ((android.view.ViewGroup) v.getParent()).removeView(v);
            }
            /*
             * 尊重调用方已经设好的高度。
             *
             * 「完整 JSON」那种弹窗会先给 ScrollView 钉一个屏高 42% 的上限，
             * 这里如果无条件改写成 WRAP_CONTENT，那个上限就白设了 ——
             * 面板又被内容撑高，动作按钮再次被挤出屏幕。
             */
            int hgt = LinearLayout.LayoutParams.WRAP_CONTENT;
            android.view.ViewGroup.LayoutParams cur = v.getLayoutParams();
            if (cur != null && cur.height > 0) hgt = cur.height;
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, hgt);
            p.topMargin = (int) dp(ctx, 12);
            panel.addView(v, p);
            return this;
        }

        public Sheet items(final String[] list,
                           final android.content.DialogInterface.OnClickListener l) {
            LinearLayout col = new LinearLayout(ctx);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setPadding(0, (int) dp(ctx, 8), 0, 0);
            for (int i = 0; i < list.length; i++) {
                final int pos = i;
                TextView row = Ui.tv(ctx);
                row.setText(list[i]);
                row.setTextSize(14);
                row.setTextColor(0xFFF4F6FA);
                row.setPadding(0, (int) dp(ctx, 11), 0, (int) dp(ctx, 11));
                row.setOnClickListener(new View.OnClickListener() {
                    public void onClick(View v) {
                        dismiss();
                        if (l != null) l.onClick(dialog, pos);
                    }
                });
                row.setOnTouchListener(new View.OnTouchListener() {
                    public boolean onTouch(View v, android.view.MotionEvent e) {
                        int a = e.getActionMasked();
                        if (a == android.view.MotionEvent.ACTION_DOWN) v.setAlpha(0.6f);
                        else if (a == android.view.MotionEvent.ACTION_UP
                                || a == android.view.MotionEvent.ACTION_CANCEL) v.setAlpha(1f);
                        return false;
                    }
                });
                col.addView(row, new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT));
                if (i < list.length - 1) {
                    View dv = new View(ctx);
                    dv.setBackgroundColor(0x14FFFFFF);
                    col.addView(dv, new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT, 1));
                }
            }
            panel.addView(col, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT));
            return this;
        }

        public Sheet positive(String text, final View.OnClickListener l) {
            return button(text, true, l);
        }

        public Sheet negative(String text, final View.OnClickListener l) {
            return button(text, false, l);
        }

        private Sheet button(String text, boolean primary, final View.OnClickListener l) {
            Button b = Ui.btn(ctx);
            b.setText(text);
            b.setAllCaps(false);
            b.setTextSize(13);
            Ui.bold(b);
            b.setTextColor(primary ? 0xFF101218 : 0xFFFFFFFF);
            b.setBackground(new GlassDrawable(ctx,
                    primary ? PILL_PRIMARY : PILL_GHOST, false, b));
            b.setStateListAnimator(null);
            b.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    dismiss();
                    if (l != null) l.onClick(v);
                }
            });
            if (actions.getChildCount() > 0) actions.addView(Ui.space(ctx, 8));
            actions.addView(b, new LinearLayout.LayoutParams(0, (int) dp(ctx, 44), 1f));
            return this;
        }

        public android.app.Dialog show() {
            /*
             * 按钮加到 outer（ScrollView 外面），不是 panel 里面。
             *
             * 加进 panel 的话，内容一长按钮就跟着滚到底部去了；
             * 挂在 outer 上它永远贴在窗口底部，内容再长也点得到。
             */
            if (actions.getChildCount() > 0 && actions.getParent() == null) {
                outer.addView(actions, new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT));
            }
            shown = true;
            dialog.show();
            if (dialog.getWindow() != null) {
                android.util.DisplayMetrics dm = ctx.getResources().getDisplayMetrics();
                android.view.WindowManager.LayoutParams lp = dialog.getWindow().getAttributes();
                lp.width = Math.min(dm.widthPixels - (int) dp(ctx, 40),
                        (int) dp(ctx, 380));
                /*
                 * 高度交给内容决定，只卡一个上限。
                 *
                 * 以前这里是死钉 0.82 屏高：小弹窗（改昵称）就拖着一大片空白，
                 * 按钮沉到底部，圆下巴还被窗口边缘削掉 —— 用户 m03733 第 1、2 条。
                 * 现在 WRAP_CONTENT + 上限 0.9 屏高：内容多高窗口就多高，
                 * 内容超长时封顶，滚动由里面那层 MaxScroll 承担。
                 */
                lp.height = android.view.WindowManager.LayoutParams.WRAP_CONTENT;
                // 明确居中：Theme_DeviceDefault_Dialog 在部分 ROM 上默认贴着上边
                lp.gravity = android.view.Gravity.CENTER;
                dialog.getWindow().setAttributes(lp);
            }
            return dialog;
        }

        public void dismiss() {
            if (!shown) return;
            shown = false;
            try { dialog.dismiss(); } catch (Throwable ignored) { }
        }
    }
}
