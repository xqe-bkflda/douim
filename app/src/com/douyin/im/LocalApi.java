package com.douyin.im;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 本地 HTTP 接口，给 dsh-go 插件（跑在 proot 里的 Node）用。
 *
 * 只绑 127.0.0.1，外面连不到。所有请求都要带 X-DouIM-Key，
 * 免得手机上别的 App 扫端口顺手替你发消息。
 */
public final class LocalApi {

    /** 默认端口；实际用 AppState.apiPort()，用户可在设置里改 */
    public static final int DEFAULT_PORT = 8791;

    /**
     * 密钥不再是硬编码常量 —— 每个 App 实例自己随机生成一份，存在 sp 里。
     *
     * 插件第一次来的时候敲 /handshake（这条路由不校验 key），App 把密钥发过去，
     * 之后插件所有请求都带着它。这样即使两个 App 装在不同手机上，
     * 也不会因为写死同一个 "douim-local-1" 而互相串。
     */
    private static String key() {
        return AppState.localKey();
    }

    /** 我自己发出的 /new 类指令被登记进收件箱的次数（诊断用） */
    public static int selfCmdCount = 0;

    private static ServerSocket server;
    private static volatile boolean running;
    private static Thread worker;

    private LocalApi() { }

    /** 真的在监听了吗（bind 成功后置 true） */
    private static volatile boolean listening = false;

    /**
     * 真正 bind 成功的那个端口。
     *
     * 以前 currentPort() 直接返回 AppState.apiPort()，那是「用户想要」的端口，
     * 不是「已经听着」的端口；而 listening 从头到尾没被置成 true，
     * 于是 currentPort() 永远返回 0 —— 日志里全是 PORT(0)，
     * 改端口时给插件推的提示也全是错的。
     */
    private static volatile int boundPort = 0;

    /** 插件最后一次来要数据的时间。用来判断「dsh 那边到底有没有连上来」。 */
    private static volatile long lastPluginAt = 0L;

    /** 插件版本（插件来 /inbox 时会带过来），没有就是空 */
    private static volatile String pluginVer = "";

    /** 当前实际监听着的端口；还没起来就返回 0 */
    public static int currentPort() {
        int p = boundPort;
        if (listening && p > 0) return p;
        return 0;
    }

    /** 本地接口这一侧到底起没起来（端口有没有在听） */
    public static boolean isListening() {
        return listening && boundPort > 0;
    }

    /**
     * 插件还活着吗：45 秒内敲过任何一条路由就算活着。
     *
     * 以前只有 /inbox 会更新 lastPluginAt，可 /inbox 是 25 秒长轮询，
     * 一轮经常要等满 25 秒才回来 —— 插件明明活得好好的，
     * App 这边窗口一过就判「没连上」，首页那条红条死活落不下去。
     */
    public static boolean pluginAlive() {
        long at = lastPluginAt;
        return at > 0 && System.currentTimeMillis() - at < 45000L;
    }

    public static String pluginVersion() {
        return pluginVer == null ? "" : pluginVer;
    }

    /** 插件已经多久没来了（毫秒）；从没来过返回 -1 */
    public static long pluginIdleMs() {
        long at = lastPluginAt;
        return at == 0 ? -1L : System.currentTimeMillis() - at;
    }

    /**
     * 用户改完端口后，用「刚刚还能用」的旧端口给插件推一把新端口。
     *
     * 插件本来是发现式的（discoverPort 挨个探 8791/8792/…），但它 30 秒才探一次；
     * 这里主动告诉它，用户重启抖IM 之后不用等它自己发现。
     * 打不通就算了 —— 反正还会自动发现。
     */
    public static void setPortHint(final int newPort) {
        final int port = currentPort();
        if (port <= 0 || port == newPort) return;
        new Thread(new Runnable() {
            public void run() {
                try {
                    java.net.HttpURLConnection c = (java.net.HttpURLConnection)
                            new java.net.URL("http://127.0.0.1:" + port + "/port_hint?p=" + newPort).openConnection();
                    c.setRequestProperty("X-DouIM-Key", key());
                    c.setConnectTimeout(1200);
                    c.setReadTimeout(1200);
                    c.getResponseCode();
                    c.disconnect();
                } catch (Throwable ignored) { }
            }
        }, "douim-porthint").start();
    }

    public static synchronized void start() {
        if (running) return;
        running = true;
        worker = new Thread(new Runnable() {
            public void run() { loop(); }
        }, "douim-api");
        worker.setDaemon(true);
        worker.start();
        LogStore.add("🌐 本地接口已开：http://127.0.0.1:" + AppState.apiPort());
    }

    public static synchronized void stop() {
        running = false;
        listening = false;
        boundPort = 0;
        try { if (server != null) server.close(); } catch (Exception ignored) { }
        server = null;
    }

    public static boolean isRunning() {
        return running;
    }

    // ------------------------------------------------------------ 服务循环

    private static void loop() {
        try {
            /*
             * 端口被占用就往上试。
             *
             * 以前直接 bind 8791，一旦别的软件/插件先占了，这里就 running=false、
             * 整条本地接口永久死掉（插件那边一直连不上，表现是「AI 完全不回」）。
             * 现在从配置的端口开始往上找 20 个，找到能用的就用它，
             * 并把实际端口写回配置 —— 插件是发现式的（discoverPort 会挨个探），
             * 所以自动升端口对它是透明的。
             */
            int want = AppState.apiPort();
            int bound = 0;
            for (int k = 0; k < 20; k++) {
                int tryPort = want + k;
                if (tryPort > 65535) break;
                try {
                    server = new ServerSocket(tryPort, 50, InetAddress.getByName("127.0.0.1"));
                    bound = tryPort;
                    break;
                } catch (java.io.IOException busy) {
                    if (k == 0) {
                        LogStore.add("⚠️ 端口 " + tryPort + " 被别的程序占着，往上找…");
                    }
                }
            }
            if (bound == 0) {
                throw new java.io.IOException("8791 往上 20 个端口全被占了");
            }
            /*
             * bind 成功这一刻才算「在听」。
             * 以前漏了这两行：listening 永远是 false → currentPort() 永远 0，
             * 于是 /dsh_ready 之外的判活、改端口提示、日志里的 PORT(xxx) 全是错的。
             */
            boundPort = bound;
            listening = true;
            if (bound != want) {
                AppState.setApiPort(bound);
                LogStore.add("🌐 本地接口改用端口 " + bound + "（原 " + want + " 被占用）");
            } else {
                LogStore.add("🌐 本地接口就绪：127.0.0.1:" + bound);
            }
        } catch (Exception e) {
            LogStore.add("⚠️ 本地接口启动失败：" + e);
            running = false;
            return;
        }
        while (running) {
            try {
                final Socket s = server.accept();
                Thread t = new Thread(new Runnable() {
                    public void run() { handle(s); }
                }, "douim-api-conn");
                t.setDaemon(true);
                t.start();
            } catch (Exception e) {
                if (!running) return;
            }
        }
    }

