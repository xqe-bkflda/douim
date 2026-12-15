package com.douyin.im;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/**
 * API 页 —— 登录通道（网页登录 / 授权码）→ 选模型 → 用它代聊。
 *
 * 只做登录，不做「填 API Key」。
 * 这一页经历过一次删减：原来下面还有「82 家平台 / 552 个模型」一整区，
 * 按要 Key / 有免费额度 / 本地服务分组。用户看了一圈说需要填 API Key 的全删 ——
 * 那本来就不是他要的。他要的是「像 xdpool 那样登个号就能用」。
 *
 * 所以现在只有一件事：登录。选模型在登完之后单独一屏，
 * 因为不同账号能用的模型不一样，必须登录后现拉。
 *
 * 版式：
 *   [列表]                       [详情]
 *    当前使用                       ‹ 全部 · 平台名
 *    ┌ 登录通道 ─────┐              已登录
 *     WorkBuddy 国内  登录 ──点──▶   模型列表（勾一个）
 *     豆包            登录            [拉模型列表] [测试]
 *     …                              [保存并使用]
 */
final class PageApi {

    private final MainActivity host;
    private final Context ctx;
    private final Handler ui = new Handler(Looper.getMainLooper());

    final LinearLayout root;
    private final LinearLayout listBox;
    private final LinearLayout detailBox;

    /** 正在跑的登录器（返回键要问它） */
    private LoginRunner runner;
    /** 端砚的自建登录页 */
    private ShenduanLogin shenduan;
    /** TRAE 的 OAuth 回调登录器（本机 18080 收回调） */
    private TraeLogin traeLogin;

    /** 正在跑的 ticket 流程 / 设备码流程 / 服务端下发登录 / 等待框 */
    private LoginFlows.TicketFlow ticketFlow;
    private LoginFlows.DeviceFlow deviceFlow;
    private LoginFlows.AuthStateFlow authFlow;
    private Glass.Sheet waitSheet;

    PageApi(MainActivity h) {
        host = h;
        ctx = h;
        root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.VERTICAL);

        listBox = new LinearLayout(ctx);
        listBox.setOrientation(LinearLayout.VERTICAL);
        root.addView(listBox, Ui.lp());

        detailBox = new LinearLayout(ctx);
        detailBox.setOrientation(LinearLayout.VERTICAL);
        detailBox.setVisibility(View.GONE);
        root.addView(detailBox, Ui.lp());

