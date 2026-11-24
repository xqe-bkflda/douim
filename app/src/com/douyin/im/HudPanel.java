package com.douyin.im;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;

/**
 * 切角 HUD 面板（科技感卡片底）。
 *
 * 设计来源：GitHub 上的 scifi-ui-kit（boy-offi9-inc/scifi-ui-kit）里
 * {@code SciFiCardPainter} 的绘制思路 —— 对角切角 + 双层描边 + 外发光 +
 * 斜纹警示带 + 刻度。原理是纯粹的 Canvas + Path，不依赖任何库，
 * 正好符合这个工程「只有 android.jar」的构建条件（minSdk 21 也能用）。
 *
 * 和原版比，这里做了三处取舍：
 *
 *   ① 去掉网格和游动斜纹（march）—— 设置页有十几张卡，每张都在动会晕，
 *      而且持续 invalidate 在低端机上掉帧。只留静态切角 + 发光。
 *   ② 切角只切「左上 + 右下」两个对角，不做四角全切 ——
 *      设置页是长列表，四角全切的形状在竖直排列时会切出一排锯齿。
 *   ③ 发光用「粗描边 + 低透明度」模拟（同原版），没有用 BlurMaskFilter：
 *      后者在硬件加速下有兼容问题，某些 ROM 上直接画不出东西。
 *
 * 用法：把它当普通 ViewGroup 的 background 是不行的（背景画不到子 View 下面），
 * 所以这里做成「一个 View，放在卡片容器最底层，尺寸跟随父容器」。
 * {@link Panel} 静态方法负责把它和内容组装起来。
 */
final class HudPanel extends View {

    /** 主色（跟 App 的青色一致） */
    int accent = 0xFF25F4EE;

    /** 描边粗细（px），密度换算后传入 */
    float strokePx = 1.5f;

    /** 切角大小（px） */
    float cutPx = 18f;

    /** 内层描边的偏移（px），0 = 不画内层 */
    float insetPx = 6f;

    /** 发光强度，1 = 标准 */
    float glow = 1f;

    /** 填充透明度 0..1 */
    float fill = 0.06f;

    /** 左下角的刻度数量，0 = 不画 */
    int ticks = 0;

    /** 右上角的小方块数量，0 = 不画 */
    int dots = 0;

    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path frame = new Path();
    private final Path inner = new Path();

    HudPanel(Context c) {
        super(c);
        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setStrokeJoin(Paint.Join.MITER);
        strokePaint.setStrokeCap(Paint.Cap.SQUARE);
        fillPaint.setStyle(Paint.Style.FILL);
        setWillNotDraw(false);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float w = getWidth(), h = getHeight();
        float s = strokePx;
        /*
         * 留出 stroke 的一半给描边，否则右/下边线会被 View 边界裁掉一半，
         * 看着像「框没画完」。
         */
        float l = s, t = s, r = w - s, b = h - s;
        if (r - l < s * 8f || b - t < s * 8f) return;

        float cut = Math.min(cutPx, Math.min(r - l, b - t) / 3f);
        cutPath(frame, l, t, r, b, cut);

        // 1) 底色
        fillPaint.setColor(withAlpha(accent, fill));
        canvas.drawPath(frame, fillPaint);

        // 2) 外发光：一条很粗、很淡的同色描边
        strokePaint.setStrokeWidth(s * 5f);
        strokePaint.setColor(withAlpha(accent, 0.06f * glow));
        canvas.drawPath(frame, strokePaint);

        // 3) 主线
        strokePaint.setStrokeWidth(s);
        strokePaint.setColor(withAlpha(accent, 0.55f));
        canvas.drawPath(frame, strokePaint);

        // 4) 内层细线（双层感，scifi-ui-kit 的 layers）
        if (insetPx > 0 && r - l > s * 26f && b - t > s * 26f) {
            float d = insetPx;
            float c2 = Math.max(2f, cut * 0.55f);
            cutPath(inner, l + d, t + d, r - d, b - d, c2);
            strokePaint.setStrokeWidth(s * 0.7f);
            strokePaint.setColor(withAlpha(accent, 0.16f));
            canvas.drawPath(inner, strokePaint);
        }

        // 5) 左上角加粗角标：让「这是块屏」的感觉出来
        strokePaint.setStrokeWidth(s * 2.6f);
        strokePaint.setColor(withAlpha(accent, 0.85f));
        canvas.drawLine(l, t + cut, l, t, strokePaint);
        canvas.drawLine(l, t, l + cut, t, strokePaint);

        // 6) 右下角加粗角标
        canvas.drawLine(r, b - cut, r, b, strokePaint);
        canvas.drawLine(r, b, r - cut, b, strokePaint);

        // 7) 刻度（左下）
        if (ticks > 0) {
            strokePaint.setStrokeWidth(s * 0.8f);
            strokePaint.setColor(withAlpha(accent, 0.5f));
            float x0 = l + s * 4f;
            for (int i = 0; i < ticks; i++) {
                float y = b - s * 3f - i * s * 2.4f;
                canvas.drawLine(x0, y, x0 + s * 1.8f, y, strokePaint);
            }
        }

        // 8) 方块点（右上）
        if (dots > 0) {
            fillPaint.setColor(withAlpha(accent, 0.55f));
            float size = s * 0.9f;
            for (int i = 0; i < dots; i++) {
                float x = r - cut - s * 4f - i * s * 3f;
                canvas.drawRect(x, t + s * 3f, x + size, t + s * 3f + size, fillPaint);
            }
        }
    }

