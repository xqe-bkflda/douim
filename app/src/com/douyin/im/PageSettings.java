package com.douyin.im;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/**
 * 设置页 —— 横向导航 + 分组内容（第五版）。
 *
 * 用户要的是「横着的有导航栏那种」：顶部一排标签横着排，
 * 点哪个下面换哪组内容，一次只显示一组。
 *
 *   设置
 *   [ 代聊 | 运行 | 数据 | 关于 ]   ← 横向导航，等分铺满，不可滑动
 *
 *   （只显示选中那一组的卡片）
 *
 * 好处：页面永远只有一组长，不会长长一列；切组点一下就到，不用滑。
 *
 * 视觉全部用项目自带的液态玻璃（Glass）：导航 NAV、选中格 NAV_TAB、
 * 内容卡 CARD、输入框 FIELD、按钮 PILL_PRIMARY / PILL_GHOST。
 * 之前自绘的 HUD 切角框已全部删除。
 */
public class PageSettings extends ScrollView {

    private final MainActivity host;

    // API 页已删：平台/模型入口挪到「代聊 → 后端 → 箭头展开」面板里
    private static final String[] TAB_NAMES = {"代聊", "运行", "数据", "关于"};

    /** 顶部横向导航（Segment 自己管高亮和滑块） */
    private Segment nav;
    private final LinearLayout[] panels = new LinearLayout[TAB_NAMES.length];

    /** 依赖实时状态的那行（存档大小） */
    private TextView liveArchive;
    /** 媒体缓存占用那行小字 */
    private TextView liveMedia;

    /** 后端详情展开面板（dsh 备用 API / 外部 API 平台） */
    private LinearLayout backendDetail;
    /** 后端模式滑块 */
    private Segment backendSeg;
    /** 积分汇总那行（在展开面板内） */
    private TextView creditsText;
    /** 展开面板里的外部平台入口（复用 PageApi，已过滤四个平台） */
    private PageApi detailApi;
    /** 赞助卡（点「不再显示」后整张藏掉） */
    private Card sponsorCard;

    public PageSettings(MainActivity h) {
        super(h);
        host = h;
        setBackgroundColor(Palette.PAGE);
        setFillViewport(true);
        setVerticalScrollBarEnabled(false);

        LinearLayout root = new LinearLayout(h);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(Ui.dp(h, 14), Ui.statusBar(h) + Ui.dp(h, 10),
                Ui.dp(h, 14), Ui.dp(h, 34));
        addView(root);

        buildHeader(root);
        buildNav(root);

        LinearLayout contentBox = new LinearLayout(h);
        contentBox.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams cp = Ui.lp();
        cp.topMargin = Ui.dp(h, 10);
        root.addView(contentBox, cp);

        /* 五组一次性建好，切换只改可见性 —— 切回来时输入框里没保存的字还在。 */
        for (int i = 0; i < panels.length; i++) {
            panels[i] = new LinearLayout(h);
            panels[i].setOrientation(LinearLayout.VERTICAL);
            panels[i].setVisibility(i == 0 ? VISIBLE : GONE);
            contentBox.addView(panels[i], Ui.lp());
        }

        buildChat(panels[0]);
        buildRun(panels[1]);
        buildData(panels[2]);
        buildAbout(panels[3]);

        selectTab(0);
    }

    // ================================================================ 头部

    private void buildHeader(LinearLayout root) {
        LinearLayout head = new LinearLayout(host);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout col = new LinearLayout(host);
        col.setOrientation(LinearLayout.VERTICAL);
        head.addView(col, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView t = Ui.tv(host);
        t.setText("设置");
        t.setTextSize(Palette.T_PAGE);
        Ui.bold(t);
        t.setLetterSpacing(0f);
        t.setTextColor(Palette.INK);
        t.setIncludeFontPadding(false);
        col.addView(t);

        TextView sub = Ui.tv(host);
        /*
         * 第 4 条：这里原来写「点上面一排切换」，改成显示当前代聊模式。
         * 用户一眼就能看出现在跑的是外部 API 还是本机 dsh，不用进页面翻。
         */
        sub.setText(AppState.useDsh() ? "DSH 模式" : "外部 API 模式");
        sub.setTextSize(Palette.T_TINY);
        sub.setTextColor(Palette.INK_FAINT);
        sub.setIncludeFontPadding(false);
        sub.setPadding(0, Ui.dp(host, 2), 0, 0);
        col.addView(sub);

        root.addView(head, Ui.lp());
    }

    // ================================================================ 横向导航

    /**
     * 顶部横向导航条。
     *
     * 底用 Glass.NAV、选中格用 Glass.NAV_TAB —— 和主界面底部胶囊同一套玻璃，
     * 切过来不会觉得是两个 App。
     *
     */
    private void buildNav(LinearLayout root) {
        /*
         * 顶部横向导航 = 一个 Segment。
         *
         * 旧版是「等分平铺四个 Button，选中的那个自己换背景 + 换字色」。
         * 问题：切换时高亮是硬跳的，而且四个 Button 之间靠 leftMargin 分隔，
         * 切换那一瞬间能看到一块颜色先亮、文字后变。现在用 Segment：
         * 一块种子色滑块 250ms 滑过去，文字颜色同步过渡。
         */
        nav = new Segment(host, TAB_NAMES);
        LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(host, 36));
        np.topMargin = Ui.dp(host, 12);
        root.addView(nav, np);
        nav.onChange(new Runnable() {
            public void run() { selectTab(nav.selected()); }
        });
    }

