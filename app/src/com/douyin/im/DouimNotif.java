package com.douyin.im;

import android.app.Notification;
import android.os.Bundle;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

/**
 * 读抖音通知来提前知道「有新消息」，然后只去拉那一个会话。
 *
 * 为什么要有这个东西（用户 m06177-1）：
 *
 * 现在代聊靠轮询扫全部会话，29 个会话轮一圈要好几秒，风控也盯得紧。
 * 抖音自己会推通知：「群名: @他 一句话」或者「对方昵称 / 一句话」，
 * 这条通知等于免费的「有新消息 + 哪个会话 + 说了什么」。
 * 收到就把对应会话标记成熟会话 + 立刻扫一次，比等轮询快得多，
 * 而且平时没通知就完全不用请求 —— 请求量能压下来一大截。
 *
 * 通知内容的两种形状（用户给的实测样本）：
 *   群聊：标题 = 群名，正文 = "某某: @他 一句话"  或者  "某某: @他 [图片]"
 *   私聊：标题 = 对方昵称，正文 = 一句话
 *
 * 正文有个硬限制：抖音通知最多 114 个字，超了就用 "..." 收尾。
 * 如果看到结尾是 3 个点（或长度已经顶到 114），说明这条只是半截，
 * 不能拿它当正文 —— 得立刻去拉完整消息。
 */
public class DouimNotif extends NotificationListenerService {

    /** 抖音、抖音极速版、抖音火山版 —— 都可能是用户装的那个 */
    private static final String[] PKGS = {
            "com.ss.android.ugc.aweme",
            "com.ss.android.ugc.aweme.lite",
            "com.ss.android.ugc.live",
    };

    /** 通知正文的硬上限：114 个字 + 3 个点 */
    private static final int NOTIF_MAX = 114;

    @Override
    public void onCreate() {
        super.onCreate();
        /*
         * 服务可能比 Activity 先起来（手机重启后系统直接绑服务）。
         * 这时候 AppState.sp 还是 null，notifWatch() 会一律返回 false，
         * 通知就全被吞掉。所以这里先把它初始化好。
         */
        try {
            AppCtx.init(getApplicationContext());
            AppState.init(getApplicationContext());
            AppState.reload();
        } catch (Throwable ignored) { }
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        if (sbn == null) return;
        if (!AppState.notifWatch()) return;
        String pkg = sbn.getPackageName();
        if (pkg == null || !isDouyin(pkg)) return;
        Notification n = sbn.getNotification();
        if (n == null) return;
        Bundle ex = n.extras;
        if (ex == null) return;

        CharSequence titleCs = ex.getCharSequence(Notification.EXTRA_TITLE);
        CharSequence textCs = ex.getCharSequence(Notification.EXTRA_TEXT);
        CharSequence bigCs = ex.getCharSequence(Notification.EXTRA_BIG_TEXT);
        String title = titleCs == null ? "" : titleCs.toString().trim();
        String text = textCs == null ? "" : textCs.toString().trim();
        if (bigCs != null) {
            String big = bigCs.toString().trim();
            if (big.length() > text.length()) text = big;
        }
        if (title.isEmpty() && text.isEmpty()) return;

        /*
         * 群聊的通知正文长这样：「某某: @他 一句话」。
         * 冒号可能是全角，@ 后面可能跟「他」「你」或者直接空格，
         * 所以这里只认「冒号前是一段名字、冒号后有 @」这个组合。
         */
        boolean group = false;
        String sender = "";
        String body = text;
        int c = indexOfColon(text);
        if (c > 0 && c < text.length() - 1) {
            String maybeSender = text.substring(0, c).trim();
            String rest = text.substring(c + 1).trim();
            if (isAtPrefix(rest)) {
                group = true;
                sender = maybeSender;
                body = stripAt(rest);
            }
        }

        /*
         * 不管哪种，只要满足下面任一条就当成「值得立刻拉一次」：
         *   1. 正文被截断了（顶到 114 字，或者结尾是 "..."）
         *   2. 正文里出现了 [xxx] 这种占位（图片/表情/卡片，正文没意义）
         *   3. 群聊并且带 @（明确在叫我）
         */
        boolean truncated = text.length() >= NOTIF_MAX || text.endsWith("...") || text.endsWith("…");
        boolean placeholder = text.indexOf('[') >= 0 && text.indexOf(']') > 0;
        boolean atMe = text.indexOf("@") >= 0;

        ImClient.Conv cv = findConv(title, group, sender);
        if (cv == null || cv.conversationId == null || cv.conversationId.isEmpty()) {
            LogStore.add("🔔 通知里没对上会话（" + brief(title) + "），等下一轮扫描");
            return;
        }
        String convId = cv.conversationId;
        String display = group ? title : title;

        if (truncated || placeholder || atMe || AppState.notifAlways()) {
            /*
             * 要真消息：交给引擎立刻扫这个会话。
             * 引擎没起来（没登录 / 被系统停掉）就只记一条日志。
             */
            AutoReply eng = KeepAliveService.engine();
            if (eng != null) {
                eng.poke(convId, "通知：" + brief(display));
                LogStore.add("🔔 通知命中 " + brief(display) + " → 拉取会话"
                        + (truncated ? "（正文被 114 字截断）" : "")
                        + (placeholder ? "（正文是占位符）" : "")
                        + (atMe ? "（有 @）" : ""));
            } else {
                LogStore.add("🔔 通知命中 " + brief(display) + "，但引擎没在跑");
            }
        } else {
            /*
             * 通知里已经有完整一句话，不用拉接口。
             * 直接投进收件箱，插件那边会像正常消息一样处理 ——
             * 这样连「拉一次 get_by_conversation」都省了。
             */
            Inbox.push(cv.conversationId, cv.type, cv.shortId,
                    cv.toUserId, title, body,
                    System.currentTimeMillis() / 1000L,
                    atMe, false, false, "", 0L);
            LogStore.add("🔔 通知直接投递 " + brief(display) + "：" + brief(body));
        }
    }

