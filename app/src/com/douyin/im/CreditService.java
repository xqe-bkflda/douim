package com.douyin.im;

/**
 * 后台自动领积分 + 全账号积分汇总。
 *
 * 从 dsh-xdpool 移植：
 *   · 签到状态 POST /v2/billing/meter/checkin-activity-status
 *   · 领取     POST /v2/billing/meter/daily-checkin
 *   · 余额     POST /v2/billing/meter/get-user-resource
 * 三个端点都必须带 X-Product / X-Product-Code / 桌面 UA，否则被判「非客户端」。
 *
 * 四个平台里只有 buddy（WorkBuddy 国内版）和 magicrew（超级麦吉）有可查的
 * 积分/签到端点；trae、书生端砚是滚动额度，没有统一余额接口，不计入汇总。
 *
 * 无条件自动领取。进程起来后延迟 3 秒跑一次，之后每 6 小时一轮；每天只领一次，
 * 靠 SharedPreferences 里的日期串去重（领过就跳过，重复领算幂等不记失败）。
 */
public final class CreditService {

    private static Thread worker;

    private CreditService() { }

    /** App 启动时调用。默认自动领，无需开关。 */
    public static void start() {
        if (worker != null && worker.isAlive()) return;
        worker = new Thread(new Runnable() {
            public void run() {
                try { Thread.sleep(3000L); } catch (Throwable ignored) { }
                while (true) {
                    try { runOnce(); } catch (Throwable ignored) { }
                    try { Thread.sleep(6L * 60 * 60 * 1000L); }
                    catch (InterruptedException e) { return; }
                    catch (Throwable ignored) { }
                }
            }
        }, "credit-auto-checkin");
        worker.setDaemon(true);
        worker.start();
    }

    /** 手动触发一轮（设置页「刷新积分」用），同步返回汇总。 */
    public static double refreshSync() {
        double total = 0;
        try { total = runOnce(); } catch (Throwable ignored) { }
        return total;
    }

    /** 跑一轮：逐平台逐账号查余额 / 领签到，返回总积分。 */
    private static double runOnce() {
        String[] ids = {"buddy", "trae", "shenduan", "magicrew"};
        double total = 0;
        for (String ch : ids) {
            java.util.List<String> accs = AppState.accountsOf(ch);
            // 账号池空但当前在用这个平台时，用 loginCred 兜底查一次 ——
            // 老版本登录只写了 loginCred 没进池，不然积分永远是 0。
            if (accs.isEmpty()) {
                String cred = AppState.loginCred(ch);
                if (cred != null && !cred.isEmpty()) {
                    try {
                        double bal = 0;
                        if ("buddy".equals(ch)) bal = buddyCred(cred);
                        else if ("magicrew".equals(ch)) bal = magicrewCred(cred);
                        else if ("shenduan".equals(ch)) bal = shenduanBalance(cred);
                        total += bal;
                        LogStore.add("积分: " + ch + " 池空兜底 " + bal);
                    } catch (Throwable e) {
                        LogStore.add("积分: " + ch + " 兜底失败 " + e);
                    }
                }
            }
            for (String acc : accs) {
                try {
                    double bal = 0;
                    if ("buddy".equals(ch)) bal = buddyAccount(acc);
                    else if ("magicrew".equals(ch)) bal = magicrewAccount(acc);
                    else if ("shenduan".equals(ch)) bal = shenduanBalance(AppState.accountCred(acc));
                    if (bal > 0) {
                        AppState.setAccountCredit(acc, bal);
                        total += bal;
                    } else {
                        // 读不到就沿用上次缓存，别把总数冲成 0
                        double cached = AppState.accountCredit(acc);
                        if (cached > 0) total += cached;
                    }
                } catch (Throwable e) {
                    LogStore.add("积分: " + ch + " 读取异常 " + e);
                }
            }
        }
        AppState.setTotalCredit(total);
        AppState.setCreditUpdatedAt(System.currentTimeMillis());
        return total;
    }

