package com.douyin.im;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * 消息计数（3.2.1 起落盘）。
 *
 * 为什么单独一个类：
 *   以前这几个数只活在 {@link AutoReply} 的实例字段里。AutoReply 是引擎的一部分，
 *   而引擎是**每次启动 App 都重建**的 —— 于是「今日收到 / 今日发出」一重启就归零，
 *   「总计」也跟着归零，根本没法看趋势。用户第 1 条说的就是这个。
 *
 * 现在分两套数：
 *   · 今日 ×2（收到 / 发出）：按「日期戳」存，跨天自动归零
 *   · 累计 ×2：一个单调递增的数，从来不归零（除非用户清空）
 *
 * 写盘策略：**不用每来一条消息就 commit**。
 * 内存里改完标脏，每 30 秒最多刷一次盘，App 退到后台时也会刷。
 * 一条消息一次 commit 在群聊里能把手机写热。
 */
public final class Stats {

    private static final String SP = "douim_stats";

    private static final String K_DAY = "day";          // 今日所属日期 yyyy-MM-dd
    private static final String K_RECV_DAY = "recvDay";
    private static final String K_SENT_DAY = "sentDay";
    private static final String K_RECV_ALL = "recvAll";
    private static final String K_SENT_ALL = "sentAll";
    private static final String K_HOURS = "hours";      // 收到：24 个逗号分隔的数
    private static final String K_SENT_HOURS = "sentHours";  // 发出：24 个逗号分隔的数

    private static final long FLUSH_GAP_MS = 30_000L;

    private static SharedPreferences sp;
    private static String day = "";
    private static long recvDay, sentDay, recvAll, sentAll;
    private static int[] hours = new int[24];
    /** 发出：今天每个小时几条（第 7 条加的；以前只记收到） */
    private static int[] sentHours = new int[24];
    private static boolean dirty;
    private static long lastFlush;

    private Stats() { }

    public static void init(Context c) {
        if (sp != null) return;
        sp = c.getApplicationContext().getSharedPreferences(SP, Context.MODE_PRIVATE);
        day = sp.getString(K_DAY, "");
        recvDay = sp.getLong(K_RECV_DAY, 0L);
        sentDay = sp.getLong(K_SENT_DAY, 0L);
        recvAll = sp.getLong(K_RECV_ALL, 0L);
        sentAll = sp.getLong(K_SENT_ALL, 0L);
        hours = parseHours(sp.getString(K_HOURS, ""));
        sentHours = parseHours(sp.getString(K_SENT_HOURS, ""));
        rollDay();
    }

    /** 跨天：今日那一对归零，累计不动 */
    private static void rollDay() {
        String today = today();
        if (!today.equals(day)) {
            day = today;
            recvDay = 0L;
            sentDay = 0L;
            hours = new int[24];
            sentHours = new int[24];
            dirty = true;
            flush(true);
        }
    }

    private static String today() {
        return new java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
                .format(new java.util.Date());
    }

    // ---------------------------------------------------------------- 记账

    /** 收到一条（别人的消息） */
    public static void onRecv() {
        rollDay();
        recvDay++;
        recvAll++;
        int h = nowHour();
        synchronized (hours) {
            hours[h]++;
        }
        touch();
    }

    /** 发出一条 */
    public static void onSent() {
        rollDay();
        sentDay++;
        sentAll++;
        /*
         * 第 7 条：发出的消息也要记小时分布。
         *
         * 以前这里只加两个计数，不记小时 —— 于是仪表盘那张"今日发出"的
         * 折线根本没有数据可用，只能拿一条假的阶梯曲线糊上去。
         * 现在两套分布各自独立记录，两张图都是真的。
         */
        int h = nowHour();
        synchronized (sentHours) {
            sentHours[h]++;
        }
        touch();
    }

    private static int nowHour() {
        java.util.Calendar c = java.util.Calendar.getInstance();
        int h = c.get(java.util.Calendar.HOUR_OF_DAY);
        return h < 0 || h > 23 ? 0 : h;
    }

    private static void touch() {
        dirty = true;
        long now = System.currentTimeMillis();
        if (now - lastFlush >= FLUSH_GAP_MS) flush(true);
    }

    /** 立刻落盘（退到后台、主动刷新时调）。 */
    public static void flush(boolean force) {
        if (sp == null || (!dirty && !force)) return;
        StringBuilder sb = new StringBuilder();
        synchronized (hours) {
            for (int i = 0; i < hours.length; i++) {
                if (i > 0) sb.append(',');
                sb.append(hours[i]);
            }
        }
        StringBuilder sb2 = new StringBuilder();
        synchronized (sentHours) {
            for (int i = 0; i < sentHours.length; i++) {
                if (i > 0) sb2.append(',');
                sb2.append(sentHours[i]);
            }
        }
        sp.edit()
                .putString(K_DAY, day)
                .putLong(K_RECV_DAY, recvDay)
                .putLong(K_SENT_DAY, sentDay)
                .putLong(K_RECV_ALL, recvAll)
                .putLong(K_SENT_ALL, sentAll)
                .putString(K_HOURS, sb.toString())
                .putString(K_SENT_HOURS, sb2.toString())
                .apply();
        dirty = false;
        lastFlush = System.currentTimeMillis();
    }

    // ---------------------------------------------------------------- 读

    public static long recvToday() {
        rollDay();
        return recvDay;
    }

    public static long sentToday() {
        rollDay();
        return sentDay;
    }

    public static long recvTotal() {
        return recvAll;
    }

    public static long sentTotal() {
        return sentAll;
    }

    /** 今天 0~23 点各收到多少条（副本） */
    public static int[] hours() {
        rollDay();
        synchronized (hours) {
            return hours.clone();
        }
    }

    /** 今天 0~23 点各发出多少条（副本，第 7 条） */
    public static int[] sentHours() {
        rollDay();
        synchronized (sentHours) {
            return sentHours.clone();
        }
    }

    /** 清空所有计数（设置页的「清空统计」用）。 */
    public static void clear() {
        recvDay = 0L;
        sentDay = 0L;
        recvAll = 0L;
        sentAll = 0L;
        synchronized (hours) {
            hours = new int[24];
        }
        synchronized (sentHours) {
            sentHours = new int[24];
        }
        dirty = true;
        flush(true);
    }

    private static int[] parseHours(String s) {
        int[] out = new int[24];
        if (s == null || s.isEmpty()) return out;
        String[] parts = s.split(",");
        for (int i = 0; i < out.length && i < parts.length; i++) {
            try {
                out[i] = Integer.parseInt(parts[i].trim());
            } catch (Throwable ignored) { }
        }
        return out;
    }
}
