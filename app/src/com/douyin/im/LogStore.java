package com.douyin.im;

import java.util.ArrayList;
import java.util.List;

/**
 * 全局日志缓冲。
 *
 * 引擎跑在前台服务里，页面随时可能被销毁重建，
 * 所以日志不能只存在 TextView 里 —— 这里留一份，页面回来时能完整还原。
 *
 * 另外按用户要求支持「自动保存到文件 + 最大占用」，参考 AstrBot 的做法：
 * 超过上限就从头截掉一部分，只留最近的。
 */
public final class LogStore {

    /*
     * 内存里留多少行。
     *
     * 原来是 4000 行 —— 按现在的日志密度（每一轮扫描好几行）不到一小时就
     * 被顶掉，用户看到的就是「旧日志被吞了」。提到 20000 行，按每行 ~90 字
     * 算大约 1.8MB 堆，手机上完全撑得住；同时把文件那侧的 trim 也一起放宽。
     */
    private static final int MAX = 20000;
    private static final List<String> LINES = new ArrayList<String>();
    private static final List<Sink> SINKS = new ArrayList<Sink>();

    /**
     * 已经被从头部丢弃的行数。
     *
     * 日志页要「记住用户看的是哪一行」，而列表会从头部裁剪 —— 单靠下标会
     * 错位。每行的绝对序号 = dropped() + 下标，裁剪时一起递增，
     * 序号就永远指向同一行。
     */
    private static long DROPPED = 0L;

    /** 自动保存开关（设置页可关） */
    private static boolean autoSave = true;
    /** 单文件最大字节数，默认 2MB */
    private static long maxBytes = 2L * 1024L * 1024L;

    public interface Sink {
        void onLine(String line);
    }

    private LogStore() { }

    /**
     * 日志目录。
     *
     * 用户 m03594 第 3 条：「怎么只会保存一个日志，改成会保存多个」。
     * 原来所有内容都往同一个 douim.log 里怼，超过 2MB 就从头部截断 ——
     * 想翻昨天那次发送的记录，早就被今天的日志挤掉了。
     *
     * 现在按天分文件：douim-2026-11-19.log / douim-2026-11-18.log …
     * 每份各自受 maxBytes 限制，互不影响；设置页能看到目录和文件数。
     *
     * 目录选择顺序（越靠前越好找）：
     *   1. API<29 且已授权：/sdcard/Download/douim/
     *   2. 其余情况：…/Android/data/com.douyin.im/files/logs/
     *      —— 这条不需要任何权限，Android 4.4 起就能写，文件管理器进得去；
     *   3. 最后才是内部私有目录。
     */
    public static java.io.File dir() {
        android.content.Context c = AppCtx.get();
        if (c == null) return null;
        if (android.os.Build.VERSION.SDK_INT < 29) {
            try {
                if (c.checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
                        == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    java.io.File dir = new java.io.File(
                            android.os.Environment.getExternalStorageDirectory(), "Download/douim");
                    if (!dir.exists()) dir.mkdirs();
                    if (dir.isDirectory() && dir.canWrite()) return dir;
                }
            } catch (Throwable ignored) { }
        }
        try {
            java.io.File ext = c.getExternalFilesDir(null);
            if (ext != null) {
                java.io.File dir = new java.io.File(ext, "logs");
                if (!dir.exists()) dir.mkdirs();
                if (dir.isDirectory() && dir.canWrite()) return dir;
            }
        } catch (Throwable ignored) { }
        return c.getFilesDir();
    }

    /** 当天那份日志文件，例如 douim-2026-11-19.log */
    public static java.io.File file() {
        java.io.File dir = dir();
        if (dir == null) return null;
        return new java.io.File(dir, "douim-" + day() + ".log");
    }

    /** 今天，形如 2026-11-19（按本地时区，跨零点自动换文件） */
    private static String day() {
        return new java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
                .format(new java.util.Date());
    }

