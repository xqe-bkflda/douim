package com.douyin.im;

/*
 * 「这条消息是不是我自己发的」唯一判定入口。
 *
 * 以前项目里有三套写法，互相不一致：
 *   AutoReply.selfUid()  三层：client.deviceId → AppState.uid → SP 里那份（+ 缓存）
 *   ImClient.selfUid()   两层：deviceId → AppState.uid
 *   LocalApi / PageChats 只看 String.valueOf(sender).equals(AppState.uid)
 *
 * 用户看到的两个 bug 都出在这：
 *   1. 机器人把自己发的消息当成别人的回（LocalApi 标 mine=false，
 *      插件 shouldAnswer 就放行去回答）；
 *   2. 拉给模型的上下文里「我」和「对方」标反，模型抱怨「只有我自己一条」。
 *
 * 所以统一到这里：三层取值 + 缓存，判 equal 一律走 is()。
 */
public final class Self {

    private static volatile long cache = 0L;

    private Self() { }

    /** 我自己的数字 uid；取不到返回 0。 */
    public static long uid() {
        long v = cache;
        if (v != 0) return v;
        ImClient c = AppState.client;
        v = parse(c == null ? null : c.deviceId);
        if (v != 0) { cache = v; return v; }
        v = parse(AppState.uid);
        if (v != 0) { cache = v; return v; }
        try {
            android.content.SharedPreferences sp = AppState.sp();
            if (sp != null) {
                v = parse(sp.getString("uid", ""));
                if (v != 0) { cache = v; return v; }
            }
        } catch (Throwable ignored) { }
        return 0L;
    }

    /** 这条消息是不是我发的。 */
    public static boolean is(long sender) {
        long me = uid();
        return me != 0 && sender == me;
    }

    /** 这条消息是不是我发的（字符串形式，兼容 uid 为空的场景）。 */
    public static boolean is(String sender) {
        return is(parse(sender));
    }

    /**
     * 记忆一下我的 uid（登录、切账号、引擎重建时调一下）。
     * AutoReply 拿到 deviceId 之后也会顺手刷这个缓存。
     */
    public static void remember(long v) {
        if (v > 0) cache = v;
    }

    public static void reset() {
        cache = 0L;
    }

    public static long parse(String s) {
        if (s == null) return 0L;
        String t = s.trim();
        if (t.isEmpty()) return 0L;
        try {
            return Long.parseLong(t);
        } catch (Exception ignored) {
            StringBuilder sb = new StringBuilder(t.length());
            for (int i = 0; i < t.length(); i++) {
                char ch = t.charAt(i);
                if (ch >= '0' && ch <= '9') sb.append(ch);
            }
            if (sb.length() == 0 || sb.length() > 19) return 0L;
            try {
                return Long.parseLong(sb.toString());
            } catch (Exception ignored2) {
                return 0L;
            }
        }
    }
}