    private static void handle(Socket s) {
        try {
            // 插件侧是 25 秒长轮询，socket 读超时必须比它长，否则每轮都被切断
            s.setSoTimeout(40000);
            InputStream in = s.getInputStream();
            OutputStream out = s.getOutputStream();

            String head = readHead(in);
            if (head == null) { s.close(); return; }

            String[] lines = head.split("\r\n");
            String[] first = lines[0].split(" ");
            String method = first.length > 0 ? first[0] : "GET";
            String target = first.length > 1 ? first[1] : "/";

            String path = target;
            String query = "";
            int q = target.indexOf('?');
            if (q >= 0) {
                path = target.substring(0, q);
                query = target.substring(q + 1);
            }

            Map<String, String> headers = new HashMap<String, String>();
            for (int i = 1; i < lines.length; i++) {
                int c = lines[i].indexOf(':');
                if (c > 0) headers.put(lines[i].substring(0, c).trim().toLowerCase(),
                        lines[i].substring(c + 1).trim());
            }

            Map<String, String> qs = parseQuery(query);

            /*
             * 握手路由：不校验 key，把密钥交出去。
             *
             * 为什么敢这么干 —— 这个 socket 只 bind 在 127.0.0.1，
             * 能连上的必然是同一台机器上的进程（手机上就是 proot 里那份 dsh）。
             * 外网/别的机器根本路由不到环回地址。
             *
             * 插件拉起来时第一件事就是敲这里拿密钥；用户手动在设置里「换密钥」后，
             * 插件下一轮握手会拿到新的，旧的自动作废。
             */
            String jsonHandshake = null;
            if ("/handshake".equals(path)) {
                String pa = qs.get("pa");
                jsonHandshake = "{\"ok\":true,\"key\":\"" + esc(key())
                        + "\",\"port\":" + currentPort()
                        + ",\"name\":\"douim\",\"version\":\"" + BuildConfig.VERSION + "\""
                        + (pa != null && !pa.isEmpty() ? ",\"pa\":\"" + esc(pa) + "\"" : "")
                        + "}";
            }

            String key = headers.get("x-douim-key");
            if (jsonHandshake == null && (key == null || !key().equals(key))) {
                write(out, 401, "{\"ok\":false,\"error\":\"bad key\"}");
                s.close();
                return;
            }

            /*
             * 只要带着正确 key 敲进来，就说明插件活着 —— 不管是 /inbox、/config、
             * /history 还是 /ping。以前只在 /inbox 里记这一笔，而 /inbox 是 25 秒
             * 长轮询，插件一轮有一大半时间都在等返回，45 秒判活窗口经常被跨过去，
             * 于是 App 首页一直挂着「没连上 dsh」。
             */
            lastPluginAt = System.currentTimeMillis();
            {
                String pv0 = parseQuery(query).get("ver");
                if (pv0 != null && !pv0.isEmpty()) pluginVer = pv0;
            }

            int len = 0;
            try {
                String cl = headers.get("content-length");
                if (cl != null) len = Integer.parseInt(cl.trim());
            } catch (Exception ignored) { }
            String body = "";
            if (len > 0 && len < 1048576) {
                byte[] buf = new byte[len];
                int got = 0;
                while (got < len) {
                    int r = in.read(buf, got, len - got);
                    if (r <= 0) break;
                    got += r;
                }
                body = new String(buf, 0, got, "UTF-8");
            }

            String json;
            if (jsonHandshake != null) {
                // 握手：把密钥交出去（上面刚算好）
                LogStore.add("🔑 插件来握手了，密钥已交给它");
                json = jsonHandshake;
            } else if ("/dsh_ready".equals(path)) {
                // 探活：45 秒内插件敲过任何一条路由就算活着
                long ago = pluginIdleMs();
                boolean ok = pluginAlive();
                json = "{\"ok\":" + ok + ",\"ver\":\"" + esc(pluginVer)
                        + "\",\"ago\":" + ago + ",\"port\":" + currentPort()
                        + ",\"useDsh\":" + AppState.useDsh() + "}";
            } else if ("/port_hint".equals(path)) {
                // 抖IM 改端口时主动告诉插件一声，省得它等下一轮 discoverPort
                int np = num(qs.get("p"), 0);
                json = "{\"ok\":" + (np > 0) + ",\"hint\":" + np + ",\"port\":" + AppState.apiPort() + "}";
            } else if ("/ping".equals(path)) {
                json = "{\"ok\":true,\"name\":\"douim\",\"version\":\"" + BuildConfig.VERSION + "\"}";
            } else if ("/status".equals(path)) {
                json = status();
            } else if ("/convs".equals(path)) {
                json = convs(num(qs.get("n"), 50));
            } else if ("/msgs".equals(path)) {
                json = msgs(qs.get("conv"), num(qs.get("n"), 20));
            } else if ("/history".equals(path)) {
                json = history(qs.get("conv"), num(qs.get("n"), 60));
            } else if ("/find".equals(path)) {
                json = find(qs.get("q"));
            } else if ("/net".equals(path)) {
                // 流量明细：按接口排行，用来定位「到底哪个请求在烧流量」
                json = "{\"ok\":true,\"summary\":\"" + esc(ImClient.netSummary())
                        + "\",\"detail\":\"" + esc(ImClient.netDetail()) + "\"}";
            } else if ("/dshlog".equals(path)) {
                // 插件把自己的动作也打进「输出」页，用户一眼能看到 dsh 在干什么。
                // 例：/dshlog?text=已就绪，链接完成&ver=0.5.0
                String t = qs.get("text");
                if (t == null) t = "";
                t = t.trim();
                if (!t.isEmpty()) {
                    String ver = qs.get("ver");
                    if (ver == null || ver.trim().isEmpty()) LogStore.add("DSH: " + t);
                    else LogStore.add("DSH(" + ver.trim() + "): " + t);
                }
                // 每次插件来访问都留一行 DSH 的调用记录（用户第 1 条要的
                // 「DSH(PV 0.9.2): post 127.0.0.1:8791/xxxx」）
                if ("/inbox".equals(path) || "/send".equals(path) || "/config".equals(path)
                        || "/history".equals(path) || "/status".equals(path) || "/heat".equals(path)) {
                    LogStore.add("DSH(" + pluginVer + "): post 127.0.0.1:" + currentPort() + path);
                }
                json = "{\"ok\":true}";
            } else if ("/log".equals(path)) {
                json = log(num(qs.get("n"), 60));
            } else if ("/inbox".equals(path)) {
                // 插件每次来要消息都记一笔：/dsh_ready 就靠这个判活
                lastPluginAt = System.currentTimeMillis();
                String pv = qs.get("ver");
                if (pv != null && !pv.isEmpty()) pluginVer = pv;
                long sinceSeq = num(qs.get("since"), 0);
                // 长轮询：带 wait=1 时阻塞到这里有新消息（最多 waitMs，默认 25 秒）才返回。
                // 插件用它就能「消息一到立刻取走」，不用每 2 秒干等。
                if ("1".equals(qs.get("wait"))) {
                    long wm = num(qs.get("waitMs"), 25000);
                    if (Inbox.since(sinceSeq).isEmpty()) Inbox.waitForNew(sinceSeq, wm);
                }
                // inbox() 收 int（seq 是自增小整数，不会溢出）
                json = inbox((int) sinceSeq);
            } else if ("/take".equals(path)) {
                /*
                 * 老协议：插件取过消息后回来确认。
                 *
                 * 现在 /inbox 取的时候就已经标记了，这一步是幂等的空操作 ——
                 * 留着是因为旧版插件还会调它，删掉会让旧插件拿到 404。
                 *
                 * 但外部 API 模式下（代聊是 ApiBrain）这一刀必须收住：插件
                 * 拿到消息后只跳过、不回，却把 /take 的锁落死，ApiBrain 就
                 * 再也取不到这条。所以这条路径下 /take 是纯空操作，
                 * 取走权只归 ApiBrain。
                 */
                long up = 0;
                try { up = Long.parseLong(String.valueOf(qs.get("seq")).trim()); } catch (Exception ignored) { }
                if (AppState.useDsh()) Inbox.markTaken(up);
                json = "{\"ok\":true,\"last\":" + Inbox.lastSeq() + "}";
            } else if ("/release".equals(path)) {
                /*
                 * 插件整批处理失败时把消息退回来，别让它们就这么丢了。
                 *
                 * 配合 /inbox 的原子取出用：取了就标记，正常处理完不用管；
                 * 只有「一条都没处理成」这种情况才需要退回。
                 */
                long from = 0;
                try { from = Long.parseLong(String.valueOf(qs.get("seq")).trim()); } catch (Exception ignored) { }
                Inbox.releaseFrom(from);
                json = "{\"ok\":true,\"last\":" + Inbox.lastSeq() + "}";
            } else if ("/black_add".equals(path)) {
                String cid = qs.get("conv");
                String after = AppState.blackAdd(cid);
                json = "{\"ok\":true,\"blacklist\":\"" + esc(after) + "\"}";
            } else if ("/black_rm".equals(path)) {
                String cid = qs.get("conv");
                String after = AppState.blackRemove(cid);
                json = "{\"ok\":true,\"blacklist\":\"" + esc(after) + "\"}";
            } else if ("/conv".equals(path)) {
                /*
                 * 单个会话的完整字段（排查/插件用）。
                 * 用 /conv?id=<conversation_id> 或 /conv?i=<会话列表下标>。
                 */
                json = convDetail(qs);
            } else if ("/core".equals(path)) {
                // cmd 901 的原始响应（hex + 逐层字段），用来确认服务端到底下发了什么
                ImClient.Conv cv = null;
                String cid = qs.get("id");
                if (cid != null && !cid.isEmpty()) cv = AppState.findConv(cid);
                if (cv == null) {
                    try {
                        int i = Integer.parseInt(qs.get("i") == null ? "0" : qs.get("i"));
                        if (i >= 0 && i < AppState.convs.size()) cv = AppState.convs.get(i);
                    } catch (Throwable ignored) { }
                }
                if (cv == null) {
                    json = "{\"ok\":false,\"error\":\"没有这个会话\"}";
                } else {
                    String raw = client().rawCoreInfo(cv);
                    if (qs.get("log") != null) LogStore.add("sniff: core raw\n" + raw);
                    json = "{\"ok\":true,\"id\":\"" + esc(cv.conversationId) + "\",\"raw\":\"" + esc(raw) + "\"}";
                }
            } else if ("/heat".equals(path)) {
                /*
                 * 群聊节律（用户 m08057）。
                 *
                 *   GET  /heat
                 *        → {ok, pending, profile, rate, hours[24], multWorkday[24],
                 *           multWeekend[24], files[], note, noteAt}
                 *        pending 非空（"workday"/"weekend"）时，插件应该把 hours
                 *        丢给模型，要 24 个倍率回来，再 POST 写回。
                 *
                 *   POST /heat {"pending":"workday","mult":[0.8,1.2,...]}
                 *        → 写回某一档的 24 个倍率
                 *   POST /heat {"note":"..."}   → AI 的一句话结论（给人看的）
                 *   POST /heat {"reset":1}      → 清空所有记录文件和倍率
                 */
                if ("POST".equals(method)) {
                    String note = field(body, "note");
                    if (note != null) {
                        Heat.setNote(note);
                        LogStore.add("🔥 AI 节律结论已更新：" + (note.length() > 120 ? note.substring(0, 120) + "…" : note));
                    }
                    String which = field(body, "pending");
                    if (which != null && !which.isEmpty()) {
                        float[] vals = parseMult(field(body, "mult"));
                        if (vals != null) {
                            boolean wd = !"weekend".equals(which);
                            Heat.setMultipliers(wd, vals);
                            LogStore.add("🔥 AI 倍率已写入（" + (wd ? "工作日" : "周末") + "）："
                                    + multText(vals));
                        }
                    }
                    if (field(body, "reset") != null) {
                        Heat.reset();
                        LogStore.add("🔥 节律统计已清零");
                    }
                    json = "{\"ok\":true}";
                } else {
                    json = Heat.json();
                }
            } else if ("/config".equals(path)) {
                json = "POST".equals(method) ? configSet(body) : configGet();
            } else if ("/send".equals(path)) {
                json = "POST".equals(method) ? send(body) : "{\"ok\":false,\"error\":\"use POST\"}";
            } else if ("/members".equals(path)) {
                /*
                 * 群成员列表 —— astrbot 的 MessageMember / Group.members 要用。
                 *
                 * 插件里 @新人（Comp.At(qq=...)）需要**数字 uid**，
                 * 原来 /convs 只给 members 数量、/core 只给 sec_uid，
                 * 拼不出 @。这里把 uid / sec_uid / 昵称 / 角色 / 是否群主一起给。
                 */
                json = members(qs.get("conv"), num(qs.get("limit"), 200));
            } else if ("/sendmedia".equals(path)) {
                /*
                 * 发原生媒体（图片 / 文件 / 视频）。
                 *
                 * 单独一个路由而不是塞进 /send：媒体要先走 TOS 上传（可能几秒），
                 * 拆开之后插件能单独给这一步设超时，失败了也不影响发文字。
                 *
                 * body 是 JSON：
                 *   { "conv": "...", "kind": "image|file|video",
                 *     "name": "a.png", "data": "<base64>",
                 *     "poster": "<base64，视频封面，可选>" }
                 */
                json = "POST".equals(method) ? sendMedia(body)
                        : "{\"ok\":false,\"error\":\"use POST\"}";
            } else {
                json = "{\"ok\":false,\"error\":\"no such path\"}";
            }
            write(out, 200, json);
            s.close();
        } catch (Exception e) {
            try { s.close(); } catch (Exception ignored) { }
        }
    }

