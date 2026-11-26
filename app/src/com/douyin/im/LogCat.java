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

    /*
     * 第 13 条：分类改成五类。
     *
     * 原来九类（信息/发送/接收/身份/扫描/插件/设置/警告/错误）是按**代码前缀**
     * 分的，用户看到的是「这行是什么前缀」，不是「这行跟我有什么关系」。
     * 五类的分法是按**用户会怎么找**：
     *
     *   系统 —— App 自己发生的事：已启动、dsh 插件已连上、监听范围、设置变更
     *   消息 —— 进出这个会话的正文：TX / RX
     *   网络 —— 请求与流量的细枝末节：NET、上传下载、轮询扫描
     *   警告 —— 值得看一眼但不致命
     *   错误 —— 出事了
     *
     * 前四类是「按来源」，后两类是「按严重程度」—— 这是 AstrBot 那种分法的
     * 实际形态：日常只看前三类，出问题才点后两类。
     */
    public static final int SYS = 0;
    public static final int MSG = 1;
    public static final int NET = 2;
    public static final int WARN = 3;
    public static final int ERR = 4;

    public static final int COUNT = 5;

    /** 旧名字兼容：SEND/RECV 已并入 MSG，其余旧常量映到最近的类 */
    @Deprecated public static final int INFO = SYS;
    @Deprecated public static final int SEND = MSG;
    @Deprecated public static final int RECV = MSG;
    @Deprecated public static final int IDENT = SYS;
    @Deprecated public static final int SNIFF = NET;
    @Deprecated public static final int PLUGIN = SYS;
    @Deprecated public static final int SETTING = SYS;

    /**
     * 每一类的中文名（用在筛选胶囊上）。
     *
     * 第 4 条：照 AstrBot 的日志分类重排。
     *
     * AstrBot 的做法是**按来源分组**而不是按颜色码分：它把日志分成
     * 「平台 / 模型 / 插件 / 系统」几个来源，每类一个稳定的色相，
     * 每个来源一个短标签（两个汉字），这样一眼扫过去就知道这条是谁打的，
     * 而不是靠读前缀。
     *
     * 这里对应成抖IM 自己的词汇：
     *   收发   ← TX/RX（消息进出的正文）
     *   轮询   ← sniff（扫描、探针，量大、平时不想看）
     *   引擎   ← 启动/停止/异常状态
     *   插件   ← DSH(...) 插件侧调用
     *   身份   ← uid/抖音号/cookie 之类
     *   设置   ← Setting:
     *   提示   ← 普通 INFO
     *   警告 / 错误
     *
     * 顺序也照 AstrBot：**内容 → 渠道 → 系统 → 异常**，也就是常用的放前面，
     * 要排查时才点的（警告/错误）放最后。
     */
    public static final String[] NAME = {
            "系统", "消息", "网络", "警告", "错误",
    };
    /** 每一类的颜色 */
    /**
     * 每一类的颜色。
     *
     * 3.2.0 起默认只有两类**带颜色**：警告（橙）和错误（红）。
     * 其余七类统一走 INK_DIM 灰 —— 旧版九种高饱和色排在一条横条上，
     * 看着像调色盘，而且九种颜色里没有一种能表达"这条不重要"。
     * 现在颜色只用来标记「需要你看一眼的东西」，其余靠前缀字形区分。
     */
    public static final int[] COLOR = {
            Palette.INK_DIM,   // 系统：常规灰，最不打扰
            Palette.INK,       // 消息：正文，最亮 —— 这才是用户真正要读的
            Palette.INK_FAINT, // 网络：最淡，量大且平时不看
            Palette.WARN,      // 警告
            Palette.ERROR,     // 错误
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
        if (line == null || line.isEmpty()) return SYS;
        String s = line;
        // 跳过行首的 [HH:mm:ss]
        if (s.charAt(0) == '[') {
            int k = s.indexOf(']');
            if (k > 0 && k + 1 < s.length()) s = s.substring(k + 1);
        }
        while (s.startsWith(" ")) s = s.substring(1);
        /*
         * PORT(8791): 是 LogStore 给发送类日志挂的前缀，剥掉再判类，
         * 否则这些行会全掉成 SYS，消息那一栏就空了。
         */
        if (s.startsWith("PORT(")) {
            int k = s.indexOf("):");
            if (k > 0) {
                s = s.substring(k + 2);
                while (s.startsWith(" ")) s = s.substring(1);
            }
        }
        /*
         * 顺序有讲究：先判**错误和警告**，再判来源。
         *
         * 否则一条 "TX: FAIL[...]" 会被当成普通消息塞进「消息」类，
         * 用户在错误栏里永远找不到它 —— 而发送失败恰恰是他最想知道的。
         */
        if (s.startsWith("错误") || s.startsWith("ERR")
                || s.contains("❌") || s.contains("失败")) return ERR;
        if (s.startsWith("警告") || s.startsWith("WARN")
                || s.contains("⚠")) return WARN;

        // ---- 消息：进出的正文
        if (s.startsWith("TX:") || s.startsWith("RX:")) return MSG;

        // ---- 网络：请求、流量、轮询
        if (s.startsWith("NET:") || s.startsWith("sniff:")) return NET;
        if (s.contains("上传") || s.contains("下载")) return NET;

        // ---- 其余都是系统：启动、插件连接、监听范围、设置变更
        return SYS;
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
