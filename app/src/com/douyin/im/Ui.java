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

/**
 * 界面小工具（3.2.0 重写）。
 *
 * 这一层只负责「一套尺寸和节奏」：字号从 {@link Palette} 取、圆角从
 * {@link Palette} 取、按压反馈走 {@link Press}。
 *
 * 旧的三处设计债，这次一起还掉：
 *   ① 字号散落在各处（26 / 20 / 17 / 13 / 12 / 11 / 10 混着用），
 *      同一个层级在两个页面能差 4sp。现在只有 7 档，见 Palette.T_*。
 *   ② 主按钮是白底深字 + 弹性缩放，一屏好几个白块，视线被拉走。
 *      现在主按钮是种子色实心，全局只有它一个彩色块。
 *   ③ 所有控件都挂 Glass.drawable(kind, true, host)，每个 View 一个
 *      Drawable 实例，ListView 一滚就是几百个 —— 现在能共用的都共用了。
 */
public final class Ui {

    /** 主文字 */
    public static final int INK = Palette.INK;
    /** 次要文字 */
    public static final int INK_DIM = Palette.INK_DIM;
    /** 更弱的提示文字 */
    public static final int INK_FAINT = Palette.INK_FAINT;
    /** 分隔线 */
    public static final int LINE = Palette.HAIRLINE;
    /** 强调色（种子色） */
    public static final int ACCENT = Palette.PRIMARY;
    /** 兼容旧名：原来的青色，现在就是主色 */
    public static final int CYAN = Palette.PRIMARY;

    private Ui() { }

    // ---------------------------------------------------------------- 字体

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

    /** 加粗：直接给 TextView 套粗体字。 */
    public static void bold(TextView v) {
        if (v == null || v.getContext() == null) return;
        try {
            v.setTypeface(fontBold(v.getContext()));
        } catch (Throwable t) {
            // 忽略
        }
    }

    /** 给任意文本控件套全局字体。 */
    public static void font(TextView v) {
        if (v == null || v.getContext() == null) return;
        try {
            v.setTypeface(font(v.getContext()));
        } catch (Throwable t) {
            // 字体坏了不能影响界面
        }
    }

    /** 建控件的地方一律走这三个，字体才不会漏。 */
    public static TextView tv(Context c) {
        TextView v = new TextView(c);
        font(v);
        v.setTextSize(Palette.T_BODY);
        v.setTextColor(Palette.INK);
        v.setIncludeFontPadding(false);
        return v;
    }

    public static Button btn(Context c) {
        Button v = new Button(c);
        font(v);
        v.setAllCaps(false);
        v.setIncludeFontPadding(false);
        v.setStateListAnimator(null);
        // Button 自带一个最小宽度（64dp 左右），34dp 的小胶囊会被它顶大
        v.setMinWidth(0);
        v.setMinimumWidth(0);
        v.setMinHeight(0);
        v.setMinimumHeight(0);
        return v;
    }

    public static EditText edit(Context c) {
        EditText v = new EditText(c);
        font(v);
        v.setIncludeFontPadding(false);
        return v;
    }

    // ---------------------------------------------------------------- 尺寸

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

    // ---------------------------------------------------------------- 页面标题

    /**
     * 页面大标题：一行 24sp 粗体 + 可选一行 12sp 灰字。
     *
     * FlClash 的手机版页头只有「一个大标题 + 右上角一枚图标按钮」，
     * 没有副标题、没有分割线。副标题只在真的需要解释时才给。
     */
    public static LinearLayout title(Context c, String big, String sub) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams p = lp();
        p.topMargin = dp(c, 2);
        p.bottomMargin = dp(c, sub == null || sub.isEmpty() ? 10 : 4);
        l.setLayoutParams(p);

        TextView t = new TextView(c);
        bold(t);
        t.setText(big);
        t.setTextSize(Palette.T_PAGE);
        t.setLetterSpacing(0f);          // iOS 大标题不加字距
        t.setTextColor(Palette.INK);
        t.setIncludeFontPadding(false);
        l.addView(t, lp());