    /** 切换分组：改可见性 + 同步导航高亮。 */
    private void selectTab(int idx) {
        if (idx < 0 || idx >= panels.length) return;
        for (int i = 0; i < panels.length; i++) {
            panels[i].setVisibility(i == idx ? VISIBLE : GONE);
        }
        if (nav != null && nav.selected() != idx) nav.select(idx, true);
        scrollTo(0, 0);
        refreshLive();
    }

    // ================================================================ 组 1 代聊

    private void buildChat(LinearLayout p) {
        /*
         * 第 7 条：「只回 @ 我的」这一项从界面上删掉了。
         *
         * 查过真实过滤逻辑（AutoReply 里那句 `keep = at || ctype == 1 || cmdish`）：
         * 群聊一直是「只有 @ 我才保留」，本来就写死在代码里，
         * 那个开关只是往插件下发一个配置值、App 自己从没用它判断过。
         * 所以这里不需要重置任何状态 —— 删掉入口即可，行为不变。
         */
        // ---- 后端卡：Segment 滑块切模式，大箭头展开详情
        Card c1 = new Card(p, "后端", true);
        backendSeg = new Segment(host, new String[]{"外部 API", "用 dsh"});
        backendSeg.select(AppState.useDsh() ? 1 : 0, false);
        backendSeg.onChange(new Runnable() {
            public void run() { switchBackend(backendSeg.selected() == 1); }
        });
        c1.under(wrapPadFull(backendSeg));

        TextView arrow = Ui.tv(host);
        arrow.setText("展开 ▾");
        arrow.setTextSize(15);
        Ui.bold(arrow);
        arrow.setTextColor(Palette.PRIMARY);
        arrow.setGravity(Gravity.CENTER);
        arrow.setPadding(Ui.dp(host, 12), Ui.dp(host, 14), Ui.dp(host, 12), Ui.dp(host, 14));
        arrow.setClickable(true);
        arrow.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                boolean show = backendDetail.getVisibility() != VISIBLE;
                backendDetail.setVisibility(show ? VISIBLE : GONE);
                arrow.setText(show ? "收起 ▴" : "展开 ▾");
                if (show) {
                    buildBackendDetail();
                    autoRefreshCredits();
                }
            }
        });
        c1.under(wrapPadFull(arrow));

        // 积分块已并入展开面板，见 buildBackendDetail()

        backendDetail = new LinearLayout(host);
        backendDetail.setOrientation(LinearLayout.VERTICAL);
        backendDetail.setVisibility(GONE);
        c1.under(backendDetail);
        buildBackendDetail();

        Card c2 = new Card(p, "行为", false);
        c2.put("代聊", "关掉就不自动回任何消息",
                toggle(AppState.autoReply(), new Runnable() {
                    public void run() {
                        boolean now = !AppState.autoReply();
                        AppState.setAutoReply(now);
                        LogStore.add("Setting: [代聊] → " + (now ? "开" : "关"));
                        ApiBrain.refresh();
                        toast(now ? "代聊已开" : "代聊已关，AI 不再自动回");
                    }
                }));
        c2.line();
        c2.put("智能限速", "按群节律限速；关掉 = 秒回",
                toggle(AppState.slowPoll(), new Runnable() {
                    public void run() {
                        boolean now = !AppState.slowPoll();
                        AppState.setSlowPoll(now);
                        LogStore.add("Setting: [智能限速] → " + (now ? "开" : "关"));
                        toast(now ? "按节律限速" : "秒回 + 快速抓撤回");
                    }
                }));
        c2.line();
        c2.put("分段回复", "可以用 [fd] 拆成几条发",
                toggle(AppState.fdSplit(), new Runnable() {
                    public void run() {
                        boolean now = !AppState.fdSplit();
                        AppState.setFdSplit(now);
                        LogStore.add("Setting: [分段回复] → " + (now ? "开" : "关"));
                    }
                }));

        c2.line();
        c2.put("蓝字回复", "AI 回复发成蓝色气泡",
                toggle(AppState.blueReply(), new Runnable() {
                    public void run() {
                        boolean now = !AppState.blueReply();
                        AppState.setBlueReply(now);
                        LogStore.add("Setting: [蓝字回复] → " + (now ? "开" : "关"));
                    }
                }));
        c2.line();
        /*
         * 第 3 条：把「读到通知就拉」从运行页挪到代聊页的行为组。
         *
         * 同时按用户要求：打开这个开关的那一刻才去申请通知使用权 ——
         * 不再单独摆一个「通知使用权」按钮让人自己找。
         * 如果系统还没给权限，开关打开后立刻跳授权页。
         */
        c2.put("读通知", "抖音一推通知就去拉那个会话，平时完全不请求",
                toggle(AppState.notifWatch(), new Runnable() {
                    public void run() {
                        boolean now = !AppState.notifWatch();
                        AppState.setNotifWatch(now);
                        LogStore.add("Setting: [读通知] → " + (now ? "开" : "关"));
                        if (now) {
                            if (!notifAccess()) {
                                toast("去给「通知使用权」");
                                openNotifAccess();
                            } else {
                                toast("已开，收到通知就拉消息");
                            }
                        } else {
                            toast("已关，只靠轮询");
                        }
                    }
                }));

        Card c3 = new Card(p, "提示词", false);
        /*
         * 第 4、5 条：这里只填「AI 人设」，聊天记录/时间/@/卡片协议
         * 全部由引擎自己拼，不再让用户维护。
         */
        TextView tip = Ui.tv(host);
        tip.setText("填写ai人设提示词");
        tip.setTextSize(Palette.T_CAPTION);
        tip.setTextColor(Ui.INK_FAINT);
        c3.under(tip);
        final EditText prompt = HudKit.input(host, "例如：你是一个话很少的人，回消息不超过十个字", 5, false);
        prompt.setText(AppState.promptAll());
        c3.under(prompt);
        c3.actions(
                HudKit.action(host, "保存", true, new View.OnClickListener() {
                    public void onClick(View v) {
                        String t = prompt.getText().toString().trim();
                        if (t.isEmpty()) { toast("空的，没保存"); return; }
                        AppState.setPromptAll(t);
                        toast("已保存");
                        LogStore.add("Setting: [提示词] 已更新");
                    }
                }),
                HudKit.action(host, "恢复默认", false, new View.OnClickListener() {
                    public void onClick(View v) {
                        AppState.setPromptAll("");
                        prompt.setText(AppState.promptAll());
                        toast("已恢复默认");
                    }
                }));

        Card c4 = new Card(p, "响应范围", false);
        final EditText white = HudKit.input(host, "白名单 cid，换行分隔", 2, true);
        white.setText(AppState.whitelistRaw());
        c4.under(white);
        final EditText black = HudKit.input(host, "黑名单 cid，换行分隔", 2, true);
        black.setText(AppState.blacklistRaw());
        c4.under(black);
        final EditText ctx = HudKit.input(host, "上下文条数", 1, true);
        ctx.setText(String.valueOf(AppState.contextSize()));
        // dsh 模式下上下文条数由 DSH 自己决定，这里只对外边 API 模式显示
        final View ctxWrap = c4.under(ctx);
        ctxWrap.setVisibility(AppState.useDsh() ? View.GONE : View.VISIBLE);
        c4.actions(
                HudKit.action(host, "保存范围", true, new View.OnClickListener() {
                    public void onClick(View v) {
                        AppState.setWhitelistRaw(white.getText().toString());
                        AppState.setBlacklistRaw(black.getText().toString());
                        try {
                            AppState.setContextSize(
                                    Integer.parseInt(ctx.getText().toString().trim()));
                        } catch (Exception ignored) { }
                        toast("已保存");
                    }
                }),
                HudKit.action(host, "全清空", false, new View.OnClickListener() {
                    public void onClick(View v) {
                        white.setText("");
                        black.setText("");
                        AppState.setWhitelistRaw("");
                        AppState.setBlacklistRaw("");
                        toast("已清空");
                    }
                }));
    }

    // ================================================================ 组 2 API

    // ================================================================ 组 3 运行

    private void buildRun(LinearLayout p) {
        /*
         * 第 3 条：这里原来有三个按钮（电池白名单 / 通知权限 / 通知使用权），
         * 用户要的是「通知使用权」这一项拿掉 —— 它不该是一个独立入口。
         * 改成：开「读通知」开关时才去申请权限（见代聊页 → 行为）。
         */
        Card c1 = new Card(p, "保活", true);
        c1.actions(
                HudKit.action(host, "电池白名单", false, new View.OnClickListener() {
                    public void onClick(View v) { host.ignoreBattery(); }
                }),
                HudKit.action(host, "通知权限", false, new View.OnClickListener() {
                    public void onClick(View v) { host.askNotification(); }
                }));

        Card c3 = new Card(p, "本地接口", false);
        final EditText port = HudKit.input(host, "8791", 1, true);
        port.setText(String.valueOf(AppState.apiPort()));
        c3.under(port);
        final TextView keyNote = Ui.tv(host);
        keyNote.setTextSize(9);
        keyNote.setTextColor(Ui.INK_FAINT);
        keyNote.setText(describeKey());
        c3.under(keyNote);
        c3.actions(
                HudKit.action(host, "保存端口", true, new View.OnClickListener() {
                    public void onClick(View v) {
                        try {
                            int n = Integer.parseInt(port.getText().toString().trim());
                            if (n < 1024 || n > 65535) { toast("1024 ~ 65535"); return; }
                            AppState.setApiPort(n);
                            toast("端口 " + n + " · 重启生效");
                            LogStore.add("Setting: [本地端口] " + n);
                        } catch (Exception e) { toast("填个数字"); }
                    }
                }),
                HudKit.action(host, "换密钥", false, new View.OnClickListener() {
                    public void onClick(View v) {
                        AppState.resetLocalKey();
                        keyNote.setText(describeKey());
                        toast("已换新密钥");
                    }
                }),
                HudKit.action(host, "复制", false, new View.OnClickListener() {
                    public void onClick(View v) { copyKey(); }
                }));

        Card c4 = new Card(p, "管理员", false);
        final EditText admin = HudKit.input(host, "uid，换行分隔；留空 = 只有你", 2, true);
        admin.setText(AppState.adminRaw());
        c4.under(admin);
        c4.actions(HudKit.action(host, "保存", true, new View.OnClickListener() {
            public void onClick(View v) {
                AppState.setAdminRaw(admin.getText().toString());
                toast("已保存");
                LogStore.add("Setting: [管理员] → " + AppState.adminRaw());
            }
        }));
    }

    // ================================================================ 组 4 数据

    private void buildData(LinearLayout p) {
        Card c1 = new Card(p, "本地日志", true);
        c1.put("日志", "本地保存APP运行时日志", null);
        c1.actions(
                HudKit.action(host, "查看大小", false, new View.OnClickListener() {
                    public void onClick(View v) {
                        toast("日志 " + MediaCache.human(LogStore.totalSize()));
                    }
                }),
                HudKit.action(host, "清空日志", false, new View.OnClickListener() {
                    public void onClick(View v) {
                        LogStore.deleteFile();
                        toast("日志已清空");
                    }
                }));

        Card c2 = new Card(p, "媒体缓存", false);
        /*
         * 第 11 条：媒体缓存下面也显示占用空间，跟「消息缓存」那一行对齐。
         *
         * 那行原来写的是「本地存档消息，消息被撤回后依然可见」——
         * liveArchive 那块小字显示的就是 "占用 X · 会话 N 个"。
         * 这里照同一个规格给媒体缓存也来一行，并保留开关说明作为第二段。
         */
        liveMedia = Ui.tv(host);
        liveMedia.setTextSize(Palette.T_CAPTION);
        liveMedia.setTextColor(Ui.INK_FAINT);
        liveMedia.setText("占用 " + MediaCache.human(MediaCache.bytes()));
        c2.under(liveMedia);
        c2.put("缓存图片与封面", "关掉后不再主动下载",
                toggle(AppState.mediaCache(), new Runnable() {
                    public void run() {
                        boolean now = !AppState.mediaCache();
                        AppState.setMediaCache(now);
                        LogStore.add("Setting: [媒体缓存] → " + (now ? "开" : "关"));
                        toast(now ? "已开" : "已关");
                    }
                }));
        final EditText mb = HudKit.input(host, "MB", 1, true);
        mb.setText(String.valueOf(AppState.mediaCacheMaxMb()));
        c2.line();
        c2.under(mb);
        c2.actions(
                HudKit.action(host, "保存上限", true, new View.OnClickListener() {
                    public void onClick(View v) {
                        try {
                            AppState.setMediaCacheMaxMb(
                                    Integer.parseInt(mb.getText().toString().trim()));
                            MediaCache.onLimitChanged();
                            toast("上限 " + AppState.mediaCacheMaxMb() + " MB");
                        } catch (Exception e) { toast("填个数字"); }
                    }
                }),
                HudKit.action(host, "清空缓存", false, new View.OnClickListener() {
                    public void onClick(View v) {
                        MediaCache.clearAll();
                        toast("已清空");
                        LogStore.add("Setting: 已清空全部媒体缓存");
                    }
                }));

        Card c3 = new Card(p, "本地缓存", false);
        liveArchive = Ui.tv(host);
        liveArchive.setTextSize(9);
        liveArchive.setTextColor(Ui.INK_FAINT);
        c3.under(liveArchive);
        /*
         * 第 5 条：标题「消息存档」→「消息缓存」，
         * 说明按用户给的原文改写。
         */
        c3.put("消息缓存", "本地存档消息，消息被撤回后依然可见", null);
        c3.actions(
                HudKit.action(host, "刷新", false, new View.OnClickListener() {
                    public void onClick(View v) { refreshLive(); toast("已刷新"); }
                }),
                HudKit.action(host, "清空存档", false, new View.OnClickListener() {
                    public void onClick(View v) {
                        Archive.clearAll();
                        refreshLive();
                        toast("已清空（含防撤回原文）");
                    }
                }));

        /*
         * 第 3 条配套：隐藏的会话得能恢复。
         *
         * 「隐藏」是纯本地过滤，服务端不知道 —— 所以恢复也只能在这里。
         * 不做「已隐藏列表逐个点」那套界面：隐藏本来就是为了不看见，
         * 再列一遍反而碍事。给一个总数 + 一键清空就够了。
         */
        Card cHide = new Card(p, "隐藏的会话", false);
        cHide.put("已隐藏", AppState.hiddenCount() + " 个（聊天页不显示）", null);
        cHide.actions(
                HudKit.action(host, "全部恢复", false, new View.OnClickListener() {
                    public void onClick(View v) {
                        int n = AppState.hiddenCount();
                        AppState.setHiddenRaw("");
                        if (host != null) host.refreshChats();
                        toast(n == 0 ? "没有隐藏的会话" : ("已恢复 " + n + " 个"));
                    }
                }));

        Card c4 = new Card(p, "历史消息", false);
        c4.put("每次拉取条数", "50 是服务端上限", null);
        final EditText page = HudKit.input(host, "50", 1, true);
        page.setText(String.valueOf(AppState.historyPageSize()));
        c4.under(page);
        c4.actions(HudKit.action(host, "保存", true, new View.OnClickListener() {
            public void onClick(View v) {
                try {
                    int n = Integer.parseInt(page.getText().toString().trim());
                    if (n < 1) n = 1;
                    if (n > 50) n = 50;
                    AppState.setHistoryPageSize(n);
                    page.setText(String.valueOf(n));
                    toast("每次拉 " + n + " 条");
                } catch (Exception e) { toast("填个数字"); }
            }
        }));
    }

    // ================================================================ 组 5 关于

    private void buildAbout(LinearLayout p) {
        /*
         * 第 6 条：
         *   · 小标题「版本」→「关于」
         *   · 「存档」→「缓存」
         *   · 去掉「复制 cookie」按钮
         *   · 修会话数不显示的问题
         */
        Card c1 = new Card(p, "关于", true);
        c1.put("版本", BuildConfig.VERSION + " · " + BuildConfig.CODE, null);
        c1.line();
        c1.put("作者", BuildConfig.AUTHOR, null);
        c1.line();
        /*
         * 会话数以前一直显示 0 / 空。
         *
         * 原因：AppState.convs 是**运行时的会话列表**，用户没进过聊天页时它是空的，
         * 而关于页只读这一个来源。现在两个来源都看：
         *   内存列表有就用内存的，没有就退回本地缓存里的会话数（Archive.loadConvs）。
         * 这样冷启动直接进设置页也能看到一个真实数字。
         */
        int liveConvs = AppState.convs.size();
        int cachedConvs = 0;
        try { cachedConvs = Archive.loadConvs().size(); } catch (Throwable ignored) { }
        int showConvs = liveConvs > 0 ? liveConvs : cachedConvs;
        c1.put("会话", showConvs > 0 ? showConvs + " 个" : "还没加载", null);
        c1.line();
        c1.put("缓存", MediaCache.human(Archive.bytes()), null);

        Card c2 = new Card(p, "账号", false);
        c2.put("cookie", AppState.cookie == null || AppState.cookie.isEmpty()
                ? "没有（先去登录）" : AppState.cookie.length() + " 字符", null);
        c2.line();
        c2.put("本地密钥", describeKey(), null);
        // 导出网页 IM 的 ECDH 签名密钥（只导 key，不发消息）
        c2.actions(HudKit.action(host, "导出签名密钥 ECDH", true,
                new View.OnClickListener() {
                    public void onClick(View v) {
                        try {
                            host.startActivity(new Intent(host, EcdhExportActivity.class));
                        } catch (Throwable e) {
                            toast("打开失败 " + e);
                        }
                    }
                }));

        /*
         * 赞助。
         *
         * 只做一张卡 + 一个按钮，点开是收款码。不放常驻横幅、不问不弹，
         * 用户点了才看得见 —— 一个在设置里蹲着的码，比弹窗礼貌得多。
         */
        sponsorCard = new Card(p, "支持", false);
        sponsorCard.put("赞助作者", "请我喝杯水 · 不打赏也能用全部功能", null);
        sponsorCard.actions(HudKit.action(host, "赞助作者", false,
                new View.OnClickListener() {
                    public void onClick(View v) { showSponsor(); }
                }));
        // 之前点了「不再显示」只是写了个从来没人读的标志，卡还在。
        // 现在真藏：标志为真就把整张卡从树上摘掉。
        if (AppState.sponsorHidden()) sponsorCard.getView().setVisibility(View.GONE);
    }

    /**
     * 赞助码弹窗。
     *
     * 「不再显示」这个开关是有意做的：有人会反复打开设置，每次都弹一遍码
     * 就变成骚扰了。关掉之后卡片还在（还能点），只是不再自动弹。
     */
    private void showSponsor() {
        try {
            final Glass.Sheet sh = Glass.sheet(host, "赞助作者");
            LinearLayout col = new LinearLayout(host);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setGravity(Gravity.CENTER_HORIZONTAL);

            TextView tip = Ui.tv(host);
            tip.setText("微信扫码，随意就好。打不打赏功能都一样。");
            tip.setTextSize(11);
            tip.setTextColor(Palette.INK_DIM);
            tip.setGravity(Gravity.CENTER);
            tip.setPadding(0, 0, 0, Ui.dp(host, 10));
            col.addView(tip);

            android.widget.ImageView iv = new android.widget.ImageView(host);
            final android.graphics.Bitmap[] saved = new android.graphics.Bitmap[1];
            try {
                java.io.InputStream in = host.getAssets().open("sponsor.png");
                android.graphics.BitmapFactory.Options opt =
                        new android.graphics.BitmapFactory.Options();
                opt.inSampleSize = 2;   // 1200->600，解码内存降到 1/4，别再顶高本就偏高的堆
                android.graphics.Bitmap bm =
                        android.graphics.BitmapFactory.decodeStream(in, null, opt);
                try { if (in != null) in.close(); } catch (Throwable ignored2) { }
                saved[0] = bm;
                if (bm != null) iv.setImageBitmap(bm);
            } catch (Throwable ignored) { }
            iv.setAdjustViewBounds(true);
            int side = Math.min(host.getResources().getDisplayMetrics().widthPixels
                    - Ui.dp(host, 90), Ui.dp(host, 260));
            LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(side, side);
            ip.gravity = Gravity.CENTER_HORIZONTAL;
            col.addView(iv, ip);

            sh.view(col);
            sh.negative("关闭", null);
            sh.neutral("保存图片", new View.OnClickListener() {
                public void onClick(View v) { saveSponsor(saved[0]); }
            });
            sh.positive("不再显示", new View.OnClickListener() {
                public void onClick(View v) {
                    AppState.setSponsorHidden(true);
                    if (sponsorCard != null) sponsorCard.getView().setVisibility(View.GONE);
                    toast("关了，这张卡从「关于」里移除，下次不弹了");
                }
            });
            sh.show();
        } catch (Throwable t) {
            android.util.Log.e("DouIM", "sponsor dialog", t);
            String m = String.valueOf(t.getMessage());
            if (m.length() > 60) m = m.substring(0, 60);
            toast("打不开赞助码：" + t.getClass().getSimpleName() + " " + m);
        }
    }

    /** 把赞助码存进相册（MediaStore，target 34 不用申请存储权限）。 */
    private void saveSponsor(android.graphics.Bitmap bm) {
        if (bm == null) { toast("图片没加载出来，存不了"); return; }
        try {
            android.content.ContentValues cv = new android.content.ContentValues();
            cv.put(android.provider.MediaStore.Images.Media.DISPLAY_NAME,
                    "douim-sponsor-" + System.currentTimeMillis() + ".png");
            cv.put(android.provider.MediaStore.Images.Media.MIME_TYPE, "image/png");
            if (android.os.Build.VERSION.SDK_INT >= 29) {
                cv.put(android.provider.MediaStore.Images.Media.RELATIVE_PATH,
                        android.os.Environment.DIRECTORY_PICTURES + "/DouIM");
            }
            android.net.Uri uri = host.getContentResolver().insert(
                    android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv);
            if (uri == null) { toast("保存失败：拿不到相册位置"); return; }
            java.io.OutputStream os = host.getContentResolver().openOutputStream(uri);
            if (os == null) { toast("保存失败：写不了相册"); return; }
            try {
                bm.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, os);
                os.flush();
            } finally {
                try { os.close(); } catch (Throwable ignored) { }
            }
            toast("已存到相册 Pictures/DouIM");
        } catch (Throwable t) {
            android.util.Log.e("DouIM", "sponsor save", t);
            toast("保存失败：" + t.getClass().getSimpleName());
        }
    }

    // ================================================================ 结构件

    /**
     * 一组设置卡（玻璃）。
     *
     * 用 Glass.CARD 而不是自绘切角框 —— 这个工程自带的液态玻璃会从极光底板
     * 取样，再叠高光 / 边缘亮线 / 底部内阴影 / 外投影，质感是现成的。
     */
    private final class Card {
        final LinearLayout body;
        final LinearLayout box;

        Card(LinearLayout parent, String title, boolean first) {
            box = new LinearLayout(host);
            box.setOrientation(LinearLayout.VERTICAL);
            Glass.apply(box, Glass.CARD);
            box.setPadding(Ui.dp(host, 2), Ui.dp(host, 2),
                    Ui.dp(host, 2), Ui.dp(host, 2));

            body = new LinearLayout(host);
            body.setOrientation(LinearLayout.VERTICAL);
            box.addView(body, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT));

            LinearLayout.LayoutParams lp = Ui.lp();
            lp.topMargin = Ui.dp(host, first ? 0 : 9);
            parent.addView(box, lp);

            TextView h = Ui.tv(host);
            h.setText(title);
            h.setTextSize(10);
            h.setLetterSpacing(0.08f);
            Ui.bold(h);
            h.setTextColor(Ui.INK_FAINT);
            h.setPadding(Ui.dp(host, 14), Ui.dp(host, 10),
                    Ui.dp(host, 12), Ui.dp(host, 2));
            body.addView(h);
        }

        void put(String label, String desc, View right) {
            body.addView(HudKit.row(host, label, desc, right)[0]);
        }

        void line() { body.addView(HudKit.hairline(host)); }

        View getView() { return box; }

        View under(View v) {
            LinearLayout w = new LinearLayout(host);
            w.setOrientation(LinearLayout.VERTICAL);
            w.setPadding(Ui.dp(host, 14), 0, Ui.dp(host, 12), Ui.dp(host, 9));
            w.addView(v, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT));
            body.addView(w);
            return w;
        }

        void actions(View... btns) {
            LinearLayout r = new LinearLayout(host);
            r.setOrientation(LinearLayout.HORIZONTAL);
            for (int i = 0; i < btns.length; i++) {
                if (i > 0) r.addView(Ui.space(host, 7));
                r.addView(btns[i], Ui.weight(1));
            }
            under(r);
        }
    }

    // ================================================================ 工具

    private HudKit.Toggle toggle(boolean init, final Runnable onFlip) {
        final HudKit.Toggle t = new HudKit.Toggle(host);
        t.setOn(init);
        t.onChange(onFlip);
        return t;
    }

    /**
     * 刷新依赖实时状态的那几行。
     *
     * 必须在后台线程算，这是设置页卡顿的根源 —— 原来这三件事全在主线程：
     *   · Archive.loadConvs()  把整个会话存档逐行反序列化（几百个会话就是几百次 split）
     *   · Archive.loadOrig()   再读一遍防撤回原文
     *   · MediaCache.bytes()   列目录 + 逐个 stat
     * 而 selectTab 每次都调它 —— 所以「切个 tab 就卡一下」，
     * 「每次进设置页也卡」是因为 gotoPage 会先 refreshCookie()。
     *
     * 现在：主线程只负责把上一次的结果贴上去，真正的读盘放到工作线程，
     * 而且带防抖 —— 连点几个 tab 只算最后一次。
     */
    private void refreshLive() {
        if (liveArchive == null) return;
        final long now = System.currentTimeMillis();
        if (now - liveBusyAt < 400L && livePending) return;   // 刚算过 / 正在算
        livePending = true;
        liveBusyAt = now;
        new Thread(new Runnable() {
            public void run() {
                String media = "占用 —";
                String arch = "读取失败";
                try {
                    media = "占用 " + MediaCache.human(MediaCache.bytes());
                    arch = "占用 " + MediaCache.human(Archive.bytes())
                            + " · 会话 " + Archive.loadConvs().size() + " 个"
                            + " · 防撤回原文 " + Archive.loadOrig().size() + " 条";
                } catch (Throwable ignored) { }
                final String m = media, a = arch;
                host.runOnUiThread(new Runnable() {
                    public void run() {
                        livePending = false;
                        try {
                            if (liveMedia != null) liveMedia.setText(m);
                            if (liveArchive != null) liveArchive.setText(a);
                        } catch (Throwable ignored) { }
                    }
                });
            }
        }, "settings-live").start();
    }

    /** 上一次读盘的时间 / 有没有在算 */
    private volatile long liveBusyAt = 0L;
    private volatile boolean livePending = false;

    private boolean notifAccess() {
        try {
            String s = Settings.Secure.getString(host.getContentResolver(),
                    "enabled_notification_listeners");
            return s != null && s.contains(host.getPackageName());
        } catch (Throwable e) {
            return false;
        }
    }

    private void openNotifAccess() {
        try {
            host.startActivity(new Intent(
                    "android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS"));
        } catch (Throwable e) {
            try {
                host.startActivity(new Intent(Settings.ACTION_SETTINGS));
            } catch (Throwable e2) { toast("打不开系统设置"); }
        }
    }

    private void copyKey() {
        ClipboardManager cm = (ClipboardManager) host.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm == null) return;
        cm.setPrimaryClip(ClipData.newPlainText("douim key", AppState.localKey()));
        toast("密钥已复制");
    }

    private void exportCookie() {
        String ck = AppState.cookie == null ? "" : AppState.cookie;
        if (ck.isEmpty()) { toast("还没有 cookie"); return; }
        ClipboardManager cm = (ClipboardManager) host.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("cookie", ck));
            toast("已复制");
        }
    }

    private String describeKey() {
        String k = AppState.localKey();
        if (k == null) k = "";
        return k.length() <= 8 ? k
                : k.substring(0, 4) + "…" + k.substring(k.length() - 4);
    }

    // ------------------------------------------------------------ 积分 / 后端面板工具

    private String fmtCredit(double v) {
        if (v == (long) v) return String.valueOf((long) v);
        return String.format(java.util.Locale.US, "%.1f", v);
    }

    private void updateCreditsText() {
        if (creditsText == null) return;
        double t = AppState.totalCredit();
        long at = AppState.creditUpdatedAt();
        String when = at <= 0 ? "尚未刷新"
                : new java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.US)
                        .format(new java.util.Date(at));
        creditsText.setText("全部账号积分  " + fmtCredit(t) + "   · " + when);
    }

    /** 给卡片里塞一段带内边距的 TextView。 */
    private LinearLayout wrapPad(View v) {
        return wrapPadEx(v, Ui.dp(host, 14), Ui.dp(host, 12), Ui.dp(host, 8));
    }
    private LinearLayout wrapPadFull(View v) {
        return wrapPadEx(v, Ui.dp(host, 12), Ui.dp(host, 12), Ui.dp(host, 10));
    }
    private LinearLayout wrapPadEx(View v, int left, int right, int bottom) {
        LinearLayout w = new LinearLayout(host);
        w.setOrientation(LinearLayout.VERTICAL);
        w.setPadding(left, 0, right, bottom);
        w.addView(v, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
        return w;
    }

    /** 后端模式切换用的胶囊按钮。 */
    private TextView pill(String label, boolean active) {
        TextView t = Ui.tv(host);
        t.setText(label);
        t.setTextSize(11);
        Ui.bold(t);
        t.setGravity(Gravity.CENTER);
        t.setPadding(Ui.dp(host, 6), Ui.dp(host, 8), Ui.dp(host, 6), Ui.dp(host, 8));
        stylePill(t, active);
        return t;
    }
    private void stylePill(TextView t, boolean active) {
        t.setTextColor(active ? Palette.ON_PRIMARY : Palette.INK_DIM);
        t.setBackground(Glass.drawable(host,
                active ? Glass.PILL_PRIMARY : Glass.PILL_GHOST, false, t));
    }

    /** 切后端模式，换完就退应用（引擎启动时固化后端，必须重开才生效）。 */
    private void switchBackend(boolean dsh) {
        if (dsh == AppState.useDsh()) { toast("已经是这个模式了"); return; }
        AppState.setUseDsh(dsh);
        LogStore.add("Setting: [后端] → " + (dsh ? "dsh" : "外部 API"));
        if (dsh) com.douyin.im.LocalApi.start(); else com.douyin.im.LocalApi.stop();
        toast("已切换，应用即将退出");
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(new Runnable() {
            public void run() {
                Stats.flush(true);
                android.os.Process.killProcess(android.os.Process.myPid());
            }
        }, 700L);
    }

    /** 箭头展开的详情面板：dsh 显示插件链接+备用API，外部API显示平台+当前配置。 */
    private void buildBackendDetail() {
        backendDetail.removeAllViews();
        if (AppState.useDsh()) {
            backendDetail.addView(infoLine("插件链接", "链接成功"));
            // 没配备用 API 就一行字都不显示
            String fbBase = AppState.fallbackApiBase();
            String fbModel = AppState.fallbackApiModel();
            boolean hasFallback = (fbBase != null && !fbBase.trim().isEmpty())
                    || (fbModel != null && !fbModel.trim().isEmpty());
            if (hasFallback) backendDetail.addView(infoLine("备用API选择", "dsh 不通时 App 自己问模型"));
            backendDetail.addView(fieldHead("API 地址", "https://.../v1"));
            final EditText base = Ui.field(host, "https://.../v1", 13, 1, true);
            base.setText(AppState.fallbackApiBase());
            backendDetail.addView(wrapPad(base));
            backendDetail.addView(fieldHead("API 密钥", "只存本机"));
            final EditText key = Ui.field(host, "sk-...", 13, 1, true);
            key.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                    | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
            key.setText(AppState.fallbackApiKey());
            backendDetail.addView(wrapPad(key));
            backendDetail.addView(fieldHead("模型名", "例如 deepseek-chat"));
            final EditText model = Ui.field(host, "模型名", 13, 1, true);
            model.setText(AppState.fallbackApiModel());
            backendDetail.addView(wrapPad(model));
            TextView save = pill("保存备用 API", true);
            save.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    AppState.setFallbackApiBase(base.getText().toString().trim());
                    AppState.setFallbackApiKey(key.getText().toString().trim());
                    AppState.setFallbackApiModel(model.getText().toString().trim());
                    LogStore.add("Setting: [dsh 备用 API] 已保存");
                    toast("备用 API 已保存");
                }
            });
            backendDetail.addView(wrapPad(save));
        } else {
            // 四个平台的登录/模型入口，直接复用 PageApi（已过滤其余平台）。
            // PageApi 自带「当前使用 平台/模型/状态」卡，这里不再重复加，
            // 免得出现两处当前使用平台/模型。
            if (detailApi == null) detailApi = new PageApi(host);
            backendDetail.addView(detailApi.root);
            // 手动填 key 的那一栏 PageApi 自带，这里不再重复

            // ---- 积分块：并入展开面板内，紧跟着平台列表
            TextView sep = Ui.tv(host);
            sep.setText("积分");
            sep.setTextSize(10);
            sep.setLetterSpacing(0.08f);
            Ui.bold(sep);
            sep.setTextColor(Ui.INK_FAINT);
            sep.setPadding(Ui.dp(host, 14), Ui.dp(host, 14), Ui.dp(host, 12), Ui.dp(host, 2));
            backendDetail.addView(sep);

            creditsText = Ui.tv(host);
            creditsText.setTextSize(15);
            Ui.bold(creditsText);
            creditsText.setTextColor(Palette.PRIMARY);
            backendDetail.addView(wrapPad(creditsText));
            updateCreditsText();
            // 刷新改为「展开面板时自动刷新」，见箭头 onClick → autoRefreshCredits()
        }
    }

    /** 展开后端面板时后台拉一次积分，回来更新文本（不卡 UI 线程）。 */
    private void autoRefreshCredits() {
        new Thread(new Runnable() {
            public void run() {
                final double t = CreditService.refreshSync();
                AppState.setCreditUpdatedAt(System.currentTimeMillis());
                if (creditsText != null) creditsText.post(new Runnable() {
                    public void run() {
                        updateCreditsText();
                    }
                });
            }
        }, "credit-ui-refresh").start();
    }

    private String channelName(String id) {
        LoginChannels.Channel ch = LoginChannels.byId(id);
        return ch == null ? id : ch.name;
    }

    private View infoLine(String label, String value) {
        TextView t = Ui.tv(host);
        t.setText(label + "：" + value);
        t.setTextSize(12);
        Ui.font(t);
        t.setTextColor(Palette.INK_DIM);
        return wrapPad(t);
    }

    private View fieldHead(String title, String hint) {
        TextView t = Ui.tv(host);
        t.setText(title + "  · " + hint);
        t.setTextSize(10);
        t.setTextColor(Palette.INK_FAINT);
        return wrapPad(t);
    }

    /** 登录器开着吗（给 MainActivity 判返回键用） */
    public boolean loginOpen() {
        return detailApi != null && detailApi.loginOpen();
    }

    public boolean loginBack() {
        return detailApi != null && detailApi.loginBack();
    }

    /** 主壳切到本页时调。 */
    public void refreshCookie() {
        refreshLive();
    }

    private void toast(String s) {
        Toast.makeText(host, s, Toast.LENGTH_SHORT).show();
    }
}
