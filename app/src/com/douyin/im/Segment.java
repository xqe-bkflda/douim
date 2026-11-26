package com.douyin.im;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 分段控件（iOS 的 Segmented Control / FlClash 的 Outbound mode 那一块）。
 *
 * 结构：
 *   一条 block 档的胶囊轨道，里面一块**实心种子色**的滑块；
 *   选中的字是 onPrimary（白），未选中的是 INK_DIM（灰）；
 *   滑块切换时 250ms easeOutCubic 滑过去，不是瞬间跳。
 *
 * 为什么滑块要自己画而不能用一个子 View：
 *   用子 View 时它的宽度得靠布局权重算，而「3 个选项等分」和「选项宽度
 *   按文字长短分配」的算法不一样，一旦两边算法不同步，高亮块的边缘就会
 *   和文字错开半个字。这里改成：轨道自己画滑块（位置 = 轨道宽 / 选项数 × 序号），
 *   文字用等分权重铺在上面 —— 两边用的是同一个除法，永远不会错开。
 *
 * 和旧版 HudKit.Segments 的区别：
 *   · 旧版是「选中的 TextView 自己换背景」，切换是硬跳，且高亮块会抖；
 *   · 旧版选中态是白色玻璃 + 深字，一屏好几个白块；新版是种子色实心，
 *     全 App 只有它是彩色。
 */
public final class Segment extends FrameLayout {

    private final String[] labels;
    private final TextView[] items;
    private final Track track;
    private int selected;
    private Runnable onChange;

    public Segment(Context c, String[] labels) {
        super(c);
        this.labels = labels == null ? new String[0] : labels;
        int n = this.labels.length;

        /*
         * 自己就是 FrameLayout：轨道铺满、文字行也铺满，两者叠在一起。
         *
         * 不能用 LinearLayout —— 滑块必须在文字底下，而 LinearLayout 只能
         * 纵向或横向排队，没有 z 轴。FrameLayout 天然是层叠的。
         */
        track = new Track(c);

        LinearLayout texts = new LinearLayout(c);
        texts.setOrientation(LinearLayout.HORIZONTAL);
        texts.setGravity(Gravity.CENTER_VERTICAL);

        items = new TextView[n];
        for (int i = 0; i < n; i++) {
            final int idx = i;
            TextView t = new TextView(c);
            Ui.bold(t);
            t.setText(this.labels[i]);
            t.setTextSize(Palette.T_FOOT);
            t.setGravity(Gravity.CENTER);
            t.setIncludeFontPadding(false);
            t.setSingleLine(true);
            t.setClickable(true);
            t.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    if (selected != idx) select(idx, true);
                }
            });
            // 文字要能穿透到 Track 上去点（Track 只负责画，不负责收点击）
            t.setBackgroundColor(0x00000000);
            items[i] = t;
            texts.addView(t, new LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.MATCH_PARENT, 1f));
        }

        addView(track, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        addView(texts, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        select(0, false);
    }

    public void onChange(Runnable r) {
        onChange = r;
    }

    public int selected() {
        return selected;
    }

    public void select(int idx, boolean fire) {
        if (items == null || idx < 0 || idx >= items.length) return;
        selected = idx;
        for (int i = 0; i < items.length; i++) {
            items[i].setTextColor(i == idx ? Palette.ON_PRIMARY : Palette.INK_DIM);
        }
        if (track != null) track.to(idx, items.length, fire);
        if (fire && onChange != null) onChange.run();
    }

    /**
     * 高度钉死 36dp。
     *
     * 不钉的话，中文字体的 ascent/descent 会让 TextView 自己撑高 2~3dp，
     * 轨道跟着变，滑块和文字就不同心了。
     */
    @Override
    protected void onMeasure(int wSpec, int hSpec) {
        super.onMeasure(wSpec,
                MeasureSpec.makeMeasureSpec(Ui.dp(getContext(), 36), MeasureSpec.EXACTLY));
    }

    // ---------------------------------------------------------------- 轨道

    /** 轨道（block 档胶囊）+ 滑块（种子色实心）。整块自己画。 */
    private static final class Track extends View {
        private final Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint thumb = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path bgPath = new Path();
        private final Path thumbPath = new Path();
        private final RectF rf = new RectF();
        private final RectF tf = new RectF();

        private int index = 0;
        private int count = 1;
        private float p = 1f;
        private float fromIdx = 0f, toIdx = 0f;
        private ValueAnimator anim;

        Track(Context c) {
            super(c);
            bg.setStyle(Paint.Style.FILL);
            thumb.setStyle(Paint.Style.FILL);
            setBackgroundColor(0x00000000);
        }

        void to(int idx, int n, boolean animate) {
            count = Math.max(1, n);
            index = idx;
            fromIdx = toIdx;
            toIdx = idx;
            if (!animate || getWidth() <= 0) {
                fromIdx = toIdx;
                p = 1f;
                invalidate();
                return;
            }
            if (anim != null) anim.cancel();
            anim = ValueAnimator.ofFloat(0f, 1f);
            anim.setDuration(250);
            anim.setInterpolator(new DecelerateInterpolator(1.6f));
            anim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                public void onAnimationUpdate(ValueAnimator a) {
                    p = (Float) a.getAnimatedValue();
                    invalidate();
                }
            });
            anim.start();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) return;

            // 轨道
            rf.set(0, 0, w, h);
            Squircle.round(bgPath, rf, h / 2f, 2f);
            bg.setColor(Palette.BLOCK);
            canvas.drawPath(bgPath, bg);

            // 滑块：位置 = 内缩后宽度 / 选项数 × 序号
            if (count <= 0) return;
            float pad = Ui.dp(getContext(), 3);
            float cw = (w - pad * 2) / count;
            float at = fromIdx + (toIdx - fromIdx) * p;
            float x = pad + cw * at;

            tf.set(x, pad, x + cw, h - pad);
            Squircle.round(thumbPath, tf, (h - pad * 2) / 2f, 2f);
            thumb.setColor(Palette.PRIMARY);
            canvas.drawPath(thumbPath, thumb);
        }
    }
}