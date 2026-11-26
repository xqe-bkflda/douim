package com.douyin.im;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.view.View;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import android.content.ComponentName;
import android.net.Uri;
import java.util.UUID;

/** 登录页：WebView 强制桌面 UA 打开 PC 抖音首页登录 + 粘贴 cookie 两条路 */
public class LoginActivity extends Activity {

    private WebView web;
    private TextView status;
    private EditText cookieBox;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);

        /*
         * 登录页也要先把 AppState 拉起来。
         *
         * 之前这里从来没调过 init/reload —— 于是 AppState.sp() 是 null、
         * AppState.cookie 是空串。表现就是：明明本地存着 cookie，
         * 「整段粘贴 Cookie」那个框永远是空的，用户每次都得回去翻 F12。
         * 现在先 init 再读盘，下面那段自动填充才有东西可填。
         */
        AppCtx.init(getApplicationContext());
        AppState.init(this);
        AppState.reload();

        // 纯色底：登录页跟主界面同一套表面色，别再单独铺一张极光
        android.widget.FrameLayout shell = new android.widget.FrameLayout(this);
        shell.setBackgroundColor(Palette.PAGE);

        ScrollView sv = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(6), dp(6), dp(6), dp(12));
        sv.addView(root);
        shell.addView(sv, new android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT));

        // ---- 顶部按钮 ----
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setPadding(dp(8), dp(6), dp(8), dp(6));

        // 顶部第一个按钮：抖音一键登录（唤起 App 借登录态，不扫码）
        Button ssoBtn = Ui.btn(this);
        ssoBtn.setText("抖音一键登录");
        ssoBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { ssoLogin(); }
        });
        // 和其它按钮一样是黑灰玻璃（用户 m03733-5：别单独发白）
        style(ssoBtn, Glass.PILL_GHOST);
        bar.addView(ssoBtn, btnLp(0));

        Button loginPage = Ui.btn(this);
        loginPage.setText("PC登录页");
        loginPage.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                web.loadUrl("https://www.douyin.com/");   // PC 首页，右上角有登录
            }
        });
        style(loginPage, Glass.PILL_GHOST);
        bar.addView(loginPage, btnLp(8));

        /*
         * 顶栏只留两个入口（用户 m03733 第 5 条）。
         *
         * 「抓取Token」「完成」原来也挤在这排：四个按钮各占 1/4 宽，
         * 中文二字标题被压得只剩两行，而且「完成」和下面的流程混在一起看不懂。
         * 现在抓取归到 cookie 那一排、完成归到结果弹窗里，顶栏只负责「怎么登」。
         */
        root.addView(bar);

        status = Ui.tv(this);
        /*
         * 方法说明（用户 m03733-5 给的原文，照抄）。
         *
         * 之前那句「方式A/方式B」太简，用户不知道点哪个、也不知道
         * 「保存登录状态」这个开关能把 cookie 撑到 60 天。
         */
        status.setText("方法A：通过手机号验证后扫码登录抖音网页版，记得点击网页版的"
                + "\u201c我的\u201d\u2192\u201c保存登录状态\u201d这个开关，开启后理论上这个曲奇可以坚持60天"
                + "（如果你突然发现APP的登录态没了，重新用手机号登录即可，不需要重新扫码）"
                + "\n\n方法B：调用抖音内部接口进行一键登录"
                + "（一般抖音有签名验证，大概率失败，我只是放在这装b\ud83d\ude0e）");
        status.setTextSize(12);
        status.setTextColor(Ui.INK_DIM);
        status.setLineSpacing(dp(3), 1f);
        status.setPadding(dp(14), dp(10), dp(14), dp(8));
        root.addView(status);

        // ---- cookie 粘贴区 ----
        cookieBox = Ui.edit(this);
        cookieBox.setHint("整段粘贴 Cookie（从浏览器 F12 复制），如：sessionid=...; ttwid=...; msToken=...");
        cookieBox.setSingleLine(false);
        cookieBox.setMinLines(3);
        cookieBox.setTextSize(12);
        cookieBox.setTextColor(Ui.INK);
        cookieBox.setHintTextColor(Ui.INK_FAINT);
        cookieBox.setBackground(Glass.drawable(this, Glass.FIELD, false, cookieBox));
        cookieBox.setPadding(dp(14), dp(12), dp(14), dp(12));
        /*
         * 测试构建才自动把本地 cookie 填进输入框。
         *
         * 这是开发期省事的开关（见 BuildConfig.DEBUG_AUTOFILL_COOKIE），
         * 正式包里它是关的 —— 一整串 sessionid 明晃晃铺在一个可编辑输入框里，
         * 截个图、录个屏、递给人看一眼就漏了。用户要重新注入就自己粘贴。
         */
        if (BuildConfig.DEBUG_AUTOFILL_COOKIE) {
            try {
                String saved = AppState.cookie;
                if (saved != null && !saved.trim().isEmpty()) {
                    cookieBox.setText(saved);
                    cookieBox.setSelection(saved.length());
                }
            } catch (Throwable ignored) { }
        }
        LinearLayout.LayoutParams cbp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        cbp.leftMargin = dp(10);
        cbp.rightMargin = dp(10);
        cbp.topMargin = dp(6);
        cookieBox.setLayoutParams(cbp);
        root.addView(cookieBox);

        LinearLayout cookieBar = new LinearLayout(this);
        cookieBar.setOrientation(LinearLayout.HORIZONTAL);
        Button inject = Ui.btn(this);
        inject.setText("注入Cookie");
        inject.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { injectCookie(); }
        });
        style(inject, Glass.PILL_GHOST);
        cookieBar.addView(inject, btnLp(0));

        /*
         * 「用Cookie换Token」改名「抓取Token」，并且是这块唯一的白色按钮 ——
         * 用户 m03733-5 明确要的就是这个：白底告诉人「点我」，
         * 旁边注入 cookie 是次要操作，保持黑灰玻璃。
         */
        Button fetchWeb = Ui.btn(this);
        fetchWeb.setText("抓取Token");
        fetchWeb.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { refreshInPage(); }
        });
        style(fetchWeb, Glass.PILL_PRIMARY);
        cookieBar.addView(fetchWeb, btnLp(8));
        root.addView(cookieBar);

        web = new WebView(this);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(true);
        s.setSupportZoom(true);
        s.setBuiltInZoomControls(true);
        // 强制桌面 UA，让抖音按 PC 站渲染（竖屏也有右上角登录按钮）
        s.setUserAgentString("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36");
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true);
        web.setWebViewClient(new WebViewClient());
        web.setWebChromeClient(new WebChromeClient());
        web.addJavascriptInterface(new Bridge(), "DyBridge");
        root.addView(web, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));

        setContentView(shell);
        // WebView 需要占高度，用固定比重：ScrollView 内不给高度会塌，改 LayoutParams
        web.getLayoutParams().height = dp(420);
        // 先自动打开 PC 登录页
        web.loadUrl("https://www.douyin.com/");
    }

    /** 唤起抖音 App 一键借登录态（SSO / account group auth）——不扫码 */
    private void ssoLogin() {
        status.setText("正在唤起抖音 App 授权…\n如果弹出抖音授权页，点「允许登录」即可");
        try {
            Intent intent = new Intent();
            // 抖音授权 Activity
            intent.setComponent(new ComponentName("com.ss.android.ugc.aweme",
                    "com.ss.android.ugc.aweme.openauthorize.AwemeAuthorizedActivity"));
            // client_key = aw34833b06560574（多闪/AwemeAuthorizedActivity 硬编码）
            intent.putExtra("_bytedance_params_client_key", "aw34833b06560574");
            intent.putExtra("_bytedance_params_type_caller_package", getPackageName());
            intent.putExtra("_bytedance_params_from_entry", "com.ss.android.ugc.aweme.lite.douyinapi.DouYinEntryActivity");
            intent.putExtra("_bytedance_params_scope", "user_info,skip_auth_confirm");
            intent.putExtra("_bytedance_params_state", "miraim_" + UUID.randomUUID().toString().substring(0, 8));
            intent.putExtra("_bytedance_params_type", 10);
            intent.putExtra("_aweme_params_caller_open_sdk_name", "opensdk");
            intent.putExtra("_aweme_params_caller_open_sdk_version", "5.2.2");
            intent.putExtra("_aweme_params_caller_open_sdk_common_name", "miraim");
            intent.putExtra("_aweme_params_caller_open_sdk_common_version", "1.0");
            intent.putExtra("_aweme_open_sdk_params_sdk_launch_time", System.currentTimeMillis());
            intent.putExtra("enter_from", "miraim_login");
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivityForResult(intent, 100);
        } catch (Exception e) {
            status.setText("唤起失败：" + e + "\n试试注销重开抖音，或改用 cookie 方式");
        }
    }

    /** 抖音授权回调：Intent 里带 code / auth_token / token_verifier */
    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != 100) return;
        if (data == null) { status.setText("抖音没返回授权结果（可能未登录或被取消）"); return; }
        String code = data.getStringExtra("code");
        String auth = data.getStringExtra("auth_token");
        String verifier = data.getStringExtra("token_verifier");
        status.setText("回调已收到 code=" + (code == null ? "null" : code)
                + " auth_token=" + (auth == null ? "null" : auth.substring(0, Math.min(12, auth.length()))) + "…"
                + "\n(把这段换 token 的逻辑再接 backend)");
        // 存下原始回调，后续可换 passprot auth_token → IM token
        getSharedPreferences("miraim", MODE_PRIVATE).edit()
                .putString("sso_code", code == null ? "" : code)
                .putString("sso_auth_token", auth == null ? "" : auth)
                .putString("sso_verifier", verifier == null ? "" : verifier)
                .apply();
    }

    private static String nzs(String s) {
        return s == null ? "" : s;
    }

    /** 小工具：给按钮套玻璃 + 统一字号。 */
    private void style(Button b, int kind) {
        b.setAllCaps(false);
        b.setTextSize(12);
        // 主按钮是白玻璃，字要走深色；次按钮是深玻璃，字是白的
        b.setTextColor(kind == Glass.PILL_PRIMARY ? Palette.ON_PRIMARY : Palette.INK);
        b.setStateListAnimator(null);
        b.setBackground(Glass.drawable(this, kind, false, b));
        b.setMinHeight(dp(42));
        b.setMinimumHeight(dp(42));
        b.setPadding(dp(4), 0, dp(4), 0);
    }

    private LinearLayout.LayoutParams btnLp(int leftMargin) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                0, dp(42), 1f);
        p.leftMargin = dp(leftMargin);
        return p;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private final class Bridge {
        @JavascriptInterface
        public void onResult(final String json) {
            runOnUiThread(new Runnable() {
                public void run() {
                    String token = field(json, "token");
                    String uid = field(json, "uid");
                    String err = field(json, "err");
                    String raw = field(json, "raw");
                    String src = field(json, "src");

                    SharedPreferences sp = getSharedPreferences("miraim", MODE_PRIVATE);
                    SharedPreferences.Editor e = sp.edit();

                    String cookie = CookieManager.getInstance().getCookie("https://www.douyin.com");
                    if (cookie != null) e.putString("cookie", cookie);

                    // 兜底：JS 读不到 HttpOnly 的 sessionid，Java 层能读；sessionid 就是 32 位 IM token
                    String sid = cookieValue(cookie, "sessionid");
                    String sidSs = cookieValue(cookie, "sessionid_ss");
                    if (token.isEmpty() && !sid.isEmpty()) {
                        token = sid;
                        src = "cookie.sessionid";
                    }

                    if (!token.isEmpty()) e.putString("token", token);
                    if (!uid.isEmpty()) e.putString("uid", uid);
                    e.apply();

                    /*
                     * 抓完弹结果框（用户 m03733-5）。
                     *
                     * 以前结果只写进顶上那行 status，几秒后就被下一次操作刷掉，
                     * 失败时想复制那段报错去问人都来不及。现在弹窗里摊开，
                     * 长按框可以整段复制，「完成」才关掉。
                     */
                    StringBuilder log = new StringBuilder();
                    if (!token.isEmpty()) {
                        log.append("token 已保存\n")
                           .append("来源：").append(src).append("\n")
                           .append("长度：").append(token.length()).append(" 字符\n")
                           .append("uid：").append(uid.isEmpty() ? "（没拿到）" : uid).append("\n")
                           .append("sessionid_ss：").append(sidSs.isEmpty() ? "没有" : "有").append("\n\n")
                           .append("可以返回上一页发消息了。");
                    } else {
                        log.append("没拿到 token\n")
                           .append("cookie 里有 sessionid 吗：").append(sid.isEmpty() ? "没有" : "有").append("\n")
                           .append("token 来源：").append(src.isEmpty() ? "（空）" : src).append("\n\n")
                           .append("返回体：\n").append(raw.isEmpty() ? "（空）" : raw).append("\n\n")
                           .append("如果 cookie 里没有 sessionid → 网页其实没真登录，"
                                   + "回到上面重新点「PC登录页」登录一次。");
                    }
                    status.setText(token.isEmpty() ? "没拿到 token，点「抓取Token」再试" : "token 已保存");
                    showResult(!token.isEmpty(), log.toString());
                }
            });
        }
    }

    /** 注入 cookie 到 douyin.com 域，然后刷新页面让登录态生效 */
    private void injectCookie() {
        String c = cookieBox.getText().toString().trim();
        if (c.isEmpty()) { status.setText("先粘贴 cookie"); return; }
        CookieManager cm = CookieManager.getInstance();
        cm.setAcceptCookie(true);
        cm.removeAllCookies(null);
        for (String pair : c.split(";")) {
            String t = pair.trim();
            if (t.isEmpty() || !t.contains("=")) continue;
            String k = t.substring(0, t.indexOf('=')).trim();
            String v = t.substring(t.indexOf('=') + 1).trim();
            cm.setCookie("https://www.douyin.com", k + "=" + v + "; path=/; domain=.douyin.com");
        }
        cm.flush();
        String all = cm.getCookie("https://www.douyin.com");
        status.setText("已注入 " + (all == null ? 0 : all.split(";").length) + " 条 cookie，刷新页面…");
        web.loadUrl("https://www.douyin.com/");
    }

    /** 页面加载完成后，调同源换 token 接口 + webpack 抓电流 */
    private void refreshInPage() {
        status.setText("正在用当前登录态换 token…");
        grabToken();
    }

    /**
     * 抓取结果弹窗。
     *
     * 一块玻璃面板：标题（成功 / 失败）→ 一个可长按复制的日志框 → 「完成」。
     * 日志框用等宽字，报错里的 JSON、URL 不会因为比例字体变形而看不清。
     */
    private void showResult(boolean ok, String log) {
        if (isFinishing()) return;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(2), 0, dp(2), 0);

        TextView head = Ui.tv(this);
        head.setText(ok ? "抓取成功" : "抓取失败");
        head.setTextSize(13);
        Ui.bold(head);
        head.setTextColor(ok ? Palette.OK : 0xFFFF9AA8);
        box.addView(head);

        final TextView body = Ui.tv(this);
        body.setText(log == null ? "" : log);
        body.setTextSize(11);
        body.setTypeface(android.graphics.Typeface.MONOSPACE);
        body.setTextColor(Palette.INK);
        body.setTextIsSelectable(true);
        body.setLongClickable(true);
        // 长按整段复制：选中一小段和复制全部分开两个手势，报告错的时候更方便
        body.setOnLongClickListener(new View.OnLongClickListener() {
            public boolean onLongClick(View v) {
                android.content.ClipboardManager cm =
                        (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(android.content.ClipData.newPlainText("douim-log", body.getText()));
                    status.setText("日志已复制");
                }
                return true;
            }
        });
        body.setBackground(Glass.drawable(this, Glass.FIELD, false, body));
        body.setPadding(dp(12), dp(10), dp(12), dp(10));
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(200));
        bp.topMargin = dp(10);
        box.addView(body, bp);

        TextView hint = Ui.tv(this);
        hint.setText("长按上面的框可以复制全部日志");
        hint.setTextSize(10);
        hint.setTextColor(Ui.INK_FAINT);
        hint.setPadding(0, dp(6), 0, 0);
        box.addView(hint);

        Glass.sheet(this, "Token 抓取结果")
                .view(box)
                .positive("完成", new View.OnClickListener() {
                    public void onClick(View v) { finish(); }
                })
                .negative("关闭", null)
                .show();
    }

    private static String cut(String s, int n) {
        return s == null ? "" : (s.length() <= n ? s : s.substring(0, n) + "…");
    }

    /** 从 cookie 串里取某个键的值 */
    static String cookieValue(String cookie, String key) {
        if (cookie == null || cookie.isEmpty()) return "";
        for (String part : cookie.split(";")) {
            String p = part.trim();
            if (p.startsWith(key + "=")) return p.substring(key.length() + 1).trim();
        }
        return "";
    }

    /** 极简 JSON 取值（不引 gson） */
    static String field(String json, String key) {
        if (json == null) return "";
        String k = "\"" + key + "\"";
        int i = json.indexOf(k);
        if (i < 0) return "";
        int c = json.indexOf(":", i + k.length());
        if (c < 0) return "";
        int p = c + 1;
        while (p < json.length() && Character.isWhitespace(json.charAt(p))) p++;
        if (p < json.length() && json.charAt(p) == '"') {
            int q = p + 1;
            StringBuilder sb = new StringBuilder();
            while (q < json.length()) {
                char ch = json.charAt(q);
                if (ch == '\\') { sb.append(q + 1 < json.length() ? json.charAt(q + 1) : "\\"); q += 2; continue; }
                if (ch == '"') break;
                sb.append(ch);
                q++;
            }
            return sb.toString();
        }
        int q = p;
        while (q < json.length() && ",}] \n\r\t".indexOf(json.charAt(q)) < 0) q++;
        return json.substring(p, q);
    }

    private void grabToken() {
        status.setText("正在向页面索取 token…（三次兜底：im/token → ImSdk缓存 → sessionid）");
        if (web == null) { showResult(false, "网页还没初始化好，等页面加载完再试"); return; }
        String inject =
                "(function(){" +
                "  function done(o){ DyBridge.onResult(JSON.stringify(o)); }" +
                "  try{" +
                "    if(!window.__miraReq){" +
                "      self.webpackChunkdouyin_web.push([[Math.random().toString(36).slice(2)],{},function(r){window.__miraReq=r;}]);" +
                "    }" +
                "  }catch(e){}" +
                "  (async function(){" +
                "    var out={token:'',uid:'',raw:'',src:''};" +
                "    var req=window.__miraReq;" +

                // ---- 兜底1：正确模块 199927.fetchUserFeedbackOnlineImToken
                "    if(typeof req==='function'){" +
                "      try{" +
                "        var m=req('199927');" +
                "        if(m && typeof m.fetchUserFeedbackOnlineImToken==='function'){" +
                "          var r=await m.fetchUserFeedbackOnlineImToken({appId:6383,channel:'channel_pc_web'});" +
                "          var d=(r&&r.data)||{};" +
                "          if(d.token){ out.token=d.token; out.src='im/token'; }" +
                "          out.raw=JSON.stringify(r).slice(0,400);" +
                "        } else { out.raw='199927 无该导出'; }" +
                "      }catch(e){ out.raw='imtokenErr:'+(''+e); }" +
                "    }" +

                // ---- 兜底2：任何导出里带 v_ 的模块（兼容 /chat 页）
                "    if(!out.token && typeof req==='function'){" +
                "      try{" +
                "        var m2=req('599090');" +
                "        if(m2 && typeof m2.v_==='function'){" +
                "          var r2=await m2.v_('/aweme/v1/web/im/token/',{device_platform:'webapp',aid:6383,channel:'channel_pc_web',app_id:6383},{},{});" +
                "          var d2=(r2&&r2.data)||{};" +
                "          if(d2.token){ out.token=d2.token; out.src='v_'; }" +
                "          out.raw=out.raw+' | v_:'+JSON.stringify(r2).slice(0,200);" +
                "        }" +
                "      }catch(e){}" +
                "    }" +

                // ---- 兜底3：ImSdk 实例里缓存的 token
                "    if(!out.token && typeof req==='function'){" +
                "      try{" +
                "        var S=req('232543').ImSdk;" +
                "        var inst=S&&(S.bytedIMInstance||S.bytedIMInstanceDeferred&&S.bytedIMInstanceDeferred.value);" +
                "        if(inst&&inst.option&&inst.option.token){ out.token=inst.option.token; out.src='ImSdk'; }" +
                "        if(inst&&inst.ctx&&inst.ctx.cachedToken){ out.token=inst.ctx.cachedToken; out.src='ImSdk.cache'; }" +
                "      }catch(e){}" +
                "    }" +

                // ---- uid
                "    try{" +
                "      var p=await fetch('/aweme/v1/web/user/profile/self/?aid=6383&device_platform=webapp',{credentials:'include'});" +
                "      var pj=await p.json();" +
                "      if(pj&&pj.user&&pj.user.uid){ out.uid=''+pj.user.uid; }" +
                "      else { out.raw=out.raw+' | login_status:'+(pj&&pj.status_code)+' '+(pj&&pj.status_msg||''); }" +
                "    }catch(e){}" +

                "    done(out);" +
                "  })();" +
                "})();";
        try {
            web.evaluateJavascript(inject, new android.webkit.ValueCallback<String>() {
                public void onReceiveValue(String v) {
                    // 注入脚本本身没跑起来（页面没加载完 / 域不对）时也要有反馈
                    if (v != null && v.contains("__miraReq")) return;
                }
            });
        } catch (Throwable e) {
            showResult(false, "注入脚本失败：" + e
                    + "\n\n确认页面已经打开（点「PC登录页」），并且网址是 https://www.douyin.com/");
        }
    }

    @Override
    public void onBackPressed() {
        setResult(RESULT_OK, new Intent());
        finish();
    }
}