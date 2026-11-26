package com.douyin.im;

import android.graphics.Path;
import android.graphics.RectF;

/**
 * 超椭圆（squircle）路径。
 *
 * 为什么不用 {@link Path#addRoundRect}：
 *   圆弧圆角在「弧 → 直边」的接缝处曲率是跳变的，眼睛能看出那里折了一下。
 *   iOS 那套连续圆角在接缝处曲率是零，直边过渡到弧是顺的。
 *   两者放一起，圆弧那张卡片就显得"硬" —— 差一点点，但看得出来。
 *
 * 做法：
 *   ① 每个角按参数方程  x = cx + r·sgn(cosθ)·|cosθ|^(2/n)  …  逐点采样；
 *   ② 整圈的点按顺时针顺序连成折线；
 *   ③ 用「过中点的二次贝塞尔」(moveTo → quadTo(p[i], mid(p[i],p[i+1]))) 抹平，
 *      接缝处一阶连续，看起来就是连续的圆角。
 *
 * n = 3.6 最接近 iOS 的手感。半径顶到短边一半时自动退回 n = 2（真圆），
 * 否则胶囊两端会变成略微方一点的药片，跟系统控件的圆不一样。
 *
 * ⚠️ 这个函数每帧都会被几十个 drawable 调用，所以：
 *   · 所有临时数组都是调用者传进来的（见 {@link Scratch}）
 *   · 不 new 任何对象
 */
public final class Squircle {

    private Squircle() { }

    /** 每个角采样几段。10 段在 3x 屏上也看不出多边形感。 */
    private static final int SEG = 10;

    /** 复用缓冲区，避免每个 drawable 每帧都分配一遍。 */
    public static final class Scratch {
        final float[] xs = new float[4 * (SEG + 1) + 8];
        final float[] ys = new float[4 * (SEG + 1) + 8];
    }

    public static Path round(Path out, RectF r, float radiusPx) {
        return round(out, r, radiusPx, Palette.SQUIRCLE, null);
    }

    public static Path round(Path out, RectF r, float radiusPx, float n) {
        return round(out, r, radiusPx, n, null);
    }

    /**
     * 一圈连续的圆角矩形。
     *
     * @param out      复用的 Path（会被 reset，避免每帧 new）
     * @param r        外接矩形
     * @param radiusPx 圆角半径（px），会被钳在短边一半以内
     * @param n        超椭圆指数，2 = 正圆角，越大越方
     * @param scratch  可空；传自己的一直复用，不传就临时建一个
     */
    public static Path round(Path out, RectF r, float radiusPx, float n, Scratch scratch) {
        if (out == null) out = new Path();
        out.reset();
        if (r == null || r.width() <= 0 || r.height() <= 0) return out;

        /*
         * 半径必须钳在短边一半以内。
         *
         * 超过一半时四段弧会互相穿过、路径自交，填充出来是两片叠在一起的
         * 花瓣 —— 旧版 Glass 那条「左右是圆的、上下被切平」的 bug 就是这个。
         * 钳住之后胶囊和高卡片才能安全共用同一个函数。
         */
        float lim = Math.min(r.width(), r.height()) / 2f;
        float rad = Math.min(radiusPx, lim);
        if (rad <= 0.5f) {
            out.addRect(r, Path.Direction.CW);
            return out;
        }
        // 胶囊：用真正的圆，别用超椭圆
        if (rad >= lim - 0.5f) n = 2f;
        if (n < 2f) n = 2f;

        Scratch sc = scratch == null ? new Scratch() : scratch;
        float[] xs = sc.xs;
        float[] ys = sc.ys;
        int k = 0;

        float l = r.left, t = r.top, rt = r.right, b = r.bottom;
        float e = 2f / n;      // 指数

        /*
         * 顺时针铺点。四个角各是一段 90° 的弧，圆心就是「内缩后的那个角」。
         *
         * 角度区间（数学坐标，y 向下为正）：
         *   右上 270°→360°   右下 0°→90°   左下 90°→180°   左上 180°→270°
         */
        k = arc(xs, ys, k, rt - rad, t + rad, rad, e, 270f, 360f);   // 右上
        k = arc(xs, ys, k, rt - rad, b - rad, rad, e, 0f, 90f);      // 右下
        k = arc(xs, ys, k, l + rad, b - rad, rad, e, 90f, 180f);     // 左下
        k = arc(xs, ys, k, l + rad, t + rad, rad, e, 180f, 270f);    // 左上

        // 去掉首尾重复点（重复点会让贝塞尔退化成一个尖刺）
        int m = dedupe(xs, ys, k);
        if (m < 3) {
            out.addRect(r, Path.Direction.CW);
            return out;
        }

        /* 过中点的二次贝塞尔抹平折线 */
        out.moveTo(xs[0], ys[0]);
        for (int i = 1; i < m - 1; i++) {
            out.quadTo(xs[i], ys[i], (xs[i] + xs[i + 1]) / 2f, (ys[i] + ys[i + 1]) / 2f);
        }
        out.quadTo(xs[m - 1], ys[m - 1], xs[0], ys[0]);
        out.close();
        return out;
    }

    /**
     * 一段 90° 的超椭圆弧，点写进 xs/ys。
     *
     * @param cx cy   这段弧的圆心
     * @param rad     半径
     * @param e       指数 2/n
     * @param a0 a1   起止角度（度，数学坐标 y 向下）
     * @return 写入后的新下标
     */
    private static int arc(float[] xs, float[] ys, int k,
                           float cx, float cy, float rad, float e,
                           float a0, float a1) {
        for (int i = 0; i <= SEG; i++) {
            double deg = a0 + (a1 - a0) * i / SEG;
            double th = Math.toRadians(deg);
            double cs = Math.cos(th);
            double sn = Math.sin(th);
            double px = cs >= 0 ? Math.pow(cs, e) : -Math.pow(-cs, e);
            double py = sn >= 0 ? Math.pow(sn, e) : -Math.pow(-sn, e);
            if (k >= xs.length) break;
            xs[k] = cx + (float) (rad * px);
            ys[k] = cy + (float) (rad * py);
            k++;
        }
        return k;
    }

    private static int dedupe(float[] xs, float[] ys, int n) {
        if (n <= 0) return 0;
        int w = 1;
        for (int i = 1; i < n; i++) {
            float dx = xs[i] - xs[w - 1];
            float dy = ys[i] - ys[w - 1];
            if (dx * dx + dy * dy < 0.0004f) continue;   // 距离 < 0.02px，丢掉
            xs[w] = xs[i];
            ys[w] = ys[i];
            w++;
        }
        // 首尾重合也去掉一个
        if (w > 1) {
            float dx = xs[w - 1] - xs[0];
            float dy = ys[w - 1] - ys[0];
            if (dx * dx + dy * dy < 0.0004f) w--;
        }
        return w;
    }
}