        buildList();
    }

    // ================================================================ 列表层

    private void buildList() {
        listBox.removeAllViews();

        // ---- 当前用的是什么
        LinearLayout now = card("当前使用", listBox);
        LoginChannels.Channel cur = currentChannel();
        if (cur == null) {
            now.addView(line("还没登录任何平台", Palette.INK_FAINT, 11));
        } else {
            String m = AppState.loginModel();
            now.addView(kv("平台", cur.name));
            now.addView(kv("模型", m == null || m.isEmpty() ? "还没选" : m));
            if (!cur.note.isEmpty()) now.addView(line(cur.note, Palette.INK_FAINT, 10));
        }
        /*
         * 直接把这行状态摆出来。
         *
         * 「配置都对但就是不回」现在最常见的两种原因是后端没切、
         * 以及某个必填项是空的。以前只能靠连 /config 猜，
         * 这里把结论写在页面上。
         */
        boolean run = ApiBrain.shouldRun();
        now.addView(line(run ? "状态：代聊在跑" : "状态：没在跑 —— " + ApiBrain.whyNotRun(),
                run ? Palette.INK_DIM : Palette.INK_FAINT, 11));

        // ---- 登录通道
        buildLoginSection();

        // ---- 手填外部 API（不登任何平台时用这条）
        buildManualApi();
    }

    /**
     * 手填「API 地址 + Key + 模型名」。
     *
     * 这一块是外部 API 模式真正的主入口。之前整块被删掉，只剩登录通道 ——
     * 于是没登过任何平台的人填不了配置，AppState.apiBase() 恒为空，
     * ApiBrain.shouldRun() 一直是 false，代聊线程根本起不来。
     * 表现就是：别人发私聊，消息进了收件箱，但一条 AI:/TX: 都没有。
     */
    private void buildManualApi() {
        LinearLayout box = card("外部 API（手填）", listBox);
        box.addView(line("OpenAI 兼容接口。填完点保存，代聊立刻改走这条",
                Palette.INK_FAINT, 10));

        box.addView(fieldHead("API 地址", "https://api.openai.com/v1"));
        final EditText baseEdit = Ui.field(ctx, "https://.../v1", 13, 1, true);
        baseEdit.setText(AppState.apiBase());
        box.addView(underPad(baseEdit));

        box.addView(fieldHead("API Key", "只存在本机，不会上传"));
        final EditText keyEdit = Ui.field(ctx, "sk-...", 13, 1, true);
        keyEdit.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        keyEdit.setText(AppState.apiKey());
        box.addView(underPad(keyEdit));

        box.addView(fieldHead("模型名", "例如 deepseek-chat / gpt-4o-mini"));
        final EditText modelEdit = Ui.field(ctx, "模型名", 13, 1, true);
        modelEdit.setText(AppState.apiModel());
        box.addView(underPad(modelEdit));

        LinearLayout save = new LinearLayout(ctx);
        save.setOrientation(LinearLayout.HORIZONTAL);
        save.setGravity(Gravity.CENTER_VERTICAL);
        save.setPadding(Ui.dp(ctx, 14), Ui.dp(ctx, 8), Ui.dp(ctx, 12), Ui.dp(ctx, 10));

        TextView go = Ui.tv(ctx);
        go.setText("保存并使用");
        go.setTextSize(12);
        Ui.bold(go);
        go.setTextColor(Palette.ON_PRIMARY);
        go.setBackground(Glass.drawable(ctx, Glass.PILL_PRIMARY, false, go));
        go.setPadding(Ui.dp(ctx, 14), Ui.dp(ctx, 7), Ui.dp(ctx, 14), Ui.dp(ctx, 7));
        go.setClickable(true);
        go.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                AppState.setApiBase(text(baseEdit));
                AppState.setApiKey(text(keyEdit));
                AppState.setApiModel(text(modelEdit));
                // 手填这条生效时，把登录通道让开，否则 ApiBrain 优先走登录通道
                if (!text(baseEdit).isEmpty() && !text(modelEdit).isEmpty()) {
                    AppState.setLoginChannel("");
                    AppState.setLoginModel("");
                }
                LogStore.add("API: 手填 base=" + text(baseEdit) + " model=" + text(modelEdit));
                switchToExternalApi();
                ApiBrain.refresh();
                toast(ApiBrain.shouldRun()
                        ? "已保存，代聊已启动"
                        : "已保存，但配置不完整（地址和模型都要填）");
                buildList();
            }
        });
        save.addView(go);
        box.addView(save);
    }

    private static String text(EditText e) {
        return e.getText() == null ? "" : e.getText().toString().trim();
    }

    private LinearLayout fieldHead(String title, String hint) {
        LinearLayout w = new LinearLayout(ctx);
        w.setOrientation(LinearLayout.VERTICAL);
        TextView t = Ui.tv(ctx);
        t.setText(title);
        t.setTextSize(12);
        Ui.font(t);
        t.setTextColor(Palette.INK_DIM);
        t.setPadding(Ui.dp(ctx, 14), Ui.dp(ctx, 8), Ui.dp(ctx, 12), 0);
        w.addView(t);
        TextView h = Ui.tv(ctx);
        h.setText(hint);
        h.setTextSize(10);
        h.setTextColor(Palette.INK_FAINT);
        h.setPadding(Ui.dp(ctx, 14), Ui.dp(ctx, 1), Ui.dp(ctx, 12), Ui.dp(ctx, 4));
        w.addView(h);
        return w;
    }

    private void buildLoginSection() {
        LinearLayout box = card("登录通道", listBox);
        box.addView(line("用你在那家网站的账号登一次，不用去申请 API Key",
                Palette.INK_FAINT, 10));

        /*
         * 只保留四个平台：WorkBuddy 国内版 / TRAE / 书生·端砚 / 超级麦吉。
         * API 页已删，这块挪到代聊页的后端展开面板里，其余平台不再出现。
         */
        String[] keep = {"douyin_search", "buddy", "trae", "shenduan", "magicrew"};
        int shown = 0;
        for (String id : keep) {
            LoginChannels.Channel ch = LoginChannels.byId(id);
            if (ch == null) continue;
            if (shown > 0) box.addView(HudKit.hairline(ctx));
            box.addView(loginRow(ch));
            shown++;
        }
    }

    /**
     * 一个平台一组：标题行 + 它下面的每个账号一行。
     *
     * 上一版每个平台只有一行、只能存一个账号，所以「登第二个号」等于覆盖第一个，
     * 而界面还显示「已登录」，看起来像没登成功。现在一个平台可以有多条：
     *
     *   CodeArts                     + 登录
     *     账号 #1  · 3 分钟前         选用 · 删
     *     账号 #2  · 刚刚             选用 · 删
     */
    private View loginRow(final LoginChannels.Channel ch) {
        // 抖音AI搜索：免登录直连，没有账号体系，给一个「选用」按钮即可。
        if ("douyin_search".equals(ch.id)) {
            LinearLayout box = new LinearLayout(ctx);
            box.setOrientation(LinearLayout.HORIZONTAL);
            box.setGravity(Gravity.CENTER_VERTICAL);
            box.setPadding(Ui.dp(ctx, 14), Ui.dp(ctx, 10), Ui.dp(ctx, 12), Ui.dp(ctx, 10));
            LinearLayout col = new LinearLayout(ctx);
            col.setOrientation(LinearLayout.VERTICAL);
            TextView n = Ui.tv(ctx);
            n.setText(ch.name); n.setTextSize(14); Ui.font(n); n.setTextColor(Palette.INK);
            col.addView(n);
            TextView d = Ui.tv(ctx);
            final boolean on = "douyin_search".equals(AppState.loginChannel());
            d.setText("抖音 · 免登录直连 · " + (on ? "使用中" : "开箱即用"));
            d.setTextSize(10); d.setTextColor(on ? Palette.OK : Palette.INK_FAINT);
            d.setPadding(0, Ui.dp(ctx, 2), 0, 0);
            col.addView(d);
            box.addView(col, new LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            TextView pick = Ui.tv(ctx);
            pick.setText(on ? "使用中" : "选用");
            pick.setTextSize(11); Ui.bold(pick); pick.setTextColor(Palette.ON_PRIMARY);
            pick.setBackground(Glass.drawable(ctx, Glass.PILL_PRIMARY, false, pick));
            pick.setPadding(Ui.dp(ctx, 12), Ui.dp(ctx, 6), Ui.dp(ctx, 12), Ui.dp(ctx, 6));
            pick.setClickable(true);
            pick.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    AppState.setLoginChannel("douyin_search");
                    LogStore.add("API: 切到抖音ai搜索反代（免登录直连）");
                    toast("已切到抖音ai搜索反代 · 免登录");
                    buildList();
                }
            });
            box.addView(pick);
            return box;
        }

        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);

        // ---- 标题行
        LinearLayout head = new LinearLayout(ctx);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(Ui.dp(ctx, 14), Ui.dp(ctx, 10), Ui.dp(ctx, 12), Ui.dp(ctx, 6));

        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);
        head.addView(col, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView n = Ui.tv(ctx);
        n.setText(ch.name);
        n.setTextSize(14);
        Ui.font(n);
        n.setTextColor(Palette.INK);
        col.addView(n);

        java.util.List<String> accs = AppState.accountsOf(ch.id);
        TextView d = Ui.tv(ctx);
        String kindName;
        if (LoginChannels.KIND_TICKET.equals(ch.kind)) kindName = "授权登录";
        else if (LoginChannels.KIND_DEVICE.equals(ch.kind)) kindName = "设备码";
        else if (LoginChannels.KIND_OAUTH.equals(ch.kind)) kindName = "授权码";
        else kindName = "网页登录";
        d.setText(ch.org + " · " + kindName + (accs.isEmpty() ? " · 没登" : " · " + accs.size() + " 个账号"));
        d.setTextSize(10);
        d.setTextColor(accs.isEmpty() ? Palette.INK_FAINT : Palette.OK);
        d.setPadding(0, Ui.dp(ctx, 2), 0, 0);
        col.addView(d);

        /*
         * 加号按钮**永远可用**，不管有没有登过。
         *
         * 上一版登过之后这个按钮变成「选模型」，想再登一个号就没地方点了 ——
         * 用户看到的「不能登录多个账号」就是它。
         */
        TextView add = Ui.tv(ctx);
        add.setText("+ 登录");
        add.setTextSize(11);
        Ui.bold(add);
        add.setTextColor(Palette.ON_PRIMARY);
        add.setBackground(Glass.drawable(ctx, Glass.PILL_PRIMARY, false, add));
        add.setPadding(Ui.dp(ctx, 12), Ui.dp(ctx, 6), Ui.dp(ctx, 12), Ui.dp(ctx, 6));
        add.setClickable(true);
        add.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { doLogin(ch); }
        });
        head.addView(add);
        box.addView(head);

        // ---- 每个账号一行
        for (final String accId : accs) {
            box.addView(accountRow(ch, accId));
        }
        return box;
    }

    /** 一个账号：名字 + 时间 + 「选用」+「删」 */
    private View accountRow(final LoginChannels.Channel ch, final String accId) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(ctx, 28), Ui.dp(ctx, 7), Ui.dp(ctx, 12), Ui.dp(ctx, 7));

        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);
        row.addView(col, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        boolean active = accId.equals(AppState.activeAccount());
        String name = AppState.accountName(accId);
        TextView n = Ui.tv(ctx);
        n.setText(name.isEmpty() ? accId.substring(accId.indexOf('#') + 1).length() > 0
                ? ("账号 " + accId.substring(accId.indexOf('#') + 1)) : "账号" : name);
        n.setTextSize(13);
        Ui.font(n);
        n.setTextColor(active ? Palette.PRIMARY : Palette.INK);
        col.addView(n);

        TextView d = Ui.tv(ctx);
        long at = AppState.accountAt(accId);
        d.setText((active ? "使用中 · " : "") + ago(at));
        d.setTextSize(9);
        d.setTextColor(active ? Palette.PRIMARY : Palette.INK_FAINT);
        col.addView(d);

        TextView pick = Ui.tv(ctx);
        pick.setText("选用");
        pick.setTextSize(11);
        Ui.bold(pick);
        pick.setTextColor(Palette.PRIMARY);
        pick.setPadding(Ui.dp(ctx, 10), Ui.dp(ctx, 4), Ui.dp(ctx, 10), Ui.dp(ctx, 4));
        pick.setClickable(true);
        pick.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                AppState.setActiveAccount(accId);
                AppState.setLoginChannel(ch.id);
                LogStore.add("API: 切到 " + ch.name + " " + accId);
                toast("已切到 " + accId);
                openDetail(ch);
            }
        });
        row.addView(pick);

        TextView del = Ui.tv(ctx);
        del.setText("删");
        del.setTextSize(11);
        del.setTextColor(Palette.ERROR);
        del.setPadding(Ui.dp(ctx, 8), Ui.dp(ctx, 4), Ui.dp(ctx, 4), Ui.dp(ctx, 4));
        del.setClickable(true);
        del.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                AppState.removeAccount(ch.id, accId);
                if (accId.equals(AppState.activeAccount())) {
                    AppState.setActiveAccount("");
                    AppState.setLoginChannel("");
                    AppState.setLoginModel("");
                    ApiBrain.current().stop();
                }
                LogStore.add("API: 删掉 " + ch.name + " " + accId);
                toast("已删除");
                buildList();
            }
        });
        row.addView(del);
        return row;
    }

    private static String ago(long at) {
        if (at <= 0) return "没登过";
        long d = System.currentTimeMillis() - at;
        if (d < 60000L) return "刚刚";
        if (d < 3600000L) return (d / 60000L) + " 分钟前";
        if (d < 86400000L) return (d / 3600000L) + " 小时前";
        return (d / 86400000L) + " 天前";
    }

    /**
     * 打开登录。
     *
     * 一条路：WebView 打开厂商自己的登录页，用户在里面登完，
     * 由用户自己点「取凭据」把凭据收回来。
     *
     * 不做自动抓取 —— 之前 onPageFinished 一触发就去取，凭据还没齐、
     * 或者用户根本没登完，页面就被关掉了。用户的原话「我还没登录就自动
     * 退出来了」就是这件事。取凭据必须是用户按下去的动作。
     */
    private void doLogin(final LoginChannels.Channel ch) {
        if (!(ctx instanceof android.app.Activity)) {
            toast("登录需要在 App 里进行");
            return;
        }
        /*
         * 按机制分发。
         *
         * 之前这里只有一条路（WebView），所以华为系那两个点开只能看到一个
         * 营销页 —— 它们的登录页是现拼的，且必须有一个本机端口接回调。
         * 现在：
         *   ticket  → 起本机端口，现拼带 ticket 的授权地址
         *   device  → 申请设备码，显示码 + 打开授权页，后台轮询
         *   oauth   → WebView 拦回调取 code
         *   browser → WebView 打开页面，用户点「取凭据」
         */
        /*
         * 端砚：自建页 + 官方验证码 SDK + 直连 SSO。
         *
         * 它不能走 WebView 打开官网 —— 登录是手机号+短信，而发码前面挡着
         * 阿里云验证码 SDK，captchaVerifyParam 只能人在真实页面里点/滑产生。
         * 所以页面必须是我们自己写的（assets/shenduan-login.html）。
         */
        if ("shenduan".equals(ch.id)) {
            shenduan = new ShenduanLogin((android.app.Activity) ctx);
            shenduan.show(new ShenduanLogin.Done() {
                public void onDone(boolean ok, String value, String reason) {
                    shenduan = null;
                    if (!ok) { toast("没登成：" + reason); return; }
                    saveCred(ch, value);
                }
            });
            return;
        }
        /*
         * 腾讯那两家：登录地址要服务端下发。
         *
         * 不能自己拼 codebuddy.cn/login?platform=ide 再塞一个 UUID 当 state ——
         * 那个 state 是服务端签发并与 authUrl 绑定的，自造的会被当场拒，
         * 页面显示「登录失败，请返回客户端点击『重新发起登录』重试」。
         */
        if (ch.authStateKind != null && !ch.authStateKind.isEmpty()) {
            if ("trae".equals(ch.authStateKind)) { doTrae(ch); return; }
            doAuthState(ch);
            return;
        }
        if (LoginChannels.KIND_TICKET.equals(ch.kind)) {
            doTicket(ch);
            return;
        }
        if (LoginChannels.KIND_DEVICE.equals(ch.kind)) {
            doDevice(ch);
            return;
        }
        if (LoginChannels.KIND_OAUTH.equals(ch.kind)) {
            runner = new LoginRunner((android.app.Activity) ctx, ch);
            runner.start(new LoginRunner.Done() {
                public void onDone(boolean ok, String value, String reason) {
                    if (!ok) { toast("没登成：" + reason); return; }
                    saveCred(ch, value);
                    // OAuth 拿到的是 code，还要去换 token
                    exchangeOauth(ch, value);
                }
            });
            return;
        }
        runner = new LoginRunner((android.app.Activity) ctx, ch);
        runner.start(new LoginRunner.Done() {
            public void onDone(boolean ok, String value, String reason) {
                if (!ok) {
                    toast("没登成：" + reason);
                    return;
                }
                AppState.setLoginCred(ch.id, value);
                AppState.setLoginAt(ch.id, System.currentTimeMillis());
                AppState.setLoginChannel(ch.id);
                LogStore.add("API: " + ch.name + " 登录成功");
                toast(ch.name + " 已登录，选个模型");
                openDetail(ch);
            }
        });
    }

    /**
     * 服务端下发登录地址的流程（腾讯 CodeBuddy / WorkBuddy）。
     *
     * 拿到 authUrl 后用系统浏览器打开 —— 这类登录页会检查是不是真实浏览器，
     * 塞进 WebView 反而更容易被拒。用户登完，App 这边一直在轮询 token，
     * 拿到就自动收工，不需要用户回来点任何按钮。
     */
    /**
     * TRAE 登录：本机开端口收 OAuth 回调，再拿 refreshToken 换 access_token。
     *
     * 和华为那套 ticket 的区别：TRAE 是**本进程自己**监听端口（走 127.0.0.1），
     * 回调参数在 query 里（userJwt / refreshToken / userInfo），
     * 不是 302 带 secret 回来的那一套。
     *
     * LoginFlows.TicketFlow 是给华为写的，参数名和换取方式都不同，所以单独一个类。
     */
    private void doTrae(final LoginChannels.Channel ch) {
        if (!(ctx instanceof android.app.Activity)) { toast("需要 Activity 才能登录"); return; }
        if (traeLogin != null) traeLogin.cancel();
        traeLogin = new TraeLogin((android.app.Activity) ctx);
        toast("正在准备 TRAE 登录…");
        final String url = traeLogin.start(new TraeLogin.Done() {
            public void onDone(final boolean ok, final String value, final String reason) {
                ui.post(new Runnable() {
                    public void run() {
                        hideWaiting();
                        traeLogin = null;
                        if (!ok) { toast("TRAE 没登成：" + (reason == null ? "" : reason)); return; }
                        saveCred(ch, value);
                    }
                });
            }
        });
        if (url == null || url.isEmpty()) { toast("TRAE 登录没能起来"); return; }
        showWaiting(ch, "在打开的页面里登录 TRAE；登录完会自动回到这里");
        openInBrowser(url);
        LogStore.add("API: TRAE 授权页 " + url);
    }

    private void doAuthState(final LoginChannels.Channel ch) {
        final boolean intl = "workbuddy".equals(ch.authStateKind);
        authFlow = intl ? LoginFlows.AuthStateFlow.workbuddy()
                        : LoginFlows.AuthStateFlow.codebuddy();
        showWaiting(ch, "正在准备登录…");
        authFlow.start(new LoginFlows.Cb() {
            public void onStep(final String step, final String text, final String value) {
                ui.post(new Runnable() {
                    public void run() {
                        if ("code".equals(step)) {
                            hideWaiting();
                            toast("已在浏览器打开登录页，登完回来这里等一下");
                            try {
                                Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(text));
                                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                                ctx.startActivity(i);
                            } catch (Throwable e) {
                                toast("没有可用的浏览器");
                            }
                            showWaiting(ch, "在浏览器里登录。"
                                    + "登完不用点任何按钮 —— 回到这个 App 就会自动完成"
                                    + "（它在后台每秒问一次，最多等 5 分钟）");
                            return;
                        }
                        hideWaiting();
                        authFlow = null;
                        if ("done".equals(step)) {
                            final String accId = AppState.newAccount(ch.id);
                            // 端砚：登录只给 uaa-token（体验版 1 个模型），科研那 11 个要 sk-。
                            // xdpool 在登录这一步就自动建 key，这里补上，把 sk- 拼进凭据。
                            String finalCred = value;
                            if ("shenduan".equals(ch.id)) {
                                String sk = ShenduanApi.ensureApiKey(value);
                                if (!sk.isEmpty()) finalCred = value + "; douim_sk=" + sk;
                            }
                            AppState.setAccountCred(accId, finalCred);
                            AppState.setAccountAt(accId, System.currentTimeMillis());
                            AppState.setAccountName(accId, accountLabel(value));
                            AppState.setActiveAccount(accId);
                            AppState.setLoginChannel(ch.id);
                            LogStore.add("API: " + ch.name + " 登录成功");
                            toast(ch.name + " 已登录，选个模型");
                            openDetail(ch);
                        } else {
                            toast("没登成：" + text);
                        }
                    }
                });
            }
        });
    }

    /** 从凭据 JSON 里挑一个像名字的字段做账号名 */
    private static String accountLabel(String cred) {
        if (cred == null) return "";
        String n = LoginFlows.field(cred, "nickname");
        if (n == null || n.isEmpty()) n = LoginFlows.field(cred, "user_id");
        return n == null ? "" : n;
    }

    /**
     * ticket 流程：本机起端口接回调。
     *
     * 拿到登录地址后用系统浏览器打开 —— 这类授权页经常拒 WebView
     * （它要检查真实浏览器指纹），交给系统浏览器最稳。
     */
    private void doTicket(final LoginChannels.Channel ch) {
        ticketFlow = new LoginFlows.TicketFlow();
        toast("正在准备登录…");
        ticketFlow.start(new LoginFlows.Cb() {
            public void onStep(final String step, final String text, final String value) {
                /*
                 * 回调跑在 ticket-flow 这个**后台线程**上。
                 *
                 * 这里必须先 post 回主线程再做任何 UI 动作 —— 上一版直接在这里
                 * 调 openInBrowser() 和 showWaiting()，而后者要 new Dialog()，
                 * Android 直接抛：
                 *   Can't create handler inside thread Thread-xx that has not called Looper.prepare()
                 * 用户看到的就是「点了登录，弹一句登录失败」，华为云页面还开着。
                 *
                 * 现在整个回调体都在主线程里跑，不挑哪一步。
                 */
                ui.post(new Runnable() {
                    public void run() { handleTicketStep(ch, step, text, value); }
                });
            }
        });
    }

    /** ticket 流程的每一步（主线程） */
    private void handleTicketStep(LoginChannels.Channel ch, String step, String text, String value) {
                if ("code".equals(step)) {
                    // text 是现拼出来的登录地址
                    openInBrowser(text);
                    showWaiting(ch, "在浏览器里登录，完成后这里会自动继续");
                } else if ("done".equals(step)) {
                    hideWaiting();
                    saveCred(ch, value);
                } else {
                    hideWaiting();
                    toast("登录失败：" + text);
                }
    }

    /** device 流程：显示设备码 + 轮询 */
    private void doDevice(final LoginChannels.Channel ch) {
        deviceFlow = new LoginFlows.DeviceFlow();
        toast("正在申请设备码…");
        deviceFlow.start(new LoginFlows.Cb() {
            public void onStep(String step, String text, String value) {
                if ("code".equals(step)) {
                    final String[] parts = text.split("\n");
                    ui.post(new Runnable() {
                        public void run() {
                            showDeviceCode(ch, parts[0], parts.length > 1 ? parts[1] : "");
                        }
                    });
                } else if ("done".equals(step)) {
                    ui.post(new Runnable() {
                        public void run() {
                            hideWaiting();
                            saveCred(ch, value);
                        }
                    });
                } else {
                    ui.post(new Runnable() {
                        public void run() {
                            hideWaiting();
                            toast("登录失败：" + text);
                        }
                    });
                }
            }
        });
    }

    /** 设备码提示条（浮在页面上，显示码和一个「去授权」按钮） */
    private void showDeviceCode(final LoginChannels.Channel ch, final String code, final String url) {
        Glass.Sheet s = Glass.sheet(ctx, "在浏览器里输入这个码");
        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);

        TextView big = Ui.tv(ctx);
        big.setText(code);
        big.setTextSize(30);
        Ui.bold(big);
        big.setLetterSpacing(0.18f);
        big.setTextColor(Palette.PRIMARY);
        big.setGravity(Gravity.CENTER);
        big.setPadding(0, Ui.dp(ctx, 10), 0, Ui.dp(ctx, 14));
        col.addView(big);

        TextView tip = Ui.tv(ctx);
        tip.setText("点下面打开授权页，把上面这个码输进去。\n授权完成后这个框会自动关闭。");
        tip.setTextSize(11);
        tip.setTextColor(Palette.INK_DIM);
        tip.setGravity(Gravity.CENTER);
        col.addView(tip);

        s.view(col);
        s.negative("取消", new View.OnClickListener() {
            public void onClick(View v) {
                if (deviceFlow != null) { deviceFlow.close(); deviceFlow = null; }
            }
        });
        s.positive("去授权", new View.OnClickListener() {
            public void onClick(View v) {
                if (!url.isEmpty()) openInBrowser(url);
            }
        });
        s.show();
        waitSheet = s;
        if (!url.isEmpty()) openInBrowser(url);
    }

    /** ticket 流程的等待提示 */
    private void showWaiting(LoginChannels.Channel ch, String text) {
        Glass.Sheet s = Glass.sheet(ctx, ch.name);
        TextView t = Ui.tv(ctx);
        t.setText(text);
        t.setTextSize(12);
        t.setTextColor(Palette.INK_DIM);
        s.view(t);
        s.negative("关闭", new View.OnClickListener() {
            public void onClick(View v) {
                if (ticketFlow != null) { ticketFlow.close(); ticketFlow = null; }
            }
        });
        s.show();
        waitSheet = s;
    }

    private void hideWaiting() {
        if (waitSheet != null) {
            try { waitSheet.dismiss(); } catch (Throwable ignored) { }
            waitSheet = null;
        }
    }

    /** 用系统浏览器打开（授权页常拒 WebView） */
    private void openInBrowser(String url) {
        try {
            android.content.Intent i = new android.content.Intent(
                    android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url));
            i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
        } catch (Throwable e) {
            toast("打不开浏览器：" + e);
        }
    }

    /**
     * 保存一次登录 —— **每次都新建一个账号**。
     *
     * 上一版这里调的是 setLoginCred(ch.id, ...)，那是「写到该平台最新那个账号」，
     * 所以同一个平台登第二个号等于把第一个覆盖掉，界面还显示「已登录」，
     * 用户看到的就是「不能登录多个账号」。
     *
     * 现在：先 newAccount 拿一个独立 id，再往里写凭据，然后把它设为在用账号。
     * 同一平台可以无限加，列表里一行一个，可以切换、可以删。
     */
    private void saveCred(final LoginChannels.Channel ch, String value) {
        if (value == null || value.trim().isEmpty()) { toast("没拿到凭据"); return; }
        String accId = AppState.newAccount(ch.id);
        AppState.setAccountCred(accId, value);
        AppState.setAccountAt(accId, System.currentTimeMillis());
        AppState.setAccountName(accId, guessName(ch, value, accId));
        AppState.setActiveAccount(accId);
        AppState.setLoginChannel(ch.id);
        LogStore.add("API: " + ch.name + " 登录成功（" + accId + "）");
        toast(ch.name + " 已登录，选个模型");
        openDetail(ch);
    }

    /**
     * 猜一个账号显示名。
     *
     * 凭据里的字段各家不一样，这里只认几个通用的：
     *   JSON 里有 nickname / name / userName / email 就用它；
     *   cookie 罐里没有名字，就退回「账号 N」。
     * 猜不到不是错 —— 界面会显示序号，用户自己能对上时间。
     */
    private String guessName(LoginChannels.Channel ch, String value, String accId) {
        String[] keys = {"nickname", "nickName", "name", "userName", "username", "email", "phone"};
        for (String k : keys) {
            int at = value.indexOf("\"" + k + "\"");
            if (at < 0) continue;
            int colon = value.indexOf(':', at);
            if (colon < 0) continue;
            int q1 = value.indexOf('"', colon + 1);
            if (q1 < 0 || q1 - colon > 8) continue;
            int q2 = value.indexOf('"', q1 + 1);
            if (q2 < 0) continue;
            String v = value.substring(q1 + 1, q2).trim();
            if (!v.isEmpty() && v.length() <= 40 && !v.contains("{")) return v;
        }
        int hash = accId.indexOf('#');
        return hash >= 0 ? ("账号 " + accId.substring(hash + 1)) : "账号";
    }

    /** oauth 的 code 换 token（Marvis 那套） */
    private void exchangeOauth(final LoginChannels.Channel ch, final String code) {
        new Thread(new Runnable() {
            public void run() {
                /*
                 * 回调地址换成 token：GET 那个固定 redirect，带 login_type=QC&code=xxx
                 * 成功是 302 + Set-Cookie，里面带 openid / accesstoken。
                 * 必须 followRedirect=false —— 跟过去会落到「正在完成」页面并丢掉 cookie。
                 */
                String url = "https://yybadaccess.3g.qq.com/marvis_client_login/marvis_oauth"
                        + "?login_type=QC&code=" + LoginFlows.enc(code);
                java.util.Map<String, String> h = new java.util.LinkedHashMap<String, String>();
                h.put("User-Agent", "AsyncOpenAI/Python 2.32.0");
                h.put("Accept", "text/html,application/xhtml+xml,application/json;q=0.9,*/*;q=0.8");
                h.put("Ual-Access-MarvisExt", "1");
                final java.util.Map<String, String> jar = fetchSetCookies(url, h);
                ui.post(new Runnable() {
                    public void run() {
                        String openid = jar.get("openid");
                        String token = jar.get("accesstoken");
                        if (token == null) token = jar.get("access_token");
                        if (token == null || token.isEmpty()) {
                            toast("授权过了，但没换到 token（可能被拒）");
                            LogStore.add("API: " + ch.name + " 换 token 失败，set-cookie=" + jar.keySet());
                            return;
                        }
                        String v = (openid == null ? "" : openid) + "|" + token;
                        saveCred(ch, v);
                    }
                });
            }
        }, "oauth-exchange").start();
    }

    /** 发一次请求，把 Set-Cookie 收成 map */
    private java.util.Map<String, String> fetchSetCookies(String url, java.util.Map<String, String> headers) {
        java.util.Map<String, String> jar = new java.util.LinkedHashMap<String, String>();
        java.net.HttpURLConnection c = null;
        try {
            c = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
            c.setConnectTimeout(15000);
            c.setReadTimeout(25000);
            c.setInstanceFollowRedirects(false);
            for (java.util.Map.Entry<String, String> e : headers.entrySet()) {
                c.setRequestProperty(e.getKey(), e.getValue());
            }
            c.getResponseCode();
            java.util.Map<String, java.util.List<String>> h = c.getHeaderFields();
            for (java.util.Map.Entry<String, java.util.List<String>> e : h.entrySet()) {
                if (e.getKey() == null || !"set-cookie".equalsIgnoreCase(e.getKey())) continue;
                for (String raw : e.getValue()) {
                    if (raw == null) continue;
                    int semi = raw.indexOf(';');
                    String head = (semi >= 0 ? raw.substring(0, semi) : raw).trim();
                    int at = head.indexOf('=');
                    if (at > 0) jar.put(head.substring(0, at), head.substring(at + 1));
                }
            }
        } catch (Throwable ignored) {
        } finally {
            if (c != null) try { c.disconnect(); } catch (Throwable ignored) { }
        }
        return jar;
    }

    // ================================================================ 详情层

    /** 登录通道的详情页：拉模型列表 → 选一个 → 保存并用作代聊模型 */
    private void openDetail(final LoginChannels.Channel ch) {
        detailBox.removeAllViews();
        listBox.setVisibility(View.GONE);
        detailBox.setVisibility(View.VISIBLE);

        LinearLayout head = new LinearLayout(ctx);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);

        TextView back = Ui.tv(ctx);
        back.setText("‹ 全部");
        back.setTextSize(13);
        Ui.font(back);
        back.setTextColor(Palette.PRIMARY);
        back.setPadding(0, Ui.dp(ctx, 6), Ui.dp(ctx, 10), Ui.dp(ctx, 6));
        back.setClickable(true);
        back.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { backToList(); }
        });
        head.addView(back);

        TextView nm = Ui.tv(ctx);
        nm.setText(ch.name);
        nm.setTextSize(Palette.T_PAGE - 4);
        Ui.bold(nm);
        nm.setTextColor(Palette.INK);
        head.addView(nm, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        detailBox.addView(head);

        detailBox.addView(line("已登录 · " + ch.org, Palette.OK, 10));
        if (!ch.note.isEmpty()) detailBox.addView(line(ch.note, Palette.INK_FAINT, 10));

        LinearLayout c2 = card("模型", detailBox);
        c2.addView(line("登进来能用的模型从平台那边拉；拉不到就手动填一个",
                Palette.INK_FAINT, 10));

        final String[] picked = new String[]{AppState.loginModel()};
        final LinearLayout modelBox = new LinearLayout(ctx);
        modelBox.setOrientation(LinearLayout.VERTICAL);
        c2.addView(modelBox);

        final EditText manual = HudKit.input(ctx, "模型名（拉不到列表时手填）", 1, true);
        manual.setText(picked[0] == null ? "" : picked[0]);
        manual.setSingleLine(true);
        c2.addView(underPad(manual));

        LinearLayout acts = new LinearLayout(ctx);
        acts.setOrientation(LinearLayout.HORIZONTAL);
        acts.setPadding(Ui.dp(ctx, 2), Ui.dp(ctx, 8), Ui.dp(ctx, 2), Ui.dp(ctx, 2));
        acts.addView(HudKit.action(ctx, "拉模型列表", false,
                new View.OnClickListener() {
                    public void onClick(View v) {
                        pullModels(ch, modelBox, picked, manual);
                    }
                }), Ui.weight(1));
        acts.addView(Ui.space(ctx, 7));
        acts.addView(HudKit.action(ctx, "测试", false,
                new View.OnClickListener() {
                    public void onClick(View v) { test(ch, picked, manual); }
                }), Ui.weight(1));
        c2.addView(underPad(acts));

        // 超级麦吉：内置 WebView 直接进项目页取凭据（不是首页，也不是系统浏览器）
        if ("magicrew".equals(ch.id)) {
            LinearLayout openRow = new LinearLayout(ctx);
            openRow.setOrientation(LinearLayout.HORIZONTAL);
            openRow.setPadding(Ui.dp(ctx, 2), Ui.dp(ctx, 2), Ui.dp(ctx, 2), Ui.dp(ctx, 2));
            openRow.addView(HudKit.action(ctx, "点击进入超级麦吉取凭据", false,
                    new View.OnClickListener() {
                        public void onClick(View v) {
                            // 算项目页 URL 要走网络（服务端 projects/queries），放后台线程
                            toast("正在打开超级麦吉…");
                            new Thread(new Runnable() {
                                public void run() {
                                    String cred = AppState.loginCred(ch.id);
                                    String url = MagicSocketClient.projectPageUrl(cred);
                                    if (url.isEmpty()) url = ch.urlForLogin();  // 没凭据就回首页登录
                                    final String open = url;
                                    ui.post(new Runnable() {
                                        public void run() {
                                            // 复用 LoginRunner 的内置 WebView + 取凭据回传通道
                                            if (!(ctx instanceof android.app.Activity)) {
                                                toast("登录需要在 App 里进行");
                                                return;
                                            }
                                            runner = new LoginRunner((android.app.Activity) ctx, ch);
                                            runner.openUrl = open;   // 直接进项目页
                                            runner.start(new LoginRunner.Done() {
                                                public void onDone(boolean ok, String value, String reason) {
                                                    if (!ok) { toast("没登成：" + reason); return; }
                                                    AppState.setLoginCred(ch.id, value);
                                                    AppState.setLoginAt(ch.id, System.currentTimeMillis());
                                                    AppState.setLoginChannel(ch.id);
                                                    LogStore.add("API: " + ch.name + " 取凭据成功（项目页）");
                                                    toast(ch.name + " 凭据已更新");
                                                    openDetail(ch);
                                                }
                                            });
                                        }
                                    });
                                }
                            }, "api-open-magic-project").start();
                        }
                    }), Ui.weight(1));
            c2.addView(underPad(openRow));
        }

        LinearLayout save = new LinearLayout(ctx);
        save.setOrientation(LinearLayout.HORIZONTAL);
        save.setPadding(Ui.dp(ctx, 2), Ui.dp(ctx, 10), Ui.dp(ctx, 2), 0);
        save.addView(HudKit.action(ctx, "保存并使用", true,
                new View.OnClickListener() {
                    public void onClick(View v) {
                        /*
                         * 优先用刚点中的那个（picked），手填框只作兜底。
                         *
                         * 反过来的话，用户点了列表里的模型、框里还留着旧名字，
                         * 保存下来的就是旧模型 —— 那正是「选了不变」的由来。
                         * 现在两边同步，但顺序仍以点击为准。
                         */
                        String m = picked[0] == null ? "" : picked[0].trim();
                        if (m.isEmpty()) m = manual.getText().toString().trim();
                        if (m.isEmpty()) { toast("先选或填一个模型"); return; }
                        AppState.setLoginModel(m);
                        AppState.setLoginChannel(ch.id);
                        LogStore.add("API: 登录通道 " + ch.name + " · " + m);
                        toast("已保存");
                        /*
                         * 选了登录通道 = 要用外部 API，直接切过去。
                         *
                         * 以前这里是 `if (useDsh()) confirmSwitch()` —— 弹一个
                         * 「现在就用它？」的二次确认，默认路径是「先不切」。
                         * 用户点完保存、看到「已保存」，后端其实还是 dsh，
                         * ApiBrain.shouldRun() 第一行就 return false。
                         * 日志里能看到的证据：一切正常，唯独没有 AI:/TX:，
                         * 而且带着 PORT(8791) 前缀（只有 dsh 模式才开本地端口）。
                         */
                        switchToExternalApi();
                        backToList();
                        ApiBrain.refresh();
                    }
                }), Ui.weight(1));
        detailBox.addView(save);
    }

    private void backToList() {
        detailBox.setVisibility(View.GONE);
        listBox.setVisibility(View.VISIBLE);
        buildList();
        if (root.getParent() instanceof View) {
            ((View) root.getParent()).scrollTo(0, 0);
        }
    }

    // ================================================================ 动作

    /** 拉这个登录通道的模型列表 */
    private void pullModels(final LoginChannels.Channel ch,
                            final LinearLayout modelBox,
                            final String[] picked,
                            final EditText manual) {
        toast("正在拉模型列表…");
        new Thread(new Runnable() {
            public void run() {
                /*
                 * 不能统一打 {base}/models。
                 *
                 * 各家模型表根本不在同一个地址：端砚在 tokenplan、WorkBuddy 在
                 * 企业模型表、Cline 在 /api/v1/models，而 TRAE / Qoder / 豆包
                 * 这些压根没有列表接口 —— 它们的模型是写在客户端里的。
                 * modelsFor 负责按通道分流，接口不给就退回包里的内置表。
                 */
                /*
                 * 凭据必须取**这个通道自己的**，不是全局当前账号。
                 *
                 * 上一版传的是 `AppState.accountCred(AppState.activeAccount())`，
                 * 也就是「正在代聊的那个账号」的凭据。只要用户切过一次平台，
                 * 这里的 activeAccount 就指向别家 —— 拿 A 家的 cookie 去打
                 * B 家的模型接口，必然 401/HTML，然后静默退回内置表。
                 * 用户看到的是「拉不到」，实际上请求根本没带对身份。
                 *
                 * 现在：这个通道有账号就用它最新那个；一个账号都没有才退回
                 * 全局当前账号（那种情况本来也只能这样）。
                 */
                final LoginChannels.Channel chFinal = ch;
                String own = AppState.loginCred(chFinal.id);
                if (own == null || own.isEmpty()) own = AppState.accountCred(AppState.activeAccount());
                final List<ApiCatalog.Model> ms = ApiClient.modelsFor(chFinal, own);
                ui.post(new Runnable() {
                    public void run() {
                        if (ms.isEmpty()) {
                            // 失败原因已经由 ApiClient 写进日志（HTTP 码 / 业务码 / 原始 body），
                            // 这里也记一条，日志页能直接看到「这次拉列表返回 0 条」。
                            LogStore.add("API: " + ch.name + " 拉模型列表返回 0 条（详见上方原始响应日志）");
                            toast("没拉到列表，手动填模型名（原因见日志页）");
                            return;
                        }
                        renderModels(modelBox, ms, picked, manual);
                        toast("拉到 " + ms.size() + " 个模型");
                        LogStore.add("API: " + ch.name + " 模型列表 " + ms.size() + " 个");
                    }
                });
            }
        }, "api-login-models").start();
    }

    /** 用登录凭据试一句 */
    private void test(final LoginChannels.Channel ch,
                      final String[] picked, final EditText manual) {
        String m = manual.getText().toString().trim();
        if (m.isEmpty()) m = picked[0] == null ? "" : picked[0];
        if (m.isEmpty()) { toast("先选或填一个模型"); return; }
        final String model = m;
        toast("正在问一句试试…");
        final long t0 = System.currentTimeMillis();
        new Thread(new Runnable() {
            public void run() {
                ApiClient.Req r = new ApiClient.Req();
                r.base = baseOfChat(ch.chatUrl);
                r.model = model;
                r.wire = ch.wire;
                r.loginCred = AppState.loginCred(ch.id);
                r.loginId = ch.id;
                if (ch.ua != null && !ch.ua.isEmpty()) {
                    r.headers.add(new String[]{"User-Agent", ch.ua});
                }
                for (String[] h : ch.headers) r.headers.add(h);
                r.system = "";
                r.user = "只回两个字：可用";
                r.maxTokens = 24;
                r.temperature = 0;
                r.timeoutMs = 45000;
                // 端砚的网页/科研两条路都不是标准 OpenAI，通用 ApiClient 只会 404。
                // ApiBrain 发消息时特判了，测试按钮漏了 —— 补上。
                final ApiClient.Res res;
                if ("shenduan".equals(ch.id)) {
                    ShenduanApi.Result sr = ShenduanApi.chat(r.loginCred, model, "", r.user);
                    ApiClient.Res wrap = new ApiClient.Res();
                    wrap.ok = sr.ok;
                    wrap.text = sr.text;
                    wrap.error = sr.error;
                    wrap.ms = System.currentTimeMillis() - t0;
                    res = wrap;
                } else {
                    res = ApiClient.chat(r);
                }
                ui.post(new Runnable() {
                    public void run() {
                        if (res.ok) {
                            String t = res.text.replace('\n', ' ').trim();
                            if (t.length() > 60) t = t.substring(0, 60) + "…";
                            toast("通 · " + (res.ms / 1000.0) + "s · " + t);
                            LogStore.add("API: " + ch.name + " 测试通过：" + t);
                        } else {
                            toast("不通 · " + res.error);
                            LogStore.add("API: " + ch.name + " 测试失败：" + res.error);
                        }
                    }
                });
            }
        }, "api-login-test").start();
    }

    /**
     * 把代聊后端切到「外部 API」并立刻生效。
     *
     * 只改一个开关：useDsh=false。
     *
     * 这是整条链上唯一的分歧点 —— ApiBrain.shouldRun() 第一行就是
     * `if (AppState.useDsh()) return false;`，别的条件（登录态、通道、
     * 模型名）都在它后面。所以「测试通过 + 已保存」之后没反应，
     * 原因往往只有一个：这个开关没动过。
     *
     * 刻意不关本地接口（以前关过，后来改回来了）：插件要靠 /config
     * 读到 useDsh=false 才知道「这条不归我」，端口一关它读不到配置，
     * 会按默认自己再回一条，于是两边打架。端口只 bind 127.0.0.1。
     *
     * 也不重启 App：AutoReply 只管把消息投进收件箱，真正回消息的是
     * ApiBrain，它每轮都重新读配置，refresh() 一下就活过来了。
     */
    private void switchToExternalApi() {
        if (!AppState.useDsh()) return;
        AppState.setUseDsh(false);
        LogStore.add("Setting: [代聊后端] → 外部 API");
        LogStore.add("AI: 后端已切到外部 API，代聊状态 " + ApiBrain.whyNotRun());
    }

    /** 保存后问一句要不要切后端 */
    private void confirmSwitch() {
        final Glass.Sheet s = Glass.sheet(ctx, "现在就用它？");
        TextView t = Ui.tv(ctx);
        t.setText("切过去之后代聊不再走本机 dsh，改成直接问这个模型。\n切换会让应用退出，重开就生效。");
        t.setTextSize(12);
        t.setTextColor(Palette.INK_DIM);
        s.view(t);
        s.negative("先不切", new View.OnClickListener() {
            public void onClick(View v) { backToList(); }
        });
        s.positive("切换并退出", new View.OnClickListener() {
            public void onClick(View v) {
                AppState.setUseDsh(false);
                LogStore.add("Setting: [代聊后端] → 外部 API");
                toast("已切换，应用即将退出");
                new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
                    public void run() {
                        Stats.flush(true);
                        android.os.Process.killProcess(android.os.Process.myPid());
                    }
                }, 700L);
            }
        });
        s.show();
    }

    // ================================================================ 模型行

    private void renderModels(final LinearLayout box,
                              final List<ApiCatalog.Model> models,
                              final String[] picked,
                              final EditText manual) {
        box.removeAllViews();
        if (models.isEmpty()) {
            box.addView(line("还没有模型。点「拉模型列表」，或手填一个。",
                    Palette.INK_FAINT, 10));
            return;
        }
        /*
         * 单选不是多选 —— 这里必须「整列」一起更新。
         *
         * 之前每行只改自己那个勾（注释还写着「只改这一行，不整列重画」），
         * 结果点第二个模型时第一个的勾不会消失，屏幕上好几个 ✓ 同时亮着，
         * 看起来像多选。实际 picked[0] 一直只存一个值。
         * 用户看到的就是「选了模型之后他没变 / 为什么可以多选模型」。
         *
         * 现在把「刷新所有行」的钩子挂到行上，点谁都会让别的行灭掉。
         */
        final List<View> rows = new ArrayList<View>();
        final List<TextView> ticks = new ArrayList<TextView>();
        final List<TextView> names = new ArrayList<TextView>();
        int shown = 0;
        for (int i = 0; i < models.size(); i++) {
            final ApiCatalog.Model m = models.get(i);
            box.addView(modelRow(m, m.id.equals(picked[0]), picked, rows, ticks, names, manual));
            shown++;
            if (shown >= 24) break;
        }
        if (models.size() > shown) {
            final int rest = models.size() - shown;
            TextView more = Ui.tv(ctx);
            more.setText("还有 " + rest + " 个（点这里展开）");
            more.setTextSize(11);
            more.setTextColor(Palette.PRIMARY);
            more.setPadding(Ui.dp(ctx, 14), Ui.dp(ctx, 10), 0, Ui.dp(ctx, 8));
            more.setClickable(true);
            final int from = shown;
            more.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    box.removeView(more);
                    for (int i = from; i < models.size(); i++) {
                        ApiCatalog.Model m = models.get(i);
                        box.addView(modelRow(m, m.id.equals(picked[0]), picked, rows, ticks, names, manual));
                    }
                }
            });
            box.addView(more);
        }
    }

    /** 一行模型：名字 + id/能力，右侧一个勾（单选：点谁只有谁亮） */
    private View modelRow(final ApiCatalog.Model m, boolean sel, final String[] picked,
                          final List<View> rows, final List<TextView> ticks,
                          final List<TextView> names, final EditText manual) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(ctx, 14), Ui.dp(ctx, 9), Ui.dp(ctx, 12), Ui.dp(ctx, 9));

        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);
        row.addView(col, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView n = Ui.tv(ctx);
        n.setText(m.name == null || m.name.isEmpty() ? m.id : m.name);
        n.setTextSize(13);
        Ui.font(n);
        n.setTextColor(sel ? Palette.PRIMARY : Palette.INK);
        col.addView(n);

        TextView d = Ui.tv(ctx);
        StringBuilder sb = new StringBuilder(m.id);
        if (m.ctx > 0) sb.append(" · ").append(m.ctx / 1000).append("K");
        if (m.vision) sb.append(" · 能看图");
        d.setText(sb.toString());
        d.setTextSize(9);
        d.setTextColor(Palette.INK_FAINT);
        col.addView(d);

        final TextView tick = Ui.tv(ctx);
        tick.setText(sel ? "✓" : "");
        tick.setTextSize(15);
        Ui.bold(tick);
        tick.setTextColor(Palette.PRIMARY);
        row.addView(tick);

        // 把自己登记进这一列，供点击时统一刷新
        rows.add(row);
        ticks.add(tick);
        names.add(n);
        final int myIndex = rows.size() - 1;

        row.setClickable(true);
        row.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                picked[0] = m.id;
                /*
                 * 手填框必须跟着变。
                 *
                 * 「保存并使用」读的是手填框的值，框里非空就忽略 picked
                 * （那本来是给「列表拉不到、手动输入」用的兜底）。
                 * 但用户点了列表里的模型，框里还留着上一次的名字，
                 * 于是保存下来的永远是旧模型 —— 用户看到的就是
                 * 「为什么我选了模型之后他不会变」。
                 */
                if (manual != null) manual.setText(m.id);
                /*
                 * 单选：点谁、只有谁亮。
                 *
                 * 不整列重画（那会把展开出来的行收回去、位置也会跳），
                 * 只遍历已有的行改勾选状态 —— 视觉一致，又不会动布局。
                 */
                for (int i = 0; i < ticks.size(); i++) {
                    boolean on = (i == myIndex);
                    TextView t2 = ticks.get(i);
                    if (t2 != null) t2.setText(on ? "✓" : "");
                    TextView n2 = names.get(i);
                    if (n2 != null) n2.setTextColor(on ? Palette.PRIMARY : Palette.INK);
                }
            }
        });
        Press.bindTint(row);
        return row;
    }

    // ================================================================ 返回键

    boolean loginOpen() {
        if (shenduan != null && shenduan.isOpen()) return true;
        return runner != null && runner.isOpen();
    }

    /** 返回键：登录页直接关（没有「网页后退」这一层） */
    boolean loginBack() {
        if (shenduan != null && shenduan.isOpen()) return shenduan.back();
        return runner != null && runner.back();
    }

    // ================================================================ 小件

    /** 聊天地址去掉最后一段，得到 base */
    /**
     * 从通道表里的 chatUrl 推出 ApiClient 要的 base。
     *
     * 这里踩过一次，404 就是它造成的，记录清楚：
     *
     * `chatUrl` 存的是**完整的对话端点**，例如
     *   https://copilot.tencent.com/v2/chat/completions
     * 而 `ApiClient.chat()` 会自己在 base 后面拼 `/chat/completions`。
     *
     * 旧实现只砍掉最后一段路径，于是
     *   .../v2/chat/completions  →  .../v2/chat
     * 再拼一次就变成
     *   .../v2/chat/chat/completions   ← 服务端 404 Route Not Found
     *
     * 正确做法是砍掉**两段**（`chat/completions`），得到 `.../v2`。
     * 另外两种 wire 同理：`/messages` 要退到 `.../v1`，`/responses` 也是。
     * 所以这里改成按「已知的端点尾巴」从长到短匹配，命中就切掉整条尾巴。
     */
    /** 聊天地址 → base。规则统一在 {@link ApiClient#baseOf}，这里只做委托。 */
    private static String baseOfChat(String chatUrl) {
        return ApiClient.baseOf(chatUrl);
    }

    private LoginChannels.Channel currentChannel() {
        String id = AppState.loginChannel();
        return id == null || id.isEmpty() ? null : LoginChannels.byId(id);
    }

    private static boolean isEmpty(String s) {
        return s == null || s.trim().isEmpty();
    }

    private LinearLayout card(String title, LinearLayout parent) {
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(Glass.drawable(ctx, Glass.CARD, false, box));
        box.setPadding(Ui.dp(ctx, 2), Ui.dp(ctx, 2), Ui.dp(ctx, 2), Ui.dp(ctx, 2));
        if (title != null) {
            TextView h = Ui.tv(ctx);
            h.setText(title);
            h.setTextSize(10);
            h.setLetterSpacing(0.08f);
            Ui.bold(h);
            h.setTextColor(Palette.INK_FAINT);
            h.setPadding(Ui.dp(ctx, 14), Ui.dp(ctx, 10), Ui.dp(ctx, 12), Ui.dp(ctx, 2));
            box.addView(h);
        }
        LinearLayout.LayoutParams lp = Ui.lp();
        lp.topMargin = Ui.dp(ctx, 9);
        parent.addView(box, lp);
        return box;
    }

    private View underPad(View v) {
        LinearLayout w = new LinearLayout(ctx);
        w.setOrientation(LinearLayout.VERTICAL);
        w.setPadding(Ui.dp(ctx, 14), 0, Ui.dp(ctx, 12), Ui.dp(ctx, 9));
        w.addView(v, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
        return w;
    }

    private TextView kv(String k, String v) {
        TextView t = Ui.tv(ctx);
        t.setText(k + "   " + (v == null || v.isEmpty() ? "—" : v));
        t.setTextSize(11);
        Ui.font(t);
        t.setTextColor(Palette.INK_DIM);
        t.setPadding(Ui.dp(ctx, 14), Ui.dp(ctx, 5), Ui.dp(ctx, 12), Ui.dp(ctx, 5));
        return t;
    }

    private TextView line(String s, int color, int size) {
        TextView t = Ui.tv(ctx);
        t.setText(s);
        t.setTextSize(size);
        Ui.font(t);
        t.setTextColor(color);
        t.setPadding(Ui.dp(ctx, 14), Ui.dp(ctx, 6), Ui.dp(ctx, 12), Ui.dp(ctx, 6));
        return t;
    }

    private void toast(String s) {
        Toast.makeText(ctx, s, Toast.LENGTH_SHORT).show();
    }
}
