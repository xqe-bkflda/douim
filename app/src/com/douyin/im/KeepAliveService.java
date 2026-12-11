package com.douyin.im;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

/**
 * 常驻前台服务：把 AutoReply 引擎放在这里跑。
 *
 * 之前引擎是挂在 MainActivity 上的，一按 home 键 Activity 进后台，
 * 系统就把它的线程冻住（doze / App Standby），消息自然收不到。
 * 现在换成前台服务 + WakeLock，进程有通知栏常驻身份，切后台照样轮询。
 */
public class KeepAliveService extends Service implements AutoReply.Log {

    public static final String ACTION_START = "com.douyin.im.START";
    public static final String ACTION_STOP = "com.douyin.im.STOP";
    public static final String CHANNEL = "miraim_engine";
    public static final int NOTI_ID = 0x4D49; // "MI"

    /** 引擎状态回调，Activity 在前台时挂上来就能看到日志 */
    public interface Sink {
        void line(String s);
    }

    private static AutoReply engine;
    private static ImClient engineClient;
    private static Sink sink;
    private static PowerManager.WakeLock wake;
    private static boolean started = false;

    public static void setSink(Sink s) { sink = s; }

    public static boolean isRunning() { return started && engine != null && engine.isRunning(); }

    public static AutoReply engine() { return engine; }

    public static ImClient client() { return engineClient; }

    /** 更新当前盯住的会话（从悬浮球或主页选会话时调） */
    public static void focus(String convId, int convType, long shortId) {
        if (engine == null) return;
        if (engineClient == null) return;
        engine.focusConvId = convId == null ? "" : convId;
        engine.focusConvType = convType;
        engine.focusShortId = shortId;
    }

    /**
     * 换账号 / 重新登录之后让引擎按新 token 重建。
     *
     * 以前 boot() 只在 engine == null 时建，登录页换了 token 回来引擎还是
     * 拿着旧的那份 ImClient 在跑（旧 token 直接 401），看起来就是
     * 「重新登录了，但必须杀进程重启才生效」。
     */
    public static void restart(Context ctx) {
        if (engine != null) engine.stop();
        engine = null;
        engineClient = null;
        started = false;
        if (ctx != null && AppState.logged()) start(ctx);
    }

    /** 引擎手上那个 ImClient 的 token 跟磁盘上的是不是已经不是同一个了 */
    public static boolean tokenStale() {
        if (engineClient == null) return false;
        String a = AppState.token == null ? "" : AppState.token;
        String b = engineClient.token == null ? "" : engineClient.token;
        return !a.equals(b);
    }

