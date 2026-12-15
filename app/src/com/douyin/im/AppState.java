package com.douyin.im;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.List;

/**
 * 全局运行状态。
 *
 * 五个页面都要读会话列表、token、昵称，以前全塞在 MainActivity 里，
 * 拆页之后放这里，谁需要谁来拿。
 */
public final class AppState {

    public static final String SP = "miraim";

    private static SharedPreferences sp;

    public static final List<ImClient.Conv> convs = new ArrayList<ImClient.Conv>();
    public static ImClient client;
    public static String token = "";
    public static String uid = "";

    /**
     * dsh 探活结论（MainActivity.probeDsh() 写）。
     *
     * true  = 最近一次探到插件在跑
     * false = 探到但没连上 / 探活失败
     * 首页据此决定要不要显示「dsh 没连上」的提示条。
     */
    public static boolean dshOk = true;
    public static String cookie = "";
    public static String myNick = "";
    /** 代聊后端：默认外部 API。换 key 让老版本的 true 失效，全部落到外部 API。 */
    public static boolean useDsh() {
        return sp == null ? false : sp.getBoolean("useDsh2", false);
    }

    public static void setUseDsh(boolean v) {
        if (sp != null) sp.edit().putBoolean("useDsh2", v).apply();
    }


    /** 改自己的昵称：内存 + 落盘（第 14 条，点头像改昵称用） */
    public static void setMyNick(String nick) {
        myNick = nick == null ? "" : nick;
        if (sp != null) sp.edit().putString("selfName", myNick).apply();
        ImClient.selfNameCache = myNick;
    }

    /** uid → 昵称 的内存缓存（同一进程内不重复请求） */
    private static final java.util.HashMap<String, String> NAME_CACHE =
            new java.util.HashMap<String, String>();

    /** 写入一条 uid → 昵称（页面上抓到昵称后回填，下次直接命中） */
    /** 会话「最近一条消息的时间」（毫秒），落盘复用，key = convTime:<conversationId> */
    public static long convTime(String convId) {
        SharedPreferences p = sp;
        if (p == null || convId == null || convId.isEmpty()) return 0L;
        return p.getLong("convTime:" + convId, 0L);
    }

    public static void setConvTime(String convId, long ms) {
        SharedPreferences p = sp;
        if (p == null || convId == null || convId.isEmpty() || ms <= 0) return;
        if (p.getLong("convTime:" + convId, 0L) == ms) return;
        p.edit().putLong("convTime:" + convId, ms).apply();
    }

    /**
     * 机器人最近一次在这个会话里说话的时间（毫秒），0 = 从没说过。
     *
     * 用户 m01864 第 8 条：聊天页排序改成「机器人刚跟谁聊过，谁就在最上面」。
     * 只记机器人自己发出去的那一下 —— 用户手动进去聊天不改变顺序。
     */
    public static long botChatAt(String convId) {
        SharedPreferences p = sp;
        if (p == null || convId == null || convId.isEmpty()) return 0L;
        return p.getLong("botChat:" + convId, 0L);
    }

    public static void markBotChat(String convId) {
        SharedPreferences p = sp;
        if (p == null || convId == null || convId.isEmpty()) return;
        p.edit().putLong("botChat:" + convId, System.currentTimeMillis()).apply();
    }

    /** 清空「机器人聊过谁」的记录（设置页里可以重置排序） */
    public static void clearBotChats() {
        SharedPreferences p = sp;
        if (p == null) return;
        SharedPreferences.Editor e = p.edit();
        for (String k : p.getAll().keySet()) {
            if (k != null && k.startsWith("botChat:")) e.remove(k);
        }
        e.apply();
    }

    public static void putName(String uid, String name) {
        if (uid == null || uid.isEmpty() || "0".equals(uid)) return;
        if (name == null) return;
        String v = name.trim();
        if (v.isEmpty()) return;
        synchronized (NAME_CACHE) { NAME_CACHE.put(uid, v); }
        if (sp != null) sp.edit().putString("name:" + uid, v).apply();
    }

    /** 从会话名里剥掉占位前缀和后缀："[单聊] 五月雨  (63)" → "五月雨" */
    public static String cleanName(String raw) {
        if (raw == null) return "";
        String s2 = raw.trim();
        if (s2.startsWith("[单聊]")) s2 = s2.substring(4).trim();
        else if (s2.startsWith("[群聊]")) s2 = s2.substring(4).trim();
        int i = s2.lastIndexOf("  (");
        if (i > 0 && s2.endsWith(")")) s2 = s2.substring(0, i).trim();
        return s2;
    }

    /**
     * 取昵称。顺序：内存 → SharedPreferences → 会话表里现成的单聊名字 →
     * 群成员表里抓到的名字。全部不联网 —— 原生请求 /aweme/v1/web/user/profile/other/
     * 需要 a_bogus 签名，拿不到东西，只会白等 10 秒。
     */
    public static String nameOf(String uid) {
        if (uid == null || uid.isEmpty() || "0".equals(uid)) return "";
        synchronized (NAME_CACHE) {
            String v = NAME_CACHE.get(uid);
            if (v != null) return v;
        }
        String sp1 = sp == null ? null : sp.getString("name:" + uid, null);
        if (sp1 != null && !sp1.isEmpty()) {
            synchronized (NAME_CACHE) { NAME_CACHE.put(uid, sp1); }
            return sp1;
        }
        long want = parseLong(uid);
        if (want != 0) {
            for (int i = 0; i < convs.size(); i++) {
                ImClient.Conv cv = convs.get(i);
                if (cv == null) continue;
                if (cv.toUserId != want) continue;
                String nm = cleanName(cv.alias.isEmpty() ? (cv.groupName.isEmpty() ? cv.name : cv.groupName) : cv.alias);
                if (!nm.isEmpty() && !nm.equals("uid " + want)) {
                    synchronized (NAME_CACHE) { NAME_CACHE.put(uid, nm); }
                    if (sp != null) sp.edit().putString("name:" + uid, nm).apply();
                    return nm;
                }
            }
        }
        String mem = MEMBER_NAMES.get(uid);
        if (mem != null && !mem.isEmpty()) {
            synchronized (NAME_CACHE) { NAME_CACHE.put(uid, mem); }
            return mem;
        }
        return "";
    }

    /** 群成员 uid → 昵称（由 PageChats 通过 NickWeb 抓到后回填） */
    public static final java.util.HashMap<String, String> MEMBER_NAMES =
            new java.util.HashMap<String, String>();

    /**
     * uid → sec_uid。
     *
     * 引用消息的 hint 里带上 refmsg_sec_uid 能少让服务端再查一次；
     * 拿不到就返回空串（hint 里那一项会自动省略，不影响发送）。
     */
    public static final java.util.HashMap<String, String> MEMBER_SEC =
            new java.util.HashMap<String, String>();

    public static String secUidOf(long uid) {
        if (uid <= 0) return "";
        String v = MEMBER_SEC.get(String.valueOf(uid));
        if (v != null && !v.isEmpty()) return v;
        if (uid == Self.uid() && selfSecUid != null) return selfSecUid;
        for (ImClient.Conv c : convs) {
            if (c == null) continue;
            if (c.type != 2 && c.toUserId == uid) {
                if (c.secUid != null && !c.secUid.isEmpty()) return c.secUid;
            }
        }
        return "";
    }

    private static long parseLong(String s) {
        try { return Long.parseLong(s.trim()); } catch (Throwable e) { return 0L; }
    }

