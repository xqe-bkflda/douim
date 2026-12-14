package com.douyin.im;

import android.content.Context;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/**
 * 本地存档：把会话和消息落到磁盘。
 *
 * 为什么要有这个东西：
 *
 *   以前所有消息只活在内存里 —— {@code PageChats.MSG_CACHE} 是个 HashMap，
 *   防撤回的 {@code ImClient.ORIG} 也是个 HashMap，App 一退出全没了。
 *   于是「群解散了想翻解散前的聊天记录」这件事根本做不到：
 *   服务端不再返回这个会话，列表里连入口都没有，本地也没有任何东西可看。
 *
 * 存什么：
 *
 *   <pre>
 *   files/archive/convs.txt      一行一个会话（字段用 \u0001 分隔）
 *   files/archive/m_<hash>.txt   一个会话一个文件，一行一条消息
 *   </pre>
 *
 * 为什么不用 SQLite：
 *
 *   这个工程的构建链只有 android.jar，没有 AndroidX 也没有 room；
 *   手写 SQLite 的 DDL 和游标比按行存还啰嗦，而我们要的东西结构简单
 *   （每个会话一个追加文件，按 serverMsgId 去重）。
 *   行格式里所有可能含换行的字段（content / rawKeep / refText）都做了转义，
 *   所以「一行一条」是安全的。
 *
 * 生命周期：
 *
 *   · 收到/拉到消息时 {@link #saveMsgs} 顺手写一份（懒写，见 dirty 表）；
 *   · 会话列表刷新时 {@link #saveConvs} 覆盖写；
 *   · 启动时 {@link #loadMsgs} / {@link #loadConvs} 读回来；
 *   · 群解散后 {@link #mergeGhosts} 把存档里有、服务端没有的会话补回列表。
 */
public final class Archive {

    private Archive() { }

    /** 字段分隔符：\u0001 不会出现在正常文本里 */
    private static final String FS = "\u0001";
    /** 转义：换行 / 回车 / 反斜杠 */
    private static final String NL = "\\n";
    private static final String CR = "\\r";
    private static final String BS = "\\\\";

    /** 每个会话最多留多少条，防止存档无限涨 */
    private static final int MAX_PER_CONV = 4000;

    /** 递归删掉一个目录里的所有内容（保留目录本身） */
    static void wipe(File d) {
        if (d == null || !d.exists()) return;
        File[] fs = d.listFiles();
        if (fs == null) return;
        for (File f : fs) {
            try {
                if (f.isDirectory()) wipe(f);
                f.delete();
            } catch (Throwable ignored) { }
        }
    }

    private static File dir() {
        File d = new File(AppCtx.get().getFilesDir(), "archive");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    private static File convFile() {
        return new File(dir(), "convs.txt");
    }

    /** 一个会话一个文件；用 conversationId 的 hash 当文件名（id 里有冒号，不能直接当文件名）。 */
    private static File msgFile(String convId) {
        String k = convId == null ? "" : convId;
        return new File(dir(), "m_" + Integer.toHexString(k.hashCode()) + ".txt");
    }

    // ------------------------------------------------------------ 转义

    /**
     * 把可能含换行/分隔符的字符串压成一行。
     *
     * 注意顺序：先转反斜杠，再转换行 —— 反过来会把 `\n` 里的反斜杠再转一遍，
     * 读回来就多一个。
     */
    private static String esc(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(s.length() + 16);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\') sb.append(BS);
            else if (c == '\n') sb.append(NL);
            else if (c == '\r') sb.append(CR);
            else if (c == '\u0001') sb.append(' ');
            else sb.append(c);
        }
        return sb.toString();
    }