    private static String brief(String s) {
        if (s == null) return "";
        String t = s.replace('\n', ' ');
        return t.length() > 24 ? t.substring(0, 24) + "…" : t;
    }

    private static boolean isDouyin(String pkg) {
        for (String p : PKGS) {
            if (p.equals(pkg)) return true;
        }
        return pkg.contains("ugc.aweme");
    }

    /** 找第一个冒号（半角或全角），返回下标 */
    private static int indexOfColon(String s) {
        int a = s.indexOf(':');
        int b = s.indexOf('：');
        if (a < 0) return b;
        if (b < 0) return a;
        return Math.min(a, b);
    }

    /** 「@他 你好」「@你 你好」「@ 你好」都算 */
    private static boolean isAtPrefix(String s) {
        if (!s.startsWith("@")) return false;
        return true;
    }

    /** 去掉开头的「@他」「@你」这类前缀，留下真正的正文 */
    private static String stripAt(String s) {
        String t = s;
        if (t.startsWith("@")) {
            int sp = t.indexOf(' ');
            if (sp < 0) {
                // 「@他」后面没空格，整句就是一个 @，没有正文
                return "";
            }
            t = t.substring(sp + 1).trim();
        }
        return t;
    }

    /**
     * 拿通知里的标题/发送人去匹配会话。
     *
     * 群聊：标题就是群名，直接按名字比。
     * 私聊：标题是对方昵称，正文开头也可能有「昵称: 」。
     * 名字对不上时再退一步，用正文里那句话去最近的会话里找 —— 不完美，
     * 但比什么都不做强（对不上就交给下一轮常规扫描，不会错发）。
     */
    private static ImClient.Conv findConv(String title, boolean group, String sender) {
        if (title != null && !title.isEmpty()) {
            ImClient.Conv byName = AppState.findConvByName(title, group);
            if (byName != null) return byName;
        }
        if (!group && sender != null && !sender.isEmpty()) {
            ImClient.Conv bySender = AppState.findConvByName(sender, false);
            if (bySender != null) return bySender;
        }
        // 群聊的标题里偶尔带「(3)」这种未读数，去掉再试一次
        if (title != null) {
            String clean = title.replaceAll("[（(]\\s*\\d+\\s*[)）]", "").trim();
            if (!clean.equals(title)) {
                ImClient.Conv byClean = AppState.findConvByName(clean, group);
                if (byClean != null) return byClean;
            }
        }
        return null;
    }
}
