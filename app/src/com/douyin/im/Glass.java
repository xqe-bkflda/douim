package com.douyin.im;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.view.View;

/**
 * 表面绘制（3.2.0 重写）。
 *
 * ⚠️ 这个类以前叫 Glass —— 是个「液态玻璃」引擎：从极光底板取样、放大、
 * 加折射环、描棱边高光、画投影。名字和对外 API 都保留着，因为全项目
 * 有四十多处 {@code Glass.drawable(...)} 调用点，改签名等于全部返工。
 * 但内部已经整套换掉了。
 *
 * 现在只做一件事：**按 {@link #kind} 填一块分层颜色，圆角用超椭圆**。
 *
 *   · 不再取样背景 —— 背景本来就是纯色，取样等于填同一个色，白算一遍
 *   · 不再画投影 —— 深色页上投影看不见，浅色页上它会把卡片弄脏
 *   · 不再描边 —— 层次靠亮一档，靠描边是「框」不是「层」
 *   · 不再画高光/棱边 —— 那是塑料和玻璃的语言，不是系统控件的语言
 *
 * 保留的唯一装饰：表面顶部一条极淡的亮线（{@link #hairTop}）。
 * 深色主题里这是唯一能把「浮起来」讲清楚的东西，比投影可靠。
 */
public final class Glass {

    // ---------------------------------------------------------------- 种类

    public static final int CARD = 0;
    public static final int CARD_INNER = 1;
    public static final int FIELD = 2;
    public static final int PILL_GHOST = 3;
    public static final int PILL_PRIMARY = 4;
    public static final int NAV = 5;
    public static final int PANEL = 6;
    public static final int BUBBLE_OTHER = 7;
    public static final int BUBBLE_ME = 8;
    public static final int CHIP = 9;
    public static final int HERO = 10;
    public static final int TIP = 11;
    public static final int LOG_BOX = 12;
    public static final int NAV_TAB = 13;
    public static final int CHIP_OK = 14;
    public static final int BUBBLE_RECALLED = 15;

    private Glass() { }

    // ---------------------------------------------------------------- 兼容层

    /** 旧 API：绑定玻璃取样底板。实心分层不需要底板，留着空实现。 */
    public static void bindBackdrop(View root) {
        // no-op
    }

