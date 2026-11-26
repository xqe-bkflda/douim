package com.douyin.im;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.View;

/**
 * HUD 绘制工具：切角矩形、发光框、刻度、斜纹带。
 *
 * 参考 GitHub 上的 scifi-ui-kit（boy-offi9-inc/scifi-ui-kit）里
 * SciFiCardPainter 的做法 —— 全部用 Canvas + Path 手画，不引库，
 * minSdk 21 也能跑。这里只抽设置页真正用得到的那几样：
 *
 *   · {@link #cutPath}     切角矩形（对角两刀，不是四角全切）
 *   · {@link #drawFrame}   双层描边 + 外发光 + 四角加粗
 *   · {@link #drawTicks}   边缘刻度线
 *   · {@link #drawHazard}  斜纹警示带（可选，用在强调条上）
 *
 * 为什么不用 BlurMaskFilter 做发光：硬件加速下部分 ROM 直接不显示，
 * 用「粗描边 + 低 alpha」叠一层更稳，视觉上也够。
 */
final class Hud {

    private Hud() { }

    /** 主色：和 App 的青色一致 */
    static final int ACCENT = Palette.PRIMARY;
    /** 成功/在线 */
    static final int OK = Palette.OK;
    /** 警示 */
    static final int WARN = Palette.WARN;
    /** 危险 */
    static final int DANGER = Palette.ERROR;

    static int alpha(int color, float f) {
        int a = (int) (((color >>> 24) & 0xFF) * f);
        if (a < 0) a = 0;
        if (a > 255) a = 255;
        return (color & 0x00FFFFFF) | (a << 24);
    }

    /**
     * 切角矩形路径（左上 + 右下两刀）。
     *
     * 为什么只切对角：四角全切在竖直列表里会排出一串锯齿，
     * 对角切看起来才像「一块屏」而不是「一排便签」。
     */
    static void cutPath(Path p, float l, float t, float r, float b, float cut) {
        p.reset();
        p.moveTo(l + cut, t);
        p.lineTo(r, t);
        p.lineTo(r, b - cut);
        p.lineTo(r - cut, b);
        p.lineTo(l, b);
        p.lineTo(l, t + cut);
        p.close();
    }

    /**
     * 画一个 HUD 框。
     *
     * @param accent 主色
     * @param fill   内部填充透明度（0 = 纯描边）
     * @param glow   发光强度，1 = 标准
     * @param strong true = 强调（开着的分区），false = 弱化（折叠）
     */
    static void drawFrame(Canvas c, Paint fillP, Paint strokeP, Path path,
                          int accent, float stroke, float fill, float glow,
                          boolean strong, boolean corners) {
        // 1) 填充
        if (fill > 0) {
            fillP.setColor(alpha(accent, fill));
            c.drawPath(path, fillP);
        }
        // 2) 外发光：粗 + 淡
        strokeP.setStrokeWidth(stroke * 6f);
        strokeP.setColor(alpha(accent, 0.05f * glow));
        c.drawPath(path, strokeP);
        // 3) 主线
        strokeP.setStrokeWidth(stroke);
        strokeP.setColor(alpha(accent, strong ? 0.65f : 0.28f));
        c.drawPath(path, strokeP);
    }

    /** 左上 + 右下加粗角标，让「这是一块显示屏」的感觉出来。 */
    static void drawCorners(Canvas c, Paint strokeP, float l, float t, float r, float b,
                            float cut, float stroke, int accent, float a) {
        strokeP.setStrokeWidth(stroke * 2.8f);
        strokeP.setColor(alpha(accent, a));
        c.drawLine(l, t + cut, l, t, strokeP);
        c.drawLine(l, t, l + cut, t, strokeP);
        c.drawLine(r, b - cut, r, b, strokeP);
        c.drawLine(r, b, r - cut, b, strokeP);
    }

    /** 一排小刻度线（数据感）。 */
    static void drawTicks(Canvas c, Paint p, float x, float y, int count,
                          float gap, float len, int accent, float a) {
        p.setStrokeWidth(1.2f);
        p.setColor(alpha(accent, a));
        for (int i = 0; i < count; i++) {
            float yy = y - i * gap;
            c.drawLine(x, yy, x + len, yy, p);
        }
    }

    /** 水平小方块串（装饰，比文字点更「仪器」）。 */
    static void drawDots(Canvas c, Paint p, float x, float y, int count,
                         float size, float gap, int accent, float a) {
        p.setColor(alpha(accent, a));
        for (int i = 0; i < count; i++) {
            float xx = x + i * gap;
            c.drawRect(xx, y, xx + size, y + size, p);
        }
    }
}
