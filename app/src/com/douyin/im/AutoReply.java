package com.douyin.im;

/* loaded from: /tmp/rec/classes.dex */
public class AutoReply {
    public static final java.lang.String CMD_ID = "/id";
    public static final java.lang.String CMD_PACKET = "/发包";
    public static final java.lang.String CMD_BLACK_ADD = "/blackadd";
    public static final java.lang.String CMD_BLACK_RM = "/rmblack";
    public static final java.lang.String TRIGGER = "/取信息";
    private final com.douyin.im.ImClient client;
    private final com.douyin.im.AutoReply.Log log;
    private volatile boolean running;
    private java.lang.Thread worker;
    public boolean logOthers = true;
    private final android.os.Handler ui = new android.os.Handler(android.os.Looper.getMainLooper());
    private final java.util.HashSet<java.lang.Long> seen = new java.util.HashSet<>();
    /**
     * 轮询间隔。以前是固定的 120ms —— 一天 20 万次请求、好几 G 流量全烧在这。
     * 现在自适应：闲着慢慢探，一有动静立刻拉满，安静 20 秒后回到慢档。
     */
    public long intervalMs = 50;
    /**
     * 慢档（没有新消息时）。2026-11-20 账号被风控之后从 700ms 放宽到 1200ms：
     * 稳态一次探针只有 130 字节，流量从来不是问题，**请求次数**才是。
     * 手机端一秒发几个请求本身就是最像脚本的特征。
     */
    public long idleMs = 2500;
    /** 快档（刚有动静，抓回复用）。原 80ms —— 一秒 12 轮，风控最爱抓的就是这个节奏。 */
    public long busyMs = 700;
    /** 快档持续多久后回落到慢档 */
    private static final long BUSY_HOLD_MS = 60000L;
    /** 多久之内说过话的会话算「热会话」，每轮优先扫 */
    private static final long HOT_MS = 180000L;
    private long lastLiveAt = 0;
    /** 一段时间内一条新消息都没有，就把整页大小和全量扫描都收一收 */
    private long quietSince = 0;

    /** 当前会话最近一次拉到的消息（/取信息 直接用这个，省一次网络往返） */
    private java.util.List<com.douyin.im.ImClient.Msg> focusMsgs =
            new java.util.ArrayList<com.douyin.im.ImClient.Msg>();
    private long focusMsgsAt = 0;
    /**
     * get_by_user 一次要几条。以前 20 条，一次响应 4KB（每条消息的 content 都是一整段 JSON），
     * 一天 310 次就是 1.2MB。实测一次只取 6 条也完全跟得上（全局流是增量游标，
     * 落后了下一轮继续取，不会丢），单次降到 ~1.1KB。
     */
    public int pageSize = 1;
    public int convsPerTick = 1;
    /** 刚有动静时每轮多扫几个，保证 3 秒内覆盖全部会话 */
    public int convsPerTickBusy = 2;
    public int refreshEveryTicks = 60;
    public boolean allowPacket = true;
    public java.lang.String focusConvId = "";
    public int focusConvType = 1;
    public long focusShortId = 0;
    private final java.util.List<com.douyin.im.ImClient.Conv> convs = new java.util.ArrayList();
    private int convIdx = 0;
    private int tick = 0;
    private int netFail = 0;
    private long startedAtMs = 0;
    private final java.util.HashSet<java.lang.Long> seenOthers = new java.util.HashSet<>();
    private int othersLogged = 0;
    private int sawMine = 0;
    private int hits = 0;
    private int globalGot = 0;

    /* ---------------- 统计（悬浮球 HUD 用，用户 m07357：要 astrbot 那种统计页） ---------------- */
    /** 收到的别人消息条数 */
    private final java.util.concurrent.atomic.AtomicLong statRecv =
            new java.util.concurrent.atomic.AtomicLong();
    /** 成功发出去的条数 */
    private final java.util.concurrent.atomic.AtomicLong statSent =
            new java.util.concurrent.atomic.AtomicLong();
    /** 发送失败条数 */
    private final java.util.concurrent.atomic.AtomicLong statFail =
            new java.util.concurrent.atomic.AtomicLong();
    /** 今天每个小时收到多少条（0~23），跨天自动清零 */
    private final int[] statHour = new int[24];
    private String statHourDay = "";

    /** 给 /status 用的诊断快照 */
    public int convCount() {
        return this.convs.size();
    }

    public int globalCount() {
        return this.globalGot;
    }

    public int mineCount() {
        return this.sawMine;
    }

    public int hitCount() {
        return this.hits;
    }

    /** 收到多少条 */
    public long statRecv() {
        return statRecv.get();
    }

    /** 发出多少条 */
    public long statSent() {
        return statSent.get();
    }

    /** 失败多少条 */
    public long statFail() {
        return statFail.get();
    }

    /** 跑了多久（毫秒），没起就是 0 */
    public long statUpMs() {
        return startedAtMs <= 0 ? 0L : Math.max(0L, System.currentTimeMillis() - startedAtMs);
    }

    /** 今天 0~23 点各收到多少条（返回副本，避免外部改） */
    public int[] statHours() {
        synchronized (statHour) {
            rollHourDay();
            return statHour.clone();
        }
    }

    /** 统计：收到一条（同时记进可持久化的 Stats） */
    private void statOnRecv(long sec) {
        statRecv.incrementAndGet();
        synchronized (statHour) {
            rollHourDay();
            int h = hourOf(sec);
            if (h >= 0 && h < 24) statHour[h]++;
        }
        Stats.onRecv();
    }

    /** 统计：发出去一条（只在成功时记进持久化统计） */
    private void statOnSent(boolean ok) {
        if (ok) {
            statSent.incrementAndGet();
            Stats.onSent();
        } else {
            statFail.incrementAndGet();
        }
    }

    /** 跨天清零（只在读或写的时候顺手做） */
    private void rollHourDay() {
        String d = new java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
                .format(new java.util.Date());
        if (!d.equals(statHourDay)) {
            statHourDay = d;
            for (int i = 0; i < statHour.length; i++) statHour[i] = 0;
        }
    }

    /** 服务器秒 → 本地小时；秒和毫秒都认 */
    private static int hourOf(long sec) {
        long ms = sec <= 0 ? System.currentTimeMillis() : (sec < 100000000000L ? sec * 1000L : sec);
        java.util.Calendar c = java.util.Calendar.getInstance();
        c.setTimeInMillis(ms);
        return c.get(java.util.Calendar.HOUR_OF_DAY);
    }

    public int tickCount() {
        return this.tick;
    }
    private boolean globalInited = false;
    private final java.util.HashSet<java.lang.String> peeked = new java.util.HashSet<>();

    /** 并行扫描全部会话用（这才是"秒响应"的关键：一次并发打完，不再 round-robin 慢慢轮） */
    /* 6 → 3。风控看的是瞬时并发：6 个线程一起打同一个 get_by_conversation 接口，
       同一秒能堆出 6 个请求；3 个够跟上进度（每轮 3 个会话），又不会被当成扫描器。 */
    private final java.util.concurrent.ExecutorService pool =
            java.util.concurrent.Executors.newFixedThreadPool(3);

    /*
     * 两条快通道各用一个单线程执行器 + 在途标记。
     * 以前是每 120ms 往 6 线程池里丢两个任务，网络一慢任务就堆成几千个，
     * 新消息永远排在一堆过期轮询后面 —— 表现就是「第一条指令之后彻底没反应」。
     * 现在同一时刻每条通道最多一个请求在飞，队列永远不增长。
     */
    private final java.util.concurrent.ExecutorService gPool =
            java.util.concurrent.Executors.newSingleThreadExecutor();
    private final java.util.concurrent.ExecutorService fPool =
            java.util.concurrent.Executors.newSingleThreadExecutor();
    private final java.util.concurrent.atomic.AtomicBoolean globalBusy =
            new java.util.concurrent.atomic.AtomicBoolean(false);
    private final java.util.concurrent.atomic.AtomicBoolean focusBusy =
            new java.util.concurrent.atomic.AtomicBoolean(false);
    private final java.util.concurrent.atomic.AtomicBoolean scanning =
            new java.util.concurrent.atomic.AtomicBoolean(false);
    private final java.util.concurrent.atomic.AtomicInteger scanCursor =
            new java.util.concurrent.atomic.AtomicInteger(0);
    /** 每个会话上次拉到的最大 serverMsgId，用于跳过老消息、只处理新的 */
    private final java.util.HashMap<java.lang.String, java.lang.Long> convWatermark =
            new java.util.HashMap<java.lang.String, java.lang.Long>();
    /** 会话最近一次有新消息的时间，用来让「刚活跃的会话」优先被扫 */
    private final java.util.HashMap<java.lang.String, java.lang.Long> hotConvAt =
            new java.util.HashMap<java.lang.String, java.lang.Long>();
    /**
     * 会话下次允许被探测的时间戳（退避）。
     *
     * 之前每个会话每轮都探一次，29 个会话 × 每天几十万轮 = 每天四千多次请求，
     * 而私聊几小时才一条消息，绝大多数探测都是白烧。（用户实测 8.4MB/天全在这。）
     * 现在：最近的会话快探，久没动静的会话按 5 秒 / 20 秒 / 60 秒 / 5 分钟逐级退避，
     * 一旦它自己进了 /inbox 或变成热会话，就立刻恢复快探。
     */
    private final java.util.HashMap<java.lang.String, java.lang.Long> nextProbeAt =
            new java.util.HashMap<java.lang.String, java.lang.Long>();
    private final java.util.HashMap<java.lang.String, java.lang.Integer> probeMiss =
            new java.util.HashMap<java.lang.String, java.lang.Integer>();
    /**
     * 每个会话上一次真正发探测请求的时间。
     *
     * 只靠「失败退避」治不了活跃群：群里每分钟几十条，探针每次都有新消息，
     * 退避永远被清零，结果还是每一轮都探一次 —— 这就是用户说的「大头每分钟都在
     * 发消息，你这几乎没有减少」。所以这里加的是**时间节流**：不管有没有新消息，
     * 同一个会话两次探测之间至少隔 minGap 毫秒。
     */
    private final java.util.HashMap<java.lang.String, java.lang.Long> lastProbeAt =
            new java.util.HashMap<java.lang.String, java.lang.Long>();
    /** 有人刚 @ 过我的群：1.5 秒一探（要赶紧接话） */
    private static final long MIN_GAP_AT_MS = 800L;
    /** 单聊：3.5 秒一探（私聊仍算秒回，但不再 2 秒一次） */
    private static final long MIN_GAP_PRIVATE_MS = 1200L;
    /** 普通群：90 秒一探。**这是省请求的大头** —— 群里每分钟几十条但很少 @ 我，
     *  以前跟着群节奏 0.9 秒探一次，一天几千次全在给别人的闲聊买单。
     *  2026-11-20 账号被风控之后又放宽了一档：安静群不再为了「万一」反复敲接口。 */
    private static final long MIN_GAP_GROUP_MS = 45000L;
    /** 每个会话最近一次「有人 @ 我」的时间 */
    private final java.util.HashMap<java.lang.String, java.lang.Long> atMeAt =
            new java.util.HashMap<java.lang.String, java.lang.Long>();
    /** 下一次允许跑全局流的时刻（按时间节流，不受 busy/idle 轮速影响） */
    private volatile long globalNextAt = 0L;
    /** 全局流间隔：一次响应固定 10.8KB（30 个会话的最新快照全在里面）。
     *  2026-11-20 被风控之后从 2 分钟放宽到 5 分钟 —— 它的作用是「推进游标 + 发现新会话」，
     *  不负责实时性（实时性由逐会话探针保证），没必要每 2 分钟敲一次。 */
    private long globalGapMs = 300000L;
    /** 全局流最近有没有真的在出数据（5 分钟内出过就算健康） */
    private volatile long globalOkAt = 0L;

    public interface Log {
        void line(java.lang.String str);
    }

    static /* synthetic */ int access$508(com.douyin.im.AutoReply autoReply) {
        int i = autoReply.tick;
        autoReply.tick = i + 1;
        return i;
    }

    public AutoReply(com.douyin.im.ImClient imClient, com.douyin.im.AutoReply.Log log) {
        this.client = imClient;
        this.log = log;
        LIVE = this;
    }

    public boolean isRunning() {
        return this.running;
    }

