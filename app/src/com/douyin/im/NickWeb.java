package com.douyin.im;

import android.app.Activity;
import android.view.ViewGroup;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 借 WebView 里抖音前端的签名器（a_bogus）去请求 /aweme/v1/web/im/user/info/ 拿昵称。
 *
 * 原生 Java 直接请求这个接口会被服务端回 "url doesn't match"（缺签名）。
 * 页面自带的模块 599090 导出的 v_() 会自动补签名，所以只能让页面去请求，再把结果桥回来。
 */
public final class NickWeb {

    public interface Callback {
        void onNames(Map<String, String> bySecUid, String raw);
    }

    private final Activity act;
    private WebView web;
    private Callback cb;
    private List<String> queue = new ArrayList<>();
    private boolean busy;

    /** 通用的「带签名 POST」：把任意 path + 表单交给页面的签名请求器去打 */
    public interface PostCb {
        void onResult(String tag, String json);
    }

    private PostCb postCb;
    private String postTag = "";
    private String postPath = "";
    private String postBody = "";
    private boolean postBusy;

    /** sec_uid -> 抖音号（unique_id，没有就用 short_id） */
    public final Map<String, String> ids = new HashMap<>();

    /** 顺便抓自己的资料（昵称/sec_uid），供 /取信息 名片填 name 用 */
    public String selfNick = "";
    public String selfId = "";
    public String selfSecUid = "";
    public String selfUid = "";
    /** 账号注册时间（秒级时间戳字符串，空=没拿到/对方未公开） */
    public String selfReg = "";
    /** 我的头像直链（avatar_larger.url_list[0]） */
    public String selfAvatar = "";
    /** 佩戴中的聊天气泡 id（"0"/空 = 没佩戴，见 Bubble） */
    public String selfBubbleId = "";
    /** 气泡渠道 0/1 */
    public String selfBubbleSrc = "";
    /** 气泡过期时间（秒或毫秒，字符串原样） */
    public String selfBubbleExp = "";
    public String selfRaw = "";
    private boolean wantSelf;

    public NickWeb(Activity a) { this.act = a; }