    // ------------------------------------------------------------ WorkBuddy 国内版

    private static double buddyAccount(String acc) {
        return buddyCred(AppState.accountCred(acc));
    }

    /** 按凭据直接查（账号池空时用 loginCred 兜底走这条）。 */
    private static double buddyCred(String cred) {
        if (cred == null || cred.isEmpty()) return 0;
        // 先领今天的签到（每天一次），再查余额
        tryCheckin(cred);
        double bal = buddyBalance(cred);
        if (bal == 0) LogStore.add("积分: WorkBuddy 取到 0，cred长度=" + cred.length()
                + " 含token=" + (cred.indexOf("accessToken") >= 0 || cred.indexOf("access_token") >= 0));
        return bal;
    }

    private static void tryCheckin(String cred) {
        String today = new java.text.SimpleDateFormat("yyyy-MM-dd",
                java.util.Locale.US).format(new java.util.Date());
        if (today.equals(AppState.lastCheckinDate())) return;
        // 查状态：今天的都不用再领
        String status = post("https://www.codebuddy.cn/v2/billing/meter/checkin-activity-status",
                "{}", cred, true);
        if (status != null && (bool(status, "today_checked_in")
                || !bool(status, "active"))) {
            AppState.setLastCheckinDate(today);
            return;
        }
        String claim = post("https://www.codebuddy.cn/v2/billing/meter/daily-checkin",
                "{}", cred, true);
        AppState.setLastCheckinDate(today);
        LogStore.add("积分: 自动签到完成 " + (claim == null ? "" : clip(claim, 40)));
    }

