package com.douyin.im;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.animation.DecelerateInterpolator;
import android.widget.Button;

/**
 * 圆形图标按钮：图标用 Canvas 现画，不放字形。
 *
 * 为什么不用「↻」这种字符：
 *   1. assets/font.ttf 里根本没有 U+21BB，TextView 会 fallback 到系统字，
 *      系统字和自定义字的 ascent/descent 不一样，includeFontPadding 关掉也
 *      还是偏 —— 这就是「刷新图案不在圆心」。
 *   2. 字符的视觉重心不受控，28dp 的圆里画一个字符，永远差 1~2px。
 *
 * 现画的弧按 View 的宽高算圆心，几何上一定在正中。
 *
 * 3.2.0 起图标统一走线性描边（iOS 的手感），颜色默认
 * {@link Palette#INK_DIM}，需要强调时调 {@link #setIconColor(int)}。
 */
public class IconButton extends Button {

    public static final int REFRESH = 0;
    public static final int SEARCH = 1;
    public static final int BACK = 2;
    public static final int CLOSE = 3;
    public static final int PLUS = 4;
    public static final int MORE = 5;
    public static final int CHEVRON = 6;
    public static final int CHECK = 7;
    public static final int BOLT = 8;

    private int icon = REFRESH;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF oval = new RectF();
    private final Path path = new Path();

    public IconButton(Context c) {
        super(c);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        fill.setStyle(Paint.Style.FILL);
        setTextColor(Palette.INK_DIM);
    }

    public IconButton(Context c, String glyph) {
        this(c);
        setIcon(glyph);
    }

    public void setIconColor(int color) {
        setTextColor(color);
        invalidate();
    }

    public void setIcon(String glyph) {
        if (glyph == null) {
            icon = REFRESH;
        } else if (glyph.indexOf('\u21bb') >= 0 || glyph.indexOf('\u27f3') >= 0) {
            icon = REFRESH;
        } else if (glyph.indexOf('\u2039') >= 0 || glyph.indexOf('<') >= 0) {
            icon = BACK;
        } else if (glyph.indexOf('\u203a') >= 0 || glyph.indexOf('>') >= 0) {
            icon = CHEVRON;
        } else if (glyph.indexOf('\u00d7') >= 0 || glyph.indexOf('x') >= 0
                || glyph.indexOf('X') >= 0) {
            icon = CLOSE;
        } else if (glyph.indexOf('\u2713') >= 0) {
            icon = CHECK;
        } else if (glyph.indexOf('\u22ee') >= 0) {
            icon = MORE;
        } else if (glyph.indexOf('+') >= 0 || glyph.indexOf('\uff0b') >= 0) {
            icon = PLUS;
        } else {
            icon = REFRESH;
        }
        invalidate();
    }

    public void setIcon(int which) {
        icon = which;
        invalidate();
    }

