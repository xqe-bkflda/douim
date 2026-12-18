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
 * ECDH 导出页 —— 只导 key，不发任何消息。
 *
 * 在 WebView 里打开抖音网页聊天页，让 secureSdk 初始化完，
 * 文档创建前注入 export_ecdh.js，抓 window.securitySDK._ecdh_key，
 * 通过 window.DshBridge.post(json) 回传，宿主落盘 ecdh_export.json。
 *
 * cookie 用本 App 登录时生成的 AppState.cookie（注入 CookieManager），
 * 不导入外部 cookie —— 外部 cookie 跟设备指纹/ECDH 密钥对不上，接口直接 4031。
 */
public class EcdhExportActivity extends Activity {

    private WebView web;
    private TextView out;
    private String script = "";
    private String tokenScript = "";
    private String lastKey = "";
    private final Handler ui = new Handler();

    // 外部脚本路径（热更新：改 sdcard 文件即生效，不用重装 APK）
    private static final String EXT_SCRIPT = "/sdcard/Download/DSH-Go/douyin-webim/export_ecdh.js";
    // document-start 注入的脚本路径（hook fetch/XHR 截现成的 token 请求）
    private static final String EXT_TOKEN_SCRIPT = "/sdcard/Download/DSH-Go/douyin-webim/export_token.js";