    /** get-user-resource：按 CapacityType 取周期余量，避免订阅包 30x 高估。 */
    private static double buddyBalance(String cred) {
        String fmt = new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss",
                java.util.Locale.US).format(new java.util.Date());
        String body = "{\"PageNumber\":1,\"PageSize\":100,\"ProductCode\":\"p_tcaca\","
                + "\"Status\":[0,3],\"PackageEndTimeRangeBegin\":\"" + fmt + "\","
                + "\"PackageEndTimeRangeEnd\":\"2126-01-01 00:00:00\"}";
        String res = post("https://www.codebuddy.cn/v2/billing/meter/get-user-resource",
                body, cred, true);
        if (res == null) { LogStore.add("积分: WB余额 无响应"); return 0; }
        // 把原始响应打出来 —— 到底是 401 / 业务错误码 / 空 Accounts，一眼可见
        LogStore.add("积分: WB余额原始 " + clip(res, 300));
        double total = 0;
        java.util.List<String> rows = objects(res, "Accounts");
        if (rows.isEmpty()) LogStore.add("积分: WB余额 没解析到 Accounts 数组");
        LogStore.add("积分: WB余额 解析到 " + rows.size() + " 个包");
        long now = System.currentTimeMillis();
        for (String row : rows) {
            int type = (int) num(row, "CapacityType");
            boolean monthly = type == 4;
            boolean periodic = monthly || type == 2;
            double remain = periodic ? num(row, "CycleCapacityRemain") : num(row, "CapacityRemain");
            if (remain < 0) remain = 0;
            // 对齐 xdpool fetchCredits：月包(4)不过期；订阅(2)看 DeductionEndTime；
            // 一次性包看 ExpiredTime（没有就看 CycleEndTime）。过期包一律不计。
            long expiry = 0;
            if (!monthly) {
                if (type == 2) expiry = parseDateMs(str(row, "DeductionEndTime"));
                else {
                    expiry = parseDateMs(str(row, "ExpiredTime"));
                    if (expiry == 0) expiry = parseDateMs(str(row, "CycleEndTime"));
                }
            }
            if (expiry != 0 && expiry <= now) continue;
            // 一次性空包不显示；周期包即使 0 也要留（下个周期会回血）
            if (!periodic && remain <= 0) continue;
            total += remain;
        }
        return total;
    }

    // ------------------------------------------------------------ 书生·端砚
    /**
     * 端砚积分：GET /api/tokenplan/v1/credits/balance，
     * 用登录态 uaa-token 做 Bearer，取 usage_windows 里各窗口的 remaining_credits 之和。
     * 和 xdpool 的 shenduan-quota.ts 同一个口径。只有 API Key 没登录态就读不到。
     */
    private static double shenduanBalance(String cred) {
        if (cred == null || cred.isEmpty()) return 0;
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("(?:^|;\\s*)uaa-token=([^;]+)").matcher(cred);
        String token = m.find() ? m.group(1).trim() : "";
        // 端砚 byPhone 的凭据是整段响应 JSON（{"code":0,"data":{"token":"eyJ..."}}），
        // 页面 JS 拿不到 HttpOnly 的 Set-Cookie，所以 cred 里往往没有 "uaa-token=" 串。
        // xdpool 从响应 Set-Cookie 抠 uaa-token；这里等价于从响应 JSON 的 token 字段抠同一个 JWT。
        // 老账号（登录时没补 cookie）也能读到，不必重新登录。
        if (token.isEmpty()) token = str(cred, "token");
        if (token.isEmpty()) token = str(cred, "uaa_token");
        if (token.isEmpty()) token = str(cred, "accessToken");
        if (token.isEmpty()) { LogStore.add("积分: 端砚无 uaa-token，读不到积分"); return 0; }
        String url = "https://discovery.intern-ai.org.cn/api/tokenplan/v1/credits/balance";
        java.net.HttpURLConnection c = null;
        try {
            c = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
            c.setRequestMethod("GET");
            c.setConnectTimeout(12000);
            c.setReadTimeout(12000);
            c.setRequestProperty("Authorization", "Bearer " + token);
            c.setRequestProperty("Accept", "application/json");
            int code = c.getResponseCode();
            java.io.InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            if (in == null) return 0;
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            in.close();
            String body = new String(bo.toByteArray(), "UTF-8");
            LogStore.add("积分: 端砚余额原始 " + clip(body, 300));
            double total = 0;
            // usage_windows 是对象：{"5h":{...},"7d":{...}}，不是数组。
            // 按 xdpool shenduan-quota.ts 的口径只算 enabled:true 的 remaining_credits。
            String[] winKeys = {"5h", "7d"};
            for (String wk : winKeys) {
                String obj = subObject(body, wk);
                if (obj == null) continue;
                if (!rawTrue(obj, "enabled")) continue;
                total += num(obj, "remaining_credits");
            }
            return total;
        } catch (Throwable e) {
            LogStore.add("积分: 端砚余额失败 " + e);
            return 0;
        } finally {
            if (c != null) try { c.disconnect(); } catch (Throwable ignored) { }
        }
    }

    /** 取 JSON 里 "key":{...} 那个对象的原文（只处理一层嵌套）。 */
    private static String subObject(String json, String key) {
        if (json == null) return null;
        String needle = "\"" + key + "\"";
        int i = json.indexOf(needle);
        if (i < 0) return null;
        int b = json.indexOf('{', i + needle.length());
        if (b < 0) return null;
        int depth = 0;
        for (int k = b; k < json.length(); k++) {
            char ch = json.charAt(k);
            if (ch == '{') depth++;
            else if (ch == '}') { depth--; if (depth == 0) return json.substring(b, k + 1); }
        }
        return null;
    }

    /** 读原始 JSON 布尔（true/false 不带引号），str() 只认带引号的字符串。 */
    private static boolean rawTrue(String json, String key) {
        if (json == null) return false;
        String needle = "\"" + key + "\"";
        int i = json.indexOf(needle);
        if (i < 0) return false;
        int c = json.indexOf(':', i + needle.length());
        if (c < 0) return false;
        int j = c + 1;
        while (j < json.length() && Character.isWhitespace(json.charAt(j))) j++;
        return json.regionMatches(true, j, "true", 0, 4);
    }

    // ------------------------------------------------------------ 超级麦吉

    private static double magicrewAccount(String acc) {
        return magicrewCred(AppState.accountCred(acc));
    }

    /** 按凭据直接查（账号池空时用 loginCred 兜底走这条）。 */
    private static double magicrewCred(String cred) {
        if (cred == null || cred.isEmpty()) return 0;
        String jwt = cred.trim();
        String org = "";
        if (jwt.startsWith("{")) {
            jwt = str(jwt, "jwt");
            org = str(cred, "org");
            if (org.isEmpty()) org = str(cred, "organizationCode");
        }
        if (jwt.isEmpty()) return 0;

        String today = new java.text.SimpleDateFormat("yyyy-MM-dd",
                java.util.Locale.US).format(new java.util.Date());
        if (!today.equals(AppState.lastMagicCheckinDate())) {
            String claim = magicPost("https://i-magic-service.letsmagic.cn/api/v1/login-gift",
                    "{}", jwt, org);
            AppState.setLastMagicCheckinDate(today);
            LogStore.add("积分: 麦吉签到 " + (claim == null ? "" : clip(claim, 40)));
        }
        // 权威实测报文（dsh-providers-hub magicrew-credits.ts）：
        //   GET /api/v1/quota/points/total
        //   → { code: 1000, data: { total_points: 1093, expiring_quota_details: [...] } }
        // 成功码是 1000（不是 0/200），积分字段是 total_points（不是 total/points）。
        // 前几版读 total/points 就是这个恒 0 的根因。
        // 网页实测：裸 authorization 头；两个 provider-hub 实测用 Bearer。
        // 先后各试一次，取第一个非零结果，覆盖两种服务端校验策略。
        double bal = magicWallet(jwt, org, false);
        if (bal == 0) bal = magicWallet(jwt, org, true);
        if (bal == 0) LogStore.add("积分: 麦吉两种鉴权均取不到积分 jwt=" + jwt.length());
        return bal;
    }

    /** 读一次积分；bearer=false 用裸 token（网页行为），true 用 Bearer（provider-hub 行为）。 */
    private static double magicWallet(String jwt, String org, boolean bearer) {
        String wallet = magicGet("https://i-magic-service.letsmagic.cn/api/v1/quota/points/total",
                jwt, org, bearer);
        if (wallet == null) return 0;
        // HTTP 200 里藏业务错误码；401/403=登录失效，2182=组织不存在，2179=token 无效
        if (wallet.contains("\"code\":401") || wallet.contains("\"code\":403")
                || wallet.contains("\"code\":2182") || wallet.contains("\"code\":2179")) {
            LogStore.add("积分: 麦吉鉴权失败(bearer=" + bearer + ") " + clip(wallet, 60));
            return 0;
        }
        // 网页 JS：organization_total_points ?? total_points；再兜底 total/points。
        double bal = num(wallet, "organization_total_points");
        if (bal == 0) bal = num(wallet, "total_points");
        if (bal == 0) bal = num(wallet, "total");
        if (bal == 0) bal = num(wallet, "points");
        return bal;
    }

    /**
     * 麦吉业务 API 公共头（对齐 dsh-providers-hub magicrewApiHeaders）。
     * - UA 必须是完整浏览器串：短 "Mozilla/5.0" 会被上游风控挡下。
     * - organization-code 非空时附（国际站必需；国内站缺了也 200）。
     */
    private static final String MAGIC_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64)"
            + " AppleWebKit/537.36 (KHTML, like Gecko) Chrome/141.0.7390.55 Safari/537.36";

    private static String magicHeaders(String jwt, String org, boolean withContentType,
                                       boolean bearer) {
        String token = bearer ? "Bearer " + jwt : jwt;
        String reqId = java.util.UUID.randomUUID().toString();
        String h = "{\"accept\":\"application/json\",\"authorization\":\"" + token + "\""
                + ",\"User-Agent\":\"" + MAGIC_UA + "\""
                + ",\"language\":\"zh-CN\""
                + ",\"request-id\":\"" + reqId + "\""
                + ",\"origin\":\"https://www.letsmagic.cn\""
                + ",\"referer\":\"https://www.letsmagic.cn/\"";
        if (org != null && !org.isEmpty()) h += ",\"organization-code\":\"" + org + "\"";
        if (withContentType) h += ",\"content-type\":\"application/json\"";
        return h + "}";
    }

    private static String magicPost(String url, String body, String jwt, String org) {
        return post(url, body, magicHeaders(jwt, org, true, false), false);
    }

    private static String magicGet(String url, String jwt, String org, boolean bearer) {
        return post(url, null, magicHeaders(jwt, org, false, bearer), false);
    }

    // ------------------------------------------------------------ HTTP

    /**
     * @param rawCred true=传 AppState 的原始 JSON 凭据，由本类组装计费头；
     *                false=cred 直接就是要设进去的 header JSON。
     */
    private static String post(String url, String body, String cred, boolean rawCred) {
        java.net.HttpURLConnection c = null;
        try {
            c = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
            c.setRequestMethod(body == null ? "GET" : "POST");
            c.setConnectTimeout(12000);
            c.setReadTimeout(12000);
            if (rawCred) {
                String token = str(cred, "accessToken");
                if (token.isEmpty()) token = str(cred, "access_token");
                String uid = str(cred, "uid");
                if (uid.isEmpty()) uid = str(cred, "user_id");
                String domain = str(cred, "domain");
                c.setRequestProperty("Authorization", "Bearer " + token);
                c.setRequestProperty("Accept", "application/json");
                c.setRequestProperty("Content-Type", "application/json");
                // 这三个头缺一个，计费/签到端点就当「不是客户端发的」
                c.setRequestProperty("X-Product", "SaaS");
                c.setRequestProperty("X-Product-Code", "workbuddy");
                c.setRequestProperty("User-Agent", "WorkBuddy/5.5.2");
                if (!uid.isEmpty()) c.setRequestProperty("X-User-Id", uid);
                if (!domain.isEmpty()) c.setRequestProperty("X-Domain", domain);
                // xdpool 的 billingHeaders 会带这两个头；企业版账号缺了它们，
                // get-user-resource 直接给空 Accounts → 积分恒 0。
                // 登录时凭据里存的是 enterprise_id（LoginFlows），两种写法都读。
                String ent = str(cred, "enterprise_id");
                if (ent.isEmpty()) ent = str(cred, "enterpriseId");
                if (!ent.isEmpty()) {
                    c.setRequestProperty("X-Enterprise-Id", ent);
                    c.setRequestProperty("X-Tenant-Id", ent);
                }
            } else {
                java.util.Map<String, String> hs = objectMap(cred);
                for (java.util.Map.Entry<String, String> e : hs.entrySet())
                    c.setRequestProperty(e.getKey(), e.getValue());
            }
            if (body != null) {
                c.setDoOutput(true);
                java.io.OutputStream os = c.getOutputStream();
                os.write(body.getBytes("UTF-8"));
                os.close();
            }
            int code = c.getResponseCode();
            java.io.InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            if (in == null) return null;
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            in.close();
            return new String(bo.toByteArray(), "UTF-8");
        } catch (Throwable e) {
            LogStore.add("积分: 请求失败 " + url.substring(Math.max(0, url.lastIndexOf('/') + 1))
                    + " " + e);
            return null;
        } finally {
            if (c != null) try { c.disconnect(); } catch (Throwable ignored) { }
        }
    }

    // ------------------------------------------------------------ 极简 JSON

    /** 从 JSON 取字符串字段。 */
    private static String str(String json, String key) {
        if (json == null) return "";
        String needle = "\"" + key + "\"";
        int i = json.indexOf(needle);
        if (i < 0) return "";
        i = json.indexOf(':', i + needle.length());
        if (i < 0) return "";
        i = json.indexOf('"', i + 1);
        if (i < 0) return "";
        int j = json.indexOf('"', i + 1);
        if (j < 0) return "";
        return unescape(json.substring(i + 1, j));
    }

    private static double num(String json, String key) {
        if (json == null) return 0;
        String needle = "\"" + key + "\"";
        int i = json.indexOf(needle);
        if (i < 0) return 0;
        i = json.indexOf(':', i + needle.length());
        if (i < 0) return 0;
        int j = i + 1;
        while (j < json.length() && Character.isWhitespace(json.charAt(j))) j++;
        int k = j;
        if (k < json.length() && (json.charAt(k) == '-' || json.charAt(k) == '+')) k++;
        while (k < json.length() && (Character.isDigit(json.charAt(k))
                || json.charAt(k) == '.' || json.charAt(k) == 'e' || json.charAt(k) == 'E')) k++;
        try { return Double.parseDouble(json.substring(j, k)); }
        catch (Throwable e) { return 0; }
    }

    private static boolean bool(String json, String key) {
        if (json == null) return false;
        String needle = "\"" + key + "\"";
        int i = json.indexOf(needle);
        if (i < 0) return false;
        int v = json.indexOf("true", i + needle.length());
        int f = json.indexOf("false", i + needle.length());
        return v >= 0 && (f < 0 || v < f);
    }

    /** 取数组里每个 {…} 对象的原文（支持嵌套，靠大括号配平）。 */
    private static java.util.List<String> objects(String json, String arrayKey) {
        java.util.List<String> out = new java.util.ArrayList<String>();
        if (json == null) return out;
        String needle = "\"" + arrayKey + "\"";
        int at = json.indexOf(needle);
        if (at < 0) return out;
        at = json.indexOf('[', at + needle.length());
        if (at < 0) return out;
        int depth = 0, start = -1;
        for (int i = at; i < json.length(); i++) {
            char ch = json.charAt(i);
            if (ch == '{') {
                if (depth == 0) start = i;
                depth++;
            } else if (ch == '}') {
                depth--;
                if (depth == 0 && start >= 0) {
                    out.add(json.substring(start, i + 1));
                    start = -1;
                }
            } else if (ch == ']' && depth == 0) {
                // 数组结束才停。旧版在第一个对象的 } 就 break，
                // Accounts 有几十条只解析了第一条 —— WorkBuddy 积分恒 0/偏低的真凶。
                break;
            }
        }
        return out;
    }

    /** 端砚/WorkBuddy 报文里的时间串转毫秒；解析不出返回 0。 */
    private static long parseDateMs(String raw) {
        if (raw == null || raw.isEmpty()) return 0;
        try {
            long v = Long.parseLong(raw.trim());
            if (v > 1_000_000_000_000L) return v;
        } catch (Throwable ignored) { }
        try {
            java.text.SimpleDateFormat f = new java.text.SimpleDateFormat(
                    "yyyy-MM-dd HH:mm:ss", java.util.Locale.US);
            f.setLenient(true);
            return f.parse(raw).getTime();
        } catch (Throwable ignored) { }
        return 0;
    }

    /** 把 header JSON 拆成 Map（值里不含引号，够用）。 */
    private static java.util.Map<String, String> objectMap(String json) {
        java.util.Map<String, String> out = new java.util.LinkedHashMap<String, String>();
        if (json == null) return out;
        int i = 0;
        while ((i = json.indexOf('"', i)) >= 0) {
            int j = json.indexOf('"', i + 1);
            if (j < 0) break;
            String key = json.substring(i + 1, j);
            int c = json.indexOf(':', j + 1);
            if (c < 0) break;
            int s = json.indexOf('"', c + 1);
            if (s < 0) break;
            int e = json.indexOf('"', s + 1);
            if (e < 0) break;
            out.put(key, unescape(json.substring(s + 1, e)));
            i = e + 1;
        }
        return out;
    }

    private static String unescape(String s) {
        return s.replace("\\\"", "\"").replace("\\\\", "\\").replace("\\n", "\n");
    }

    private static String clip(String s, int n) {
        return s.length() <= n ? s : s.substring(0, n);
    }
}
