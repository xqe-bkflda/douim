package com.douyin.im;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Shader;
import android.view.View;

/**
 * 迷你折线图（仪表盘那两根「收到 / 发出」曲线）。
 *
 * 参数照 FlClash 的 prism_ui/line_chart.dart 逐项对过来：
 *
 *   · 线宽 2dp，圆头圆角连接
 *   · 下面填一层同色 alpha 0.14 的渐变（从线到透明）
 *   · 曲线用 Catmull-Rom 转三次贝塞尔 —— 折线在峰值处是尖的，看着像报表；
 *     Catmull-Rom 生成的斜率再过 clamp，峰值圆而不鼓
 *   · 斜率钳制：曲线不许低于基线。不钳的话数据一抖曲线会钻到 x 轴下面
 *   · 采样点先做一次高斯模糊（σ=1.5，半径 4），把「每小时几条」这种
 *     离散计数的锯齿抹平一点，否则是一根根竖刺
 *   · 数据全 0 就不画 —— 「今天还没有消息」应该留白，不是一条贴底的直线
 *
 * 容量 24 格（一天 24 小时），从左到右，最新的在右边。
 */
public final class Spark extends View {

    private static final float STROKE_DP = 2f;
    private static final float FILL_ALPHA = 0.14f;
    private static final int BLUR_R = 4;
    private static final float BLUR_SIGMA = 1.5f;
    private static final float[] KERNEL = new float[BLUR_R + 1];

    static {
        for (int d = 0; d <= BLUR_R; d++) {
            KERNEL[d] = (float) Math.exp(-(d * d) / (2.0 * BLUR_SIGMA * BLUR_SIGMA));
        }
    }

    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path curve = new Path();
    private final Path area = new Path();

    private float[] smooth = new float[0];
    private int color = Palette.PRIMARY;
    private boolean showDot = true;

    public Spark(Context c) {
        super(c);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeCap(Paint.Cap.ROUND);
        stroke.setStrokeJoin(Paint.Join.ROUND);
        fill.setStyle(Paint.Style.FILL);
        dot.setStyle(Paint.Style.FILL);
        setLayerType(LAYER_TYPE_HARDWARE, null);
    }

    public void setColor(int c) {
        color = c;
        invalidate();
    }

    public void setShowDot(boolean v) {
        showDot = v;
        invalidate();
    }

    public void setInts(int[] v) {
        if (v == null || v.length == 0) {
            smooth = new float[0];
            invalidate();
            return;
        }
        float[] f = new float[v.length];
        for (int i = 0; i < v.length; i++) f[i] = v[i];
        setValues(f);
    }

    public void setValues(float[] v) {
        smooth = blur(v == null ? new float[0] : v);
        invalidate();
    }

    /** 一个窗口的高斯模糊，边界按权重归一化。 */
    private static float[] blur(float[] src) {
        int n = src.length;
        if (n == 0) return src;
        float[] out = new float[n];
        for (int i = 0; i < n; i++) {
            float sum = 0f, weight = 0f;
            int from = Math.max(i - BLUR_R, 0);
            int to = Math.min(i + BLUR_R, n - 1);
            for (int j = from; j <= to; j++) {
                float w = KERNEL[Math.abs(j - i)];
                sum += w * src[j];
                weight += w;
            }
            out[i] = weight <= 0f ? 0f : sum / weight;
        }
        return out;
    }

    /** Catmull-Rom 斜率，钳到「控制点不低于基线」。 */
    private static float[] slopes(float[] y) {
        int last = y.length - 1;
        float[] s = new float[y.length];
        for (int i = 0; i <= last; i++) {
            if (i == 0 || i == last) {
                s[i] = 0f;
            } else {
                float v = (y[i + 1] - y[i - 1]) / 2f;
                s[i] = Math.max(-3f * y[i], Math.min(3f * y[i], v));
            }
        }
        return s;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;
        int n = smooth.length;
        if (n < 2) return;

        float max = 0f;
        for (float v : smooth) if (v > max) max = v;
        if (max <= 0f) return;      // 全 0 留白

        float d = getResources().getDisplayMetrics().density;
        float padTop = STROKE_DP * d;
        float padBot = STROKE_DP * d * 2f;
        float usable = h - padTop - padBot;
        if (usable <= 0) return;

        float stepX = (float) w / (n - 1);

        float[] y = new float[n];
        for (int i = 0; i < n; i++) y[i] = usable * (smooth[i] / max);
        float[] sl = slopes(y);

        curve.reset();
        float x = 0f;
        float yy = h - padBot - y[0];
        curve.moveTo(x, yy);
        for (int i = 1; i < n; i++) {
            float nx = x + stepX;
            float ny = h - padBot - y[i];
            curve.cubicTo(
                    x + stepX / 3f, yy - sl[i - 1] / 3f,
                    nx - stepX / 3f, ny + sl[i] / 3f,
                    nx, ny);
            x = nx;
            yy = ny;
        }

        area.set(curve);
        area.lineTo(w, h);
        area.lineTo(0, h);
        area.close();
        int top = (color & 0x00FFFFFF) | (((int) (FILL_ALPHA * 255)) << 24);
        fill.setShader(new LinearGradient(0, 0, 0, h, top, color & 0x00FFFFFF,
                Shader.TileMode.CLAMP));
        canvas.drawPath(area, fill);

        stroke.setColor(color);
        stroke.setStrokeWidth(STROKE_DP * d);
        canvas.drawPath(curve, stroke);

        if (showDot) {
            dot.setColor(color);
            canvas.drawCircle(w - 2f * d, yy, 2.2f * d, dot);
        }
    }
}