    public void start() {
        if (this.running) {
            return;
        }
        this.running = true;
        java.lang.Thread thread = new java.lang.Thread(new java.lang.Runnable() { // from class: com.douyin.im.AutoReply.1
            @Override // java.lang.Runnable
            public void run() {
                com.douyin.im.AutoReply.this.startedAtMs = java.lang.System.currentTimeMillis();
                com.douyin.im.AutoReply.this.say("🤖 已启动，指令：/取信息 [x] / /发包 {json} / /id / /算命");
                com.douyin.im.AutoReply.this.say("   我的 uid = " + com.douyin.im.AutoReply.this.selfUidString() + "，只处理这之后的新消息");
                com.douyin.im.AutoReply.this.refreshConvs(true);
                while (com.douyin.im.AutoReply.this.running) {
                    com.douyin.im.AutoReply.access$508(com.douyin.im.AutoReply.this);
                    try {
                        // 代聊总开关：关掉后原生引擎也不拉消息、不自动回
                        if (!com.douyin.im.AppState.autoReply()) {
                            java.lang.Thread.sleep(1000L);
                            continue;
                        }
                        // 两条快通道并发跑：串行要等两次网络往返，并发只等最慢的那次
                        // 全局流会把这个账号所有会话的新消息「完整 content」全下载下来 ——
                        // 那些一分钟几十条的灌水群，每条视频卡就 6KB，拉一次就是几十 KB，
                        // 开着群聊一天能烧掉几十 MB。这是流量爆炸的真正大头。
                        // 现在它只每 60 轮（≈18 秒）跑一次、且只取 1 条，
                        // 唯一作用是推进游标 + 顺手发现新会话；
                        // 真正「有没有人 @ 我 / 有没有私聊」交给 scanStep 的 130B 探针。
                        // 全局流改成「按时间」而不是「按轮数」：
                        // 轮数在 busy/idle 之间时长差 7 倍（300ms vs 2000ms），
                        // 用 tick%60 算出来的实际间隔是 18 秒到 2 分钟，飘得没法估流量。
                        // 现在硬性 2 分钟一次。它一次响应固定 10.8KB（30 个会话的最新快照
                        // 全在里面，跟 limit 无关），18 秒一次就是一天 50MB。
                        /*
                         * 只用 cmd 200（v3/message/get_user_message）一条通道。
                         *
                         * 用户 m07222：「你全部使用cmd200吧，然后现在响应速度太慢了」。
                         *
                         * 以前这里是「全局流每 5 分钟一次 + 逐会话 301 探针兜实时性」：
                         *   · 301 一天几千次，是 11-20 那次风控的元凶；
                         *   · 全局流被压到 5 分钟，新消息要等下一轮扫描，用户看到的就是「慢」。
                         * 实际上 cmd 200 的增量回包很小（没新消息就是一百多字节的游标 diff），
                         * 所以正确做法正好反着：**它每一轮都跑，301 彻底不跑**。
                         * 这样任何会话来新消息都在一个轮询周期内被发现，而且请求量比原来低一个量级。
                         */
                        /*
                         * cmd 200 死了就切回 301 逐会话探针。
                         *
                         * 用户 m07584：「为什么还是不行，这两个问题你都没有修复，那就不能手动测试一下吗」。
                         * 拿他真号手动打了一遍接口才发现：cmd 200 在这个 token 下**永远回 50 字节空壳**，
                         * 而 cmd 301 和 cmd 2006 都好好的。v1.42.0 为了提速把 301 全停了，
                         * 于是代聊一条消息都收不到 —— 前面几轮改 inbox 顺序、游标、首屏标志全是白忙。
                         *
                         * 现在：200 判死（ImClient.msg200Dead）之后，每轮照常跑 scanStep 的 301 探针；
                         * 每隔 MSG200_RETRY_ROUNDS 轮 pollGlobal 会再试一次 200，活了自动切回来。
                         */
                        boolean use200 = !com.douyin.im.AutoReply.this.client.msg200Dead
                                || com.douyin.im.AutoReply.this.tick % com.douyin.im.ImClient.MSG200_RETRY_ROUNDS == 0;
                        if (use200 && com.douyin.im.AutoReply.this.globalBusy.compareAndSet(false, true)) {
                            com.douyin.im.AutoReply.this.gPool.execute(new java.lang.Runnable() {
                                public void run() {
                                    try {
                                        pollGlobal();
                                    } catch (java.lang.Throwable t) {
                                        say("   ⚠️ 拉取异常：" + t);
                                    } finally {
                                        globalBusy.set(false);
                                    }
                                }
                            });
                        }
                        // 200 判死期间，靠 301 探针发现新消息（scanStep 内部自己有节流与退避）
                        if (com.douyin.im.AutoReply.this.client.msg200Dead) {
                            com.douyin.im.AutoReply.this.scanStep();
                        }
                        /*
                         * 焦点会话不再单独探（用户 m07222）。
                         * pollFocus() 走的是 fetchMessages → cmd 301，
                         * 现在所有新消息都由 cmd 200 推过来，再单独敲一遍纯属重复。
                         * 方法留着不动（别的地方没引用），只是不再调。
                         */
                        // 会话表是「贵」的接口：一次 v1/conversation/list 响应约 58KB（20 个会话
                        // 带着成员列表、sec_uid、头像等全套字段）。以前每 500 轮刷一次，
                        // 一小时要刷十几次，光这一项就烧掉 1.4MB。
                        // 现在只在「还没有会话表」或每 5000 轮（idle 约 2.8 小时）刷一次；
                        // 新会话也不用靠它发现 —— 全局流 get_by_user 里带的 conversation_id
                        // 会被 convOf() 顺手建成 Conv 加进列表。
                        if (com.douyin.im.AutoReply.this.tick % 5000 == 0
                                || com.douyin.im.AutoReply.this.convs.isEmpty()) {
                            com.douyin.im.AutoReply.this.refreshConvs(false);
                        }
                        // 心跳不再刷屏（用户明确不要「第 N 轮｜全局流…」那种），
                        // 每 100 轮只留一行流量数字：↓4.6M ↑132.7K
                        if (com.douyin.im.AutoReply.this.tick % 100 == 0) {
                            com.douyin.im.AutoReply.this.say(com.douyin.im.ImClient.netDelta());
                        }
                    } catch (java.lang.Exception e) {
                        com.douyin.im.AutoReply.this.say("   ⚠️ 轮询异常：" + e);
                    }
                    try {
                        java.lang.Thread.sleep(com.douyin.im.AutoReply.this.idleInterval());
                    } catch (java.lang.InterruptedException e2) {
                    }
                }
                com.douyin.im.AutoReply.this.say("🤖 已停止");
            }
        }, "auto-reply");
        this.worker = thread;
        thread.setDaemon(true);
        this.worker.start();
    }

    public void stop() {
        this.running = false;
        java.lang.Thread thread = this.worker;
        if (thread != null) {
            thread.interrupt();
            this.worker = null;
        }
    }

    /* JADX INFO: Access modifiers changed from: private */
    public void refreshConvs(boolean z) {
        try {
            java.util.List<com.douyin.im.ImClient.Conv> listConversations = this.client.listConversations();
            /*
             * 拉回来是空的时候，**不要清空已有列表**。
             *
             * 以前直接走 else 打一句「会话列表为空（token 可能失效）」，
             * 但拉空的原因可能是服务端偶发返回空壳（比如 limit 传大了，
             * 实测 limit>50 会静默返回 status=0 + 4 字节空 body），
             * 跟 token 一点关系都没有。这时候把手上那份好列表清掉才是真的坏事。
             *
             * 现在：有数据就替换，没数据就保留上一份，只在日志里记一句。
             */
            if (listConversations != null && !listConversations.isEmpty()) {
                this.convs.clear();
                this.convs.addAll(listConversations);
                say((z ? "   监听范围：" : "   会话列表已更新：") + this.convs.size() + " 个会话");
                if (z) {
                    int i = 0;
                    for (int i2 = 0; i2 < 3; i2++) {
                        try {
                            if (!this.running) {
                                break;
                            }
                            com.douyin.im.ImClient imClient = this.client;
                            /*
                             * 对齐历史也是同一套游标：12048 + syncVersion。
                             * has_more=1 时说明还有更早的批次，继续翻（最多 3 批，
                             * 首次同步 65 条一批，3 批足够把「刚才那几句话」对齐掉）。
                             */
                            java.util.List<com.douyin.im.ImClient.Msg> fetchAllMessages = imClient.fetchAllMessages(imClient.syncVersion, 15);
                            if (fetchAllMessages == null || fetchAllMessages.isEmpty()) {
                                break;
                            }
                            for (com.douyin.im.ImClient.Msg msg : fetchAllMessages) {
                                if (msg.serverMsgId != 0 && this.seen.add(java.lang.Long.valueOf(msg.serverMsgId))) {
                                    i++;
                                }
                            }
                        } catch (java.lang.Exception e) {
                            say("   ⚠️ 对齐历史失败（不影响使用）：" + e);
                        }
                    }
                    this.globalInited = true;
                    say("   已对齐历史 " + i + " 条，只听之后的新指令");
                    return;
                }
                return;
            }
            /*
             * 拉空时的提示改得准确些 —— 别一上来就怪 token。
             * 最常见的原因是服务端偶发空响应（limit 超限、风控抽样），
             * 其次是网络，token 失效反而是少数。
             */
            say("   ⚠️ 这次没拉到会话（保留上一次的 " + this.convs.size() + " 个）"
                    + " · 多半是服务端偶发空响应，不是 token 问题");
        } catch (java.lang.Exception e2) {
            say("   ⚠️ 拉会话列表失败：" + e2);
        }
    }

    /* JADX INFO: Access modifiers changed from: private */
    public void scanBatch() {
        int size = this.convs.size();
        if (size == 0) {
            return;
        }
        for (int i = 0; i < this.convsPerTick && i < size && this.running; i++) {
            scanOne();
        }
    }

    private void scanOne() {
        int size = this.convs.size();
        if (size == 0) {
            return;
        }
        com.douyin.im.ImClient.Conv conv = this.convs.get(this.convIdx % size);
        this.convIdx++;
        try {
            java.util.List<com.douyin.im.ImClient.Msg> fetchMessages = this.client.fetchMessages(conv.conversationId, convType(conv), conv.shortId);
            this.netFail = 0;
            /*
             * 顺手把这一批消息落盘（用户这次追加的要求）。
             *
             * 为什么放在这里：scanOne 是引擎每轮真正去服务端拿消息的地方，
             * 界面那个 PageChats 只在用户点进会话时才拉。如果只在界面里存，
             * 你没点进去过的群，解散之后就一点记录都没有了。
             * Archive.saveMsgs 内部按 serverMsgId 去重，重复调不会膨胀。
             */
            try {
                com.douyin.im.Archive.saveMsgs(conv.conversationId, fetchMessages);
            } catch (Throwable ignored) { }
            java.util.Iterator<com.douyin.im.ImClient.Msg> it = fetchMessages.iterator();
            while (it.hasNext()) {
                handle(it.next(), conv);
            }
        } catch (java.lang.Exception e) {
            int i = this.netFail + 1;
            this.netFail = i;
            if (i == 3) {
                say("   ⚠️ 网络不稳（连续失败 " + this.netFail + " 次），继续重试：" + e);
            }
        }
    }

    /* JADX INFO: Access modifiers changed from: private */
    /** 全局流的 inbox_type 是否已经探出来了 */
    private boolean msgInboxPicked = false;

    /**
     * 探一次全局流可用的 inbox_type。
     *
     * 逐会话扫描是流量大头（2.1KB/次 × 每天几千次），而 get_by_user 只要 ~200B，
     * 只要它真能出数据，所有会话的新消息就都能从这条路一次拿到。之前它常年 0 条，
     * 只能靠贵的通道硬扛 —— 根本原因可能就是 inbox_type 不对（网页端 0/1 混用）。
     * 这里在启动时各试一次（cursor=0 只取 1 条，几十字节），挑出有数据的那个。
     */
    private void pickMsgInbox(com.douyin.im.ImClient imClient) {
        /*
         * 现在不再需要试 inbox_type 了。
         *
         * 老的 cmd 200（v1/message/get_by_user）要靠 inbox_type 分流，1/2 都回 0 条，
         * 只有 0 有数据 —— 那时候这里要试三条路。换成 cmd 12048
         * （v3/message/get_user_message）之后，一个请求就把所有收件箱的消息带回来，
         * inbox_type 只影响服务端怎么归类，不影响返回内容，试三遍纯属白烧请求。
         *
         * 所以：直接锁 0，永不再探。方法保留是因为调用点还在（顺手清一下标志）。
         */
        imClient.msgInbox = 0;
        this.msgInboxPicked = true;
    }

    public void pollGlobal() {
        try {
            com.douyin.im.ImClient imClient = this.client;
            if (!this.msgInboxPicked && (this.tick % 200 == 0 || this.tick < 3)) {
                pickMsgInbox(imClient);
            }
            /*
             * cmd 12048 的游标是 syncVersion（= next_conversation_version），
             * 不是老的 msgCursor（= next_cmd_index）。传错游标服务端会当成
             * 「你要从这个版本开始」→ 要么空包、要么重复吐同一批历史。
             */
            java.util.List<com.douyin.im.ImClient.Msg> fetchAllMessages = imClient.fetchAllMessages(imClient.syncVersion, this.pageSize);
            int i = 0;
            this.netFail = 0;
            if (!this.globalInited) {
                this.globalInited = true;
                if (fetchAllMessages != null && !fetchAllMessages.isEmpty()) {
                    for (com.douyin.im.ImClient.Msg msg : fetchAllMessages) {
                        if (msg.serverMsgId != 0 && this.seen.add(java.lang.Long.valueOf(msg.serverMsgId))) {
                            i++;
                        }
                    }
                    if (i > 0) {
                        say("   已对齐全局流历史 " + i + " 条");
                        return;
                    }
                    return;
                }
            }
            /*
             * 这里原来有一段「全局流连续 N 轮 0 条」的诊断日志（30/120/600 轮各打一次）。
             * 用户 m08125-1 要求删掉 —— 排查期已经过去，现在它只是在日志里刷噪音。
             */
            if (fetchAllMessages != null && !fetchAllMessages.isEmpty()) {
                this.globalGot += fetchAllMessages.size();
                this.globalOkAt = System.currentTimeMillis();   // 全局流在出数据 → 逐会话扫描可以放慢
                // 全局流一次跨所有会话，落盘的价值比逐会话扫描还大（群解散后只剩这一份）
                try { com.douyin.im.Archive.saveMsgsGrouped(fetchAllMessages); } catch (Throwable ignored) { }
                // 有内容 = 有人说话，切快档
                this.lastLiveAt = System.currentTimeMillis();
                for (com.douyin.im.ImClient.Msg msg2 : fetchAllMessages) {
                    if (!this.running) {
                        return;
                    } else {
                        handle(msg2, convOf(msg2));
                    }
                }
            }
        } catch (java.lang.Exception e) {
            int i2 = this.netFail + 1;
            this.netFail = i2;
            if (i2 == 3) {
                say("   ⚠️ 全局流拉取失败（连续 3 次），继续重试：" + e);
            }
            if (i2 == 6 && this.convs.isEmpty()) {
                say("   🔄 重建会话列表（之前一直没拉到）…");
                refreshConvs(true);
            }
        }
    }

    private com.douyin.im.ImClient.Conv convOf(com.douyin.im.ImClient.Msg msg) {
        java.lang.String str = msg.conversationId == null ? "" : msg.conversationId;
        for (int i = 0; i < this.convs.size(); i++) {
            com.douyin.im.ImClient.Conv conv = this.convs.get(i);
            if (str.equals(conv.conversationId)) {
                return conv;
            }
        }
        com.douyin.im.ImClient.Conv conv2 = new com.douyin.im.ImClient.Conv();
        conv2.conversationId = str;
        conv2.type = msg.conversationType == 0 ? 1 : msg.conversationType;
        conv2.shortId = msg.shortId;
        if (!str.isEmpty()) {
            this.convs.add(conv2);
        }
        return conv2;
    }

    /* JADX INFO: Access modifiers changed from: private */
    public void pollFocus() {
        java.lang.String str = this.focusConvId;
        if (str == null || str.isEmpty()) {
            return;
        }
        try {
            // 焦点会话现在是「探针优先」：只拉 1 条看最新 msgId，有新消息才补拉。
            // 以前每 300ms 拉 3 条完整 content，一条视频卡 6KB，一小时能烧掉 30MB 以上。
            java.util.List<com.douyin.im.ImClient.Msg> fetchMessages =
                    this.client.fetchMessages(this.focusConvId, this.focusConvType, this.focusShortId, 1);
            long probeMax = 0L;
            if (fetchMessages != null) {
                for (com.douyin.im.ImClient.Msg pm : fetchMessages) {
                    if (pm.serverMsgId > probeMax) probeMax = pm.serverMsgId;
                }
            }
            long knownFocus;
            synchronized (this.convWatermark) {
                Long kw = this.convWatermark.get(this.focusConvId);
                knownFocus = kw == null ? 0L : kw.longValue();
            }
            if (probeMax != 0L && knownFocus != 0L && probeMax <= knownFocus) {
                fetchMessages = null;   // 没有新消息：探针这 130 字节花完就结束
            } else if (probeMax != 0L) {
                fetchMessages = this.client.fetchMessages(this.focusConvId, this.focusConvType, this.focusShortId, 3);
                synchronized (this.convWatermark) {
                    this.convWatermark.put(this.focusConvId, java.lang.Long.valueOf(probeMax));
                }
                com.douyin.im.AppState.setWm(this.focusConvId, probeMax);
            }
            if (fetchMessages != null && !fetchMessages.isEmpty()) {
                synchronized (this.hotConvAt) {
                    this.hotConvAt.put(this.focusConvId, java.lang.Long.valueOf(System.currentTimeMillis()));
                }
                this.focusMsgs = fetchMessages;
                this.focusMsgsAt = java.lang.System.currentTimeMillis();
            }
            if (fetchMessages == null || fetchMessages.isEmpty()) {
                return;   // 以前这里直接 .iterator() 会 NPE，整个 focus 通道被静默吞掉
            }
            com.douyin.im.ImClient.Conv conv = new com.douyin.im.ImClient.Conv();
            conv.conversationId = this.focusConvId;
            conv.type = this.focusConvType;
            conv.shortId = this.focusShortId;
            java.util.Iterator<com.douyin.im.ImClient.Msg> it = fetchMessages.iterator();
            while (it.hasNext()) {
                handle(it.next(), conv);
            }
        } catch (java.lang.Exception e) {
        }
    }

