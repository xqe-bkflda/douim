package com.douyin.im;

import java.util.ArrayList;
import java.util.List;

/**
 * 收件箱：别人发进来的消息，攒在这里等 DSH 那边来取。
 *
 * 为什么不在 AutoReply 里直接调 DSH —— 因为 DSH 跑在 proot 的 Node 里，
 * App 这边只能单向发 HTTP。所以反过来：App 只负责把消息排进队列，
 * 插件轮询 /inbox 取走，处理完再用 /send 把回复发回对应会话。
 */
public final class Inbox {

    private static final int MAX = 200;

    public static final class Entry {
        public long seq;
        public String convId = "";
        public int convType;
        public long shortId;
        public long sender;
        public String senderName = "";
        public String text = "";
        public long time;
        /** 这条消息里 @ 了我 */
        public boolean atMe;
        /** 这条是我本人发的（我自己的指令也要能被插件执行） */
        public boolean mine;
        /** 发件人在 App 的管理员名单里（App 判定，插件直接信这个） */
        public boolean admin;
        /** 图片消息的直链（type=2/14 的 resource_url.url_list[0]），让模型也能看图 */
        public String imgUrl = "";
        /**
         * 触发这条投递的消息的 serverMsgId（用户 m02102-3）。
         *
         * 插件开了「自动引用」时把它带回来，App 发消息时塞进 ref_msg_info，
         * 于是机器人的回复会引用提问者那句话。
         */
        public long msgId;

        /**
         * 消息类型（MessageBody 的 message_type）。
         *
         * 为什么要透给插件：astrbot 插件判断「进群/退群」靠 raw_message 的
         * post_type=notice，而抖音这边对应的是 **message_type=1（系统消息）**。
         * 插件拿到 1 就知道该按通知处理，不用猜文本。
         */
        public int msgType;
        /** 已经交给插件处理过（避免重复投） */
        public boolean taken;
    }

    private static final List<Entry> ITEMS = new ArrayList<Entry>();
    /**
     * volatile：长轮询在 GATE 里直接读它，绝不能去拿类锁 —— 见 waitForNew 的注释。
     * 初值从磁盘读：App 重启后序号必须接着往下数。
     * 如果从 0 重新数，插件记着的旧光标（比如 200）永远大于新序号，
     * /inbox?since=200 就永远返回空 —— 日志能扫到消息，但一条都不回。
     */
    private static volatile long seq = com.douyin.im.AppState.inboxSeq();

    /** 长轮询用：有新条目进来就 notifyAll，让 /inbox 立刻返回，不用干等超时 */
    private static final Object GATE = new Object();