    /** 全部日志文件，按修改时间倒序（最新的排最前） */
    public static java.util.List<java.io.File> files() {
        java.util.List<java.io.File> out = new java.util.ArrayList<java.io.File>();
        java.io.File dir = dir();
        if (dir == null || !dir.isDirectory()) return out;
        java.io.File[] fs = dir.listFiles();
        if (fs == null) return out;
        for (java.io.File f : fs) {
            if (f != null && f.isFile() && f.getName().startsWith("douim-")
                    && f.getName().endsWith(".log")) {
                out.add(f);
            }
        }
        java.util.Collections.sort(out, new java.util.Comparator<java.io.File>() {
            public int compare(java.io.File a, java.io.File b) {
                long x = a.lastModified(), y = b.lastModified();
                return x == y ? 0 : (x < y ? 1 : -1);
            }
        });
        return out;
    }

    /** 日志目录的绝对路径，设置页直接展示 */
    public static String dirPathText() {
        java.io.File d = dir();
        if (d == null) return "（拿不到存储位置）";
        return d.getAbsolutePath();
    }

    /** 所有日志文件加起来多大 */
    public static long totalSize() {
        long n = 0L;
        for (java.io.File f : files()) n += f.length();
        return n;
    }

    /** 「目录」+「几个文件、共多大」一句话概述 */
    public static String filesText() {
        java.util.List<java.io.File> fs = files();
        long n = 0L;
        for (java.io.File f : fs) n += f.length();
        return fs.size() + " 个文件 · 共 " + LogFmt.bytes(n) + " · 单文件上限 "
                + LogFmt.bytes(maxBytes);
    }

    /** 日志文件（保留旧签名，给老的调用点用） */
    /**
     * 日志文件位置。
     *
     * 默认放手机存储的 Download/douim/ —— 用户能直接用文件管理器翻出来。
     * 外部存储不可用（没授权/没挂载）时退回应用私有目录。
     */

    public static boolean autoSave() { return autoSave; }

    public static void setAutoSave(boolean v) {
        autoSave = v;
        if (AppState.sp() != null) AppState.sp().edit().putBoolean("logAutoSave", v).apply();
    }

    public static long maxBytes() { return maxBytes; }

    public static void setMaxBytes(long v) {
        if (v < 64L * 1024L) v = 64L * 1024L;
        maxBytes = v;
        if (AppState.sp() != null) AppState.sp().edit().putLong("logMaxBytes", v).apply();
    }

    /** 所有日志加起来多大（分天之后，问「一共占多少」才有意义） */
    public static long fileSize() {
        return totalSize();
    }

    /** 给人看的大小描述，例如「3 个文件 · 共 1.2M · 单文件上限 2.0M」 */
    public static String fileSizeText() {
        return filesText();
    }

    /** 日志目录的真实路径，设置页直接展示，用户能照着去文件管理器里翻 */
    public static String filePathText() {
        return dirPathText();
    }

    /** 删除全部本地日志（分天之后，用户点一次应该清干净） */
    public static void deleteFile() {
        for (java.io.File f : files()) {
            //noinspection ResultOfMethodCallIgnored
            f.delete();
        }
    }

    public static void add(String s) {
        if (s == null) return;
        // 统一格式：去掉 emoji、去掉行首多余空格、每行前面加 [HH:mm:ss]
        String raw = LogFmt.clean(s);
        if (raw.isEmpty()) return;
        String[] parts = raw.split("\n", -1);
        StringBuilder sb = new StringBuilder(raw.length() + 16);
        for (int k = 0; k < parts.length; k++) {
            if (parts[k].isEmpty()) continue;
            if (sb.length() > 0) sb.append('\n');
            sb.append(LogFmt.stamp()).append(portTag(parts[k])).append(parts[k]);
        }
        s = sb.toString();
        synchronized (LINES) {
            LINES.add(s);
            int drop = LINES.size() - MAX;
            if (drop > 0) {
                LINES.subList(0, drop).clear();
                DROPPED += drop;
            }
        }
        writeFile(s);
        Sink[] arr;
        synchronized (SINKS) {
            arr = SINKS.toArray(new Sink[0]);
        }
        for (Sink k : arr) {
            try { k.onLine(s); } catch (Exception ignored) { }
        }
    }