    /** 把 1 像素的 WebView 塞进布局（不上屏也要 attach 才有 JS 环境） */
    public void attach(ViewGroup parent) {
        if (web != null) return;
        web = new WebView(act);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setUserAgentString("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                + "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36");
        web.setVisibility(WebView.INVISIBLE);
        web.addJavascriptInterface(new Bridge(), "miraNick");
        web.setWebViewClient(new WebViewClient() {
            @Override public void onPageFinished(WebView v, String url) {
                if (!url.contains("douyin.com")) return;
                postLoaded = true;
                if (postBusy) { injectPost(); return; }
                if (busy) inject();
            }
        });
        ViewGroup.LayoutParams lp = new ViewGroup.LayoutParams(1, 1);
        parent.addView(web, lp);
    }

    /** 传一批 sec_uid，去页面里换昵称 */
    public void fetch(List<String> secUids, Callback c) {
        fetch(secUids, null, c);
    }

    /** cookie 是 douyin.com 那一串（LoginActivity 存下来的），必须注入，否则接口回「用户未登录」 */
    public void fetch(List<String> secUids, String cookie, Callback c) {
        fetch(secUids, cookie, false, c);
    }

    /** wantSelf=true 时会额外请求一次自己的资料接口 */
    public void fetch(final List<String> secUids, final String cookie, final boolean wantSelf, final Callback c) {
        /*
         * WebView 的一切操作都必须在主线程。
         *
         * 发包页的「刷新」在后台线程里调这个方法，直接碰 web.loadUrl 会抛
         * "A WebView method was called on thread 'Thread-N'"，整个刷新就没跑完，
         * 表现就是「刷新不出来私聊昵称（只能看到 uid），群聊正常」——
         * 群名走的是 protobuf（core_info.name），不经过这个 WebView。
         */
        ui(new Runnable() {
            public void run() {
                doFetch(secUids, cookie, wantSelf, c);
            }
        });
    }

    private void doFetch(List<String> secUids, String cookie, boolean wantSelf, Callback c) {
        this.wantSelf = wantSelf;
        /*
         * 换号后这是同一个 WebView 实例（MainActivity.nick 不会重建）。
         * profile/self 这次要是没拿到，下面的 selfNick/selfAvatar 还是旧号的，
         * refreshNamesByWeb 会拿它覆盖刚清空的 AppState —— 界面又变回旧号资料。
         * 每次要自己的资料前先把旧值清掉，拿不到就是空，不会串号（m07806-1）。
         */
        if (wantSelf) {
            selfNick = ""; selfId = ""; selfSecUid = ""; selfUid = "";
            selfReg = ""; selfAvatar = ""; selfBubbleId = "";
            selfBubbleSrc = ""; selfBubbleExp = ""; selfRaw = "";
        }
        if ((secUids == null || secUids.isEmpty()) && !wantSelf) return;
        this.cb = c;
        this.queue = new ArrayList<String>();
        if (secUids != null) this.queue.addAll(secUids);
        this.busy = true;
        if (web == null) return;
        if (cookie != null && !cookie.trim().isEmpty()) injectCookie(cookie);
        web.loadUrl("https://www.douyin.com/chat");
    }

    /**
     * 走网页端的签名器发一个 POST。
     *
     * 原生 Java 直接打 /aweme/v1/web/commit/user/ 会被服务端判「用户未登录」——
     * 不是 cookie 的问题，是缺 a_bogus 签名。页面里的 v_() 会自动补签名，
     * 所以改昵称/改头像这种「只有 web 接口」的操作只能借它。
     *
     * @param path 形如 /aweme/v1/web/commit/user/
     * @param form 表单键值，会以 urlencoded 形式 POST
     */
    /**
     * 用页面签名器 POST。
     *
     * 必须整段丢到主线程：调用方（发包页/资料页）都在后台线程，
     * 直接在那边碰 WebView 会抛
     * "A WebView method was called on thread 'Thread-8'".
     */
    public void signPost(final String path, final java.util.Map<String, String> form,
                         final String tag, final PostCb cb) {
        ui(new Runnable() {
            public void run() {
                signPostUi(path, form, tag, cb);
            }
        });
    }

    private void signPostUi(String path, java.util.Map<String, String> form, String tag, PostCb cb) {
        this.postPath = path;
        this.postTag = tag == null ? "" : tag;
        this.postBody = toJson(form);
        this.postCb = cb;
        this.postBusy = true;
        if (web == null) return;
        if (!postLoaded) {
            web.loadUrl("https://www.douyin.com/chat");
        } else {
            injectPost();
        }
    }

    private boolean postLoaded;

    /** 主线程转发：WebView 的所有方法都只能在主线程碰。 */
    private void ui(Runnable r) {
        if (r == null) return;
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            r.run();
        } else if (act != null) {
            act.runOnUiThread(r);
        }
    }

    private static String toJson(java.util.Map<String, String> m) {
        StringBuilder sb = new StringBuilder("{");
        boolean first = true;
        if (m != null) {
            for (java.util.Map.Entry<String, String> e : m.entrySet()) {
                if (!first) sb.append(',');
                first = false;
                sb.append('"').append(esc(e.getKey())).append("\":\"").append(esc(e.getValue())).append('"');
            }
        }
        return sb.append('}').toString();
    }

    private static String esc(String v) {
        if (v == null) return "";
        return v.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n");
    }

    private void injectPost() {
        if (!postBusy) return;
        String js = "(function(){try{"
                + "self.webpackChunkdouyin_web.push([[Math.floor(Math.random()*1e9)],{},function(r){window.__miraReq=r;}]);"
                + "var req=window.__miraReq;"
                + "if(!req){window.miraNick.res('" + esc(postTag) + "',JSON.stringify({err:'no webpack require'}));return;}"
                + "var api=req('599090');"
                + "var CP={};"
                + "try{CP=req('566538').COMMON_SEARCH_PARAMS||{};}catch(e){}"
                + "api.v_('" + esc(postPath) + "',CP," + postBody + ").then(function(r){"
                + "  window.miraNick.res('" + esc(postTag) + "',JSON.stringify(r||{err:'empty'}));"
                + "}).catch(function(e){window.miraNick.res('" + esc(postTag) + "',JSON.stringify({err:String(e)}));});"
                + "}catch(e){window.miraNick.res('" + esc(postTag) + "',JSON.stringify({err:String(e)}));}})();";
        web.evaluateJavascript(js, null);
    }

