package com.douyin.im;

import android.animation.ValueAnimator;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.DecelerateInterpolator;

/**
 * 按下反馈（照 FlClash 的 PressLook.ink 抄的）。
 *
 * 旧版是「scale 0.94 + alpha 0.85」—— 整块缩小再弹回来。那是「卡片被手指
 * 按进屏幕」的动效，适合游戏和广告位，不适合系统控件：一屏十几个可点元素
 * 每个都在抖，读起来就是廉价。
 *
 * 新版的规则只有一条：**什么都不缩放**，只在按住的这段时间铺一层 10% 的
 * 字色；手指抬起、或者被别的控件抢走手势，就淡出。
 *
 * 实现用 {@link View#getOverlay()}：overlay 里的 Drawable 会被自动铺成
 * 宿主 View 的尺寸，不参与测量、不吃触摸、跟着 View 一起滚 —— 而且不会
 * 像 setForeground 那样在 API 21 上只对 FrameLayout 生效。
 */
public final class Press {

    private Press() { }

    /** 按住时的透明度：10% 是 Material 的状态层，也是 FlClash 用的值。 */
    static final float INK = 0.10f;
    private static final long IN_MS = 200;
    private static final long OUT_MS = 200;

    /**
     * 给任意 View 加墨色状态层（按圆角裁切）。
     *
     * @param v   目标控件
     * @param ink 墨色：一般传控件自身的字色（深色底上传白）
     */
    public static void bindInk(View v, int ink) {
        bindInk(v, ink, true);
    }

    /**
     * @param round true = 按控件圆角裁（默认）；false = 铺成方块
     *              （给已经自己裁过的容器，比如 ListView 的行）
     */
    public static void bindInk(final View v, final int ink, final boolean round) {
        if (v == null) return;
        final InkLayer layer = new InkLayer(ink, round);
        if (v.getOverlay() == null) return;
        v.getOverlay().add(layer);

        v.setOnTouchListener(new View.OnTouchListener() {
            public boolean onTouch(View view, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        layer.to(INK, IN_MS);
                        break;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        layer.to(0f, OUT_MS);
                        break;
                    default:
                        break;
                }
                return false;    // 不吃事件，click 照常派发
            }
        });
        v.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            public void onViewAttachedToWindow(View view) { }
            public void onViewDetachedFromWindow(View view) { layer.to(0f, 0); }
        });
    }

    /**
     * 按钮的按下反馈：淡到 75%，不铺墨（FlClash 里叫 Tint）。
     *
     * 按钮自己已经有底色，再铺一层墨会看不出"被按了"；整块淡下去
     * 才是 iOS 27 的按钮手感。
     */
    public static void bindTint(final View v) {
        if (v == null) return;
        v.setOnTouchListener(new View.OnTouchListener() {
            public boolean onTouch(View view, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        view.animate().alpha(0.75f)
                                .setDuration(90)
                                .setInterpolator(new DecelerateInterpolator())
                                .start();
                        break;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        view.animate().alpha(1f).setDuration(220).start();
                        break;
                    default:
                        break;
                }
                return false;
            }
        });
    }

    // ---------------------------------------------------------------- 墨层

    /** 一块跟着 View 走的半透明色层。 */
    static final class InkLayer extends Drawable {

        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final RectF rf = new RectF();
        private final boolean round;
        private final int color;

        private ValueAnimator anim;
        private float level;

        InkLayer(int ink, boolean round) {
            this.color = ink;
            this.round = round;
            paint.setStyle(Paint.Style.FILL);
        }

        void to(float target, long ms) {
            if (anim != null) anim.cancel();
            if (ms <= 0) {
                level = target;
                invalidateSelf();
                return;
            }
            anim = ValueAnimator.ofFloat(level, target);
            anim.setDuration(ms);
            anim.setInterpolator(new DecelerateInterpolator());
            anim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                public void onAnimationUpdate(ValueAnimator a) {
                    level = (Float) a.getAnimatedValue();
                    invalidateSelf();
                }
            });
            anim.start();
        }

        @Override
        public void draw(Canvas canvas) {
            if (level <= 0.002f) return;
            Rect b = getBounds();
            if (b.width() <= 0 || b.height() <= 0) return;
            paint.setColor(color);
            paint.setAlpha((int) (255 * level));
            if (round) {
                rf.set(b);
                /*
                 * 按半径用短边的一半 —— 这里不知道宿主的圆角是多少，
                 * 用一半等于「按胶囊处理」。对卡片来说略"圆"了一点，
                 * 但状态层只要 200ms，而且只在按下时可见，看不出来。
                 * 想要精确圆角就用 bindInk(v, ink, false) 走方块。
                 */
                Squircle.round(path, rf, Math.min(b.width(), b.height()) / 2f, 2f);
                canvas.drawPath(path, paint);
            } else {
                canvas.drawRect(b, paint);
            }
        }

        @Override
        public void setAlpha(int alpha) { }

        @Override
        public void setColorFilter(ColorFilter cf) { }

        @Override
        public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
}