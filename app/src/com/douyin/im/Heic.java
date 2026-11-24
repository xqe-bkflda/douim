package com.douyin.im;

/**
 * HEIC / HEIF 解码兜底。
 *
 * 抖音私信「原图」是 HEIC（`ftyp heic`，README 实测 720×1600），
 * 而聊天里其它尺寸是 WebP。BitmapFactory 从 **API 28** 才开始认 HEIF，
 * 所以这里分三层：
 *
 *   ① API 28+：BitmapFactory / ImageDecoder 直接能吃，交给调用方先试；
 *   ② 本类：再试一次不带采样的 BitmapFactory（有些 ROM 的 HEIF 解码器
 *      遇到 inSampleSize 就返回 null，去掉就成）；
 *   ③ 还不行返回 null —— 调用方会退回 large（WebP）那一路，
 *      大图照样能看，只是不是原始像素。
 *
 * 刻意不在这里塞一个几百 KB 的软解器：这个工程只依赖 android.jar，
 * 引不了 libheif，硬写 HEVC 解码器得不偿失。
 */
final class Heic {

    private Heic() { }

    static android.graphics.Bitmap decode(byte[] raw, int maxSide) {
        if (raw == null || raw.length == 0) return null;

        // ② 不带任何 Options 的裸解
        try {
            android.graphics.Bitmap b = android.graphics.BitmapFactory.decodeByteArray(raw, 0, raw.length);
            if (b != null) return scaleDown(b, maxSide);
        } catch (Throwable ignored) { }

        // API 28+ 的 ImageDecoder（对部分 HEIF 变体比 BitmapFactory 宽容）
        if (android.os.Build.VERSION.SDK_INT >= 28) {
            try {
                android.graphics.Bitmap b = android.graphics.ImageDecoder.decodeBitmap(
                        android.graphics.ImageDecoder.createSource(
                                java.nio.ByteBuffer.wrap(raw)),
                        new android.graphics.ImageDecoder.OnHeaderDecodedListener() {
                            public void onHeaderDecoded(android.graphics.ImageDecoder src,
                                                        android.graphics.ImageDecoder.ImageInfo info,
                                                        android.graphics.ImageDecoder.Source s) {
                                src.setAllocator(android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE);
                            }
                        });
                if (b != null) return scaleDown(b, maxSide);
            } catch (Throwable ignored) { }
        }
        return null;
    }

    /** 解出来才发现太大（HEIC 常见 4000×3000）就在内存里缩一次。 */
    private static android.graphics.Bitmap scaleDown(android.graphics.Bitmap b, int maxSide) {
        if (b == null || maxSide <= 0) return b;
        int w = b.getWidth(), h = b.getHeight();
        int big = Math.max(w, h);
        if (big <= maxSide) return b;
        float k = (float) maxSide / big;
        android.graphics.Bitmap s = android.graphics.Bitmap.createScaledBitmap(
                b, Math.max(1, Math.round(w * k)), Math.max(1, Math.round(h * k)), true);
        if (s != b) b.recycle();
        return s;
    }
}
