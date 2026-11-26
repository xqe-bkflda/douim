package com.douyin.im;

import android.app.Dialog;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Matrix;
import android.graphics.drawable.ColorDrawable;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 全屏看图。
 *
 * 用户这次第 3 条：点消息详情页里的图片，要变成一张大图，「像别的聊天软件那样」。
 * 详情页原来那一栏只是个 FIT_CENTER 的 ImageView，最多占 30% 屏高，
 * 720×1600 的图缩到那个尺寸还是看不清。所以这里做一屏黑底看图：
 *
 *   · 双指捏合缩放（1x~5x），拖动漫游，双击在「适应屏幕 / 2x」之间切；
 *   · 单指下滑超过 1/4 屏就关掉（微信手感），不用去找 ×；
 *   · 右上角 ✕，顶部显示类型 / 尺寸 / 是不是解密出来的原图；
 *   · 底部「保存到相册」在图到位后才出现。
 *
 * 取图优先级（这是本次改动的重点）：
 *   ① MsgCard.origin + skey → AES-256-GCM 解密得真原图（origin 是 HEIC）；
 *   ② 解不出来 → 退回 MsgCard.img（inline_pic 缩略图 / 普通直链）；
 *   ③ 都没有 → 直接说「这条消息没有图」，不给一个空黑屏。
 *
 * 全手写：工程没有 AndroidX，引不了 PhotoView；ScaleGestureDetector /
 * GestureDetector 是框架自带，够用。
 */
public final class ImageZoom {

    private ImageZoom() { }

    public static void show(final Context ctx, final MsgCard mc) {
        if (ctx == null || mc == null) return;

        /*
         * 主题：API 21 只有 Theme_DeviceDefault_NoActionBar_Fullscreen，
         * _NoTitleBar_Fullscreen 是后来的，minSdk 21 下编不过（aapt2 link 时没有这个 id）。
         * 我们要的是「全屏 + 无标题」，NoActionBar_Fullscreen 正好满足，而且 21 就有。
         */
        final Dialog d = new Dialog(ctx, android.R.style.Theme_DeviceDefault_NoActionBar_Fullscreen);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);

        FrameLayout root = new FrameLayout(ctx);
        root.setBackgroundColor(0xFF000000);

        final ZoomView zv = new ZoomView(ctx);
        zv.onSwipeDown = new Runnable() {
            public void run() { d.dismiss(); }
        };
        root.addView(zv, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // ---- 顶栏：说明 + 关闭 ----
        LinearLayout bar = new LinearLayout(ctx);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(Ui.dp(ctx, 14), Ui.dp(ctx, 10), Ui.dp(ctx, 8), Ui.dp(ctx, 10));

        final TextView info = Ui.tv(ctx);
        info.setText(describe(mc));
        info.setTextSize(11);
        info.setTextColor(0xCCFFFFFF);
        info.setMaxLines(2);
        bar.addView(info, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView close = Ui.tv(ctx);
        close.setText("\u2715");
        close.setTextSize(18);
        close.setTextColor(0xFFFFFFFF);
        close.setPadding(Ui.dp(ctx, 12), Ui.dp(ctx, 2), Ui.dp(ctx, 12), Ui.dp(ctx, 2));
        close.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { d.dismiss(); }
        });
        bar.addView(close);
        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.gravity = Gravity.TOP;
        root.addView(bar, blp);

        // ---- 底部：保存到相册（有图才显示）----
        final TextView save = Ui.tv(ctx);
        save.setText("保存到相册");
        save.setTextSize(12);
        save.setTextColor(Palette.ON_PRIMARY);
        save.setGravity(Gravity.CENTER);
        save.setPadding(Ui.dp(ctx, 18), Ui.dp(ctx, 9), Ui.dp(ctx, 18), Ui.dp(ctx, 9));
        save.setBackground(Glass.drawable(ctx, Glass.PILL_PRIMARY, false, save));
        save.setVisibility(View.GONE);
        FrameLayout.LayoutParams slp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        slp.bottomMargin = Ui.dp(ctx, 30);
        root.addView(save, slp);

