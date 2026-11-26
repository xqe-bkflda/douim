package com.douyin.im;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;

/**
 * 图标绘制库。
 *
 * 所有图标都是 Canvas 现画的线条，不用字体、不用 PNG。
 * 理由和 {@link IconButton} 一样：中文字体里没有这些字形，靠字符会 fallback
 * 到系统字，尺寸和重心都不受控；而 PNG 要为每个密度准备一套，还得考虑
 * 深色/浅色的着色。
 *
 * 统一规格（iOS 的 glyph 语言）：
 *   · 线性描边，线宽 = size × 0.075
 *   · 圆头圆角，视觉重心在几何中心
 *   · 只用一种颜色（当前色），不画双色
 *
 * 用法：{@code Ic.draw(canvas, Ic.CHAT, cx, cy, size, color)}
 */
public final class Ic {

    private Ic() { }

    public static final int STATUS = 0;      // 六边形里的勾
    public static final int ACTIVITY = 1;    // 上下箭头
    public static final int MODE = 2;        // 分叉箭头
    public static final int BOLT = 3;        // 闪电
    public static final int USER = 4;        // 人
    public static final int CHAT = 5;        // 气泡
    public static final int SEND = 6;        // 纸飞机
    public static final int LIST = 7;        // 三行
    public static final int DOC = 8;         // 文档
    public static final int FOLDER = 9;      // 文件夹
    public static final int GEAR = 10;       // 齿轮（简化）
    public static final int GRID = 11;       // 四宫格
    public static final int GLOBE = 12;      // 地球
    public static final int SHIELD = 13;     // 盾
    public static final int UP = 14;
    public static final int DOWN = 15;
    public static final int PHONE = 16;
    public static final int LINK = 17;
    public static final int CLOCK = 18;
    public static final int TRASH = 19;
    public static final int MEMORY = 20;

    private static final Paint P = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final Paint F = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final Path PATH = new Path();
    private static final RectF RF = new RectF();

