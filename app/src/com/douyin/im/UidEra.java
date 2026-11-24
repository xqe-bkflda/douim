package com.douyin.im;

/**
 * 用 uid（+ short_id）反推抖音账号的注册时间。
 *
 * 这一套是从 519 个真实样本上标定出来的（README17 / README19 / uid_era.py），
 * 三把尺子的可信度差别极大，必须分开对待：
 *
 *   1. 19 位 uid —— 注册秒 = uid >> 32，**精确到秒**，22/22 验证通过。
 *      这套编码 2024-08-29 才启用，低 32 位是纯随机的 worker/seq，没有信息。
 *      约 2038 年会溢出 int64，到时候得换算法。
 *
 *   2. uid 位数 / 号段 —— 只能给年代区间，误差 ±3 年。
 *      14/15/16 位其实是同一条连续发号线，跨位数无缝。
 *
 *   3. short_id 量级 —— 单独用毫无意义（R²=0.0078），但能当上界交叉验证：
 *      桶内「最早一条作品」的日期就是「这个号在那一刻已经存在」的证据，
 *      所以能拿它把区间的右端往回收。
 *
 * 明确做不到的事（都实测否证过，别再试）：
 *   ✗ 同一位数内比 uid 大小定先后 —— 一致率 48.2%，等于抛硬币
 *   ✗ 用 short_id 算具体日期 —— 回归 R²=0.0078
 *   ✗ 16 位及以下反解时间戳 —— 52 个位窗口 × 7 种宽度全零命中
 *
 * 老号想拿精确时间只有一条路：profile/self 的 register_time（必须本人 cookie），
 * 或者 privacy/info/query?catalog_type=REGISTER_TIME（只认自己，接口会忽略 user_id）。
 * 别人的号拿不到，只能估。
 *
 * 界面文案（用户 m02557 第 9 条）：估算一律显示成「20xx~20xx」，
 * 不写「不晚于 xx 时间」那种绕弯的话。
 */
public final class UidEra {

    private UidEra() { }

    /** 推断结果。exact=true 时 regSec 有效；否则看 [loYear, hiYear]。 */
    public static final class Info {
        /** 秒级精确（只可能来自 19 位 uid 或服务端 register_time） */
        public boolean exact;
        /** exact 时的注册秒 */
        public long regSec;
        /** 年代区间（年） */
        public int loYear = 0;
        public int hiYear = 0;
        /** 一句话说明精度，写日志用 */
        public String note = "";

        /** 界面上显示的整行文字 */
        public String text() {
            if (exact && regSec > 0) {
                String d = MainActivity.fmtDay(regSec);
                return d.length() >= 10 ? d : String.valueOf(regSec);
            }
            if (loYear <= 0) return "（推算不出）";
            if (hiYear <= 0 || hiYear <= loYear) return loYear + " 年前后注册";
            return loYear + "~" + hiYear + " 年注册";
        }
    }

    /**
     * 号段表。字段依次是：位长 / 最小值 / 最大值 / 年代左端 / 年代右端。
     *
     * 右端来自「样本内最早那条作品」，所以对 14/15/16 位是高估的 ——
     * 16 位段已用真实账号（1428992248785912，register_time=1553135293）锚定到 2019。
     */
    private static final Object[][] BANDS = {
            {10, 3045890661L, 9999999999L, 2017, 2020},
            {11, 11974680533L, 99716559273L, 2016, 2019},
            {12, 100036960611L, 111288602429L, 2018, 2019},
            {14, 21617530639355L, 97231888722780L, 2019, 2021},
            {15, 108196356437687L, 997966431655021L, 2019, 2021},
            {16, 1012019528207101L, 4498821058143928L, 2019, 2022},
    };

    /**
     * short_id 桶（README19）：区间上界 → 这个桶里「最早一条作品」的年份。
     * 它不是注册时间，但「有作品」意味着号已经存在，所以能当注册时间的右端。
     */
    private static final long[] SHORT_EDGE = {
            10_000_000L, 100_000_000L, 1_000_000_000L, 10_000_000_000L, 100_000_000_000L
    };
    private static final int[] SHORT_YEAR = {2022, 2018, 2018, 2019, 2021};