    /** 预热一批 uid 的昵称（只查本地缓存/会话表，不联网） */
    public static void warmNames(java.util.Collection<String> uids) {
        if (uids == null || uids.isEmpty()) return;
        for (String u : uids) {
            if (u == null || u.isEmpty()) continue;
            nameOf(u);
        }
    }


    public static String selfSecUid = "";
    public static String selfDouyinId = "";
    /** 我的头像直链（profile/self 的 avatar_larger；空 → 退回「抖」字圆） */
    public static String myAvatar = "";
    /**
     * 我自己佩戴的聊天气泡（README-bubble.md）。
     *
     * 来源是 profile/self 的 user.im_bubble_id / user.im_bubble_source / user.im_bubble_exp。
     * 发消息时塞进 ext 的 `a:chat_bubble`（值是「字符串套 JSON」），对方那边就会画出
     * 同款气泡。服务端不校验归属，但客户端会拿 id 去 bubble/detail_list 拉九宫格图，
     * 拉不到就退回默认气泡 —— 所以填错只会「没效果」，不会报错。
     *
     * 空串 = 没佩戴 / 已过期，此时不注入。
     */
    public static String bubbleId = "";
    /** 气泡来源渠道（0=活动，1=直播/其他），原样回传 */
    public static String bubbleSource = "";
    /** 过期时间（毫秒，0=不知道，此时不做过期判断） */
    public static long bubbleExp = 0L;
    /** 账号注册时间（秒级时间戳，0=没拿到） */
    public static long myRegisterTime = 0L;
    /** 注册时间原文（profile 接口给的是 "2019-03-21 10:28:12"，比时间戳精确） */
    public static String myRegisterText = "";
    /** 实名：姓名、身份证号（都是打码的，没实名就是空串） */
    public static String myRealName = "";
    public static String myIdCard = "";
    /** 手机号（打码） */
    public static String myMobile = "";
    /** 账号归属地（store_region，如 cn-gd）与映射后的省份名 */
    public static String myRegionCode = "";
    public static String myRegion = "";
    /** 二级归属地（省·市，profile_info.ip_location_v2） */
    public static String myRegionDetail = "";

    /** 会话列表是否已经拉过（切页时避免重复请求） */
    public static boolean convLoaded = false;
    /** 拉列表进行中 */
    public static boolean convLoading = false;

    /**
     * 省请求模式（默认开）—— 现在是「智能限速」。
     *
     * 2026-11-20 用户的账号被风控，发消息直接被拒。回头算了一下请求密度：
     * 前台 ticker 1.2 秒一轮、后台快档 80ms 一轮、扫会话 6 线程并发，
     * 一秒钟能打出十几个 get_by_conversation —— 这不是「流量大」，
     * 是节奏太像脚本，真人不会这么敲接口。
     *
     * 现在开着的时候靠两件事限速：
     *   ① Heat：按「星期几 × 小时」统计群消息量，热闹时段探得勤、
     *      冷清时段省着点，攒了几天就能看出这个群的作息；
     *   ② 出口闸门 + 每会话分档 + 失败退避。
     *
     * 关掉 = 用户明确要更激进：出口闸门整个拆掉（最小间隔 0），
     * 群间隔砍到 1/3，后台快档 ×2/3 —— 秒回、抓撤回快，但更容易被风控。
     */
    /**
     * 代聊总开关（默认开）。关掉后 AI 不再自动回复任何消息：
     * 外部 API 模式的 ApiBrain 停手，dsh 模式的插件也拿不到收件箱。
     */
    public static boolean autoReply() {
        return sp == null || sp.getBoolean("autoReply", true);
    }

    public static void setAutoReply(boolean v) {
        if (sp != null) sp.edit().putBoolean("autoReply", v).apply();
        // 关掉的瞬间把队列里还没处理的存量消息全部作废，
        // 否则重开时这批旧消息会被当成新消息补回一遍。
        if (!v) Inbox.markTaken(Inbox.lastSeq());
    }

    public static boolean slowPoll() {
        return sp == null || sp.getBoolean("slowPoll", true);
    }

    public static void setSlowPoll(boolean v) {
        if (sp != null) sp.edit().putBoolean("slowPoll", v).apply();
    }

    /**
     * AI 回复要不要发成蓝字卡（默认关）。
     *
     * 用户 m05903-3：蓝字卡是 richTextInfos 里带 infoType=1 的富文本，
     * 比纯文本「重」得多 —— 每条多几百字节、还多一层服务端校验
     * （con_id 留空就被 checkCode=2 拒）。风控期少发这种非标准消息
     * 理论上更稳，所以默认改成普通文字。
     *
     * 开关只存在 App 一处，通过 /config 下发给插件（字段名 blueText），
     * 插件 loadPrompt() 里同步到 cfg.blueText。
     */
    public static boolean blueReply() {
        return sp != null && sp.getBoolean("blueReply", false);
    }

    public static void setBlueReply(boolean v) {
        if (sp != null) sp.edit().putBoolean("blueReply", v).apply();
    }

    /**
     * 我自己发的字是不是蓝字（聊天页那枚「蓝字」按钮）。
     *
     * 以前它跟 blueReply 共用同一个 SP 键，两个开关一开全开、一关全关 ——
     * 用户 m02622 要的是分开：设置页的「蓝字回复」只管 AI 发的字，
     * 聊天页的「蓝字」只管我自己发的字。所以这里单独占一个键。
     *
     * 气泡抑制看的是「任一蓝字开着」：蓝字卡和气泡同时挂客户端只画一个，
     * 所以 blueSelf 或 blueReply 开着都不注入气泡（Bubble.current() 两个都读）。
     * 这只是气泡装饰的避让，不影响字色本身。
     *
     * 默认关——老用户 SP 里只有 blueReply，升级后设置页照旧管 AI，
     * 我发的字从蓝变白，正是拆分想要的效果。
     */
    public static boolean blueSelf() {
        return sp != null && sp.getBoolean("blueSelf", false);
    }

    public static void setBlueSelf(boolean v) {
        if (sp != null) sp.edit().putBoolean("blueSelf", v).apply();
    }

    /**
     * 读通知代聊（用户 m06177-1），默认关。
     *
     * 开了之后 DouimNotif 会听抖音的通知：群里被 @ 或者正文被 114 字截断
     * 就立刻去拉那一个会话，平时没通知就完全不请求。
     * 关掉就完全靠轮询，跟以前一样。
     */
    /**
     * 自定义气泡 id（用户 m07035-7）。
     *
     * 留空 = 用自己佩戴的那个（profile/self 抓来的）；填了就强制用它发消息。
     * 填 "0" 或 "-1" = 明确要求不发气泡（与蓝字气泡互斥一个道理）。
     */
    public static String customBubble() {
        String v = sp == null ? "" : sp.getString("customBubble", "");
        return v == null ? "" : v.trim();
    }

    public static void setCustomBubble(String v) {
        if (sp != null) sp.edit().putString("customBubble", v == null ? "" : v.trim()).apply();
    }

    public static boolean notifWatch() {
        if (sp == null) return false;
        /*
         * 用户 m07035-1：「你把读通知默认关闭呀」。
         *
         * 默认值早就是 false 了，但以前版本里用户点开过，存下来的就是 true ——
         * 只改默认值对他无效。所以这里做一次性迁移：v3 之前的分支全部强制关掉，
         * 之后他再手动打开才会被记住（notifOff3 这个标记保证只执行一次）。
         */
        if (!sp.getBoolean("notifOff3", false)) {
            sp.edit().putBoolean("notifWatch", false).putBoolean("notifOff3", true).apply();
            return false;
        }
        return sp.getBoolean("notifWatch", false);
    }