    public static void draw(Canvas c, int glyph, float cx, float cy, float size, int color) {
        if (c == null || size <= 0) return;
        float s = size;
        float lw = Math.max(1.3f, s * 0.075f);
        P.setStyle(Paint.Style.STROKE);
        P.setStrokeWidth(lw);
        P.setStrokeCap(Paint.Cap.ROUND);
        P.setStrokeJoin(Paint.Join.ROUND);
        P.setColor(color);
        F.setStyle(Paint.Style.FILL);
        F.setColor(color);

        float h = s / 2f;
        switch (glyph) {
            case STATUS: {
                /*
                 * 第 12 条：照 FlClash 仪表盘「Status」旁边那个图标重画。
                 *
                 * 从 phone_dark.png 放大看过：它**不是**一个勾 —— 是一个
                 * 圆角方框，框里一条心电折线（低-高-低-中）。勾表示"完成"，
                 * 心电表示"活着"，这里要表达的是后者：引擎在跑、有脉搏。
                 *
                 * 方框 1.6dp 描边、圆角 26%、折线走 5 个点，线宽同框。
                 */
                float half = h * 0.80f;
                float r = half * 0.26f;
                android.graphics.RectF box = new android.graphics.RectF(
                        cx - half, cy - half, cx + half, cy + half);
                c.drawRoundRect(box, r, r, P);
                PATH.reset();
                PATH.moveTo(cx - half * 0.62f, cy);
                PATH.lineTo(cx - half * 0.26f, cy);
                PATH.lineTo(cx - half * 0.06f, cy - half * 0.46f);
                PATH.lineTo(cx + half * 0.20f, cy + half * 0.46f);
                PATH.lineTo(cx + half * 0.40f, cy);
                PATH.lineTo(cx + half * 0.62f, cy);
                c.drawPath(PATH, P);
                break;
            }
            case ACTIVITY: {
                c.drawLine(cx, cy - h * 0.72f, cx, cy + h * 0.72f, P);
                PATH.reset();
                PATH.moveTo(cx, cy - h * 0.72f);
                PATH.lineTo(cx - h * 0.32f, cy - h * 0.40f);
                PATH.moveTo(cx, cy - h * 0.72f);
                PATH.lineTo(cx + h * 0.32f, cy - h * 0.40f);
                c.drawPath(PATH, P);
                PATH.reset();
                PATH.moveTo(cx, cy + h * 0.72f);
                PATH.lineTo(cx - h * 0.32f, cy + h * 0.40f);
                PATH.moveTo(cx, cy + h * 0.72f);
                PATH.lineTo(cx + h * 0.32f, cy + h * 0.40f);
                c.drawPath(PATH, P);
                break;
            }
            case MODE: {
                PATH.reset();
                PATH.moveTo(cx - h * 0.70f, cy + h * 0.62f);
                PATH.lineTo(cx - h * 0.15f, cy);
                PATH.lineTo(cx - h * 0.70f, cy - h * 0.62f);
                c.drawPath(PATH, P);
                c.drawLine(cx - h * 0.05f, cy, cx + h * 0.55f, cy, P);
                PATH.reset();
                PATH.moveTo(cx + h * 0.72f, cy);
                PATH.lineTo(cx + h * 0.36f, cy - h * 0.30f);
                PATH.moveTo(cx + h * 0.72f, cy);
                PATH.lineTo(cx + h * 0.36f, cy + h * 0.30f);
                c.drawPath(PATH, P);
                break;
            }
            case BOLT: {
                PATH.reset();
                PATH.moveTo(cx + h * 0.22f, cy - h * 0.78f);
                PATH.lineTo(cx - h * 0.42f, cy + h * 0.10f);
                PATH.lineTo(cx - h * 0.02f, cy + h * 0.10f);
                PATH.lineTo(cx - h * 0.22f, cy + h * 0.78f);
                PATH.lineTo(cx + h * 0.42f, cy - h * 0.10f);
                PATH.lineTo(cx + h * 0.02f, cy - h * 0.10f);
                PATH.close();
                c.drawPath(PATH, F);
                break;
            }
            case USER: {
                c.drawCircle(cx, cy - h * 0.34f, h * 0.34f, P);
                RF.set(cx - h * 0.64f, cy + h * 0.10f, cx + h * 0.64f, cy + h * 1.10f);
                c.drawArc(RF, 200f, 140f, false, P);
                break;
            }
            case CHAT: {
                RF.set(cx - h * 0.78f, cy - h * 0.68f, cx + h * 0.78f, cy + h * 0.44f);
                c.drawRoundRect(RF, h * 0.34f, h * 0.34f, P);
                PATH.reset();
                PATH.moveTo(cx - h * 0.30f, cy + h * 0.44f);
                PATH.lineTo(cx - h * 0.30f, cy + h * 0.80f);
                PATH.lineTo(cx + h * 0.10f, cy + h * 0.44f);
                c.drawPath(PATH, P);
                break;
            }
            case SEND: {
                PATH.reset();
                PATH.moveTo(cx + h * 0.78f, cy - h * 0.62f);
                PATH.lineTo(cx - h * 0.72f, cy - h * 0.06f);
                PATH.lineTo(cx - h * 0.10f, cy + h * 0.12f);
                PATH.lineTo(cx + h * 0.16f, cy + h * 0.72f);
                PATH.close();
                c.drawPath(PATH, P);
                c.drawLine(cx - h * 0.10f, cy + h * 0.12f, cx + h * 0.42f, cy - h * 0.32f, P);
                break;
            }
            case LIST: {
                for (int i = -1; i <= 1; i++) {
                    c.drawCircle(cx - h * 0.62f, cy + i * h * 0.50f, lw * 0.9f, F);
                    c.drawLine(cx - h * 0.32f, cy + i * h * 0.50f,
                            cx + h * 0.70f, cy + i * h * 0.50f, P);
                }
                break;
            }
            case DOC: {
                RF.set(cx - h * 0.56f, cy - h * 0.74f, cx + h * 0.56f, cy + h * 0.74f);
                c.drawRoundRect(RF, h * 0.12f, h * 0.12f, P);
                for (int i = -1; i <= 1; i++) {
                    c.drawLine(cx - h * 0.28f, cy + i * h * 0.32f,
                            cx + h * 0.28f, cy + i * h * 0.32f, P);
                }
                break;
            }
            case FOLDER: {
                PATH.reset();
                PATH.moveTo(cx - h * 0.76f, cy + h * 0.56f);
                PATH.lineTo(cx - h * 0.76f, cy - h * 0.44f);
                PATH.lineTo(cx - h * 0.18f, cy - h * 0.44f);
                PATH.lineTo(cx + h * 0.02f, cy - h * 0.18f);
                PATH.lineTo(cx + h * 0.76f, cy - h * 0.18f);
                PATH.lineTo(cx + h * 0.76f, cy + h * 0.56f);
                PATH.close();
                c.drawPath(PATH, P);
                break;
            }
            case GEAR: {
                c.drawCircle(cx, cy, h * 0.30f, P);
                for (int i = 0; i < 8; i++) {
                    double a = Math.PI / 4 * i;
                    float sx = cx + (float) Math.cos(a) * h * 0.52f;
                    float sy = cy + (float) Math.sin(a) * h * 0.52f;
                    float ex = cx + (float) Math.cos(a) * h * 0.82f;
                    float ey = cy + (float) Math.sin(a) * h * 0.82f;
                    c.drawLine(sx, sy, ex, ey, P);
                }
                break;
            }
            case GRID: {
                float g = h * 0.16f, r = h * 0.34f;
                RF.set(cx - g - r * 2, cy - g - r * 2, cx - g, cy - g);
                c.drawRoundRect(RF, h * 0.12f, h * 0.12f, P);
                RF.set(cx + g, cy - g - r * 2, cx + g + r * 2, cy - g);
                c.drawRoundRect(RF, h * 0.12f, h * 0.12f, P);
                RF.set(cx - g - r * 2, cy + g, cx - g, cy + g + r * 2);
                c.drawRoundRect(RF, h * 0.12f, h * 0.12f, P);
                RF.set(cx + g, cy + g, cx + g + r * 2, cy + g + r * 2);
                c.drawRoundRect(RF, h * 0.12f, h * 0.12f, P);
                break;
            }
            case GLOBE: {
                c.drawCircle(cx, cy, h * 0.76f, P);
                c.drawOval(new RectF(cx - h * 0.34f, cy - h * 0.76f,
                        cx + h * 0.34f, cy + h * 0.76f), P);
                c.drawLine(cx - h * 0.74f, cy, cx + h * 0.74f, cy, P);
                break;
            }
            case SHIELD: {
                PATH.reset();
                PATH.moveTo(cx, cy - h * 0.76f);
                PATH.lineTo(cx + h * 0.62f, cy - h * 0.46f);
                PATH.lineTo(cx + h * 0.62f, cy + h * 0.16f);
                PATH.quadTo(cx + h * 0.62f, cy + h * 0.66f, cx, cy + h * 0.80f);
                PATH.quadTo(cx - h * 0.62f, cy + h * 0.66f, cx - h * 0.62f, cy + h * 0.16f);
                PATH.lineTo(cx - h * 0.62f, cy - h * 0.46f);
                PATH.close();
                c.drawPath(PATH, P);
                break;
            }
            case UP: {
                c.drawLine(cx, cy + h * 0.70f, cx, cy - h * 0.62f, P);
                PATH.reset();
                PATH.moveTo(cx - h * 0.36f, cy - h * 0.24f);
                PATH.lineTo(cx, cy - h * 0.66f);
                PATH.lineTo(cx + h * 0.36f, cy - h * 0.24f);
                c.drawPath(PATH, P);
                break;
            }
            case DOWN: {
                c.drawLine(cx, cy - h * 0.70f, cx, cy + h * 0.62f, P);
                PATH.reset();
                PATH.moveTo(cx - h * 0.36f, cy + h * 0.24f);
                PATH.lineTo(cx, cy + h * 0.66f);
                PATH.lineTo(cx + h * 0.36f, cy + h * 0.24f);
                c.drawPath(PATH, P);
                break;
            }
            case PHONE: {
                RF.set(cx - h * 0.48f, cy - h * 0.78f, cx + h * 0.48f, cy + h * 0.78f);
                c.drawRoundRect(RF, h * 0.18f, h * 0.18f, P);
                c.drawLine(cx - h * 0.16f, cy + h * 0.50f,
                        cx + h * 0.16f, cy + h * 0.50f, P);
                break;
            }
            case LINK: {
                c.drawCircle(cx - h * 0.40f, cy, h * 0.34f, P);
                c.drawCircle(cx + h * 0.40f, cy, h * 0.34f, P);
                c.drawLine(cx - h * 0.08f, cy, cx + h * 0.08f, cy, P);
                break;
            }
            case CLOCK: {
                c.drawCircle(cx, cy, h * 0.76f, P);
                c.drawLine(cx, cy - h * 0.42f, cx, cy, P);
                c.drawLine(cx, cy, cx + h * 0.34f, cy + h * 0.20f, P);
                break;
            }
            case TRASH: {
                c.drawLine(cx - h * 0.62f, cy - h * 0.48f,
                        cx + h * 0.62f, cy - h * 0.48f, P);
                PATH.reset();
                PATH.moveTo(cx - h * 0.46f, cy - h * 0.48f);
                PATH.lineTo(cx - h * 0.36f, cy + h * 0.74f);
                PATH.lineTo(cx + h * 0.36f, cy + h * 0.74f);
                PATH.lineTo(cx + h * 0.46f, cy - h * 0.48f);
                c.drawPath(PATH, P);
                c.drawLine(cx - h * 0.20f, cy - h * 0.48f,
                        cx - h * 0.20f, cy - h * 0.76f, P);
                c.drawLine(cx + h * 0.20f, cy - h * 0.48f,
                        cx + h * 0.20f, cy - h * 0.76f, P);
                c.drawLine(cx - h * 0.20f, cy - h * 0.76f,
                        cx + h * 0.20f, cy - h * 0.76f, P);
                break;
            }
            case MEMORY: {
                // 内存条：一根芯片 + 两侧引脚
                RF.set(cx - h * 0.46f, cy - h * 0.46f, cx + h * 0.46f, cy + h * 0.46f);
                c.drawRoundRect(RF, h * 0.14f, h * 0.14f, P);
                c.drawLine(cx - h * 0.22f, cy - h * 0.18f, cx + h * 0.22f, cy - h * 0.18f, P);
                c.drawLine(cx - h * 0.22f, cy + h * 0.10f, cx + h * 0.22f, cy + h * 0.10f, P);
                for (int i = -1; i <= 1; i++) {
                    float px = cx + i * h * 0.30f;
                    c.drawLine(px, cy - h * 0.46f, px, cy - h * 0.70f, P);
                    c.drawLine(px, cy + h * 0.46f, px, cy + h * 0.70f, P);
                }
                break;
            }
            default:
                c.drawCircle(cx, cy, h * 0.7f, P);
                break;
        }
    }
}