    private static String unesc(String s) {
        if (s == null || s.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c != '\\' || i + 1 >= s.length()) { sb.append(c); continue; }
            char n = s.charAt(i + 1);
            if (n == 'n') { sb.append('\n'); i++; }
            else if (n == 'r') { sb.append('\r'); i++; }
            else if (n == '\\') { sb.append('\\'); i++; }
            else sb.append(c);
        }
        return sb.toString();
    }

    // ------------------------------------------------------------ 会话

    /** 覆盖写会话列表（服务端那批 + 存档里的幽灵会话由调用方合并后传进来）。 */
    public static void saveConvs(List<ImClient.Conv> list) {
        if (list == null) return;
        try {
            StringBuilder sb = new StringBuilder();
            for (ImClient.Conv c : list) {
                if (c == null || c.conversationId == null || c.conversationId.isEmpty()) continue;
                sb.append(esc(c.conversationId)).append(FS)
                  .append(c.shortId).append(FS)
                  .append(c.type).append(FS)
                  .append(c.toUserId).append(FS)
                  .append(esc(c.name)).append(FS)
                  .append(esc(c.groupName)).append(FS)
                  .append(esc(c.avatar)).append(FS)
                  .append(c.members).append(FS)
                  .append(esc(c.lastText)).append(FS)
                  .append(c.lastTime).append(FS)
                  .append(c.lastFromMe ? 1 : 0).append(FS)
                  .append(c.sortTime).append(FS)
                  .append(c.stickTop ? 1 : 0).append(FS)
                  .append(c.createTime).append(FS)
                  .append(c.ownerUid).append(FS)
                  .append(esc(c.alias)).append(FS)
                  .append(esc(c.douyinId)).append(FS)
                  .append(esc(c.secUid)).append(FS)
                  .append(c.inboxType).append(FS)
                  .append(esc(c.secConvId)).append("\n");
            }
            FileOutputStream o = new FileOutputStream(convFile());
            o.write(sb.toString().getBytes("UTF-8"));
            o.close();
        } catch (Throwable ignored) { }
    }

    /** 读回存档里的会话（服务端拿不到时用）。 */
    public static List<ImClient.Conv> loadConvs() {
        List<ImClient.Conv> out = new ArrayList<ImClient.Conv>();
        File f = convFile();
        if (!f.exists()) return out;
        BufferedReader r = null;
        try {
            r = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"));
            String line;
            while ((line = r.readLine()) != null) {
                if (line.isEmpty()) continue;
                String[] p = line.split(FS, -1);
                if (p.length < 20) continue;
                ImClient.Conv c = new ImClient.Conv();
                c.conversationId = unesc(p[0]);
                c.shortId = num(p[1]);
                c.type = (int) num(p[2]);
                c.toUserId = num(p[3]);
                c.name = unesc(p[4]);
                c.groupName = unesc(p[5]);
                c.avatar = unesc(p[6]);
                c.members = (int) num(p[7]);
                c.lastText = unesc(p[8]);
                c.lastTime = num(p[9]);
                c.lastFromMe = "1".equals(p[10]);
                c.sortTime = num(p[11]);
                c.stickTop = "1".equals(p[12]);
                c.createTime = num(p[13]);
                c.ownerUid = num(p[14]);
                c.alias = unesc(p[15]);
                c.douyinId = unesc(p[16]);
                c.secUid = unesc(p[17]);
                c.inboxType = (int) num(p[18]);
                c.secConvId = unesc(p[19]);
                if (!c.conversationId.isEmpty()) out.add(c);
            }
        } catch (Throwable ignored) {
        } finally {
            if (r != null) try { r.close(); } catch (Throwable ignored) { }
        }
        return out;
    }

    // ------------------------------------------------------------ 消息

    /** 磁盘上这个会话已经存了哪些 serverMsgId（去重用）。 */
    private static final Map<String, LinkedHashSet<Long>> SEEN =
            new HashMap<String, LinkedHashSet<Long>>();

    /**
     * 把一个会话的消息追加进存档。
     *
     * 按 serverMsgId 去重 —— 同一个会话会被反复拉取（进页面、翻历史、代聊轮询），
     * 不去重的话文件会以肉眼可见的速度膨胀。
     * 内存里维护 SEEN 表，第一次读文件时建起来，之后每次都只是查集合。
     */
    public static void saveMsgs(String convId, List<ImClient.Msg> msgs) {
        if (convId == null || convId.isEmpty() || msgs == null || msgs.isEmpty()) return;
        try {
            LinkedHashSet<Long> seen = seenOf(convId);
            StringBuilder add = new StringBuilder();
            synchronized (seen) {
                for (ImClient.Msg m : msgs) {
                    if (m == null || m.serverMsgId == 0) continue;
                    if (seen.contains(m.serverMsgId)) {
                        /*
                         * 已经存过：但防撤回的原文可能是后来才拿到的
                         * （先看到空壳、后来补到原文），这种情况要更新那一行。
                         * 简化处理：原文非空且和存档里的不同 → 重写整个文件。
                         * 重写很便宜（一个会话几千行），比维护行号索引省事得多。
                         */
                        if (m.rawKeep != null && !m.rawKeep.isEmpty()) {
                            String old = RAW_INDEX.get(key(convId, m.serverMsgId));
                            if (old == null || !old.equals(m.rawKeep)) {
                                rewriteOne(convId, m);
                            }
                        }
                        continue;
                    }
                    seen.add(m.serverMsgId);
                    add.append(msgLine(m)).append("\n");
                }
            }
            if (add.length() == 0) return;
            FileOutputStream o = new FileOutputStream(msgFile(convId), true);
            o.write(add.toString().getBytes("UTF-8"));
            o.close();
            trimIfNeeded(convId, seen);
        } catch (Throwable ignored) { }
    }

    /**
     * 一批跨会话的消息（全局流用）：按 conversationId 分组后分别落盘。
     *
     * cmd 12048 的 get_user_message 一次能带回所有会话的新消息，
     * 所以这里要先分组 —— 存档是「一个会话一个文件」的结构。
     */
    public static void saveMsgsGrouped(List<ImClient.Msg> all) {
        if (all == null || all.isEmpty()) return;
        Map<String, List<ImClient.Msg>> byConv = new HashMap<String, List<ImClient.Msg>>();
        for (ImClient.Msg m : all) {
            if (m == null || m.conversationId == null || m.conversationId.isEmpty()) continue;
            List<ImClient.Msg> l = byConv.get(m.conversationId);
            if (l == null) {
                l = new ArrayList<ImClient.Msg>();
                byConv.put(m.conversationId, l);
            }
            l.add(m);
        }
        for (Map.Entry<String, List<ImClient.Msg>> e : byConv.entrySet()) {
            try { saveMsgs(e.getKey(), e.getValue()); } catch (Throwable ignored) { }
        }
    }

    /** 原文索引：convId:msgId → rawKeep，用来判断要不要重写那一行。 */
    private static final Map<String, String> RAW_INDEX = new HashMap<String, String>();

    private static String key(String convId, long msgId) {
        return convId + ":" + msgId;
    }

    private static String msgLine(ImClient.Msg m) {
        RAW_INDEX.put(key(m.conversationId, m.serverMsgId),
                m.rawKeep == null ? "" : m.rawKeep);
        return esc(String.valueOf(m.serverMsgId)).replace(FS, "")
                + FS + m.sender
                + FS + m.messageType
                + FS + esc(m.content)
                + FS + m.createTime
                + FS + m.status
                + FS + esc(m.conversationId)
                + FS + m.conversationType
                + FS + m.shortId
                + FS + esc(m.rawKeep)
                + FS + m.refMsgId
                + FS + m.refMsgType
                + FS + m.refStatus
                + FS + esc(m.refHint)
                + FS + esc(m.refText)
                + FS + m.refUid
                + FS + esc(m.peerBubble)
                + FS + esc(m.mentions);
    }

    /** 重写一条消息所在的行（原文补到了）。 */
    private static void rewriteOne(String convId, ImClient.Msg m) {
        try {
            File f = msgFile(convId);
            if (!f.exists()) return;
            List<String> lines = readLines(f);
            String prefix = m.serverMsgId + FS;
            boolean hit = false;
            for (int i = 0; i < lines.size(); i++) {
                String ln = lines.get(i);
                if (ln.startsWith(prefix)) {
                    lines.set(i, msgLine(m));
                    RAW_INDEX.put(key(convId, m.serverMsgId),
                            m.rawKeep == null ? "" : m.rawKeep);
                    hit = true;
                    break;
                }
            }
            if (!hit) return;
            StringBuilder sb = new StringBuilder();
            for (String ln : lines) sb.append(ln).append("\n");
            FileOutputStream o = new FileOutputStream(f);
            o.write(sb.toString().getBytes("UTF-8"));
            o.close();
        } catch (Throwable ignored) { }
    }

    /** 读回一个会话的全部存档消息，按时间正序。 */
    public static List<ImClient.Msg> loadMsgs(String convId) {
        List<ImClient.Msg> out = new ArrayList<ImClient.Msg>();
        if (convId == null || convId.isEmpty()) return out;
        File f = msgFile(convId);
        if (!f.exists()) return out;
        try {
            List<String> lines = readLines(f);
            for (String line : lines) {
                if (line.isEmpty()) continue;
                String[] p = line.split(FS, -1);
                if (p.length < 19) continue;
                ImClient.Msg m = new ImClient.Msg();
                m.serverMsgId = num(p[0]);
                m.sender = num(p[1]);
                m.messageType = (int) num(p[2]);
                m.content = unesc(p[3]);
                m.createTime = num(p[4]);
                m.status = (int) num(p[5]);
                m.conversationId = unesc(p[6]);
                m.conversationType = (int) num(p[7]);
                m.shortId = num(p[8]);
                m.rawKeep = unesc(p[9]);
                m.refMsgId = num(p[10]);
                m.refMsgType = (int) num(p[11]);
                m.refStatus = (int) num(p[12]);
                m.refHint = unesc(p[13]);
                m.refText = unesc(p[14]);
                m.refUid = num(p[15]);
                m.peerBubble = unesc(p[16]);
                m.mentions = unesc(p[17]);
                if (m.serverMsgId != 0) out.add(m);
            }
        } catch (Throwable ignored) { }
        java.util.Collections.sort(out, new java.util.Comparator<ImClient.Msg>() {
            public int compare(ImClient.Msg a, ImClient.Msg b) {
                if (a.createTime != b.createTime) return a.createTime < b.createTime ? -1 : 1;
                return a.serverMsgId < b.serverMsgId ? -1 : (a.serverMsgId == b.serverMsgId ? 0 : 1);
            }
        });
        return out;
    }

    /** 存档里这个会话有多少条（给界面显示「本地存档 N 条」）。 */
    public static int countMsgs(String convId) {
        if (convId == null || convId.isEmpty()) return 0;
        File f = msgFile(convId);
        if (!f.exists()) return 0;
        int n = 0;
        BufferedReader r = null;
        try {
            r = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"));
            while (r.readLine() != null) n++;
        } catch (Throwable ignored) {
        } finally {
            if (r != null) try { r.close(); } catch (Throwable ignored) { }
        }
        return n;
    }

    /** 有没有这个会话的本地存档（判定「解散了但能看」的依据）。 */
    public static boolean hasMsgs(String convId) {
        if (convId == null || convId.isEmpty()) return false;
        File f = msgFile(convId);
        return f.exists() && f.length() > 0;
    }

    // ------------------------------------------------------------ 幽灵会话

    /**
     * 把「存档里有、服务端这次没返回」的会话补进列表。
     *
     * 这是用户这次第 1 条要的核心行为：
     *   群解散（或被踢）之后，{@code cmd 2006} 不再返回这个会话，
     *   但本地存档里有聊天记录 —— 那就把它挂回列表，标记成「已解散」，
     *   点进去看到的是存档内容，而不是「会话不存在」。
     *
     * ⚠ 手动退群的不在此列。用户明确说过「手动退群的就算了」：
     *   退群成功时会在本地写一个 {@link #markLeft} 标记，
     *   这里看到标记就跳过，不给它挂回列表。
     *
     * @param live 服务端刚返回的会话
     * @return 合并后的列表（live 在前，幽灵按最后消息时间排在后面）
     */
    public static List<ImClient.Conv> mergeGhosts(List<ImClient.Conv> live) {
        List<ImClient.Conv> out = new ArrayList<ImClient.Conv>();
        java.util.Set<String> ids = new java.util.HashSet<String>();
        if (live != null) {
            for (ImClient.Conv c : live) {
                if (c == null) continue;
                out.add(c);
                ids.add(c.conversationId);
            }
        }
        for (ImClient.Conv g : loadConvs()) {
            if (ids.contains(g.conversationId)) continue;
            // 手动退过群的不挂回来
            if (left(g.conversationId)) continue;
            // 没有存档消息的空壳也不挂（免得列表里一堆点进去啥也没有的项）
            if (!hasMsgs(g.conversationId)) continue;
            g.archived = true;
            if (g.name == null || g.name.trim().isEmpty()) {
                if (g.type == 2) {
                    g.name = g.groupName != null && !g.groupName.isEmpty()
                            ? g.groupName : "（已解散的群）";
                } else {
                    // 单聊不该套「已解散的群」。这次会话列表没返回，不等于不是好友，
                    // 只是本地有存档。昵称走昵称表兜底，displayName 还能再兜 uid。
                    String savedName = g.toUserId > 0
                            ? AppState.nameOf(String.valueOf(g.toUserId)) : "";
                    g.name = savedName == null ? "" : savedName;
                }
            }
            out.add(g);
            ids.add(g.conversationId);
        }
        java.util.Collections.sort(out, new java.util.Comparator<ImClient.Conv>() {
            public int compare(ImClient.Conv a, ImClient.Conv b) {
                if (a.stickTop != b.stickTop) return a.stickTop ? -1 : 1;
                long x = a.sortTime != 0 ? a.sortTime : a.lastTime;
                long y = b.sortTime != 0 ? b.sortTime : b.lastTime;
                return x < y ? 1 : (x == y ? 0 : -1);
            }
        });
        return out;
    }

    // ------------------------------------------------------------ 手动退群标记

    private static File leftFile() {
        return new File(dir(), "left.txt");
    }

    private static java.util.Set<String> LEFT;

    private static java.util.Set<String> leftSet() {
        if (LEFT != null) return LEFT;
        java.util.Set<String> s = new java.util.HashSet<String>();
        File f = leftFile();
        if (f.exists()) {
            try {
                List<String> lines = readLines(f);
                for (String ln : lines) if (!ln.trim().isEmpty()) s.add(ln.trim());
            } catch (Throwable ignored) { }
        }
        LEFT = s;
        return s;
    }

    /**
     * 记一笔「我主动退了这个群」。
     *
     * 退群成功后调用。之后 {@link #mergeGhosts} 不会再把它挂回来 ——
     * 这是用户明确要求的例外：手动退群的不算「解散」，不给留入口。
     * 同时把它从会话存档里删掉，免得占地方。
     */
    public static void markLeft(String convId) {
        if (convId == null || convId.isEmpty()) return;
        java.util.Set<String> s = leftSet();
        synchronized (s) { s.add(convId); }
        try {
            StringBuilder sb = new StringBuilder();
            for (String x : s) sb.append(x).append("\n");
            FileOutputStream o = new FileOutputStream(leftFile());
            o.write(sb.toString().getBytes("UTF-8"));
            o.close();
        } catch (Throwable ignored) { }
        /*
         * 存档文件留下没删 —— 万一用户退群后又后悔，记录还在；
         * 只是不在列表里给入口（左侧标记优先于 mergeGhosts）。
         */
    }

    /** 我主动退过这个群吗。 */
    public static boolean left(String convId) {
        if (convId == null || convId.isEmpty()) return false;
        java.util.Set<String> s = leftSet();
        synchronized (s) { return s.contains(convId); }
    }

    // ------------------------------------------------------------ 防撤回原文

    /**
     * 防撤回原文表的落盘（key = convId:msgId，value = 原文 content）。
     *
     * 单独一个文件而不是塞进消息行里：一张表要能整读整写，
     * 而且「原文」和「消息」的生命周期不完全一样 —— 消息可能被存档裁剪掉，
     * 但原文留着的意义更大（就这么一条，裁了防撤回就废了）。
     *
     * 格式还是一行一条：`key \u0001 原文`，原文里的换行转义掉。
     */
    private static File origFile() {
        return new File(dir(), "orig.txt");
    }

    /** 只写一条（增量追加，收到新消息时走这条，不动整个文件）。 */
    public static void saveOrigOne(String key, String content) {
        if (key == null || key.isEmpty() || content == null || content.isEmpty()) return;
        /*
         * 同一 key 写第二次会产生重复行；读的时候后写的覆盖先写的，
         * 所以这里只在内存表里判重，磁盘上允许有重复（读时以散列表为准）。
         * 定期由 saveOrig() 整写一次把重复清掉。
         */
        try {
            FileOutputStream o = new FileOutputStream(origFile(), true);
            o.write((esc(key) + FS + esc(content) + "\n").getBytes("UTF-8"));
            o.close();
        } catch (Throwable ignored) { }
    }

    /** 整表落盘（内存表满的时候、或 App 退出前调）。 */
    public static void saveOrig(Map<String, String> table) {
        if (table == null) return;
        try {
            StringBuilder sb = new StringBuilder();
            synchronized (table) {
                for (Map.Entry<String, String> e : table.entrySet()) {
                    if (e.getKey() == null || e.getValue() == null) continue;
                    sb.append(esc(e.getKey())).append(FS)
                      .append(esc(e.getValue())).append("\n");
                }
            }
            FileOutputStream o = new FileOutputStream(origFile());
            o.write(sb.toString().getBytes("UTF-8"));
            o.close();
        } catch (Throwable ignored) { }
    }

    /** 读回整张原文表。 */
    public static Map<String, String> loadOrig() {
        Map<String, String> out = new HashMap<String, String>();
        File f = origFile();
        if (!f.exists()) return out;
        try {
            for (String line : readLines(f)) {
                if (line.isEmpty()) continue;
                int i = line.indexOf(FS);
                if (i <= 0) continue;
                String k = unesc(line.substring(0, i));
                String v = unesc(line.substring(i + 1));
                if (!k.isEmpty() && !v.isEmpty()) out.put(k, v);
            }
        } catch (Throwable ignored) { }
        return out;
    }

    // ------------------------------------------------------------ 工具

    private static List<String> readLines(File f) {
        List<String> out = new ArrayList<String>();
        BufferedReader r = null;
        try {
            r = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"));
            String line;
            while ((line = r.readLine()) != null) out.add(line);
        } catch (Throwable ignored) {
        } finally {
            if (r != null) try { r.close(); } catch (Throwable ignored) { }
        }
        return out;
    }

    private static LinkedHashSet<Long> seenOf(String convId) {
        synchronized (SEEN) {
            LinkedHashSet<Long> s = SEEN.get(convId);
            if (s != null) return s;
            s = new LinkedHashSet<Long>();
            File f = msgFile(convId);
            if (f.exists()) {
                for (String ln : readLines(f)) {
                    int i = ln.indexOf(FS);
                    if (i > 0) {
                        try { s.add(Long.parseLong(ln.substring(0, i))); } catch (Throwable ignored) { }
                    }
                }
            }
            SEEN.put(convId, s);
            return s;
        }
    }

    /** 超过上限就砍掉最旧的一半（一次性整理，不做逐条删除）。 */
    private static void trimIfNeeded(String convId, LinkedHashSet<Long> seen) {
        if (seen.size() <= MAX_PER_CONV) return;
        try {
            List<String> lines = readLines(msgFile(convId));
            int drop = lines.size() - MAX_PER_CONV;
            if (drop <= 0) return;
            StringBuilder sb = new StringBuilder();
            for (int i = drop; i < lines.size(); i++) sb.append(lines.get(i)).append("\n");
            FileOutputStream o = new FileOutputStream(msgFile(convId));
            o.write(sb.toString().getBytes("UTF-8"));
            o.close();
            SEEN.remove(convId);
        } catch (Throwable ignored) { }
    }

    private static long num(String s) {
        try { return Long.parseLong(s.trim()); } catch (Throwable e) { return 0; }
    }

    /** 存档根目录（设置页显示占用用）。 */
    public static File root() {
        return dir();
    }

    /** 存档一共占多少字节。 */
    public static long bytes() {
        long n = 0;
        File[] fs = dir().listFiles();
        if (fs == null) return 0;
        for (File f : fs) n += f.length();
        return n;
    }

    /** 清空全部存档（设置页按钮）。 */
    public static void clearAll() {
        /*
         * 必须递归删。
         *
         * 原来只删 dir() 下面那一层，写的时候觉得「文件都平铺在这儿」——
         * 但只要有任何一层子目录（临时解密、按会话分桶、以后加的），
         * 那部分就永远删不掉，用户看到的就是「点了清空，占用一点没少」。
         * 递归删对平铺的目录没有代价，对分层的目录是唯一正确的做法。
         */
        wipe(dir());
        synchronized (SEEN) { SEEN.clear(); }
        synchronized (LEFT == null ? new Object() : LEFT) { if (LEFT != null) LEFT.clear(); }
        RAW_INDEX.clear();
    }
}