    public static void setNotifWatch(boolean v) {
        if (sp != null) sp.edit().putBoolean("notifWatch", v).apply();
    }

    /**
     * 通知里已经有一句完整的话时，要不要也拉一次接口。
     *
     * 默认关（省请求）：通知里有完整正文就直接投进收件箱，不再发请求。
     * 打开之后每条通知都会拉一次，好处是上下文一定是最新最全的。
     */
    public static boolean notifAlways() {
        return sp != null && sp.getBoolean("notifAlways", false);
    }

    public static void setNotifAlways(boolean v) {
        if (sp != null) sp.edit().putBoolean("notifAlways", v).apply();
    }

    /**
     * 按名字找会话（通知里只有昵称/群名，没有 id）。
     *
     * @param name  昵称或群名
     * @param group true = 只在群聊里找，false = 只在私聊里找
     */
    public static ImClient.Conv findConvByName(String name, boolean group) {
        if (name == null) return null;
        String want = name.trim();
        if (want.isEmpty()) return null;
        ImClient.Conv loose = null;
        for (ImClient.Conv cv : convs) {
            boolean isGroup = cv.type == 2;
            if (isGroup != group) continue;
            String dn = PageChats.displayName(cv);
            if (dn == null) continue;
            if (dn.equals(want)) return cv;
            if (loose == null && dn.contains(want)) loose = cv;
        }
        return loose;
    }

    private AppState() { }

    public static void init(Context c) {
        if (sp == null) sp = c.getApplicationContext().getSharedPreferences(SP, Context.MODE_PRIVATE);
    }

    /**
     * 全局消息流游标：必须落盘，否则每次重启都从 0 开始，一次就要重拉几 MB 历史。
     *
     * ⚠️ 键名从 "msgCursor" 换成了 "msgCursor2"（用户 m07511-2）。
     *
     * 老版本把首屏响应里的 next_conversation_version（**会话版本号**）
     * 写进了这个游标，拿它当 cmd_index 发回去服务端认不出，只会回空 ——
     * 表现就是「获取信息的日志正常显示，但代聊完全不工作」。
     * 那个坏值还老老实实躺在磁盘上，升级 App 也不会自动消失。
     * 换键名等于一次性作废它，从 0 重新同步。
     */
    public static long msgCursor() {
        SharedPreferences p = sp;
        return p == null ? 0L : p.getLong("msgCursor2", 0L);
    }

    public static void setMsgCursor(long v) {
        if (v <= 0) return;
        SharedPreferences p = sp;
        if (p != null) p.edit().putLong("msgCursor2", v).apply();
    }

    /** 把旧的（被污染过的）游标清掉，下次从 0 重新同步 */
    public static void resetMsgCursor() {
        SharedPreferences p = sp;
        if (p != null) p.edit().remove("msgCursor").remove("msgCursor2")
                .remove("cursor:readVersion").remove("cursor:notifyVersion")
                .remove("cursor:strangerVersion").remove("cursor:convVersion").apply();
    }

    /**
     * get_user_message 的另外三个游标（readVersion / notifyVersion / strangerVersion）。
     *
     * 网页端把「已读」「通知」「陌生人箱」拆成三条独立的版本线，各自只回自己的 diff。
     * 全都得落盘：少传一个，服务端就会把那一类当首次同步重发一遍（流量翻倍）。
     */
    public static long cursorOf(String name) {
        SharedPreferences p = sp;
        return p == null ? 0L : p.getLong("cursor:" + name, 0L);
    }

    public static void setCursorOf(String name, long v) {
        if (name == null || v <= 0) return;
        SharedPreferences p = sp;
        if (p != null) p.edit().putLong("cursor:" + name, v).apply();
    }

    /**
     * 收件箱序号：必须落盘。
     * 插件那边记着「我处理到第几号」，如果 App 重启后序号从 1 重新数，
     * 插件拿着一个很大的旧光标来问「比我新的有哪些」，永远问不到东西 ——
     * 表现就是「日志里明明扫到新消息，但一条都没交给 dsh」。
     */
    public static long inboxSeq() {
        SharedPreferences p = sp;
        return p == null ? 0L : p.getLong("inboxSeq", 0L);
    }

    public static void setInboxSeq(long v) {
        if (v <= 0) return;
        SharedPreferences p = sp;
        if (p != null) p.edit().putLong("inboxSeq", v).apply();
    }

    public static SharedPreferences sp() {
        return sp;
    }

    public static void reload() {
        if (sp == null) return;
        String oldToken = token;
        String oldUid = uid;
        token = sp.getString("token", "");
        uid = sp.getString("uid", "");
        cookie = sp.getString("cookie", "");
        myNick = sp.getString("selfName", "");
        selfDouyinId = sp.getString("selfDouyinId", "");
        myAvatar = sp.getString("selfAvatar", "");
        bubbleId = sp.getString("bubbleId", "");
        bubbleSource = sp.getString("bubbleSource", "");
        bubbleExp = sp.getLong("bubbleExp", 0L);
        myRegisterTime = sp.getLong("selfReg", 0L);
        myRegisterText = sp.getString("regText", "");
        myRealName = sp.getString("realName", "");
        myIdCard = sp.getString("idCard", "");
        myMobile = sp.getString("mobile", "");
        myRegionCode = sp.getString("regionCode", "");
        myRegion = sp.getString("region", "");
        myRegionDetail = sp.getString("regionDetail", "");
        /*
         * 换了账号（或者同账号重新登录换了 token），所有跟着登录态走的
         * 缓存都得扔掉：共用的 ImClient、会话列表、网页查到的昵称表、
         * 上次的游标。不然界面会拿旧号的会话/昵称往上画。
         */
        /*
         * 「换号」只在**已经有登录态**且 token/uid 真的变了才算。
         * 冷启动时静态字段是空、SP 里是上次的登录态，oldToken=""→newToken=真值，
         * 这不算换号（否则每次开 App 都会把刚从 SP 读出来的资料清掉）。
         * 只有 oldToken 非空且和新的不同，才是用户真的切了账号（m07806-1）。
         */
        boolean hadLogin = oldToken != null && !oldToken.isEmpty();
        boolean changed = hadLogin
                && (!(oldToken == null ? "" : oldToken).equals(token == null ? "" : token)
                    || !(oldUid == null ? "" : oldUid).equals(uid == null ? "" : uid));
        if (changed) {
            client = null;
            synchronized (convs) { convs.clear(); }
            convLoaded = false;
            convLoading = false;
            NAME_CACHE.clear();
            MEMBER_NAMES.clear();
            MEMBER_SEC.clear();
            ImClient.selfNameCache = "";
            /*
             * 换号了，selfXxx 那一串还是上一个号的资料（m07806-1）。
             * 以前只读 SP 的固定 key，reload 里虽然清了 client/convs，
             * 却把旧号存的 selfName/selfAvatar/实名…照单全收进内存，
             * 于是新号界面上显示的是旧号的名字、头像、注册时间。
             * 这里把内存和 SP 里的账号资料一起清掉，等 refreshNamesByWeb /
             * syncProfileExtra 拉到新号的真值再写回去。
             * 注意：promptAll（AI 人设）是全局的，不跟着账号走，绝不能清。
             */
            clearProfileForSwitch();
        }
    }

