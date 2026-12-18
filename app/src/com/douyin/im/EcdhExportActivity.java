package com.douyin.im;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.os.Bundle;
import android.os.Handler;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * token 导出页 —— 只截 get_identity_security_token，不发任何消息。
 *
 * document-start 注入 export_token.js（必须在 SDK 包装 fetch/XHR 之前）：
 *   hook fetch / XHR，截获 SDK 已经签好名的 token 请求，
 *   先回传 {"ok":0,"stage":"hooked"} 确认装上，
 *   再回传 {"ok":1,"kind":"identity",...,"token":...}。
 * 通过 window.DshBridge.post(json) 回传，宿主落盘 token_export.json。
 *
 * cookie 用本 App 登录时生成的 AppState.cookie（注入 CookieManager）。
 */
public class EcdhExportActivity extends Activity {

    private WebView web;
    private TextView out;
    private String tokenScript = "";
    private String lastToken = "";
    private boolean hooked = false;
    private final Handler ui = new Handler();

    private static final String DIR = "/sdcard/Download/DSH-Go/douyin-webim/";
    private static final String EXT_TOKEN_SCRIPT = DIR + "export_token.js";

    private String readFile(String path) {
        try {
            File f = new File(path);
            if (!f.exists() || f.length() == 0) return "";
            java.io.FileInputStream in = new java.io.FileInputStream(f);
            return readAll(in);
        } catch (Exception e) {
            LogStore.add("TOKEN: 读文件失败 " + path + " -> " + e);
            return "";
        }
    }

    private static String readAll(java.io.InputStream in) throws Exception {
        byte[] buf = new byte[16384];
        StringBuilder sb = new StringBuilder();
        int n;
        try {
            while ((n = in.read(buf)) > 0) sb.append(new String(buf, 0, n, "UTF-8"));
        } finally {
            try { in.close(); } catch (Throwable ignored) { }
        }
        return sb.toString();
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        setTitle("抓取签名 token");

        tokenScript = readFile(EXT_TOKEN_SCRIPT);
        LogStore.add("TOKEN: 脚本 " + tokenScript.length() + "B, hooked=false");

        ScrollView sv = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = Ui.dp(this, 12);
        root.setPadding(pad, pad, pad, pad);
        sv.addView(root, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT, ScrollView.LayoutParams.MATCH_PARENT));

        out = Ui.tv(this);
        out.setTextSize(11);
        out.setTextColor(Palette.INK_DIM);
        String ck = (AppState.cookie == null || AppState.cookie.isEmpty())
                ? "没有 cookie —— 先去登录" : ("cookie " + AppState.cookie.length() + " 字符");
        out.setText("状态：等待 hook 装上…\n" + ck
                + "\n\n看到 stage:hooked 才算装上。\n然后在聊天页点开一个会话，token 会自动回传。\n只截现成的，不点发送。");
        root.addView(out);

        Button reload = HudKit.action(this, "重新加载", true, new View.OnClickListener() {
            public void onClick(View v) { reload(); }
        });
        Button copy = HudKit.action(this, "复制 token", false, new View.OnClickListener() {
            public void onClick(View v) {
                if (lastToken.isEmpty()) { toast("还没拿到 token"); return; }
                try {
                    ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                    cm.setPrimaryClip(ClipData.newPlainText("identity_token", lastToken));
                    toast("已复制");
                } catch (Exception e) { toast("复制失败 " + e); }
            }
        });
        LinearLayout btns = new LinearLayout(this);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        btns.addView(reload, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        btns.addView(copy, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(btns);

        web = new WebView(this);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setUserAgentString("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                + "(KHTML, like Gecko) Chrome/153.0.0.0 Safari/537.36");
        web.addJavascriptInterface(new Bridge(), "DshBridge");
        // document-start：页面任何 JS（含 SDK 包装 fetch/XHR）执行前先装 token hook
        registerDocumentStart();
        web.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageStarted(WebView v, String url, android.graphics.Bitmap favicon) {
                hooked = false;
                injectTokenNow();
                injectTokenLater(300);
            }
            @Override
            public void onPageFinished(WebView v, String url) {
                injectTokenLater(600);
                injectTokenLater(2000);
            }
        });
        LinearLayout.LayoutParams wp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(this, 320));
        root.addView(web, wp);