    private void injectCookie(String cookie) {
        try {
            android.webkit.CookieManager cm = android.webkit.CookieManager.getInstance();
            cm.setAcceptCookie(true);
            for (String kv : cookie.split(";")) {
                String t = kv.trim();
                if (t.isEmpty() || t.indexOf('=') <= 0) continue;
                cm.setCookie("https://www.douyin.com", t + "; path=/; domain=.douyin.com");
            }
            cm.flush();
        } catch (Exception ignored) { }
    }

    private void inject() {
        if (queue.isEmpty() && !wantSelf) return;
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < queue.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append('"').append(queue.get(i).replace("\"", "\\\"")).append('"');
        }
        sb.append(']');
        String js = "(function(){try{"
                + "self.webpackChunkdouyin_web.push([[Math.floor(Math.random()*1e9)],{},function(r){window.__miraReq=r;}]);"
                + "var req=window.__miraReq;"
                + "if(!req){window.miraNick.post(JSON.stringify({err:'no webpack require'}));return;}"
                + "var api=req('599090');"
                + "var CP={};"
                + "try{CP=req('566538').COMMON_SEARCH_PARAMS||{};}catch(e){}"
                + (wantSelf ? "try{api.v_('/aweme/v1/web/user/profile/self/',CP,{}).then(function(r){window.miraNick.self(JSON.stringify(r||{}));}).catch(function(e){window.miraNick.self(JSON.stringify({err:String(e)}));});}catch(e){window.miraNick.self(JSON.stringify({err:String(e)}));}" : "")
                + "api.v_('/aweme/v1/web/im/user/info/',CP,{sec_user_ids:JSON.stringify(" + sb + ")}).then(function(r){"
                + "  window.miraNick.post(JSON.stringify(r||{err:'empty'}));"
                + "}).catch(function(e){window.miraNick.post(JSON.stringify({err:String(e)}));});"
                + "}catch(e){window.miraNick.post(JSON.stringify({err:String(e)}));}})();";
        web.evaluateJavascript(js, null);
    }

    private static final Pattern P_SEC = Pattern.compile("\"sec_uid\"\\s*:\\s*\"([^\"]*)\"");
    private static final Pattern P_NICK = Pattern.compile("\"nickname\"\\s*:\\s*\"([^\"]*)\"");
    private static final Pattern P_UID = Pattern.compile("\"uid\"\\s*:\\s*\"?(\\d{5,25})");
    private static final Pattern P_UNIQUE = Pattern.compile("\"unique_id\"\\s*:\\s*\"([^\"]*)\"");
    private static final Pattern P_SHORT = Pattern.compile("\"short_id\"\\s*:\\s*\"([^\"]*)\"");
    /*
     * register_time：账号注册时间，秒级时间戳。
     * 别跟 IM 的 Profile.create_time 混 —— 那是「IM 资料创建时间」，老账号能差好几年。
     * 这个字段只有 /aweme/v1/user/profile/self|other/ 才下发。
     */
    private static final Pattern P_REG = Pattern.compile("\"register_time\"\\s*:\\s*(\\d{6,13})");
    /*
     * 头像：profile/self 里是 {"avatar_larger":{"url_list":["https://...",...]}}。
     * 只取 url_list 第一个（最大尺寸那张），够 58dp 头像用了。
     */
    private static final Pattern P_AVATAR = Pattern.compile(
            "\"avatar_larger\"\\s*:\\s*\\{[^{}]*?\"url_list\"\\s*:\\s*\\[\\s*\"([^\"]+)\"");

    /*
     * 聊天气泡（README-bubble.md）：profile/self 的 user 上三个字段。
     *   im_bubble_id      佩戴中的气泡 id，字符串，"0" 或空 = 没佩戴
     *   im_bubble_source  渠道 0/1
     *   im_bubble_exp     过期时间，秒或毫秒（Bubble.normExp 归一到毫秒）
     * 都是字符串形态下发，所以按引号里取；exp 有的版本是数字，两种都容。
     */
    private static final Pattern P_BUBBLE_ID = Pattern.compile("\"im_bubble_id\"\\s*:\\s*\"([^\"]*)\"");
    private static final Pattern P_BUBBLE_SRC = Pattern.compile("\"im_bubble_source\"\\s*:\\s*\"?([^,\"}]*)");
    private static final Pattern P_BUBBLE_EXP = Pattern.compile("\"im_bubble_exp\"\\s*:\\s*\"?(\\d{6,16})");

    private final class Bridge {
        @JavascriptInterface
        public void self(String json) {
            selfRaw = json == null ? "" : json;
            if (json == null) return;
            Matcher mn = P_NICK.matcher(json);
            if (mn.find()) selfNick = mn.group(1);
            Matcher ms = P_SEC.matcher(json);
            if (ms.find()) selfSecUid = ms.group(1);
            Matcher mu = P_UID.matcher(json);
            if (mu.find()) selfUid = mu.group(1);
            Matcher mr = P_REG.matcher(json);
            if (mr.find()) selfReg = mr.group(1);
            Matcher ma = P_AVATAR.matcher(json);
            if (ma.find()) selfAvatar = ma.group(1).replace("\\/", "/");
            // 气泡三件套（没佩戴时 im_bubble_id 是 "0"，交给 Bubble.remember 清空）
            Matcher mb = P_BUBBLE_ID.matcher(json);
            if (mb.find()) selfBubbleId = mb.group(1);
            Matcher mbs = P_BUBBLE_SRC.matcher(json);
            if (mbs.find()) selfBubbleSrc = mbs.group(1).trim();
            Matcher mbe = P_BUBBLE_EXP.matcher(json);
            if (mbe.find()) selfBubbleExp = mbe.group(1);
            selfId = pickId(json, 0, json.length());
        }

        /** 在 [from,to) 这段里找抖音号：unique_id 优先，没有就用 short_id */
        private String pickId(String json, int from, int to) {
            if (json == null || from < 0 || to > json.length() || from >= to) return "";
            String seg = json.substring(from, to);
            Matcher mu = P_UNIQUE.matcher(seg);
            if (mu.find()) {
                String v = mu.group(1);
                if (v != null && !v.isEmpty()) return v;
            }
            Matcher ms = P_SHORT.matcher(seg);
            if (ms.find()) {
                String v = ms.group(1);
                if (v != null && !v.isEmpty() && !"0".equals(v)) return v;
            }
            return "";
        }

        /** 从 {"k":"v"} 里取一个不嵌套的字符串字段 */
        private String field(String json, String key) {
            int at = json.indexOf("\"" + key + "\":\"");
            if (at < 0) return "";
            int i = at + key.length() + 4;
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

        @JavascriptInterface
        public void res(String tag, String json) {
            postBusy = false;
            PostCb k = postCb;
            if (k != null) k.onResult(tag, json == null ? "" : json);
        }

        @JavascriptInterface
        public void post(String json) {
            Map<String, String> out = new HashMap<>();
            ids.clear();
            if (json != null) {
                // 每个用户对象以 sec_uid 为锚，向后 2000 字里找他的抖音号
                Matcher anchor = P_SEC.matcher(json);
                List<Integer> starts = new ArrayList<>();
                List<String> keys = new ArrayList<>();
                while (anchor.find()) {
                    starts.add(anchor.start());
                    keys.add(anchor.group(1));
                }
                for (int i = 0; i < starts.size(); i++) {
                    int from = starts.get(i);
                    int to = (i + 1 < starts.size()) ? starts.get(i + 1) : json.length();
                    String id = pickId(json, from, to);
                    if (!id.isEmpty()) ids.put(keys.get(i), id);
                }
                Matcher ms = P_SEC.matcher(json);
                Matcher mn = P_NICK.matcher(json);
                List<String> secs = new ArrayList<>();
                while (ms.find()) secs.add(ms.group(1));
                List<String> nicks = new ArrayList<>();
                while (mn.find()) nicks.add(mn.group(1));
                for (int i = 0; i < secs.size() && i < nicks.size(); i++) {
                    out.put(secs.get(i), nicks.get(i));
                }
            }
            busy = false;
            if (cb != null) cb.onNames(out, json);
        }
    }
}
