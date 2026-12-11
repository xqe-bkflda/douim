package com.douyin.im;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.net.Uri;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/**
 * 登录器 —— 用 WebView 登平台账号，登录完把凭据抓回来。
 *
 * 为什么必须放在 App 里，而不是像 xdpool 那样起一个本地服务
 * ------------------------------------------------------
 * xdpool 跑在 dsh 里，它可以起 HTTP 服务、把登录页开到 127.0.0.1:随机端口，
 * 再用浏览器打开。抖IM 是手机上独立的 App —— 起服务也能起，但没必要：
 * WebView 本来就在同一个进程里，{@link CookieManager} 直接就能读到 HttpOnly 的
 * cookie（豆包的 sessionid 就是这类，页面 JS 一个字节都看不到），
 * 而拦回调只用一个 {@link WebViewClient#shouldOverrideUrlLoading} 就够。
 * 少一个服务、少一个端口、少一份失败面。
 *
 * 两种登录的收尾不一样：
 *   browser  页面停在平台首页，说明登录完了 → 去 CookieManager 取罐
 *   oauth    平台 302 到回调地址 → 在发出去之前拦住，把 code 拿出来
 */
public final class LoginRunner {

    /** 登录结果回调 */
    public interface Done {
        /** ok=true 时 value 是凭据（cookie 头 / JSON / code） */
        void onDone(boolean ok, String value, String reason);
    }

    private final Activity act;
    private final LoginChannels.Channel ch;

    private FrameLayout overlay;
    private WebView web;
    private boolean finished;

    /** 可选：指定打开的起始 URL（超级麦吉要直接进项目页，不是首页） */
    public String openUrl;

    public LoginRunner(Activity a, LoginChannels.Channel c) {
        act = a;
        ch = c;
    }

    // ================================================================ 打开

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    public void start(final Done done) {
        /*
         * 全屏盖一层，不用独立 Activity。
         *
         * 独立 Activity 要在 Manifest 里注册（这个工程是手写 Manifest），
         * 而且登录完还得把结果回传给主界面 —— 一层 overlay 省掉这两件事，
         * 用户看到的也只是「弹出一个页面」。
         */
        overlay = new FrameLayout(act);
        overlay.setBackgroundColor(0xFF0E1621);

        LinearLayout col = new LinearLayout(act);
        col.setOrientation(LinearLayout.VERTICAL);
        overlay.addView(col, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT));

        // ---- 顶栏：关掉 + 平台名 + 状态
        LinearLayout bar = new LinearLayout(act);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(Ui.dp(act, 12), Ui.statusBar(act) + Ui.dp(act, 6),
                Ui.dp(act, 12), Ui.dp(act, 8));