    /**
     * 并行扫全部会话。每个 tick 把整张会话表派给线程池（每线程处理若干会话），
     * 只要任一会话里有新指令就立刻命中 —— 不再等 round-robin 轮到这个会话。
     * 用一个 AtomicBoolean 保证上一批没扫完不会叠批，避免请求雪崩。
     */
    /**
     * 每轮扫一小批会话（round-robin）。一次 130 字节，28 个会话全扫一遍也就 3.6KB。
     * 空闲 2 秒一轮每轮 2 个 → 28 秒全覆盖；有人说话 300ms 一轮每轮 3 个 → 3 秒全覆盖。
     */
    /** 一次探测没捞到新消息时，下次允许再探这个会话的时间间隔 */
    /*
     * 没新消息时的退避。原来最高退到 30 分钟 —— 这就是「发完消息 7 分钟后突然才收到回复」的原因：
     * 探针正好退在深坑里，那条消息一直躺在服务器上没人去看。
     * 后来压到 2 分钟。2026-11-20 被风控之后重新拉长到 8 分钟：
     * 用户明确说了「经常不说话的人或群可以慢一点」——这些会话本来就不该被反复敲。
     * 一旦它真的来了新消息（进 /inbox、或变成热会话），退避会被清零，立刻回到快档。
     */
    private static long backoffFor(int miss) {
        if (miss <= 0) return 0L;
        if (miss == 1) return 5000L;
        if (miss == 2) return 15000L;
        if (miss == 3) return 40000L;
        if (miss == 4) return 90000L;
        if (miss == 5) return 180000L;
        return 480000L;
    }

    /** 这个会话现在该不该探测 */
    private boolean probeDue(java.lang.String convId) {
        if (convId == null || convId.isEmpty()) return false;
        long now = System.currentTimeMillis();
        boolean hot;
        synchronized (this.hotConvAt) {
            hot = this.hotConvAt.containsKey(convId);
        }
        // ① 时间节流：按「这个会话值不值得快探」分档。
        boolean group = !convId.startsWith("0:1:");
        /*
         * atRecent 用 -1 表示「这个会话从来没 @ 过我」。
         *
         * 原来这里写的是 `v == null ? 0L : now - v`，然后判断 `atRecent >= 0`。
         * 也就是说「没记录」被算成了「0 毫秒前刚 @ 过我」—— 每个群都恒等于
         * 「刚被 @」，一律按 MIN_GAP_AT_MS(0.8 秒) 探。
         *
         * 后果就是用户日志里那串：20 秒里 1145 次 get_by_conversation，
         * 每秒 10 个请求。30 个会话 × 每 0.8 秒一次 ≈ 每秒 37 次探针，
         * 连线程池（6 线程）都在排队。
         */
        long atRecent = -1L;
        synchronized (this.atMeAt) {
            java.lang.Long v = this.atMeAt.get(convId);
            if (v != null) atRecent = now - v.longValue();
        }
        long gap;
        if (!group) {
            gap = MIN_GAP_PRIVATE_MS;                 // 单聊：3.5 秒
        } else if (atRecent >= 0 && atRecent < 120000L) {
            gap = MIN_GAP_AT_MS;                      // 群里刚 @ 过我：1.5 秒，抓紧接话
        } else {
            gap = MIN_GAP_GROUP_MS;                   // 普通群：90 秒，别再给闲聊买单
            if (hot) gap = MIN_GAP_GROUP_MS / 3;      // 刚有动静但没 @ 我：30 秒
        }
        /*
         * 省请求模式再压一档。
         *
         * 用户原话（m05501）：「减少那些经常不说话的人或群的拉取消息速度」——
         * 所以这里只压**群**，私聊和「刚 @ 我」保持原速（要秒回）。
         * 没 @ 过我的群本来就只能靠运气碰上，慢一点完全不影响体验：
         * 90 秒 → 3 分钟；热群 30 秒 → 90 秒。
         */
        /*
         * 省请求（设置里的开关）对节奏的影响。
         *
         * 开着 = 用户要求保守（默认）。这时候：
         *   ① 群整体再压一档（用户 m05501：「减少那些经常不说话的人或群的
         *      拉取消息速度」）—— 普通群 90 秒 → 3 分钟，热群 30 秒 → 90 秒；
         *      私聊和「刚 @ 我」保持原速，要秒回。
         *   ② 再乘 Heat.rateNow()：这个时段群里越热闹探得越勤（最多快一倍），
         *      越冷清越省（最多慢一倍多）—— 这就是用户 m05903-1 要的
         *      「按 AI 总结出来的消息规律来请求」，统计在 Heat 里做，
         *      插件每天调一次模型把结论写成一句话给人看。
         *
         * 关掉 = 用户明确要「秒回 + 大幅加快抓撤回」，群间隔直接砍到 1/3，
         * 且不再吃 Heat 的减速。
         */
        if (!AppState.slowPoll()) {
            /*
             * 关掉智能限速 = 用户明确要「秒回」。
             *
             * 之前这里只压群（`if (group ...) gap = gap / 3`），私聊老老实实吃
             * MIN_GAP_PRIVATE_MS(3.5 秒) —— 用户 m07035-3 说的「关了还是这么慢、
             * 一点都不会秒回」就是这个：私聊才是秒回的场景，却完全没被放开。
             * 现在私聊直接砍到 500ms，群砍到 1/4（普通群 45 秒 → 11 秒，
             * 热群 15 秒 → 3.7 秒），下限统一 300ms。
             */
            if (!group) {
                gap = 500L;
            } else if (!(atRecent >= 0 && atRecent < 120000L)) {
                gap = gap / 4;
            }
            if (gap < 300L) gap = 300L;
        } else if (group && !(atRecent >= 0 && atRecent < 120000L)) {
            gap *= 2;
            double r = Heat.rateNow();
            gap = (long) (gap * r);
            if (gap < MIN_GAP_AT_MS) gap = MIN_GAP_AT_MS;   // 再热也别比「刚 @ 我」快
        }
        /*
         * cmd 200 判死时，301 探针是**唯一**的消息来源，不能再按「群 90 秒」那种
         * 保守档位走 —— 那样一条群消息要等一两分钟才被发现，用户体感就是「不回」。
         * 实测 301 一次探针只有 130 字节，30 个会话全扫一遍也才 4KB，
         * 而且它正是网页端进会话时打的接口，请求量比 cmd 200 每轮都打还低。
         * 所以判死期间把群间隔压到 15 秒（热群 5 秒），私聊不动。
         */
        if (this.client != null && this.client.msg200Dead && group
                && !(atRecent >= 0 && atRecent < 120000L)) {
            long fast = hot ? 5000L : 15000L;
            if (gap > fast) gap = fast;
        }
        /*
         * 这里以前有一句 `if (globalOkAt 5 分钟内出过数据) gap *= 20;` —— 已经删掉。
         *
         * 它的假设是「全局流会持续把新消息推过来，逐会话扫描纯属兜底」。
         * 实测这个假设是错的：get_by_user 一次响应 10.8KB（30 个会话的最新快照
         * 全在里面），但它每 18 秒才跑一次、每次只取 1 条 —— 也就是说
         * 一条消息从进来到被看到，最坏要等好几分钟。
         * 而 ×20 又把逐会话探针压到群 1 小时、私聊 13 分钟一次，
         * 于是「@ 我」这种要秒回的消息全被拖成几分钟后才回。
         * 现在按会话类型给正常档位，实时性交回给探针，流量靠降频全局流来省。
         */
        synchronized (this.lastProbeAt) {
            java.lang.Long lp = this.lastProbeAt.get(convId);
            if (lp != null && now - lp.longValue() < gap) {
                return false;
            }
        }
        // ② 失败退避：连续没新消息的冷会话逐级拉长
        if (hot) return true;
        synchronized (this.nextProbeAt) {
            java.lang.Long at = this.nextProbeAt.get(convId);
            return at == null || at.longValue() <= now;
        }
    }

    /** 探测结果记账：有新的就清零，没新的就延长下次探测时间 */
    private void noteProbe(java.lang.String convId, boolean gotNew) {
        if (convId == null || convId.isEmpty()) return;
        // 私聊不吃「连续没消息」的退避：它本来就该 3.5 秒一探，退下去就成了「几分钟才回一句」
        if (convId.startsWith("0:1:")) {
            synchronized (this.nextProbeAt) {
                this.probeMiss.remove(convId);
                this.nextProbeAt.remove(convId);
            }
            return;
        }
        synchronized (this.nextProbeAt) {
            if (gotNew) {
                this.probeMiss.remove(convId);
                this.nextProbeAt.remove(convId);
                return;
            }
            java.lang.Integer m0 = this.probeMiss.get(convId);
            int m = (m0 == null ? 0 : m0.intValue()) + 1;
            if (m > 8) m = 8;
            this.probeMiss.put(convId, java.lang.Integer.valueOf(m));
            this.nextProbeAt.put(convId,
                    java.lang.Long.valueOf(System.currentTimeMillis() + backoffFor(m)));
        }
    }

    private void scanStep() {
        if (this.convs.isEmpty() || !this.running) {
            return;
        }
        if (!this.scanning.compareAndSet(false, true)) {
            return;
        }
        final java.util.List<com.douyin.im.ImClient.Conv> snapshot =
                new java.util.ArrayList<com.douyin.im.ImClient.Conv>(this.convs);
        final int n = snapshot.size();
        if (n == 0) {
            this.scanning.set(false);
            return;
        }
        // 刚说过话的会话单独排队，每轮都先扫它们。
        // 群里一分钟几十条，靠 round-robin 轮到要等好几轮，@ 我的那条早被淹了。
        final long now = System.currentTimeMillis();
        final java.util.List<com.douyin.im.ImClient.Conv> hot =
                new java.util.ArrayList<com.douyin.im.ImClient.Conv>();
        synchronized (this.hotConvAt) {
            java.util.Iterator<java.util.Map.Entry<java.lang.String, java.lang.Long>> it =
                    this.hotConvAt.entrySet().iterator();
            while (it.hasNext()) {
                java.util.Map.Entry<java.lang.String, java.lang.Long> e = it.next();
                long at = e.getValue() == null ? 0L : e.getValue().longValue();
                if (at <= 0 || now - at > HOT_MS) {
                    it.remove();
                    continue;
                }
                for (com.douyin.im.ImClient.Conv c : snapshot) {
                    if (c.conversationId != null && c.conversationId.equals(e.getKey())) {
                        hot.add(c);
                        break;
                    }
                }
            }
        }
        boolean busy = this.lastLiveAt > 0 && now - this.lastLiveAt < BUSY_HOLD_MS;
        int per = busy ? this.convsPerTickBusy : this.convsPerTick;
        if (per < 1) per = 1;
        int startIdx = this.scanCursor.getAndIncrement() * per;
        if (startIdx < 0) startIdx = 0;
        final int from = startIdx % n;
        final int take = Math.min(per, n);
        final int maxHot = 3;

        /*
         * 私聊单独排队，每轮都扫几个。
         *
         * 群聊一分钟几十条、私聊可能几小时才一条，混在同一个 round-robin 里
         * 的话，私聊要等一整圈（29 个会话 / 每轮 2 个 = 15 轮）才轮到一次，
         * 空转时一轮 30 秒，等于七八分钟才看一眼私聊 —— 用户体感就是「私聊不回」。
         * 私聊没新消息时一次探测只要 130 字节，代价很小。
         */
        final java.util.List<com.douyin.im.ImClient.Conv> privateConvs =
                new java.util.ArrayList<com.douyin.im.ImClient.Conv>();
        for (com.douyin.im.ImClient.Conv c : snapshot) {
            if (convType(c) == 1 && !hot.contains(c)) privateConvs.add(c);
        }
        final int pn = privateConvs.size();
        final int privateTake = Math.min(1, pn);
        final int pfrom = pn == 0 ? 0 : Math.abs(this.scanCursor.get()) % pn;
        this.pool.execute(new java.lang.Runnable() {
            public void run() {
                try {
                    for (int k = 0; k < hot.size() && k < maxHot; k++) {
                        if (!running) return;
                        final com.douyin.im.ImClient.Conv hc = hot.get(k);
                        // 热会话也要节流：群里每分钟几十条时 hot 恒为真，
                        // 不节流的话还是每一轮都探 —— 那等于没改。
                        if (!AutoReply.this.probeDue(hc.conversationId)) continue;
                        pool.execute(new java.lang.Runnable() {
                            public void run() {
                                scanConv(hc);
                            }
                        });
                    }
                    for (int k = 0; k < privateTake; k++) {
                        if (!running) return;
                        final com.douyin.im.ImClient.Conv pc = privateConvs.get((pfrom + k) % pn);
                        if (!AutoReply.this.probeDue(pc.conversationId)) continue;
                        pool.execute(new java.lang.Runnable() {
                            public void run() {
                                scanConv(pc);
                            }
                        });
                    }
                    for (int k = 0; k < take; k++) {
                        if (!running) return;
                        final com.douyin.im.ImClient.Conv cv = snapshot.get((from + k) % n);
                        if (hot.contains(cv)) continue;      // 上一轮已经扫过
                        if (convType(cv) == 1) continue;     // 私聊上面单独扫过了
                        if (!AutoReply.this.probeDue(cv.conversationId)) continue;  // 退避中，先不探
                        pool.execute(new java.lang.Runnable() {
                            public void run() {
                                scanConv(cv);
                            }
                        });
                    }
                } finally {
                    scanning.set(false);
                }
            }
        });
    }

    private void scanAll() {
        if (this.convs.isEmpty() || !this.running) {
            return;
        }
        if (!this.scanning.compareAndSet(false, true)) {
            return;   // 上一批还在跑，本轮跳过
        }
        final java.util.List<com.douyin.im.ImClient.Conv> snapshot =
                new java.util.ArrayList<com.douyin.im.ImClient.Conv>(this.convs);
        this.pool.execute(new java.lang.Runnable() {
            public void run() {
                try {
                    int n = snapshot.size();
                    if (n == 0) return;
                    // 每轮从一个轮转起点开始，保证会话多的时候也能全部覆盖
                    int start = scanCursor.getAndIncrement();
                    if (start < 0) start = 0;
                    for (int k = 0; k < n; k++) {
                        if (!running) return;
                        int idx = (start + k) % n;
                        final com.douyin.im.ImClient.Conv cv = snapshot.get(idx);
                        pool.execute(new java.lang.Runnable() {
                            public void run() {
                                scanConv(cv);
                            }
                        });
                        // 每派发 8 个让一下，避免一次把线程池队列撑爆
                        if (k % 8 == 7) {
                            try { java.lang.Thread.sleep(10); } catch (java.lang.InterruptedException ie) { }
                        }
                    }
                } finally {
                    scanning.set(false);
                }
            }
        });
    }