    private String readFile(String path) {
        try {
            File f = new File(path);
            if (!f.exists() || f.length() == 0) return "";
            java.io.FileInputStream in = new java.io.FileInputStream(f);
            return readAll(in);
        } catch (Exception e) {
            LogStore.add("ECDH: 读文件失败 " + path + " -> " + e);
            return "";
        }
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        setTitle("导出签名密钥 ECDH");

        // 读注入脚本：优先外部文件（热更新，改脚本不用重装 APK），没有再退回 assets
        script = readFile(EXT_SCRIPT);
        tokenScript = readFile(EXT_TOKEN_SCRIPT);
        if (script.isEmpty()) {
            try {
                java.io.InputStream in = getAssets().open("export_ecdh.js");
                script = readAll(in);
                LogStore.add("ECDH: 用 assets 内置脚本");
            } catch (Exception e) {
                script = "";
                LogStore.add("ECDH: 读 export_ecdh.js 失败 " + e);
            }
        }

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
        out.setText("状态：等待 secureSdk 初始化…\n" + ck
                + "\n\n打开聊天页后等几秒，看到「已拿到 key」就成了。\n只导出，不点发送。");
        root.addView(out);

        Button reload = HudKit.action(this, "重新加载并导出", true, new android.view.View.OnClickListener() {
            public void onClick(View v) { reload(); }
        });
        Button copy = HudKit.action(this, "复制 key", false, new android.view.View.OnClickListener() {
            public void onClick(View v) {
                if (lastKey.isEmpty()) { toast("还没拿到 key"); return; }
                try {
                    ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                    cm.setPrimaryClip(ClipData.newPlainText("ecdhKeyB64", lastKey));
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
        // 真实 Chrome UA，去掉自动化痕迹（WebView 默认没有 navigator.webdriver / --enable-automation）
        s.setUserAgentString("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                + "(KHTML, like Gecko) Chrome/153.0.0.0 Safari/537.36");
        web.addJavascriptInterface(new Bridge(), "DshBridge");
        // document-start：页面任何 JS（含 SDK 包装 fetch/XHR）执行前先装 token hook
        registerDocumentStart();
        web.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageStarted(WebView v, String url, android.graphics.Bitmap favicon) {
                injectTokenNow();
                injectTokenLater(300);
            }
            @Override
            public void onPageFinished(WebView v, String url) {
                injectTokenLater(600);
                injectTokenLater(2000);
                injectLater(600);
                injectLater(2000);
                injectLater(4500);
            }
        });
        LinearLayout.LayoutParams wp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(this, 320));
        root.addView(web, wp);

        setContentView(sv);
        injectCookie(AppState.cookie);
        web.loadUrl("https://www.douyin.com/chat");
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

    private void reload() {
        // 每次重载都重读两个脚本——改完 sdcard 文件点一下就生效
        String fresh = readFile(EXT_SCRIPT);
        if (!fresh.isEmpty()) script = fresh;
        String freshTok = readFile(EXT_TOKEN_SCRIPT);
        if (!freshTok.isEmpty()) tokenScript = freshTok;
        out.setText("状态：重新加载…\n" + out.getText().toString().replaceFirst("^状态：[^\\n]*\\n", ""));
        injectCookie(AppState.cookie);
        web.loadUrl("https://www.douyin.com/chat");
    }

    /**
     * API 33+ addDocumentStartJavaScript：页面任何脚本执行前注入，
     * 保证 hook 装在 SDK 包装 fetch/XHR 之前。低版本靠 onPageStarted + 延时注入兜底。
     */
    private void registerDocumentStart() {
        if (tokenScript.isEmpty()) return;
        try {
            // 反射调用 WebView.addDocumentStartJavaScript(String, Set)，避开编译期 stub 缺失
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

    /** document-start 钩子：页面脚本执行前装 fetch/XHR 拦截。脚本自带 __DSH_TOKEN_HOOKED__ 去重。 */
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

    /** 多次注入：SDK 懒加载，晚一点再注一次也不迟。脚本自己有 __ecdhHooked 去重。 */
    private void injectLater(long ms) {
        ui.postDelayed(new Runnable() {
            public void run() {
                if (script.isEmpty()) return;
                try { web.evaluateJavascript(script, null); }
                catch (Throwable e) { LogStore.add("ECDH: 注入失败 " + e); }
            }
        }, ms);
    }

    private void injectCookie(String cookie) {
        if (cookie == null || cookie.trim().isEmpty()) return;
        try {
            CookieManager cm = CookieManager.getInstance();
            cm.setAcceptCookie(true);
            for (String kv : cookie.split(";")) {
                String t = kv.trim();
                if (t.isEmpty() || t.indexOf('=') <= 0) continue;
                cm.setCookie("https://www.douyin.com", t + "; path=/; domain=.douyin.com");
            }
            cm.flush();
        } catch (Exception ignored) { }
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }

    /** JS 回传通道：区分 identity token 和 ecdh key，分别落盘。 */
    private final class Bridge {
        @JavascriptInterface
        public void post(String json) {
            final String txt = json == null ? "" : json;
            LogStore.add("EXPORT: " + txt.length() + "B " + txt.substring(0, Math.min(220, txt.length())));

            boolean isToken = txt.indexOf("\"kind\":\"identity\"") >= 0
                           || txt.indexOf("\"kind\": \"identity\"") >= 0;
            final String fname = isToken ? "token_export.json" : "ecdh_export.json";
            final String pub = isToken
                    ? "/sdcard/Download/DSH-Go/douyin-webim/token_export.json"
                    : "/sdcard/Download/DSH-Go/douyin-webim/ecdh_export.json";

            // 落盘 1：App 私有日志目录
            try {
                File dir = LogStore.dir();
                if (dir != null) {
                    if (!dir.exists()) dir.mkdirs();
                    FileOutputStream fo = new FileOutputStream(new File(dir, fname), false);
                    fo.write(txt.getBytes("UTF-8"));
                    fo.close();
                }
            } catch (Exception e) {
                LogStore.add("EXPORT: 落盘私有失败 " + e);
            }
            // 落盘 2：公共 Download 目录
            try {
                File f = new File(pub);
                File parent = f.getParentFile();
                if (parent != null && !parent.exists()) parent.mkdirs();
                FileOutputStream fo = new FileOutputStream(f, false);
                fo.write(txt.getBytes("UTF-8"));
                fo.close();
                LogStore.add("EXPORT: 已写 " + pub);
            } catch (Exception e) {
                LogStore.add("EXPORT: 写公共目录失败 " + e);
            }

            String key = field(txt, "ecdhKeyB64");
            if (!key.isEmpty()) lastKey = key;
            String tok = field(txt, "token");
            final boolean ok = !key.isEmpty() || (isToken && !tok.isEmpty());
            final String label = isToken ? "identity token" : "key";
            ui.post(new Runnable() {
                public void run() {
                    String stamp = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
                    String head = ok ? "状态：已拿到 " + label + " · " + stamp
                                     : "状态：还没拿到 · " + stamp;
                    out.setText(head + "\n" + txt.substring(0, Math.min(600, txt.length())));
                }
            });
        }
    }

    /**
     * 落到公共目录，跟 send_faithful.py 同 folder。
     * 优先 /sdcard/Download/DSH-Go/douyin-webim/ecdh_export.json，
     * 不行再退回 /sdcard/Download/ecdh_export.json。
     */
    private void saveToDownload(String txt) {
        File[] tries = new File[] {
                new File("/sdcard/Download/DSH-Go/douyin-webim/ecdh_export.json"),
                new File("/sdcard/Download/ecdh_export.json")
        };
        for (File f : tries) {
            try {
                File parent = f.getParentFile();
                if (parent != null && !parent.exists()) parent.mkdirs();
                FileOutputStream fo = new FileOutputStream(f, false);
                fo.write(txt.getBytes("UTF-8"));
                fo.close();
                LogStore.add("ECDH: 已写 " + f.getAbsolutePath());
                return;
            } catch (Exception e) {
                LogStore.add("ECDH: 写 " + f.getAbsolutePath() + " 失败 " + e);
            }
        }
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