    /** 19 位时间戳方案的合理区间（2020-05 ~ 2030-03），超出就认为不是这套编码 */
    private static final long SEC_LO = 1580000000L;
    private static final long SEC_HI = 1900000000L;

    public static Info of(long uid) {
        return of(uid, 0L);
    }

    /**
     * @param shortId 会话里的 short_id，拿不到就传 0（只靠 uid 号段）
     */
    public static Info of(long uid, long shortId) {
        Info out = new Info();
        if (uid <= 0) return out;
        int digits = String.valueOf(uid).length();

        // ── 尺子 1：19 位，秒级精确 ──────────────────────
        if (digits == 19) {
            long reg = uid >>> 32;
            if (reg > SEC_LO && reg < SEC_HI) {
                out.exact = true;
                out.regSec = reg;
                out.note = "19 位 uid 自带时间戳，误差 0";
                return out;
            }
            // 19 位但解出来不合理：这套编码 2024-08-29 才有
            out.loYear = 2024;
            out.hiYear = 0;
            out.note = "19 位但时间戳解出来不合理，按号段估";
            return out;
        }

        // ── 尺子 2：号段 ─────────────────────────────────
        for (Object[] b : BANDS) {
            long lo = ((Long) b[1]).longValue();
            long hi = ((Long) b[2]).longValue();
            if (uid >= lo && uid <= hi) {
                out.loYear = ((Integer) b[3]).intValue();
                out.hiYear = ((Integer) b[4]).intValue();
                out.note = "按 " + b[0] + " 位号段估，误差 ±3 年";
                break;
            }
        }
        if (out.loYear == 0) {
            if (digits <= 10) {
                out.loYear = 2016; out.hiYear = 2020;
                out.note = "位数极小，样本少，只能粗判";
            } else if (digits == 13) {
                out.loYear = 2013; out.hiYear = 2016;
                out.note = "13 位号段样本为空，纯按位数递推";
            } else if (digits == 17 || digits == 18) {
                out.loYear = 2022; out.hiYear = 2024;
                out.note = "17/18 位不在实测号段内，按前后递推";
            } else if (digits >= 19) {
                out.loYear = 2024; out.hiYear = 0;
                out.note = "超出实测号段";
            } else {
                out.note = digits + " 位，不在已知号段";
                return out;
            }
        }

        // ── 尺子 3：short_id 交叉验证（只收右端，不收左端） ──────
        /*
         * short_id 是全局注册序号，量级只说明「大概哪个年代」。
         * 但它能给出一个硬事实：这个桶里最早的作品出现在某年，
         * 意味着号在那年就已经存在 —— 所以注册年份不可能晚于那一年。
         * 只在区间有交集时收窄；收窄后比左端还小就说明两把尺子矛盾，
         * 那就不动（宁可宽一点，也不给个不可能的数）。
         */
        if (shortId > 0 && out.hiYear > 0) {
            int boundYear = 0;
            for (int i = 0; i < SHORT_EDGE.length; i++) {
                if (shortId < SHORT_EDGE[i]) {
                    boundYear = SHORT_YEAR[i];
                    break;
                }
            }
            if (boundYear > 0 && boundYear >= out.loYear && boundYear < out.hiYear) {
                out.hiYear = boundYear;
                out.note = out.note + "；short_id 交叉验证收到 " + boundYear;
            }
        }
        return out;
    }

    /**
     * 组合判断：服务端给的 register_time 最可信，拿不到才用 uid 推。
     * ConvInfo 的私聊资料卡直接调这个。
     */
    public static Info best(long uid, long serverRegSec) {
        return best(uid, 0L, serverRegSec);
    }

    public static Info best(long uid, long shortId, long serverRegSec) {
        if (serverRegSec > 0) {
            Info out = new Info();
            out.exact = true;
            out.regSec = serverRegSec;
            out.note = "服务端返回";
            return out;
        }
        return of(uid, shortId);
    }
}
