package com.douyin.im;

import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.Toast;

/**
 * 主壳：五个页面 + 底部胶囊导航 + 左右滑动切换。
 *
 * 01 我的（登录）  02 聊天  03 发卡  04 日志  05 设置
 */
public class MainActivity extends android.app.Activity {

    public static final int PAGE_HOME = 0;
    public static final int PAGE_CHATS = 1;
    public static final int PAGE_SEND = 2;
    public static final int PAGE_LOG = 3;
    public static final int PAGE_SET = 4;

    private SharedPreferences sp;

    private PageHome home;
    private PageChats chats;
    private PageSend send;
    private PageLog logPage;
    private PageSettings settings;

    private FrameLayout stage;
    private final View[] pages = new View[5];
    private Dock dock;
    private int cur = PAGE_HOME;

    /** dock 导航条，键盘弹出时要让路。 */
    private FrameLayout navWrap;
    /** 内容根容器，键盘弹出时要加底部空隙。 */
    private LinearLayout rootBox;
    /** 当前键盘高度（px），0 = 没弹出。 */
    private int imeH = 0;

    private GestureDetector gesture;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        styleWindow();
        sp = getSharedPreferences(AppState.SP, MODE_PRIVATE);
        AppCtx.init(getApplicationContext());
        AppState.init(this);
        Stats.init(this);
        AppState.reload();
        /*
         * 用户 m02557 第 8 条：日志开关/上限以前存了却从来不读回来
         * （LogStore.loadPrefs() 全项目零调用点），重启就退回默认值。
         * 这里在 AppState 就绪后补一次。
         */
        LogStore.loadPrefs();
        /*
         * 把防撤回原文表从磁盘读回内存（用户这次追加的要求：防撤回也要持久化）。
         *
         * 必须在任何一次拉消息之前做 —— applyKeep 里判断「这条是不是撤回空壳、
         * 能不能把原文顶回来」全靠这张表。以前它一启动就是空的，
         * 所以要等重新拉到原文才恢复防撤回能力；群解散的话永远恢复不了。
         * 现在启动就读，几毫秒的事（orig.txt 顶多几千行）。
         */
        ImClient.warmOrig();
        /*
         * 一次性作废旧游标（用户 m07511-2：日志正常但代聊不工作）。
         *
         * 老版本把 next_conversation_version 当成 cmd_index 写进了 msgCursor，
         * 那个坏值留在磁盘上，升级也不会自动消失，服务端收到认不出只会回空。
         * 这里用独立开关保证只清一次 —— 清了之后用户自己拉到的进度不会再被动。
         */
        if (!sp.getBoolean("cursorReset2", false)) {
            AppState.resetMsgCursor();
            sp.edit().putBoolean("cursorReset2", true).apply();
            LogStore.add("🧹 清掉旧的全局游标（版本号被误当成游标用过），重新同步一次");
        }

        // ---- 底层极光 + 上层内容：所有玻璃都从这张底板上取样
        FrameLayout shell = new FrameLayout(this);
        /*
         * 底色：纯色，不再铺极光。
         *
         * 旧版底下是一张「几团彩色光晕叠在黑上」的极光位图，再让每块玻璃
         * 从它取样。问题是取样出来的永远是同一片近黑深灰，卡片之间分不开，
         * 而光晕本身又在不透明的地方抢戏 —— 两头不讨好。
         * 现在底色就是 Palette.PAGE，层次全靠表面自己亮一档，见 Palette 的注释。
         */
        shell.setBackgroundColor(Palette.PAGE);

