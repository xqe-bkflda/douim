package com.douyin.im;

import android.app.Activity;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 书生·端砚的登录页 —— 把 xdpool 自建的那一页搬进 App。
 *
 * 为什么不能像别的平台那样「打开官网主页取 cookie」
 * -------------------------------------------------
 * 端砚的登录是**手机号 + 短信验证码**，而发码接口前面挡着一层
 * 阿里云验证码 SDK：`captchaVerifyParam` 只能由人在真实页面里点/滑产生，
 * 不是算出来的。所以直接 POST 发码会被回 `Human verification failed`。
 *
 * 唯一正确的做法就是 xdpool 那一套：自己写一整页 HTML，把官方 SDK
 * 引进页面里，让用户在**我们的页面里**完成验证码，再把 SDK 给的
 * captchaVerifyParam 转发给端砚的 SSO。
 *
 * 这和「WebView 打开厂商页面」不是一回事：页面是我们写的，
 * 地址是 about:blank / 本机，不加载 chat.intern-ai.org.cn 的任何界面。
 *
 * 协议（全部来自 shenduan-protocol.ts，实测过的）：
 *   SSO      https://sso.openxlab.org.cn
 *   网关      /gw/uaa-be
 *   发码      POST /api/v1/login/getSmsCode     头里带 captchaVerifyParam / sceneId / prefix
 *   登录      POST /api/v1/login/byPhone        body {phone, code, autoLogin:true}
 *   验证码    SceneId 8eq3rdkp，prefix lvtb1n，region cn
 */
public final class ShenduanLogin {

    private static final String SSO = "https://sso.openxlab.org.cn";
    private static final String GW = "/gw/uaa-be";
    private static final String SMS_PATH = "/api/v1/login/getSmsCode";
    private static final String PHONE_PATH = "/api/v1/login/byPhone";
    private static final String SCENE = "8eq3rdkp";
    private static final String PREFIX = "lvtb1n";

    private final Activity act;
    private FrameLayout overlay;
    private WebView web;
    private boolean done;

    public ShenduanLogin(Activity a) {
        act = a;
    }

    public interface Done {
        void onDone(boolean ok, String value, String reason);
    }

    /** 从 WebView 的 CookieManager 抓 uaa-token（HttpOnly，页面 JS 读不到）。 */
    private String grabUaaToken() {
        String[] urls = {
                SSO,
                "https://chat.intern-ai.org.cn",
                "https://www.intern-ai.org.cn",
                SSO + GW
        };
        for (String u : urls) {
            try {
                String c = android.webkit.CookieManager.getInstance().getCookie(u);
                if (c == null) continue;
                java.util.regex.Matcher m = java.util.regex.Pattern
                        .compile("(?:^|;\\s*)uaa-token=([^;]+)").matcher(c);
                if (m.find()) {
                    String v = m.group(1).trim();
                    if (!v.isEmpty()) return v;
                }
            } catch (Throwable ignored) { }
        }
        return "";
    }

    public boolean isOpen() {
        return overlay != null && overlay.getParent() != null && !done;
    }

    public void dismiss() {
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
    }

    public void show(final Done cb) {
        overlay = new FrameLayout(act);
        overlay.setBackgroundColor(0xFFFFFFFF);
        overlay.setClickable(true);

        LinearLayout col = new LinearLayout(act);
        col.setOrientation(LinearLayout.VERTICAL);
        overlay.addView(col, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT));

        // 顶栏：只有一个关闭（页面本身有全部操作）
        LinearLayout bar = new LinearLayout(act);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(0xFFF2F5F9);
        bar.setPadding(Ui.dp(act, 12), Ui.statusBar(act) + Ui.dp(act, 8),
                Ui.dp(act, 12), Ui.dp(act, 8));

        TextView close = Ui.tv(act);
        close.setText("✕ 关闭");
        close.setTextSize(13);
        close.setTextColor(0xFF1A1A1A);
        close.setPadding(Ui.dp(act, 4), Ui.dp(act, 6), Ui.dp(act, 12), Ui.dp(act, 6));
        close.setClickable(true);
        close.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                dismiss();
                if (cb != null) cb.onDone(false, null, "已取消");
            }
        });
        bar.addView(close);

        TextView title = Ui.tv(act);
        title.setText("书生·端砚 登录");
        title.setTextSize(14);
        Ui.bold(title);
        title.setTextColor(0xFF1A1A1A);
        bar.addView(title, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        col.addView(bar, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));

        web = new WebView(act);
        android.webkit.WebSettings ws = web.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setAllowFileAccess(false);
        // 页面是我们注入的 HTML，但验证码 SDK 要从 aliyun 拉脚本，所以要允许网络
        ws.setMixedContentMode(android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW);

        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, String url) {
                // 只放行我们自己的 about:blank；外部链接不接管
                return false;
            }
        });

        /*
         * 页面从 assets 加载：本地文件，不联网拉界面。
         *
         * 用 loadDataWithBaseURL 而不是 loadUrl("file://")：
         * 后者在 API 30+ 默认被禁（allowFileAccess 关着），而且
         * baseUrl 给一个 https 源能让 SDK 的 fetch 走正常的同源策略。
         */
        String html = readAsset("shenduan-login.html");
        if (html == null || html.isEmpty()) {
            dismiss();
            if (cb != null) cb.onDone(false, null, "登录页资源缺失");
            return;
        }
        web.loadDataWithBaseURL(SSO, html, "text/html", "UTF-8", null);

        /*
         * 页面拿到 cookie 之后通过 title 回传（和 LoginRunner 同一个手法：
         * 不挂 addJavascriptInterface，第三方 SDK 在本页里跑，
         * 往上挂能被它调用的 Java 对象是主动送攻击面）。
         */
        web.setWebChromeClient(new android.webkit.WebChromeClient() {
            @Override
            public void onReceivedTitle(WebView v, String t) {
                if (done || t == null) return;
                if (t.startsWith("SDOK:")) {
                    done = true;
                    String payload = android.net.Uri.decode(t.substring(5));
                    /*
                     * byPhone 的 token 不在响应 JSON 里 —— 服务端用 Set-Cookie
                     * 下发 HttpOnly 的 uaa-token，页面 JS 读不到。
                     * 所以登录凭据要在这里从 WebView 的 CookieManager 里补上，
                     * 不然后面 ensureApiKey / webChat 都会报「凭据里没有 uaa-token」。
                     */
                    String realCookie = grabUaaToken();
                    String cred = payload;
                    if (!realCookie.isEmpty() && cred.indexOf("uaa-token=") < 0) {
                        cred = cred + "; uaa-token=" + realCookie;
                    }
                    dismiss();
                    if (cb != null) cb.onDone(true, cred, null);
                } else if (t.startsWith("SDFAIL:")) {
                    // 失败留着页面，让用户重试
                }
            }
        });

        col.addView(web, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        ViewGroup root = act.findViewById(android.R.id.content);
        root.addView(overlay, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT));
    }

    /** 返回键：关页面 */
    public boolean back() {
        if (!isOpen()) return false;
        dismiss();
        return true;
    }

    private String readAsset(String name) {
        try {
            java.io.InputStream in = act.getAssets().open(name);
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            byte[] b = new byte[8192];
            int n;
            while ((n = in.read(b)) > 0) bo.write(b, 0, n);
            in.close();
            return new String(bo.toByteArray(), "UTF-8");
        } catch (Throwable e) {
            return null;
        }
    }
}