    private static String readHead(InputStream in) throws Exception {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        int w0 = -1, w1 = -1, w2 = -1;
        while (true) {
            int b = in.read();
            if (b < 0) break;
            bo.write(b);
            if (w0 == 13 && w1 == 10 && w2 == 13 && b == 10) break;
            w0 = w1; w1 = w2; w2 = b;
            if (bo.size() > 65536) break;
        }
        return bo.size() == 0 ? null : new String(bo.toByteArray(), "UTF-8");
    }

    private static void write(OutputStream out, int code, String json) throws Exception {
        byte[] b = json.getBytes("UTF-8");
        String head = "HTTP/1.1 " + code + " OK\r\n"
                + "Content-Type: application/json; charset=utf-8\r\n"
                + "Content-Length: " + b.length + "\r\n"
                + "Connection: close\r\n\r\n";
        out.write(head.getBytes("UTF-8"));
        out.write(b);
        out.flush();
    }

    private static Map<String, String> parseQuery(String q) {
        Map<String, String> m = new HashMap<String, String>();
        if (q == null || q.isEmpty()) return m;
        for (String kv : q.split("&")) {
            int i = kv.indexOf('=');
            try {
                if (i < 0) m.put(URLDecoder.decode(kv, "UTF-8"), "");
                else m.put(URLDecoder.decode(kv.substring(0, i), "UTF-8"),
                        URLDecoder.decode(kv.substring(i + 1), "UTF-8"));
            } catch (Exception ignored) { }
        }
        return m;
    }

    private static int num(String s, int def) {
        try { return Integer.parseInt(s.trim()); } catch (Exception e) { return def; }
    }

    // ------------------------------------------------------------ 业务

    private static ImClient client() {
        /*
         * 优先用引擎那条 ImClient。
         *
         * 以前这里只看 AppState.client —— 那是页面自己 new 的一份，可能是在登录
         * 之前或换了 token 之前建的，301 拉消息就永远空返回（/history count=0），
         * 表现出来就是"AI 完全不回"。引擎那条是 KeepAliveService 按最新 token
         * 建的、并且一直在轮询，用它才和收件箱看到的是同一份数据。
         */
        ImClient eng = KeepAliveService.client();
        if (eng != null) {
            AppState.client = eng;
            return eng;
        }
        if (AppState.client != null) return AppState.client;
        AppState.reload();
        ImClient c = new ImClient(AppState.token, AppState.uid, AppState.cookie);
        c.selfName = AppState.myNick;
        AppState.client = c;
        return c;
    }

    /** GET /config —— 读提示词 */
    /** 解析 "0.8,1.2,1" 或 "[0.8,1.2,1]" 形式的 24 个倍率 */
    private static float[] parseMult(String raw) {
        if (raw == null) return null;
        String t = raw.trim();
        if (t.startsWith("[")) t = t.substring(1);
        if (t.endsWith("]")) t = t.substring(0, t.length() - 1);
        if (t.isEmpty()) return null;
        String[] p = t.split(",");
        float[] out = new float[24];
        for (int i = 0; i < 24; i++) {
            if (i >= p.length) {
                out[i] = 1f;
                continue;
            }
            try {
                out[i] = Float.parseFloat(p[i].trim());
            } catch (Throwable ignored) {
                out[i] = 1f;
            }
        }
        return out;
    }

