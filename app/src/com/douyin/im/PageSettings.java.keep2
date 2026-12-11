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

    private static final String[] TAB_NAMES = {"代聊", "运行", "数据", "关于"};

    private final Button[] tabs = new Button[TAB_NAMES.length];
    private final LinearLayout[] panels = new LinearLayout[TAB_NAMES.length];

    /** 依赖实时状态的那行（存档大小） */
    private TextView liveArchive;

    public PageSettings(MainActivity h) {
        super(h);
        host = h;
        setBackgroundColor(0x00000000);
        setFillViewport(true);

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
        t.setTextSize(23);
        Ui.bold(t);
        t.setLetterSpacing(-0.02f);
        t.setTextColor(0xFFFFFFFF);
        col.addView(t);

        TextView sub = Ui.tv(host);
        /*
         * 第 4 条：这里原来写「点上面一排切换」，改成显示当前代聊模式。
         * 用户一眼就能看出现在跑的是外部 API 还是本机 dsh，不用进页面翻。
         */
        sub.setText(AppState.useDsh() ? "DSH 模式" : "外部 API 模式");
        sub.setTextSize(10);
        sub.setTextColor(Ui.INK_FAINT);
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
         * 第 2 条：导航栏改成不可滑动。
         *
         * 原来外面套了一层 HorizontalScrollView，能横拖 —— 四格现在放得下，
         * 横拖只会让人误以为还有内容藏在右边。直接换成等宽平铺：
         * 每格 weight=1，四格正好铺满，不滚动。
         */
        LinearLayout nav = new LinearLayout(host);
        nav.setOrientation(LinearLayout.HORIZONTAL);
        nav.setGravity(Gravity.CENTER);
        nav.setPadding(Ui.dp(host, 5), Ui.dp(host, 5), Ui.dp(host, 5), Ui.dp(host, 5));
        nav.setBackground(Glass.drawable(host, Glass.NAV, true, nav));
        nav.setElevation(Ui.dp(host, 8));

        for (int i = 0; i < TAB_NAMES.length; i++) {
            final int idx = i;
            Button b = Ui.btn(host);
            b.setText(TAB_NAMES[i]);
            b.setAllCaps(false);
            b.setTextSize(12);
            Ui.bold(b);
            b.setMinHeight(Ui.dp(host, 38));
            b.setMinimumHeight(Ui.dp(host, 38));
            b.setPadding(0, 0, 0, 0);
            b.setStateListAnimator(null);
            b.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { selectTab(idx); }
            });
            // weight=1：等分铺满，不滚动
            LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.MATCH_PARENT, 1f);
            tp.leftMargin = Ui.dp(host, i == 0 ? 0 : 3);
            nav.addView(b, tp);
            tabs[i] = b;
        }

        LinearLayout.LayoutParams np = Ui.lp();
        np.topMargin = Ui.dp(host, 10);
        root.addView(nav, np);
    }

    /** 切换分组：改可见性 + 更新选中态。 */
    private void selectTab(int idx) {
        if (idx < 0 || idx >= panels.length) return;
        for (int i = 0; i < panels.length; i++) {
            panels[i].setVisibility(i == idx ? VISIBLE : GONE);
            Button b = tabs[i];
            if (b == null) continue;
            if (i == idx) {
                b.setBackground(Glass.drawable(host, Glass.NAV_TAB, true, b));
                b.setTextColor(0xFF101218);
            } else {
                b.setBackground(null);
                b.setTextColor(Ui.INK_DIM);
            }
        }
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
        Card c1 = new Card(p, "后端", true);
        final HudKit.Segments seg = new HudKit.Segments(host,
                new String[]{"用 dsh", "用外部 API"}, new String[]{"dsh", "api"});
        seg.setValue(AppState.useDsh() ? "dsh" : "api", false);
        seg.onChange(new Runnable() {
            public void run() {
                boolean dsh = "dsh".equals(seg.getValue());
                AppState.setUseDsh(dsh);
                LogStore.add("Setting: [代聊后端] → " + (dsh ? "dsh" : "外部 API"));
                toast(dsh ? "用 dsh，端口会自动开" : "用外部 API，端口会关掉");
            }
        });
        c1.put("代聊走哪", "dsh = 本机模型", seg);

        final EditText base = HudKit.input(host, "https://.../v1", 1, true);
        base.setText(AppState.apiBase());
        c1.under(base);
        final EditText key = HudKit.input(host, "sk-...", 1, true);
        key.setText(AppState.apiKey());
        c1.under(key);
        final EditText model = HudKit.input(host, "模型名", 1, true);
        model.setText(AppState.apiModel());
        c1.under(model);
        c1.actions(HudKit.action(host, "保存模型", true, new View.OnClickListener() {
            public void onClick(View v) {
                AppState.setApiBase(base.getText().toString().trim());
                AppState.setApiKey(key.getText().toString().trim());
                AppState.setApiModel(model.getText().toString().trim());
                toast("已保存");
                LogStore.add("Setting: [兜底模型] 已保存");
            }
        }));

        Card c2 = new Card(p, "行为", false);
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
        c2.put("自动引用", "回复时带上被问的那条",
                toggle(AppState.aiQuote(), new Runnable() {
                    public void run() {
                        boolean now = !AppState.aiQuote();
                        AppState.setAiQuote(now);
                        LogStore.add("Setting: [自动引用] → " + (now ? "开" : "关"));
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
        TextView tip = Ui.tv(host);
        tip.setText("{{count}} {{who}} {{group}} {{at}} {{uid}} {{now}}");
        tip.setTextSize(9);
        tip.setTextColor(Ui.INK_FAINT);
        c3.under(tip);
        final EditText prompt = HudKit.input(host, "留空 = 默认", 5, false);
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
        c4.under(ctx);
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

    // ================================================================ 组 2 运行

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
        c1.put("日志", "排查问题用；分类开关在日志页", null);
        c1.actions(
                HudKit.action(host, "查看大小", false, new View.OnClickListener() {
                    public void onClick(View v) {
                        toast("日志 " + MediaCache.human(LogStore.totalSize()));
                    }
                }),
                HudKit.action(host, "删除", false, new View.OnClickListener() {
                    public void onClick(View v) {
                        LogStore.deleteFile();
                        toast("已删除");
                    }
                }));

        Card c2 = new Card(p, "媒体缓存", false);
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

        Card(LinearLayout parent, String title, boolean first) {
            LinearLayout box = new LinearLayout(host);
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

        void under(View v) {
            LinearLayout w = new LinearLayout(host);
            w.setOrientation(LinearLayout.VERTICAL);
            w.setPadding(Ui.dp(host, 14), 0, Ui.dp(host, 12), Ui.dp(host, 9));
            w.addView(v, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT));
            body.addView(w);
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

    /** 刷新依赖实时状态的那几行。 */
    private void refreshLive() {
        if (liveArchive != null) {
            try {
                liveArchive.setText("占用 " + MediaCache.human(Archive.bytes())
                        + " · 会话 " + Archive.loadConvs().size() + " 个"
                        + " · 防撤回原文 " + Archive.loadOrig().size() + " 条");
            } catch (Throwable e) {
                liveArchive.setText("读取失败");
            }
        }
    }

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

    /** 主壳切到本页时调。 */
    public void refreshCookie() {
        refreshLive();
    }

    private void toast(String s) {
        Toast.makeText(host, s, Toast.LENGTH_SHORT).show();
    }
}
