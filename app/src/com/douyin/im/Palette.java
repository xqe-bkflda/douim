package com.douyin.im;

/**
 * 设计令牌（3.2.0 起）：照 FlClash / prism_ui 那套「表面四级 + 单一种子色」重写。
 *
 * 旧版的思路是「液态玻璃」——取样背景、放大折射、棱边高光、极光底板。
 * 那套东西的问题是：整屏都是半透明玻璃叠玻璃，谁也压不住谁，深色下还发灰。
 *
 * 新版只有两条规则：
 *   ① 层次靠「亮一档」，不靠描边、不靠阴影、不靠半透明。
 *      页面是 page，卡片是 card，卡片里的小块是 block，块里的小槽是 inset。
 *      深色只往上加亮，绝不往下降 —— 降一档会被眼睛读成「洞」。
 *   ② 颜色只出现在「选中 / 开启 / 出错 / 唯一主操作」。
 *      表面一律近灰（彩度压到最低），所以选中的那一块才跳出来。
 *
 * 所有数值都在这里，改主题就改这一个文件。
 */
public final class Palette {

    private Palette() { }

    // ---------------------------------------------------------------- 表面

    /*
     * 蓝色系的深色主题（3.2.1）。
     *
     * 之前是一套中性的近黑灰：page #0A0A0C、card #1C1D21。技术上没问题，
     * 但整屏读下来是"黑"，不是"深色"—— 用户的原话就是「背景太黑了」。
     *
     * 现在照 FlClash 的做法：让色相进来，但彩度压得很低。
     * FlClash 的 surface 不是纯灰，是种子色（蓝）的色相 + chroma≈3 的一层雾。
     * 所以这里每一档都带一点点蓝（B 比 R 高 10~20），层级靠亮度差拉开：
     *
     *   page   #0E1621  ← 比黑亮一档，蓝味最重（面积最大，太蓝会腻）
     *   card   #16212E  ← 卡片浮起来
     *   block  #1E2B3A  ← 卡里的小块
     *   inset  #283748  ← 块里的小槽
     *
     * 亮度差保持在 8~12，比旧版的 6~7 拉开了一点 —— 深色下差太小就糊成一片。
     */
    public static final int PAGE = 0xFF0E1621;
    public static final int CARD = 0xFF16212E;
    public static final int BLOCK = 0xFF1E2B3A;
    public static final int INSET = 0xFF283748;
    /** 弹层：比卡片再亮一点 */
    public static final int FLOATING = 0xFF1C2836;
    /** dock 里的选中托板：比 dock 再亮一档 */
    public static final int NAV_PLATTER = 0xFF2B3B4F;

    // ---------------------------------------------------------------- 文字

    /** 标题 / 数值 */
    public static final int INK = 0xFFF2F6FB;
    /** 标签 / 次级说明 */
    public static final int INK_DIM = 0xFF9FB0C4;
    /** 更弱的提示 */
    public static final int INK_FAINT = 0xFF7A8CA3;
    /** 分隔线：白 12% */
    public static final int HAIRLINE = 0x1FFFFFFF;

    // ---------------------------------------------------------------- 强调色

    /** 种子色：比 systemBlue 亮一档，在蓝底上才跳得出来 */
    public static final int PRIMARY = 0xFF3B9EFF;
    /** 主色上的字 */
    public static final int ON_PRIMARY = 0xFFFFFFFF;
    /** 主色的暗底容器 */
    public static final int PRIMARY_SOFT = 0xFF16324F;

    /** 正常 / 运行中 */
    public static final int OK = 0xFF3DDC84;
    public static final int OK_SOFT = 0xFF133A26;
    public static final int ON_OK_SOFT = 0xFFB6F5CE;

    /** 警告 / 半运行 */
    public static final int WARN = 0xFFFFB020;
    public static final int WARN_SOFT = 0xFF3D2A0A;
    public static final int ON_WARN_SOFT = 0xFFFFDFA8;

    /** 出错 / 断线 */
    public static final int ERROR = 0xFFFF5A4E;
    public static final int ERROR_SOFT = 0xFF3D1917;
    public static final int ON_ERROR_SOFT = 0xFFFFC0BA;

    /** 品牌红：只在头像、抖音相关内容上用，不当主色 */
    public static final int BRAND = 0xFFFE2C55;

    /** 气泡：自己 = 蓝（主色系），对方 = 深蓝灰（和卡片同族但更实） */
    public static final int BUBBLE_ME = 0xFF1F5FA8;
    public static final int BUBBLE_OTHER = 0xFF243444;

    // ---------------------------------------------------------------- 字号（sp）

    /** 仪表盘大数字 */
    public static final float T_DISPLAY = 34f;
    /** 页标题 */
    public static final float T_PAGE = 24f;
    /** 三级标题（卡片里的小标题） */
    public static final float T_TITLE3 = 20f;
    /** 行标题 */
    public static final float T_HEADLINE = 17f;
    /** 正文 */
    public static final float T_BODY = 15f;
    /** 脚注：卡片头、次要值 */
    public static final float T_FOOT = 13f;
    /** 说明 */
    public static final float T_CAPTION = 12f;
    /** 最小标记 */
    public static final float T_TINY = 11f;

    // ---------------------------------------------------------------- 圆角（dp）

    public static final int R_XS = 4;
    public static final int R_SM = 8;
    public static final int R_MD = 16;
    public static final int R_LG = 20;
    public static final int R_XL = 24;
    public static final int R_XXL = 28;
    /** 仪表盘卡片：比任何其它面都圆，是这一版的招牌 */
    public static final int R_CARD = 30;
    /** 弹窗 */
    public static final int R_ALERT = 34;
    /** 胶囊：按高度取一半 */
    public static final int R_FULL = 1000;

    /** 超椭圆指数：2 = 正圆角，越大越方。4 接近 iOS 连续圆角的手感。 */
    public static final float SQUIRCLE = 3.6f;

    // ---------------------------------------------------------------- 间距（dp）

    public static final int PAD_PAGE = 18;
    public static final int PAD_CARD_H = 20;
    public static final int PAD_CARD_V = 18;
    public static final int GAP_CARD = 12;

    /** 圆角按最短边收，避免 34dp 的圆角落在 40dp 高的按钮上变成一个圆 */
    public static int fit(int shortestDp) {
        int limit = shortestDp / 3;
        if (limit >= R_XXL) return R_XXL;
        if (limit >= R_XL) return R_XL;
        if (limit >= R_LG) return R_LG;
        if (limit >= R_MD) return R_MD;
        if (limit >= R_SM) return R_SM;
        if (limit >= R_XS) return R_XS;
        return 0;
    }

    /** 按透明度取一个色（保留 RGB） */
    public static int alpha(int color, float a) {
        int v = (int) (a * 255f + 0.5f);
        if (v < 0) v = 0;
        if (v > 255) v = 255;
        return (color & 0x00FFFFFF) | (v << 24);
    }
}