        setContentView(sv);
        injectCookie(AppState.cookie);
        web.loadUrl("https://www.douyin.com/chat");
    }

    private void reload() {
        String fresh = readFile(EXT_TOKEN_SCRIPT);
        if (!fresh.isEmpty()) tokenScript = fresh;
        hooked = false;
        out.setText("状态：重新加载…\n" + out.getText().toString().replaceFirst("^状态：[^\\n]*\\n", ""));
        injectCookie(AppState.cookie);
        web.loadUrl("https://www.douyin.com/chat");
    }

    /**
     * API 33+ addDocumentStartJavaScript：页面任何脚本执行前注入，
     * 保证 hook 装在 SDK 包装 fetch/XHR 之前。反射调用避开 stub 缺失。
     */
    private void registerDocumentStart() {
        if (tokenScript.isEmpty()) return;
        try {
            java.lang.reflect.Method m = WebView.class.getMethod(
                    "addDocumentStartJavaScript", String.class, java.util.Set.class);
            java.util.Set<String> origins = new java.util.HashSet<String>();
            origins.add("*");
            m.invoke(web, tokenScript, origins);
            LogStore.add("TOKEN: document-start 已注册 " + tokenScript.length() + "B");
        } catch (Throwable e) {
            LogStore.add("TOKEN: addDocumentStartJavaScript 不可用，回退延时注入 " + e);
        }
    }

    private void injectTokenNow() {
        if (tokenScript.isEmpty()) return;
        try { web.evaluateJavascript(tokenScript, null); }
        catch (Throwable e) { LogStore.add("TOKEN: 注入失败 " + e); }
    }
    private void injectTokenLater(long ms) {
        ui.postDelayed(new Runnable() {
            public void run() { injectTokenNow(); }
        }, ms);
    }

    private void injectCookie(String cookie) {
        if (cookie == null || cookie.trim().isEmpty()) return;
        try {
            CookieManager cm = CookieManager.getInstance();
            cm.setCookie("https://www.douyin.com", cookie + "; path=/; domain=.douyin.com");
            cm.flush();
        } catch (Exception ignored) { }
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }

    /** 写文件到公共目录 + App 私有目录 */
    private void save(String fname, String txt) {
        // 公共目录
        try {
            File f = new File(DIR + fname);
            File parent = f.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            FileOutputStream fo = new FileOutputStream(f, false);
            fo.write(txt.getBytes("UTF-8"));
            fo.close();
            LogStore.add("TOKEN: 已写 " + f.getAbsolutePath());
        } catch (Exception e) {
            LogStore.add("TOKEN: 写公共目录失败 " + e);
        }
        // App 私有目录
        try {
            File dir = LogStore.dir();
            if (dir != null) {
                if (!dir.exists()) dir.mkdirs();
                FileOutputStream fo = new FileOutputStream(new File(dir, fname), false);
                fo.write(txt.getBytes("UTF-8"));
                fo.close();
            }
        } catch (Exception e) {
            LogStore.add("TOKEN: 写私有目录失败 " + e);
        }
    }

    /** JS 回传通道：hooked 信号 / identity token 分开处理。 */
    private final class Bridge {
        @JavascriptInterface
        public void post(String json) {
            final String txt = json == null ? "" : json;
            LogStore.add("TOKEN: " + txt.length() + "B " + txt.substring(0, Math.min(220, txt.length())));

            boolean isHooked = txt.indexOf("\"stage\":\"hooked\"") >= 0
                            || txt.indexOf("\"stage\": \"hooked\"") >= 0;
            boolean isIdentity = txt.indexOf("\"kind\":\"identity\"") >= 0
                              || txt.indexOf("\"kind\": \"identity\"") >= 0;

            if (isHooked) {
                hooked = true;
                save("token_status.json", txt);
                updateUi("hook 已装上 · " + stamp() + "（点开会话触发 token）", txt);
                return;
            }

            save("token_export.json", txt);
            String tok = field(txt, "token");
            if (!tok.isEmpty()) lastToken = tok;
            final boolean ok = isToken() && !tok.isEmpty();
            updateUi(ok ? "已拿到 token · " + stamp() : "还没拿到 · " + stamp(), txt);
        }
        private boolean isToken() {
            return lastToken != null && !lastToken.isEmpty();
        }
    }

    private void updateUi(final String head, final String detail) {
        ui.post(new Runnable() {
            public void run() {
                out.setText(head + "\n" + detail.substring(0, Math.min(600, detail.length())));
            }
        });
    }

    private static String stamp() {
        return new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
    }

    /** 从 {"k":"v"} 里取一个不嵌套的字符串字段 */
    private static String field(String json, String key) {
        if (json == null) return "";
        String mark = "\"" + key + "\":\"";
        int at = json.indexOf(mark);
        if (at < 0) return "";
        int i = at + mark.length();
        StringBuilder sb = new StringBuilder();
        while (i < json.length()) {
            char c = json.charAt(i);
            if (c == '\\' && i + 1 < json.length()) {
                char d = json.charAt(i + 1);
                if (d == 'n') sb.append('\n');
                else if (d == 't') sb.append('\t');
                else if (d == 'r') sb.append('\r');
                else sb.append(d);
                i += 2;
                continue;
            }
            if (c == '"') break;
            sb.append(c);
            i++;
        }
        return sb.toString();
    }

    @Override
    protected void onDestroy() {
        try { if (web != null) web.destroy(); } catch (Throwable ignored) { }
        super.onDestroy();
    }
}
