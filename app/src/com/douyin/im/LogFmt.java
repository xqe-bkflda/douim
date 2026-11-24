package com.douyin.im;

/**
 * 日志统一格式：
 *  - 行首加 [HH:mm:ss]
 *  - 去掉所有 emoji（用户明确不要）
 *  - 去掉行首多余空格
 *
 * 保留：箭头 →、乘号 ×、上下一三箭头 ↓ ↑、破折号 ——、中文与英文标点。
 */
public final class LogFmt {

    private LogFmt() { }

    /** 时间戳 [HH:mm:ss] */
    public static String stamp() {
        long t = System.currentTimeMillis();
        java.util.Calendar c = java.util.Calendar.getInstance();
        c.setTimeInMillis(t);
        int h = c.get(java.util.Calendar.HOUR_OF_DAY);
        int m = c.get(java.util.Calendar.MINUTE);
        int s = c.get(java.util.Calendar.SECOND);
        StringBuilder sb = new StringBuilder(11);
        sb.append('[');
        two(sb, h);
        sb.append(':');
        two(sb, m);
        sb.append(':');
        two(sb, s);
        sb.append(']');
        return sb.toString();
    }

    private static void two(StringBuilder sb, int v) {
        if (v < 10) sb.append('0');
        sb.append(v);
    }

    /** 去掉 emoji，保留正常符号 */
    public static String stripEmoji(String s) {
        if (s == null || s.isEmpty()) return "";
        StringBuilder out = new StringBuilder(s.length());
        int i = 0;
        while (i < s.length()) {
            int cp = s.codePointAt(i);
            int n = Character.charCount(cp);
            if (!isEmoji(cp)) out.appendCodePoint(cp);
            i += n;
        }
        return out.toString();
    }

    private static boolean isEmoji(int cp) {
        if (cp == 0xFE0F || cp == 0xFE0E || cp == 0x200D) return true;   // 变体选择符 / ZWJ
        if (cp >= 0x1F000 && cp <= 0x1FAFF) return true;                 // 各类 emoji 主区
        if (cp >= 0x1F1E6 && cp <= 0x1F1FF) return true;                 // 国旗
        // 注意：0x2190-0x2199（← ↑ → ↓）与 0x2B00-0x2BFF 是普通箭头，
        // 用户在流量行里明确要求「↓4.6M ↑132.7K」和「→uid」，必须保留。
        if (cp == 0x2600 || cp == 0x2601 || cp == 0x260E || cp == 0x2611) return true;
        if (cp >= 0x2614 && cp <= 0x2615) return true;
        if (cp >= 0x2618 && cp <= 0x261A) return true;
        if (cp >= 0x2620 && cp <= 0x27BF) return true;                   // 杂项符号 + Dingbats
        if (cp == 0x23F0 || cp == 0x23F3) return true;                   // 闹钟/沙漏
        if (cp >= 0x1F300 && cp <= 0x1F5FF) return true;
        if (cp == 0x2764) return true;                                   // 心
        return false;
    }

    /** 统一清洗：去 emoji、去行首空白、压掉连续空格 */
    public static String clean(String s) {
        if (s == null) return "";
        String t = stripEmoji(s);
        // 去掉行首空白
        int i = 0;
        while (i < t.length() && (t.charAt(i) == ' ' || t.charAt(i) == '\t')) i++;
        t = t.substring(i);
        // 多行：每行都去行首空白
        if (t.indexOf('\n') >= 0) {
            String[] parts = t.split("\n", -1);
            StringBuilder sb = new StringBuilder(t.length());
            for (int k = 0; k < parts.length; k++) {
                String one = parts[k];
                int j = 0;
                while (j < one.length() && (one.charAt(j) == ' ' || one.charAt(j) == '\t')) j++;
                if (k > 0) sb.append('\n');
                sb.append(one.substring(j));
            }
            t = sb.toString();
        }
        return t;
    }

    /** 加时间戳的整行 */
    public static String line(String s) {
        return stamp() + clean(s);
    }

    /** 字节数转人类可读 */
    public static String bytes(long v) {
        if (v < 1024L) return v + "B";
        if (v < 1024L * 1024L) return one(v / 1024.0) + "K";
        if (v < 1024L * 1024L * 1024L) return one(v / 1048576.0) + "M";
        return one(v / 1073741824.0) + "G";
    }

    private static String one(double d) {
        long x10 = Math.round(d * 10.0);
        long whole = x10 / 10L;
        long frac = x10 % 10L;
        if (frac == 0L) return String.valueOf(whole);
        return whole + "." + frac;
    }
}
