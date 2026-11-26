package com.douyin.im;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

/**
 * 底部悬浮导航条（照 FlClash 的 NavigationDock 抄的动效）。
 *
 * 四层，从下往上：
 *
 *   ① **底板**：card 档的胶囊，比页面亮一档（靠亮一档，不靠描边）。
 *   ② **托板**（platter）：选中项底下那块再亮一档的中性色。它左右滑动，
 *      用 Overshoot 收尾 ——「过一点再回来」就是 iOS 标签栏那点弹性的来源。
 *   ③ **透镜**（lens）：托板外面一圈同色柔光。滑动时变亮、静止时几乎消失，
 *      这一层负责「液态」。它的透明度跟着**滑动速度**走，越快越亮。
 *   ④ **内容**：图标 + 10sp 标签。两者颜色都是**插值**的：
 *      托板滑到哪，那一格的图标就从灰渐变到种子色 —— 不是到位瞬间跳色。
 *
 * 交互：
 *   · 点一下 → 选中，托板滑过去（400ms，Overshoot 0.9）
 *   · 按住并横向拖动 → 托板跟着手指实时走（无动画，直接跟）
 *   · 松手 → 按位移 + 速度吸附到最近的一格，并且真的切页
 *
 * 旧版是把五个 Button 平铺、选中的那个换一块白玻璃背景：白块太亮、
 * 切换没有过渡、字号还会跟 Button 自带的最小宽度打架。
 */
public final class Dock extends FrameLayout {

    /** 一个目的地要画什么。 */
    public interface Glyph {
        void draw(Canvas c, float cx, float cy, float size, int color, boolean selected);
    }

    public interface OnSelect {
        void onSelect(int idx);
    }

    private final String[] labels;
    private final Glyph[] glyphs;
    private final int count;
    private final Item[] items;
    private final LinearLayout row;

    private int selected = 0;
    private OnSelect onSelect;

    // ---- 托板状态（浮点序号：拖动时可以是 1.7 这种中间值）
    private float pos = 0f;          // 当前托板所在位置（0 ~ count-1）
    private float animFrom, animTo;
    private float animP = 1f;
    private ValueAnimator slideAnim;

    // ---- 拖动
    private boolean dragging;
    private float downX;
    private float dragStartPos;
    private VelocityTracker velocity;

    private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint hairPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint platePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint lensPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path bgPath = new Path();
    private final Path platePath = new Path();
    private final Path lensPath = new Path();
    private final RectF rf = new RectF();
    private final RectF lf = new RectF();

    public static final int BAR_H = 62;
    private static final int ICON_SZ = 25;
    private static final float LABEL_SZ = 10f;

    public Dock(Context c, String[] labels, Glyph[] glyphs) {
        super(c);
        this.labels = labels;
        this.glyphs = glyphs;
        this.count = Math.min(labels == null ? 0 : labels.length,
                glyphs == null ? 0 : glyphs.length);
        items = new Item[count];

        setWillNotDraw(false);
        setClipChildren(false);
        setClipToPadding(false);
        setElevation(Ui.dp(c, 8));

        row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setClipChildren(false);
        row.setClipToPadding(false);
        int pad = Ui.dp(c, 5);
        row.setPadding(pad, pad, pad, pad);
        addView(row, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        for (int i = 0; i < count; i++) {
            final int idx = i;
            Item it = new Item(c, i);
            items[i] = it;
            row.addView(it, new LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.MATCH_PARENT, 1f));
        }

        hairPaint.setStyle(Paint.Style.STROKE);
        hairPaint.setStrokeWidth(Ui.dp(c, 1));
        hairPaint.setColor(0x16FFFFFF);
        bgPaint.setStyle(Paint.Style.FILL);
        platePaint.setStyle(Paint.Style.FILL);
        lensPaint.setStyle(Paint.Style.FILL);

        post(new Runnable() {
            public void run() {
                pos = selected;
                invalidate();
            }
        });
    }

    public void setOnSelect(OnSelect l) {
        onSelect = l;
    }

    public int selected() {
        return selected;
    }

    /**
     * 外部同步高亮（左滑手势、代码切页）。
     *
     * **不回调 onSelect** —— 这个方法的意思是「页面已经变了，你跟上」，
     * 再回调一次就成了 gotoPage → setSelected → gotoPage 的循环。
     * 用户自己点/拖出来的切换走 {@link #commit(int)}，那个才回调。
     */
    public void setSelected(int idx, boolean animate) {
        if (idx < 0 || idx >= count) return;
        selected = idx;
        animateTo(idx, animate && getWidth() > 0);
        for (Item x : items) if (x != null) x.invalidate();
    }