    /**
     * 被通知戳一下：立刻扫这个会话（用户 m06177-1）。
     *
     * 不直接调 scanConv 是有原因的 —— 那条路会写 lastProbeAt 并吃退避，
     * 通知是「确定有新消息」的强信号，不该被退避压住。
     * 这里只把它标成热会话 + 清掉退避时间，让下一轮扫描优先、马上轮到它；
     * 池子忙的时候就等一拍，反正热会话在 scanStep 里排最前。
     */
    public void poke(final java.lang.String convId, final java.lang.String why) {
        if (convId == null || convId.isEmpty()) return;
        synchronized (this.hotConvAt) {
            this.hotConvAt.put(convId, java.lang.Long.valueOf(System.currentTimeMillis()));
        }
        synchronized (this.nextProbeAt) {
            this.nextProbeAt.remove(convId);
        }
        synchronized (this.lastProbeAt) {
            this.lastProbeAt.remove(convId);
        }
        /*
         * 催一轮 cmd 200（用户 m07222「全部使用 cmd200」）。
         *
         * 通知来了 = 确定有新消息，但通知里只有正文片段、没有完整 content。
         * 以前这里是「找到会话 → 301 单独拉一次」，现在直接催全局流：
         * 一次 get_user_message 就把那个会话的完整消息（含引用、卡片、ext）带回来，
         * 而且顺带把别的会话的 diff 也捎上，不会多敲一次接口。
         */
        if (this.globalBusy.compareAndSet(false, true)) {
            try {
                this.gPool.execute(new java.lang.Runnable() {
                    public void run() {
                        try {
                            pollGlobal();
                        } catch (java.lang.Throwable ignored) {
                        } finally {
                            globalBusy.set(false);
                        }
                    }
                });
            } catch (java.lang.Throwable ignored) {
                globalBusy.set(false);
            }
        }
    }

    /** 扫单个会话：只处理比上次水位更新的消息 */
    private void scanConv(com.douyin.im.ImClient.Conv cv) {
        if (cv == null || cv.conversationId == null || cv.conversationId.isEmpty()) {
            return;
        }
        synchronized (this.lastProbeAt) {
            this.lastProbeAt.put(cv.conversationId,
                    java.lang.Long.valueOf(System.currentTimeMillis()));
        }
        try {
            // ── 两级扫描 ────────────────────────────────────────────────
            // 第一层只探一条：没有新消息就只花 130 字节。
            java.util.List<com.douyin.im.ImClient.Msg> probe =
                    this.client.fetchMessages(cv.conversationId, convType(cv), cv.shortId, 1);
            this.netFail = 0;
            if (probe == null || probe.isEmpty()) {
                noteProbe(cv.conversationId, false);
                return;
            }
            java.lang.Long wm0 = this.convWatermark.get(cv.conversationId);
            long low0 = wm0 == null ? com.douyin.im.AppState.wm(cv.conversationId) : wm0.longValue();
            if (wm0 == null && low0 > 0) {
                synchronized (this.convWatermark) {
                    this.convWatermark.put(cv.conversationId, java.lang.Long.valueOf(low0));
                }
            }
            long probeId = 0;
            long probeIdx = 0;
            com.douyin.im.ImClient.Msg newest = null;
            for (com.douyin.im.ImClient.Msg pm : probe) {
                if (pm.serverMsgId > probeId) { probeId = pm.serverMsgId; newest = pm; }
                if (pm.indexInConv > probeIdx) probeIdx = pm.indexInConv;
            }
            /*
             * 用「会话内消息序号」精确算出到底新来了几条。
             *
             * 以前探到有新消息就固定再拉一页 8 条 —— 哪怕只来了 1 条。
             * 活跃群里这一条 8 条一页的浪费，就是一天 8MB 的大部分。
             * index_in_conversation 是连续的，差值就是条数：
             *   · 差值 ≤ 1：探针那条就是全部新消息，直接用，**一次请求就够**
             *   · 差值 N  ：只拉 N 条（上限 20，再多就走补齐循环）
             */
            long idxWas = com.douyin.im.AppState.idx(cv.conversationId);
            if (probeIdx > 0) {
                if (idxWas <= 0) {
                    com.douyin.im.AppState.setIdx(cv.conversationId, probeIdx);
                } else if (probeIdx > idxWas && probeIdx - idxWas <= 1) {
                    // 只来了一条，探针里已经有了，不用第二次请求
                    java.util.List<com.douyin.im.ImClient.Msg> only =
                            new java.util.ArrayList<com.douyin.im.ImClient.Msg>();
                    if (newest != null) {
                        only.add(newest);
                        handle(newest, cv);
                    }
                    synchronized (this.convWatermark) {
                        this.convWatermark.put(cv.conversationId, java.lang.Long.valueOf(probeId));
                    }
                    com.douyin.im.AppState.setWm(cv.conversationId, probeId);
                    com.douyin.im.AppState.setIdx(cv.conversationId, probeIdx);
                    noteProbe(cv.conversationId, true);
                    return;
                }
            }
            if (probeId == 0) {
                noteProbe(cv.conversationId, false);
                return;
            }
            if (low0 != 0 && probeId <= low0) {
                noteProbe(cv.conversationId, false);   // 没新的 → 退避，下次晚点再探
                return;
            }
            if (low0 == 0) {
                // 第一次见到这个会话：只处理探针那一条最新的，历史交给时间闸。
                for (com.douyin.im.ImClient.Msg pm : probe) {
                    if (pm.serverMsgId == probeId) {
                        handle(pm, cv);
                        break;
                    }
                }
                synchronized (this.convWatermark) {
                    this.convWatermark.put(cv.conversationId, java.lang.Long.valueOf(probeId));
                }
                com.douyin.im.AppState.setWm(cv.conversationId, probeId);
                noteProbe(cv.conversationId, true);
                return;
            }
            // ── 补齐窗口（关键修复）────────────────────────────────────
            // 群里一分钟几十条，一次只拉 8 条的话，等我方这一轮扫到这个会话，
            // 那条 @ 我的消息早被挤出窗口了；而水位一旦推到最后一条，
            // 落在窗口里的那条就永远被跳过 —— 表现就是「有人 @ 我但没反应」。
            //
            // 现在：拉一页 20 条；若这一页最老的一条仍比水位新，说明中间还有洞，
            // 就用 fetchHistory（direction=OLDER + anchor_index）继续往回翻，
            // 直到接上水位或翻到上限（80 条）为止。
            // 一页 20 条碰上视频卡就是好几 KB（一条 6KB），而绝大多数时候一轮只来一两条。
            // 先按 8 条拉，真有大段缺口交给下面的补齐循环翻页，总字节数反而更少。
            int want = 8;
            if (idxWas > 0 && probeIdx > idxWas) {
                long delta = probeIdx - idxWas;
                if (delta < want) want = (int) delta;   // 只来了 3 条就只拉 3 条
            }
            if (want < 1) want = 1;
            if (want > 20) want = 20;
            final int PAGE = want;
            java.util.List<com.douyin.im.ImClient.Msg> acc = new java.util.ArrayList<com.douyin.im.ImClient.Msg>();
            java.util.List<com.douyin.im.ImClient.Msg> page =
                    this.client.fetchMessages(cv.conversationId, convType(cv), cv.shortId, PAGE);
            int rounds = 0;
            boolean reached = false;
            while (page != null && !page.isEmpty() && rounds < 6) {
                rounds++;
                acc.addAll(page);
                long minId = 0;
                long minIdx = 0;
                for (com.douyin.im.ImClient.Msg m : page) {
                    if (m.serverMsgId == 0) continue;
                    if (minId == 0 || m.serverMsgId < minId) minId = m.serverMsgId;
                    if (minIdx == 0 || m.indexInConv < minIdx) minIdx = m.indexInConv;
                }
                if (minId == 0) break;
                if (minId <= low0) {
                    reached = true;      // 已经接上水位，没有洞了
                    break;
                }
                if (page.size() < PAGE) {
                    reached = true;      // 到头了（服务端没给满一页）
                    break;
                }
                if (minIdx <= 0) break;
                page = this.client.fetchHistory(cv.conversationId, convType(cv), cv.shortId, minIdx, PAGE);
            }
            if (acc.isEmpty()) {
                return;
            }
            java.util.Collections.sort(acc, new java.util.Comparator<com.douyin.im.ImClient.Msg>() {
                public int compare(com.douyin.im.ImClient.Msg a, com.douyin.im.ImClient.Msg b) {
                    long x = normTime(a.createTime);
                    long y = normTime(b.createTime);
                    if (x != y) return x < y ? -1 : 1;
                    return a.serverMsgId < b.serverMsgId ? -1 : (a.serverMsgId == b.serverMsgId ? 0 : 1);
                }
            });
            long high = low0;
            for (com.douyin.im.ImClient.Msg m : acc) {
                if (m.serverMsgId == 0) continue;
                if (m.serverMsgId > high) high = m.serverMsgId;
                if (m.serverMsgId <= low0) continue;
                handle(m, cv);
            }
            if (high > 0) {
                synchronized (this.convWatermark) {
                    this.convWatermark.put(cv.conversationId, java.lang.Long.valueOf(high));
                }
                com.douyin.im.AppState.setWm(cv.conversationId, high);
                for (com.douyin.im.ImClient.Msg m : acc) {
                    if (m.indexInConv > probeIdx) probeIdx = m.indexInConv;
                }
                if (probeIdx > 0) com.douyin.im.AppState.setIdx(cv.conversationId, probeIdx);
            }
            if (!reached) {
                say("   ⚠️ " + snip(cv.conversationId) + " 这次一口气来了很多条，补拉 " + acc.size()
                        + " 条仍没接上，更早的可能漏了");
            }
            noteProbe(cv.conversationId, true);
            // 这个会话刚刚有新消息 → 标记为「热」，下一轮优先扫
            if (this.hotConvAt != null) {
                this.hotConvAt.put(cv.conversationId, java.lang.Long.valueOf(System.currentTimeMillis()));
            }
        } catch (java.lang.Exception e) {
            // 单个会话失败完全不影响其他会话
        }
    }

    /** createTime 可能是秒也可能是毫秒，统一成毫秒再比。 */
    private static long normTime(long t) {
        if (t <= 0) return 0L;
        return t > 100000000000L ? t : t * 1000L;
    }

    private static int convType(com.douyin.im.ImClient.Conv conv) {
        if (conv.type == 0) {
            return 1;
        }
        return conv.type;
    }

