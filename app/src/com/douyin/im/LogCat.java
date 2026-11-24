package com.douyin.im;

import java.util.ArrayList;
import java.util.List;

/**
 * 日志分类与配色（用户 2026-11 第 1 条）。
 *
 * 之前日志是一整片灰白，看得人眼花。现在每一行先判类别，用一个前缀字形
 * 决定颜色，输出页顶部给每个类别一枚开关胶囊 —— 点一下这个颜色的就全隐掉。
 *
 * 前缀约定（沿用用户给的样张）：
 *   TX:     发出去的消息（含 msg_type / serverMsgId / checkCode + 正文）
 *   RX:     收到的消息
 *   DY:     抖音号 / uid 之类的身份信息
 *   sniff:  轮询扫描（监听会话数、探针结果）
 *   DSH(    插件侧的调用
 *   Setting:设置变更（旧值 → 新值）
 *   其余    普通信息
 */
public final class LogCat {

    public static final int INFO = 0;
    public static final int SEND = 1;
    public static final int RECV = 2;
    public static final int IDENT = 3;
    public static final int SNIFF = 4;
    public static final int PLUGIN = 5;
    public static final int SETTING = 6;
    public static final int WARN = 7;
    public static final int ERR = 8;

    public static final int COUNT = 9;

    /** 每一类的中文名（用在开关胶囊上） */
    public static final String[] NAME = {
            "信息", "发送", "接收", "身份", "扫描", "插件", "设置", "警告", "错误",
    };

    /** 每一类的颜色 */
    public static final int[] COLOR = {
            0xFFC9CFD8,   // INFO    浅灰
            0xFF7BE38C,   // SEND    绿
            0xFFB39DFF,   // RECV    紫
            0xFFFFD166,   // IDENT   金
            0xFF8FA3B8,   // SNIFF   灰蓝
            0xFF5FD0C4,   // PLUGIN  蓝绿
            0xFFE8A0D8,   // SETTING 粉
            0xFFFFC24B,   // WARN    黄
            0xFFFF6B7A,   // ERR     红
    };

    /** 用户关掉的类别（默认全开） */
    private static final boolean[] OFF = new boolean[COUNT];

    private LogCat() { }

    static {
        load();
    }

    public static boolean isOff(int cat) {
        return cat >= 0 && cat < COUNT && OFF[cat];
    }

    public static void setOff(int cat, boolean off) {
        if (cat < 0 || cat >= COUNT) return;
        OFF[cat] = off;
        save();
    }

    public static int color(int cat) {
        return cat >= 0 && cat < COUNT ? COLOR[cat] : COLOR[INFO];
    }

    public static String name(int cat) {
        return cat >= 0 && cat < COUNT ? NAME[cat] : NAME[INFO];
    }

    /** 判这一行属于哪一类。只看时间戳之后的前缀，别整行搜（正文里什么都有）。 */
    public static int of(String line) {
        if (line == null || line.isEmpty()) return INFO;
        String s = line;
        // 跳过行首的 [HH:mm:ss]
        if (s.charAt(0) == '[') {
            int k = s.indexOf(']');
            if (k > 0 && k + 1 < s.length()) s = s.substring(k + 1);
        }
        while (s.startsWith(" ")) s = s.substring(1);
        /*
         * PORT(8791): 是 LogStore 给发送类日志挂的前缀，剥掉再判类，
         * 否则这些行会全掉成 INFO，输出页的「发送」那一栏就空了。
         */
        if (s.startsWith("PORT(")) {
            int k = s.indexOf("):");
            if (k > 0) {
                s = s.substring(k + 2);
                while (s.startsWith(" ")) s = s.substring(1);
            }
        }
        if (s.startsWith("TX:")) return SEND;
        if (s.startsWith("RX:")) return RECV;
        if (s.startsWith("DY:")) return IDENT;
        if (s.startsWith("sniff:")) return SNIFF;
        // NET: 是每次请求一行的实时网络日志（用户 m07410：日志页看不到网络动静）
        if (s.startsWith("NET:")) return SNIFF;
        if (s.startsWith("DSH(")) return PLUGIN;
        if (s.startsWith("Setting:")) return SETTING;
        if (s.startsWith("错误") || s.contains("失败") || s.startsWith("ERR")) return ERR;
        if (s.startsWith("警告") || s.startsWith("WARN") || s.contains("⚠")) return WARN;
        return INFO;
    }

    /** 允许的类别列表（给页面遍历用） */
    public static List<Integer> all() {
        List<Integer> out = new ArrayList<Integer>();
        for (int i = 0; i < COUNT; i++) out.add(i);
        return out;
    }

    private static void save() {
        StringBuilder sb = new StringBuilder(COUNT);
        for (int i = 0; i < COUNT; i++) sb.append(OFF[i] ? '0' : '1');
        if (AppState.sp() != null) {
            AppState.sp().edit().putString("logCatMask", sb.toString()).apply();
        }
    }

    private static void load() {
        if (AppState.sp() == null) return;
        String m = AppState.sp().getString("logCatMask", "");
        // 旧版本存的是 11 位（含已删掉的上传/下载），长度对不上就当没存过，
        // 否则会按错位的下标把别的类别也一起关掉。
        if (m == null || m.length() != COUNT) return;
        for (int i = 0; i < COUNT; i++) OFF[i] = m.charAt(i) == '0';
    }
}
