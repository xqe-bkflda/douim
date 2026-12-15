package com.douyin.im;

import android.os.Handler;
import android.os.Looper;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 外部 API 模式的代聊大脑 —— 不依赖 dsh，在 App 里直接问模型。
 *
 * 为什么必须有这个类
 * ------------------
 * 之前的架构是反的：App 只负责收消息，把消息塞进收件箱，然后**等 dsh 那边
 * 的插件**来取、来问模型、再调 /send 发回去。于是「外部 API 模式」实际上是
 * 「dsh 必须装着、插件必须跑着，只是插件改问外部 API」——
 * 用户说的那句「不是所有人都有 dsh」就是这件事：没装 dsh 的人切成外部 API
 * 之后，一条回复都收不到，因为插件不在，没人来取收件箱。
 *
 * 更糟的是循环依赖：切成外部 API 后 App 会关掉本地端口（这是对的，省电、
 * 不让别的 App 扫），而插件要连端口才能读到 base/key/model —— 端口一关，
 * 插件永远拿不到配置，askFallback 直接 `if (!base||!key||!model) return null`，
 * 静默失败。整条链路看起来「配好了」，其实一句话都不会回。
 *
 * 这个类把这半边接回来：只要 `useDsh=false` 且模型配好了，App 自己就是那个
 * 「插件」—— 轮询收到的消息，自己拼上下文，自己问模型，自己调 ImClient 发出去。
 *
 * 和 dsh 模式的关系
 * -----------------
 * 两条路互斥，同一个会话不会有两个人回：
 *   useDsh=true  → 这里完全不启动（收件箱留给插件取）
 *   useDsh=false → 插件那边 useDsh 也是 false，它自己也不回（见插件 askOrFallback）
 * 唯一要防的是「刚切完、旧状态还在」那一小段，见 {@link #shouldRun()}。
 */
public final class ApiBrain {

    private static final ApiBrain ONE = new ApiBrain();

    public static ApiBrain current() { return ONE; }

    private final Handler ui = new Handler(Looper.getMainLooper());

    private Thread worker;
    private volatile boolean running;
    /** 每个会话的对话历史（只在这个进程里，重启就清 —— 和「新一代对话」同义） */
    private final Map<String, List<String[]>> history = new HashMap<String, List<String[]>>();

    /** 每个会话上一次处理到的时间，防重复 */
    private final Map<String, Long> lastAt = new HashMap<String, Long>();
    /** 同一会话至少隔这么久才再问一次（秒回会让抖音判定刷屏） */
    private static final long MIN_GAP_MS = 1200L;
    /** 单会话带多少轮上下文：已改为跟随 AppState.contextSize()（响应范围设置） */
    /** 会话历史内存缓冲区下限，防止长跑之后内存一直涨；实际按 contextSize 上浮 */
    private static final int MAX_LINES = 60;

    private ApiBrain() { }

    // ================================================================ 起停

    public boolean isRunning() { return running; }

    /**
     * 现在该由 App 自己当代聊吗。
     *
     * 三个条件缺一不可：
     *   ① 后端选了外部 API
     *   ② 三样都配齐了（base / model 必有；免密钥的不需要 key）
     *   ③ 有登录态（没 token 连发送都做不到）
     */
    public static boolean shouldRun() {
        // 代聊总开关：关掉后外部 API 这条路立刻停手
        if (!AppState.autoReply()) return false;
        // dsh 模式默认交给插件；只有「dsh 不通 + 备用 API 配好」时才由 App 兜底
        if (AppState.useDsh() && !fallbackActive()) return false;
        // 抖音AI搜索免登录：直连 so.douyin.com，不需要抖音 token / 凭据 / 模型
        if ("douyin_search".equals(AppState.loginChannel())) return true;
        if (!AppState.logged()) return false;
        if (fallbackActive()) {
            // 备用 API 走 OpenAI 兼容接口，不依赖登录通道
            String base = AppState.fallbackApiBase();
            String model = AppState.fallbackApiModel();
            return base != null && !base.trim().isEmpty()
                    && model != null && !model.trim().isEmpty();
        }
        // 走登录通道：只要登过、选了模型就算配好了，不需要 base/key
        String lc = AppState.loginChannel();
        if (lc != null && !lc.isEmpty()) {
            String cred = AppState.accountCred(AppState.activeAccount());
            String lm = AppState.loginModel();
            return cred != null && !cred.isEmpty() && lm != null && !lm.isEmpty();
        }
        String base = AppState.apiBase();
        String model = AppState.apiModel();
        if (base == null || base.trim().isEmpty()) return false;
        if (model == null || model.trim().isEmpty()) return false;
        if (!AppState.apiKeyless()) {
            String k = AppState.apiKey();
            if (k == null || k.trim().isEmpty()) return false;
        }
        return true;
    }

    /** dsh 不通，而且确实配了备用 API —— 这时 App 自己顶上代聊。 */
    private static boolean fallbackActive() {
        if (!AppState.useDsh() || AppState.dshOk) return false;
        String base = AppState.fallbackApiBase();
        String model = AppState.fallbackApiModel();
        return base != null && !base.trim().isEmpty()
                && model != null && !model.trim().isEmpty();
    }

    public synchronized void start() {
        if (running) return;
        /*
         * 这里不能再用 shouldRun() 硬拦。
         *
         * 冷启动顺序是：KeepAliveService.onStart -> engine.start() -> ApiBrain.refresh()。
         * 那一刻 AppState.logged()/loginModel 常常还没就绪（token 从 sp 读、
         * 登录通道那条还要 accountCred），一次判定 false 就再也不会有第二次
         * refresh —— 表现就是「配置都对，日志里一条 AI:/TX: 都没有」。
         *
         * 改成线程常驻，条件在每个 loop 轮回里判，配好/登好之后自然开始干活。
         */
        running = true;
        worker = new Thread(new Runnable() {
            public void run() { loop(); }
        }, "douim-apibrain");
        worker.setDaemon(true);
        worker.start();
        LogStore.add("🤖 外部 API 代聊已启动：" + AppState.apiModel());
    }

    public synchronized void stop() {
        running = false;
        worker = null;
    }

    /** 配置改了之后调一次：只要不是 dsh 模式就常驻，条件在 loop 里逐轮判断 */
    public static void refresh() {
        ApiBrain b = ONE;
        // 代聊总开关关掉：两条路都停（ApiBrain 停手；dsh 插件由 LocalApi.inbox 挡住）
        if (!AppState.autoReply()) {
            if (b.isRunning()) b.stop();
            return;
        }
        // dsh 通着就交给插件；dsh 不通但配了备用 API 时也要顶上
        if (AppState.useDsh() && !fallbackActive()) {
            if (b.isRunning()) b.stop();
        } else {
            // 其余情况一律常驻；登录/模型没就绪由 loop 每轮重试，不在启动时一次判死
            if (!b.isRunning()) b.start();
        }
    }

    /**
     * 为什么现在不跑 —— 给日志一句人话，省得用户拿着「没反应」猜。
     */
    static String whyNotRun() {
        if (!AppState.autoReply()) return "代聊开关已关，不自动回复";
        if (AppState.useDsh() && !fallbackActive()) return "当前是 dsh 模式，代聊交给插件";
        if (fallbackActive()) return "dsh 不通，走备用 API（" + AppState.fallbackApiModel() + "）";
        if (!AppState.logged()) return "还没登录抖音";
        String lc = AppState.loginChannel();
        if (lc != null && !lc.isEmpty()) {
            String cred = AppState.accountCred(AppState.activeAccount());
            if (cred == null || cred.isEmpty()) return "登录通道 " + lc + " 的凭据是空的，重新登一次";
            String lm = AppState.loginModel();
            if (lm == null || lm.isEmpty()) return "登录通道 " + lc + " 还没选模型";
            return "就绪";
        }
        String base = AppState.apiBase();
        String model = AppState.apiModel();
        if (base == null || base.trim().isEmpty()) return "API 地址没填";
        if (model == null || model.trim().isEmpty()) return "模型名没填";
        if (!AppState.apiKeyless()) {
            String k = AppState.apiKey();
            if (k == null || k.trim().isEmpty()) return "API Key 没填";
        }
        return "就绪";
    }

    // ================================================================ 主循环

    private void loop() {
        /*
         * 游标从收件箱当前末尾开始，不回灌历史。
         *
         * 这是用户最在意的一条：刚切到外部 API，不该把之前几十条旧消息
         * 一起回一遍。从「现在」开始，只处理新来的。
         */
        long cursor = Inbox.lastSeq();
        boolean said = false;
        while (running) {
            try {
                /*
                 * 每轮检查一次「现在该不该干活」。
                 *
                 * 只在第一次不满足时打一行原因，免得 900ms 刷一条把日志刷爆；
                 * 之后条件满足了就把 said 复位，下次再掉线还能再提示一次。
                 */
                if (!shouldRun()) {
                    if (!said) {
                        said = true;
                        LogStore.add("AI: 代聊待命中（" + whyNotRun() + "）");
                    }
                    Thread.sleep(900L);
                    continue;
                }
                said = false;
                /*
                 * take() 是原子的：取走并标记。
                 *
                 * 用 take 而不是 since，是因为 dsh 那条路也读同一个收件箱 ——
                 * 万一用户切回来，插件不该再回这里有已经回过的那几条。
                 * （正常情况下两边互斥，这只是不该省钱的地方。）
                 */
                List<Inbox.Entry> batch = Inbox.take(cursor);
                if (batch.isEmpty()) {
                    Thread.sleep(900L);
                    continue;
                }
                for (Inbox.Entry e : batch) {
                    if (!running) break;
                    if (e.seq > cursor) cursor = e.seq;
                    // 我自己发的默认跳过；唯一例外是 /cai（主人直接问 AI）
                    if (e.mine && !AutoReply.isCaiCmd(e.text)) continue;
                    if (e.msgType == 1) continue;  // 系统通知（进群/退群）
                    handle(e);
                }
            } catch (Throwable e) {
                if (running) {
                    try { Thread.sleep(1500L); } catch (Throwable ignored) { }
                }
            }
        }
    }

    /** 一条消息 → 问模型 → 发回去 */
    private void handle(Inbox.Entry e) {
        String text = e.text == null ? "" : e.text.trim();
        if (text.isEmpty()) return;
        // 群里必须 @ 我（和引擎那边同一条规则，不能因为换了后端就变成群里全都回）
        boolean group = e.convType == 2;
        if (group && !e.atMe) return;
        /*
         * /cai = 主人自己在直接问 AI（只有本人能用，管理员也不行）。
         * 外部 API 模式下插件不在，这条指令没人接，必须在 App 侧自己处理：
         * 剥掉前缀、标成「主人直接问」，把那句话原样交给模型。
         * 其它指令（/new、/取信息…）仍然不归这里管。
         */
        boolean cai = e.mine && AutoReply.isCaiCmd(text);
        if (text.startsWith("/") && !cai) return;
        if (cai) text = AutoReply.caiBody(text);
        if (text.isEmpty()) return;

        String cid = e.convId == null ? "" : e.convId;
        if (cid.isEmpty()) return;

        // 同一个会话太密就跳过，避免把人刷屏
        Long prev = lastAt.get(cid);
        long now = System.currentTimeMillis();
        if (prev != null && now - prev < MIN_GAP_MS) return;
        lastAt.put(cid, Long.valueOf(now));

        warmHistory(cid, e);
        String prompt = buildPrompt(e, text, cai);
        ApiClient.Req r = new ApiClient.Req();
        /*
         * 两种来源：登录通道优先，其次是「平台 + Key」那套。
         *
         * 登录通道优先是有意的：用户既然专门去登了一次，说明他手上没有 Key，
         * 这时候再拿一个空的 apiBase 去请求只会得到「没填接口地址」。
         */
        String lc = AppState.loginChannel();
        LoginChannels.Channel lch = lc == null || lc.isEmpty()
                ? null : LoginChannels.byId(lc);
        if (fallbackActive()) {
            // dsh 不通：改问备用 API（填在 dsh 展开面板里）
            r.base = AppState.fallbackApiBase();
            r.key = AppState.fallbackApiKey();
            r.model = AppState.fallbackApiModel();
            r.wire = "openai-chat";
            r.keyless = r.key == null || r.key.trim().isEmpty();
        } else if (lch != null) {
            r.base = baseOf(lch.chatUrl);
            r.model = AppState.loginModel();
            r.wire = lch.wire;
            r.loginCred = AppState.accountCred(AppState.activeAccount());
            r.loginId = lch.id;
            if (lch.ua != null && !lch.ua.isEmpty()) r.headers.add(new String[]{"User-Agent", lch.ua});
            for (String[] h : lch.headers) r.headers.add(h);
        } else {
            r.base = AppState.apiBase();
            r.key = AppState.apiKey();
            r.model = AppState.apiModel();
            r.wire = AppState.apiWire();
            r.keyless = AppState.apiKeyless();
        }
        r.system = systemPrompt();
        r.user = prompt;
        r.temperature = 0.85;
        r.maxTokens = 800;
        r.timeoutMs = 90000;
        /*
         * 平台自带的请求头（xdpool registry 里 headers 那栏）。
         * 存的时候没带过来 —— 只有免密钥那家需要 x-opencode-client，
         * 而免密钥那条路 ApiClient 自己会补全，所以这里不用再拼。
         */

        /*
         * 端砚走自己的通道。
         *
         * 它的网页版不是标准 OpenAI：先 POST /puyu/chats 建会话，
         * 再 POST /puyu/chats/{id}/records/generate 拿 SSE。
         * 用通用那条只会 404。
         */
        final ApiClient.Res res;
        if ("shenduan".equals(lch == null ? "" : lch.id)) {
            ShenduanApi.Result sr = ShenduanApi.chat(r.loginCred, r.model, r.system, r.user);
            ApiClient.Res wrap = new ApiClient.Res();
            wrap.ok = sr.ok;
            wrap.text = sr.text;
            wrap.error = sr.error;
            res = wrap;
        } else {
            res = ApiClient.chat(r);
        }
        if (!res.ok) {
            LogStore.add("AI: 外部模型没回（" + res.error + "）");
            return;
        }
        String answer = clean(res.text);
        if (answer.isEmpty()) return;

        remember(cid, text, answer);
        send(cid, e, answer);
        LogStore.add("AI: " + clip(text, 20) + " → " + clip(answer, 40)
                + (AppState.blueReply() || AppState.blueSelf() ? " [蓝字]" : ""));
    }

    /** 发回抖音 */
    private void send(String cid, Inbox.Entry e, String answer) {
        ImClient c = KeepAliveService.client();
        if (c == null) c = AppState.client;
        if (c == null) {
            LogStore.add("AI: 没有可用的 ImClient，发不出去");
            return;
        }
        try {
            String tk = c.cachedTicket(cid);
            if (tk == null || tk.isEmpty()) {
                ImClient.TicketResult tr = c.getTicket(cid, e.convType, e.shortId);
                if (tr != null && tr.ok) tk = tr.ticket;
            }
            /*
             * msg_type=7 的 content 必须是卡片 JSON，不能是裸字符串。
             *
             * 裸文本服务端直接回 checkCode=2 拒收：日志里明明有
             * 「AI: 问 → 答」，TX 却是 FAIL，聊天页一条都看不到。
             * LocalApi.send() 一直走 Cards.text()，这里对齐。
             */
            /*
             * 超长先截断。
             *
             * 抖音私信单条有长度上限，超了要么被静默截断要么整条拒收；
             * 800 token 的模型输出换算成中文可能上千字，先保住发得出去。
             */
            /*
             * 按 [fd] 切成多条逐条发。
             *
             * 分段开关关着时，就算模型不听话写了 [fd] 也并回一条 —— 双保险，
             * 免得用户关了分段还看到一堆碎片消息刷屏。
             */
            List<String> parts = new ArrayList<String>();
            if (AppState.fdSplit() && answer.contains("[fd]")) {
                String[] seg = answer.split("\\[fd\\]");
                for (String s : seg) {
                    String t = s.trim();
                    if (!t.isEmpty()) parts.add(t);
                }
            }
            if (parts.isEmpty()) parts.add(answer.replace("[fd]", "").trim());
            /*
             * 蓝字开关在这里必须生效（设置页的「蓝字回复」和聊天页的「蓝字」
             * 任一开着都算 —— 用户 m00094 说的「开了蓝字不是蓝字」）。
             * con_id 用当前会话 id，不能空（空了服务端 checkCode=2 拒收）。
             */
            boolean blue = AppState.blueReply() || AppState.blueSelf();
            for (String part : parts) {
                if (part.isEmpty()) continue;
                String one = part.length() > 600 ? part.substring(0, 600) : part;
                String card = blue ? Cards.atCard(one, "", cid) : Cards.text(one);
                ImClient.SendResult sr = c.sendMessage(cid, e.convType, e.shortId, card, 7, tk);
                if (sr != null && !sr.ok && sr.checkCode == 2) {
                    ImClient.TicketResult tr2 = c.getTicket(cid, e.convType, e.shortId);
                    if (tr2 != null && tr2.ok) {
                        sr = c.sendMessage(cid, e.convType, e.shortId, card, 7, tr2.ticket);
                    }
                }
                if (sr != null && sr.ok) {
                    Stats.onSent();
                    AppState.markBotChat(cid);
                    LogStore.add("TX: OK[msg_type=7,serverMsgId=" + sr.serverMsgId + "]:" + clip(one, 400));
                } else {
                    LogStore.add("TX: FAIL[" + (sr == null ? "null" : ("checkCode=" + sr.checkCode
                            + " " + sr.checkMessage
                            + " http=" + sr.httpStatus
                            + " len=" + one.length())) + "]");
                }
                // 多条之间隔一下，别让抖音判刷屏
                if (parts.size() > 1) {
                    try { Thread.sleep(400L); } catch (Throwable ignored) { }
                }
            }
        } catch (Throwable ex) {
            LogStore.add("AI: 回消息异常 " + ex);
        }
    }

    // ================================================================ 提示词

    /**
     * 系统提示词 = 用户填的人设 + 输出规矩。
     *
     * 人设是用户在设置里写的（AppState.promptAll），可能为空；
     * 输出规矩是代聊必须知道的几条：别自我介绍、别用 markdown、短。
     */
    private String systemPrompt() {
        StringBuilder sb = new StringBuilder();
        String persona = AppState.promptAll();
        if (persona != null && !persona.trim().isEmpty()) {
            sb.append(persona.trim()).append("\n\n");
        } else {
            /*
             * 没填人设时的兜底。
             *
             * 原来只写「你在用抖音私信跟人聊天」，模型会以为在给自己
             * 提建议（用户 m06981 看到的「这条可以根据熟悉程度选择口吻」）。
             * 明确一句「你就是我，直接说话」，至少不会跑成顾问腔。
             */
            sb.append("你就是我本人，正在用抖音私信跟朋友聊天。\n")
              .append("你发的每一条都会直接发给对方，不是在给我提建议，\n")
              .append("不要写「你可以这样回」「建议」这类话，直接说你要说的那句话。\n\n");
        }
        sb.append("说话规矩：\n")
                .append("· 像真人发私信，短句，一般不超过两三行\n")
                .append("· 不用 markdown、不用列表、不写标题、不加粗\n")
                .append("· 不自我介绍、不说自己是 AI、不提模型名字\n")
                .append("· 不用「作为AI」「希望这能帮到你」这类腔调\n")
                .append("· 直接回内容，不要复述对方的话\n")
                .append("· 不要每次都反问，也别过度热情\n");
        /*
         * [fd] 分段规则必须跟着开关走，否则两种退化：
         *   开分段却不告诉模型 → 它不会写 [fd]，倒是不会乱发；
         *   关分段却不告诉模型 → 它照旧写 [fd]，App 这边又不认，用户看着像乱码。
         */
        if (AppState.fdSplit()) {
            sb.append("· 想分成几条发时，每条前面加 [fd]，写成 [fd]第一句 换行 [fd]第二句；"
                    + "不需要分段就别加，一条说完\n");
        } else {
            sb.append("· 不要使用 [fd]，也不要把回复拆成几条。一次只回一条，把想说的都写在这一条里，"
                    + "尽量简短\n");
        }
        return sb.toString();
    }

    /** 本次要说的话 + 最近几轮上下文 */
    private String buildPrompt(Inbox.Entry e, String text, boolean cai) {
        String cid = e.convId == null ? "" : e.convId;
        StringBuilder sb = new StringBuilder();
        List<String[]> h = history.get(cid);
        if (h != null && !h.isEmpty()) {
            sb.append("最近的聊天记录：\n");
            // 条数跟随「响应范围」里的上下文条数设置（外部 API 模式可调）
            int turns = Math.max(1, AppState.contextSize());
            int from = Math.max(0, h.size() - turns);
            for (int i = from; i < h.size(); i++) {
                String[] pair = h.get(i);
                /*
                 * 历史是从抖音拉的，可能只有对方那半句（我还没回），
                 * 也可能只有我这半句（对方那句没同步到）。空的那半直接不打，
                 * 否则会变成「我：」后面什么都没有，模型会以为我在发呆。
                 */
                if (pair[0] != null && !pair[0].isEmpty()) {
                    sb.append("对方：").append(pair[0]).append('\n');
                }
                if (pair[1] != null && !pair[1].isEmpty()) {
                    sb.append("我：").append(pair[1]).append('\n');
                }
            }
            sb.append('\n');
        }
        String who = e.senderName == null || e.senderName.isEmpty()
                ? String.valueOf(e.sender) : e.senderName;
        if (cai) {
            // 对齐插件语义：主人在直接问，身份可信，要按「我」来接这句，
            // 不要解释 /cai 前缀（已经在 handle 里剥掉了）。
            sb.append("[身份] 这次说话的是我的主人本人。\n");
            sb.append("主人直接问：\n");
        } else if (e.convType == 2) {
            sb.append("群里 ").append(who).append(" 说：\n");
        } else {
            sb.append("对方说：\n");
        }
        sb.append(text).append("\n\n就这一句，用我的口吻回一条。");
        /*
         * 用户刚切过分段回复开关 —— 把这次切换作为一句系统指令塞进这一次对话，
         * take 之后就清掉，不会在后续每条消息里重复。
         */
        String notice = AppState.takeFdSwitchNotice();
        if ("off".equals(notice)) {
            sb.append("\n\n[系统] 用户关闭了分段回复按钮，以后你不要使用 [fd]，"
                    + "并且说话的内容尽量减少。");
        } else if ("on".equals(notice)) {
            sb.append("\n\n[系统] 用户打开了分段回复按钮，以后可以按规则使用 [fd] 分段发，"
                    + "不需要分段时仍是一条说完。");
        }
        return sb.toString();
    }

    /**
     * 第一次跟这个会话打交道时，把抖音上的真实历史拉回来当上下文。
     *
     * 原来 history 只在 App 进程里累积自己回过的对话：
     * 冷启动之后 history 是空的，模型完全不知道前面聊过什么，
     * 开口就是「你好呀」——用户看到的就是「他没获得历史消息」。
     *
     * 这里拉最近一页（20 条）灌进去。失败不抛：拉不到就按空历史继续，
     * 聊几句之后本地 history 该有的还是会有。
     */
    private void warmHistory(String cid, Inbox.Entry e) {
        synchronized (history) {
            List<String[]> h = history.get(cid);
            if (h != null && !h.isEmpty()) return;   // 已经聊过，不用再拉
        }
        ImClient c = KeepAliveService.client();
        if (c == null) c = AppState.client;
        if (c == null) return;
        try {
            // 拉取条数跟随上下文设置，多留一点余量给去重/过滤
            int fetchN = Math.max(20, AppState.contextSize() * 2);
            List<ImClient.Msg> list = c.fetchMessages(cid, e.convType, e.shortId, fetchN);
            if (list == null || list.isEmpty()) return;
            long me = Self.uid();
            synchronized (history) {
                List<String[]> h = new ArrayList<String[]>();
                for (ImClient.Msg m : list) {
                    if (m == null) continue;
                    if (m.messageType == 1) continue;           // 系统消息
                    String body = AutoReply.text(m.content);
                    if (body == null) continue;
                    body = body.trim();
                    if (body.isEmpty() || body.startsWith("（")) continue;
                    boolean mine = me != 0 && m.sender == me;
                    // 两条合成一对：对方一句 + 我一句；配不上就先记成空着的那半
                    if (!mine) {
                        h.add(new String[]{body, ""});
                    } else if (!h.isEmpty() && h.get(h.size() - 1)[1].isEmpty()) {
                        h.get(h.size() - 1)[1] = body;
                    } else {
                        h.add(new String[]{"", body});
                    }
                }
                int cap = Math.max(MAX_LINES, AppState.contextSize() * 2);
                while (h.size() > cap) h.remove(0);
                history.put(cid, h);
                LogStore.add("AI: 已载入历史 " + h.size() + " 轮（" + clip(cid, 8) + "）");
            }
        } catch (Throwable ex) {
            LogStore.add("AI: 拉历史失败 " + ex);
        }
    }

    private void remember(String cid, String q, String a) {
        synchronized (history) {
            List<String[]> h = history.get(cid);
            if (h == null) {
                h = new ArrayList<String[]>();
                history.put(cid, h);
            }
            h.add(new String[]{q, a});
            int cap = Math.max(MAX_LINES, AppState.contextSize() * 2);
            while (h.size() > cap) h.remove(0);
        }
    }

    /** 清掉某个会话的记忆（用户发 /new 时用） */
    public void forget(String cid) {
        synchronized (history) {
            if (cid == null) history.clear();
            else history.remove(cid);
        }
    }

    /** 聊天地址去掉最后一段，得到 base（ApiClient 会自己拼 /chat/completions 之类） */
    private static String baseOf(String chatUrl) {
        // 直接复用 ApiClient.baseOf —— 那份实现按「整段后缀」剥（/v2/chat/completions
        // → /v2），这里旧版只剥最后一段 completions，留下 /v2/chat，chat() 再拼
        // /chat/completions 就成了 /v2/chat/chat/completions → 404 Route Not Found。
        // 两套 baseOf 已经分叉过一次，别再各写各的。
        return ApiClient.baseOf(chatUrl);
    }

    // ================================================================ 小件

    /**
     * 把模型回的东西收拾成一条能发出去的消息。
     *
     * 外部模型（尤其免费那几家）很爱加导语和 markdown 记号：
     *   「好的，我来回复：」\n\n"当然可以呀～"
     * 这些原样发出去非常假。这里只做低风险的清理，不改写内容。
     */
    static String clean(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        // 去掉包在最外层的引号（模型爱把「要说的话」加引号）
        if (s.length() > 1) {
            char a = s.charAt(0), b = s.charAt(s.length() - 1);
            if ((a == '"' && b == '"') || (a == '“' && b == '”') || (a == '「' && b == '」')) {
                s = s.substring(1, s.length() - 1).trim();
            }
        }
        // 去掉 markdown 的粗体/斜体/代码记号
        s = s.replace("**", "").replace("__", "").replace("`", "");
        // 去掉开头的「回复：」「我回：」这类导语
        String[] heads = {"回复：", "回复:", "我来回复：", "我回：", "回答：", "回答:",
                "好的，我来回复：", "以下是回复：", "回应："};
        for (String h : heads) {
            if (s.startsWith(h)) {
                s = s.substring(h.length()).trim();
                break;
            }
        }
        // 去掉包在最外层的中文书名号残留
        if (s.startsWith("「") && s.endsWith("」") && s.length() > 2) {
            s = s.substring(1, s.length() - 1).trim();
        }
        /*
         * [fd] 是分段标记，不能在这里删掉 —— send() 要靠它把一条回复切成多条发。
         * 只把形如 [fd] 后面紧跟的空白收一下，保留标记本身。
         */
        s = s.replace("[fd ]", "[fd]").trim();
        /*
         * 去掉每行开头的 markdown 引用符。
         *
         * 用户 m06981 收到的就是「> 行了，别贫…」—— 模型把句子写成引用块，
         * 抖音不渲染 markdown，那个 > 会原样露出来。
         */
        StringBuilder q = new StringBuilder(s.length());
        for (String ln : s.split("\n", -1)) {
            String t = ln;
            while (t.startsWith(">")) t = t.substring(1);
            if (t.startsWith(" ")) t = t.substring(1);
            if (q.length() > 0) q.append('\n');
            q.append(t);
        }
        s = q.toString().trim();
        // 多行塌成一行：私信气泡里换行不好看，模型也没必要分段
        s = s.replace("\n", " ").replaceAll("\\s{2,}", " ").trim();
        return s;
    }

    private static String clip(String s, int n) {
        if (s == null) return "";
        String t = s.replace('\n', ' ');
        return t.length() <= n ? t : t.substring(0, n) + "…";
    }
}
