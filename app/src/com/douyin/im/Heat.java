package com.douyin.im;

/**
 * 群聊消息节律：按天写文件记录，交给 AI 总结出「每个小时的倍率」。
 *
 * 用户 m08057 的要求（原文）：
 *   「每次收到消息就记录这条消息的时间，把记录写进文件，然后第二天就换一个文件继续记录
 *    （如果今天是工作日(排除周五)，就记录到周6早上……只要是周六用户打开了APP，就自动交给ai，
 *     让ai总结空闲时段和冷清时段和热闹时段，然后只要在ai给的时段，就自动把我们现在的智能限速
 *     每轮的时间乘ai总结的倍率(那些1.5，2.5，4都要乘(可以让ai输出0.几的倍率))，
 *     如果今天是周末或者周五，就自动记录，周一早上再由ai总结(工作日和周末的智能限速的时段不能一样)」
 *
 * 所以这里做三件事：
 *   ① 记录：每收到一条**别人的群消息**，把「当前小时」追加到今天的文件里。
 *      文件按天分：&lt;filesDir&gt;/heat/heat-2026-11-21.log，一行一个 0~23 的数字。
 *      这样一天的记录只有几百字节到几十 KB，比 SharedPreferences 里的 168 个桶
 *      更能反映「这周到底几点热闹」，也方便直接丢给模型看。
 *   ② 归档：一周分两批 —— 周一到周四算「工作日」，周五到周日算「周末」。
 *      周六打开 App 就把工作日那批交给 AI；周一打开 App 就把周末那批交给 AI。
 *   ③ 应用：AI 回 24 个倍率（可以小于 1），当前小时取哪一个就乘到轮询间隔上。
 *
 * 倍率语义：&lt; 1 = 这个时段热闹，探得勤；&gt; 1 = 冷清，探得慢。
 * AI 没给过 / 数据太少 / 倍率非法 → 一律按 1.0，行为跟以前一样。
 */
public final class Heat {

    /** 倍率的合法区间，AI 输出离谱时夹住（0.3 = 快三倍，3.0 = 慢三倍） */
    private static final double MULT_MIN = 0.3;
    private static final double MULT_MAX = 3.0;

    private static final String KEY_WD = "heatMultWD";       // 24 个逗号分隔的数
    private static final String KEY_WE = "heatMultWE";
    private static final String KEY_WD_AT = "heatWDAt";      // 上次总结时间
    private static final String KEY_WE_AT = "heatWEAt";
    private static final String KEY_NOTE = "heatNote";
    private static final String KEY_NOTE_AT = "heatNoteAt";

    /** 记录保留多少天（超过就删最老的，避免无限长） */
    private static final int KEEP_DAYS = 21;

    private static final float[] multWD = new float[24];
    private static final float[] multWE = new float[24];
    private static boolean loaded = false;

    /** 还没落盘的行（攒够 40 条或隔 20 秒写一次，减少 IO） */
    private static final StringBuilder buf = new StringBuilder();
    private static long lastFlush = 0L;

    private Heat() { }

    // ==================== 记录 ====================