    /** 换号时清掉跟随登录态的账号资料（不动全局的人设 / 密钥 / 设置） */
    private static void clearProfileForSwitch() {
        myNick = "";
        selfSecUid = "";
        selfDouyinId = "";
        myAvatar = "";
        bubbleId = "";
        bubbleSource = "";
        bubbleExp = 0L;
        myRegisterTime = 0L;
        myRegisterText = "";
        myRealName = "";
        myIdCard = "";
        myMobile = "";
        myRegionCode = "";
        myRegion = "";
        myRegionDetail = "";
        ImClient.selfNameCache = "";
        if (sp != null) {
            String[] keys = {"selfName", "selfSecUid", "selfDouyinId", "selfAvatar",
                    "bubbleId", "bubbleSource", "bubbleExp", "selfReg", "regText",
                    "realName", "idCard", "mobile", "regionCode", "region", "regionDetail"};
            SharedPreferences.Editor e = sp.edit();
            for (String k : keys) e.remove(k);
            e.apply();
        }
    }

    public static boolean logged() {
        return token != null && !token.isEmpty();
    }

    public static void save(String k, String v) {
        if (sp != null) sp.edit().putString(k, v).apply();
    }

    public static int historyPageSize() {
        return sp == null ? 50 : Math.max(10, Math.min(200, sp.getInt("historyPage", 50)));
    }

    public static void setHistoryPageSize(int v) {
        if (sp != null) sp.edit().putInt("historyPage", v).apply();
    }

    // ---------------------------------------------------------- 本地接口密钥
    //
    // 以前密钥是写死的 "douim-local-1"，在 App 和插件里各硬编码一份 ——
    // 换个 dsh 就得改代码，而且谁都能猜到。
    // 现在改成：App 第一次启动时随机生成 32 位十六进制，存在 sp 里；
    // 插件不知道密钥时先敲 /handshake（不带 key），App 把密钥交给它，
    // 之后所有的 /inbox、/send 都用这个密钥。
    //
    // 门槛：/handshake 只有「在同一台机器上、能连到 127.0.0.1:端口」的人能敲到，
    // 因为接口本身只 bind 在环回地址，外网根本够不着。

    /** 本地接口密钥；没生成过就现造一个 */
    public static String localKey() {
        if (sp == null) return "douim-local-1";
        String k = sp.getString("localKey", "");
        if (k != null && k.length() >= 16) return k;
        k = newLocalKey();
        sp.edit().putString("localKey", k).apply();
        return k;
    }

    /** 换一把新密钥（旧插件下次握手会自动拿到新的） */
    public static String resetLocalKey() {
        String k = newLocalKey();
        if (sp != null) sp.edit().putString("localKey", k).apply();
        return k;
    }

    /** 32 位十六进制，用 SecureRandom 造，别用 Random */
    public static String newLocalKey() {
        byte[] buf = new byte[16];
        try {
            java.security.SecureRandom r = new java.security.SecureRandom();
            r.nextBytes(buf);
        } catch (Throwable t) {
            long a = System.nanoTime();
            for (int i = 0; i < buf.length; i++) {
                a = a * 6364136223846793005L + 1442695040888963407L;
                buf[i] = (byte) (a >>> 33);
            }
        }
        StringBuilder sb = new StringBuilder(buf.length * 2);
        for (byte b : buf) {
            int v = b & 0xFF;
            if (v < 16) sb.append('0');
            sb.append(Integer.toHexString(v));
        }
        return sb.toString();
    }

    // ---------------------------------------------------------- 本地接口端口

    /** 本地 HTTP 接口端口（给 dsh 插件用），默认 8791 */
    public static int apiPort() {
        return sp == null ? 8791 : Math.max(1024, Math.min(65535, sp.getInt("apiPort", 8791)));
    }

    public static void setApiPort(int v) {
        if (sp != null) sp.edit().putInt("apiPort", Math.max(1024, Math.min(65535, v))).apply();
    }

    // ---------------------------------------------------------- 管理员账号

    /** 管理员 uid 列表（这些人发指令也生效），逗号/空格分隔存在 sp 里 */
    public static String adminRaw() {
        return sp == null ? "" : sp.getString("admins", "");
    }

    public static void setAdminRaw(String raw) {
        if (sp != null) sp.edit().putString("admins", raw == null ? "" : raw.trim()).apply();
    }

    /** 判断某个 uid 是不是管理员 */
    public static boolean isAdmin(long uid) {
        if (uid == 0) return false;
        String raw = adminRaw();
        if (raw.isEmpty()) return false;
        for (String part : raw.split("[,，\\s]+")) {
            if (part.isEmpty()) continue;
            try {
                if (Long.parseLong(part.trim()) == uid) return true;
            } catch (NumberFormatException ignored) { }
        }
        return false;
    }

    // ---------------------------------------------------------- 代聊提示词

    /** 默认的上下文开头（支持 {{count}} {{who}} {{kind}} {{at}} 占位符） */
    public static final String DEFAULT_PROMPT_HEAD =
            "下面是抖音的聊天记录，共 {{count}} 条，按时间正序，最后一条最新。\n"
            + "会话：{{who}}{{kind}}。\n"
            + "别人说话前缀是对方昵称或 uid，我说话前缀是\"我\"。\n"
            + "{{at}}";

    /** 默认的上下文结尾（告诉模型该怎么回，以及怎么发包） */
    public static final String DEFAULT_PROMPT_TAIL =
            "——\n"
            + "你现在就在这个抖音会话里，直接开口回复：只输出要发出去的那段话。\n"
            + "不要写\"回复：\"、不要解释、不要用 markdown 代码块、不要加引号。\n"
            + "像人打字，短句，能一句话说完就别写三段。对方只是闲聊就正常接话。\n"
            + "\n"
            + "想发卡片就单独写一行：[[card:类型]]{完整JSON}\n"
            + "例如网页卡：[[card:web]]{\"type\":0,\"instruction_type\":0,\"item_type_local\":-1,\"text\":\"这里填url\",\"createdAt\":0,\"is_card\":false,\"msgHint\":\"\",\"aweType\":700,\"updateConversationTime\":true}\n"
            + "例如用户名片：[[card:25]]{\"aweType\":2502,\"uid\":\"数字uid\",\"name\":\"昵称\"}\n"
            + "常用类型：7 文本 / 25 用户名片 / web 网页卡 / 22 音乐 / 8 视频 / 77 图集 / 5 表情。\n"
            + "卡片那一行不要包在别的句子里，JSON 必须是合法的单行 JSON。\n"
            + "不想发卡就正常说话，别硬塞卡片。";

    /** 合并后的默认提示词（用户要求两个框合成一个） */
    public static final String DEFAULT_PROMPT_ALL =
            "下面是抖音的聊天记录，共 {{count}} 条，按时间正序，最后一条最新。\n"
            + "会话：{{who}}{{kind}}。\n"
            + "别人说话前缀是对方昵称或 uid，我说话前缀是\"我\"。\n"
            + "现在是 {{now}}。\n"
            + "{{at}}\n"
            + "——\n"
            + "你现在就在这个抖音会话里，直接开口回复：只输出要发出去的那段话。\n"
            + "不要写\"回复：\"、不要解释、不要用 markdown 代码块、不要加引号。\n"
            + "像人打字，短句，能一句话说完就别写三段。对方只是闲聊就正常接话。\n"
            + "看上面记录再答：记录里没提过的事别编。记录很少（刚加好友、刚开新对话）"
            + "就先接住对方这句，别假装很熟、别猜之前聊过什么。只回一次，别连着发好几条。\n"
            + "\n"
            + "想发卡片就单独写一行：[[card:类型]]{完整JSON}\n"
            + "例如网页卡：[[card:web]]{\"type\":0,\"instruction_type\":0,\"item_type_local\":-1,\"text\":\"这里填url\",\"createdAt\":0,\"is_card\":false,\"msgHint\":\"\",\"aweType\":700,\"updateConversationTime\":true}\n"
            + "（网页卡就是把网址填进 text，抖音自己抓标题和封面，别自己编 title）\n"
            + "例如用户名片：[[card:25]]{\"aweType\":2502,\"uid\":\"数字uid\",\"name\":\"昵称\"}\n"
            + "常用类型：7 文本 / 21 直播间 / 25 用户名片 / web 网页卡 / 22 音乐 / 8 视频 / 77 图集 / 5 表情。\n"
            + "要 @ 某人（蓝字、对方点一下能进主页）就发：[[card:at]]{\"uid\":\"数字uid\",\"text\":\"要@的话\"}\n"
            + "记录里每一行都写着「名字(uid 数字) HH:mm」，要 @ 谁就用那一行括号里的数字 uid，别用昵称。\n"
            + "卡片那一行不要包在别的句子里，JSON 必须是合法的单行 JSON。\n"
            + "不想发卡就正常说话，别硬塞卡片。";