    public static void start(Context ctx) {
        Intent i = new Intent(ctx, KeepAliveService.class);
        i.setAction(ACTION_START);
        if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i);
        else ctx.startService(i);
    }

    public static void stop(Context ctx) {
        Intent i = new Intent(ctx, KeepAliveService.class);
        i.setAction(ACTION_STOP);
        ctx.startService(i);
    }

    @Override
    public IBinder onBind(Intent i) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? ACTION_START : intent.getAction();
        if (ACTION_STOP.equals(action)) {
            shutdown();
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }

        AppCtx.init(getApplicationContext());
        // 关键：进程被系统单独拉起时（用户没打开过界面），AppState.sp 还是 null，
        // 于是 setMsgCursor / setWm 全是空操作 —— 游标和水位永远落不了盘，
        // 每次重启重拉几 MB 历史，每个会话每轮都当「第一次见到」拉 8 条完整消息。
        com.douyin.im.AppState.init(getApplicationContext());
        // 只有 dsh 模式才开本地端口；外部 API 模式服务被系统拉起时也保持关闭
        if (AppState.useDsh()) LocalApi.start(); else LocalApi.stop();
        startForeground(NOTI_ID, buildNotification("正在监听消息", "指令：/取信息 · /发包 · /id"));
        acquireWake();

        // 原来这里是 if (!isRunning()) boot()：引擎活着就完全走不到 boot，
        // 于是换了 token 也没人重建。现在 boot 自己判 token 有没有变。
        boot();
        return START_STICKY;   // 被系统杀掉后自动拉起
    }

    private void boot() {
        SharedPreferences sp = getSharedPreferences("miraim", MODE_PRIVATE);
        String token = sp.getString("token", "");
        String uid = sp.getString("uid", "");
        if (token == null || token.isEmpty()) {
            note("⚠️ 还没登录，服务在等 token");
            return;
        }
        // 磁盘上的 token / uid 已经换了（重新登录、换号），旧引擎必须重建，
        // 否则它拿着一份失效的 ImClient 一直 401，用户以为要重启软件才生效。
        if (engine != null && engineClient != null) {
            String oldT = engineClient.token == null ? "" : engineClient.token;
            String oldU = engineClient.deviceId == null ? "" : engineClient.deviceId;
            if (!oldT.equals(token) || !oldU.equals(uid)) {
                note("🔑 token 变了，重建引擎（uid " + oldU + " → " + uid + "）");
                if (engine != null) engine.stop();
                engine = null;
                engineClient = null;
                started = false;
            }
        }
        if (engine != null) {
            /*
             * 之前这里每次都写一行「引擎已在运行，忽略重复启动」。
             * onResume / 切页 / 通知点击都会打一遍，日志被刷屏，
             * 用户以为「老是重复启动」。重复启动本来就是正常幂等，
             * 静默返回即可 —— 只有 token 变了重建时才值得留一行。
             */
            if (com.douyin.im.AppState.useDsh()) LocalApi.start();
            return;
        }
        engineClient = new ImClient(token, uid, sp.getString("cookie", ""));
        engineClient.selfName = sp.getString("selfName", "");
        if (engineClient.selfName == null || engineClient.selfName.isEmpty()) {
            engineClient.selfName = ImClient.selfNameCache;
        }
        engine = new AutoReply(engineClient, this);
        // 恢复上次盯住的会话（Activity 可能在服务启动前就把 focus 存进来了）
        String fid = sp.getString("focusConvId", "");
        if (fid != null && !fid.isEmpty()) {
            engine.focusConvId = fid;
            engine.focusConvType = sp.getInt("focusConvType", 1);
            engine.focusShortId = sp.getLong("focusShortId", 0L);
            note("🎯 盯住上次的会话 " + fid);
        }
        engine.start();
        started = true;
        note("✅ 引擎已启动 · uid=" + uid);
        /*
         * 外部 API 模式：代聊由 App 自己跑（见 ApiBrain）。
         *
         * 这条必须在引擎起来之后再调 —— ApiBrain 要发消息，得先有
         * KeepAliveService.client() 那条 ImClient。之前外部 API 模式
         * 全靠 dsh 插件来取收件箱，没装 dsh 的人一句话都收不到。
         */
        com.douyin.im.ApiBrain.refresh();
    }

    private void shutdown() {
        com.douyin.im.ApiBrain.current().stop();
        if (engine != null) { engine.stop(); engine = null; }
        engineClient = null;
        started = false;
        releaseWake();
    }

    @Override
    public void onDestroy() {
        shutdown();
        super.onDestroy();
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        // 用户从最近任务里划掉 App：这里不自杀，让引擎继续跑
        super.onTaskRemoved(rootIntent);
    }

    // ------------------------------------------------------------ 通知

    private Notification buildNotification(String title, String text) {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null && nm.getNotificationChannel(CHANNEL) == null) {
                NotificationChannel ch = new NotificationChannel(CHANNEL,
                        getString(R.string.engine_channel), NotificationManager.IMPORTANCE_LOW);
                ch.setShowBadge(false);
                nm.createNotificationChannel(ch);
            }
        }
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL)
                : new Notification.Builder(this);
        b.setContentTitle(title)
                .setContentText(text)
                .setSmallIcon(android.R.drawable.stat_notify_chat)
                .setOngoing(true)
                .setOnlyAlertOnce(true);
        Intent open = new Intent(this, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open,
                Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
        b.setContentIntent(pi);
        return b.build();
    }

    private void updateNotification(String text) {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm != null) nm.notify(NOTI_ID, buildNotification(getString(R.string.engine_title), text));
    }

    // ------------------------------------------------------------ WakeLock

    private void acquireWake() {
        if (wake != null && wake.isHeld()) return;
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        if (pm == null) return;
        wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "miraim:engine");
        wake.setReferenceCounted(false);
        wake.acquire();
    }

    private void releaseWake() {
        if (wake != null && wake.isHeld()) wake.release();
        wake = null;
    }

    // ------------------------------------------------------------ 日志

    @Override
    public void line(String s) {
        // 只落一次：Activity 在前台时交给它写（它的 Sink 里本来就会 LogStore.add），
        // 页面销毁了才自己写。原来这里和 Sink 各写一遍，输出页每条日志都会重复两行。
        Sink k = sink;
        if (k != null) k.line(s);
        else LogStore.add(s);
    }

    private void note(String s) {
        line(s);
        updateNotification(s);
    }
}