    /** 旧 API：拿一张底板位图。给纯色兜底。 */
    public static Bitmap backdrop() {
        Bitmap b = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888);
        b.eraseColor(Palette.PAGE);
        return b;
    }

    public static void apply(View v, int kind) {
        apply(v, kind, true);
    }

    /** sample 参数保留只为兼容，实心分层不需要取样。 */
    public static void apply(View v, int kind, boolean sample) {
        v.setBackground(drawable(v.getContext(), kind, sample, v));
    }

    public static Drawable drawable(Context c, int kind) {
        return new SurfaceDrawable(c, kind);
    }

    public static Drawable drawable(Context c, int kind, boolean sample, View host) {
        return new SurfaceDrawable(c, kind);
    }

    // ---------------------------------------------------------------- 颜色表

    /** 这块表面填什么色。层次就是在这里决定的。 */
    static int fillOf(int kind) {
        switch (kind) {
            case CARD: return Palette.CARD;
            case CARD_INNER:
            case FIELD:
            case PILL_GHOST:
            case CHIP:
            case BUBBLE_OTHER:
            case TIP: return Palette.BUBBLE_OTHER;
            /*
             * 第 8 条：撤回要**看得见**。
             *
             * 以前 BUBBLE_RECALLED 和 BUBBLE_OTHER 取同一个填色，
             * 只差描边亮度 0x24→0x3A —— 在深色页上那点差别根本看不出来，
             * 于是用户看到的是"撤回之后什么都没变"。现在填色直接换成
             * 深绿容器，配上 0.55 透明度的绿描边，一眼就知道这条撤了。
             */
            case BUBBLE_RECALLED: return Palette.OK_SOFT;
            case PILL_PRIMARY: return Palette.PRIMARY;
            case NAV: return Palette.CARD;
            case NAV_TAB: return Palette.INSET;
            case PANEL: return Palette.FLOATING;
            case BUBBLE_ME: return Palette.BUBBLE_ME;
            case CHIP_OK: return Palette.OK_SOFT;
            case HERO: return Palette.CARD;
            /*
             * 第 2 条：日志框以前填的是 Palette.PAGE —— 跟页面底色一模一样，
             * 于是整块日志看起来"没有背景"，字直接飘在黑底上。
             * 用比页面亮一档的 INSET，它才是一块明确的"终端窗口"。
             */
            case LOG_BOX: return Palette.INSET;
            default: return Palette.CARD;
        }
    }

    /** 圆角（dp）；R_FULL 表示按高度取一半（胶囊）。 */
    static float radiusDp(int kind) {
        switch (kind) {
            case CARD:
            case HERO: return Palette.R_CARD;
            case PANEL: return Palette.R_XXL;
            case CARD_INNER:
            case FIELD:
            case LOG_BOX: return Palette.R_MD;
            case TIP: return Palette.R_LG;
            case BUBBLE_ME:
            case BUBBLE_OTHER:
            case BUBBLE_RECALLED: return Palette.R_LG;
            case PILL_GHOST:
            case PILL_PRIMARY:
            case CHIP:
            case CHIP_OK:
            case NAV_TAB:
            case NAV: return Palette.R_FULL;
            default: return Palette.R_LG;
        }
    }

    /**
     * 整体描边（不是顶线）。
     *
     * 为什么气泡和 chip 需要：它们和底下的表面只差一档亮度，在深色里
     * 边界会糊掉 —— 用户第 16 条说的「消息详情页没有边框」就是这个。
     * 气泡贴在一块的列表里，光靠填色分不出「哪一条到这里完了」。
     *
     * 卡片不需要：卡片的面积大、离背景远，亮一档已经够。
     */
    static int strokeOf(int kind) {
        switch (kind) {
            case BUBBLE_ME: return 0x30FFFFFF;
            case BUBBLE_OTHER: return 0x24FFFFFF;
            case BUBBLE_RECALLED: return 0x8C3DDC84;   // 撤回：一圈绿描边
            case CHIP:
            case CHIP_OK: return 0x1CFFFFFF;
            case NAV_TAB: return 0x18FFFFFF;
            default: return 0;
        }
    }

    /**
     * 顶部亮线。深色主题里唯一可靠的「浮起」信号。
     *
     * 只给大面积表面：卡片、导航条、面板、气泡。
     * chip / field / inset 这些小面积不加 —— 小面积上多一条线就是噪点。
     */
    static int hairTop(int kind) {
        switch (kind) {
            case CARD:
            case HERO: return 0x12FFFFFF;
            case NAV: return 0x16FFFFFF;
            case PANEL: return 0x14FFFFFF;
            case BUBBLE_OTHER: return 0x10FFFFFF;
            case BUBBLE_ME: return 0x1CFFFFFF;
            case TIP: return 0x0EFFFFFF;
            default: return 0;
        }
    }

    // ---------------------------------------------------------------- 画布

    /**
     * 一块实心超椭圆表面。
     *
     * 没有 shader、没有 bitmap、没有 shadow —— draw() 就是
     * 「算一次 Path → 填一次色 → 可能描一条顶线」。
     * 旧版每帧要算 BitmapShader 矩阵 + 4 条 Path + 3 种 Paint 的层叠，
     * ListView 一屏十几个气泡就是几千次 Path 运算。
     */
    static final class SurfaceDrawable extends Drawable {

        private final int kind;
        private final float density;

        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint hair = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint edge = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path edgePath = new Path();
        private final RectF ef = new RectF();
        private final Path path = new Path();
        private final Path hairPath = new Path();
        private final RectF rf = new RectF();
        private final RectF hf = new RectF();
        private final Squircle.Scratch sc = new Squircle.Scratch();
        private final Squircle.Scratch shc = new Squircle.Scratch();

        SurfaceDrawable(Context c, int kind) {
            this.kind = kind;
            this.density = c == null ? 3f : c.getResources().getDisplayMetrics().density;
            fill.setStyle(Paint.Style.FILL);
            hair.setStyle(Paint.Style.STROKE);
            edge.setStyle(Paint.Style.STROKE);
        }

        private float dp(float v) {
            return v * density;
        }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            if (b.width() <= 0 || b.height() <= 0) return;

            rf.set(b.left, b.top, b.right, b.bottom);
            float r = radiusDp(kind);
            float lim = Math.min(b.width(), b.height()) / 2f;
            float n = Palette.SQUIRCLE;
            if (r == Palette.R_FULL) {
                r = lim;                          // 胶囊
                n = 2f;
            } else {
                r = dp(r);
                if (r >= lim - 0.5f) {            // 卡片被压到很矮时退化成胶囊
                    r = lim;
                    n = 2f;
                }
            }
            Squircle.round(path, rf, r, n, sc);

            fill.setColor(fillOf(kind));
            canvas.drawPath(path, fill);

            // 整体描边：气泡 / chip 这类小面靠它把边界说清楚
            int stroke = strokeOf(kind);
            if (stroke != 0) {
                ef.set(b.left + dp(0.5f), b.top + dp(0.5f),
                        b.right - dp(0.5f), b.bottom - dp(0.5f));
                Squircle.round(edgePath, ef, Math.max(1f, r - dp(0.5f)), n, shc);
                edge.setColor(stroke);
                edge.setStrokeWidth(dp(1f));
                canvas.drawPath(edgePath, edge);
            }

            int top = hairTop(kind);
            if (top != 0) {
                /*
                 * 顶线只画上半圈。
                 *
                 * 一整圈亮线就是「描边」，会把卡片变成框；只留上半圈，
                 * 光是从上面来的、卡片是浮起来的 —— iOS 是这么干的。
                 */
                hf.set(b.left + dp(0.5f), b.top + dp(0.5f),
                        b.right - dp(0.5f), b.bottom);
                Squircle.round(hairPath, hf, r, n, shc);
                hair.setColor(top);
                hair.setStrokeWidth(dp(1f));
                canvas.save();
                canvas.clipRect(b.left, b.top, b.right, b.top + b.height() * 0.55f);
                canvas.drawPath(hairPath, hair);
                canvas.restore();
            }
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

    // ---------------------------------------------------------------- 对话框

    /** 弹窗统一：透明底 + 背景压暗。不上 blur —— 深色页上看不出来，白吃一次合成。 */
    public static void styleDialog(android.app.Dialog d) {
        if (d == null || d.getWindow() == null) return;
        d.getWindow().setBackgroundDrawable(
                new android.graphics.drawable.ColorDrawable(0x00000000));
        d.getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        android.view.WindowManager.LayoutParams lp = d.getWindow().getAttributes();
        lp.dimAmount = 0.62f;
        d.getWindow().setAttributes(lp);
    }

    static float dp(Context c, float v) {
        return v * c.getResources().getDisplayMetrics().density;
    }

    /** 造一块面板（弹窗内容用）。 */
    public static android.widget.LinearLayout panel(Context c) {
        android.widget.LinearLayout box = new android.widget.LinearLayout(c);
        box.setOrientation(android.widget.LinearLayout.VERTICAL);
        box.setBackground(drawable(c, PANEL));
        int p = (int) dp(c, 20);
        box.setPadding(p, p, p, (int) dp(c, 16));
        return box;
    }

    /** 给已经存在的容器套一层表面（保留它自己的 padding）。 */
    public static void wrap(View v) {
        v.setBackground(drawable(v.getContext(), PANEL));
    }

    // ---------------------------------------------------------------- 弹窗

    public static Sheet sheet(Context c, String title) {
        return new Sheet(c, title);
    }

    /**
     * 居中弹窗。
     *
     * 结构与旧版一致（内容可滚、按钮钉底、高度自适应），
     * 底板从玻璃换成 {@link Palette#FLOATING} 实心面板。
     */
    public static final class Sheet {
        private final android.app.Dialog dialog;
        private final Context ctx;
        private final android.widget.LinearLayout panel;
        private final android.widget.LinearLayout actions;
        private final android.widget.LinearLayout outer;
        private final MaxScroll vscroll;
        private boolean shown;

        Sheet(Context c, String title) {
            ctx = c;
            dialog = new android.app.Dialog(c,
                    android.R.style.Theme_DeviceDefault_Dialog_NoActionBar);
            dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);

            outer = new android.widget.LinearLayout(c);
            outer.setOrientation(android.widget.LinearLayout.VERTICAL);
            outer.setGravity(android.view.Gravity.CENTER_HORIZONTAL);
            int op = (int) dp(c, 8);
            outer.setPadding(op, op, op, op);

            panel = new android.widget.LinearLayout(c);
            panel.setOrientation(android.widget.LinearLayout.VERTICAL);
            panel.setBackground(drawable(c, PANEL));
            panel.setPadding((int) dp(c, 20), (int) dp(c, 20),
                    (int) dp(c, 20), (int) dp(c, 18));

            vscroll = new MaxScroll(c);
            vscroll.setFillViewport(false);
            vscroll.setVerticalScrollBarEnabled(true);
            vscroll.setScrollBarStyle(View.SCROLLBARS_INSIDE_OVERLAY);
            vscroll.setClipToPadding(false);
            outer.addView(vscroll, new android.widget.LinearLayout.LayoutParams(
                    android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT));
            vscroll.addView(panel, new android.widget.FrameLayout.LayoutParams(
                    android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                    android.widget.FrameLayout.LayoutParams.WRAP_CONTENT));
            dialog.setContentView(outer);
            styleDialog(dialog);

            if (title != null && !title.isEmpty()) {
                android.widget.TextView t = Ui.tv(c);
                t.setText(title);
                t.setTextSize(Palette.T_TITLE3 - 2);
                Ui.bold(t);
                t.setTextColor(Palette.INK);
                panel.addView(t, new android.widget.LinearLayout.LayoutParams(
                        android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                        android.widget.LinearLayout.LayoutParams.WRAP_CONTENT));
            }

            actions = new android.widget.LinearLayout(c);
            actions.setOrientation(android.widget.LinearLayout.HORIZONTAL);
            actions.setGravity(android.view.Gravity.CENTER_VERTICAL);
            actions.setPadding((int) dp(c, 20), (int) dp(c, 12),
                    (int) dp(c, 20), (int) dp(c, 6));
        }

        public Sheet message(String s) {
            android.widget.TextView v = Ui.tv(ctx);
            v.setText(s);
            v.setTextSize(Palette.T_BODY - 2);
            v.setTextColor(Palette.INK_DIM);
            v.setLineSpacing((int) dp(ctx, 3), 1f);
            v.setPadding(0, (int) dp(ctx, 12), 0, 0);
            panel.addView(v, new android.widget.LinearLayout.LayoutParams(
                    android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT));
            return this;
        }

        public Sheet view(View v) {
            if (v.getParent() instanceof android.view.ViewGroup) {
                ((android.view.ViewGroup) v.getParent()).removeView(v);
            }
            // 尊重调用方已经钉好的高度（「完整 JSON」那种会先设一个上限）
            int hgt = android.widget.LinearLayout.LayoutParams.WRAP_CONTENT;
            android.view.ViewGroup.LayoutParams cur = v.getLayoutParams();
            if (cur != null && cur.height > 0) hgt = cur.height;
            android.widget.LinearLayout.LayoutParams p =
                    new android.widget.LinearLayout.LayoutParams(
                            android.widget.LinearLayout.LayoutParams.MATCH_PARENT, hgt);
            p.topMargin = (int) dp(ctx, 12);
            panel.addView(v, p);
            return this;
        }

        public Sheet items(final String[] list,
                           final android.content.DialogInterface.OnClickListener l) {
            android.widget.LinearLayout col = new android.widget.LinearLayout(ctx);
            col.setOrientation(android.widget.LinearLayout.VERTICAL);
            col.setPadding(0, (int) dp(ctx, 8), 0, 0);
            for (int i = 0; i < list.length; i++) {
                final int pos = i;
                android.widget.TextView row = Ui.tv(ctx);
                row.setText(list[i]);
                row.setTextSize(Palette.T_BODY);
                row.setTextColor(Palette.INK);
                row.setPadding((int) dp(ctx, 4), (int) dp(ctx, 13),
                        (int) dp(ctx, 4), (int) dp(ctx, 13));
                row.setOnClickListener(new View.OnClickListener() {
                    public void onClick(View v) {
                        dismiss();
                        if (l != null) l.onClick(dialog, pos);
                    }
                });
                Press.bindInk(row, Palette.INK);
                col.addView(row, new android.widget.LinearLayout.LayoutParams(
                        android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                        android.widget.LinearLayout.LayoutParams.WRAP_CONTENT));
                if (i < list.length - 1) {
                    View dv = new View(ctx);
                    dv.setBackgroundColor(Palette.HAIRLINE);
                    android.widget.LinearLayout.LayoutParams dlp =
                            new android.widget.LinearLayout.LayoutParams(
                                    android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                                    Math.max(1, (int) dp(ctx, 0.5f)));
                    dlp.leftMargin = (int) dp(ctx, 4);
                    col.addView(dv, dlp);
                }
            }
            panel.addView(col, new android.widget.LinearLayout.LayoutParams(
                    android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT));
            return this;
        }

        public Sheet positive(String text, final View.OnClickListener l) {
            return button(text, true, l);
        }

        public Sheet negative(String text, final View.OnClickListener l) {
            return button(text, false, l);
        }

        private Sheet button(String text, boolean primary, final View.OnClickListener l) {
            android.widget.Button b = Ui.btn(ctx);
            b.setText(text);
            b.setAllCaps(false);
            b.setTextSize(Palette.T_FOOT + 1);
            Ui.bold(b);
            b.setTextColor(primary ? Palette.ON_PRIMARY : Palette.INK);
            b.setBackground(drawable(ctx, primary ? PILL_PRIMARY : PILL_GHOST));
            b.setStateListAnimator(null);
            b.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    dismiss();
                    if (l != null) l.onClick(v);
                }
            });
            if (actions.getChildCount() > 0) actions.addView(Ui.space(ctx, 8));
            actions.addView(b, new android.widget.LinearLayout.LayoutParams(
                    0, (int) dp(ctx, 46), 1f));
            return this;
        }

        public android.app.Dialog show() {
            if (actions.getChildCount() > 0 && actions.getParent() == null) {
                outer.addView(actions, new android.widget.LinearLayout.LayoutParams(
                        android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                        android.widget.LinearLayout.LayoutParams.WRAP_CONTENT));
            }
            shown = true;
            dialog.show();
            if (dialog.getWindow() != null) {
                android.util.DisplayMetrics dm = ctx.getResources().getDisplayMetrics();
                android.view.WindowManager.LayoutParams lp =
                        dialog.getWindow().getAttributes();
                lp.width = Math.min(dm.widthPixels - (int) dp(ctx, 40),
                        (int) dp(ctx, 400));
                lp.height = android.view.WindowManager.LayoutParams.WRAP_CONTENT;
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