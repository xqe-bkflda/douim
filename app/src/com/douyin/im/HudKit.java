package com.douyin.im;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 设置页的控件库（全部手搭，不引库）。
 *
 * 设计目标：一眼能扫完、手指一戳就准。所以每个控件都遵循同一条骨架 ——
 *
 *   左边：标签（15sp 白）+ 说明（11sp 灰）
 *   右边：当前值 / 开关（青色，状态即颜色）
 *
 * 而不是老页面那种「标题一行、说明一行、操作按钮再一行」，
 * 一屏只能放三四项，滑到手指酸。
 */
final class HudKit {

    private HudKit() { }

    // ---------------------------------------------------------------- 基础行

    /**
     * 一行设置项的外壳。
     *
     * @return [0] 整行容器，[1] 左侧文字列（调用方往里加子标题用）
     */
    static LinearLayout[] row(Context c, String label, String desc, View right) {
        LinearLayout r = new LinearLayout(c);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(Ui.dp(c, 15), Ui.dp(c, 11), Ui.dp(c, 13), Ui.dp(c, 11));

        LinearLayout col = new LinearLayout(c);
        col.setOrientation(LinearLayout.VERTICAL);
        r.addView(col, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView t = new TextView(c);
        t.setText(label);
        t.setTextSize(14);
        Ui.font(t);
        t.setTextColor(0xFFEDF2F8);
        col.addView(t);

        if (desc != null && !desc.isEmpty()) {
            TextView dv = new TextView(c);
            dv.setText(desc);
            dv.setTextSize(10);
            Ui.font(dv);
            dv.setTextColor(0xFF68738A);
            dv.setPadding(0, Ui.dp(c, 2), 0, 0);
            col.addView(dv);
        }

        if (right != null) {
            LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            rp.leftMargin = Ui.dp(c, 10);
            r.addView(right, rp);
        }
        return new LinearLayout[]{r, col};
    }

    /** 一行只读信息（左边标签，右边值）。 */
    static LinearLayout info(Context c, String label, String value) {
        return info(c, label, value, 0xFFEDF2F8);
    }

    static LinearLayout info(Context c, String label, String value, int valueColor) {
        TextView v = new TextView(c);
        v.setText(value);
        v.setTextSize(12);
        Ui.font(v);
        v.setTextColor(valueColor);
        v.setGravity(Gravity.END);
        return row(c, label, null, v)[0];
    }

    /** 一行之间的细分隔线（右侧留白，像 iOS 那种缩进线）。 */
    static View hairline(Context c) {
        View v = new View(c);
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(0x14FFFFFF);
        v.setBackground(gd);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Math.max(1, Ui.dp(c, 1) / 2));
        p.leftMargin = Ui.dp(c, 15);
        p.rightMargin = Ui.dp(c, 13);
        v.setLayoutParams(p);
        return v;
    }

    // ---------------------------------------------------------------- 开关

    /**
     * HUD 开关：不是系统 Switch，自己画一个「胶囊轨道 + 方块滑块」。
     *
     * 用系统 Switch 的问题是它的拇指和轨道颜色跟着主题走，在这个深色 HUD 里
     * 显得很突兀；自己画能精确控制 —— 开启时整条轨道变青色 + 轻微发光。
     */
    static final class Toggle extends View {
        private final PaintBox box = new PaintBox();
        private boolean on;
        private Runnable onChange;
        private final int w, h;

        static final class PaintBox {
            android.graphics.Paint track = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
            android.graphics.Paint knob = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        }

        Toggle(Context c) {
            super(c);
            float d = c.getResources().getDisplayMetrics().density;
            w = Math.round(44 * d);
            h = Math.round(24 * d);
            setClickable(true);
            setOnClickListener(new OnClickListener() {
                public void onClick(View v) {
                    on = !on;
                    invalidate();
                    if (onChange != null) onChange.run();
                }
            });
        }

        void setOn(boolean v) { on = v; invalidate(); }
        boolean isOn() { return on; }
        void onChange(Runnable r) { onChange = r; }

        @Override
        protected void onMeasure(int wSpec, int hSpec) {
            setMeasuredDimension(w, h);
        }

        @Override
        protected void onDraw(android.graphics.Canvas cv) {
            float d = getResources().getDisplayMetrics().density;
            float r = h;
            // 轨道：开=青色半透明发光，关=很淡的白
            android.graphics.RectF rf = new android.graphics.RectF(0, 0, w, h);
            box.track.setStyle(android.graphics.Paint.Style.FILL);
            box.track.setColor(on ? Hud.alpha(Hud.ACCENT, 0.30f) : 0x14FFFFFF);
            cv.drawRoundRect(rf, r / 2f, r / 2f, box.track);
            box.track.setStyle(android.graphics.Paint.Style.STROKE);
            box.track.setStrokeWidth(Math.max(1f, d * 0.8f));
            box.track.setColor(on ? Hud.alpha(Hud.ACCENT, 0.9f) : 0x28FFFFFF);
            cv.drawRoundRect(rf, r / 2f, r / 2f, box.track);
            // 滑块
            float pad = d * 3f;
            float ks = h - pad * 2f;
            float kx = on ? w - pad - ks : pad;
            box.knob.setColor(on ? 0xFF9FFBFF : 0xFF7A8598);
            cv.drawRoundRect(new android.graphics.RectF(kx, pad, kx + ks, pad + ks),
                    ks / 2.4f, ks / 2.4f, box.knob);
        }
    }