    /**
     * 切角矩形路径：只切左上和右下。
     *
     * 顺序必须绕一圈画（上→右→下→左），中间不能跳；
     * 原版是四角可配置，这里固定对角两刀，形状更像「屏幕」而不是「便签」。
     */
    private void cutPath(Path p, float l, float t, float r, float b, float cut) {
        p.reset();
        p.moveTo(l + cut, t);
        p.lineTo(r, t);              // 上边
        p.lineTo(r, b - cut);        // 右边
        p.lineTo(r - cut, b);        // 右下切角
        p.lineTo(l, b);              // 下边
        p.lineTo(l, t + cut);        // 左边
        p.close();                   // 左上切角（自动闭合这条线）
    }

    // ------------------------------------------------------------ 组装助手

    /**
     * 造一个「切角面板 + 内容」的容器。
     *
     * 为什么不用 setBackground：View 的背景永远画在子 View 下面没错，
     * 但背景是 Drawable，画切角和发光要一直拿到实时宽高 —— 用自定义
     * Drawable 也能做，可是每张卡都新建一个 Drawable 会多出十几个对象；
     * 更关键的是背景 Drawable 不吃 padding 之外的内边距控制，
     * 想让描边贴着卡片边缘、内容再往里缩，用两层 View 最直接。
     *
     * 结构：
     *   FrameLayout
     *     ├ HudPanel（match_parent，最底层）
     *     └ content（match_parent，带 padding）
     *
     * 返回的 content 就是原来 Ui.card() 的位置，调用方往里 addView 即可。
     */
    static android.widget.FrameLayout panel(Context c, int padDp, float cutDp,
                                            boolean strong, int tickCount, int dotCount) {
        android.widget.FrameLayout box = new android.widget.FrameLayout(c);

        HudPanel bg = new HudPanel(c);
        float d = c.getResources().getDisplayMetrics().density;
        bg.strokePx = 0.9f * d;
        bg.cutPx = cutDp * d;
        bg.insetPx = 6f * d;
        bg.fill = strong ? 0.085f : 0.05f;
        bg.glow = strong ? 1.25f : 1f;
        bg.ticks = tickCount;
        bg.dots = dotCount;

        box.addView(bg, new android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT));

        android.widget.LinearLayout content = new android.widget.LinearLayout(c);
        content.setOrientation(android.widget.LinearLayout.VERTICAL);
        int p = Math.round(padDp * d);
        content.setPadding(p, p, p, p);
        box.addView(content, new android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                android.widget.FrameLayout.LayoutParams.WRAP_CONTENT));

        return box;
    }

    /** 从 {@link #panel} 返回的容器里取出内容层。 */
    static android.widget.LinearLayout contentOf(android.widget.FrameLayout box) {
        for (int i = 0; i < box.getChildCount(); i++) {
            android.view.View v = box.getChildAt(i);
            if (v instanceof android.widget.LinearLayout) return (android.widget.LinearLayout) v;
        }
        return null;
    }

    /** 按系数改 alpha，保留 RGB。 */
    static int withAlpha(int color, float f) {
        int a = (int) (((color >>> 24) & 0xFF) * f);
        if (a < 0) a = 0;
        if (a > 255) a = 255;
        return (color & 0x00FFFFFF) | (a << 24);
    }
}