        if (sub != null && sub.length() > 0) {
            TextView s = new TextView(c);
            font(s);
            s.setText(sub);
            s.setTextSize(Palette.T_CAPTION);
            s.setTextColor(Palette.INK_FAINT);
            s.setIncludeFontPadding(false);
            LinearLayout.LayoutParams sp2 = lp();
            sp2.topMargin = dp(c, 3);
            l.addView(s, sp2);
        }
        return l;
    }

    /** 页头右侧那枚圆形的浅底图标按钮（FlClash 每个页面右上角都有一个）。 */
    public static Button headIcon(Context c, int glyph, View.OnClickListener l) {
        Button b = circle(c, glyph, 38, l);
        b.setTextColor(Palette.INK);
        return b;
    }

    // ---------------------------------------------------------------- 卡片

    /** 玻璃卡片：主容器。 */
    public static LinearLayout card(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setBackground(Glass.drawable(c, Glass.CARD));
        l.setPadding(dp(c, Palette.PAD_CARD_H), dp(c, Palette.PAD_CARD_V),
                dp(c, Palette.PAD_CARD_H), dp(c, Palette.PAD_CARD_V));
        LinearLayout.LayoutParams p = lp();
        p.topMargin = dp(c, Palette.GAP_CARD);
        l.setLayoutParams(p);
        return l;
    }

    /** 卡片内部的凹槽（cookie、预览、日志）。 */
    public static LinearLayout inner(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setBackground(Glass.drawable(c, Glass.CARD_INNER));
        l.setPadding(dp(c, 14), dp(c, 12), dp(c, 14), dp(c, 12));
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
     * 放在卡片外面而不是塞进卡片第一行 —— 卡片里只留内容，
     * 面积小一点、呼吸多一点，才不像「一堆框」。
     */
    public static TextView groupLabel(Context c, String t) {
        TextView v = new TextView(c);
        bold(v);
        v.setText(t);
        v.setTextSize(Palette.T_TINY + 1);
        v.setLetterSpacing(0.10f);
        v.setTextColor(Palette.INK_FAINT);
        v.setIncludeFontPadding(false);
        LinearLayout.LayoutParams p = lp();
        p.topMargin = dp(c, 20);
        p.leftMargin = dp(c, 4);
        p.bottomMargin = dp(c, 7);
        v.setLayoutParams(p);
        return v;
    }

    // ---------------------------------------------------------------- 圆/头像

    /**
     * 圆形头像：实心底 + 一个字。
     *
     * 不用表面色 —— 头像在列表里是要一眼分清「谁」的，
     * 灰底灰字全糊成一片。群聊偏蓝、私聊偏红，颜色本身就是身份提示。
     */
    public static TextView avatar(Context c, String initial, int sizeDp, int c1, int c2) {
        TextView v = new TextView(c);
        bold(v);
        v.setText(initial == null || initial.isEmpty() ? "?" : initial.substring(0, 1));
        v.setTextSize(sizeDp * 0.36f);
        v.setTextColor(0xFFFFFFFF);
        v.setGravity(Gravity.CENTER);
        v.setIncludeFontPadding(false);
        android.graphics.drawable.GradientDrawable dg =
                new android.graphics.drawable.GradientDrawable(
                        android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                        new int[]{c1, c2});
        dg.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        v.setBackground(dg);
        v.setLayoutParams(new LinearLayout.LayoutParams(dp(c, sizeDp), dp(c, sizeDp)));
        return v;
    }

    /**
     * 真实头像（网络图）。拿到图之前先显示「首字渐变圆」占位，
     * 图回来后由 Img 直接换上去，所以视觉上不会闪空。
     */
    public static TextView avatarImage(Context c, String url, String initial,
                                       int sizeDp, int c1, int c2) {
        TextView v = avatar(c, initial, sizeDp, c1, c2);
        // 只认 http(s)：群头像的 icon 有时是 sslocal:// 之类的本地 schema
        if (url != null && (url.startsWith("http://") || url.startsWith("https://"))) {
            v.setTag(R.id.avatar_url, url);
            Img.into(v, url);
        }
        return v;
    }

    public static TextView section(Context c, String t) {
        TextView v = new TextView(c);
        bold(v);
        v.setText(t);
        v.setTextSize(Palette.T_TINY + 1);
        v.setLetterSpacing(0.10f);
        v.setTextColor(Palette.INK_DIM);
        v.setIncludeFontPadding(false);
        v.setPadding(dp(c, 4), 0, 0, dp(c, 8));
        return v;
    }

    // ---------------------------------------------------------------- 按钮

    /**
     * 胶囊按钮。
     *
     * 主按钮 = 种子色实心 + 白字，全局只该有一个；
     * 次按钮 = block 档的灰块 + 白字。
     * 都不再缩放 —— 按下淡到 75%（{@link Press#bindTint}）。
     */
    public static Button pill(Context c, String text, boolean primary, View.OnClickListener l) {
        Button b = btn(c);
        b.setText(text);
        b.setTextSize(Palette.T_FOOT + 1);
        bold(b);
        b.setTextColor(primary ? Palette.ON_PRIMARY : Palette.INK);
        b.setBackground(Glass.drawable(c, primary ? Glass.PILL_PRIMARY : Glass.PILL_GHOST));
        b.setMinHeight(dp(c, 46));
        b.setMinimumHeight(dp(c, 46));
        b.setPadding(dp(c, 16), 0, dp(c, 16), 0);
        b.setClickable(true);
        b.setFocusable(true);
        b.setOnClickListener(l);
        Press.bindTint(b);
        return b;
    }

    /** 小号胶囊（返回、刷新这种放头部的）。 */
    public static Button tiny(Context c, String text, boolean primary, View.OnClickListener l) {
        Button b = pill(c, text, primary, l);
        b.setTextSize(Palette.T_TINY + 1);
        b.setMinHeight(dp(c, 34));
        b.setMinimumHeight(dp(c, 34));
        b.setHeight(dp(c, 34));
        b.setPadding(dp(c, 12), 0, dp(c, 12), 0);
        return b;
    }

    /**
     * 圆形图标按钮。
     *
     * 尺寸由调用方给（正方形）、所有 min 清零、includeFontPadding 关掉、
     * padding 归零、系统背景换成表面色、去掉动画器。
     */
    public static Button circle(Context c, String glyph, int sizeDp, View.OnClickListener l) {
        IconButton b = new IconButton(c, glyph);
        b.setAllCaps(false);
        b.setTextSize(sizeDp * 0.42f);
        b.setTextColor(Palette.INK);
        b.setGravity(Gravity.CENTER);
        b.setIncludeFontPadding(false);
        b.setPadding(0, 0, 0, 0);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setStateListAnimator(null);
        b.setBackground(Glass.drawable(c, Glass.PILL_GHOST));
        b.setOnClickListener(l);
        Press.bindTint(b);
        return b;
    }

    /** 同 {@link #circle}，但指定图标种类（IconButton 的常量）。 */
    public static Button circle(Context c, int glyph, int sizeDp, View.OnClickListener l) {
        IconButton b = new IconButton(c);
        b.setIcon(glyph);
        b.setAllCaps(false);
        b.setTextColor(Palette.INK);
        b.setGravity(Gravity.CENTER);
        b.setIncludeFontPadding(false);
        b.setPadding(0, 0, 0, 0);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setStateListAnimator(null);
        b.setBackground(Glass.drawable(c, Glass.PILL_GHOST));
        b.setOnClickListener(l);
        Press.bindTint(b);
        return b;
    }

    // ---------------------------------------------------------------- 输入

    /**
     * 输入框。
     *
     * FlClash 的规则：单行输入框不填色，只有一条下划线；成组出现的
     * 才给 block 档的填充。这里统一用 block 档的填充 —— 抖IM 的输入框
     * 全是成组出现的（表单、搜索、聊天），给填充比描边清楚。
     */
    public static EditText field(Context c, String hint, int size, int minLines, boolean mono) {
        EditText e = edit(c);
        e.setHint(hint);
        e.setTextSize(size <= 0 ? Palette.T_BODY : size);
        if (mono) e.setTypeface(Typeface.MONOSPACE);
        e.setTextColor(Palette.INK);
        e.setHintTextColor(Palette.INK_FAINT);
        e.setMinLines(minLines);
        e.setGravity(Gravity.TOP | Gravity.START);
        e.setBackground(Glass.drawable(c, Glass.FIELD));
        e.setPadding(dp(c, 14), dp(c, 11), dp(c, 14), dp(c, 11));
        LinearLayout.LayoutParams p = lp();
        p.topMargin = dp(c, 10);
        e.setLayoutParams(p);
        return e;
    }

    public static TextView mono(Context c, String t, int color, int size) {
        TextView v = new TextView(c);
        v.setText(t);
        v.setTextSize(size);
        v.setTypeface(Typeface.MONOSPACE);
        v.setTextColor(color);
        v.setTextIsSelectable(true);
        v.setIncludeFontPadding(false);
        return v;
    }

    /** 小标签，用于「单聊 / 群聊 / 未读」。 */
    public static TextView chip(Context c, String t, int bg, int fg) {
        TextView v = new TextView(c);
        bold(v);
        v.setText(t);
        v.setTextSize(Palette.T_TINY);
        v.setTextColor(fg);
        v.setBackground(Glass.drawable(c, Glass.CHIP));
        v.setPadding(dp(c, 9), dp(c, 4), dp(c, 9), dp(c, 4));
        v.setIncludeFontPadding(false);
        return v;
    }

    // ---------------------------------------------------------------- 线

    /** 一条很淡的分隔线。 */
    public static View divider(Context c, int topMargin) {
        View v = new View(c);
        v.setBackgroundColor(Palette.HAIRLINE);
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
        v.setTextSize(Palette.T_FOOT);
        v.setTextColor(Palette.INK_FAINT);
        v.setIncludeFontPadding(false);
        v.setPadding(0, dp(c, 7), 0, dp(c, 7));
        return v;
    }

    public static TextView kvVal(Context c, String t) {
        TextView v = new TextView(c);
        v.setText(t);
        v.setTextSize(Palette.T_FOOT);
        v.setTypeface(Typeface.MONOSPACE);
        v.setTextColor(Palette.INK);
        v.setGravity(Gravity.END);
        v.setIncludeFontPadding(false);
        v.setPadding(dp(c, 8), dp(c, 7), 0, dp(c, 7));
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