    private void handle(com.douyin.im.ImClient.Msg msg, com.douyin.im.ImClient.Conv conv) {
        java.lang.String str;
        if (msg.serverMsgId == 0) {
            return;
        }
        long selfUid = selfUid();
        if (selfUid == 0) {
            return;
        }
        java.lang.String plainText = plainText(msg.content);
        // 自己发的当然算；管理员 uid 也算（用户要求「让管理员也能使用指令」）
        boolean mine = msg.sender == selfUid;
        // 统计：只算别人发进来的（悬浮球 HUD 的收件数）
        if (!mine) statOnRecv(msg.createTime);
        /*
         * 兜一道内容闸：uid 判定失手时，靠「这句我刚发过」把它认回来。
         * 用户的原话是「他好像会响应我发的消息，有时候会，我复现不出来」——
         * 复现不出来的原因就是它只在 uid 判定错的那一瞬间才会发生。
         */
        if (!mine && plainText != null && isRecentSelf(plainText)) {
            mine = true;
        }
        boolean admin = !mine && com.douyin.im.AppState.isAdmin(msg.sender);
        boolean z = mine || admin;
        if (this.startedAtMs > 0 && msg.createTime > 0) {
            long j2 = msg.createTime;
            if (j2 <= 100000000000L) {
                j2 *= 1000;
            }
            /*
             * 只挡"明显是很久以前"的消息（超过 5 分钟），不再用 2 秒的紧闸。
             * 手机时钟和服务器时钟差几秒很常见，用紧闸会把刚发的新指令当成历史丢掉 ——
             * 那正是"第一条指令能用、后面全没反应"的另一个原因。
             */
            if (j2 < this.startedAtMs - 300000L) {
                return;
            }
        }
        if (z && plainText != null && !plainText.trim().isEmpty()) {
            java.lang.String str2 = conv.conversationId + "|" + msg.serverMsgId;
            if (!this.peeked.contains(str2) && this.peeked.size() < 40) {
                this.peeked.add(str2);
                this.sawMine++;
                say(msg.sender + ": " + clip(plainText.trim(), 40));
            }
        }
        if (this.seen.contains(java.lang.Long.valueOf(msg.serverMsgId))) {
            return;
        }
        this.seen.add(java.lang.Long.valueOf(msg.serverMsgId));
        /*
         * /算命（用户 m03733 第 4 条，去重见 m05003-2）。
         *
         * 位置很关键：必须抢在收件箱投递之前（否则别人发「/算命」会被喂给模型，
         * 我们发的时候 mine 分支只认 /cai /new 压根不接），但**必须在 seen 去重之后**。
         * 原来放在 seen 之前，同一条消息从「全局流」和「会话扫描」两条路各进来一次，
         * 每次都算命、每次都回一条 —— 用户看到的就是「说一次 /算命 回好几遍」。
         */
        if (plainText != null) {
            java.lang.String fc = plainText.trim().replace((char) 65295, '/');
            if (fc.equals("/算命") || fc.startsWith("/算命 ")
                    || fc.startsWith("/算命\u3000") || fc.startsWith("/算命\t")) {
                doFortune(fc, msg, conv);
                return;
            }
        }
        /*
         * 我自己发的指令（/new 等）在这里就投进收件箱，不放到下面那个 else-if 里。
         *
         * 原来它挂在 if (!mine) 的 else 分支上，看着能到，实际上只要上面任何一处
         * 提前 return（时间闸、空内容、黑名单……）它就被跳过了，表现就是
         * 「发 /new 完全没反应」。放到这儿之后不管后面怎么分流都会投一份。
         */
        if (mine && plainText != null) {
            java.lang.String cmd = plainText.trim();
            /*
             * /cai = 主人自己在直接问 AI（只有我能用）。
             *
             * 约定：我在会话里发「/cai 今晚吃什么」，等于把「今晚吃什么」这句
             * 话原样交给模型，并且明确标成「主人在直接问我」。
             *
             * 关键：投进收件箱的正文必须是剥掉前缀之后的那句，
             * 否则模型看到的是「用户说 /cai 今晚吃什么」，会自己去解释前缀。
             */
            if (isCaiCmd(cmd)) {
                try {
                    String cid1 = (msg.conversationId == null || msg.conversationId.isEmpty())
                            ? conv.conversationId : msg.conversationId;
                    String asked = caiBody(cmd);
                    // 投递的是原文（/cai xxx）：插件靠开头的 / 认出「这是主人直接问我」，
                    // 真正给模型看的时候再由插件把 /cai 剥掉 —— 只在一处剥，模型永远看不到前缀。
                    Inbox.push(cid1,
                            cid1.startsWith("0:1:") ? 1 : (msg.conversationType == 0 ? convType(conv) : msg.conversationType),
                            msg.shortId != 0 ? msg.shortId : conv.shortId,
                            msg.sender, senderLabel(conv, msg.sender), cmd, msg.createTime,
                            false, true, false, "", msg.serverMsgId);
                    say("我在直接问 AI：" + clip(asked, 40));
                } catch (Throwable ignored) { }
            }
            if (isSelfCommand(cmd)) {
                try {
                    String cid0 = (msg.conversationId == null || msg.conversationId.isEmpty())
                            ? conv.conversationId : msg.conversationId;
                    Inbox.push(cid0,
                            cid0.startsWith("0:1:") ? 1 : (msg.conversationType == 0 ? convType(conv) : msg.conversationType),
                            msg.shortId != 0 ? msg.shortId : conv.shortId,
                            msg.sender, senderLabel(conv, msg.sender), cmd, msg.createTime,
                            false, true, false, "", msg.serverMsgId);
                    com.douyin.im.LocalApi.selfCmdCount++;
                    say("我自己发了指令 " + cmd + "，已交给代聊处理");
                } catch (Throwable ignored) { }
            }
        }
        this.lastLiveAt = System.currentTimeMillis();
        // 这个会话刚有新消息 → 进「热点」队列，下一轮扫描优先处理
        if (conv != null && conv.conversationId != null) {
            synchronized (this.hotConvAt) {
                this.hotConvAt.put(conv.conversationId,
                        java.lang.Long.valueOf(System.currentTimeMillis()));
            }
        }
        // 只要不是我自己发的（别人 / 管理员）就排进收件箱，等 dsh 插件来取。
        // 管理员以前被当成"自己人"直接吞掉，导致设了管理员就永远代聊不了。
        if (!mine) {
            try {
                /*
                 * 撤回的消息不要进收件箱。
                 *
                 * 对方撤回之后服务端会把 content 改成 {"recalled":true} 之类的空壳
                 * 再推一遍，它既不是「新说的话」，也不该让模型去接 ——
                 * 以前没有这道闸，模型会对着一条撤回提示回话，看着莫名其妙。
                 */
                if (ImClient.isRecalled(msg.content)) {
                    say((PageChats.displayName(conv)) + " 撤回了一条消息，不理");
                    return;
                }
                boolean at = atMe(msg.content, selfUid) || mentionsMe(msg, selfUid);
                /*
                 * 媒体缓存必须和「回不回」解耦（用户 m07257-3）。
                 *
                 * 以前缓存是在 keep 判定之后、cardText 非空时才做 ——
                 * 而群里不 @ 我的消息 keep 是 false、cardText 被置空，
                 * 于是那些群里的图片/封面/表情一张都没存下来。
                 * 用户看到的「不会自动缓存聊天页的聊天」就是这个。
                 * 现在挪到最前面：只要不是我发的、没撤回，就存。
                 */
                cacheMedia(msg);
                /*
                 * 节律统计跟着一起前置（用户 m08057：每次收到消息就记录时间）。
                 * 原来它挂在「要排进收件箱」那一段里，群里不 @ 我的话根本走不到，
                 * 记下来的全是私聊和 @ 我 —— 那正是最该省的那几个小时，
                 * 数据全偏了。现在跟 cacheMedia 一样：只要不是我发的就算一条。
                 */
                Heat.hit(!conv.conversationId.startsWith("0:1:"));
                if (at && plainText != null) {
                    // @ 我的消息：把 @ 前缀去掉，模型读起来更像一句话
                    String t0 = plainText.replace("@", " ").trim();
                    plainText = t0.isEmpty() ? plainText : t0;
                    say("   🔔 有人在 " + snip(conv.conversationId) + " @ 我了（uid=" + msg.sender + "）");
                }
                // 卡片（视频 / 图集 / 直播间 / 动态卡）没有 text 节点，plainText 是 null。
                // 以前这里直接跳过，导致别人发来的视频永远不进收件箱、模型根本不知道有这回事。
                String cardText = (plainText == null || plainText.trim().isEmpty())
                        ? cardDigest(msg.content, msg.messageType) : plainText.trim();
                /*
                 * 只把「私聊」和「群里 @ 我」的消息排进收件箱。
                 *
                 * 以前群里每一句话（一分钟几十条）都往里塞，收件箱 MAX=200 被灌满，
                 * 后进来的私聊消息反而被挤出去 —— 用户看到的「私聊不回复」就是这么来的。
                 * 而且群聊不 @ 我本来就不会回，塞进去纯属浪费。
                 */
                int ctype = msg.conversationType == 0 ? convType(conv) : msg.conversationType;
                /*
                 * 群里不 @ 我的一律不排进收件箱（不然一分钟几十条的群会把队列灌满）。
                 * 但两种例外必须放行，否则「管理员在群里发指令」永远收不到：
                 *   · 管理员发的消息 —— 他要能发 /new、也能用工具
                 *   · 任何指令（/new、/blackadd……）—— 指令不该被 @ 规则过滤
                 */
                /*
                 * 谁的消息能进收件箱：
                 *   · 私聊 —— 一律进
                 *   · 群里 @ 我 —— 进
                 *   · 指令（/new、/blackadd、cai_…）—— 不管在哪都进
                 *
                 * 管理员不再无条件放行了：用户实测「管理员 @ 别人，机器人也
                 * 跟着回」，因为以前 admin 直接越过 @ 判定。管理员要触发，
                 * 要么一样 @ 我，要么直接甩指令。
                 */
                boolean cmdish = cardText != null && (isSelfCommand(cardText)
                        || isBlackAddCmd(cardText) || isBlackRmCmd(cardText) || isCaiCmd(cardText));
                /*
                 * 私聊用会话 ID 前缀判（0:1:x:y），不要只信 msg.conversationType。
                 * 服务端偶尔把私聊错标成 conversationType=2，只信 ctype 会让
                 * 私聊 keep=false、cardText 被置空，最后一进收件箱 —— 表现正是
                 * 「别人私聊有 RX 日志但没回复」。ImClient.convTypeOf 也是认这个前缀。
                 */
                boolean isPrivate = conv.conversationId != null && conv.conversationId.startsWith("0:1:");
                boolean keep = at || ctype == 1 || isPrivate || cmdish;
                /*
                 * 我自己说的话一律不再进收件箱。
                 *
                 * 以前 keep 里只看「是不是私聊」，私聊里我发的每一句都算 keep，
                 * 于是我刚说完「xxx」，它立刻又当成别人的新消息喂进去：
                 *   · 私聊里变成「AI 回的是我说的那句，而不是对方刚说的那句」
                 *   · 指令还会被 push 两遍 → 一轮消息触发两次代聊
                 * 我的指令（/cai、/new 等）已经在上面那个 mine 分支里单独投过了。
                 */
                if (mine) {
                    cardText = null;
                }
                /*
                 * 双保险：正文和我刚发出去的一模一样，也当 mine 处理。
                 * 详见 isRecentSelf 的注释 —— 这是自答 bug 的最后一道闸。
                 */
                if (cardText != null && isRecentSelf(cardText)) {
                    cardText = null;
                }
                if (!keep) {
                    cardText = null;
                }
                // 服务端偶尔下发 2 字节的 "{}"，这种空壳消息不进收件箱 ——
                // 喂给模型只会让它以为对方发了条空消息，白白浪费一次回复
                if (cardText != null && isBlankContent(msg.content) && (msg.messageType == 1 || msg.messageType == 7)) {
                    cardText = null;
                }
                /*
                 * 表情（msg_type=5，content 里是 [笑脸] 这类方括号名）不是「别人对我说的话」。
                 * 以前它会带着 "[坏笑]" 这样的正文进收件箱，模型把方括号当成对方在喊它，
                 * 于是对着一个表情认真回一句 —— 用户看到的「他把表情识别成别人和他说的话」。
                 * 群里的表情直接丢；私聊的表情只保留成一句轻描淡写的说明（不当作提问）。
                 */
                if (cardText != null && msg.messageType == 5) {
                    if (!isPrivate && ctype != 1) {
                        cardText = null;
                    } else if (cardText.matches("^\\s*\\[[^\\]]{1,12}\\]\\s*$")) {
                        cardText = "（发了一个表情）";
                    }
                }
                if (cardText != null && !cardText.trim().isEmpty()) {
                    if (admin) {
                        say("管理员 " + msg.sender + " 发来：" + clip(cardText.trim(), 40) + "，已交给代聊");
                    }
                    plainText = cardText;
                    String cid = (msg.conversationId == null || msg.conversationId.isEmpty())
                            ? conv.conversationId : msg.conversationId;
                    // 黑名单里的会话一律不回，连收件箱都不进（省流量也省模型）
                    if (AppState.isBlack(cid)) {
                        return;
                    }
                    // 这条会话刚刚有人说话 → 立刻解除退避，恢复快探
                    noteProbe(cid, true);
                    if (at) {
                        // 有人 @ 我 → 这个群进 3 秒快探档，赶紧接话
                        synchronized (this.atMeAt) {
                            this.atMeAt.put(cid, java.lang.Long.valueOf(System.currentTimeMillis()));
                        }
                    }
                    /*
                     * 图片类消息把图一起带上，插件下载后当成图片 content 交给模型。
                     *
                     * 三种类型都要认：
                     *   2  = 只发图片（resource_url / url_list 直链）
                     *   14 = IMAGE（同上）
                     *   27 = 故事图片 StoryPictureContent —— 这个最常见，
                     *        图片不走 URL，而是把整张图 base64 塞在 inline_pic 字段里
                     *        （开头 "UklGRg" 就是 WebP 的 RIFF 头）。
                     *        以前只判 2 和 14，所以群里发的图全被当成「读不懂的消息」，
                     *        模型根本看不到图 —— 这就是「模型读不了图」的原因。
                     */
                    java.lang.String imgU = "";
                    /*
                     * 图片类型全列上：2 IMAGE（群聊最常见）/ 3 / 12 PICTURE /
                     * 14 / 27 STORY（base64 inline_pic）/ 77 PHOTOS（图集）。
                     * 以前只有 2/14/27，图片一多就漏（用户 m06048）。
                     */
                    if (msg.messageType == 2 || msg.messageType == 3 || msg.messageType == 12
                            || msg.messageType == 14 || msg.messageType == 27
                            || msg.messageType == 77) {
                        imgU = imageOf(msg.content);
                    }
                    /*
                     * 媒体缓存已经上移到 !mine 分支开头（见 cacheMedia(msg) 那段），
                     * 这里不再重复做 —— 否则同一张图会 warm 两遍。
                     */
                    Inbox.push(cid,
                            isPrivate ? 1 : (msg.conversationType == 0 ? convType(conv) : msg.conversationType),
                            msg.shortId != 0 ? msg.shortId : conv.shortId,
                            // 用干净名字，别把 "(56)" 这种未读数当成群人数喂给模型
                            msg.sender, senderLabel(conv, msg.sender), plainText.trim(), msg.createTime,
                            at, false, AppState.isAdmin(msg.sender), imgU, msg.serverMsgId,
                            msg.messageType);
                }
            } catch (Throwable ex) {
                LogStore.add("INBOX-ERR: " + ex);
            }
        }
        if (!z) {
            if (this.logOthers) noteOther(msg, plainText);
            /*
             * 保底补投（私聊专用）。
             *
             * 上面 !mine 那段判定链很长（撤回 / @ / isRecentSelf / isBlankContent /
             * msg_type=5 表情 / 黑名单……），任何一处提前 return 或抛异常，
             * 私聊消息就不会进收件箱 —— 表现正是「别人私聊有 RX 日志但没回复」。
             * 这里在 noteOther（已证明是有效的新消息）之后补一次。
             * 私聊必须按会话 ID 前缀（0:1:）判，不能看 msg.conversationType：
             * 服务端会把私聊错标成 2，只信它就会把目标消息全排除掉。
             * Inbox.push 内部按 serverMsgId 去重，正常路径投过的不会重复。
             */
            if (plainText != null && !plainText.trim().isEmpty()
                    && conv != null && conv.conversationId != null
                    && conv.conversationId.startsWith("0:1:")
                    && !AppState.isBlack(conv.conversationId)) {
                Inbox.push(conv.conversationId,
                        1,
                        msg.shortId != 0 ? msg.shortId : conv.shortId,
                        msg.sender, senderLabel(conv, msg.sender), plainText.trim(), msg.createTime,
                        false, false, false, "", msg.serverMsgId, msg.messageType);
                LogStore.add("INBOX-FALLBACK: " + clip(plainText.trim(), 30));
            }
            return;
        }
        if (plainText == null) {
            return;
        }
        java.lang.String trim = plainText.trim();
        if (trim.isEmpty()) {
            return;
        }
        java.lang.String str3 = (msg.conversationId == null || msg.conversationId.isEmpty()) ? conv.conversationId : msg.conversationId;
        int convType = msg.conversationType == 0 ? convType(conv) : msg.conversationType;
        long j3 = msg.shortId != 0 ? msg.shortId : conv.shortId;
        if (isBlackAddCmd(trim)) {
            this.hits++;
            java.lang.String after = AppState.blackAdd(str3);
            say("▶ 命中 " + CMD_BLACK_ADD + "\n   拉黑：" + str3);
            sendText(str3, convType, j3, "好，这个会话我以后不回了。\n（黑名单共 " + countRaw(after) + " 条）");
            return;
        }
        if (isBlackRmCmd(trim)) {
            this.hits++;
            java.lang.String after = AppState.blackRemove(str3);
            say("▶ 命中 " + CMD_BLACK_RM + "\n   解除：" + str3);
            sendText(str3, convType, j3, "好，这个会话我重新说话了。\n（黑名单还剩 " + countRaw(after) + " 条）");
            return;
        }
        if (isIdCmd(trim)) {
            this.hits++;
            java.lang.StringBuilder sb = new java.lang.StringBuilder();
            sb.append("conversation_id = ").append(str3).append('\n');
            sb.append("type = ").append(convType).append('\n');
            sb.append("short_id = ").append(j3);
            say("▶ 命中 /id\n" + ((java.lang.Object) sb));
            sendText(str3, convType, j3, sb.toString());
            return;
        }
        if (com.douyin.im.Packet.matches(trim)) {
            if (!this.allowPacket) {
                say("   ⚠️ /发包 已关闭");
                return;
            }
            com.douyin.im.Packet.Parsed parse = com.douyin.im.Packet.parse(trim);
            if (parse.ok) {
                this.hits++;
                say("▶ 命中 /发包 → msg_type=" + parse.messageType + "（" + parse.note + "）");
                say("   内容前 200 字：" + clip(parse.content, 200));
                java.lang.String str4 = parse.content;
                if (parse.messageType == 7 && str4.indexOf("richTextInfos") < 0) {
                    str = com.douyin.im.Cards.text(parse.content);
                } else {
                    str = str4;
                }
                sendRaw(str3, convType, j3, str, parse.messageType);
                return;
            }
            say("   ⚠️ /发包 解析失败：" + parse.note);
            sendText(str3, convType, j3, "包没解析成功：" + parse.note + "\n" + com.douyin.im.Packet.help());
            return;
        }
        if (isTrigger(trim)) {
            if (str3 != null && !str3.isEmpty()) {
                this.hits++;
                doTakeInfo(trim, str3, convType, j3, msg.serverMsgId);
            } else {
                say("   ⚠️ 命中但没有会话 id，跳过");
            }
        }
    }

    private static java.lang.String normCmd(java.lang.String str) {
        if (str == null) return "";
        return str.trim().replace((char) 65295, '/').replaceAll("\\s+", "").toLowerCase();
    }