    /**
     * 记一条消息。只有**别人的群消息**才进节律 ——
     * 单聊本来就该秒回，混进来会把「深夜有人私聊」误判成群里热闹。
     */
    public static void hit(boolean group) {
        if (!group) return;
        int hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY);
        synchronized (buf) {
            buf.append((char) ('0' + hour / 10)).append((char) ('0' + hour % 10)).append('\n');
            long now = System.currentTimeMillis();
            if (buf.length() > 40 * 3 || now - lastFlush > 20000L) {
                flushLocked();
            }
        }
    }

    /** 把缓冲写进今天的文件（进程退出前也调一次） */
    public static void flush() {
        synchronized (buf) {
            flushLocked();
        }
    }

    private static void flushLocked() {
        if (buf.length() == 0) return;
        try {
            java.io.File f = todayFile();
            java.io.FileWriter w = new java.io.FileWriter(f, true);
            try {
                w.write(buf.toString());
            } finally {
                w.close();
            }
            buf.setLength(0);
            lastFlush = System.currentTimeMillis();
        } catch (Throwable ignored) {
            // 写不进去就算了，别影响代聊主流程
        }
    }

    /** 记录目录：应用私有目录，不需要任何权限 */
    public static java.io.File dir() {
        android.content.Context c = AppCtx.get();
        java.io.File d = new java.io.File(c.getFilesDir(), "heat");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    public static java.io.File todayFile() {
        return new java.io.File(dir(), "heat-" + day(0) + ".log");
    }

    /** offset 天前的日期串（0 = 今天，-1 = 昨天） */
    private static String day(int offset) {
        java.util.Calendar c = java.util.Calendar.getInstance();
        c.add(java.util.Calendar.DAY_OF_MONTH, offset);
        return new java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(c.getTime());
    }

    /** 目录里现有的记录文件，按日期升序 */
    public static java.util.List<java.io.File> files() {
        java.util.List<java.io.File> out = new java.util.ArrayList<java.io.File>();
        java.io.File[] all = dir().listFiles();
        if (all == null) return out;
        for (java.io.File f : all) {
            if (f.isFile() && f.getName().startsWith("heat-") && f.getName().endsWith(".log")) {
                out.add(f);
            }
        }
        java.util.Collections.sort(out, new java.util.Comparator<java.io.File>() {
            public int compare(java.io.File a, java.io.File b) {
                return a.getName().compareTo(b.getName());
            }
        });
        return out;
    }

    /** 删掉超过 KEEP_DAYS 天的文件 */
    public static void prune() {
        java.util.List<java.io.File> fs = files();
        int drop = fs.size() - KEEP_DAYS;
        for (int i = 0; i < drop; i++) {
            try { fs.get(i).delete(); } catch (Throwable ignored) { }
        }
    }

    // ==================== 读文件统计 ====================

    /** 读一个文件，返回 24 个桶 */
    private static int[] readFile(java.io.File f) {
        int[] h = new int[24];
        try {
            java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader(f));
            try {
                String line;
                while ((line = r.readLine()) != null) {
                    line = line.trim();
                    if (line.isEmpty()) continue;
                    try {
                        int v = Integer.parseInt(line);
                        if (v >= 0 && v < 24) h[v]++;
                    } catch (Throwable ignored) { }
                }
            } finally {
                r.close();
            }
        } catch (Throwable ignored) { }
        return h;
    }

    /** 某一天属于「工作日批」还是「周末批」：周一到周四 = 工作日，周五到周日 = 周末 */
    private static boolean isWorkdayBatch(java.util.Calendar c) {
        int dow = (c.get(java.util.Calendar.DAY_OF_WEEK) + 5) % 7;   // 周一 = 0
        return dow <= 3;
    }

    /**
     * 把某一批记录汇总成 24 个桶。
     *
     * @param workday true = 工作日批（周一到周四的文件），false = 周末批（周五到周日）
     */
    public static int[] batch(boolean workday) {
        int[] sum = new int[24];
        java.util.List<java.io.File> fs = files();
        for (java.io.File f : fs) {
            String name = f.getName();
            if (name.length() < 16) continue;      // heat-2026-11-21.log
            String ds = name.substring(5, 15);
            java.util.Calendar c = java.util.Calendar.getInstance();
            try {
                java.util.Date d = new java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).parse(ds);
                if (d == null) continue;
                c.setTime(d);
            } catch (Throwable ignored) {
                continue;
            }
            if (isWorkdayBatch(c) == workday) {
                int[] one = readFile(f);
                for (int i = 0; i < 24; i++) sum[i] += one[i];
            }
        }
        return sum;
    }

    // ==================== 什么时候该总结 ====================

    /**
     * 现在该不该交给 AI 总结。
     *
     * @return "" = 不用；"workday" = 该总结工作日那批；"weekend" = 该总结周末那批
     *
     * 规则（用户原话）：
     *   · 周一到周四的记录 → 周六早上打开 App 时总结；
     *   · 周五到周日的记录 → 周一早上打开 App 时总结。
     * 判定用「上一次总结时间」和「本批起点」比：本批起点之后没总结过就 pending。
     */
    public static String pending() {
        ensure();
        java.util.Calendar c = java.util.Calendar.getInstance();
        int dow = (c.get(java.util.Calendar.DAY_OF_WEEK) + 5) % 7;   // 周一 = 0
        android.content.SharedPreferences sp = AppState.sp();
        if (sp == null) return "";

        // 周六(5) / 周日(6)：工作日批该总结了
        if (dow == 5 || dow == 6) {
            long last = sp.getLong(KEY_WD_AT, 0L);
            long start = weekStart(c, dow);      // 本周一 00:00
            if (last < start && hasData(true)) return "workday";
        }
        // 周一(0)：周末批该总结了（上周五到本周日）
        if (dow == 0) {
            long last = sp.getLong(KEY_WE_AT, 0L);
            long start = weekStart(c, 7);        // 上周一 00:00，足够覆盖上周五
            if (last < start && hasData(false)) return "weekend";
        }
        return "";
    }

    /** 取「本周一 00:00」的毫秒（今天是周几用 dow 传，0=周一） */
    private static long weekStart(java.util.Calendar now, int dow) {
        java.util.Calendar c = (java.util.Calendar) now.clone();
        c.add(java.util.Calendar.DAY_OF_MONTH, -dow);
        c.set(java.util.Calendar.HOUR_OF_DAY, 0);
        c.set(java.util.Calendar.MINUTE, 0);
        c.set(java.util.Calendar.SECOND, 0);
        c.set(java.util.Calendar.MILLISECOND, 0);
        return c.getTimeInMillis();
    }

    private static boolean hasData(boolean workday) {
        int[] b = batch(workday);
        int t = 0;
        for (int i = 0; i < 24; i++) t += b[i];
        return t >= 20;      // 太少就别麻烦模型了
    }

    // ==================== 倍率 ====================

    private static void ensure() {
        if (loaded) return;
        loaded = true;
        android.content.SharedPreferences sp = AppState.sp();
        if (sp == null) return;
        parseInto(multWD, sp.getString(KEY_WD, ""));
        parseInto(multWE, sp.getString(KEY_WE, ""));
    }

    private static void parseInto(float[] arr, String raw) {
        if (raw == null || raw.isEmpty()) return;
        String[] p = raw.split(",");
        for (int i = 0; i < arr.length && i < p.length; i++) {
            try { arr[i] = Float.parseFloat(p[i].trim()); } catch (Throwable ignored) { }
        }
    }

    private static String join(float[] arr) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < arr.length; i++) {
            if (i > 0) sb.append(',');
            sb.append(trimNum(arr[i] == 0f ? 1f : arr[i]));
        }
        return sb.toString();
    }

    private static String trimNum(float v) {
        if (Math.abs(v - Math.round(v)) < 0.01f) return String.valueOf(Math.round(v));
        return String.valueOf(Math.round(v * 100) / 100.0);
    }

    /**
     * AI 写回倍率。
     *
     * @param workday true = 工作日档（周一到周四用），false = 周末档（周五到周日用）
     * @param values  24 个数，可以小到 0.3、大到 3.0
     */
    public static void setMultipliers(boolean workday, float[] values) {
        ensure();
        float[] target = workday ? multWD : multWE;
        for (int i = 0; i < 24; i++) {
            float v = (values != null && i < values.length) ? values[i] : 1f;
            if (v <= 0f) v = 1f;
            if (v < MULT_MIN) v = (float) MULT_MIN;
            if (v > MULT_MAX) v = (float) MULT_MAX;
            target[i] = v;
        }
        android.content.SharedPreferences sp = AppState.sp();
        if (sp == null) return;
        sp.edit()
                .putString(workday ? KEY_WD : KEY_WE, join(target))
                .putLong(workday ? KEY_WD_AT : KEY_WE_AT, System.currentTimeMillis())
                .apply();
    }

    /** 当前时段该乘多少。没数据 / AI 没给过 → 1.0 */
    public static double rateNow() {
        ensure();
        java.util.Calendar c = java.util.Calendar.getInstance();
        int dow = (c.get(java.util.Calendar.DAY_OF_WEEK) + 5) % 7;   // 周一 = 0
        int hour = c.get(java.util.Calendar.HOUR_OF_DAY);
        float[] arr = dow <= 3 ? multWD : multWE;    // 与记录分批一致
        float v = arr[hour];
        if (v <= 0f) return 1.0;
        return v;
    }

    /** 当前用的是哪一档，给日志/接口显示 */
    public static String profileName() {
        java.util.Calendar c = java.util.Calendar.getInstance();
        int dow = (c.get(java.util.Calendar.DAY_OF_WEEK) + 5) % 7;
        return dow <= 3 ? "工作日" : "周末";
    }

    // ==================== 结论文字 ====================

    public static String note() {
        android.content.SharedPreferences sp = AppState.sp();
        return sp == null ? "" : sp.getString(KEY_NOTE, "");
    }

    public static long noteAt() {
        android.content.SharedPreferences sp = AppState.sp();
        return sp == null ? 0L : sp.getLong(KEY_NOTE_AT, 0L);
    }

    public static void setNote(String note) {
        android.content.SharedPreferences sp = AppState.sp();
        if (sp == null) return;
        sp.edit().putString(KEY_NOTE, note == null ? "" : note)
                .putLong(KEY_NOTE_AT, System.currentTimeMillis()).apply();
    }

    // ==================== 给接口用 ====================

    /**
     * GET /heat 的响应体。
     *
     * 给插件调模型用：pending 非空时插件把 hours 丢给模型，要 24 个倍率回来。
     */
    public static String json() {
        ensure();
        java.util.Calendar c = java.util.Calendar.getInstance();
        int dow = (c.get(java.util.Calendar.DAY_OF_WEEK) + 5) % 7;
        boolean wd = dow <= 3;
        int[] hours = batch(wd);

        StringBuilder sb = new StringBuilder();
        sb.append("{\"ok\":true");
        sb.append(",\"pending\":\"").append(pending()).append('"');
        sb.append(",\"profile\":\"").append(profileName()).append('"');
        sb.append(",\"rate\":").append(Math.round(rateNow() * 1000) / 1000.0);
        sb.append(",\"hours\":[");
        for (int i = 0; i < 24; i++) {
            if (i > 0) sb.append(',');
            sb.append('[').append(i).append(',').append(hours[i]).append(']');
        }
        sb.append(']');
        // 两档倍率都带上，插件写回时可以自检
        sb.append(",\"multWorkday\":[");
        for (int i = 0; i < 24; i++) {
            if (i > 0) sb.append(',');
            sb.append(trimNum(multWD[i] == 0f ? 1f : multWD[i]));
        }
        sb.append(']');
        sb.append(",\"multWeekend\":[");
        for (int i = 0; i < 24; i++) {
            if (i > 0) sb.append(',');
            sb.append(trimNum(multWE[i] == 0f ? 1f : multWE[i]));
        }
        sb.append(']');
        // 原始记录文件列表（排查用）
        sb.append(",\"files\":[");
        java.util.List<java.io.File> fs = files();
        for (int i = 0; i < fs.size(); i++) {
            if (i > 0) sb.append(',');
            String n = fs.get(i).getName();
            sb.append("{\"d\":\"").append(n.length() >= 15 ? n.substring(5, 15) : n).append("\"");
            sb.append(",\"b\":").append(fs.get(i).length()).append('}');
        }
        sb.append(']');
        sb.append(",\"note\":\"").append(esc(note())).append('"');
        sb.append(",\"noteAt\":").append(noteAt());
        sb.append('}');
        return sb.toString();
    }

    private static String esc(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch == '"' || ch == '\\') sb.append('\\').append(ch);
            else if (ch == '\n') sb.append("\\n");
            else if (ch < ' ') sb.append(' ');
            else sb.append(ch);
        }
        return sb.toString();
    }

    /** 清空所有记录文件 + 倍率 */
    public static void reset() {
        for (java.io.File f : files()) {
            try { f.delete(); } catch (Throwable ignored) { }
        }
        android.content.SharedPreferences sp = AppState.sp();
        if (sp != null) {
            sp.edit().remove(KEY_WD).remove(KEY_WE).remove(KEY_WD_AT).remove(KEY_WE_AT).apply();
        }
        for (int i = 0; i < 24; i++) {
            multWD[i] = 0f;
            multWE[i] = 0f;
        }
    }
}
