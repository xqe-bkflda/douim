package com.douyin.im;

import android.content.Context;
import android.util.AttributeSet;
import android.widget.ScrollView;

/**
 * 有最大高度上限的 ScrollView。
 *
 * 安卓没有现成的 maxHeight，而弹窗里这层滚动区很需要它：
 *
 * - 内容短（「改昵称」这种）时，高度跟着内容走，弹窗就是一个紧凑的小卡片；
 * - 内容长（完整 JSON、消息详情）时，高度卡在上限，多出来的在框里滚，
 *   标题和底部按钮都不会被挤出屏幕（用户 m03733 图一图二图三）。
 *
 * 上限用屏高的比例算 —— 不同机器上留白比例一致，不会在小屏上把按钮挤没。
 */
public class MaxScroll extends ScrollView {

    /** 占屏幕高度的比例，0.62 给标题、内边距和底部按钮留出余量 */
    private static final float RATIO = 0.62f;

    /** 额外的最大高度（px），0 表示用默认比例 */
    private int maxPx = 0;

    public MaxScroll(Context c) {
        super(c);
    }

    public MaxScroll(Context c, AttributeSet a) {
        super(c, a);
    }

    public MaxScroll(Context c, AttributeSet a, int def) {
        super(c, a, def);
    }

    /** 手动指定上限（px）。传 0 恢复按屏高比例计算。 */
    public void setMaxHeight(int px) {
        maxPx = px;
        requestLayout();
    }

    private int limit() {
        if (maxPx > 0) return maxPx;
        return (int) (getResources().getDisplayMetrics().heightPixels * RATIO);
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int lim = limit();
        int size = MeasureSpec.getSize(heightMeasureSpec);
        if (size > lim) size = lim;
        super.onMeasure(widthMeasureSpec,
                MeasureSpec.makeMeasureSpec(size, MeasureSpec.AT_MOST));
    }
}