    /**
     * 阻塞到「有 since 之后的新消息」或超时。最长 25 秒。
     *
     * 这里绝对不能在持有 GATE 的时候去调 lastSeq()/since() 这些 synchronized 方法：
     * push() 是 synchronized（拿 Inbox.class）然后进 synchronized(GATE) 做 notify，
     * 而本方法如果拿 GATE 再去要 Inbox.class，正好和它交叉 ——
     * 两边各持一把、各等一把，直接死锁。
     * 死锁之后 /status、/inbox 全部卡住，插件永远等不到回应，
     * 表现就是「有人 @ 我，但一句话都不回」。
     * 所以这里只读 volatile 的 seq，一把锁都不额外拿。
     */
    public static void waitForNew(long sinceSeq, long timeoutMs) {
        long deadline = System.currentTimeMillis() + Math.max(0L, Math.min(timeoutMs, 25000L));
        synchronized (GATE) {
            while (true) {
                long now = System.currentTimeMillis();
                if (now >= deadline) return;
                if (seq > sinceSeq) return;
                try {
                    GATE.wait(Math.min(deadline - now, 1000L));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }

    private Inbox() { }

    public static synchronized void push(String convId, int convType, long shortId,
                                        long sender, String senderName, String text, long time) {
        push(convId, convType, shortId, sender, senderName, text, time, false, false, false);
    }

    public static synchronized void push(String convId, int convType, long shortId,
                                        long sender, String senderName, String text, long time,
                                        boolean atMe) {
        push(convId, convType, shortId, sender, senderName, text, time, atMe, false, false);
    }

    public static synchronized void push(String convId, int convType, long shortId,
                                        long sender, String senderName, String text, long time,
                                        boolean atMe, boolean mine) {
        push(convId, convType, shortId, sender, senderName, text, time, atMe, mine, false);
    }

    public static synchronized void push(String convId, int convType, long shortId,
                                        long sender, String senderName, String text, long time,
                                        boolean atMe, boolean mine, boolean admin) {
        push(convId, convType, shortId, sender, senderName, text, time, atMe, mine, admin, "");
    }

    /** 带图片直链的重载：图 + 文字一起投给插件，模型就能看图 */
    public static synchronized void push(String convId, int convType, long shortId,
                                        long sender, String senderName, String text, long time,
                                        boolean atMe, boolean mine, boolean admin, String imgUrl) {
        push(convId, convType, shortId, sender, senderName, text, time,
                atMe, mine, admin, imgUrl, 0L);
    }

    /**
     * 最全的一个：带上触发消息的 serverMsgId。
     *
     * 引用功能（m02102-3）需要它 —— 插件回话时把这 id 带回来，
     * App 发出去时就能挂 ref_msg_info。其余调用点不需要引用，
     * 走上面那个少一个参数的重载，msgId 默认 0（= 不引用）。
     */
    public static synchronized void push(String convId, int convType, long shortId,
                                        long sender, String senderName, String text, long time,
                                        boolean atMe, boolean mine, boolean admin, String imgUrl,
                                        long msgId) {
        push(convId, convType, shortId, sender, senderName, text, time,
                atMe, mine, admin, imgUrl, msgId, 0);
    }

    /**
     * 最全的重载：再带上 message_type。
     *
     * 插件判断「系统通知」靠这个 —— 抖音的进群/退群是 message_type=1，
     * 没有 post_type 那种 notice 结构，所以必须把类型透过去，
     * 否则插件只能靠正则猜文本「xxx 加入了群聊」。
     */
    public static synchronized void push(String convId, int convType, long shortId,
                                        long sender, String senderName, String text, long time,
                                        boolean atMe, boolean mine, boolean admin, String imgUrl,
                                        long msgId, int msgType) {
        String u = imgUrl == null ? "" : imgUrl.trim();
        if ((text == null || text.trim().isEmpty()) && u.isEmpty()) return;
        // 同一会话同一个人同一句话短时间内重复进来，丢掉
        for (int i = ITEMS.size() - 1; i >= 0 && i >= ITEMS.size() - 8; i--) {
            Entry e = ITEMS.get(i);
            if (e.sender == sender && e.convId.equals(convId) && e.text.equals(text)
                    && e.imgUrl.equals(u)
                    && Math.abs(e.time - time) < 5000) {
                return;
            }
        }
        Entry e = new Entry();
        e.seq = ++seq;
        com.douyin.im.AppState.setInboxSeq(seq);
        e.convId = convId;
        e.convType = convType;
        e.shortId = shortId;
        e.sender = sender;
        e.senderName = senderName == null ? "" : senderName;
        e.text = text;
        e.time = time;
        e.atMe = atMe;
        e.mine = mine;
        e.admin = admin;
        e.imgUrl = u;
        e.msgId = msgId;
        e.msgType = msgType;
        ITEMS.add(e);
        if (ITEMS.size() > MAX) ITEMS.subList(0, ITEMS.size() - MAX).clear();
        synchronized (GATE) { GATE.notifyAll(); }
    }

    /** since 之后的条目（只给没被取过的） */
    public static synchronized List<Entry> since(long since) {
        List<Entry> out = new ArrayList<Entry>();
        for (Entry e : ITEMS) {
            if (e.seq > since && !e.taken) out.add(e);
        }
        return out;
    }

    public static synchronized void markTaken(long upTo) {
        for (Entry e : ITEMS) {
            if (e.seq <= upTo) e.taken = true;
        }
    }

    public static synchronized long lastSeq() {
        return seq;
    }

    public static synchronized void clear() {
        ITEMS.clear();
    }

    public static synchronized int size() {
        return ITEMS.size();
    }
}