    /**
     * 分段回复（[fd]）开关，默认开。
     *
     * 用户 m01864 第 4 条：机器人一口气连发好几条会把会话刷屏，要能关掉。
     * 关掉之后提示词里会明确告诉模型「[fd] 不能用，只能回一条」，
     * 插件那边也不会再按 [fd] 切开（双保险，模型不听话时也不会连发）。
     */
    public static boolean fdSplit() {
        /*
         * 默认关（m02557-1）。
         *
         * 原来默认 true，于是模型爱写 [fd] 分段、插件就把一条回复拆成五六条发出去，
         * 用户根本没开过这个开关却看到机器人在刷屏。分段是「想要的人自己开」的功能，
         * 默认必须是关的。
         */
        return sp != null && sp.getBoolean("fdSplit", false);
    }

    public static void setFdSplit(boolean v) {
        if (sp != null) {
            sp.edit().putBoolean("fdSplit", v)
                    // 用户下一次跟 AI 说话时把这次切换塞进提示词，只塞一次
                    .putString("fdSwitchNotice", v ? "on" : "off").apply();
        }
    }

    /** 取走「分段回复开关刚被切换」的一次性提示；读了就清，不会重复塞。 */
    public static String takeFdSwitchNotice() {
        if (sp == null) return null;
        String v = sp.getString("fdSwitchNotice", null);
        if (v != null) sp.edit().remove("fdSwitchNotice").apply();
        return v;
    }

    /**
     * 机器人回话时自动引用「提问的那条消息」（用户 m02102-3，默认关）。
     *
     * 开了之后插件回传 ref=收到的 msgId，App 发出去就挂 ref_msg_info ——
     * 群里同时几个人说话时，一眼能看出这句在回谁。
     */
    public static boolean aiQuote() {
        return sp != null && sp.getBoolean("aiQuote", false);
    }

    public static void setAiQuote(boolean v) {
        if (sp != null) sp.edit().putBoolean("aiQuote", v).apply();
    }

    /**
     * 媒体缓存开关（用户 m02102 第 4 条，默认开）。
     *
     * 关掉之后不再主动下载图片 / 视频封面 / 表情包 —— 已经缓存过的照常能看。
     * 是「省流量」开关，不是「删缓存」开关，清地方走设置页那个按钮。
     */
    public static boolean mediaCache() {
        return sp == null || sp.getBoolean("mediaCache", true);
    }

    public static void setMediaCache(boolean v) {
        if (sp != null) sp.edit().putBoolean("mediaCache", v).apply();
    }

    /** 缓存上限，单位 MB，默认 200，范围 20~2000 */
    public static int mediaCacheMaxMb() {
        return sp == null ? 200 : sp.getInt("mediaCacheMaxMb", 200);
    }

    public static void setMediaCacheMaxMb(int v) {
        if (v < 20) v = 20;
        if (v > 2000) v = 2000;
        if (sp != null) sp.edit().putInt("mediaCacheMaxMb", v).apply();
    }

    public static long mediaCacheMaxBytes() {
        return mediaCacheMaxMb() * 1048576L;
    }

    /** 插件真正拿到的提示词 = 用户写的那段 + 一条按开关生成的 [fd] 规则 */
    /**
     * 发给模型的完整提示词（第 4 条重做）。
     *
     * 以前这里返回的是 promptAll()，也就是**用户那个框里的全文**。
     * 那个框里塞着聊天记录格式、时间、@ 语法、卡片协议一大堆 ——
     * 用户想改一句人设，得在两百字里找到能改的那一句，还容易把
     * [[card:26]] 那段 JSON 示例改坏。
     *
     * 现在分成两段，各管各的：
     *   ① 协议段：{@link #DEFAULT_PROMPT_ALL}，**引擎自己拼**，用户看不到也改不着。
     *      聊天记录格式、{{now}}、@ 语法、卡片协议全在里面。
     *   ② 人设段：用户在框里填的那几句话，原样接在后面。
     *
     * 顺序很重要：先给协议（怎么说、能发什么），再给人设（用什么语气说）。
     * 反过来的话模型会把人设当成"内容"复述出来。
     */
    public static String effectivePrompt() {
        StringBuilder sb = new StringBuilder(DEFAULT_PROMPT_ALL);
        String persona = promptAll();
        if (persona != null && !persona.trim().isEmpty()) {
            sb.append("\n\n【你的人设】\n").append(persona.trim());
        }
        String rule;
        if (fdSplit()) {
            rule = "需要分成几段说的时候，每段前面加 [fd]，写成 [fd]第一句 换行 [fd]第二句，"
                    + "会按顺序分成几条发出去。不需要分段就别加 [fd]，一条说完。";
        } else {
            rule = "不要使用 [fd]，连 [fd] 这两个字都不要写，也不要把一条回复拆成好几条发。"
                    + "一次只回一条消息，把想说的都写在这一条里，尽量简短。";
        }
        return sb.append("\n").append(rule).toString();
    }

    /**
     * 用户填的**人设**提示词（第 4 条）。
     *
     * 这个框只放"你是什么样的人、怎么说话"，不再放聊天记录格式和卡片协议 ——
     * 那些是引擎的事，见 {@link #effectivePrompt()} 里的 DEFAULT_PROMPT_ALL。
     *
     * 空串 = 没有人设，不报错。
     */
    public static String promptAll() {
        if (sp == null) return "";
        String v = sp.getString("promptAll", "");
        return v == null ? "" : v;
    }

    /** 有没有填过人设 */
    public static boolean hasPersona() {
        String p = promptAll();
        return p != null && !p.trim().isEmpty();
    }

    /**
     * 存提示词。空串**不写**——以前这里照存，于是插件 POST 一个空的 promptAll
     * 或者用户在编辑框里手滑清空再保存，就把整段提示词抹成空，界面上读出来
     * 又变回默认值，用户看到的就是「我的提示词莫名其妙没了」（m06177-3）。
     * 想恢复默认请用 resetPrompt()，它写的是 DEFAULT_PROMPT_ALL。
     */
    public static void setPromptAll(String v) {
        if (sp == null) return;
        String t = v == null ? "" : v;
        if (t.trim().isEmpty()) return;
        /*
         * m07806-4：人设必须用 commit() 同步落盘。
         * 以前用 apply()（异步），刚保存完人设就赶上会话列表崩溃，
         * 排队中的写还没落盘进程就没了 —— 用户重开就看到「人设没了」。
         * 人设写入不频繁，同步写一下完全值得。
         */
        sp.edit().putString("promptAll", t).commit();
    }

