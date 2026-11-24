package com.douyin.im;

import android.content.Context;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

/** 界面小工具：所有页面共用同一套间距、圆角、胶囊按钮。 */
public final class Ui {

    /** 主文字 */
    public static final int INK = 0xFFF4F6FA;
    /** 次要文字 */
    public static final int INK_DIM = 0xFFA6AEBF;
    /** 更弱的提示文字 */
    public static final int INK_FAINT = 0xFF737C8E;
    /** 分隔线 */
    public static final int LINE = 0x1FFFFFFF;
    /** 强调红 */
    public static final int ACCENT = 0xFF25F4EE;
    /** 青色（蓝字模式 / dsh 在线） */
    public static final int CYAN = 0xFF25F4EE;

    private Ui() { }
    /** 全局字体（assets/font.ttf，方正兰亭圆）。取不到就退回系统字。 */
    private static Typeface FONT;
    private static Typeface FONT_BOLD;

    public static Typeface font(Context c) {
        if (FONT == null) {
            try {
                FONT = Typeface.createFromAsset(c.getAssets(), "font.ttf");
            } catch (Throwable t) {
                FONT = Typeface.DEFAULT;
            }
        }
        return FONT;
    }

    public static Typeface fontBold(Context c) {
        if (FONT_BOLD == null) {
            try {
                FONT_BOLD = Typeface.create(font(c), Typeface.BOLD);
            } catch (Throwable t) {
                FONT_BOLD = Typeface.DEFAULT_BOLD;
            }
        }
        return FONT_BOLD;
    }

    /** 给任意文本控件套全局字体。 */
    public static void font(TextView v) {
        if (v == null || v.getContext() == null) return;
        try {
            v.setTypeface(font(v.getContext()));
        } catch (Throwable t) {
            // 忽略：字体坏了不能影响界面
        }
    }

    public static void bold(TextView v) {
        if (v == null || v.getContext() == null) return;
        try {
            v.setTypeface(fontBold(v.getContext()));
        } catch (Throwable t) {
            // 忽略
        }
    }

    /** 建控件的地方一律走这三个，字体才不会漏。 */
    public static TextView tv(Context c) {
        TextView v = new TextView(c);
        font(v);
        return v;
    }

    public static Button btn(Context c) {
        Button v = new Button(c);
        font(v);
        v.setAllCaps(false);
        return v;
    }

    public static EditText edit(Context c) {
        EditText v = new EditText(c);
        font(v);
        return v;
    }


    public static int dp(Context c, int v) {
        return (int) (v * c.getResources().getDisplayMetrics().density + 0.5f);
    }

    public static LinearLayout.LayoutParams lp() {
        return new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
    }