    /**
     * 每条「这条是本机端口干的」日志前面挂一个 PORT(xxxx): 前缀。
     *
     * 用户要的是能一眼看出「这一下发包是哪个端口打出去的」——
     * 端口被占、临时换到 8792 的时候，日志里就分不清是谁发的了。
     * 这里只给发送类日志挂前缀（TX / → / 发送失败），别的行保持原样，
     * 免得整屏日志都变成 PORT 开头反而看不见内容。
     */
    private static String portTag(String line) {
        if (line == null || line.isEmpty()) return "";
        boolean send = line.startsWith("TX:")
                || line.startsWith("TX ")
                || line.startsWith("\u2192 ")
                || line.startsWith("发送失败")
                || line.startsWith("收到 ")
                || line.startsWith("RX:");
        if (!send) return "";
        int port = 0;
        try {
            port = LocalApi.currentPort();
        } catch (Throwable ignored) { }
        if (port <= 0) return "";
        return "PORT(" + port + "): ";
    }

    /** 自动保存：超上限就把旧内容截掉一半，保证不会无限涨 */
    private static void writeFile(String line) {
        if (!autoSave) return;
        java.io.File f = file();
        if (f == null) return;
        try {
            if (f.exists() && f.length() > maxBytes) {
                trim(f, maxBytes / 2);
            }
            java.io.FileOutputStream out = new java.io.FileOutputStream(f, true);
            try {
                out.write((line + "\n").getBytes("UTF-8"));
            } finally {
                out.close();
            }
        } catch (Throwable ignored) { }
    }

    private static void trim(java.io.File f, long keepLast) {
        try {
            java.io.RandomAccessFile raf = new java.io.RandomAccessFile(f, "rw");
            try {
                long len = raf.length();
                long from = len - keepLast;
                if (from <= 0) return;
                byte[] buf = new byte[(int) (len - from)];
                raf.seek(from);
                raf.readFully(buf);
                raf.setLength(0);
                raf.seek(0);
                raf.write(buf);
            } finally {
                raf.close();
            }
        } catch (Throwable ignored) { }
    }

    /** 读出文件全文（下载/导出用） */
    public static String fileText() {
        java.io.File f = file();
        if (f == null || !f.exists()) return "";
        try {
            java.io.FileInputStream in = new java.io.FileInputStream(f);
            try {
                byte[] b = new byte[(int) Math.min(f.length(), 8L * 1024L * 1024L)];
                int n = 0;
                while (n < b.length) {
                    int r = in.read(b, n, b.length - n);
                    if (r <= 0) break;
                    n += r;
                }
                return new String(b, 0, n, "UTF-8");
            } finally {
                in.close();
            }
        } catch (Throwable e) {
            return "";
        }
    }

    /** 从 SharedPreferences 恢复用户选过的开关与上限 */
    public static void loadPrefs() {
        if (AppState.sp() == null) return;
        autoSave = AppState.sp().getBoolean("logAutoSave", true);
        long v = AppState.sp().getLong("logMaxBytes", 2L * 1024L * 1024L);
        if (v < 64L * 1024L) v = 64L * 1024L;
        maxBytes = v;
    }

    public static List<String> all() {
        synchronized (LINES) {
            return new ArrayList<String>(LINES);
        }
    }

    public static void clear() {
        synchronized (LINES) {
            DROPPED += LINES.size();
            LINES.clear();
        }
    }

    /** 已经被从头部丢弃的行数 —— 配合下标算出「这是第几行」的绝对序号 */
    public static long dropped() {
        synchronized (LINES) { return DROPPED; }
    }

    public static int size() {
        synchronized (LINES) { return LINES.size(); }
    }

    public static void register(Sink s) {
        if (s == null) return;
        synchronized (SINKS) {
            if (!SINKS.contains(s)) SINKS.add(s);
        }
    }

    public static void unregister(Sink s) {
        synchronized (SINKS) { SINKS.remove(s); }
    }
}