    public static String promptHead() {
        // 合并版优先：用户现在只填一个框，整段都放 head，tail 留空
        if (sp != null) {
            String all = sp.getString("promptAll", "");
            if (all != null && !all.isEmpty()) return all;
        }
        // 协议段固定，不再从磁盘读 —— 见 effectivePrompt() 的注释
        return DEFAULT_PROMPT_HEAD;
    }

    /** 同 setPromptAll：空串不写，否则会把整段提示词抹掉 */
    public static void setPromptHead(String v) {
        setPromptAll(v);
    }

    public static String promptTail() {
        if (sp != null) {
            String all = sp.getString("promptAll", "");
            if (all != null && !all.isEmpty()) return "";
        }
        // 结尾那段协议也是固定的；人设由 effectivePrompt() 拼进去
        return DEFAULT_PROMPT_TAIL;
    }

    public static void setPromptTail(String v) {
        // 合并成一个框之后，尾巴并进 promptAll，这里只留兼容
        if (sp != null && v != null && !v.isEmpty()
                && !promptAll().contains(v)) {
            sp.edit().putString("promptAll", promptAll() + "\n" + v).apply();
        }
    }

    // ---------------------------------------------------------- 白名单

    /** 白名单会话 id（逗号/换行分隔）；空 = 全部响应 */
    public static String whitelistRaw() {
        return sp == null ? "" : sp.getString("whitelist", "");
    }

    public static void setWhitelistRaw(String raw) {
        if (sp != null) sp.edit().putString("whitelist", raw == null ? "" : raw.trim()).apply();
    }

    // ---------------------------------------------------------- 隐藏的会话（第 3 条）

    /**
     * 被本地隐藏的会话 id（逗号/换行分隔）。
     *
     * 和黑名单是两件事，别混：
     *   黑名单 = 代聊引擎不回它（业务逻辑）
     *   隐藏   = 聊天页列表里不显示它（界面过滤）
     *
     * 用户第 3 条的原话是「不在聊天页显示，不会取关啥的」—— 纯本地过滤，
     * 一个请求都不发，服务端完全不知道。想恢复随时清空这份名单。
     */
    public static String hiddenRaw() {
        return sp == null ? "" : sp.getString("hidden", "");
    }

    public static void setHiddenRaw(String raw) {
        if (sp != null) sp.edit().putString("hidden", raw == null ? "" : raw.trim()).apply();
    }

    public static boolean isHidden(String convId) {
        if (convId == null || convId.isEmpty()) return false;
        for (String one : hiddenRaw().split("[,，\\s]+")) {
            if (!one.isEmpty() && one.equals(convId.trim())) return true;
        }
        return false;
    }

    /** 隐藏一个会话；返回隐藏后的条数 */
    public static int hideConv(String convId) {
        String id = convId == null ? "" : convId.trim();
        if (id.isEmpty()) return 0;
        if (isHidden(id)) return hiddenRaw().split("[,，\\s]+").length;
        String cur = hiddenRaw();
        setHiddenRaw(cur.trim().isEmpty() ? id : cur.trim() + "," + id);
        /*
         * convs 是共享的 ArrayList：聊天页主线程在 refilter() 里遍历它，
         * 后台刷新线程在 clear/addAll。隐藏会话时 remove 必须和它们上同一把锁，
         * 否则 ConcurrentModificationException —— 就是「隐藏一个会话再切页就崩」（m07806-4）。
         */
        synchronized (convs) {
            ImClient.Conv drop = null;
            for (ImClient.Conv cv : convs) {
                if (cv != null && id.equals(cv.conversationId)) { drop = cv; break; }
            }
            if (drop != null) convs.remove(drop);
        }
        return hiddenRaw().split("[,，\\s]+").length;
    }

    /** 取消隐藏一个会话 */
    public static void unhideConv(String convId) {
        String id = convId == null ? "" : convId.trim();
        StringBuilder sb = new StringBuilder();
        for (String one : hiddenRaw().split("[,，\\s]+")) {
            if (one.isEmpty() || one.equals(id)) continue;
            if (sb.length() > 0) sb.append(',');
            sb.append(one);
        }
        setHiddenRaw(sb.toString());
    }

    /** 已隐藏多少个（设置页显示用） */
    public static int hiddenCount() {
        int n = 0;
        for (String one : hiddenRaw().split("[,，\\s]+")) if (!one.isEmpty()) n++;
        return n;
    }

    // ---------------------------------------------------------- 黑名单

    /** 黑名单会话 id（逗号/换行分隔）；命中的会话一律不回 */
    public static String blacklistRaw() {
        return sp == null ? "" : sp.getString("blacklist", "");
    }

    public static void setBlacklistRaw(String raw) {
        if (sp != null) sp.edit().putString("blacklist", raw == null ? "" : raw.trim()).apply();
    }

    /** 往白名单里加一条（已存在就不重复加）；返回加完后的全文 */
    public static String whiteAdd(String convId) {
        String id = convId == null ? "" : convId.trim();
        if (id.isEmpty()) return whitelistRaw();
        String cur = whitelistRaw();
        for (String one : cur.split("[,，\\s]+")) {
            if (one.equals(id)) return cur;
        }
        String next = cur.trim().isEmpty() ? id : cur.trim() + "," + id;
        setWhitelistRaw(next);
        return next;
    }

    /** 从白名单里删一条；返回删完后的全文 */
    public static String whiteRemove(String convId) {
        String id = convId == null ? "" : convId.trim();
        String cur = whitelistRaw();
        if (id.isEmpty() || cur.trim().isEmpty()) return cur;
        StringBuilder sb = new StringBuilder();
        for (String one : cur.split("[,，\\s]+")) {
            if (one.isEmpty() || one.equals(id)) continue;
            if (sb.length() > 0) sb.append(',');
            sb.append(one);
        }
        setWhitelistRaw(sb.toString());
        return sb.toString();
    }

    /** 这个会话是否在白名单里（名单空 = 全放行，返回 false） */
    public static boolean isWhite(String convId) {
        if (convId == null || convId.isEmpty()) return false;
        for (String one : whitelistRaw().split("[,，\\s]+")) {
            if (!one.isEmpty() && (one.equals(convId) || convId.contains(one))) return true;
        }
        return false;
    }

    /** 往黑名单里加一条（已存在就不重复加）；返回加完后的全文 */
    public static String blackAdd(String convId) {
        String id = convId == null ? "" : convId.trim();
        if (id.isEmpty()) return blacklistRaw();
        String cur = blacklistRaw();
        for (String one : cur.split("[,，\\s]+")) {
            if (one.equals(id)) return cur;
        }
        String next = cur.trim().isEmpty() ? id : cur.trim() + "," + id;
        setBlacklistRaw(next);
        return next;
    }

    /** 从黑名单里删一条；返回删完后的全文 */
    public static String blackRemove(String convId) {
        String id = convId == null ? "" : convId.trim();
        String cur = blacklistRaw();
        if (id.isEmpty() || cur.trim().isEmpty()) return cur;
        StringBuilder sb = new StringBuilder();
        for (String one : cur.split("[,，\\s]+")) {
            if (one.isEmpty() || one.equals(id)) continue;
            if (sb.length() > 0) sb.append(',');
            sb.append(one);
        }
        setBlacklistRaw(sb.toString());
        return sb.toString();
    }