    public static LinearLayout.LayoutParams weight(float w) {
        return new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, w);
    }

    public static View space(Context c, int v) {
        View s = new View(c);
        s.setLayoutParams(new LinearLayout.LayoutParams(dp(c, v), 1));
        return s;
    }

    /** 状态栏高度（沉浸式下页面要自己留出来）。 */
    public static int statusBar(Context c) {
        int id = c.getResources().getIdentifier("status_bar_height", "dimen", "android");
        int h = id > 0 ? c.getResources().getDimensionPixelSize(id) : dp(c, 24);
        return h;
    }

    /**
     * 页面大标题：一行 26sp 粗体 + 一行 12sp 灰字。
     * 这是「现代感」最省力的来源 —— 大字号 + 大留白，比堆卡片管用。
     */
    public static LinearLayout title(Context c, String big, String sub) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams p = lp();
        p.topMargin = dp(c, 4);
        p.bottomMargin = dp(c, 6);
        l.setLayoutParams(p);

        TextView t = new TextView(c);
        t.setText(big);
        t.setTextSize(26);
        t.setTypeface(fontBold(c));
        t.setLetterSpacing(-0.02f);
        t.setTextColor(INK);
        l.addView(t, lp());

        if (sub != null && sub.length() > 0) {
            TextView s = new TextView(c);
            s.setText(sub);
            s.setTextSize(12);
            s.setTextColor(INK_FAINT);
            LinearLayout.LayoutParams sp2 = lp();
            sp2.topMargin = dp(c, 3);
            l.addView(s, sp2);
        }
        return l;
    }

    /** 玻璃卡片：主容器。 */
    public static LinearLayout card(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setBackground(Glass.drawable(c, Glass.CARD, true, l));
        l.setPadding(dp(c, 16), dp(c, 12), dp(c, 16), dp(c, 12));
        LinearLayout.LayoutParams p = lp();
        p.topMargin = dp(c, 12);
        l.setLayoutParams(p);
        return l;
    }

    /** 卡片内部的凹槽（cookie、预览、日志）。 */
    public static LinearLayout inner(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setBackground(Glass.drawable(c, Glass.CARD_INNER, true, l));
        l.setPadding(dp(c, 13), dp(c, 11), dp(c, 13), dp(c, 11));
        LinearLayout.LayoutParams p = lp();
        p.topMargin = dp(c, 10);
        l.setLayoutParams(p);
        return l;
    }

    public static LinearLayout row(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams p = lp();
        p.topMargin = dp(c, 10);
        l.setLayoutParams(p);
        return l;
    }

    /**
     * 卡片外面的分组标题（iOS 设置那种）。
     *
     * 标签放在玻璃卡外面，而不是塞在卡片第一行 —— 卡片里只留内容，
     * 玻璃面积小一点、呼吸感多一点，看起来才不像「一堆框」。
     */
    public static TextView groupLabel(Context c, String t) {
        TextView v = new TextView(c);
        font(v);
        v.setText(t);
        v.setTextSize(11);
        v.setTypeface(fontBold(c));
        v.setLetterSpacing(0.14f);
        v.setTextColor(INK_FAINT);
        LinearLayout.LayoutParams p = lp();
        p.topMargin = dp(c, 20);
        p.leftMargin = dp(c, 4);
        p.bottomMargin = dp(c, 7);
        v.setLayoutParams(p);
        return v;
    }

    /**
     * 圆形头像：渐变底 + 一个字。
     *
     * 不用玻璃 —— 头像在列表里是要一眼分清「谁」的，玻璃叠在玻璃上
     * 反而糊成一片。群聊偏青、私聊偏红，颜色本身就是身份提示。
     */
    public static TextView avatar(Context c, String initial, int sizeDp, int c1, int c2) {
        TextView v = new TextView(c);
        font(v);
        v.setText(initial == null || initial.isEmpty() ? "?" : initial.substring(0, 1));
        v.setTextSize(sizeDp * 0.34f);
        v.setTypeface(fontBold(c));
        v.setTextColor(0xFFFFFFFF);
        v.setGravity(Gravity.CENTER);
        android.graphics.drawable.GradientDrawable dg = new android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{c1, c2});
        dg.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        v.setBackground(dg);
        v.setLayoutParams(new LinearLayout.LayoutParams(dp(c, sizeDp), dp(c, sizeDp)));
        return v;
    }

    /**
     * 真实头像（网络图）。拿到图之前先显示「首字渐变圆」占位，
     * 图从磁盘/网络回来后由 Img 直接换上去，所以视觉上不会闪空。
     *
     * 用 TextView 而不是 ImageView：ImageView 在拿到 bitmap 前是透明方块，
     * 一屏十几个会话会像「一堆空洞」；TextView 自带首字底子，看着是连续的。
     */
    public static TextView avatarImage(Context c, String url, String initial,
                                       int sizeDp, int c1, int c2) {
        TextView v = avatar(c, initial, sizeDp, c1, c2);
        // 只认 http(s)：群头像的 icon 有时是 sslocal:// 之类的本地 schema，交给 Img 只会白跑一趟
        if (url != null && (url.startsWith("http://") || url.startsWith("https://"))) {
            v.setTag(R.id.avatar_url, url);
            Img.into(v, url);
        }
        return v;
    }

    public static TextView section(Context c, String t) {        TextView v = new TextView(c);
        font(v);
        v.setText(t);
        v.setTextSize(11);
        v.setTypeface(fontBold(c));
        v.setLetterSpacing(0.12f);
        v.setTextColor(INK_DIM);
        v.setPadding(dp(c, 4), 0, 0, dp(c, 8));
        return v;
    }

    /** 胶囊按钮，带按压缩放反馈（玻璃 + 无涟漪，靠缩放和透明度代替）。 */
    public static Button pill(Context c, String text, boolean primary, View.OnClickListener l) {
        Button b = new Button(c);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(13);
        b.setTypeface(fontBold(c));
        // 主按钮是一块白玻璃，字必须是深的；次按钮是深玻璃，字是白的。
        b.setTextColor(primary ? 0xFF101218 : 0xFFFFFFFF);
        b.setBackground(Glass.drawable(c,
                primary ? Glass.PILL_PRIMARY : Glass.PILL_GHOST, true, b));
        b.setMinHeight(dp(c, 44));
        b.setMinimumHeight(dp(c, 44));
        b.setPadding(dp(c, 14), 0, dp(c, 14), 0);
        b.setStateListAnimator(null);
        b.setClickable(true);
        b.setFocusable(true);
        b.setOnClickListener(l);
        b.setOnTouchListener(new View.OnTouchListener() {
            public boolean onTouch(View v, android.view.MotionEvent e) {
                int a = e.getActionMasked();
                if (a == android.view.MotionEvent.ACTION_DOWN) {
                    v.animate().scaleX(0.94f).scaleY(0.94f).alpha(0.85f)
                            .setDuration(80).start();
                } else if (a == android.view.MotionEvent.ACTION_UP
                        || a == android.view.MotionEvent.ACTION_CANCEL) {
                    v.animate().scaleX(1f).scaleY(1f).alpha(1f)
                            .setDuration(160).start();
                }
                return false;
            }
        });
        return b;
    }

    /** 小号胶囊（返回、刷新、蓝字这种放头部的）。 */
    public static Button tiny(Context c, String text, boolean primary, View.OnClickListener l) {
        Button b = pill(c, text, primary, l);
        b.setTextSize(11);
        b.setMinHeight(dp(c, 34));
        b.setMinimumHeight(dp(c, 34));
        /*
         * 必须把高度钉死成 34dp。
         *
         * 只给 minHeight 的话，头部那一行是 CENTER_VERTICAL，Button 会被
         * 拉伸到和兄弟一样高（titleView 18sp 撑起来比 34dp 高），于是胶囊
         * 半径 = height/2 跟着变大，四角只能画出很小的弧，上下各留一条直线 ——
         * 这就是用户看到的「只有中间是圆的，上下被切平」。
         */
        b.setHeight(dp(c, 34));
        b.setPadding(dp(c, 10), 0, dp(c, 10), 0);
        return b;
    }

    /**
     * 圆形图标按钮（刷新那种）。
     *
     * 用户反复说「刷新键太大 / 不是正圆 / 图标不在正中」，原因有三个：
     *   1. Button 自带 minWidth（默认 64dp 左右）和 background 的 inset，
     *      34dp 的 LayoutParams 会被 min 顶大；
     *   2. 字形 ↻ 在默认 font 里上下不对称，靠 setGravity 居中仍会偏；
     *   3. Button 默认有 stateListAnimator 的 elevation 阴影，把上下各压掉一点。
     *
     * 这里一次性处理：尺寸由调用方给（正方形）、所有 min 清零、
     * includeFontPadding 关掉、padding 归零、系统背景换玻璃、去掉动画器。
     */
    public static Button circle(Context c, String glyph, int sizeDp, View.OnClickListener l) {
        IconButton b = new IconButton(c, glyph);
        b.setAllCaps(false);
        b.setTextSize(sizeDp * 0.42f);
        b.setTextColor(INK);
        b.setGravity(Gravity.CENTER);
        b.setIncludeFontPadding(false);
        b.setPadding(0, 0, 0, 0);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setStateListAnimator(null);
        b.setBackground(Glass.drawable(c, Glass.PILL_GHOST, true, b));
        b.setOnClickListener(l);
        b.setOnTouchListener(new View.OnTouchListener() {
            public boolean onTouch(View v, android.view.MotionEvent e) {
                int a = e.getActionMasked();
                if (a == android.view.MotionEvent.ACTION_DOWN) {
                    v.animate().scaleX(0.92f).scaleY(0.92f).alpha(0.85f)
                            .setDuration(80).start();
                } else if (a == android.view.MotionEvent.ACTION_UP
                        || a == android.view.MotionEvent.ACTION_CANCEL) {
                    v.animate().scaleX(1f).scaleY(1f).alpha(1f)
                            .setDuration(160).start();
                }
                return false;
            }
        });
        return b;
    }

    public static EditText field(Context c, String hint, int size, int minLines, boolean mono) {
        EditText e = new EditText(c);
        e.setHint(hint);
        e.setTextSize(size);
        if (mono) e.setTypeface(Typeface.MONOSPACE);
        e.setTextColor(INK);
        e.setHintTextColor(INK_FAINT);
        e.setMinLines(minLines);
        e.setGravity(Gravity.TOP | Gravity.START);
        e.setBackground(Glass.drawable(c, Glass.FIELD, true, e));
        e.setPadding(dp(c, 14), dp(c, 12), dp(c, 14), dp(c, 12));
        LinearLayout.LayoutParams p = lp();
        p.topMargin = dp(c, 10);
        e.setLayoutParams(p);
        return e;
    }

    public static TextView mono(Context c, String t, int color, int size) {
        TextView v = new TextView(c);
        font(v);
        v.setText(t);
        v.setTextSize(size);
        v.setTypeface(Typeface.MONOSPACE);
        v.setTextColor(color);
        v.setTextIsSelectable(true);
        return v;
    }

    /** 小标签，用于「单聊 / 群聊 / 未读」。 */
    public static TextView chip(Context c, String t, int bg, int fg) {
        TextView v = new TextView(c);
        font(v);
        v.setText(t);
        v.setTextSize(10);
        v.setTypeface(fontBold(c));
        v.setTextColor(fg);
        v.setBackground(Glass.drawable(c, Glass.CHIP, false, v));
        v.setPadding(dp(c, 8), dp(c, 3), dp(c, 8), dp(c, 3));
        return v;
    }

    /** 一条很淡的分隔线。 */
    public static View divider(Context c, int topMargin) {
        View v = new View(c);
        v.setBackgroundColor(LINE);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Math.max(1, dp(c, 1)));
        p.topMargin = dp(c, topMargin);
        v.setLayoutParams(p);
        return v;
    }

    /** 键值对一行：左边灰字，右边亮字。 */
    public static TextView kvKey(Context c, String t) {
        TextView v = new TextView(c);
        font(v);
        v.setText(t);
        v.setTextSize(12);
        v.setTextColor(INK_FAINT);
        v.setPadding(0, dp(c, 6), 0, dp(c, 6));
        return v;
    }

    public static TextView kvVal(Context c, String t) {
        TextView v = new TextView(c);
        font(v);
        v.setText(t);
        v.setTextSize(12);
        v.setTypeface(Typeface.MONOSPACE);
        v.setTextColor(INK);
        v.setGravity(Gravity.END);
        v.setPadding(dp(c, 8), dp(c, 6), 0, dp(c, 6));
        return v;
    }

    public static void marginTop(View v, Context c, int d) {
        ViewGroup.LayoutParams p = v.getLayoutParams();
        if (p instanceof LinearLayout.LayoutParams) {
            ((LinearLayout.LayoutParams) p).topMargin = dp(c, d);
            v.setLayoutParams(p);
        }
    }
}
