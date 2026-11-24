package com.douyin.im;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.view.View;

/**
 * 窗口底板：整个 App 的「极光」背景，也是所有玻璃取样的来源。
 *
 * 低分辨率位图放大铺满，天然柔和；玻璃层按自己位置从同一张图取样，
 * 所以滑动时透出来的光影是连续的。
 */
public final class AuroraView extends View {

    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
    private final Rect dst = new Rect();
    private Bitmap bmp;

    public AuroraView(Context c) {
        super(c);
        setLayerType(LAYER_TYPE_NONE, null);
        bmp = Glass.backdrop();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;
        if (bmp == null) bmp = Glass.backdrop();
        dst.set(0, 0, w, h);
        canvas.drawBitmap(bmp, null, dst, paint);
    }

    /** 换主题（设置页切强调色）时重新取底板。 */
    public void refresh() {
        bmp = Glass.backdrop();
        invalidate();
    }
}