    /** 这个会话是否在黑名单里 */
    public static boolean isBlack(String convId) {
        if (convId == null || convId.isEmpty()) return false;
        for (String one : blacklistRaw().split("[,，\\s]+")) {
            if (!one.isEmpty() && (one.equals(convId) || convId.contains(one))) return true;
        }
        return false;
    }

    /**
     * 群里是否必须 @ 才回。
     * true（默认）= 只有 @ 我，或者群在白名单里，才回；
     * false = 群里任何消息都回（容易刷屏，慎用）。
     */
    public static boolean groupAtOnly() {
        return sp == null || sp.getBoolean("groupAtOnly", true);
    }

    public static void setGroupAtOnly(boolean v) {
        if (sp != null) sp.edit().putBoolean("groupAtOnly", v).apply();
    }

    // ---------------------------------------------------------- 兜底模型

    /** 代聊上下文条数（默认 60） */
    public static int contextSize() {
        return sp == null ? 60 : Math.max(4, Math.min(200, sp.getInt("contextSize", 60)));
    }

    public static void setContextSize(int v) {
        if (sp != null) sp.edit().putInt("contextSize", Math.max(4, Math.min(200, v))).apply();
    }

    public static String apiBase() {
        return sp == null ? "" : sp.getString("apiBase", "");
    }

    public static void setApiBase(String v) {
        if (sp != null) sp.edit().putString("apiBase", v == null ? "" : v.trim()).apply();
    }

    public static String apiKey() {
        return sp == null ? "" : sp.getString("apiKey", "");
    }

    public static void setApiKey(String v) {
        if (sp != null) sp.edit().putString("apiKey", v == null ? "" : v.trim()).apply();
    }

    public static String apiModel() {
        return sp == null ? "" : sp.getString("apiModel", "");
    }

    public static void setApiModel(String v) {
        if (sp != null) sp.edit().putString("apiModel", v == null ? "" : v.trim()).apply();
    }

    /**
     * 选中的平台 id（API 页存，见 ApiCatalog 的 82 家）。
     *
     * 为什么不从 base 反推平台：好几家共用同一个 base（比如 opencode 的
     * zen 和 go 是两条不同配额的路），只看地址分不清是哪一家，配额和
     * 免密钥与否都会判断错。所以平台是独立存的一位。
     */
    public static String apiPlatform() {
        return sp == null ? "" : sp.getString("apiPlatform", "");
    }

    public static void setApiPlatform(String v) {
        if (sp != null) sp.edit().putString("apiPlatform", v == null ? "" : v.trim()).apply();
    }

    /** 这条平台走哪条 wire：openai-chat / anthropic-messages / openai-responses */
    public static String apiWire() {
        String v = sp == null ? "" : sp.getString("apiWire", "");
        return v == null || v.isEmpty() ? "openai-chat" : v;
    }

    public static void setApiWire(String v) {
        if (sp != null) sp.edit().putString("apiWire", v == null ? "" : v.trim()).apply();
    }

    /**
     * 这个平台是不是免密钥（opencode / 本地三种）。
     *
     * 插件那边只认 base+key+model 三样，免密钥的通道要发一整套指纹头，
     * 它自己拼不出来，所以由 /config 把这个标志下发过去。
     */
    public static boolean apiKeyless() {
        return sp != null && sp.getBoolean("apiKeyless", false);
    }

    public static void setApiKeyless(boolean v) {
        if (sp != null) sp.edit().putBoolean("apiKeyless", v).apply();
    }

    // ---------------------------------------------------------- 登录通道

    /**
     * 登录账号表 —— 一个平台可以有多个账号。
     *
     * 上一版只按平台存一份（`cred:codearts`），所以同一个平台的第二个账号
     * 会把第一个覆盖掉，而用户看到的只是「登录成功了，但账号还是原来那个」。
     *
     * 现在每个账号有独立的 accountId（平台 id + 序号），凭据、登录时间、
     * 昵称分开存。列表里能看到这个平台下所有账号，点哪个用哪个。
     */

    /** 某个平台下所有账号的 id，形如 ["codearts#1", "codearts#2"] */
    public static java.util.List<String> accountsOf(String channelId) {
        java.util.List<String> out = new java.util.ArrayList<String>();
        if (sp == null || channelId == null || channelId.isEmpty()) return out;
        String raw = sp.getString("accs:" + channelId, "");
        if (raw == null || raw.isEmpty()) return out;
        for (String one : raw.split(",")) {
            String t = one.trim();
            if (!t.isEmpty()) out.add(t);
        }
        return out;
    }

    private static void setAccountsOf(String channelId, java.util.List<String> ids) {
        if (sp == null || channelId == null) return;
        StringBuilder sb = new StringBuilder();
        for (String id : ids) {
            if (sb.length() > 0) sb.append(',');
            sb.append(id);
        }
        sp.edit().putString("accs:" + channelId, sb.toString()).apply();
    }

    /**
     * 新增一个账号，返回它的 id。
     *
     * 序号取「现有最大 + 1」而不是「数量 + 1」—— 删掉中间一个之后
     * 用数量算会撞上还活着的那个 id。
     */
    public static String newAccount(String channelId) {
        java.util.List<String> ids = accountsOf(channelId);
        int max = 0;
        for (String id : ids) {
            int at = id.indexOf('#');
            if (at < 0) continue;
            try { max = Math.max(max, Integer.parseInt(id.substring(at + 1))); }
            catch (Throwable ignored) { }
        }
        String nid = channelId + "#" + (max + 1);
        ids.add(nid);
        setAccountsOf(channelId, ids);
        return nid;
    }

    public static void removeAccount(String channelId, String accountId) {
        java.util.List<String> ids = accountsOf(channelId);
        ids.remove(accountId);
        setAccountsOf(channelId, ids);
        if (sp != null) {
            sp.edit().remove("cred:" + accountId)
              .remove("credAt:" + accountId)
              .remove("credName:" + accountId)
              .apply();
        }
    }

    /** 凭据：按账号 id 存 */
    public static String accountCred(String accountId) {
        if (sp == null || accountId == null || accountId.isEmpty()) return "";
        return sp.getString("cred:" + accountId, "");
    }

    public static void setAccountCred(String accountId, String v) {
        if (sp == null || accountId == null || accountId.isEmpty()) return;
        sp.edit().putString("cred:" + accountId, v == null ? "" : v).apply();
    }

    public static long accountAt(String accountId) {
        if (sp == null || accountId == null) return 0L;
        return sp.getLong("credAt:" + accountId, 0L);
    }

    public static void setAccountAt(String accountId, long v) {
        if (sp == null || accountId == null) return;
        sp.edit().putLong("credAt:" + accountId, v).apply();
    }

    /** 账号显示名（登录成功后从凭据里猜的，猜不到就显示序号） */
    public static String accountName(String accountId) {
        if (sp == null || accountId == null) return "";
        String v = sp.getString("credName:" + accountId, "");
        return v == null ? "" : v;
    }

    public static void setAccountName(String accountId, String v) {
        if (sp == null || accountId == null) return;
        sp.edit().putString("credName:" + accountId, v == null ? "" : v.trim()).apply();
    }

    /** 兼容：老调用点传平台 id，这里返回该平台最新那个账号的凭据 */
    public static String loginCred(String channelId) {
        java.util.List<String> ids = accountsOf(channelId);
        if (ids.isEmpty()) return "";
        return accountCred(ids.get(ids.size() - 1));
    }