        TextView close = Ui.tv(act);
        close.setText("✕");
        close.setTextSize(18);
        close.setTextColor(Palette.INK);
        close.setPadding(Ui.dp(act, 4), Ui.dp(act, 4), Ui.dp(act, 12), Ui.dp(act, 4));
        close.setClickable(true);
        close.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { close(false, "已取消", done); }
        });
        bar.addView(close);

        TextView title = Ui.tv(act);
        title.setText(ch.name);
        title.setTextSize(15);
        Ui.bold(title);
        title.setTextColor(Palette.INK);
        bar.addView(title, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        final TextView state = Ui.tv(act);
        state.setText(ch.oauth() ? "等授权" : "等登录");
        state.setTextSize(10);
        state.setTextColor(Palette.INK_FAINT);
        bar.addView(state);
        col.addView(bar, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));

        /*
         * 操作条移到顶栏下面，不再放在底部。
         *
         * 原来在底部，被 App 自己的 dock 压住，点不到（用户截图里那两条按钮
         * 有一半在导航栏底下）。放上面之后还有个附带好处：手指不用跨过整个
         * 网页去够它 —— 登录页通常要滚，底部的固定条会一直挡着内容。
         */
        LinearLayout ops = new LinearLayout(act);
        ops.setOrientation(LinearLayout.HORIZONTAL);
        ops.setPadding(Ui.dp(act, 12), 0, Ui.dp(act, 12), Ui.dp(act, 8));

        ops.addView(HudKit.action(act, "取凭据", true,
                new View.OnClickListener() {
                    public void onClick(View v) { tryHarvest(state, done); }
                }), Ui.weight(1));
        ops.addView(Ui.space(act, 8));
        final String[] mode = new String[]{"手机"};
        ops.addView(HudKit.action(act, "手机模式", false,
                new View.OnClickListener() {
                    public void onClick(View v) {
                        /*
                         * 手机 / 电脑模式切换。
                         *
                         * 只改 UA 是没用的 —— 这是一条踩实的结论。厂商页面判断
                         * 「这是不是电脑」看的不止 UA：
                         *   · window.innerWidth / screen.width（手机约 380，电脑 1440+）
                         *   · devicePixelRatio（手机 2~3，电脑 1）
                         *   · ontouchstart 是否存在
                         *   · navigator.platform / userAgentData.mobile
                         * 所以这里除了换 UA，还要把 viewport 宽改成桌面尺寸、
                         * 注入脚本把 navigator 和 screen 上的那几个值改掉。
                         * WebSettings 的 setUseWideViewPort + setLoadWithOverviewMode
                         * 负责排版，注入脚本负责指纹，缺一样就还是手机版。
                         */
                        boolean toDesktop = "手机".equals(mode[0]);
                        mode[0] = toDesktop ? "电脑" : "手机";
                        applyMode(mode[0], (android.widget.Button) v);
                        web.reload();
                    }
                }), Ui.weight(1));
        ops.addView(Ui.space(act, 8));
        ops.addView(HudKit.action(act, "取消", false,
                new View.OnClickListener() {
                    public void onClick(View v) { close(false, "已取消", done); }
                }), Ui.weight(1));

        col.addView(ops, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));

        // ---- 进度提示条
        TextView tip = Ui.tv(act);
        /*
         * 提示条只写用户要做的事。
         *
         * 之前这里把 ch.note 直接拼上去，而 note 是给开发看的实现说明
         * （「腾讯 CodeBuddy 的端点；上游强制 stream，非流式请求会被拒」
         * 「令牌在 localStorage 的 authorization，不在 cookie 里」
         * 「用登录 cookie 里的 uaa-token 拉科研模型表」……），
         * 结果这些全显示在登录页顶上，用户看到的是后台细节。
         */
        tip.setText(ch.oauth()
                ? "在下面完成授权，完成后会自动回来"
                : "在下面登录，登完点「取凭据」");
        tip.setTextSize(10);
        tip.setTextColor(Palette.INK_DIM);
        tip.setPadding(Ui.dp(act, 14), 0, Ui.dp(act, 14), Ui.dp(act, 8));
        col.addView(tip);

        // ---- WebView
        web = new WebView(act);
        WebSettings ws = web.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);          // 魔法师的令牌在 localStorage
        ws.setDatabaseEnabled(true);
        ws.setLoadWithOverviewMode(true);
        ws.setUseWideViewPort(true);
        ws.setSupportZoom(false);
        ws.setBuiltInZoomControls(false);
        ws.setMediaPlaybackRequiresUserGesture(true);
        ws.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        if (ch.ua != null && !ch.ua.isEmpty()) ws.setUserAgentString(ch.ua);

        CookieManager cm = CookieManager.getInstance();
        cm.setAcceptCookie(true);
        cm.setAcceptThirdPartyCookies(web, true);

        web.setWebViewClient(new WebViewClient() {
            /**
             * OAuth：回调必须在**发出去之前**拦住。
             *
             * 这个 redirect_uri 是平台那边登记死的，我们没法改；如果让它真的
             * 发出去，服务端会把 code 消费掉（是一次性的），我们再去换就晚了。
             * 所以见到回调路径就 return true —— 请求不发，URL 里的 code 还在。
             */
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest req) {
                String url = req == null || req.getUrl() == null ? "" : req.getUrl().toString();
                if (ch.oauth() && isCallback(url)) {
                    state.setText("已拦到授权码");
                    onOauthCallback(url, done);
                    return true;
                }
                return false;
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView v, String url) {
                if (ch.oauth() && isCallback(url)) {
                    state.setText("已拦到授权码");
                    onOauthCallback(url, done);
                    return true;
                }
                return false;
            }

            @Override
            public void onPageStarted(WebView v, String url, Bitmap f) {
                if (ch.oauth() && isCallback(url)) {
                    onOauthCallback(url, done);
                }
                // 文档一开跑就注入指纹，越早越好（见 applyMode 的注释）
                injectFingerprint();
            }

            @Override
            public void onPageFinished(WebView v, String url) {
                if (finished) return;
                /*
                 * 只有 oauth 这条能自动收：平台 302 到回调地址这件事本身
                 * 就代表「授权完成」，那是明确的信号。
                 *
                 * browser 这条**绝对不能自动取**。这是用户骂的那件事：
                 * 页面每加载完一次（包括跳到登录页的中间页、加载一个 iframe、
                 * 点一下按钮跳转）都会触发 onPageFinished，而自动取只要
                 * 看到「必需字段里有一部分」就当成登录成功，把整个页面关掉 ——
                 * 用户手机上看到的就是「我还没登录，它自己退出来了」。
                 *
                 * 登录完成没有可靠的信号。cookie 是全量累积的，
                 * 登录页本身就带一堆 cookie，没法从「cookie 有变化」推断登录成功。
                 * 所以这一步只能交给用户：点「取凭据」。
                 */
                if (ch.oauth() && isCallback(url)) {
                    onOauthCallback(url, done);
                }
            }
        });

        col.addView(web, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        ViewGroup root = act.findViewById(android.R.id.content);
        root.addView(overlay, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT));

        String url = (openUrl != null && !openUrl.isEmpty())
                ? openUrl : ch.urlForLogin();
        web.loadUrl(url);
        LogStore.add("API: 打开 " + ch.name + " 登录页");
    }

    /**
     * 手机 / 电脑模式。
     *
     * 只换 UA 一定没用 —— 这是实测结论，不是猜测。厂商判断「是不是电脑」至少还看：
     *   window.innerWidth、screen.width/height、devicePixelRatio、
     *   ontouchstart 是否存在、navigator.platform、navigator.userAgentData.mobile
     * 手机的宽度约 380、DPR 2.6、有 touch；桌面 1440+、DPR 1、没有 touch。
     * 只改 UA 的话，页面拿 innerWidth 一量就知道还是手机，照样给手机版。
     *
     * 所以这里三件事一起做：
     *   ① UA 换成桌面 Chrome
     *   ② WebSettings 的 viewport 切成桌面（useWideViewPort + overviewMode + 初始缩放）
     *   ③ 用 evaluateJavascript 在文档开始前把指纹改掉（documentStart 脚本）
     * WebView 没有 addDocumentStartJavaScript，只能在 onPageStarted 里尽早注入；
     * 对绝大多数登录页（React/Vue 挂载前先量一遍）够用，
     * 量得特别早的页面会先闪一下手机版再变 —— 可以接受，重载一次就稳定了。
     */
    private void applyMode(String mode, android.widget.Button btn) {
        boolean desktop = "电脑".equals(mode);
        btn.setText(desktop ? "电脑模式" : "手机模式");
        if (web == null) return;
        WebSettings ws = web.getSettings();
        String ua = desktop
                ? "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                  + "(KHTML, like Gecko) Chrome/147.0.0.0 Safari/537.36"
                : (ch.ua != null && !ch.ua.isEmpty() ? ch.ua
                   : "Mozilla/5.0 (Linux; Android 14; 25082RNC1C) AppleWebKit/537.36 "
                     + "(KHTML, like Gecko) Chrome/147.0.0.0 Mobile Safari/537.36");
        ws.setUserAgentString(ua);
        if (desktop) {
            ws.setUseWideViewPort(true);
            ws.setLoadWithOverviewMode(true);
            ws.setTextZoom(100);
            web.setInitialScale(100);
        } else {
            ws.setUseWideViewPort(true);
            ws.setLoadWithOverviewMode(true);
            ws.setTextZoom(100);
            web.setInitialScale(0);
        }
        desktopMode = desktop;
        injectFingerprint();
    }

    /**
     * 把「桌面指纹」注入当前文档；手机模式则把注入过的值还原。
     *
     * 用 Object.defineProperty 覆盖 getter，而不是给 navigator 赋一个新对象 ——
     * 后者在 Chrome 里对 navigator 的多数属性无效（只读）。
     */
    private void injectFingerprint() {
        if (web == null) return;
        if (!desktopMode) {
            web.evaluateJavascript(
                    "(function(){try{delete window.__douimDesktop}catch(e){}"
                    + "try{document.documentElement.style.zoom=''}catch(e){}"
                    + "window.dispatchEvent(new Event('resize'));}catch(e){}})()", null);
            return;
        }
        String js = "(function(){"
                + "if(window.__douimDesktop)return;window.__douimDesktop=1;"
                + "var d=(o,k,v)=>{try{Object.defineProperty(o,k,{get:function(){return v},configurable:true})}catch(e){}};"
                + "d(navigator,'platform','Win32');"
                + "d(navigator,'maxTouchPoints',0);"
                + "d(navigator,'vendor','Google Inc.');"
                + "try{if(navigator.userAgentData)d(navigator.userAgentData,'mobile',false)}catch(e){}"
                + "d(screen,'width',1920);d(screen,'height',1080);"
                + "d(screen,'availWidth',1920);d(screen,'availHeight',1040);"
                + "d(window,'devicePixelRatio',1);"
                + "d(window,'innerWidth',1536);d(window,'innerHeight',864);"
                + "d(window,'outerWidth',1536);d(window,'outerHeight',824);"
                + "try{delete window.ontouchstart}catch(e){}"
                + "try{Object.defineProperty(window,'ontouchstart',{value:undefined,configurable:true})}catch(e){}"
                + "window.dispatchEvent(new Event('resize'));"
                + "})()";
        web.evaluateJavascript(js, null);
    }

    /** 当前是不是桌面模式 */
    private boolean desktopMode;

    /** 登录层是否还开着（宿主按返回键时要先问这个） */
    public boolean isOpen() {
        return overlay != null && overlay.getParent() != null && !finished;
    }

    /**
     * 吃掉一次返回键。
     *
     * 返回 true 表示「这一次返回我处理了，宿主别再往上抛」。
     * 处理方式是：网页还能后退就先后退（用户在登录页里点了几层，返回该回到上一页），
     * 已经到底了才关掉整个登录层。
     */
    public boolean back() {
        if (!isOpen()) return false;
        try {
            if (web != null && web.canGoBack()) {
                web.goBack();
                return true;
            }
        } catch (Throwable ignored) { }
        close(false, "已取消", null);
        return true;
    }

    // ================================================================ 取凭据

    /** browser：按 read 规则取 */
    private void tryHarvest(TextView state, Done done) {
        if (finished) return;
        String rule = ch.read == null ? "" : ch.read;
        if (rule.startsWith("js:")) {
            final String js = rule.substring(3);
            final TextView st = state;
            /*
             * 用 evaluateJavascript 的**回调**取结果。
             *
             * 之前这里是绕道 document.title 的：注入一段 JS 把结果写进标题，
             * 350ms 后再 getTitle() 读回来。两个问题：
             *   ① 页面自己有路由/标题管理时会把它改回去，读到的还是原标题；
             *   ② 固定 350ms 对慢设备太短，JS 还没跑完就去读了。
             * 用户点了「取凭据」没反应、一直停在「还没取到」，就是这两条。
             *
             * ValueCallback 是 evaluateJavascript 自己的返回值通道，不走页面
             * 状态，也没有时序问题。结果会被包成 JSON 字符串（带引号、内部
             * 转义），所以下面要解开一层。
             *
             * 仍然不用 addJavascriptInterface：那个接口对页面上所有脚本可见，
             * 往第三方登录页上挂 Java 对象是主动送攻击面。这里是我调页面、
             * 页面回值给我，方向是单向的。
             */
            String wrapper = "(function(){try{return String((" + js + ")||'');}"
                    + "catch(e){return 'ERR:'+(e&&e.message?e.message:e);}})()";
            web.evaluateJavascript(wrapper, new android.webkit.ValueCallback<String>() {
                public void onReceiveValue(String raw) {
                    if (finished) return;
                    String val = unquote(raw);
                    if (val.startsWith("ERR:")) {
                        st.setText("取不到：" + val.substring(4));
                        return;
                    }
                    if (val.isEmpty() || "null".equals(val) || "undefined".equals(val)) {
                        /*
                         * JS 里没找到令牌（键名不同、或根本没存 localStorage），
                         * 但页面已经登录了 —— 这时候 cookie 里一定有会话。
                         *
                         * 以前这里直接回一句「页面里没有登录凭据」就结束了，
                         * 用户明明已经在页面里能用，却被判成没登录。
                         * 现在退回取整罐 cookie：有 cookie 就交给上层，
                         * 一并有 JWT 时把两者拼在一起，谁需要哪个都能用。
                         */
                        String jar = jarOf(ch.loginUrl);
                        if (jar != null && !jar.trim().isEmpty()) {
                            st.setText("已取到 cookie");
                            LogStore.add("API: " + ch.name + " JS 无令牌，改存 cookie（"
                                    + jar.length() + " 字符）");
                            accept(jar, st, done);
                            return;
                        }
                        st.setText("页面上没找到登录态，先确认已经登录");
                        return;
                    }
                    /*
                     * JS 拿到了 JWT，同时把 cookie 也带上。
                     *
                     * 有些平台两个都要：JWT 给网关，cookie 给风控。
                     * 拼成 {jwt, org, nickname, cookie} 一个 JSON，
                     * ApiClient 认 jwt 就发 Bearer，认 cookie 就发 Cookie。
                     */
                    String jar = jarOf(ch.loginUrl);
                    if (jar != null && !jar.trim().isEmpty() && val.startsWith("{")) {
                        int at = val.lastIndexOf('}');
                        if (at > 0) {
                            val = val.substring(0, at)
                                    + ",\"cookie\":\"" + jar.replace("\\", "\\\\").replace("\"", "\\\"")
                                    + "\"}";
                        }
                    }
                    accept(val, st, done);
                }
            });
            return;
        }

        // 默认 / @cookie: —— 取整罐
        String site = ch.loginUrl;
        if (rule.startsWith("@cookie:")) site = rule.substring(8);
        String jar = CookieManager.getInstance().getCookie(site);
        if (jar == null) jar = "";
        if (jar.trim().isEmpty()) {
            state.setText("还没有 cookie，先完成登录");
            return;
        }
        accept(jar, state, done);
    }

    /**
     * 取整罐 cookie。
     *
     * CookieManager 是按 URL 取的，登录页和 API 常常不同域，
     * 所以要按 read 规则里写的站点取；没写就用登录页本身。
     * 取空串返回 null，让调用点自己决定是报错还是继续。
     */
    private static String jarOf(String site) {
        try {
            String s = site == null || site.isEmpty() ? "" : site;
            if (s.isEmpty()) return null;
            String jar = CookieManager.getInstance().getCookie(s);
            if (jar == null || jar.trim().isEmpty()) return null;
            return jar;
        } catch (Throwable e) {
            return null;
        }
    }

    /**
     * 解开 evaluateJavascript 返回值的 JSON 包装。
     *
     * 回调拿到的是 JSON 字面量：字符串带引号且内部转义（"{\"jwt\":\"...\"}"），
     * 空值可能是 "null" 字面量也可能是空串，两种都要能认。
     */
    private static String unquote(String raw) {
        if (raw == null) return "";
        String t = raw.trim();
        if (t.length() >= 2 && t.charAt(0) == '"' && t.charAt(t.length() - 1) == '"') {
            StringBuilder sb = new StringBuilder(t.length());
            for (int i = 1; i < t.length() - 1; i++) {
                char c = t.charAt(i);
                if (c != '\\') { sb.append(c); continue; }
                if (i + 1 >= t.length() - 1) break;
                char n = t.charAt(++i);
                switch (n) {
                    case 'n': sb.append('\n'); break;
                    case 't': sb.append('\t'); break;
                    case 'r': sb.append('\r'); break;
                    case 'b': sb.append('\b'); break;
                    case 'f': sb.append('\f'); break;
                    case 'u':
                        if (i + 4 < t.length()) {
                            try { sb.append((char) Integer.parseInt(t.substring(i + 1, i + 5), 16)); }
                            catch (Throwable ignored) { }
                            i += 4;
                        }
                        break;
                    default: sb.append(n);
                }
            }
            return sb.toString();
        }
        return t;
    }

    /** 拿到凭据之后：检查必需字段，齐了就收工 */
    private void accept(String value, TextView state, Done done) {
        if (finished) return;
        if (ch.need != null && ch.need.length > 0) {
            String missing = "";
            for (String n : ch.need) {
                /*
                 * 必需字段的判断按「名字出现在值里」做，不要求是合法 JSON ——
                 * cookie 罐是 text、js 取回来是 JSON，两种都只是字符串。
                 * 宁可放宽（少判一层）也不要误判成「没登录」，那样用户会反复登。
                 */
                if (value.indexOf(n) < 0) {
                    missing = missing.isEmpty() ? n : (missing + "、" + n);
                }
            }
            /*
             * 缺字段**不再拦下**。
             *
             * 用户能正常聊天，说明登录态是真的，只是凭据结构与预期不同
             * （超级麦吉把 JWT 放在别的 key 下、端砚换了 cookie 名，都会这样）。
             * 以前这里直接 return，界面停在「还缺 jwt」—— 用户看着自己明明
             * 已经登进去了却被判成「没登完」，这就是「我都可以聊天了，他告诉
             * 我不能取」。
             *
             * 现在照收，只在日志里记一句缺了什么，方便以后排查。
             */
            if (!missing.isEmpty()) {
                LogStore.add("API: " + ch.name + " 凭据缺 " + missing + "，仍按已登录处理");
            }
        }
        finished = true;
        state.setText("已取到凭据");
        LogStore.add("API: " + ch.name + " 已取到凭据（" + value.length() + " 字符）");
        close(true, value, done);
    }

    /** oauth：从回调 URL 里取 code */
    private void onOauthCallback(String url, Done done) {
        if (finished) return;
        String code = param(url, "code");
        if (code == null || code.isEmpty()) {
            String err = param(url, "error_description");
            if (err == null || err.isEmpty()) err = param(url, "error");
            if (err != null && !err.isEmpty()) {
                finished = true;
                close(false, "授权失败：" + err, done);
            }
            return;   // 没有 code 也没有 error —— 可能只是中途跳转，继续等
        }
        finished = true;
        close(true, code, done);
    }

    private boolean isCallback(String url) {
        if (url == null || url.isEmpty()) return false;
        if (ch.callbackPath == null || ch.callbackPath.isEmpty()) return false;
        if (url.indexOf(ch.callbackPath) < 0) return false;
        return param(url, "code") != null || param(url, "error") != null
                || param(url, "error_description") != null;
    }

    // ================================================================ 关闭

    private void close(boolean ok, String value, Done done) {
        /*
         * 先摘 WebView 再移除视图。
         *
         * 直接 removeView 不会停掉页面：它还在跑 JS、还在发请求，
         * 而且 WebView 持有 Activity 的引用，不移干净就是一次泄漏。
         */
        if (web != null) {
            try {
                web.stopLoading();
                web.loadUrl("about:blank");
                web.removeAllViews();
                web.destroy();
            } catch (Throwable ignored) { }
            web = null;
        }
        if (overlay != null && overlay.getParent() instanceof ViewGroup) {
            try { ((ViewGroup) overlay.getParent()).removeView(overlay); } catch (Throwable ignored) { }
        }
        overlay = null;
        if (done != null) done.onDone(ok, value, ok ? "" : value);
    }

    // ================================================================ 小件

    private static String param(String url, String key) {
        if (url == null) return null;
        try {
            Uri u = Uri.parse(url);
            String v = u.getQueryParameter(key);
            if (v != null) return v;
        } catch (Throwable ignored) { }
        // 有些平台的回调把参数塞在 fragment 里（#code=...）
        int h = url.indexOf('#');
        if (h >= 0) {
            String frag = url.substring(h + 1);
            for (String kv : frag.split("&")) {
                int e = kv.indexOf('=');
                if (e > 0 && kv.substring(0, e).equals(key)) {
                    return kv.substring(e + 1);
                }
            }
        }
        return null;
    }
}
