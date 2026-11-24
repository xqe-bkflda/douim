package com.douyin.im;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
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
 * 现画的圆弧按 View 的宽高算圆心，几何上一定在正中。
 */
public class IconButton extends Button {

    public static final int REFRESH = 0;
    public static final int SEARCH = 1;
    public static final int BACK = 2;
    public static final int CLOSE = 3;
    public static final int PLUS = 4;

    private int icon = REFRESH;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF oval = new RectF();
    private final Path path = new Path();
    private float spin = 0f;

    public IconButton(Context c) {
        super(c);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
    }

    public IconButton(Context c, String glyph) {
        this(c);
        setIcon(glyph);
    }

    public void setIcon(String glyph) {
        if (glyph == null) {
            icon = REFRESH;
        } else if (glyph.indexOf('\u21bb') >= 0 || glyph.indexOf('\u27f3') >= 0) {
            icon = REFRESH;
        } else if (glyph.indexOf('\u2039') >= 0 || glyph.indexOf('<') >= 0) {
            icon = BACK;
        } else if (glyph.indexOf('\u00d7') >= 0 || glyph.indexOf('x') >= 0 || glyph.indexOf('X') >= 0) {
            icon = CLOSE;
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
        animate().rotationBy(360f).setDuration(420).start();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        // 刻意不调 super.onDraw：不画任何文字，只画图标。
        // 背景（玻璃）由 View.draw() 里的 background 阶段负责，不会丢。
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        float cx = w / 2f;
        float cy = h / 2f;
        float unit = Math.min(w, h);
        paint.setColor(getCurrentTextColor());
        paint.setStrokeWidth(Math.max(1.4f, unit * 0.075f));

        switch (icon) {
            case SEARCH: {
                float r = unit * 0.24f;
                canvas.drawCircle(cx - unit * 0.04f, cy - unit * 0.04f, r, paint);
                canvas.drawLine(cx + r * 0.62f - unit * 0.04f, cy + r * 0.62f - unit * 0.04f,
                        cx + unit * 0.30f, cy + unit * 0.30f, paint);
                break;
            }
            case BACK: {
                float s = unit * 0.20f;
                path.reset();
                path.moveTo(cx + s * 0.45f, cy - s);
                path.lineTo(cx - s * 0.45f, cy);
                path.lineTo(cx + s * 0.45f, cy + s);
                canvas.drawPath(path, paint);
                break;
            }
            case CLOSE: {
                float s = unit * 0.18f;
                canvas.drawLine(cx - s, cy - s, cx + s, cy + s, paint);
                canvas.drawLine(cx + s, cy - s, cx - s, cy + s, paint);
                break;
            }
            case PLUS: {
                float s = unit * 0.20f;
                canvas.drawLine(cx - s, cy, cx + s, cy, paint);
                canvas.drawLine(cx, cy - s, cx, cy + s, paint);
                break;
            }
            case REFRESH:
            default: {
                /*
                 * 顺时针刷新环：开口留在右上，箭头顶在弧的末端，是实心三角。
                 *
                 * 前面两版都不对：
                 *   v1  箭头用一组手调的固定坐标（上、右下两个点），方向和弧
                 *       完全脱节，看起来像被上下左右各翻了一次；
                 *   v2  按切线算出两条箭羽，但两条羽边在同一点发散、夹角太窄，
                 *       又叠在 7% 线宽上，糊成一坨，还是不像箭头。
                 *
                 * 现在：箭头是实心三角形，尖端沿切线（顺时针方向）伸出去，
                 * 底边垂直切线、宽度固定 —— 几何上一定顺着弧走，任何尺寸下
                 * 比例都不变。弧本身留 290°，剩下的 70° 给箭头当开口。
                 */
                float r = unit * 0.235f;
                float lw = Math.max(1.4f, unit * 0.078f);
                paint.setStrokeWidth(lw);
                float startA = -45f;
                float sweepA = 290f;
                oval.set(cx - r, cy - r, cx + r, cy + r);
                canvas.drawArc(oval, startA, sweepA, false, paint);

                double a = Math.toRadians(startA + sweepA);
                float ex = cx + (float) (r * Math.cos(a));
                float ey = cy + (float) (r * Math.sin(a));
                float tx = (float) (-Math.sin(a));   // 切线：角度增大方向
                float ty = (float) (Math.cos(a));
                float nx = -ty;                      // 切线法向
                float ny = tx;
                float len = unit * 0.205f;           // 箭头长度
                float half = unit * 0.105f;          // 箭头半宽
                float backX = ex - tx * unit * 0.015f;
                float backY = ey - ty * unit * 0.015f;
                path.reset();
                path.moveTo(ex + tx * len, ey + ty * len);
                path.lineTo(backX + nx * half, backY + ny * half);
                path.lineTo(backX - nx * half, backY - ny * half);
                path.close();
                Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
                fill.setColor(getCurrentTextColor());
                fill.setStyle(Paint.Style.FILL);
                canvas.drawPath(path, fill);
                break;
            }        }
    }
}