    /** 倍率列表压成一行日志（太长就只显示前 8 个） */
    private static String multText(float[] v) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < v.length && i < 8; i++) {
            if (i > 0) sb.append(' ');
            sb.append(Math.round(v[i] * 100) / 100.0);
        }
        if (v.length > 8) sb.append(" …");
        return sb.toString();
    }

    private static String configGet() {
        StringBuilder sb = new StringBuilder();
        sb.append("{\"ok\":true");
        sb.append(",\"promptAll\":\"").append(esc(AppState.effectivePrompt())).append("\"");
        sb.append(",\"fdSplit\":").append(AppState.fdSplit());
        sb.append(",\"useDsh\":").append(AppState.useDsh());
        /*
         * appReply：这条回复由 App 自己发（外部 API 模式，见 ApiBrain）。
         *
         * 必须有这个字段，否则会出现「一条消息回两遍」——
         * 插件读到 useDsh=false 会走它自己的 askFallback，而 App 这边
         * ApiBrain 也在问同一个模型，两边各发一条。
         * 插件看到 appReply=true 就完全不回，只负责维护会话状态。
         */
        sb.append(",\"appReply\":").append(!AppState.useDsh());
        sb.append(",\"promptHead\":\"").append(esc(AppState.promptHead())).append("\"");
        sb.append(",\"promptTail\":\"").append(esc(AppState.promptTail())).append("\"");
        sb.append(",\"whitelist\":\"").append(esc(AppState.whitelistRaw())).append("\"");
        sb.append(",\"blacklist\":\"").append(esc(AppState.blacklistRaw())).append("\"");
        sb.append(",\"groupAtOnly\":").append(AppState.groupAtOnly());
        sb.append(",\"contextSize\":").append(AppState.contextSize());
        sb.append(",\"apiBase\":\"").append(esc(AppState.apiBase())).append("\"");
        sb.append(",\"apiKey\":\"").append(esc(AppState.apiKey())).append("\"");
        sb.append(",\"apiModel\":\"").append(esc(AppState.apiModel())).append("\"");
        // 诊断用：代聊线程该不该跑、为什么没跑
        sb.append(",\"loginChannel\":\"").append(esc(AppState.loginChannel())).append("\"");
        sb.append(",\"loginModel\":\"").append(esc(AppState.loginModel())).append("\"");
        sb.append(",\"activeAccount\":\"").append(esc(AppState.activeAccount())).append("\"");
        sb.append(",\"apiWire\":\"").append(esc(AppState.apiWire())).append("\"");
        sb.append(",\"apiKeyless\":").append(AppState.apiKeyless());
        /*
         * dsh 备用 API：dsh 不通时 App/插件改问这条模型。
         * 这三个字段填在「设置 → 代聊 → 后端 → 使用deepseekharness ▲」面板里。
         */
        sb.append(",\"fallbackApiBase\":\"").append(esc(AppState.fallbackApiBase())).append("\"");
        sb.append(",\"fallbackApiKey\":\"").append(esc(AppState.fallbackApiKey())).append("\"");
        sb.append(",\"fallbackApiModel\":\"").append(esc(AppState.fallbackApiModel())).append("\"");
        sb.append(",\"brainShouldRun\":").append(ApiBrain.shouldRun());
        sb.append(",\"brainRunning\":").append(ApiBrain.current().isRunning());
        sb.append(",\"defaultHead\":\"").append(esc(AppState.DEFAULT_PROMPT_HEAD)).append("\"");
        sb.append(",\"defaultTail\":\"").append(esc(AppState.DEFAULT_PROMPT_TAIL)).append("\"");
        sb.append(",\"port\":").append(AppState.apiPort());
        sb.append(",\"uid\":\"").append(esc(AppState.uid)).append("\"");
        sb.append(",\"admins\":\"").append(esc(AppState.adminRaw())).append("\"");
        // AI 回复是否发蓝字卡（用户 m05903-3，默认关）
        sb.append(",\"blueText\":").append(AppState.blueReply());
        // 省请求/智能限速（m05903-2）
        sb.append(",\"slowPoll\":").append(AppState.slowPoll());
        // 节律统计摘要，插件每天调一次模型写成一句话
        sb.append(",\"heatNote\":\"").append(esc(Heat.note())).append("\"");
        sb.append(",\"heatNoteAt\":").append(Heat.noteAt());
        // 节律：哪一档该总结了 + 当前倍率（插件据此决定要不要调模型）
        sb.append(",\"heatPending\":\"").append(esc(Heat.pending())).append("\"");
        sb.append(",\"heatProfile\":\"").append(esc(Heat.profileName())).append("\"");
        sb.append(",\"heatRate\":").append(Math.round(Heat.rateNow() * 1000) / 1000.0);
        sb.append("}");
        return sb.toString();
    }

    /** POST /config —— 写提示词 / 端口 / 管理员（只改传了的字段） */
    private static String configSet(String body) {
        String head = field(body, "promptHead");
        String tail = field(body, "promptTail");
        if (body != null && body.indexOf("\"useDsh\"") >= 0) {
            AppState.setUseDsh("true".equals(field(body, "useDsh")));
        }
        String all = field(body, "promptAll");
        if (body != null && body.indexOf("\"promptAll\"") >= 0) AppState.setPromptAll(all);
        if (body != null && body.indexOf("\"promptHead\"") >= 0) AppState.setPromptHead(head);
        if (body != null && body.indexOf("\"promptTail\"") >= 0) AppState.setPromptTail(tail);
        String port = field(body, "port");
        if (!port.isEmpty()) {
            try {
                int p = Integer.parseInt(port.trim());
                if (p >= 1024 && p <= 65535) AppState.setApiPort(p);
            } catch (Exception ignored) { }
        }
        if (body != null && body.indexOf("\"admins\"") >= 0) AppState.setAdminRaw(field(body, "admins"));
        if (body != null && body.indexOf("\"whitelist\"") >= 0) AppState.setWhitelistRaw(field(body, "whitelist"));
        if (body != null && body.indexOf("\"blacklist\"") >= 0) AppState.setBlacklistRaw(field(body, "blacklist"));
        if (body != null && body.indexOf("\"groupAtOnly\"") >= 0) AppState.setGroupAtOnly("true".equals(field(body, "groupAtOnly")));
        String cs = field(body, "contextSize");
        if (!cs.isEmpty()) {
            try { AppState.setContextSize(Integer.parseInt(cs.trim())); } catch (Exception ignored) { }
        }
        if (body != null && body.indexOf("\"apiBase\"") >= 0) AppState.setApiBase(field(body, "apiBase"));
        if (body != null && body.indexOf("\"apiKey\"") >= 0) AppState.setApiKey(field(body, "apiKey"));
        if (body != null && body.indexOf("\"apiModel\"") >= 0) AppState.setApiModel(field(body, "apiModel"));
        return configGet();
    }

    private static String status() {
        AppState.reload();
        StringBuilder sb = new StringBuilder();
        sb.append("{\"ok\":true");
        sb.append(",\"logged\":").append(AppState.logged());
        sb.append(",\"uid\":\"").append(esc(AppState.uid)).append("\"");
        sb.append(",\"nick\":\"").append(esc(AppState.myNick)).append("\"");
        sb.append(",\"douyinId\":\"").append(esc(AppState.selfDouyinId)).append("\"");
        sb.append(",\"convs\":").append(AppState.convs.size());
        sb.append(",\"version\":\"").append(esc(BuildConfig.VERSION)).append("\"");
        sb.append(",\"focus\":\"").append(esc(focusId())).append("\"");
        sb.append(",\"inbox\":").append(Inbox.size());
        // 引擎侧诊断：是不是真的在跑、监听多少会话、收件箱有没有新东西
        AutoReply eng = KeepAliveService.engine();
        sb.append(",\"engine\":").append(KeepAliveService.isRunning());
        if (eng != null) {
            sb.append(",\"convCount\":").append(eng.convCount());
            sb.append(",\"globalGot\":").append(eng.globalCount());
            sb.append(",\"sawMine\":").append(eng.mineCount());
            sb.append(",\"hits\":").append(eng.hitCount());
            sb.append(",\"ticks\":").append(eng.tickCount());
        }
        sb.append(",\"inboxLast\":").append(Inbox.lastSeq());
        sb.append(",\"selfCmd\":").append(selfCmdCount);
        sb.append(",\"port\":").append(AppState.apiPort());
        sb.append(",\"admins\":\"").append(esc(AppState.adminRaw())).append("\"");
        sb.append(",\"promptAll\":\"").append(esc(AppState.effectivePrompt())).append("\"");
        sb.append(",\"useDsh\":").append(AppState.useDsh());
        sb.append(",\"promptHead\":\"").append(esc(AppState.promptHead())).append("\"");
        sb.append(",\"promptTail\":\"").append(esc(AppState.promptTail())).append("\"");
        sb.append("}");
        return sb.toString();
    }

    private static String focusId() {
        try {
            return AppState.sp().getString("focusConvId", "");
        } catch (Exception e) {
            return "";
        }
    }

    /**
     * 单个会话的完整字段（排查用）。
     *
     * 群聊的 sec_uid / 群主 / 群创建时间 只有 cmd 901 跑过才有值，
     * 而这个接口会主动触发一次 fillCoreInfo，直接把「服务端到底给不给」
     * 暴露出来 —— 不用再靠长按弹窗猜。
     */
    private static String convDetail(Map<String, String> qs) {
        ImClient.Conv cv = null;
        String id = qs.get("id");
        if (id != null && !id.isEmpty()) {
            for (ImClient.Conv c : AppState.convs) {
                if (id.equals(c.conversationId)) { cv = c; break; }
            }
        } else {
            try {
                int i = Integer.parseInt(qs.get("i") == null ? "0" : qs.get("i"));
                if (i >= 0 && i < AppState.convs.size()) cv = AppState.convs.get(i);
            } catch (Throwable ignored) { }
        }
        if (cv == null) return "{\"ok\":false,\"error\":\"没有这个会话\"}";
        if (qs.get("refresh") != null && AppState.client != null) {
            try { AppState.client.fillCoreInfo(cv); } catch (Throwable ignored) { }
        }
        StringBuilder sb = new StringBuilder("{\"ok\":true");
        sb.append(",\"id\":\"").append(esc(cv.conversationId)).append("\"");
        sb.append(",\"short\":").append(cv.shortId);
        sb.append(",\"type\":").append(cv.type);
        sb.append(",\"name\":\"").append(esc(cv.pretty())).append("\"");
        sb.append(",\"group\":\"").append(esc(cv.groupName == null ? "" : cv.groupName)).append("\"");
        sb.append(",\"uid\":").append(cv.toUserId);
        sb.append(",\"peer_sec\":\"").append(esc(cv.secUid == null ? "" : cv.secUid)).append("\"");
        sb.append(",\"sec\":\"").append(esc(cv.secConvId == null ? "" : cv.secConvId)).append("\"");
        sb.append(",\"create\":").append(cv.createTime);
        sb.append(",\"owner\":").append(cv.ownerUid);
        sb.append(",\"owner_name\":\"").append(esc(cv.ownerName == null ? "" : cv.ownerName)).append("\"");
        sb.append(",\"avatar\":\"").append(esc(cv.avatar == null ? "" : cv.avatar)).append("\"");
        sb.append(",\"members\":").append(cv.members);
        sb.append(",\"badge\":").append(cv.badge);
        sb.append(",\"unread\":").append(cv.unread);
        sb.append(",\"last\":").append(cv.lastTime);
        sb.append(",\"dy\":\"").append(esc(cv.douyinId)).append("\"");
        sb.append("}");
        return sb.toString();
    }

    private static String convs(int n) {
        StringBuilder sb = new StringBuilder("{\"ok\":true,\"items\":[");
        List<ImClient.Conv> list = AppState.convs;
        int lim = Math.min(n, list.size());
        for (int i = 0; i < lim; i++) {
            ImClient.Conv cv = list.get(i);
            if (i > 0) sb.append(',');
            sb.append("{\"id\":\"").append(esc(cv.conversationId)).append("\"");
            sb.append(",\"short\":").append(cv.shortId);
            sb.append(",\"type\":").append(cv.type);
            sb.append(",\"name\":\"").append(esc(cv.pretty())).append("\"");
            sb.append(",\"uid\":").append(cv.toUserId);
            sb.append(",\"dy\":\"").append(esc(cv.douyinId)).append("\"");
            sb.append(",\"badge\":").append(cv.badge);
            sb.append(",\"one\":").append(cv.oneSided);
            /*
             * 排查用的几个字段（用户 m16910-1 问「连群的 secuid 都获取不了了」）。
             *
             * 之前 /convs 只吐 id/short/type/name/uid/dy/badge，看不出
             * sec_uid / 建群时间 / 群主 / 头像到底有没有值 —— 补上这些，
             * 一条 curl 就能判断是「服务端没下发」还是「我们没解析」。
             */
            sb.append(",\"sec\":\"").append(esc(cv.secConvId == null ? "" : cv.secConvId)).append("\"");
            sb.append(",\"peer_sec\":\"").append(esc(cv.secUid == null ? "" : cv.secUid)).append("\"");
            sb.append(",\"create\":").append(cv.createTime);
            sb.append(",\"owner\":").append(cv.ownerUid);
            sb.append(",\"owner_name\":\"").append(esc(cv.ownerName == null ? "" : cv.ownerName)).append("\"");
            sb.append(",\"avatar\":\"").append(esc(cv.avatar == null ? "" : cv.avatar)).append("\"");
            sb.append(",\"members\":").append(cv.members);
            sb.append("}");
        }
        sb.append("]}");
        return sb.toString();
    }

    /**
     * 被引用消息的正文缓存：key = conversationId + ":" + referenced_message_id。
     * 同一条引用在一个进程里只拉一次，避免满屏引用的群一次 /history 打几十个请求。
     */
    private static final java.util.HashMap<String, String[]> REF_CACHE = new java.util.HashMap<>();

    /**
     * 最近 N 条消息，带完整原始 JSON（给 dsh 当上下文用）。
     *
     * 和 /msgs 的区别：/msgs 只给纯文本、截 400 字；这里给 content 原文，
     * 让模型能看见卡片、表情、@、引用这些结构，也能直接把某条拿去做 /发包。
     */
    private static String history(String conv, int n) {
        if (n <= 0) n = 60;
        if (n > 200) n = 200;
        ImClient.Conv cv = AppState.findConv(conv);
        String id = cv != null ? cv.conversationId : (conv == null ? "" : conv);
        if (id.isEmpty()) return "{\"ok\":false,\"error\":\"no conv\"}";
        int type = cv != null ? cv.type : 1;
        long shortId = cv != null ? cv.shortId : 0;
        try {
            List<ImClient.Msg> list = client().fetchMessages(id, type == 0 ? 1 : type, shortId, n);
            // 按时间正序，模型读起来才是对话顺序
            java.util.Collections.sort(list, new java.util.Comparator<ImClient.Msg>() {
                public int compare(ImClient.Msg a, ImClient.Msg b) {
                    long x = a.createTime, y = b.createTime;
                    if (x <= 100000000000L) x *= 1000;
                    if (y <= 100000000000L) y *= 1000;
                    if (x != y) return x < y ? -1 : 1;
                    return a.serverMsgId < b.serverMsgId ? -1 : (a.serverMsgId == b.serverMsgId ? 0 : 1);
                }
            });
            StringBuilder sb = new StringBuilder("{\"ok\":true,\"conv\":\"").append(esc(id)).append("\"");
            // 千万别用 pretty()：它带 "(56)" 这种未读数，模型会当成群人数
            String cleanName = cv == null ? "" : PageChats.displayName(cv);
            sb.append(",\"name\":\"").append(esc(cleanName)).append("\"");
            sb.append(",\"type\":").append(type);
            sb.append(",\"group\":").append(type == 2);
            sb.append(",\"members\":").append(cv == null ? 0 : cv.members);
            // 这段里出现过的 uid -> 昵称，插件拿去替换显示，也方便模型决定 @ 谁
            sb.append(",\"names\":{");
            java.util.LinkedHashMap<String, String> nmMap = new java.util.LinkedHashMap<String, String>();
            for (ImClient.Msg m : list) {
                String u = String.valueOf(m.sender);
                if (nmMap.containsKey(u)) continue;
                String nn = AppState.nameOf(u);
                if (nn != null && !nn.isEmpty()) nmMap.put(u, nn);
            }
            boolean firstNm = true;
            for (java.util.Map.Entry<String, String> en : nmMap.entrySet()) {
                if (!firstNm) sb.append(',');
                firstNm = false;
                sb.append('"').append(en.getKey()).append("\":\"").append(esc(en.getValue())).append("\"");
            }
            sb.append("}");
            sb.append(",\"count\":").append(list.size()).append(",\"items\":[");
            // 一次 /history 最多为几条引用额外发请求（超了就给 id + 状态，正文留空）
            int refBudget = 12;
            /*
             * 被引用那条消息，十有八九就在这一页里 —— 实测 5 条引用全部
             * `in-page: true`。以前一律走 cmd 211，那个接口的响应套了三层
             * （ResponseBody→MessageInfo→MessageBody）很容易解错，结果就是
             * 模型永远看到「引用的内容拿不到」。这里先把本页建成 id→消息 的表，
             * 查引用时先查表，查不到才去动网络。
             */
            java.util.HashMap<String, ImClient.Msg> byId = new java.util.HashMap<>();
            for (ImClient.Msg mm : list) {
                if (mm == null) continue;
                byId.put(String.valueOf(mm.serverMsgId), mm);
            }
            for (int i = 0; i < list.size(); i++) {
                ImClient.Msg m = list.get(i);
                if (i > 0) sb.append(',');
                sb.append("{\"id\":").append(m.serverMsgId);
                // from 必须当字符串发：7706057684537066554 这种 19 位数
                // 走 JSON 数字会被 JS 截成 ...066000，模型就对不上是谁说的了
                sb.append(",\"from\":\"").append(m.sender).append("\"");
                // 带上昵称：模型以前只看到一串 19 位 uid，根本不知道是谁，
                // 更别说「@ 那个人」要填哪个数字。
                String nm = AppState.nameOf(String.valueOf(m.sender));
                sb.append(",\"name\":\"").append(esc(nm == null ? "" : nm)).append("\"");
                sb.append(",\"mine\":").append(com.douyin.im.Self.is(m.sender));
                sb.append(",\"type\":").append(m.messageType);
                sb.append(",\"t\":").append(m.createTime);
                sb.append(",\"text\":\"").append(esc(clip(m.content == null ? "" : AutoReply.text(m.content), 600))).append("\"");
                /*
                 * inline_pic 是一整张图的 base64（几十万字符），塞进 4000 字的
                 * json 字段必然被截成 "UklGR..." 半截 —— 模型就是被这半截骗了，
                 * 以为「图片被截断看不清」。图片已经通过下面的 img 字段单独给出去，
                 * 这里把它换成占位符，别再浪费 token 也别再误导模型。
                 */
                String jc = m.content == null ? "" : m.content;
                int ip = jc.indexOf("\"inline_pic\"");
                if (ip >= 0) {
                    int v0 = jc.indexOf(':', ip);
                    int q1 = v0 < 0 ? -1 : jc.indexOf('"', v0);
                    int q2 = q1 < 0 ? -1 : jc.indexOf('"', q1 + 1);
                    if (q1 > 0 && q2 > q1) {
                        jc = jc.substring(0, q1 + 1) + "(图片内容见 img 字段)" + jc.substring(q2);
                    }
                }
                sb.append(",\"json\":\"").append(esc(clip(jc, 4000))).append("\"");
                // 带图片的消息把图给出去：插件那边拿去做成 image block 给模型看
                String im = "";
                try { im = AutoReply.imageOf(m.content); } catch (Throwable ignored) { }
                if (im == null) im = "";
                sb.append(",\"img\":\"").append(esc(clip(im, 6000000))).append("\"");
                // 撤回的消息带上标记，插件那边直接跳过（别让模型对着一条
                // 「对方撤回了一条消息」回话）
                sb.append(",\"revoked\":").append(ImClient.isRecalled(m.content));
                /*
                 * 引用回复（README4 的判定链）。
                 *
                 * 判定是不是引用只看 MessageBody field 18 的 referenced_message_id > 0，
                 * 和客户端 `Message.smali:7944 setRefMsg` 完全一致；content JSON 里
                 * 那些 ref_message_id / comment_id 是「内容级引用」（分享的评论/视频），
                 * 跟消息级引用是两回事，别混。
                 *
                 * referenced_message_status 非 0（已撤回/已不存在/不可见/已删除）时
                 * 服务端本来就不给正文，直接给占位，一个请求都不发 ——
                 * 以前这里照样去 cmd 211 撞一次，白烧 refBudget 还把整页拖慢。
                 */
                if (m.refMsgId > 0) {
                    String why = ImClient.refWhy(m.refStatus);
                    String rk = id + ":" + m.refMsgId;
                    String[] hit = REF_CACHE.get(rk);
                    if (hit == null && why.isEmpty()) {
                        ImClient.Msg same = byId.get(String.valueOf(m.refMsgId));
                        if (same != null && same.content != null && !same.content.isEmpty()) {
                            hit = new String[]{AutoReply.text(same.content), String.valueOf(same.sender)};
                        } else if (m.refIndex > 0) {
                            /*
                             * id 查不到就用 ReferenceInfo 的 index 反查：
                             * 以被引用那条的序号当锚点，往回翻一页就够了。
                             * 比再猜一个 id 靠谱，也比盲翻整段历史便宜。
                             */
                            try {
                                java.util.List<ImClient.Msg> near = client().fetchHistory(
                                        id, type == 0 ? 1 : type, shortId, m.refIndex + 1, 20);
                                for (ImClient.Msg one : near) {
                                    if (one.serverMsgId == m.refMsgId) { same = one; break; }
                                    if (one.indexInConv == m.refIndex && m.refIndex > 0) same = one;
                                }
                                if (same != null && same.content != null && !same.content.isEmpty()) {
                                    hit = new String[]{AutoReply.text(same.content), String.valueOf(same.sender)};
                                }
                            } catch (Throwable ignored) { }
                        }
                        if (hit == null && refBudget > 0) {
                            refBudget--;
                            ImClient.Msg ref = client().fetchRefText(id, type == 0 ? 1 : type, shortId, m.refMsgId);
                            if (ref != null && ref.content != null && !ref.content.isEmpty()) {
                                hit = new String[]{AutoReply.text(ref.content), String.valueOf(ref.sender)};
                            }
                        }
                        /*
                         * 只缓存真正拿到正文的结果。
                         *
                         * 以前空结果也写进 REF_CACHE，于是第一次没查到之后，
                         * 这条引用在整个进程生命周期里永远是空的 —— 用户看到的就是
                         * 「有时候能读到、有时候一直读不到」。空结果下次再试一次
                         * 反而更容易命中（下一页 / 缓存刷新后可能就有了）。
                         */
                        if (hit != null && hit[0] != null && !hit[0].isEmpty()) {
                            REF_CACHE.put(rk, hit);
                        }
                    }
                    String rt = hit == null ? "" : hit[0];
                    String ru = hit == null ? "" : hit[1];
                    /*
                     * 兜底：正文实在拿不到，但 ReferenceInfo 自带的 hint(field 2)
                     * 有值时就用它 —— 有些卡片式引用只下发一句概述，没有原消息。
                     */
                    if (rt == null || rt.isEmpty()) {
                        if (m.refHint != null && !m.refHint.isEmpty()) rt = m.refHint;
                    }
                    sb.append(",\"quote\":{\"id\":").append(m.refMsgId)
                            .append(",\"status\":").append(m.refStatus)
                            .append(",\"why\":\"").append(why).append("\"")
                            .append(",\"uid\":\"").append(ru).append("\"")
                            .append(",\"name\":\"").append(esc(String.valueOf(AppState.nameOf(ru) == null ? "" : AppState.nameOf(ru)))).append("\"")
                            .append(",\"text\":\"").append(esc(clip(rt, 300))).append("\"}");
                }
                sb.append("}");
            }
            sb.append("]}");
            return sb.toString();
        } catch (Exception e) {
            return "{\"ok\":false,\"error\":\"" + esc(String.valueOf(e)) + "\"}";
        }
    }

    private static String find(String q) {
        if (q == null) q = "";
        String needle = q.trim();
        StringBuilder sb = new StringBuilder("{\"ok\":true,\"items\":[");
        int hit = 0;
        for (ImClient.Conv cv : AppState.convs) {
            if (hit >= 20) break;
            boolean m = needle.isEmpty()
                    || cv.conversationId.contains(needle)
                    || cv.name.contains(needle)
                    || cv.groupName.contains(needle)
                    || cv.douyinId.contains(needle)
                    || String.valueOf(cv.toUserId).equals(needle);
            if (!m) continue;
            if (hit > 0) sb.append(',');
            sb.append("{\"id\":\"").append(esc(cv.conversationId)).append("\"");
            sb.append(",\"name\":\"").append(esc(cv.pretty())).append("\"");
            sb.append(",\"type\":").append(cv.type).append("}");
            hit++;
        }
        sb.append("]}");
        return sb.toString();
    }

    private static String msgs(String conv, int n) {
        ImClient.Conv cv = AppState.findConv(conv);
        String id = cv != null ? cv.conversationId : (conv == null ? "" : conv);
        if (id.isEmpty()) return "{\"ok\":false,\"error\":\"no conv\"}";
        int type = cv != null ? cv.type : 1;
        long shortId = cv != null ? cv.shortId : 0;
        try {
            List<ImClient.Msg> list = client().fetchMessages(id, type == 0 ? 1 : type, shortId, n);
            StringBuilder sb = new StringBuilder("{\"ok\":true,\"items\":[");
            for (int i = 0; i < list.size(); i++) {
                ImClient.Msg m = list.get(i);
                if (i > 0) sb.append(',');
                sb.append("{\"id\":").append(m.serverMsgId);
                sb.append(",\"from\":").append(m.sender);
                sb.append(",\"mine\":").append(com.douyin.im.Self.is(m.sender));
                sb.append(",\"type\":").append(m.messageType);
                sb.append(",\"t\":").append(m.createTime);
                sb.append(",\"text\":\"").append(esc(clip(m.content, 400))).append("\"");
                sb.append("}");
            }
            sb.append("]}");
            return sb.toString();
        } catch (Exception e) {
            return "{\"ok\":false,\"error\":\"" + esc(String.valueOf(e)) + "\"}";
        }
    }

    /**
     * 把 since 之后的消息交给插件。
     *
     * 取走还是只读，取决于现在谁在代聊：
     *
     *   · useDsh() == true —— 代聊是插件，这里 {@link Inbox#take} 取走并落锁，
     *     插件处理完再调 /take 确认（幂等空操作）。
     *
     *   · useDsh() == false —— **代聊是 App 自己的 ApiBrain**。插件只是被
     *     连着的旧实例，它拿到消息后一看 appReply=true 就跳过，可它照旧会把
     *     消息 take 走、把锁落死。结果 ApiBrain 的 Inbox.take() 永远拿不到
     *     这批，表现正是「群聊 @ 我，一条都不回」。所以这条路径必须只读
     *     （{@link Inbox#since}，不落锁），把取走权留给 ApiBrain。
     */
    private static String inbox(int since) {
        // 代聊总开关关掉：插件一条都不给。用 since 只读、不 take，
        // 重新打开后这批消息还在，不会丢。
        if (!AppState.autoReply()) {
            return "{\"ok\":true,\"last\":" + Inbox.lastSeq() + ",\"items\":[]}";
        }
        List<Inbox.Entry> list = AppState.useDsh() ? Inbox.take(since) : Inbox.since(since);
        StringBuilder sb = new StringBuilder("{\"ok\":true,\"last\":").append(Inbox.lastSeq());
        sb.append(",\"items\":[");
        for (int i = 0; i < list.size(); i++) {
            Inbox.Entry e = list.get(i);
            if (i > 0) sb.append(',');
            sb.append("{\"seq\":").append(e.seq);
            sb.append(",\"conv\":\"").append(esc(e.convId)).append("\"");
            sb.append(",\"type\":").append(e.convType);
            sb.append(",\"short\":").append(e.shortId);
            // 同样必须当字符串：19 位 uid 走 JSON 数字会被 JS 截断
            sb.append(",\"from\":\"").append(e.sender).append("\"");
            sb.append(",\"fromName\":\"").append(esc(e.senderName)).append("\"");
            sb.append(",\"t\":").append(e.time);
            sb.append(",\"at\":").append(e.atMe);
            sb.append(",\"mine\":").append(e.mine);
            sb.append(",\"admin\":").append(e.admin);
            sb.append(",\"text\":\"").append(esc(e.text)).append("\"");
            sb.append(",\"img\":\"").append(esc(e.imgUrl)).append("\"");
            // msgId 同样当字符串发 —— 19 位的 serverMsgId 走 JSON 数字会被 JS 截断，
            // 截断之后再传回来引用，落到服务端就是个不存在的 id。
            sb.append(",\"msgId\":\"").append(e.msgId).append("\"");
            /*
             * message_type 透给插件。astrbot 插件判断「系统通知（进群/退群）」
             * 靠这个 —— 抖音没有 post_type=notice 那套结构，
             * 对应的是 message_type=1。
             */
            sb.append(",\"msgType\":").append(e.msgType);
            sb.append("}");
        }
        sb.append("]}");
        return sb.toString();
    }


    private static String log(int n) {
        List<String> all = LogStore.all();
        int from = Math.max(0, all.size() - n);
        StringBuilder sb = new StringBuilder("{\"ok\":true,\"lines\":[");
        for (int i = from; i < all.size(); i++) {
            if (i > from) sb.append(',');
            sb.append('"').append(esc(all.get(i))).append('"');
        }
        sb.append("]}");
        return sb.toString();
    }

    /**
     * 发原生媒体：图片 / 文件 / 视频。
     *
     * 链路（README-send-media.md 实测）：
     *   base64 → Uploader.image/file/video → 拿 {uri, skey, md5}
     *   → 按类型拼 content → 走同一条 sendMessage
     *
     * 三种 content 的字段是实测出来的，和 web 端完全一致：
     *   图片 message_type=27, aweType=2702
     *   文件 message_type=26, aweType=15001
     *   视频 message_type=15, aweType=10900
     *
     * 注意：data_size 用**明文**大小；md5 也必须是明文 md5 ——
     * 服务端拿它校验解密结果，填成密文大小/摘要对方就解不开。
     */
    /**
     * 群成员列表。
     *
     * 返回 { ok, items:[{uid, sec, name, role, owner}] }。
     * astrbot 适配器拿它拼 Group.members 和 At(qq=uid)。
     */
    private static String members(String conv, int limit) {
        if (conv == null || conv.isEmpty()) conv = focusId();
        if (conv.isEmpty()) return "{\"ok\":false,\"error\":\"没有指定会话\"}";
        ImClient.Conv cv = AppState.findConv(conv);
        if (cv == null) return "{\"ok\":false,\"error\":\"找不到会话\"}";
        if (cv.type != 2) return "{\"ok\":false,\"error\":\"不是群聊\"}";
        try {
            java.util.List<ImClient.Member> list = client().fetchMembers(cv, limit);
            StringBuilder sb = new StringBuilder("{\"ok\":true,\"conv\":\"")
                    .append(esc(conv)).append("\",\"owner\":").append(cv.ownerUid)
                    .append(",\"items\":[");
            for (int i = 0; i < list.size(); i++) {
                ImClient.Member m = list.get(i);
                if (i > 0) sb.append(',');
                // uid 必须当字符串发：19 位数字走 JSON number 会被 JS 截断
                sb.append("{\"uid\":\"").append(m.uid).append("\"");
                sb.append(",\"sec\":\"").append(esc(m.secUid)).append("\"");
                sb.append(",\"name\":\"").append(esc(m.name)).append("\"");
                sb.append(",\"role\":").append(m.role);
                sb.append(",\"owner\":").append(m.owner).append('}');
            }
            sb.append("]}");
            return sb.toString();
        } catch (Throwable e) {
            return "{\"ok\":false,\"error\":\"" + esc(String.valueOf(e)) + "\"}";
        }
    }

    private static String sendMedia(String body) {
        String conv = field(body, "conv");
        if (conv.isEmpty()) conv = focusId();
        if (conv.isEmpty()) return "{\"ok\":false,\"error\":\"没有指定会话\"}";

        String kind = field(body, "kind");
        if (kind.isEmpty()) kind = "image";
        String name = field(body, "name");
        if (name.isEmpty()) name = "image.png";

        String b64 = field(body, "data");
        if (b64.isEmpty()) return "{\"ok\":false,\"error\":\"没有 data\"}";

        byte[] raw;
        try {
            raw = android.util.Base64.decode(b64, android.util.Base64.DEFAULT);
        } catch (Throwable e) {
            return "{\"ok\":false,\"error\":\"base64 解码失败\"}";
        }
        if (raw == null || raw.length == 0) {
            return "{\"ok\":false,\"error\":\"文件是空的\"}";
        }

        ImClient.Conv cv = AppState.findConv(conv);
        if (cv == null) return "{\"ok\":false,\"error\":\"找不到会话 " + esc(conv) + "\"}";
        int type = cv.type;
        long shortId = cv.shortId;

        String cookie = AppState.cookie == null ? "" : AppState.cookie;
        if (cookie.isEmpty()) return "{\"ok\":false,\"error\":\"还没登录（没有 cookie）\"}";

        // 上传
        Uploader.Upper up;
        int msgType;
        String content;
        try {
            if ("file".equals(kind)) {
                up = Uploader.file(cookie, raw, name);
                if (!up.ok) return "{\"ok\":false,\"error\":\"上传失败：" + esc(up.error) + "\"}";
                content = "{\"aweType\":15001,\"name\":\"" + esc(name) + "\","
                        + "\"data_size\":" + raw.length + ","
                        + "\"md5\":\"" + esc(up.md5) + "\","
                        + "\"skey\":\"" + esc(up.skey) + "\","
                        + "\"uri\":\"" + esc(up.uri) + "\","
                        + "\"format\":\"" + esc(extOf(name)) + "\"}";
                msgType = 26;
            } else if ("video".equals(kind)) {
                up = Uploader.video(cookie, raw, name);
                if (!up.ok) return "{\"ok\":false,\"error\":\"视频上传失败：" + esc(up.error) + "\"}";
                // 封面单独上传（视频 commit 不返回缩略图）
                String poster = "";
                String p64 = field(body, "poster");
                if (!p64.isEmpty()) {
                    try {
                        byte[] pb = android.util.Base64.decode(p64, android.util.Base64.DEFAULT);
                        Uploader.Upper pu = Uploader.image(cookie, pb, "poster.jpg");
                        if (pu.ok) {
                            poster = ",\"poster\":{\"oid\":\"" + esc(pu.uri) + "\","
                                    + "\"md5\":\"" + esc(pu.md5) + "\","
                                    + "\"skey\":\"" + esc(pu.skey) + "\"}";
                        }
                    } catch (Throwable ignored) { }
                }
                content = "{\"aweType\":10900,\"video\":{\"tkey\":\"" + esc(up.uri) + "\","
                        + "\"md5\":\"" + esc(up.md5) + "\","
                        + "\"skey\":\"" + esc(up.skey) + "\","
                        + "\"vid\":\"" + esc(up.vid) + "\","
                        + "\"is_new_encrypt\":1}"
                        + poster
                        + ",\"width\":0,\"height\":0,\"duration\":0,\"check_pics\":[]}";
                msgType = 15;
            } else {
                up = Uploader.image(cookie, raw, name);
                if (!up.ok) return "{\"ok\":false,\"error\":\"图片上传失败：" + esc(up.error) + "\"}";
                boolean gif = name.toLowerCase(java.util.Locale.US).endsWith(".gif");
                content = "{\"aweType\":" + (gif ? 2703 : 2702) + ","
                        + "\"resource_url\":{\"oid\":\"" + esc(up.uri) + "\","
                        + "\"skey\":\"" + esc(up.skey) + "\","
                        + "\"md5\":\"" + esc(up.md5) + "\","
                        + "\"data_size\":" + raw.length + "},"
                        + "\"md5\":\"" + esc(up.md5) + "\","
                        + "\"from_gallery\":1,\"check_pics\":[]}";
                msgType = 27;
            }
        } catch (Throwable e) {
            return "{\"ok\":false,\"error\":\"上传异常：" + esc(String.valueOf(e)) + "\"}";
        }

        // 发送
        try {
            ImClient c = client();
            String ticket = c.cachedTicket(conv);
            if (ticket == null || ticket.isEmpty()) {
                ImClient.TicketResult tr = c.getTicket(conv, type, shortId);
                if (tr.ok) ticket = tr.ticket;
            }
            ImClient.SendResult r = c.sendMessage(conv, type, shortId, content, msgType, ticket, 0L, null, 7);
            if (!r.ok && r.checkCode == 2) {
                ImClient.TicketResult tr2 = c.getTicket(conv, type, shortId);
                if (tr2.ok) {
                    r = c.sendMessage(conv, type, shortId, content, msgType, tr2.ticket, 0L, null, 7);
                }
            }
            LogStore.add("LocalApi: 发" + ("file".equals(kind) ? "文件" : ("video".equals(kind) ? "视频" : "图片"))
                    + " → " + (r.ok ? "成功" : ("失败 " + r.status)));
            // 同 /send：AI 主动发出来的媒体也算「发出」一条
            if (r.ok) Stats.onSent();
            return "{\"ok\":" + r.ok + ",\"uri\":\"" + esc(up.uri) + "\","
                    + "\"type\":" + msgType + ","
                    + "\"status\":" + r.status + "}";
        } catch (Throwable e) {
            return "{\"ok\":false,\"error\":\"发送异常：" + esc(String.valueOf(e)) + "\"}";
        }
    }

    /** 取扩展名（小写，不带点，取不到返回 bin） */
    private static String extOf(String name) {
        if (name == null) return "bin";
        int i = name.lastIndexOf('.');
        if (i < 0 || i == name.length() - 1) return "bin";
        return name.substring(i + 1).toLowerCase(java.util.Locale.US);
    }

    private static String send(String body) {
        String conv = field(body, "conv");
        if (conv.isEmpty()) conv = focusId();
        if (conv.isEmpty()) return "{\"ok\":false,\"error\":\"没有指定会话，先在抖IM里选一个\"}";

        ImClient.Conv cv = AppState.findConv(conv);
        int type = cv != null ? cv.type : 1;
        long shortId = cv != null ? cv.shortId : 0;

        String content = field(body, "content");
        int messageType = 0;
        try { messageType = Integer.parseInt(field(body, "type")); } catch (Exception ignored) { }
        if (content.isEmpty()) {
            String text = field(body, "text");
            if (text.isEmpty()) return "{\"ok\":false,\"error\":\"没有内容\"}";
            content = Cards.text(text);
            messageType = Cards.MSG_TEXT;
        }
        if (messageType == 0) messageType = Packet.pickMsgType(content);

        /*
         * 蓝字卡的最终裁决权放在 App（用户 m06177-2：设置里关掉了还是发蓝字）。
         *
         * 原来是插件单方面决定要不要套 blueTextCard，App 只是把开关值下发过去，
         * 插件那边一旦拿到旧配置（或者干脆没同步上），用户关了也照样发蓝字。
         * 现在这里再兜一道：只要不是「AI 回复」开关明确开着，凡是带
         * richTextInfos 的富文本卡就退回成普通文字 —— 内容不变，只是不再带
         * infoType=1 的蓝字段和 font_weight 加粗段，风控面也小一截。
         */
        if (!AppState.blueReply() && messageType == Cards.MSG_TEXT
                && content.indexOf("richTextInfos") >= 0) {
            String plain = Json.plainText(content);
            if (plain != null && !plain.trim().isEmpty()) {
                content = Cards.text(plain);
                LogStore.add("蓝字回复开关是关的，这条已改成普通白字发出去");
            }
        }

        /*
         * 引用（用户 m02102-2 / m02102-3）。
         *
         * 手动那条路走 PageChats，不经过这里。这里是插件回话进来的地方：
         * 插件把「触发它回话的那条消息 id」放在 ref 里传过来，
         * 只有 App 里的「自动引用」开关开着才真挂上去 ——
         * 开关只存在 App 一处，插件永远传、App 决定用不用。
         */
        /*
         * 自动引用已按用户要求删除（m03698 第 4 条）。
         *
         * 保留 refId 这个变量并恒为 0 —— 下游一堆 `if (refId > 0)` 的分支
         * 因此全部走「不带引用」那条路，一处都不用改，也不会留死代码。
         * 插件传上来的 ref 直接忽略：引用框在群里容易让人误以为在吵架，
         * 用户不要这个功能。
         */
        long refId = 0L;
        /*
         * 引用必须带 hint（RefMsgHint 的 JSON），否则服务端回 status=0 但把引用丢掉。
         * 插件只传 ref（被引用消息的 serverMsgId），这里补一个最小可用的 hint。
         * 协议细节见 quote_send.py。
         */
        String refHint = null;
        int refType = 7;
        if (refId > 0) {
            try {
                refType = (int) Long.parseLong(field(body, "refType"));
            } catch (Exception ignored) {
                refType = 7;
            }
            refHint = ImClient.buildRefHint(refId, refType, "", field(body, "refText"), 0L, "");
        }

        try {
            ImClient c = client();
            String ticket = c.cachedTicket(conv);
            if (ticket == null || ticket.isEmpty()) {
                ImClient.TicketResult tr = c.getTicket(conv, type, shortId);
                if (tr.ok) ticket = tr.ticket;
            }
            ImClient.SendResult r = c.sendMessage(conv, type, shortId, content, messageType, ticket, refId, refHint, refType);
            if (!r.ok && r.checkCode == 2) {
                ImClient.TicketResult tr2 = c.getTicket(conv, type, shortId);
                if (tr2.ok) {
                    ticket = tr2.ticket;
                    r = c.sendMessage(conv, type, shortId, content, messageType, ticket, refId, refHint, refType);
                }
            }
            /*
             * 蓝字卡（richTextInfos 带 infoType=1 的跳转段）配引用会被服务端拒
             * （checkCode=2）。降级顺序：
             *   1. 蓝字卡 + 引用（上面刚试过）
             *   2. 朴素文字卡 + 引用   ← 保住引用，只丢蓝字样式
             *   3. 蓝字卡、不带引用
             *   4. 朴素文字卡、不带引用
             *
             * 引用和蓝字都是附加品，不该拖着整条回复一起发不出去
             * —— 用户 m03262 就是这么丢了一整段话。
             */
            String plainContent = content;
            if (!r.ok && r.checkCode == 2 && refId > 0 && messageType == Cards.MSG_TEXT
                    && content.contains("richTextInfos")) {
                plainContent = Cards.text(Json.plainText(content));
                ImClient.SendResult r2 = c.sendMessage(conv, type, shortId, plainContent,
                        messageType, ticket, refId, refHint, refType);
                if (r2.ok) {
                    r = r2;
                    content = plainContent;
                    LogStore.add("蓝字卡配引用被拒，已换成普通文字保住引用");
                }
            }
            boolean refDropped = false;
            if (!r.ok && refId > 0) {
                /*
                 * 先试「保住蓝字、只丢引用」，再试「连蓝字也丢」。
                 *
                 * 用户 m05003-3 抱怨「开了自动引用，有时候引用有时候不引用」——
                 * 蓝字卡配引用被拒之后旧代码直接退到朴素文字不带引用，
                 * 于是同一个人一会儿有引用、一会儿没有，还看不出区别。
                 * 现在的降级顺序是：蓝字+引用 → 文字+引用 → 蓝字无引用 → 文字无引用，
                 * 尽量把「蓝字」和「引用」各留一个下来。
                 */
                ImClient.SendResult noRef = c.sendMessage(conv, type, shortId, content, messageType, ticket);
                if (!noRef.ok && noRef.checkCode == 2) {
                    ImClient.TicketResult tr3 = c.getTicket(conv, type, shortId);
                    if (tr3.ok) noRef = c.sendMessage(conv, type, shortId, content, messageType, tr3.ticket);
                }
                if (noRef.ok) {
                    r = noRef;
                    refDropped = true;
                } else {
                    ImClient.SendResult plain = c.sendMessage(conv, type, shortId, plainContent, messageType, ticket);
                    if (!plain.ok && plain.checkCode == 2) {
                        ImClient.TicketResult tr4 = c.getTicket(conv, type, shortId);
                        if (tr4.ok) plain = c.sendMessage(conv, type, shortId, plainContent, messageType, tr4.ticket);
                    }
                    if (plain.ok) {
                        r = plain;
                        refDropped = true;
                        content = plainContent;
                    }
                }
                if (refDropped) refId = 0L;
            }
            if (refDropped) {
                LogStore.add("引用没被服务端接受（checkCode=2），已去掉引用重发，消息本身发出去了");
            }
            // 「[22:06:27]→对方的uid，发送的内容」
            String who = String.valueOf(cv != null ? cv.toUserId : 0L);
            if ("0".equals(who)) who = conv;
            // 两行：一行 TX（结构化，方便对 msgId 排错），一行 → 人话版
            LogStore.add("TX: " + (r.ok ? "OK" : "FAIL")
                    + "[msg_type=" + messageType
                    + ",serverMsgId=" + r.serverMsgId
                    + ",http_status=" + r.httpStatus
                    + ",checkCode=" + r.checkCode
                    + (refId > 0 ? ",ref=" + refId : "")
                    + ",bubble=" + (com.douyin.im.Bubble.currentId().isEmpty() ? "none" : "yes")
                    + "]:" + clip(content, 600));
            LogStore.add((r.ok ? "→ " : "发送失败 → ") + who + "，"
                    + AutoReply.text(content));
            /*
             * AI 代聊的回复要计入「今日发出 / 累计发出」。
             *
             * 这里曾经漏掉过，表现是：仪表盘的发出数只跟 /取信息 /id 这类
             * 指令的回复条数对得上，而真正跟人聊的天一条都不算 ——
             * 因为指令回复走的是 AutoReply.sendText（那里有 statOnSent），
             * 而 AI 代聊一律经由本文件的 /send 路由，这条路上一个计数都没有。
             *
             * 只统计成功的那条：r 在下面那些重试分支里已经被换成最后一次
             * 尝试的结果，所以 r.ok 为真就是真的发出去了。
             */
            if (r.ok) Stats.onSent();
            return "{\"ok\":" + r.ok + ",\"msgId\":\"" + esc(String.valueOf(r.serverMsgId))
                    + "\",\"code\":" + r.checkCode
                    + ",\"check\":\"" + esc(r.checkMessage) + "\"}";
        } catch (Exception e) {
            return "{\"ok\":false,\"error\":\"" + esc(String.valueOf(e)) + "\"}";
        }
    }

    // ------------------------------------------------------------ 小工具

    private static String field(String json, String key) {
        if (json == null) return "";
        String pat = "\"" + key + "\"";
        int i = json.indexOf(pat);
        if (i < 0) return "";
        i = json.indexOf(':', i + pat.length());
        if (i < 0) return "";
        i++;
        while (i < json.length() && (json.charAt(i) == ' ' || json.charAt(i) == '\t')) i++;
        if (i >= json.length()) return "";
        if (json.charAt(i) == '"') {
            StringBuilder sb = new StringBuilder();
            i++;
            while (i < json.length()) {
                char ch = json.charAt(i);
                if (ch == '\\' && i + 1 < json.length()) {
                    char n = json.charAt(i + 1);
                    if (n == 'n') sb.append('\n');
                    else if (n == 't') sb.append('\t');
                    else if (n == 'r') sb.append('\r');
                    else sb.append(n);
                    i += 2;
                    continue;
                }
                if (ch == '"') break;
                sb.append(ch);
                i++;
            }
            return sb.toString();
        }
        int j = i;
        while (j < json.length() && ",} ".indexOf(json.charAt(j)) < 0) j++;
        return json.substring(i, j).trim();
    }

    private static String clip(String s, int n) {
        if (s == null) return "";
        return s.length() <= n ? s : s.substring(0, n) + "…";
    }

    static String esc(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:
                    if (c < 0x20) sb.append(' ');
                    else sb.append(c);
            }
        }
        return sb.toString();
    }
}