    /** 转一圈（刷新反馈用）。 */
    public void spinOnce() {
        animate().rotationBy(360f).setDuration(420)
                .setInterpolator(new DecelerateInterpolator(1.4f)).start();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        // 刻意不调 super.onDraw：不画任何文字，只画图标。
        // 背景（表面色）由 View.draw() 的 background 阶段负责，不会丢。
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        float cx = w / 2f;
        float cy = h / 2f;
        float unit = Math.min(w, h);

        int c = getCurrentTextColor();
        paint.setColor(c);
        fill.setColor(c);

        // 线宽：iOS 的 glyph 在 28dp 上是 2dp 左右，按边长比例给
        paint.setStrokeWidth(Math.max(1.6f, unit * 0.072f));

        switch (icon) {
            case SEARCH: {
                float r = unit * 0.235f;
                canvas.drawCircle(cx - unit * 0.035f, cy - unit * 0.035f, r, paint);
                canvas.drawLine(cx + r * 0.68f - unit * 0.035f,
                        cy + r * 0.68f - unit * 0.035f,
                        cx + unit * 0.315f, cy + unit * 0.315f, paint);
                break;
            }
            case BACK: {
                float s = unit * 0.19f;
                path.reset();
                path.moveTo(cx + s * 0.5f, cy - s);
                path.lineTo(cx - s * 0.5f, cy);
                path.lineTo(cx + s * 0.5f, cy + s);
                canvas.drawPath(path, paint);
                break;
            }
            case CHEVRON: {
                float s = unit * 0.15f;
                path.reset();
                path.moveTo(cx - s * 0.45f, cy - s);
                path.lineTo(cx + s * 0.45f, cy);
                path.lineTo(cx - s * 0.45f, cy + s);
                canvas.drawPath(path, paint);
                break;
            }
            case CLOSE: {
                float s = unit * 0.17f;
                canvas.drawLine(cx - s, cy - s, cx + s, cy + s, paint);
                canvas.drawLine(cx + s, cy - s, cx - s, cy + s, paint);
                break;
            }
            case PLUS: {
                float s = unit * 0.19f;
                canvas.drawLine(cx - s, cy, cx + s, cy, paint);
                canvas.drawLine(cx, cy - s, cx, cy + s, paint);
                break;
            }
            case MORE: {
                float r = Math.max(1.7f, unit * 0.05f);
                canvas.drawCircle(cx, cy - unit * 0.21f, r, fill);
                canvas.drawCircle(cx, cy, r, fill);
                canvas.drawCircle(cx, cy + unit * 0.21f, r, fill);
                break;
            }
            case CHECK: {
                path.reset();
                path.moveTo(cx - unit * 0.20f, cy + unit * 0.01f);
                path.lineTo(cx - unit * 0.055f, cy + unit * 0.155f);
                path.lineTo(cx + unit * 0.21f, cy - unit * 0.16f);
                canvas.drawPath(path, paint);
                break;
            }
            case BOLT: {
                path.reset();
                path.moveTo(cx + unit * 0.10f, cy - unit * 0.24f);
                path.lineTo(cx - unit * 0.16f, cy + unit * 0.04f);
                path.lineTo(cx - unit * 0.01f, cy + unit * 0.04f);
                path.lineTo(cx - unit * 0.10f, cy + unit * 0.24f);
                path.lineTo(cx + unit * 0.16f, cy - unit * 0.04f);
                path.lineTo(cx + unit * 0.01f, cy - unit * 0.04f);
                path.close();
                canvas.drawPath(path, fill);
                break;
            }
            case REFRESH:
            default: {
                /*
                 * 顺时针刷新环：开口留在右上，箭头顶在弧的末端。
                 *
                 * 箭头的两条边以前是同一点发散、夹角太窄，叠在线宽上糊成一坨。
                 * 现在按切线摆一个实心三角形：尖端沿切线（角度增大方向）伸出去，
                 * 底边垂直切线、宽度固定 —— 几何上一定顺着弧走，任何尺寸都不变形。
                 */
                float r = unit * 0.235f;
                float startA = -55f;
                float sweepA = 285f;
                oval.set(cx - r, cy - r, cx + r, cy + r);
                canvas.drawArc(oval, startA, sweepA, false, paint);

                double ang = Math.toRadians(startA + sweepA);
                float ex = cx + (float) (r * Math.cos(ang));
                float ey = cy + (float) (r * Math.sin(ang));
                float tx = (float) (-Math.sin(ang));   // 切线（角度增大方向）
                float ty = (float) (Math.cos(ang));
                float nx = -ty;
                float ny = tx;
                float len = unit * 0.19f;
                float half = unit * 0.098f;
                float backX = ex - tx * unit * 0.02f;
                float backY = ey - ty * unit * 0.02f;
                path.reset();
                path.moveTo(ex + tx * len, ey + ty * len);
                path.lineTo(backX + nx * half, backY + ny * half);
                path.lineTo(backX - nx * half, backY - ny * half);
                path.close();
                canvas.drawPath(path, fill);
                break;
            }
        }
    }
}