        d.setContentView(root);
        Window w = d.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(0xFF000000));
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
            w.setStatusBarColor(0xFF000000);
            w.setNavigationBarColor(0xFF000000);
        }
        d.show();

        // ---- 取图 ----
        if (mc.canDecrypt()) {
            info.setText(describe(mc) + " · 正在解密原图…");
            new Thread(new Runnable() {
                public void run() {
                    final MediaCache.Decoded dp =
                            MediaCache.originBitmap(mc.encryptedChain(), mc.skey);
                    zv.post(new Runnable() {
                        public void run() {
                            if (!d.isShowing()) return;
                            if (dp.ok()) {
                                zv.setImage(dp.bmp);
                                info.setText(describe(mc) + " · "
                                        + dp.bmp.getWidth() + "\u00d7" + dp.bmp.getHeight());
                                armSave(ctx, save, dp.bmp);
                            } else {
                                /*
                                 * 整条链都没出图 → 退回缩略图，并把失败原因显式写在栏上。
                                 *
                                 * 以前这里只说「解密失败」，用户只会觉得「还是缩略图」。
                                 * 现在把 dp.error 摆出来 —— 是下载失败、skey 对不上，
                                 * 还是这台机器没有 HEIF 解码器，一眼能分清。
                                 */
                                info.setText(describe(mc) + " · " + dp.error + "，显示缩略图");
                                fallback(ctx, zv, mc, save, info);
                            }
                        }
                    });
                }
            }).start();
        } else {
            fallback(ctx, zv, mc, save, info);
        }
    }

    /** 没有可解密的原图时走这条：直接拿 mc.img。 */
    private static void fallback(final Context ctx, final ZoomView zv, final MsgCard mc,
                                 final TextView save, final TextView info) {
        final String u = mc.img == null ? "" : mc.img;
        if (u.isEmpty()) {
            info.setText(describe(mc) + " · 这条消息没有图");
            return;
        }
        if (u.startsWith("data:image")) {
            Bitmap b = ImgDec.decode(decodeData(u), 2048);
            if (b != null) {
                zv.setImage(b);
                info.setText(describe(mc) + " · " + b.getWidth() + "\u00d7" + b.getHeight());
                armSave(ctx, save, b);
            } else {
                info.setText(describe(mc) + " · 内嵌图解不出来");
            }
            return;
        }
        java.io.File hit = MediaCache.cached(u);
        if (hit != null) {
            Bitmap b = ImgDec.decode(readFile(hit), 2048);
            if (b != null) {
                zv.setImage(b);
                info.setText(describe(mc) + " · " + b.getWidth() + "\u00d7" + b.getHeight());
                armSave(ctx, save, b);
                return;
            }
        }
        info.setText(describe(mc) + " · 正在下载…");
        new Thread(new Runnable() {
            public void run() {
                byte[] raw = ImgDec.fetch(u);
                final Bitmap b = raw == null ? null : ImgDec.decode(raw, 2048);
                zv.post(new Runnable() {
                    public void run() {
                        if (b != null) {
                            zv.setImage(b);
                            info.setText(describe(mc) + " · "
                                    + b.getWidth() + "\u00d7" + b.getHeight());
                            armSave(ctx, save, b);
                        } else {
                            info.setText(describe(mc) + " · 图片下载失败");
                        }
                    }
                });
            }
        }).start();
    }

    /** 把当前位图存进相册（MediaStore 扫描，API 21 也能用）。 */
    private static void armSave(final Context ctx, final TextView save, final Bitmap b) {
        save.setVisibility(View.VISIBLE);
        save.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                new Thread(new Runnable() {
                    public void run() {
                        String msg;
                        try {
                            java.io.File dir = new java.io.File(
                                    android.os.Environment.getExternalStorageDirectory(),
                                    "DCIM/douim");
                            if (!dir.exists()) dir.mkdirs();
                            java.io.File f = new java.io.File(dir,
                                    "douim_" + System.currentTimeMillis() + ".png");
                            java.io.FileOutputStream o = new java.io.FileOutputStream(f);
                            b.compress(Bitmap.CompressFormat.PNG, 100, o);
                            o.close();
                            android.media.MediaScannerConnection.scanFile(
                                    ctx, new String[]{f.getAbsolutePath()}, null, null);
                            msg = "已保存到 DCIM/douim";
                        } catch (Throwable e) {
                            msg = "保存失败：" + e.getClass().getSimpleName();
                        }
                        final String m = msg;
                        save.post(new Runnable() {
                            public void run() {
                                android.widget.Toast.makeText(ctx, m,
                                        android.widget.Toast.LENGTH_SHORT).show();
                            }
                        });
                    }
                }).start();
            }
        });
    }

    /** 顶部那行说明：类型 + 有没有原图可解。 */
    private static String describe(MsgCard mc) {
        String t = mc.title == null || mc.title.isEmpty() ? "图片" : mc.title;
        if (mc.canDecrypt()) return t + " · 加密原图";
        return t;
    }

    private static byte[] readFile(java.io.File f) {
        try {
            java.io.FileInputStream in = new java.io.FileInputStream(f);
            java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) o.write(buf, 0, n);
            in.close();
            return o.toByteArray();
        } catch (Throwable e) {
            return null;
        }
    }

    private static byte[] decodeData(String dataUrl) {
        try {
            int comma = dataUrl.indexOf(',');
            if (comma < 0) return null;
            return android.util.Base64.decode(dataUrl.substring(comma + 1),
                    android.util.Base64.DEFAULT);
        } catch (Throwable e) {
            return null;
        }
    }

    // ---------------------------------------------------------------- 缩放容器

    /**
     * 能捏能拖的看图容器。
     *
     * 手势分工（这里是唯一一处需要小心的逻辑）：
     *   · ScaleGestureDetector 管两指缩放，以焦点为中心；
     *   · 单指：捏合进行中不动，否则平移 → 每次平移完 clamp 拉回可视区；
     *   · 双击：当前是适应屏幕就放大 2x，否则回到适应屏幕；
     *   · 单指下滑：**只有没放大过**（curScale ≈ minScale）才累计判定关闭，
     *     放大状态下的下滑是「看图」，不能把窗口关掉。
     *
     * 用 Matrix 而不是 layoutParams：缩放和平移同一套坐标，
     * 不会出现「拖到边上弹回来」那种别扭的手感。
     */
    static final class ZoomView extends FrameLayout {

        private final ImageView iv;
        private final Matrix m = new Matrix();
        private final float[] vals = new float[9];
        private final ScaleGestureDetector scale;
        private final GestureDetector taps;

        private float minScale = 1f;
        private float curScale = 1f;
        private static final float MAX_SCALE = 5f;

        private float lastX, lastY, downY;
        private boolean multiTouch;

        /** 下滑关闭回调，ImageZoom 里接到 d.dismiss() */
        Runnable onSwipeDown;

        ZoomView(Context c) {
            super(c);
            iv = new ImageView(c);
            iv.setScaleType(ImageView.ScaleType.MATRIX);
            addView(iv, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

            scale = new ScaleGestureDetector(c,
                    new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                        public boolean onScale(ScaleGestureDetector d) {
                            float k = d.getScaleFactor();
                            float next = curScale * k;
                            if (next < minScale) k = minScale / curScale;
                            if (next > MAX_SCALE) k = MAX_SCALE / curScale;
                            curScale *= k;
                            m.postScale(k, k, d.getFocusX(), d.getFocusY());
                            iv.setImageMatrix(m);
                            clamp();
                            return true;
                        }
                    });

            taps = new GestureDetector(c, new GestureDetector.SimpleOnGestureListener() {
                public boolean onDoubleTap(MotionEvent e) {
                    if (curScale > minScale * 1.5f) {
                        fit();
                    } else {
                        m.postScale(2f, 2f, e.getX(), e.getY());
                        curScale *= 2f;
                        iv.setImageMatrix(m);
                        clamp();
                    }
                    return true;
                }
            });
        }

        void setImage(Bitmap b) {
            iv.setImageBitmap(b);
            post(new Runnable() {
                public void run() { fit(); }
            });
        }

        /** 适应屏幕：等比缩到整张都在屏内并居中；minScale 也钉在这里。 */
        void fit() {
            android.graphics.drawable.Drawable d = iv.getDrawable();
            if (d == null) return;
            int vw = getWidth(), vh = getHeight();
            int dw = d.getIntrinsicWidth(), dh = d.getIntrinsicHeight();
            if (vw <= 0 || vh <= 0 || dw <= 0 || dh <= 0) return;
            float s = Math.min((float) vw / dw, (float) vh / dh);
            minScale = s;
            curScale = s;
            m.reset();
            m.postScale(s, s);
            m.postTranslate((vw - dw * s) / 2f, (vh - dh * s) / 2f);
            iv.setImageMatrix(m);
        }

        /** 平移后把图拉回可视区，别让它被拖没了。 */
        private void clamp() {
            android.graphics.drawable.Drawable d = iv.getDrawable();
            if (d == null) return;
            m.getValues(vals);
            float dx = vals[Matrix.MTRANS_X], dy = vals[Matrix.MTRANS_Y];
            float w = d.getIntrinsicWidth() * vals[Matrix.MSCALE_X];
            float h = d.getIntrinsicHeight() * vals[Matrix.MSCALE_Y];
            int vw = getWidth(), vh = getHeight();
            float nx = 0, ny = 0;
            if (w <= vw) nx = (vw - w) / 2f - dx;
            else if (dx > 0) nx = -dx;
            else if (dx + w < vw) nx = vw - (dx + w);
            if (h <= vh) ny = (vh - h) / 2f - dy;
            else if (dy > 0) ny = -dy;
            else if (dy + h < vh) ny = vh - (dy + h);
            if (nx != 0 || ny != 0) {
                m.postTranslate(nx, ny);
                iv.setImageMatrix(m);
            }
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            taps.onTouchEvent(e);
            scale.onTouchEvent(e);
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    lastX = e.getX();
                    lastY = e.getY();
                    downY = e.getY();
                    multiTouch = false;
                    break;
                case MotionEvent.ACTION_POINTER_DOWN:
                    multiTouch = true;
                    break;
                case MotionEvent.ACTION_MOVE:
                    if (scale.isInProgress()) break;
                    float x = e.getX(), y = e.getY();
                    float dx = x - lastX, dy = y - lastY;
                    lastX = x;
                    lastY = y;
                    m.postTranslate(dx, dy);
                    iv.setImageMatrix(m);
                    clamp();
                    break;
                case MotionEvent.ACTION_UP:
                    float dist = e.getY() - downY;
                    if (!multiTouch && curScale <= minScale * 1.02f
                            && dist > getHeight() / 4f && onSwipeDown != null) {
                        onSwipeDown.run();
                    }
                    break;
                default:
                    break;
            }
            return true;
        }
    }
}
