package com.douyin.im;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.View;
import android.view.animation.DecelerateInterpolator;

/**
 * iOS 那种开关。
 *
 * 旧版（HudKit.Toggle）是个「胶囊轨道 + 方块滑块」，还带发光描边 ——
 * 那是 HUD 语言，不是系统控件语言。这里改成 iOS 的规格：
 *   · 轨道 51×31dp，关 = inset 档灰，开 = 种子色
 *   · 滑块是白色圆（直径 27dp），带 0.5dp 的投影
 *   · 切换时滑块 200ms 滑过去，轨道颜色同时渐变
 *
 * 状态即颜色：一眼看过去不用读字。
 */
public class Switch extends View {

    private final Paint track = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint knob = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint knobShadow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final RectF rf = new RectF();

    private boolean on;
    private float pos;          // 0 = 关，1 = 开
    private Runnable onChange;
    /** 宽度（px）。子类可以改，用于适配老代码里的 44dp 规格。 */
    protected int w;
    protected int h;

    public Switch(Context c) {
        super(c);
        float d = c.getResources().getDisplayMetrics().density;
        w = Math.round(51 * d);
        h = Math.round(31 * d);
        track.setStyle(Paint.Style.FILL);
        knob.setStyle(Paint.Style.FILL);
        knobShadow.setStyle(Paint.Style.FILL);
        setClickable(true);
        setFocusable(true);
        setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                on = !on;
                animateTo(on ? 1f : 0f, true);
                if (onChange != null) onChange.run();
            }
        });
    }

    public void setOn(boolean v) {
        on = v;
        pos = v ? 1f : 0f;
        invalidate();
    }

    public boolean isOn() {
        return on;
    }

    public void onChange(Runnable r) {
        onChange = r;
    }

    private void animateTo(final float target, boolean anim) {
        if (!anim) {
            pos = target;
            invalidate();
            return;
        }
        ValueAnimator a = ValueAnimator.ofFloat(pos, target);
        a.setDuration(200);
        a.setInterpolator(new DecelerateInterpolator(1.4f));
        a.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            public void onAnimationUpdate(ValueAnimator va) {
                pos = (Float) va.getAnimatedValue();
                invalidate();
            }
        });
        a.start();
    }

    @Override
    protected void onMeasure(int wSpec, int hSpec) {
        setMeasuredDimension(w, h);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float d = getResources().getDisplayMetrics().density;
        rf.set(0, 0, w, h);

        // 轨道：关=INSET 灰，开=种子色，中间平滑过渡
        int off = Palette.INSET;
        int onC = Palette.PRIMARY;
        track.setColor(blend(off, onC, pos));
        Squircle.round(path, rf, h / 2f, 2f);
        canvas.drawPath(path, track);

        // 滑块
        float kd = h - 4 * d;               // 直径
        float cy = h / 2f;
        float kx = 2 * d + (w - kd - 4 * d) * pos;
        float cx = kx + kd / 2f;

        knobShadow.setColor(0x33000000);
        canvas.drawCircle(cx, cy + d * 0.6f, kd / 2f, knobShadow);

        knob.setColor(0xFFFFFFFF);
        canvas.drawCircle(cx, cy, kd / 2f, knob);
    }

    private static int blend(int a, int b, float t) {
        int ar = (a >> 16) & 0xFF, ag = (a >> 8) & 0xFF, ab = a & 0xFF;
        int br = (b >> 16) & 0xFF, bg = (b >> 8) & 0xFF, bb = b & 0xFF;
        int r = (int) (ar + (br - ar) * t);
        int g = (int) (ag + (bg - ag) * t);
        int bl = (int) (ab + (bb - ab) * t);
        return 0xFF000000 | (r << 16) | (g << 8) | bl;
    }
}