    // ---------------------------------------------------------------- 分段选择

    /**
     * 横向分段选择（两三个互斥选项）。
     *
     * 比「一排胶囊按钮」紧凑：整条一个轨道，选中那段高亮，
     * 看颜色就知道现在选的是哪个，不用读文字。
     */
    static final class Segments extends LinearLayout {
        private final java.util.List<TextView> items = new java.util.ArrayList<TextView>();
        private final java.util.List<String> values = new java.util.ArrayList<String>();
        private String current = "";
        private Runnable onChange;

        Segments(Context c, String[] labels, String[] vals) {
            super(c);
            setOrientation(HORIZONTAL);
            float d = c.getResources().getDisplayMetrics().density;
            // 用 Glass 的凹槽玻璃，和外面的卡片同一套质感
            setBackground(Glass.drawable(c, Glass.CARD_INNER, false, this));
            setPadding(Math.round(3 * d), Math.round(3 * d),
                    Math.round(3 * d), Math.round(3 * d));

            for (int i = 0; i < labels.length; i++) {
                final int idx = i;
                TextView t = new TextView(c);
                t.setText(labels[i]);
                t.setTextSize(11);
                Ui.font(t);
                t.setGravity(Gravity.CENTER);
                t.setPadding(Math.round(12 * d), Math.round(6 * d),
                        Math.round(12 * d), Math.round(6 * d));
                t.setOnClickListener(new OnClickListener() {
                    public void onClick(View v) {
                        if (idx < values.size()) setValue(values.get(idx), true);
                    }
                });
                items.add(t);
                values.add(vals[i]);
                LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT);
                addView(t, p);
            }
        }

        void onChange(Runnable r) { onChange = r; }

        void setValue(String v, boolean fire) {
            current = v;
            float d = getResources().getDisplayMetrics().density;
            for (int i = 0; i < items.size(); i++) {
                boolean sel = values.get(i).equals(v);
                TextView t = items.get(i);
                if (sel) {
                    t.setBackground(Glass.drawable(t.getContext(), Glass.PILL_PRIMARY, false, t));
                    t.setTextColor(0xFF101218);
                } else {
                    t.setBackground(null);
                    t.setTextColor(0xFFA6B0C0);
                }
                Ui.bold(t);
            }
            if (fire && onChange != null) onChange.run();
        }

        String getValue() { return current; }
    }

    // ---------------------------------------------------------------- 输入行

    /**
     * 一行标题 + 一个输入框（多行）。
     *
     * 输入框用切角内凹底，和外面的面板区分开 —— 不然一堆方块叠在一起，
     * 分不清哪里能点、哪里能打字。
     */
    static EditText input(Context c, String hint, int minLines, boolean mono) {
        EditText e = new EditText(c);
        e.setHint(hint);
        e.setTextSize(12);
        if (mono) e.setTypeface(android.graphics.Typeface.MONOSPACE);
        else Ui.font(e);
        e.setTextColor(0xFFD8E0EA);
        e.setHintTextColor(0xFF5A6478);
        e.setSingleLine(false);
        e.setMinLines(minLines);
        e.setGravity(Gravity.TOP | Gravity.START);
        float d = c.getResources().getDisplayMetrics().density;
        // FIELD 是 Glass 里专门给输入框的凹槽玻璃
        e.setBackground(Glass.drawable(c, Glass.FIELD, false, e));
        int p = Math.round(12 * d);
        e.setPadding(p, Math.round(8 * d), p, Math.round(8 * d));
        return e;
    }

    // ---------------------------------------------------------------- 小按钮

    /** 行尾的小号动作按钮（保存 / 清空 / 申请 这种）。 */
    static Button action(Context c, String text, boolean primary, View.OnClickListener l) {
        Button b = new Button(c);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(11);
        Ui.bold(b);
        b.setTextColor(primary ? 0xFF06121A : 0xFFC6D0DE);
        float d = c.getResources().getDisplayMetrics().density;
        b.setBackground(Glass.drawable(c,
                primary ? Glass.PILL_PRIMARY : Glass.PILL_GHOST, false, b));
        b.setMinHeight(Math.round(30 * d));
        b.setMinimumHeight(Math.round(30 * d));
        b.setPadding(Math.round(12 * d), 0, Math.round(12 * d), 0);
        b.setStateListAnimator(null);
        b.setOnClickListener(l);
        return b;
    }

    /** 把控件塞进一个带内边距的容器（让输入框不贴边）。 */
    static LinearLayout wrap(Context c, View v, int padDp) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        int p = Ui.dp(c, padDp);
        l.setPadding(p, 0, p, Ui.dp(c, 4));
        l.addView(v, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
        return l;
    }
}