    public static void setLoginCred(String channelId, String v) {
        java.util.List<String> ids = accountsOf(channelId);
        if (ids.isEmpty()) {
            String nid = newAccount(channelId);
            setAccountCred(nid, v);
            setAccountAt(nid, System.currentTimeMillis());
            return;
        }
        setAccountCred(ids.get(ids.size() - 1), v);
        setAccountAt(ids.get(ids.size() - 1), System.currentTimeMillis());
    }

    public static long loginAt(String channelId) {
        java.util.List<String> ids = accountsOf(channelId);
        if (ids.isEmpty()) return 0L;
        return accountAt(ids.get(ids.size() - 1));
    }

    public static void setLoginAt(String channelId, long v) {
        java.util.List<String> ids = accountsOf(channelId);
        if (ids.isEmpty()) {
            String nid = newAccount(channelId);
            setAccountAt(nid, v);
            return;
        }
        setAccountAt(ids.get(ids.size() - 1), v);
    }

    /** 当前正在用的账号（accountId），空 = 没选 */
    public static String activeAccount() {
        return sp == null ? "" : sp.getString("activeAccount", "");
    }

    public static void setActiveAccount(String v) {
        if (sp != null) sp.edit().putString("activeAccount", v == null ? "" : v.trim()).apply();
    }

    /** 当前正在用哪个登录通道（空 = 没用登录通道，走 API/平台那套） */
    public static String loginChannel() {
        if (sp == null) return "douyin_search";
        String v = sp.getString("loginChannel", null);
        // 默认平台：抖音AI搜索，免登录直连，开箱即用
        return (v == null || v.isEmpty()) ? "douyin_search" : v;
    }

    public static void setLoginChannel(String v) {
        if (sp != null) sp.edit().putString("loginChannel", v == null ? "" : v.trim()).apply();
    }

    // ---------------------------------------------------------- 积分 / 自动签到

    /** 后台自动领积分，默认开。 */
    public static boolean autoCheckin() {
        return sp == null || sp.getBoolean("autoCheckin", true);
    }
    public static void setAutoCheckin(boolean v) {
        if (sp != null) sp.edit().putBoolean("autoCheckin", v).apply();
    }
    /** 上次自动签到日期（yyyy-MM-dd），每天一次。 */
    public static String lastCheckinDate() {
        return sp == null ? "" : sp.getString("lastCheckinDate", "");
    }
    public static void setLastCheckinDate(String v) {
        if (sp != null) sp.edit().putString("lastCheckinDate", v).apply();
    }
    public static String lastMagicCheckinDate() {
        return sp == null ? "" : sp.getString("lastMagicCheckinDate", "");
    }
    public static void setLastMagicCheckinDate(String v) {
        if (sp != null) sp.edit().putString("lastMagicCheckinDate", v).apply();
    }
    /** 单账号积分缓存。 */
    public static double accountCredit(String id) {
        if (sp == null || id == null) return 0;
        return sp.getFloat("credit:" + id, 0f);
    }
    public static void setAccountCredit(String id, double v) {
        if (sp == null || id == null) return;
        sp.edit().putFloat("credit:" + id, (float) v).apply();
    }
    /** 所有账号积分总和（CreditService 算好写进来）。 */
    public static double totalCredit() {
        return sp == null ? 0 : sp.getFloat("totalCredit", 0f);
    }
    public static void setTotalCredit(double v) {
        if (sp != null) sp.edit().putFloat("totalCredit", (float) v).apply();
    }
    /** 积分汇总上次更新时间（毫秒）。 */
    public static long creditUpdatedAt() {
        return sp == null ? 0 : sp.getLong("creditAt", 0L);
    }
    public static void setCreditUpdatedAt(long v) {
        if (sp != null) sp.edit().putLong("creditAt", v).apply();
    }
    /** dsh 备用 API：dsh 不通时 App 自己问模型用。 */
    public static String fallbackApiBase() {
        return sp == null ? "" : sp.getString("fallbackApiBase", "");
    }
    public static void setFallbackApiBase(String v) {
        if (sp != null) sp.edit().putString("fallbackApiBase", v == null ? "" : v.trim()).apply();
    }
    public static String fallbackApiKey() {
        return sp == null ? "" : sp.getString("fallbackApiKey", "");
    }
    public static void setFallbackApiKey(String v) {
        if (sp != null) sp.edit().putString("fallbackApiKey", v == null ? "" : v.trim()).apply();
    }
    public static String fallbackApiModel() {
        return sp == null ? "" : sp.getString("fallbackApiModel", "");
    }
    public static void setFallbackApiModel(String v) {
        if (sp != null) sp.edit().putString("fallbackApiModel", v == null ? "" : v.trim()).apply();
    }

    /** 当前登录通道选中的模型 */
    /** 「赞助」提示已被用户关掉（不再自动弹，卡片留着） */
    public static boolean sponsorHidden() {
        return sp != null && sp.getBoolean("sponsorHidden", false);
    }

    public static void setSponsorHidden(boolean v) {
        if (sp != null) sp.edit().putBoolean("sponsorHidden", v).apply();
    }

    /** 当前登录通道选中的模型 */
    public static String loginModel() {
        // 抖音ai搜索反代是免登录直连搜索框，没有真正的模型表；
        // 展示层统一叫「doubao ai」，免得显示「还没选」让人以为没配好。
        if ("douyin_search".equals(loginChannel())) return "doubao ai";
        return sp == null ? "" : sp.getString("loginModel", "");
    }

    public static void setLoginModel(String v) {
        if (sp != null) sp.edit().putString("loginModel", v == null ? "" : v.trim()).apply();
    }

    /** 每个会话上次拉到的最大 serverMsgId（落盘，重启后不用重新摸一遍） */
    /** sp 还没初始化时的内存兜底，保证同一次运行里水位至少是有效的 */
    private static final java.util.HashMap<String, Long> wmMem = new java.util.HashMap<String, Long>();

    public static long wm(String convId) {
        if (convId == null || convId.isEmpty()) return 0L;
        SharedPreferences p = sp;
        if (p != null) {
            long v = p.getLong("wm:" + convId, 0L);
            if (v > 0) return v;
        }
        Long m;
        synchronized (wmMem) { m = wmMem.get(convId); }
        return m == null ? 0L : m.longValue();
    }

    /** 会话内消息序号水位（index_in_conversation）。比 serverMsgId 好用：它连续，能从差值算出精确的新消息条数。 */
    public static long idx(String convId) {
        if (convId == null || convId.isEmpty()) return 0L;
        SharedPreferences p = sp;
        if (p != null) {
            long v = p.getLong("idx:" + convId, 0L);
            if (v > 0) return v;
        }
        Long m;
        synchronized (idxMem) { m = idxMem.get(convId); }
        return m == null ? 0L : m.longValue();
    }

    public static void setIdx(String convId, long v) {
        if (convId == null || convId.isEmpty() || v <= 0) return;
        synchronized (idxMem) { idxMem.put(convId, Long.valueOf(v)); }
        SharedPreferences p = sp;
        if (p != null) p.edit().putLong("idx:" + convId, v).apply();
    }

    private static final java.util.HashMap<String, Long> idxMem = new java.util.HashMap<String, Long>();

    public static void setWm(String convId, long v) {
        if (convId == null || convId.isEmpty() || v <= 0) return;
        synchronized (wmMem) { wmMem.put(convId, Long.valueOf(v)); }
        SharedPreferences p = sp;
        if (p != null) p.edit().putLong("wm:" + convId, v).apply();
    }

    public static ImClient.Conv findConv(String conversationId) {
        if (conversationId == null) return null;
        for (ImClient.Conv cv : convs) {
            if (conversationId.equals(cv.conversationId)) return cv;
        }
        return null;
    }
}