    /** 用户交互选择了某一格：移动托板 + 回调。 */
    private void commit(int idx) {
        if (idx < 0) idx = 0;
        if (idx > count - 1) idx = count - 1;
        boolean changed = selected != idx;
        selected = idx;
        animateTo(idx, getWidth() > 0);
        for (Item x : items) if (x != null) x.invalidate();
        if (changed && onSelect != null) onSelect.onSelect(idx);
    }

    // ---------------------------------------------------------------- 动画

    private void animateTo(int idx, boolean animate) {
        animFrom = pos;
        animTo = idx;
        if (!animate) {
            pos = idx;
            animP = 1f;
            invalidate();
            return;
        }
        if (pos == idx) {
            invalidate();
            return;
        }
        if (slideAnim != null) slideAnim.cancel();
        animP = 0f;
        slideAnim = ValueAnimator.ofFloat(0f, 1f);
        slideAnim.setDuration(400);
        // FlClash 的 spring(duration 400ms, bounce 0.15)
        slideAnim.setInterpolator(new OvershootInterpolator(0.9f));
        slideAnim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            public void onAnimationUpdate(ValueAnimator a) {
                animP = (Float) a.getAnimatedValue();
                pos = animFrom + (animTo - animFrom) * animP;
                invalidate();
                for (Item x : items) if (x != null) x.invalidate();
            }
        });
        slideAnim.start();
    }

    // ---------------------------------------------------------------- 拖动

    /** 每一格的中心 x（含内缩）。 */
    private float centerOf(float idx) {
        float pad = Ui.dp(getContext(), 5);
        float cw = (getWidth() - pad * 2) / Math.max(1, count);
        return pad + cw * (idx + 0.5f);
    }

    private float pitch() {
        float pad = Ui.dp(getContext(), 5);
        return (getWidth() - pad * 2) / Math.max(1, count);
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (count <= 0 || getWidth() <= 0) return super.onTouchEvent(e);

        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = e.getX();
                dragStartPos = pos;
                dragging = false;
                if (velocity == null) velocity = VelocityTracker.obtain();
                velocity.clear();
                velocity.addMovement(e);
                return true;

            case MotionEvent.ACTION_MOVE: {
                if (velocity != null) velocity.addMovement(e);
                float dx = e.getX() - downX;
                if (!dragging && Math.abs(dx) > Ui.dp(getContext(), 6)) {
                    dragging = true;
                    if (slideAnim != null) slideAnim.cancel();
                    // 拖动时就别让父级抢走手势（ListView 横向滚动之类）
                    getParent().requestDisallowInterceptTouchEvent(true);
                }
                if (dragging) {
                    /*
                     * 托板跟着手指走。
                     *
                     * 位置用「手指相对按下点的位移 / 每格宽度」算，而不是用
                     * 绝对坐标除以宽度 —— 这样从一个格子的边缘开始按也不会跳。
                     * 两端夹住，不许拖出边界（FlClash 的 rubber band 就不做了，
                     * 五格的 dock 拖出边界没有意义）。
                     */
                    float p = dragStartPos + dx / pitch();
                    if (p < 0) p = 0;
                    if (p > count - 1) p = count - 1;
                    pos = p;
                    invalidate();
                    for (Item x : items) if (x != null) x.invalidate();
                }
                return true;
            }

            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL: {
                float vx = 0f;
                if (velocity != null) {
                    velocity.addMovement(e);
                    velocity.computeCurrentVelocity(1000);
                    vx = velocity.getXVelocity();
                }
                if (dragging) {
                    /*
                     * 松手吸附。规则和 iOS 一样：
                     *   先按位移取最近的一格，再看速度 —— 往右甩得够快就往右
                     *   多走一格，往左同理。这样快速划一下能跨一格，
                     *   慢慢拖只会就近停住。
                     */
                    int target = Math.round(pos);
                    float fling = pitch() * 0.6f;
                    if (vx > 700 && pos - target > -0.45f) target = Math.min(count - 1, target + 1);
                    else if (vx < -700 && pos - target < 0.45f) target = Math.max(0, target - 1);
                    if (target < 0) target = 0;
                    if (target > count - 1) target = count - 1;

                    dragging = false;
                    commit(target);
                } else {
                    /*
                     * 没拖动 = 点击。落点落在哪一格就选哪一格。
                     *
                     * 用「按下的 x」而不是 UP 的 x —— 手指抬起前可能会有
                     * 几像素的抖动，用抬起的点会误判到隔壁格。
                     */
                    int idx = (int) Math.floor((downX - Ui.dp(getContext(), 5)) / pitch());
                    commit(idx);
                }
                if (velocity != null) {
                    velocity.recycle();
                    velocity = null;
                }
                return true;
            }
            default:
                return true;
        }
    }

    // ---------------------------------------------------------------- 绘制

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        // 底板
        rf.set(0, 0, w, h);
        Squircle.round(bgPath, rf, Math.min(w, h) / 2f, 2f);
        bgPaint.setColor(Palette.CARD);
        canvas.drawPath(bgPath, bgPaint);

        // 顶线（只上半圈；整圈就成了描边）
        canvas.save();
        canvas.clipRect(0, 0, w, h * 0.55f);
        canvas.drawPath(bgPath, hairPaint);
        canvas.restore();

        if (count <= 0) return;
        float d = getResources().getDisplayMetrics().density;
        float pad = Ui.dp(getContext(), 5);
        float cw = (w - pad * 2) / count;
        float vert = Ui.dp(getContext(), 8);

        float x = pad + cw * pos;
        /*
         * 拖动中托板稍微「胖」一点：手指按着的时候视觉上要有反馈，
         * 松手回弹到 1.0。这是 FlClash dock 的 pressGrowth（1/8）。
         */
        float grow = dragging ? cw * 0.04f : 0f;

        // 透镜：一块比托板大一圈的柔光，速度越快越亮
        float speed = Math.abs(pos - animFrom) * 3f;
        if (speed > 1f) speed = 1f;
        float lensAlpha = 0.05f + 0.05f * (dragging ? 1f : speed);
        lf.set(x - 5 * d - grow, vert - 4 * d, x + cw + 5 * d + grow, h - vert + 4 * d);
        Squircle.round(lensPath, lf, (h - vert * 2 + 8 * d) / 2f, 2f);
        lensPaint.setColor(Palette.alpha(Palette.INK, lensAlpha));
        canvas.drawPath(lensPath, lensPaint);

        // 托板
        rf.set(x, vert, x + cw, h - vert);
        Squircle.round(platePath, rf, (h - vert * 2) / 2f, 2f);
        platePaint.setColor(Palette.NAV_PLATTER);
        canvas.drawPath(platePath, platePaint);
    }

    // ---------------------------------------------------------------- 目的地

    private final class Item extends View {
        private final int idx;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        Item(Context c, int idx) {
            super(c);
            this.idx = idx;
            // 触摸全部交给 Dock 自己处理（它要区分点击和拖动）
            setClickable(false);
            setFocusable(false);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeJoin(Paint.Join.ROUND);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) return;

            /*
             * 颜色插值：托板离这一格多近，它就有多"选中"。
             *
             * 这是动效的关键一笔。旧版是「切页之后把选中项字色改掉」，
             * 颜色是阶跃的，位移是连续的，两者不同步，眼睛立刻觉得廉价。
             * 现在托板滑到哪，它下面那一格的图标就渐变到多大 —— 一个数。
             */
            float near = 1f - Math.min(1f, Math.abs(pos - idx));
            near = near * near * (3f - 2f * near);       // smoothstep，过渡更顺

            int color = blend(Palette.INK_DIM, Palette.PRIMARY, near);

            float d = getResources().getDisplayMetrics().density;
            float cx = w / 2f;
            float iconCy = h / 2f - 6 * d;
            float iconSz = ICON_SZ * d * (1f + 0.04f * near);

            if (idx < glyphs.length && glyphs[idx] != null) {
                glyphs[idx].draw(canvas, cx, iconCy, iconSz, color, near > 0.5f);
            }

            p.setStyle(Paint.Style.FILL);
            p.setColor(color);
            p.setTextAlign(Paint.Align.CENTER);
            p.setTextSize(LABEL_SZ * d);
            p.setTypeface(Ui.font(getContext()));
            canvas.drawText(labels[idx], cx, h / 2f + 16 * d, p);
        }

        /** ARGB 线性插值。 */
        private int blend(int a, int b, float t) {
            if (t <= 0f) return a;
            if (t >= 1f) return b;
            int aa = (a >>> 24) & 0xFF, ar = (a >> 16) & 0xFF, ag = (a >> 8) & 0xFF, ab = a & 0xFF;
            int ba = (b >>> 24) & 0xFF, br = (b >> 16) & 0xFF, bg = (b >> 8) & 0xFF, bb = b & 0xFF;
            return (((int) (aa + (ba - aa) * t)) << 24)
                    | (((int) (ar + (br - ar) * t)) << 16)
                    | (((int) (ag + (bg - ag) * t)) << 8)
                    | ((int) (ab + (bb - ab) * t));
        }
    }
}