        LinearLayout root = new LinearLayout(this);
        rootBox = root;
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0x00000000);
        shell.addView(root, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        stage = new FrameLayout(this);
        LinearLayout.LayoutParams sp2 = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f);
        root.addView(stage, sp2);

        home = new PageHome(this);
        chats = new PageChats(this);
        send = new PageSend(this);
        logPage = new PageLog(this);
        settings = new PageSettings(this);
        pages[PAGE_HOME] = home;
        pages[PAGE_CHATS] = chats;
        pages[PAGE_SEND] = send;
        pages[PAGE_LOG] = logPage;
        pages[PAGE_SET] = settings;
        for (View v : pages) {
            v.setVisibility(View.GONE);
            stage.addView(v, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        }

        // ---- 底部悬浮导航条（5 个目的地，动效见 Dock）
        navWrap = new FrameLayout(this);
        FrameLayout.LayoutParams nwp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT);
        nwp.gravity = Gravity.BOTTOM;
        nwp.setMargins(Ui.dp(this, 16), 0, Ui.dp(this, 16),
                Ui.dp(this, 12) + sysBarHeight(this, "navigation_bar_height", 24));
        shell.addView(navWrap, nwp);
        // dock 会压住页面底部：给内容区垫一层等高的空白，滚到底也能看全
        root.setPadding(0, 0, 0, Ui.dp(this, 84) + sysBarHeight(this, "navigation_bar_height", 24));

        String[] names = {"仪表盘", "聊天", "发送", "日志", "设置"};
        Dock.Glyph[] glyphs = new Dock.Glyph[]{
                dockGlyph(Ic.GRID),
                dockGlyph(Ic.CHAT),
                dockGlyph(Ic.SEND),
                dockGlyph(Ic.DOC),
                dockGlyph(Ic.GEAR)
        };
        dock = new Dock(this, names, glyphs);
        dock.setOnSelect(new Dock.OnSelect() {
            public void onSelect(int idx) { gotoPage(idx); }
        });
        navWrap.addView(dock, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, Ui.dp(this, 62)));

        gesture = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            public boolean onFling(MotionEvent e1, MotionEvent e2, float vx, float vy) {
                if (e1 == null || e2 == null) return false;
                float dx = e2.getX() - e1.getX();
                float dy = e2.getY() - e1.getY();
                if (Math.abs(dx) < Ui.dp(MainActivity.this, 70)) return false;
                if (Math.abs(dx) < Math.abs(dy) * 1.6f) return false;
                if (dx < 0) gotoPage(Math.min(4, cur + 1));
                else gotoPage(Math.max(0, cur - 1));
                return true;
            }
        });

        setContentView(shell);
        hookIme(shell);
        /*
         * 修复「后台久置回来先黑一下再回首页」：
         * 进程被系统回收后 onCreate 会重新走一遍，原来这里无条件 gotoPage(PAGE_HOME)，
         * 于是用户正在看的页被冲掉。现在从 savedInstanceState 还原上次那一页；
         * 冷启动（b==null）才回首页。
         */
        int restore = PAGE_HOME;
        if (b != null) {
            restore = b.getInt("dshim_page", PAGE_HOME);
            if (restore < PAGE_HOME || restore > PAGE_SET) restore = PAGE_HOME;
        }
        gotoPage(restore);

        LogStore.add("抖IM " + BuildConfig.VERSION + " 启动");
        // 后台自动领积分（默认开，抄自 xdpool 的签到接口）
        CreditService.start();
        /*
         * 只有「用 dsh」模式才开本地端口。
         *
         * 用户切成外部 API 之后，设置页那边调 LocalApi.stop() 把端口关了，
         * 但这里每次 onCreate 都无条件 start() —— 一重启端口又起来了，
         * probeDsh() 于是又打出「DSH(v0.9.1): 已连上抖IM，代聊就绪」。
         * 用户的原话是「不是叫你关掉端口吗」。
         */
        /*
         * 只有「用 dsh」模式才开本地端口，外部 API 模式彻底不开：
         * 外部 API 模式下代聊由 App 自己的 ApiBrain 负责，端口用不上，
         * 开着只会在日志里显示「本地接口已开」、让插件误以为 DSH 还连着。
         * 这里按模式开/关，保证重开应用也不会偷偷把端口起回来。
         */
        if (AppState.useDsh()) LocalApi.start(); else LocalApi.stop();
        if (!AppState.useDsh()) {
            LogStore.add("外部 API 模式：由 App 自己问模型（" + AppState.apiModel() + "）");
        }
        /*
         * 一打开就去问插件「你活着吗」。
         *
         * 以前用户完全看不出 dsh 到底连没连上 —— 要等真的有人说话、
         * 而且要等插件那边报错才知道。现在启动 1.5 秒后主动探一次，
         * 结果直接写进日志（青色 DSH 行），首页也会跟着变。
         */
        if (AppState.useDsh()) probeDsh();
        askNotification();
        showTipsIfFirstRun();

        // 打开软件就自动拉会话列表（不再要用户点按钮）
        if (AppState.logged()) {
            ensureEngine();
            chats.postDelayed(new Runnable() {
                public void run() { chats.ensureLoaded(); }
            }, 300);
            // 昵称 / 头像缓存改成常驻：不再只在聊天页可见时才补（m07806-2）
            startCacheTicker();
        }
    }


    /*
     * m07806-2：会话昵称 / 头像的缓存以前挂在聊天页（PageChats 可见才跑），
     * 用户停在别的页时新会话就一直是 uid、没有头像。这里加一个常驻 ticker，
     * 跟当前在哪个页无关，定时把缺的昵称 / 头像补上。hydrateConvAvatars 本身
     * 幂等（有头像的会跳过），NickWeb 内部有 busy 队列，重复触发不会叠加请求。
     */
    private android.os.Handler cacheTicker;
    private volatile boolean caching = false;
    /*
     * m07806-2 那版是 12 秒一轮、每轮无条件全量刷新。
     * NickWeb.doFetch() 每次都会 web.loadUrl("https://www.douyin.com/chat")
     * 重载整个抖音网页（几 MB/次），12 秒一次 → 一天 4G 流量。
     * 现在只在「真的缺昵称/头像」时才拉，什么都不缺就零请求；间隔也拉到 60 秒。
     */
    private static final long CACHE_MS = 60000L;

    private void startCacheTicker() {
        if (cacheTicker != null) return;
        cacheTicker = new android.os.Handler(getMainLooper());
        cacheTicker.postDelayed(new Runnable() {
            public void run() {
                cacheConvsOnce();
                if (cacheTicker != null) cacheTicker.postDelayed(this, CACHE_MS);
            }
        }, 6000L);
    }

    private void cacheConvsOnce() {
        if (caching || !AppState.logged()) return;
        final java.util.List<ImClient.Conv> snap;
        synchronized (AppState.convs) {
            if (AppState.convs.isEmpty()) return;
            snap = new java.util.ArrayList<ImClient.Conv>(AppState.convs);
        }
        // 只有确实缺头像的会话才 hydrate；群聊看 core_info 有没有跑过
        boolean needAvatar = false;
        for (ImClient.Conv cv : snap) {
            if (cv == null) continue;
            boolean av = cv.avatar == null || cv.avatar.isEmpty();
            if (cv.type == 2) {
                if (cv.createTime <= 0 || cv.ownerUid <= 0) av = true;
            }
            if (av) { needAvatar = true; break; }
        }
        caching = true;
        // 昵称只拉缺失的：refreshNamesByWeb(true) 内部什么都不缺就直接 return，不 loadUrl
        try { refreshNamesByWeb(true); } catch (Throwable ignored) { }
        if (!needAvatar) {
            // 头像都齐了，连后台线程都不起 —— 稳定状态零网络请求
            caching = false;
            return;
        }
        new Thread(new Runnable() {
            public void run() {
                try {
                    if (AppState.client != null) {
                        /*
                         * 补完再刷新（回调），不是补完立刻刷新。
                         *
                         * 原来这里 hydrate 一返回就 refilter —— 而 hydrate
                         * 现在不阻塞，返回时头像大多还没到，于是刷了个寂寞，
                         * 用户看到的还是首字圆。改成把刷新当回调传进去，
                         * 由最后一条工作线程跑完时触发。
                         */
                        AppState.client.hydrateConvAvatars(snap, new Runnable() {
                            public void run() {
                                runOnUiThread(new Runnable() {
                                    public void run() {
                                        try { chats.refilter(); } catch (Throwable ignored) { }
                                    }
                                });
                            }
                        });
                    }
                } catch (Throwable ignored) {
                } finally {
                    caching = false;
                }
            }
        }, "conv-cache").start();
    }

    /**
     * 把系统栏也做成透明的，极光背景能一直铺到屏幕边缘。
     * 状态栏文字用浅色（深底），导航条同样。
     */
    private void styleWindow() {
        try {
            /*
             * 窗口底色用页面底色，不再全透明。
             *
             * 全透明时，进程被回收后冷启动重建的那一瞬间，窗口先于内容显示，
             * 底下什么都没有 → 用户看到「黑一下」再出画面。给窗口一个和
             * 页面一致的实色底色（Palette.PAGE），重建瞬间就是深蓝而不是黑，
             * 观感上不再闪黑。系统栏仍保持透明，极光照常铺到边缘。
             */
            getWindow().setBackgroundDrawable(
                    new android.graphics.drawable.ColorDrawable(Palette.PAGE));
            if (Build.VERSION.SDK_INT >= 21) {
                getWindow().setStatusBarColor(0x00000000);
                getWindow().setNavigationBarColor(0x00000000);
                getWindow().addFlags(
                        android.view.WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
                getWindow().getDecorView().setSystemUiVisibility(
                        View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
            }
        } catch (Throwable ignored) { }
    }

    /** 系统栏高度（导航条 / 状态栏），拿不到就给个保守值。 */
    static int sysBarHeight(android.content.Context c, String key, int defDp) {
        try {
            int id = c.getResources().getIdentifier(key, "dimen", "android");
            if (id > 0) {
                int px = c.getResources().getDimensionPixelSize(id);
                if (px > 0) return px;
            }
        } catch (Throwable ignored) { }
        return Ui.dp(c, defDp);
    }

    /**
     * 键盘弹出时，让 dock 让位、页面抬高。
     *
     * 为什么原来输入框不抬升：
     *   Manifest 里虽然写了 adjustResize，但 MainActivity 用了
     *   SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN + LAYOUT_HIDE_NAVIGATION，窗口就是
     *   「全屏铺到最底下」了 —— 这种状态下 adjustResize 根本不缩窗口，
     *   键盘直接盖在内容上，输入框自然原地不动。
     *
     * 这里改成自己监听 IME insets（API 21+ 走 setOnApplyWindowInsetsListener，
     * 老版本靠全局布局监听兜底），把键盘高度给到：
     *   · dock 往上抬 imeH
     *   · 内容区的底部 padding 加上 imeH
     */
    private void hookIme(final FrameLayout shell) {
        /*
         * 键盘高度只从一个地方取：WindowInsets。
         *
         * 上一版同时挂了 insets 监听和一个 OnGlobalLayoutListener，两个互相打架 ——
         * 键盘弹起 → insets 报 ime>0 → padding 加上去 → 触发一次 layout →
         * 全局布局回调看到「可见高度没再变」（diff = 0）→ 掉进「diff < nav」
         * 的收键盘分支 → applyIme(0) → 输入框弹回去。
         * 用户看到的「上去一瞬间又下来了」就是这么来的。
         *
         * 现在只留一条通路，配合 applyIme 里的「同高短路」，
         * 已经抬起来的状态不会再被二次触发打回去。
         */
        if (Build.VERSION.SDK_INT >= 20) {
            shell.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
                public android.view.WindowInsets onApplyWindowInsets(View v,
                                                                     android.view.WindowInsets insets) {
                    int ime = 0;
                    try {
                        if (Build.VERSION.SDK_INT >= 30) {
                            android.graphics.Insets i = insets.getInsets(
                                    android.view.WindowInsets.Type.ime());
                            ime = i.bottom;
                        }
                    } catch (Throwable ignored) { }
                    if (ime <= 0) {
                        try {
                            int bottom = insets.getSystemWindowInsetBottom();
                            int nav = sysBarHeight(MainActivity.this,
                                    "navigation_bar_height", 24);
                            ime = bottom > nav ? bottom - nav : 0;
                        } catch (Throwable ignored) { }
                    }
                    applyIme(ime);
                    return v.onApplyWindowInsets(insets);
                }
            });
        }
    }

    private void applyIme(int h) {
        if (h == imeH) return;
        imeH = h;
        int nav = sysBarHeight(this, "navigation_bar_height", 24);
        try {
            if (navWrap != null) {
                FrameLayout.LayoutParams nwp = (FrameLayout.LayoutParams) navWrap.getLayoutParams();
                nwp.bottomMargin = Ui.dp(this, 10) + nav;
                navWrap.setLayoutParams(nwp);
                // 键盘起来时 dock 直接让开，别挡着输入框
                navWrap.setVisibility(h > 0 ? View.GONE : View.VISIBLE);
            }
            /*
             * 内容区底部空隙：平时 = dock 高度 + 一点点呼吸。
             *
             * 上一版写了 92dp，比 dock 实际占位多出近 30dp，
             * 于是输入框和底部导航之间空出很大一块 —— 用户说的「看着难受」。
             * 现在按 dock 真实高度算（42dp 按钮 + 12dp 内边距 + 10dp 边距 ≈ 64dp），
             * 留 8dp 呼吸就够。
             */
            if (rootBox != null) {
                rootBox.setPadding(0, 0, 0,
                        h > 0 ? h + Ui.dp(this, 6) : Ui.dp(this, 72) + nav);
            }
        } catch (Throwable ignored) { }
    }

    /** 第一次打开就弹「第一次用」的引导。 */
    private void showTipsIfFirstRun() {
        if (AppState.sp().getBoolean("seenTips", false)) return;
        AppState.sp().edit().putBoolean("seenTips", true).apply();
        new android.os.Handler(getMainLooper()).post(new Runnable() {
            public void run() {
                LinearLayout box = new LinearLayout(MainActivity.this);
                box.setOrientation(LinearLayout.VERTICAL);
                box.setPadding(Ui.dp(MainActivity.this, 20), Ui.dp(MainActivity.this, 8),
                        Ui.dp(MainActivity.this, 20), 0);

                android.widget.TextView head = new android.widget.TextView(MainActivity.this);
                head.setText("第一次用抖IM");
                head.setTextSize(17);
                Ui.bold(head);
                head.setTextColor(Palette.INK);
                box.addView(head, Ui.lp());

                android.widget.TextView body = new android.widget.TextView(MainActivity.this);
                body.setTextSize(13);
                body.setTextColor(Palette.INK_DIM);
                body.setLineSpacing(Ui.dp(MainActivity.this, 5), 1f);
                body.setPadding(0, Ui.dp(MainActivity.this, 12), 0, 0);
                body.setText("① 先在「我的」页完成登录\n"
                        + "② 去「设置」里打开后台保活、允许通知\n"
                        + "③ 回到「聊天」页，会话列表会自动拉出来\n\n"
                        + "点进任意一个会话就能看消息，\n"
                        + "长按某条消息可以取它的内容、或原样发出去。");
                box.addView(body, Ui.lp());

                /*
                 * m07806-3：首次弹窗里加「复制 douim 插件下载地址」。
                 * 用户装了插件才能让 AI 代聊；地址放在这里随手复制，不用去翻 README。
                 */
                android.widget.TextView link = new android.widget.TextView(MainActivity.this);
                final String PLUGIN_URL = "https://github.com/xqe-bkflda/douyinIM_for_dsh";
                link.setText("douim 插件下载地址：" + PLUGIN_URL);
                link.setTextSize(Palette.T_TINY);
                link.setTextColor(Palette.PRIMARY);
                link.setPadding(0, Ui.dp(MainActivity.this, 12), 0, 0);
                link.setOnClickListener(new View.OnClickListener() {
                    public void onClick(View v) {
                        try {
                            android.content.ClipboardManager cm =
                                    (android.content.ClipboardManager) getSystemService(
                                            android.content.Context.CLIPBOARD_SERVICE);
                            cm.setPrimaryClip(android.content.ClipData.newPlainText(
                                    "douim 插件地址", PLUGIN_URL));
                            Toast.makeText(MainActivity.this, "已复制插件下载地址",
                                    Toast.LENGTH_SHORT).show();
                        } catch (Throwable e) {
                            Toast.makeText(MainActivity.this, "剪贴板不可用",
                                    Toast.LENGTH_SHORT).show();
                        }
                    }
                });
                box.addView(link, Ui.lp());

                Glass.sheet(MainActivity.this, null)
                        .view(box)
                        .positive("开始用", null)
                        .show();
            }
        });
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        if (gesture != null) gesture.onTouchEvent(ev);
        return super.dispatchTouchEvent(ev);
    }

    // ------------------------------------------------------------ 导航

    public void gotoPage(int idx) {
        int from = cur;
        cur = idx;
        // 只在「不是 dock 自己点出来的」时才同步高亮。
        // 否则会二次调用 slideTo：from/to 都已是同一位置，动画空转、看不出位移。
        if (dock != null && dock.selected() != idx) dock.setSelected(idx, from != idx);

        /*
         * 页面切换动画。
         *
         * 旧版是「旧页淡出并横移 40dp、新页从反方向滑 56dp 进来」，还带一个
         * DecelerateInterpolator(1.6f)。位移把两个页面「推」出屏幕，
         * 是 Android 2.x 的 TabHost 语汇 —— iOS 那边页面切换是**淡入淡出**
         * 加一点点纵向位移，因为横向位移暗示「这些页是并列的一排」，
         * 而底部 dock 的五个目的地是平级的，不该有方向感。
         *
         * 现在：旧页 120ms 淡出，新页 200ms 淡入 + 从 8dp 下方升上来。
         * 位移只有 8dp，眼睛读到的只是「浮起来了一点」，不是「从右边来了」。
         */
        final View in = pages[idx];
        if (from != idx && from >= 0 && from < pages.length) {
            final View out = pages[from];
            out.animate().cancel();
            out.animate().alpha(0f).setDuration(120)
                    .withEndAction(new Runnable() {
                        public void run() {
                            out.setVisibility(View.GONE);
                            out.setAlpha(1f);
                        }
                    }).start();

            for (int i = 0; i < pages.length; i++) {
                if (i != from && i != idx) {
                    pages[i].animate().cancel();
                    pages[i].setVisibility(View.GONE);
                    pages[i].setAlpha(1f);
                }
            }
            in.setVisibility(View.VISIBLE);
            in.setAlpha(0f);
            in.setTranslationY(Ui.dp(this, 8));
            in.animate().cancel();
            in.animate().alpha(1f).translationY(0f)
                    .setDuration(200)
                    .setInterpolator(new android.view.animation.DecelerateInterpolator(1.6f))
                    .start();
        } else {
            for (int i = 0; i < pages.length; i++) {
                pages[i].animate().cancel();
                pages[i].setVisibility(i == idx ? View.VISIBLE : View.GONE);
                pages[i].setAlpha(1f);
                pages[i].setTranslationY(0f);
            }
        }
        /*
         * 页面自身的刷新等下一帧再跑。
         *
         * 日志页的 render() 要按「视口高度」决定显示多少行；刚切过去的那一刻
         * 这个页面还没完成 measure/layout，getHeight() 是 0，按 0 算会把正文
         * 拼得很长，之后布局按真实高度回来时滚动位置已经乱了。
         * post 到下一帧，那时高度是真的。
         */
        final int target = idx;
        stage.post(new Runnable() {
            public void run() {
                if (target == PAGE_HOME) home.refresh();
                else if (target == PAGE_CHATS) chats.ensureLoaded();
                else if (target == PAGE_LOG) logPage.render();
                else if (target == PAGE_SET) settings.refreshCookie();
                else if (target == PAGE_SEND) send.refreshConvs();
            }
        });
        // 首页和设置不依赖视口高度，照旧同步刷，切过去立刻有内容
        if (idx == PAGE_HOME) home.refresh();
        if (idx == PAGE_SET) settings.refreshCookie();
    }

    /** dock 里的一个目的地：把 Ic 的线条图标包成 Dock 要的接口。 */
    private static Dock.Glyph dockGlyph(final int glyph) {
        return new Dock.Glyph() {
            public void draw(android.graphics.Canvas c, float cx, float cy,
                             float size, int color, boolean selected) {
                Ic.draw(c, glyph, cx, cy, size, color);
            }
        };
    }

    // ------------------------------------------------------------ 引擎开关（首页大按钮 / 开关调）

    /** 首页那颗大按钮「播放」→ 起引擎。 */
    public void startEngineFromUi() {
        if (!AppState.logged()) {
            Toast.makeText(this, "先登录抖音", Toast.LENGTH_SHORT).show();
            return;
        }
        ensureEngine();
        LogStore.add("▶ 手动启动监听");
        home.refresh();
    }

    /** 首页那颗大按钮「暂停」→ 停引擎。 */
    public void stopEngineFromUi() {
        KeepAliveService.stop(this);
        LogStore.add("⏸ 手动停止监听");
        home.refresh();
    }

    // ------------------------------------------------------------ 页面回调

    public void onConvsLoaded() {
        send.refreshConvs();
        home.refresh();
        // 「sniff: 29(监听会话)」—— 用户第 1 条要的扫描类日志
        LogStore.add("sniff: " + AppState.convs.size());
        if (AppState.convs.isEmpty()) return;
        refreshNamesByWeb();
        /*
         * 会话列表刚从服务端拿到时 lastTime 全是 0（conversation/list 不下发这个
         * 字段），先补时间再让聊天页重排，否则用户看到的永远是「按建会话时间」。
         */
        new Thread(new Runnable() {
            public void run() {
                try {
                    final java.util.List<ImClient.Conv> snap =
                            new java.util.ArrayList<ImClient.Conv>(AppState.convs);
                    AppState.client.hydrateConvTimes(snap);
                    // 时间拿到后 sortTime 才能算准，立刻重排一次（用户等不了）
                    runOnUiThread(new Runnable() {
                        public void run() {
                            try { chats.refilter(); } catch (Throwable ignored) { }
                        }
                    });
                    // 头像和真实未读是「锦上添花」，慢一点没关系，别挡住排序
                    AppState.client.hydrateConvAvatars(snap);
                    AppState.client.hydrateConvUnread(snap);
                    runOnUiThread(new Runnable() {
                        public void run() {
                            try { chats.refilter(); } catch (Throwable ignored) { }
                            try { home.refresh(); } catch (Throwable ignored) { }
                        }
                    });
                    // 实名 / 手机号 / 账号归属地：走 App 侧接口，跟 IM 无关，顺手拉一次
                    try { syncProfileExtra(); } catch (Throwable ignored) { }
                } catch (Throwable ignored) { }
            }
        }).start();
    }

    /** 聊天页「送到发包页」。 */
    public void gotoSendWith(String content) {
        gotoPage(PAGE_SEND);
        send.loadJson(content);
    }

    // ------------------------------------------------------------ 引擎

    /**
     * 探 dsh 插件：活着就写日志，没活着就在首页提示切外部 API。
     *
     * 以前是「onCreate 里睡 1.5 秒打一次 /dsh_ready」，探完就再也不管了：
     *  - 探的时候插件刚好没启动 → 红条一直挂着，直到杀进程重开；
     *  - 端口被占自动上浮之后，它还在往旧端口打；
     *  - 一次失败就把 AppState.dshOk 写成 false，之后再也不会变回 true。
     * 现在改成直接问 LocalApi（同一个进程，不用走 HTTP），并每 8 秒复查一次：
     * 插件后起来能自己转绿，插件挂了也能自己转红。
     */
    private void probeDsh() {
        if (dshTicker != null) return;
        dshTicker = new android.os.Handler(getMainLooper());
        dshTicker.postDelayed(new Runnable() {
            public void run() {
                checkDshOnce();
                if (dshTicker != null) dshTicker.postDelayed(this, 8000L);
            }
        }, 1500L);
    }

    private android.os.Handler dshTicker;
    private boolean dshWasOk = false;
    private boolean dshFirst = true;

    /** 查一次插件状态：只在本进程里看 LocalApi 的记账，不发网络请求 */
    private void checkDshOnce() {
        if (!AppState.useDsh()) {
            dshWasOk = false;
            if (AppState.dshOk) { AppState.dshOk = false; home.refresh(); }
            return;
        }
        boolean listening = com.douyin.im.LocalApi.isListening();
        boolean alive = com.douyin.im.LocalApi.pluginAlive();
        String ver = com.douyin.im.LocalApi.pluginVersion();
        int port = com.douyin.im.LocalApi.currentPort();
        boolean ok = listening && alive;
        AppState.dshOk = ok;
        if (ok != dshWasOk || dshFirst) {
            dshFirst = false;
            dshWasOk = ok;
            if (ok) {
                LogStore.add("DSH(" + (ver.isEmpty() ? "?" : ver) + "): 已连上抖IM，代聊就绪（端口 " + port + "）");
            } else if (!listening) {
                LogStore.add("DSH: 本地接口没起来 —— 端口 " + AppState.apiPort() + " 起不来，去设置里换个端口");
            } else {
                long idle = com.douyin.im.LocalApi.pluginIdleMs();
                LogStore.add("DSH: 端口 " + port + " 在听，但插件 "
                        + (idle < 0 ? "一次都没来过" : ("已经 " + (idle / 1000) + " 秒没来了"))
                        + " —— 去 dsh 里看看 douim-link 插件有没有在跑");
            }
            home.refresh();
            // dsh 掉线/恢复时，让备用 API 兜底即时接管或退出
            ApiBrain.refresh();
        }
    }

    private void ensureEngine() {
        if (!AppState.logged()) return;
        KeepAliveService.setSink(new KeepAliveService.Sink() {
            public void line(String s) { LogStore.add(s); }
        });
        /*
         * 重新登录 / 换号之后必须让引擎按新 token 重建。
         *
         * 以前这里只在服务没跑的时候 start()，服务一旦活着就直接跳过 ——
         * 登录页写进去的新 token 永远没人用，用户只能杀进程重启。
         */
        if (KeepAliveService.tokenStale()) {
            LogStore.add("🔑 登录信息变了，按新 token 重开引擎");
            AppState.client = null;
            KeepAliveService.restart(this);
            return;
        }
        if (!KeepAliveService.isRunning()) KeepAliveService.start(this);
        ImClient.Conv cv = AppState.convs.isEmpty() ? null : AppState.convs.get(0);
        if (cv != null) KeepAliveService.focus(cv.conversationId, cv.type, cv.shortId);
        home.refresh();
    }

    @Override
    protected void onActivityResult(int req, int res, android.content.Intent data) {
        super.onActivityResult(req, res, data);
        // 相册选图（改头像）—— 0x4711 是本应用自己的请求码
        if (req == 0x4711) {
            if (res != RESULT_OK || data == null || data.getData() == null) return;
            try {
                java.io.InputStream in = getContentResolver().openInputStream(data.getData());
                java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
                byte[] b = new byte[8192];
                int n;
                while ((n = in.read(b)) > 0) bo.write(b, 0, n);
                in.close();
                home.onPickedImage(bo.toByteArray());
            } catch (Throwable e) {
                android.widget.Toast.makeText(this, "读图失败：" + e, android.widget.Toast.LENGTH_SHORT).show();
            }
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        /*
         * 从登录页回来：reload() 之后 token 可能已经换了，
         * ensureEngine() 会自己判断要不要重建引擎；
         * 这里再把会话列表重新拉一遍，不用等用户手动刷新。
         */
        String oldToken = AppState.token == null ? "" : AppState.token;
        AppState.reload();
        String newToken = AppState.token == null ? "" : AppState.token;
        if (!oldToken.equals(newToken) && !newToken.isEmpty()) {
            LogStore.add("🔐 登录态已更新，重新拉会话列表");
            AppState.convLoaded = false;
            chats.ensureLoaded();
        }
        if (AppState.logged()) ensureEngine();
        /*
         * 回到前台时把本地接口补起来。
         *
         * 系统把 App 挂到后台久了可能把线程收走，或者用户在设置里切过
         * 「用外部 API」又切回来 —— 以前只有 onCreate / KeepAliveService
         * 会 start()，回到前台端口可能已经不在了，表现就是「明明开着却连不上」。
         */
        if (AppState.useDsh() && !com.douyin.im.LocalApi.isListening()) {
            LogStore.add("🌐 回到前台，重新拉起本地接口");
            com.douyin.im.LocalApi.start();
        }
        /*
         * 外部 API 模式：回到前台时也把 App 自己的代聊补起来。
         * 系统挂后台久了会把线程收走，和上面本地接口同一个道理。
         */
        com.douyin.im.ApiBrain.refresh();
        home.refresh();
        if (!AppState.convs.isEmpty()) {
            chats.ensureLoaded();
            send.refreshConvs();
        }
    }

    /**
     * 返回键：先给登录器，再给当前页，最后才退出。
     *
     * 之前没有这个方法 —— 所以登录层开着的时候按返回，系统直接 finish 掉
     * Activity，用户看到的就是「点返回把整个应用退了」（他截图里那一步）。
     * overlay 只是加在 content 上的一层 View，它拦不到 key event。
     */
    @Override
    public void onBackPressed() {
        try {
            if (settings != null && settings.loginOpen()) {
                if (settings.loginBack()) return;
            }
        } catch (Throwable ignored) { }
        /*
         * 在设置页按返回：回到仪表盘，而不是退出。
         *
         * 用户的预期是「返回上一级」；只有已经在首页时才该退出。
         */
        if (cur != PAGE_HOME) {
            gotoPage(PAGE_HOME);
            return;
        }
        super.onBackPressed();
    }

    /** 进程被回收前把当前页存下来，onCreate 用它还原，避免回来被冲回首页。 */
    @Override
    protected void onSaveInstanceState(android.os.Bundle out) {
        super.onSaveInstanceState(out);
        out.putInt("dshim_page", cur);
    }

    @Override
    protected void onPause() {
        super.onPause();
        // 退到后台就把计数落盘：不这么做，用户杀进程就丢一截
        Stats.flush(true);
    }

    @Override
    protected void onDestroy() {
        Stats.flush(true);
        KeepAliveService.setSink(null);
        if (cacheTicker != null) {
            cacheTicker.removeCallbacksAndMessages(null);
            cacheTicker = null;
        }
        if (dshTicker != null) {
            dshTicker.removeCallbacksAndMessages(null);
            dshTicker = null;
        }
        super.onDestroy();
    }

    // ------------------------------------------------------------ 昵称

    /** 隐藏 WebView，用来走网页端的签名器查昵称；发包页刷新也要用它 */
    public NickWeb nick;

    /** 页面里要用网页签名器时统一走这里，保证 WebView 已建好并挂在内容视图上 */
    public NickWeb ensureNick() {
        if (nick == null) {
            nick = new NickWeb(this);
            nick.attach((ViewGroup) findViewById(android.R.id.content));
        }
        return nick;
    }

    /** 给页面用的公开入口：手动刷新会话列表之后也要走一遍网页补昵称。 */
    /** 让聊天页重新过滤一遍（隐藏/恢复会话之后调，第 3 条） */
    public void refreshChats() {
        if (chats != null) {
            try { chats.refilter(); } catch (Throwable ignored) { }
        }
    }

    public void refreshNames() {
        try { refreshNamesByWeb(); } catch (Throwable ignored) { }
    }

    /**
     * 读一次我自己佩戴的聊天气泡（README-bubble.md）。
     *
     * 为什么要单独走原生请求，而不是复用上面那套 WebView：
     * WebView 那套是「先打开 /chat 页面、再用页面里的签名器打接口」，慢且依赖网络；
     * 而 im_bubble_id 这三个字段是普通资料字段，带 cookie 直接 GET 就有。
     * 用户 m06859 报「发出去还是没气泡」，根因就是 WebView 那条路一次都没成功拿到 id。
     *
     * 拿不到就什么都不做 —— 保持上一次的结果，别把已有的值清掉。
     */
    public void syncBubble() {
        final String cookie = AppState.cookie;
        if (cookie == null || cookie.trim().isEmpty()) return;
        new Thread(new Runnable() {
            public void run() {
                String[] b = null;
                try {
                    b = ProfileApi.selfBubble(cookie);
                } catch (Throwable ignored) { }
                if (b == null || b[0] == null || b[0].isEmpty() || "0".equals(b[0])) return;
                final String id = b[0];
                final String src = b[1];
                final String host = b[3];
                long exp = 0L;
                try {
                    exp = Long.parseLong(b[2] == null || b[2].isEmpty() ? "0" : b[2]);
                } catch (Throwable ignored) { }
                final long fexp = exp;
                if (id.equals(AppState.bubbleId) && fexp == AppState.bubbleExp) return;
                /*
                 * 拿到的 id 先验一下在服务端库里有不有 —— 没有就别存，
                 * 免得每条消息都塞一个查不到的气泡 id（对方看到的是没气泡，白费流量）。
                 */
                boolean exists = ProfileApi.bubbleExists(cookie, id);
                final boolean fexists = exists;
                runOnUiThread(new Runnable() {
                    public void run() {
                        com.douyin.im.Bubble.remember(id, src, fexp);
                        /*
                         * 只提示，不拦。
                         *
                         * detail_list 查不到 ≠ 一定不渲染：README-pure-python-send 实测过
                         * 用户自己的 id 在 detail_list 返回空、但发出去对方照样看到粉色花边
                         * （客户端那条渲染分支走的是消息里的 hint，不是这个接口）。
                         * 所以这个校验只用来给日志多一句人话，不能拿它否掉注入。
                         */
                        LogStore.add("气泡(" + host + ")：" + com.douyin.im.Bubble.describe()
                                + " · id=" + id
                                + (fexists ? "" : "（detail_list 查不到，仍按原样注入）"));
                        settings.refreshCookie();
                    }
                });
            }
        }, "bubble-sync").start();
    }

    private void refreshNamesByWeb() {
        refreshNamesByWeb(false);
    }

    /**
     * @param onlyMissing true = 常驻缓存 ticker 用：只拉「昵称还缺」的会话，
     *        一个都不缺就直接 return（NickWeb.doFetch 不会 loadUrl），也不拉自己的资料、
     *        不同步气泡 —— 稳定态零网络请求。false = 手动/进聊天页全量刷新。
     */
    private void refreshNamesByWeb(boolean onlyMissing) {
        if (!onlyMissing) syncBubble();
        if (AppState.convs.isEmpty()) return;
        if (nick == null) {
            nick = new NickWeb(this);
            nick.attach((ViewGroup) findViewById(android.R.id.content));
        }
        final NickWeb nick = this.nick;
        java.util.List<String> secs = new java.util.ArrayList<String>();
        final java.util.List<ImClient.Conv> snapSecs;
        synchronized (AppState.convs) {
            snapSecs = new java.util.ArrayList<ImClient.Conv>(AppState.convs);
        }
        for (ImClient.Conv cv : snapSecs) {
            if (cv.type == 2) continue;
            // 已有真名的跳过；只有空 / "uid xxx" 占位才需要重新拉
            if (onlyMissing && cv.name != null && !cv.name.isEmpty()
                    && !cv.name.startsWith("uid ")) continue;
            if (cv.secUid != null && !cv.secUid.isEmpty()) secs.add(cv.secUid);
        }
        if (!onlyMissing && AppState.selfSecUid != null && !AppState.selfSecUid.isEmpty()
                && !secs.contains(AppState.selfSecUid)) {
            secs.add(AppState.selfSecUid);
        }
        if (secs.isEmpty()) return;
        final String mySec = AppState.selfSecUid == null ? "" : AppState.selfSecUid;
        // onlyMissing 时不拉自己（wantSelf=false），避免清空并重拉 self 资料
        nick.fetch(secs, AppState.cookie, !onlyMissing, new NickWeb.Callback() {
            public void onNames(final java.util.Map<String, String> bySec, final String raw) {
                runOnUiThread(new Runnable() {
                    public void run() {
                        int hit = 0;
                        java.util.Map<String, String> idMap = nick.ids;
                        // 快照遍历：后台缓存 ticker 和聊天页刷新线程会改 convs，
                        // 直接遍历原 ArrayList 会 ConcurrentModificationException（m07806-2/4）
                        final java.util.List<ImClient.Conv> snapNames;
                        synchronized (AppState.convs) {
                            snapNames = new java.util.ArrayList<ImClient.Conv>(AppState.convs);
                        }
                        for (ImClient.Conv cv : snapNames) {
                            if (cv.type == 2) continue;
                            String n = bySec.get(cv.secUid);
                            if (n != null && !n.isEmpty()) { cv.name = n; hit++; }
                            String dy = (idMap == null) ? null : idMap.get(cv.secUid);
                            if (dy != null && !dy.isEmpty()) cv.douyinId = dy;
                        }
                        String mine = nick.selfNick;
                        if (mine == null || mine.isEmpty()) mine = bySec.get(mySec);
                        if (mine != null && !mine.isEmpty()) {
                            AppState.myNick = mine;
                            ImClient.selfNameCache = mine;
                            AppState.save("selfName", mine);
                            LogStore.add("我的昵称：" + mine);
                        }
                        if (nick.selfId != null && !nick.selfId.isEmpty()) {
                            AppState.selfDouyinId = nick.selfId;
                            AppState.save("selfDouyinId", nick.selfId);
                            LogStore.add("DY: " + nick.selfId);
                        }
                        // 我的真实头像：profile/self 的 avatar_larger
                        if (nick.selfAvatar != null && !nick.selfAvatar.isEmpty()
                                && !nick.selfAvatar.equals(AppState.myAvatar)) {
                            AppState.myAvatar = nick.selfAvatar;
                            AppState.save("selfAvatar", nick.selfAvatar);
                            LogStore.add("我的头像已同步");
                        }
                        // 注册时间：只有 profile/self 的 register_time 是真值
                        if (nick.selfReg != null && !nick.selfReg.isEmpty()) {
                            try {
                                long rt = Long.parseLong(nick.selfReg);
                                if (rt > 0 && rt != AppState.myRegisterTime) {
                                    AppState.myRegisterTime = rt;
                                    AppState.sp().edit().putLong("selfReg", rt).apply();
                                    LogStore.add("注册时间：" + fmtDay(rt));
                                }
                            } catch (Throwable ignored) { }
                        }
                        /*
                         * 气泡千万别在这里同步（用户 m07011：「第一次发的有气泡，后面就没有了」）。
                         *
                         * 这段原先是「WebView 那条路拿到 im_bubble_id 就覆盖」。问题在于
                         * 那个 WebView 经常拿不到（签名器失败 / 返回 {err:...}），这时
                         * nick.selfBubbleId 还是初值空串，而 `!"" .equals(已存id)` 恰好成立
                         * —— 于是每一次昵称刷新都把刚同步好的气泡清成空。
                         * 表现就是第一条有气泡、第二条开始全没了。
                         *
                         * 现在唯一的气泡来源是 syncBubble()（原生 profile/self），
                         * 它拿不到就什么都不做，不会清值。
                         */
                        if (hit > 0) {
                            LogStore.add("昵称拿到 " + hit + " 个");
                            chats.ensureLoaded();
                            send.refreshConvs();
                        }
                        home.refresh();
                    }
                });
            }
        });
    }

    /**
     * 拉「自己」的实名 / 手机号 / 归属地。
     *
     * 这三样只能走 App 侧接口（cookie 有效就行，不校验 argus）：
     *   privacy/info/query  catalog 201 AUTH_INFO / 100 ACCOUNT_MOBILE（aid=1128 必带）
     *   profile/self        store_region（cn-xx），老的 ip_location 服务端已经不发
     * 服务端限流约 8~10 次后开始回 status_code 8，所以只在结果为空时重试，
     * 拿到就落盘，下次启动直接用 SharedPreferences 里的值。
     */
    void syncProfileExtra() {
        final String ck = AppState.cookie == null ? "" : AppState.cookie;
        if (ck.isEmpty() || AppState.uid.isEmpty()) return;
        new Thread(new Runnable() {
            public void run() {
                boolean dirty = false;
                try {
                    if (AppState.myRealName.isEmpty() || AppState.myIdCard.isEmpty()) {
                        String[] rn = ProfileApi.realNameAndId(ck);
                        if (rn != null && rn.length == 2) {
                            if (!rn[0].isEmpty() && !rn[0].equals(AppState.myRealName)) {
                                AppState.myRealName = rn[0];
                                AppState.save("realName", rn[0]);
                                dirty = true;
                            }
                            if (!rn[1].isEmpty() && !rn[1].equals(AppState.myIdCard)) {
                                AppState.myIdCard = rn[1];
                                AppState.save("idCard", rn[1]);
                                dirty = true;
                            }
                        }
                    }
                    if (AppState.myMobile.isEmpty()) {
                        String mb = ProfileApi.mobile(ck);
                        if (!mb.isEmpty()) {
                            AppState.myMobile = mb;
                            AppState.save("mobile", mb);
                            dirty = true;
                        }
                    }
                    if (AppState.myRegionCode.isEmpty()) {
                        String rg = ProfileApi.selfRegion(ck);
                        if (!rg.isEmpty()) {
                            AppState.myRegionCode = rg;
                            AppState.myRegion = ProfileApi.regionName(rg);
                            AppState.save("regionCode", rg);
                            AppState.save("region", AppState.myRegion);
                            dirty = true;
                        }
                    }
                    /*
                     * 二级归属地（省·市）：README8 说它在 user.profile_info.ip_location_v2，
                     * 和外层 ip_location 不在同一层，所以单独一个请求单独解析。
                     */
                    if (AppState.myRegionDetail.isEmpty()) {
                        String rd = ProfileApi.selfRegionDetail(ck);
                        if (!rd.isEmpty()) {
                            AppState.myRegionDetail = rd;
                            AppState.save("regionDetail", rd);
                            dirty = true;
                        }
                    }
                    // 注册时间原文（接口给的是字符串，比时间戳更准）
                    if (AppState.myRegisterText.isEmpty()) {
                        String rt = ProfileApi.registerTimeText(ck);
                        if (!rt.isEmpty()) {
                            AppState.myRegisterText = rt;
                            AppState.save("regText", rt);
                            dirty = true;
                        }
                    }
                } catch (Throwable e) {
                    LogStore.add("资料补充失败：" + e);
                }
                if (!dirty) return;
                runOnUiThread(new Runnable() {
                    public void run() {
                        home.refresh();
                    }
                });
            }
        }).start();
    }


    /** 秒级时间戳 → 「2019-08-14 10:28:12」；0 或非法返回「—」 */
    static String fmtDay(long sec) {
        if (sec <= 0) return "—";
        try {
            return new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.CHINA)
                    .format(new java.util.Date(sec * 1000L));
        } catch (Throwable e) {
            return "—";
        }
    }

    /**
     * 用隐藏 WebView 的签名器去 POST 一个 web 接口，同步等结果。
     *
     * 改昵称/改头像的接口 /aweme/v1/commit/user/ 用网页 sessionid 直接打一律 403，
     * 只有页面里带 a_bogus 签名的 /aweme/v1/web/commit/user/ 能过。
     *
     * @param tag  "nickname" / "avatar"，只用来区分日志
     * @param form 形如 "uid=123&nickname=abc"，会解析成 map 交给页面
     */
    public String signCommit(String tag, String form) {
        if (nick == null) {
            nick = new NickWeb(this);
            nick.attach((ViewGroup) findViewById(android.R.id.content));
        }
        final java.util.Map<String, String> map = new java.util.LinkedHashMap<String, String>();
        for (String kv : form.split("&")) {
            int at = kv.indexOf('=');
            if (at <= 0) continue;
            String k = kv.substring(0, at);
            String v = kv.substring(at + 1);
            try { v = java.net.URLDecoder.decode(v, "UTF-8"); } catch (Exception ignored) { }
            map.put(k, v);
        }
        final java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
        final String[] out = new String[]{""};
        nick.signPost("/aweme/v1/web/commit/user/", map, tag, new NickWeb.PostCb() {
            public void onResult(String t, String json) {
                out[0] = json == null ? "" : json;
                latch.countDown();
            }
        });
        try { latch.await(25, java.util.concurrent.TimeUnit.SECONDS); } catch (Exception ignored) { }
        return ImClient.briefResp(out[0]);
    }

    // ------------------------------------------------------------ 系统设置

    /** 导出 cookie 到剪贴板（我的页 / 设置页共用）。 */
    public void exportCookie() {
        String ck = AppState.cookie == null ? "" : AppState.cookie;
        if (ck.isEmpty()) {
            Toast.makeText(this, "还没有 cookie，先登录", Toast.LENGTH_SHORT).show();
            return;
        }
        android.content.ClipboardManager cm = (android.content.ClipboardManager)
                getSystemService(CLIPBOARD_SERVICE);
        cm.setPrimaryClip(android.content.ClipData.newPlainText("cookie", ck));
        LogStore.add("📋 cookie 已复制到剪贴板（" + ck.length() + " 字）");
        Toast.makeText(this, "cookie 已复制", Toast.LENGTH_SHORT).show();
    }

    public void ignoreBattery() {
        try {
            Intent it = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
            it.setData(Uri.parse("package:" + getPackageName()));
            startActivity(it);
            LogStore.add("→ 已打开电池优化白名单设置，把抖IM 设为「不限制」");
        } catch (Exception e) {
            try {
                startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
                LogStore.add("→ 已打开电池优化列表，找到抖IM 设为不限制");
            } catch (Exception e2) {
                Toast.makeText(this, "打不开设置：" + e2, Toast.LENGTH_SHORT).show();
            }
        }
    }

    public void askNotification() {
        if (Build.VERSION.SDK_INT >= 33) {
            try {
                requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 1001);
            } catch (Exception ignored) { }
        }
    }

    /**
     * 以前是「设置页/悬浮球用当前选中的会话」，悬浮球删掉之后只剩一个用处：
     * 发卡页要个默认会话。直接取列表第一个，没有就 null。
     */
    public ImClient.Conv pickedConv() {
        return AppState.convs.isEmpty() ? null : AppState.convs.get(0);
    }

    /** 聊天页当前打开的会话（导出聊天记录时优先用它）。 */
    public ImClient.Conv openedConv() {
        try {
            return chats == null ? null : chats.currentConv();
        } catch (Throwable e) {
            return null;
        }
    }

    /** 毫秒 → 3h21m / 12m05s */
    private static String hms(long ms) {
        long sec = ms / 1000L;
        long h = sec / 3600L;
        long m = (sec % 3600L) / 60L;
        long s = sec % 60L;
        if (h > 0) return h + "h" + (m < 10 ? "0" : "") + m + "m";
        if (m > 0) return m + "m" + (s < 10 ? "0" : "") + s + "s";
        return s + "s";
    }

}