    /** /blackadd —— 把当前会话拉黑 */
    private static boolean isBlackAddCmd(java.lang.String str) {
        java.lang.String s2 = normCmd(str);
        return s2.equals(CMD_BLACK_ADD) || s2.startsWith(CMD_BLACK_ADD);
    }

    /** /rmblack —— 把当前会话解除拉黑 */
    private static boolean isBlackRmCmd(java.lang.String str) {
        java.lang.String s2 = normCmd(str);
        return s2.equals(CMD_BLACK_RM) || s2.startsWith(CMD_BLACK_RM);
    }

    private static int countRaw(java.lang.String raw) {
        if (raw == null || raw.trim().isEmpty()) return 0;
        int n = 0;
        for (java.lang.String one : raw.split("[,，\\s]+")) {
            if (!one.trim().isEmpty()) n++;
        }
        return n;
    }

    /** 我自己发的、必须交给插件去执行的指令（目前只有开新对话那组） */
    /**
     * /cai 前缀：主人在直接问 AI（只有本人能用，管理员也不行）。
     *
     * 老写法是 cai_xxx，会把前缀一起喂给模型，模型于是回答「你说了 cai_xxx」。
     * 现在统一成 /cai xxx，并且把前缀剥掉再投递。
     * 兼容老的 cai_ 写法，但同样会剥前缀。
     */
    static boolean isCaiCmd(java.lang.String str) {
        if (str == null) return false;
        java.lang.String s = str.trim().replace((char) 65295, '/');
        if (s.length() <= 4) return false;
        if (s.regionMatches(true, 0, "/cai", 0, 4)) {
            char c4 = s.length() > 4 ? s.charAt(4) : ' ';
            return c4 == ' ' || c4 == '\t' || c4 == '\n' || c4 == '\u3000';
        }
        return s.regionMatches(true, 0, "cai_", 0, 4);
    }

    /** 剥掉 /cai（或老 cai_）前缀，只留下要问的那句话。 */
    static java.lang.String caiBody(java.lang.String str) {
        if (str == null) return "";
        java.lang.String s = str.trim().replace((char) 65295, '/');
        if (s.regionMatches(true, 0, "/cai", 0, 4)) s = s.substring(4);
        else if (s.regionMatches(true, 0, "cai_", 0, 4)) s = s.substring(4);
        return s.trim();
    }

    private static boolean isSelfCommand(java.lang.String str) {
        if (str == null) return false;
        java.lang.String s = str.trim().replace((char) 65295, '/').replaceAll("\\s+", "");
        return s.equalsIgnoreCase("/new") || s.equalsIgnoreCase("/reset")
                || s.equals("/清空上下文")
                || s.startsWith(CMD_BLACK_ADD) || s.startsWith(CMD_BLACK_RM);
    }

    private static boolean isTrigger(java.lang.String str) {
        return triggerBack(str) > 0;
    }

    private static int triggerBack(java.lang.String str) {
        if (str == null) {
            return -1;
        }
        java.lang.String replace = str.trim().replace((char) 65295, '/');
        if (!replace.startsWith(TRIGGER)) {
            return -1;
        }
        java.lang.String trim = replace.substring(TRIGGER.length()).trim();
        if (trim.isEmpty()) {
            return 1;
        }
        for (int i = 0; i < trim.length(); i++) {
            if (!java.lang.Character.isDigit(trim.charAt(i))) {
                return -1;
            }
        }
        try {
            int parseInt = java.lang.Integer.parseInt(trim);
            int i2 = parseInt >= 1 ? parseInt : 1;
            if (i2 > 200) {
                return 200;
            }
            return i2;
        } catch (java.lang.Exception e) {
            return 1;
        }
    }

    /** 在列表里定位 selfMsgId，再往上取第 back 条（列表会先按时间升序排好） */
    private com.douyin.im.ImClient.Msg pickAbove(java.util.List<com.douyin.im.ImClient.Msg> list,
                                               long selfMsgId, int back) {
        if (list == null || list.isEmpty()) return null;
        java.util.Collections.sort(list, new java.util.Comparator<com.douyin.im.ImClient.Msg>() {
            public int compare(com.douyin.im.ImClient.Msg a, com.douyin.im.ImClient.Msg b) {
                if (a.createTime != b.createTime) return a.createTime < b.createTime ? -1 : 1;
                if (a.serverMsgId != b.serverMsgId) return a.serverMsgId < b.serverMsgId ? -1 : 1;
                return 0;
            }
        });
        int at = -1;
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).serverMsgId == selfMsgId) { at = i; break; }
        }
        if (at < 0) at = list.size();   // 定位不到就按「指令在最末尾」算
        int idx = at - back;
        if (idx < 0) return null;
        return list.get(idx);
    }

    /**
     * /算命 —— 查账号的注册时间。
     *
     * 格式照聊天页的资料卡（UidEra 那套）：
     *   · 19 位 uid 自带时间戳，直接给到秒；
     *   · 老号只能给区间，写「2019~2022 年注册」，不写「不晚于」这种含糊话。
     *
     * 权限：不带参数 = 查自己，谁都能用；带 uid = 只有本人和管理员能用。
     * 别人的 uid 属于隐私，随手就能查会让这个指令变成开盒工具。
     */
    private void doFortune(java.lang.String cmd, com.douyin.im.ImClient.Msg msg,
                           com.douyin.im.ImClient.Conv conv) {
        java.lang.String cid = (msg.conversationId == null || msg.conversationId.isEmpty())
                ? conv.conversationId : msg.conversationId;
        int ctype = msg.conversationType == 0 ? convType(conv) : msg.conversationType;
        long sid = msg.shortId != 0 ? msg.shortId : conv.shortId;

        java.lang.String arg = cmd.length() > 3 ? cmd.substring(3).trim() : "";
        long me = selfUid();
        long target;
        if (arg.isEmpty()) {
            target = msg.sender;
        } else {
            target = parseUid(arg);
            if (target == 0) {
                say("▶ /算命 参数看不懂：" + clip(arg, 40));
                sendText(cid, ctype, sid, "uid 要写纯数字，例如：\n/算命 1428992248785912");
                return;
            }
            // 查别人：只有本人和管理员
            if (target != me && target != msg.sender && !com.douyin.im.AppState.isAdmin(msg.sender)) {
                say("▶ /算命 越权被挡：sender=" + msg.sender + " target=" + target);
                sendText(cid, ctype, sid,
                        "只能查自己的，或者让管理员来查。\n用法：\n/算命 —— 查自己\n/算命 uid —— 管理员查别人");
                return;
            }
        }

        com.douyin.im.UidEra.Info era = com.douyin.im.UidEra.of(target);
        java.lang.StringBuilder sb = new java.lang.StringBuilder();
        sb.append("uid ").append(target).append('\n');
        sb.append("注册时间：").append(era.text());
        if (era.note != null && !era.note.isEmpty()) {
            sb.append('\n').append(era.note);
        }
        this.hits++;
        say("▶ 命中 /算命 uid=" + target + " → " + era.text());
        sendText(cid, ctype, sid, sb.toString());
    }

    private void doTakeInfo(java.lang.String str, java.lang.String str2, int i, long j, long j2) {
        java.lang.String str3;
        int triggerBack = triggerBack(str);
        if (triggerBack < 1) {
            triggerBack = 1;
        }
        say("▶ 命中 /取信息（往上第 " + triggerBack + " 条）conv=" + snip(str2));
        try {
            java.util.List<com.douyin.im.ImClient.Msg> fetchMessages = null;
            boolean fresh = (java.lang.System.currentTimeMillis() - this.focusMsgsAt) < 15000L;
            if (fresh && this.focusMsgs != null && !this.focusMsgs.isEmpty()
                    && str2 != null && str2.equals(this.focusConvId)) {
                fetchMessages = this.focusMsgs;
                say("   ⚡ 用刚拉到的消息（不重新请求）");
            } else {
                fetchMessages = this.client.fetchMessages(str2, i, j);
            }
            if (fetchMessages == null || fetchMessages.isEmpty()) {
                say("   ⚠️ 这个会话没拉到消息");
                sendText(str2, i, j, "这个会话没拉到消息（可能太新或接口空返回）");
                return;
            }
            java.util.Collections.sort(fetchMessages, new java.util.Comparator<com.douyin.im.ImClient.Msg>() { // from class: com.douyin.im.AutoReply.2
                @Override // java.util.Comparator
                public int compare(com.douyin.im.ImClient.Msg msg, com.douyin.im.ImClient.Msg msg2) {
                    if (msg.createTime != msg2.createTime) {
                        return msg.createTime < msg2.createTime ? -1 : 1;
                    }
                    if (msg.serverMsgId != msg2.serverMsgId) {
                        return msg.serverMsgId < msg2.serverMsgId ? -1 : 1;
                    }
                    return 0;
                }
            });
            com.douyin.im.ImClient.Msg msg = pickAbove(fetchMessages, j2, triggerBack);
            if (msg == null) {
                say("   ⚠️ 上面不足 " + triggerBack + " 条消息");
                sendText(str2, i, j, "上面不足 " + triggerBack + " 条消息，取不到");
                return;
            }
            say("   ✅ 取到往上第 " + triggerBack + " 条：发送者 " + (selfUid() != 0 && msg.sender == selfUid() ? "我" : "别人") + " uid=" + msg.sender + " msg_type=" + msg.messageType + " msgId=" + msg.serverMsgId);
            say("   💡 复制上面 JSON 到主页输入框，点「还原转义」就能直接发");
            java.lang.String str4 = msg.content == null ? "" : msg.content;
            say("   JSON 长度 " + str4.length() + "，已复制到剪贴板（去主页点「粘贴」再点「发送」）");
            copyToClipboard(str4);
            say("   JSON = " + clip(str4, 6000));
            if (!str4.isEmpty()) {
                str3 = str4;
            } else {
                str3 = "（这条消息 content 为空）";
            }
            sendText(str2, i, j, str3);
        } catch (java.lang.Exception e) {
            say("   ❌ 拉消息异常：" + e);
        }
    }

    /** 把 JSON 塞进系统剪贴板 —— 主页那边点「粘贴」就能直接拿到 */
    private void copyToClipboard(final java.lang.String txt) {
        if (txt == null || txt.isEmpty()) return;
        try {
            this.ui.post(new java.lang.Runnable() {
                public void run() {
                    try {
                        android.content.Context ctx = com.douyin.im.AppCtx.get();
                        if (ctx == null) return;
                        android.content.ClipboardManager cm =
                                (android.content.ClipboardManager)
                                        ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE);
                        if (cm != null) cm.setPrimaryClip(
                                android.content.ClipData.newPlainText("json", txt));
                    } catch (java.lang.Exception ignored) { }
                }
            });
        } catch (java.lang.Exception ignored) { }
    }

    private void sendText(java.lang.String str, int i, long j, java.lang.String str2) {
        java.lang.String text = com.douyin.im.Cards.text(str2);
        try {
            java.lang.String tk = this.client.cachedTicket(str);
            if (tk.isEmpty()) {
                com.douyin.im.ImClient.TicketResult tr0 = this.client.getTicket(str, i, j);
                if (tr0.ok) tk = tr0.ticket;
            }
            com.douyin.im.ImClient.SendResult sendMessage = this.client.sendMessage(str, i, j, text, 7, tk);
            if (!sendMessage.ok && sendMessage.checkCode == 2) {
                com.douyin.im.ImClient.TicketResult ticket2 = this.client.getTicket(str, i, j);
                if (ticket2.ok) {
                    sendMessage = this.client.sendMessage(str, i, j, text, 7, ticket2.ticket);
                }
            }
            if (sendMessage.ok) {
                if (sendMessage.serverMsgId != 0) {
                    this.seen.add(java.lang.Long.valueOf(sendMessage.serverMsgId));
                }
                rememberSelf(com.douyin.im.Cards.text(str2));
                // 用户第 8 条：记下「机器人跟这个会话说过话」，聊天页按它排序
                AppState.markBotChat(str);
                statOnSent(true);
                LogStore.add("TX: OK[msg_type=7,serverMsgId=" + sendMessage.serverMsgId
                        + ",http_status=" + sendMessage.httpStatus
                        + ",checkCode=" + sendMessage.checkCode
                        + "]:" + clip(text, 600));
                return;
            }
            statOnSent(false);
            LogStore.add("TX: FAIL[msg_type=7,http_status=" + sendMessage.httpStatus
                    + ",checkCode=" + sendMessage.checkCode + "]: " + sendMessage.checkMessage);
        } catch (java.lang.Exception e) {
            say("   ❌ 回文字异常：" + e);
        }
    }

    private void sendRaw(java.lang.String str, int i, long j, java.lang.String str2, int i2) {
        try {
            java.lang.String tk = this.client.cachedTicket(str);
            if (tk.isEmpty()) {
                com.douyin.im.ImClient.TicketResult tr0 = this.client.getTicket(str, i, j);
                if (tr0.ok) tk = tr0.ticket;
            }
            com.douyin.im.ImClient.SendResult sendMessage = this.client.sendMessage(str, i, j, str2, i2, tk);
            if (!sendMessage.ok && sendMessage.checkCode == 2) {
                com.douyin.im.ImClient.TicketResult ticket2 = this.client.getTicket(str, i, j);
                if (ticket2.ok) {
                    sendMessage = this.client.sendMessage(str, i, j, str2, i2, ticket2.ticket);
                }
            }
            if (sendMessage.ok) {
                if (sendMessage.serverMsgId != 0) {
                    this.seen.add(java.lang.Long.valueOf(sendMessage.serverMsgId));
                }
                rememberSelf(str2);
                AppState.markBotChat(str);
                statOnSent(true);
                // TX: OK[msg_type=7,serverMsgId=...,http_status=0,checkCode=0]:{...}
                LogStore.add("TX: OK[msg_type=" + i2
                        + ",serverMsgId=" + sendMessage.serverMsgId
                        + ",http_status=" + sendMessage.httpStatus
                        + ",checkCode=" + sendMessage.checkCode
                        + "]:" + clip(str2, 600));
                return;
            }
            statOnSent(false);
            LogStore.add("TX: FAIL[msg_type=" + i2
                    + ",http_status=" + sendMessage.httpStatus
                    + ",checkCode=" + sendMessage.checkCode
                    + "]: " + sendMessage.checkMessage);
        } catch (java.lang.Exception e) {
            say("   ❌ 发送异常：" + e);
        }
    }

    /**
     * 投递给插件的 senderName 必须是**发这句话的人**，不是会话名。
     *
     * 之前三处 Inbox.push 一律传 PageChats.displayName(conv)：私聊恰好等于对方，
     * 但群里那是群名 —— 插件于是把「测试群说：你好」喂给模型，AI 分不清谁在说话。
     * 私聊继续用会话名（它就是对方），群聊按 uid 查昵称，查不到退 uid。
     */
    private static String senderLabel(com.douyin.im.ImClient.Conv conv, long sender) {
        if (conv != null && conv.type == 2) {
            String nm = AppState.nameOf(String.valueOf(sender));
            if (nm != null && !nm.isEmpty() && !nm.startsWith("uid ")) return nm;
            return "uid " + sender;
        }
        return conv == null ? ("uid " + sender) : PageChats.displayName(conv);
    }

    private void noteOther(com.douyin.im.ImClient.Msg msg, java.lang.String str) {
        if (msg == null || msg.content == null || msg.content.isEmpty()) {
            return;
        }
        if (msg.serverMsgId == 0 || !this.seenOthers.contains(java.lang.Long.valueOf(msg.serverMsgId))) {
            if (msg.serverMsgId != 0) {
                if (this.seenOthers.size() > 500) {
                    this.seenOthers.clear();
                }
                this.seenOthers.add(java.lang.Long.valueOf(msg.serverMsgId));
            }
            int i = this.othersLogged;
            if (i > 60) {
                return;
            }
            this.othersLogged = i + 1;
            // 「[22:00:25]昵称: (json)」—— 时间戳由 LogStore 统一加
            // 名字从本地表取（会话表里的单聊名字 / 群里抓到的成员名），取不到才退回 uid。
            java.lang.String who = com.douyin.im.AppState.nameOf(java.lang.String.valueOf(msg.sender));
            if (who == null || who.isEmpty()) who = java.lang.String.valueOf(msg.sender);
            if (msg.messageType == 7) {
                LogStore.add("RX: " + who + "(uid " + msg.sender + ") msg_type=7:" + clip(str == null ? "" : str, 200));
                return;
            }
            LogStore.add("RX: " + who + "(uid " + msg.sender + ") msg_type=" + msg.messageType
                    + ":" + clip(msg.content, 900));
        }
    }

    /**
     * 这条消息是不是 @ 了我。
     *
     * 抖音的 @ 有三种落地方式，全都判一遍：
     *   1. content.mention_users 里带我的 uid（网页端发消息就是这个）
     *   2. richTextInfos 里有 type=mention / at 的元素，uid 或 sec_uid 是我
     *   3. 纯文本里出现 "@我的昵称"
     */
    /**
     * 从图片/表情类消息的 content 里挖出第一张图的直链。
     * 抖音的图片消息（msg_type=2 / 14）body 是 OnlyPictureContent：
     *   {"resource_url":{"uri":"tos-cn-...","url_list":["https://p3-sign..."]}, "mime":"image/jpeg", ...}
     * 拿 url_list[0] 直接 GET 就能拿到二进制，插件再交给模型看。
     */
    /**
     * 把一条图片消息变成「能取到图」的东西：
     *   - 有 url_list 就返回 http 直链；
     *   - 只有 inline_pic（故事图片 type=27）就返回 data:image/webp;base64,... ，
     *     插件那边会认出 data: 前缀直接解码，不用联网下载。
     */
    /**
     * 把这条消息带的图/封面/表情包存下来（用户 m07257-3）。
     *
     * 判定统一交给 MsgCard —— 这里不再维护第二套 msg_type 表，
     * 否则又会出现「气泡认为有图、缓存当封面」那种错位（m06048 踩过一次）。
     * 开关关着时 MediaCache.warm 自己会直接返回，这里不用判。
     */
    static void cacheMedia(ImClient.Msg m) {
        if (m == null || m.content == null || m.content.isEmpty()) return;
        try {
            MsgCard mc = MsgCard.of(m);
            /*
             * 有加密原图就先预热原图（用户这次第 2 条）。
             *
             * 顺序要在缩略图前面：缩略图那张 inline_pic 在气泡里就够用了，
             * 真正需要提前准备的是「点开大图」要用的解密原图 ——
             * 原图动辄 20MB + AES-GCM + HEIC 解码，用户点到时才跑会明显卡一下。
             * warmOrigin 内部同样受「媒体缓存」开关约束，关了就不预热。
             */
            if (mc != null && mc.canDecrypt() && mc.kind == MsgCard.KIND_IMAGE) {
                MediaCache.warmOrigin(mc.encryptedChain(), mc.skey);
            }
            if (mc != null && mc.hasImg() && mc.img != null && !mc.img.isEmpty()) {
                if (mc.img.startsWith("http")) {
                    int kind = mc.kind == MsgCard.KIND_IMAGE ? MediaCache.KIND_IMAGE
                            : (mc.kind == MsgCard.KIND_EMOJI ? MediaCache.KIND_EMOJI
                            : MediaCache.KIND_COVER);
                    MediaCache.warm(mc.img, kind);
                    return;
                }
                if (mc.img.startsWith("data:image")) {
                    MediaCache.warmData(mc.img);
                    return;
                }
            }
            // MsgCard 拿不到图时退回原始字段扫一遍（有些卡片的 url_list 结构不规范）
            java.lang.String imgU = imageOf(m.content);
            if (imgU.startsWith("http")) {
                MediaCache.warm(imgU, MediaCache.KIND_IMAGE);
            } else if (imgU.startsWith("data:image")) {
                MediaCache.warmData(imgU);
            } else {
                java.lang.String cover = coverOf(m.content);
                if (cover.startsWith("http")) {
                    boolean emo = m.messageType == 5 || m.messageType == 72
                            || m.messageType == 112;
                    MediaCache.warm(cover, emo ? MediaCache.KIND_EMOJI : MediaCache.KIND_COVER);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    static java.lang.String imageOf(java.lang.String content) {
        if (content == null || content.isEmpty()) return "";
        /*
         * 顺序：inline_pic 优先，CDN 直链兜底。
         *
         * 用户 m08664 那条消息的 resource_url 是 EncryptUrlModel
         * （键名 large_url_list / medium_url_list / origin_url_list /
         * thumb_url_list / skey，见 smali32/.../chat/media/EncryptUrlModel.smali）。
         * 实测这些 URL 返回 200 但内容是密文（application/octet-stream，
         * 首字节 1d5b9dfb…，熵 1.0，RIFF/JPEG/PNG 全不匹配），下来也解不开。
         * 而同一条消息的 inline_pic 是明文 WebP（RIFF+WEBP，VP8 160x355），
         * 能直接显示 —— 缩略图也比灰框强。
         *
         * 普通聊天图片不走 EncryptUrlModel，CDN 那条照样有效，所以留着兜底。
         */
        int i0 = content.indexOf("\"inline_pic\"");
        if (i0 >= 0) {
            int q1 = content.indexOf('"', content.indexOf(':', i0));
            if (q1 >= 0) {
                int q2 = content.indexOf('"', q1 + 1);
                if (q2 > q1) {
                    java.lang.String b0 = content.substring(q1 + 1, q2)
                            .replace("\\n", "").replace("\\r", "").replace("\\/", "/").trim();
                    if (b0.length() >= 64) return "data:image/webp;base64," + b0;
                }
            }
        }
        java.lang.String u = imageUrlOf(content);
        if (u != null && !u.isEmpty()) return u;
        int i = content.indexOf("\"inline_pic\"");
        if (i < 0) return "";
        int q1 = content.indexOf('"', content.indexOf(':', i));
        if (q1 < 0) return "";
        int q2 = content.indexOf('"', q1 + 1);
        if (q2 < 0) return "";
        java.lang.String b64 = content.substring(q1 + 1, q2);
        // JSON 里的换行是字面量 \n 两个字符，base64 解码前要全部去掉
        b64 = b64.replace("\\n", "").replace("\\r", "").replace("\\/", "/").trim();
        if (b64.length() < 64) return "";
        return "data:image/webp;base64," + b64;
    }

    static java.lang.String imageUrlOf(java.lang.String content) {
        if (content == null || content.isEmpty()) return "";
        int i = content.indexOf("\"url_list\"");
        if (i < 0) return "";
        int a = content.indexOf('[', i);
        if (a < 0) return "";
        int b = content.indexOf(']', a);
        if (b < 0) return "";
        java.lang.String seg = content.substring(a + 1, b);
        int q1 = seg.indexOf('"');
        if (q1 < 0) return "";
        int q2 = seg.indexOf('"', q1 + 1);
        if (q2 < 0) return "";
        java.lang.String u = seg.substring(q1 + 1, q2).trim();
        // JSON 里斜杠常被转义成 \/ ，还原一下
        u = u.replace("\\/", "/");
        /*
         * 抖音的签名直链里 & 全被写成 \u0026（JSON 的 unicode 转义）。
         * 不解开的话下载端拿到的是一条带字面 "\u0026" 的 URL，
         * 服务端签名校验必然失败 —— 这正是「图片下不下来、模型看不到图」的主因。
         */
        u = u.replace("\\u0026", "&").replace("\\u003d", "=").replace("\\u002F", "/");
        return u.startsWith("http") ? u : "";
    }

    static boolean atMe(java.lang.String content, long selfUid) {
        if (content == null || content.isEmpty()) return false;
        if (selfUid == 0) return false;
        java.lang.String id = java.lang.String.valueOf(selfUid);
        // 1) 新版：richTextInfos 里 infoType=1 且 info.uid 是我
        //    实测原始 content：{"richTextInfos":[{"info":{"uid":"1428992248785912",
        //    "con_id":"6672657342376444429"},"infoType":1,"length":3,"location":0}],...}
        int q = 0;
        while (true) {
            int i = content.indexOf("\"infoType\":", q);
            if (i < 0) break;
            int j = i + 11;
            int k = j;
            while (k < content.length() && (content.charAt(k) == ' ' || content.charAt(k) == '"')) k++;
            int k2 = k;
            while (k2 < content.length() && content.charAt(k2) >= '0' && content.charAt(k2) <= '9') k2++;
            java.lang.String typ = content.substring(k, k2);
            if (typ.equals("1") || typ.equals("4")) {
                // 往前找这个对象的起点，往后到对象结束，整段里带我的 uid 就算 @ 我
                int from = Math.max(0, content.lastIndexOf('{', i));
                int depth = 0, to = from, p2 = from;
                boolean inStr = false, esc = false;
                while (p2 < content.length()) {
                    char ch = content.charAt(p2);
                    if (esc) { esc = false; }
                    else if (ch == '\\') { esc = true; }
                    else if (ch == '"') { inStr = !inStr; }
                    else if (!inStr && ch == '{') depth++;
                    else if (!inStr && ch == '}') { depth--; if (depth == 0) { to = p2 + 1; break; } }
                    p2++;
                }
                if (to > from && content.substring(from, to).contains(id)) return true;
            }
            q = k2 > j ? k2 : j;
        }
        // 2) 旧版：mention_users 数组里带我
        int p = content.indexOf("\"mention_users\"");
        if (p >= 0) {
            int end2 = content.indexOf(']', p);
            if (end2 > p && content.substring(p, end2).contains(id)) return true;
        }
        // 3) 兜底："type":"mention"/"at"/"at_user" 段里带我
        q = 0;
        while (true) {
            int i = content.indexOf("\"type\":\"", q);
            if (i < 0) break;
            int j = i + 8;
            int k = content.indexOf('"', j);
            if (k < 0) break;
            java.lang.String tp = content.substring(j, k);
            if (tp.equals("mention") || tp.equals("at") || tp.equals("at_user")) {
                int seg = content.indexOf('}', k);
                java.lang.String body = seg > k ? content.substring(k, seg) : content.substring(k);
                if (body.contains(id)) return true;
            }
            q = k + 1;
        }
        return false;
    }

    /**
     * ext 里的被 @ 名单（用户 m07035-2）。
     *
     * 服务端有两种写法：content 里的 richTextInfos（atMe 已经在看），
     * 和 ext["s:mentioned_users"]（逗号分隔的 uid 列表）。
     * 以前只认前一种，所以「别人 @ 我但客户端只在 ext 里写」这一类整批漏掉，
     * 用户看到的就是「别人艾特他他根本没反应」。
     */
    static boolean mentionsMe(ImClient.Msg msg, long selfUid) {
        if (msg == null || selfUid == 0) return false;
        java.lang.String m = msg.mentions;
        if (m == null || m.isEmpty()) return false;
        return m.contains(java.lang.String.valueOf(selfUid));
    }

    /**
     * 视频封面 / 表情包图的直链（用户 m02102 第 4 条要缓存这些）。
     *
     * README18 说得很清楚：卡片内容里本来就带 cover_url / content_thumb /
     * mask_url，能直接拿就不用再调 aweme/detail 那套接口。
     * 三个字段都是 {@code {"uri":..,"url_list":[..]}} 的形状，
     * 所以挨个试，取第一个能解析出 http 直链的。
     */
    /**
     * 卡片封面直链。
     *
     * ⚠ 不要用 content_thumb —— 那是作者头像（uri 里带 aweme-avatar/、query 带 sc=avatar，
     * 只有 100x100）。用户 m03102-4/7 看到「视频卡片的图是作者头像」就是这个原因。
     * 优先 cover_url 里不带 ~tplv 的 /obj/ 原图，口径与 media_dl.py 的 pick_cover_url() 一致。
     */
    static java.lang.String coverOf(java.lang.String content) {
        if (content == null || content.isEmpty()) return "";
        java.lang.String[] keys = {"\"cover_url\"", "\"mask_url\"", "\"cover_url_v2\"",
                "\"poster\"", "\"dynamic_cover\"", "\"origin_cover\"", "\"cover\"",
                "\"static_url\""};
        for (int i = 0; i < keys.length; i++) {
            int p = content.indexOf(keys[i]);
            if (p < 0) continue;
            int start = p + keys[i].length();
            int end = Math.min(content.length(), start + 1600);
            java.lang.String seg = content.substring(start, end);
            int u = seg.indexOf("\"url_list\"");
            if (u < 0) continue;
            java.lang.String arr = seg.substring(u);
            int arrEnd = arr.indexOf(']');
            if (arrEnd > 0) arr = arr.substring(0, arrEnd);
            /*
             * 同一个 url_list 里前几张常常是带 ~tplv-dy-im-sharing 的缩略模板图，
             * 真正的大图是不带 ~tplv 的 /obj/ 路径 —— 先找它。
             */
            java.lang.String best = "";
            int q = 0;
            while (true) {
                int q1 = arr.indexOf('"', q);
                if (q1 < 0) break;
                int q2 = arr.indexOf('"', q1 + 1);
                if (q2 < 0) break;
                java.lang.String one = arr.substring(q1 + 1, q2)
                        .replace("\\/", "/").replace("\\u0026", "&").replace("\\u003d", "=");
                if (one.startsWith("http")) {
                    if (one.indexOf("/obj/") >= 0 && one.indexOf("~tplv") < 0) return one;
                    if (best.isEmpty()) best = one;
                }
                q = q2 + 1;
            }
            if (!best.isEmpty()) return best;
            java.lang.String got = imageUrlOf(seg.substring(u));
            if (got != null && got.startsWith("http")) return got;
        }
        return "";
    }

    /**
     * 把卡片压成一行给人（模型）看的描述。
     * 视频卡 long 里最有用的是 content_title（视频文案）和 content_name（作者昵称），
     * 只喂这两个，别把 cover_url 那一堆签名参数塞进去烧 token。
     */
    public static java.lang.String cardDigest(java.lang.String content, int msgType) {
        if (content == null || content.isEmpty()) return null;
        if (isBlankContent(content)) return null;
        String title = jsonField(content, "content_title");
        if (title.isEmpty()) title = jsonField(content, "title");
        if (title.isEmpty()) title = jsonField(content, "desc");
        /*
         * 动态卡（aweType:1009 这类 LYNX 模板卡）没有 content_title，文案全在 tips 里，
         * 形如 {"tips":"对方领取了火星 {{0}}","template":[...],"aweType":1009}。
         *
         * 以前这里只认 content_title/title/desc，动态卡一律落到「（对方分享了一个卡片，
         * 没有标题）」—— 模型看到「没有标题」就去猜，经常把它当成「对方跟我说了句话」，
         * 于是对着「领取了火星」胡说八道。现在把 tips 当标题用，并且把 {{0}} 之类的
         * 占位符清掉，句子读起来像正常的系统提示。
         */
        if (title.isEmpty()) {
            String tips = jsonField(content, "tips");
            if (!tips.isEmpty()) title = tidyTips(tips);
        }
        if (title.isEmpty()) title = jsonField(content, "msgHint");
        String name = jsonField(content, "content_name");
        if (name.isEmpty()) name = jsonField(content, "name");
        if (name.isEmpty()) name = jsonField(content, "comment_user_name");
        String what;
        switch (msgType) {
            case 8:   what = "视频"; break;
            case 168: what = "视频"; break;
            case 77:  what = "图集"; break;
            case 12:  what = "图片"; break;
            case 2:   what = "图片"; break;
            case 21:  what = "直播间"; break;
            case 26:  what = "链接"; break;
            case 25:  what = "用户名片"; break;
            case 22:  what = "音乐"; break;
            case 5:   what = "表情"; break;
            case 105: what = "评论分享"; break;
            case 110: what = "卡片"; break;
            default:  what = "卡片"; break;
        }
        /*
         * aweType 能进一步分辨「这是系统提示卡还是他发的内容卡」。
         * 1009 = LYNX 动态提示卡（连麦/火星/贴纸成就这类），本质是抖音塞进来的
         * 系统消息，不是对方说的话 —— 模型必须知道这一点，否则会去接话。
         */
        int awe = intField(content, "aweType");
        if (awe == 1009) what = "动态提示卡";
        else if (awe == 2502) what = "用户名片";
        else if (awe == 700) what = "文字卡";
        else if (awe == 800) what = "作品卡";
        /*
         * 输出成一句「他分享了一个视频：xxx」。
         *
         * 用户反馈：模型有时候把别人分享的视频当成「那个人跟我说的话」，
         * 于是对着视频标题回一句莫名其妙的答复。以前这里输出 `[视频] 标题`，
         * 方括号在模型眼里太像正文标签。现在统一写成一句话，
         * 「分享了」这个动词明确表示那不是他说的话。
         */
        if (title.isEmpty() && name.isEmpty()) {
            return "（对方发来一个" + what + "，没有可读文字，不是他说的话）";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("（对方发来一个").append(what);
        if (!title.isEmpty()) sb.append("：").append(title);
        if (!name.isEmpty() && !name.equals(title)) sb.append(" · 作者 ").append(name);
        sb.append("。这是分享内容，不是他说的话）");
        return sb.toString();
    }

    /** 模板占位符清理：`对方领取了火星 {{0}}` → `对方领取了火星` */
    private static java.lang.String tidyTips(java.lang.String s) {
        String t = s.replaceAll("\\{\\{\\s*\\d+\\s*\\}\\}", "")
                .replaceAll("\\{\\s*\\d+\\s*\\}", "")
                .replaceAll("\\s{2,}", " ")
                .trim();
        return t;
    }

    /** 取 JSON 里的整数字段（aweType / msg_type 这类），取不到返回 0。 */
    private static int intField(java.lang.String json, java.lang.String key) {
        String k = "\"" + key + "\":";
        int i = json.indexOf(k);
        if (i < 0) return 0;
        int p = i + k.length();
        while (p < json.length() && (json.charAt(p) == ' ' || json.charAt(p) == '"')) p++;
        int b = p;
        if (b < json.length() && (json.charAt(b) == '-' )) b++;
        int e = b;
        while (e < json.length() && Character.isDigit(json.charAt(e))) e++;
        if (e <= b) return 0;
        try { return Integer.parseInt(json.substring(b, e)); } catch (Throwable t) { return 0; }
    }

    /** 从 JSON 里取第一个字符串字段值（有转义也能取对）。 */
    private static java.lang.String jsonField(java.lang.String json, java.lang.String key) {
        String k = "\"" + key + "\":\"";
        int i = json.indexOf(k);
        if (i < 0) return "";
        int b = i + k.length();
        StringBuilder sb = new StringBuilder();
        int p = b;
        while (p < json.length()) {
            char c = json.charAt(p);
            if (c == '\\' && p + 1 < json.length()) {
                char n = json.charAt(p + 1);
                if (n == 'n') sb.append('\n');
                else if (n == 't') sb.append('\t');
                else if (n == 'r') sb.append('\r');
                else if (n == 'u' && p + 5 < json.length()) {
                    try { sb.append((char) Integer.parseInt(json.substring(p + 2, p + 6), 16)); p += 6; continue; }
                    catch (Exception e) { sb.append(n); p += 2; continue; }
                } else sb.append(n);
                p += 2;
                continue;
            }
            if (c == '"') break;
            sb.append(c);
            p++;
        }
        return sb.toString().trim();
    }

    /** 给 LocalApi /history 用的纯文本提取（卡片也能抠出可读文字）。 */
    /** 服务端偶尔会下发空 content（2 字节的 "{}"），这种一律当「空消息」处理。 */
    public static boolean isBlankContent(java.lang.String content) {
        if (content == null) return true;
        java.lang.String t = content.trim();
        if (t.isEmpty()) return true;
        if (t.equals("{}") || t.equals("[]") || t.equals("null")) return true;
        return t.length() <= 2 && (t.equals("{}") || t.equals("[]"));
    }

    public static java.lang.String text(java.lang.String content) {
        if (content == null) return "";
        if (isBlankContent(content)) return "（空消息）";
        java.lang.String t = plainText(content);
        if (t != null && !t.trim().isEmpty()) return t.trim();
        java.lang.String d = cardDigest(content, 0);
        if (d != null && !d.equals("[卡片]")) return d;
        // 卡片没有 text 节点，退一步把 title/desc/content_name 之类的字段露出来
        for (java.lang.String k : new java.lang.String[]{"\"title\"", "\"desc\"", "\"content_title\"", "\"content_name\"", "\"name\"", "\"push_detail\""}) {
            int i = content.indexOf(k + ":\"");
            if (i < 0) continue;
            int b = i + k.length() + 2;
            int e = content.indexOf('"', b);
            if (e > b) {
                java.lang.String v = content.substring(b, e).trim();
                if (!v.isEmpty()) return v;
            }
        }
        // 认不出来的卡片：只报类型号，别把 "2 字节的卡片" 这种鬼话喂给模型
        return "（一条暂时读不懂的消息）";
    }

    private static java.lang.String plainText(java.lang.String str) {
        if (str == null) {
            return null;
        }
        int i = 0;
        java.lang.String pickText = pickText(str, 0);
        if (pickText != null) {
            return pickText;
        }
        java.lang.StringBuilder sb = new java.lang.StringBuilder();
        while (true) {
            java.lang.String pickText2 = pickText(str, i);
            if (pickText2 == null) {
                break;
            }
            sb.append(pickText2);
            int indexOf = str.indexOf("\"text\":\"", i);
            if (indexOf < 0) {
                break;
            }
            i = indexOf + 8;
        }
        if (sb.length() == 0) {
            return null;
        }
        return sb.toString();
    }

    private static java.lang.String pickText(java.lang.String str, int i) {
        int i2;
        int indexOf = str.indexOf("\"text\":\"", i);
        if (indexOf < 0) {
            return null;
        }
        int i3 = indexOf + 8;
        java.lang.StringBuilder sb = new java.lang.StringBuilder();
        while (i3 < str.length()) {
            char charAt = str.charAt(i3);
            if (charAt == '\\' && (i2 = i3 + 1) < str.length()) {
                char charAt2 = str.charAt(i2);
                if (charAt2 == 'n') {
                    sb.append('\n');
                } else if (charAt2 == 't') {
                    sb.append('\t');
                } else if (charAt2 == 'r') {
                    sb.append('\r');
                } else if (charAt2 == '\"') {
                    sb.append('\"');
                } else if (charAt2 == '\\') {
                    sb.append('\\');
                } else if (charAt2 == '/') {
                    sb.append('/');
                } else if (charAt2 == 'u' && i3 + 5 < str.length()) {
                    int i4 = i3 + 6;
                    try {
                        sb.append((char) java.lang.Integer.parseInt(str.substring(i3 + 2, i4), 16));
                        i3 = i4;
                    } catch (java.lang.Exception e) {
                        sb.append(charAt2);
                    }
                } else {
                    sb.append(charAt2);
                }
                i3 += 2;
            } else {
                if (charAt == '\"') {
                    break;
                }
                sb.append(charAt);
                i3++;
            }
        }
        return sb.toString();
    }

    private static boolean isIdCmd(java.lang.String str) {
        if (str == null) {
            return false;
        }
        return str.trim().replace((char) 65295, '/').equals(CMD_ID);
    }

    private static java.lang.String snip(java.lang.String str) {
        return str == null ? "" : str.length() <= 24 ? str : str.substring(0, 24) + "…";
    }

    private static java.lang.String clip(java.lang.String str, int i) {
        return str == null ? "" : str.length() <= i ? str : str.substring(0, i) + "…";
    }

    /**
     * 我自己的 uid。
     *
     * 以前只认 client.deviceId —— 这个值在 Service 单独拉起、或者登录时 uid
     * 没落盘的情况下会是空串，于是 selfUid() 返回 0，_handle() 第一行就 return，
     * 或者更糟：自己的消息被判成「别人发的」又喂回收件箱，形成自问自答。
     * 现在按可靠度依次退：client.deviceId → AppState.uid → 已落盘的 SP。
     */
    /** 记住上一次算出来的自己 uid，SP 也读不到的时候别退化成 0。 */
    private volatile long cacheSelfUid = 0L;

    /**
     * 最近 2 分钟我自己发出去的正文。
     *
     * 这是自答 bug 的最后一道闸：uid 判定只要有一个环节错（deviceId 落盘成
     * 空、AppState.uid 还没 reload、切号瞬间的竞态），我发的话就会被当成
     * 「别人刚说的」重新喂进收件箱，于是模型回一句我刚说过的话。
     * 按「内容 + 时间窗」认一遍，成本几乎为零，但能把这类误判全部吃掉。
     */
    private final java.util.LinkedHashMap<String, java.lang.Long> recentSelf =
            new java.util.LinkedHashMap<String, java.lang.Long>();

    private void rememberSelf(String text) {
        if (text == null) return;
        String t = text.trim();
        if (t.isEmpty()) return;
        synchronized (recentSelf) {
            if (recentSelf.size() > 80) {
                java.util.Iterator<String> it = recentSelf.keySet().iterator();
                if (it.hasNext()) { it.next(); it.remove(); }
            }
            recentSelf.put(t, java.lang.Long.valueOf(System.currentTimeMillis()));
        }
    }

    /** 当前活着的引擎实例（KeepAliveService 里只有一个），给静态入口用。 */
    private static volatile AutoReply LIVE;

    /** 引擎实例（悬浮球统计用），没起就返回 null。 */
    public static AutoReply current() {
        return LIVE;
    }

    /** 给外面（PageChats 等）用的静态入口：引擎没起就当没有。 */
    public static boolean recentSelfHit(String text) {
        AutoReply a = LIVE;
        return a != null && a.isRecentSelf(text);
    }

    /** 这句话是不是我刚发出去的（2 分钟内）。 */
    public boolean isRecentSelf(String text) {
        if (text == null) return false;
        String t = text.trim();
        if (t.isEmpty()) return false;
        synchronized (recentSelf) {
            java.lang.Long at = recentSelf.get(t);
            if (at == null) return false;
            if (System.currentTimeMillis() - at.longValue() > 120000L) {
                recentSelf.remove(t);
                return false;
            }
            return true;
        }
    }

    private long selfUid() {
        return com.douyin.im.Self.uid();
    }

    private static long parseUid(java.lang.String s) {
        if (s == null) return 0L;
        java.lang.String t = s.trim();
        if (t.isEmpty()) return 0L;
        try {
            return java.lang.Long.parseLong(t);
        } catch (java.lang.Exception e) {
            return 0L;
        }
    }

    /* JADX INFO: Access modifiers changed from: private */
    public java.lang.String selfUidString() {
        long v = selfUid();
        return v == 0 ? "" : java.lang.String.valueOf(v);
    }

    /* JADX INFO: Access modifiers changed from: private */
    /**
     * 这一轮该等多久。
     *
     * 刚有人说话（BUSY_HOLD_MS 内）→ busyMs，抓得动回复；
     * 安静下来 → idleMs，慢慢探。
     *
     * 2026-11-20 被风控之后加了一档「深睡」：整整 15 分钟没人说话就退到 4 倍慢档。
     * 一天里绝大多数的会话根本没有活动，没理由一直按 1.2 秒的节奏敲接口。
     */
    private long idleInterval() {
        long now = System.currentTimeMillis();
        long base;
        if (this.lastLiveAt > 0 && now - this.lastLiveAt < BUSY_HOLD_MS) {
            base = this.busyMs;
        } else {
            long quiet = this.lastLiveAt == 0 ? now - this.quietSince : now - this.lastLiveAt;
            /*
             * 空闲档位（用户 m08057 定的）：
             *   · 刚安静下来        → 1.5 秒一轮
             *   · 15 分钟没动静     → 2.5 秒一轮
             *   · 30 分钟没动静     → 4 秒一轮
             *   · 再往后（1 小时+） → 6 秒一轮，别把自己当闹钟
             * 这四个数是「基准」，AI 给的倍率会乘在上面。
             */
            if (quiet > 3600000L) base = 6000L;
            else if (quiet > 1800000L) base = 4000L;
            else if (quiet > 900000L) base = 2500L;
            else base = 1500L;
        }
        /*
         * 两档彻底分开（用户 m08031：「速度应该是我关闭智能限速的速度，可是已经开了」）：
         *   · 关智能限速 → 250~400ms 一轮，等于秒回
         *   · 开智能限速 → 上面那套基准 × AI 倍率，硬下限 700ms
         */
        if (!AppState.slowPoll()) {
            long fast = base / 3;
            if (fast < 250L) fast = 250L;
            if (fast > 400L) fast = 400L;
            return fast;
        }
        /*
         * AI 倍率（用户 m08057）：
         *   插件每周两次（周六早上、周一早上）把记录文件丢给模型，
         *   模型回 24 个倍率写进 Heat。这里只做乘法 ——
         *   1.5 × 0.5 = 750ms（热闹时段探得勤），
         *   4.0 × 2.0 = 8 秒（深夜冷清时段几乎不动）。
         * 倍率被 Heat 夹在 0.3~3.0，所以最坏也不会到 0 或者 20 秒。
         */
        double r = Heat.rateNow();
        long scaled = (long) (base * r);
        if (scaled < 700L) scaled = 700L;
        return scaled;
    }

    public void say(final java.lang.String str) {
        this.ui.post(new java.lang.Runnable() { // from class: com.douyin.im.AutoReply.3
            @Override // java.lang.Runnable
            public void run() {
                if (com.douyin.im.AutoReply.this.log != null) {
                    com.douyin.im.AutoReply.this.log.line(str);
                }
            }
        });
    }
}
