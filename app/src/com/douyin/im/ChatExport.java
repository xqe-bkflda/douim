package com.douyin.im;

import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * 聊天记录导出：ChatLab v0.0.2（JSONL）格式。
 *
 * 参考 TeamBreakerr/douyin-chat-export 的导出结构：
 *   header 行 + member 行 + message 行。
 * 一条会话一个 .jsonl；导出全部会话时打成 zip。
 */
public final class ChatExport {

    private ChatExport() { }

    // ------------------------------------------------------------ 工具

    private static String jsonStr(String s) {
        if (s == null) s = "";
        StringBuilder sb = new StringBuilder(s.length() + 16);
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                case '\b': sb.append("\\b"); break;
                case '\f': sb.append("\\f"); break;
                default:
                    if (c < 0x20) sb.append(String.format("\\u%04x", (int) c));
                    else sb.append(c);
            }
        }
        sb.append('"');
        return sb.toString();
    }

    /** 从 JSON 串里抠第一个匹配 key 的字符串值（只做兜底用）。 */
    private static String fieldString(String json, String key) {
        if (json == null) return "";
        String needle = "\"" + key + "\"";
        int k = json.indexOf(needle);
        if (k < 0) return "";
        int c = json.indexOf(':', k + needle.length());
        if (c < 0) return "";
        int q = json.indexOf('"', c + 1);
        if (q < 0) return "";
        StringBuilder val = new StringBuilder();
        boolean esc = false;
        for (int p = q + 1; p < json.length(); p++) {
            char ch = json.charAt(p);
            if (esc) {
                esc = false;
                if (ch == 'n') val.append('\n');
                else if (ch == 't') val.append('\t');
                else if (ch == 'r') val.append('\r');
                else if (ch == 'u' && p + 4 < json.length()) {
                    try {
                        val.append((char) Integer.parseInt(json.substring(p + 1, p + 5), 16));
                        p += 4;
                    } catch (Exception e) { val.append(ch); }
                } else val.append(ch);
                continue;
            }
            if (ch == '\\') { esc = true; continue; }
            if (ch == '"') break;
            val.append(ch);
        }
        return val.toString();
    }

    private static String toSec(long t) {
        if (t <= 0) return "0";
        if (t > 100000000000L) t = t / 1000L;
        return String.valueOf(t);
    }

    private static int intOf(String v, int def) {
        if (v == null || v.isEmpty()) return def;
        try { return Integer.parseInt(v.trim()); } catch (Throwable e) { return def; }
    }

    /** 系统消息模板渲染：{"tips":"{{1}}赞了你分享的 {{2}}","template":[...]} */
    private static String renderTips(String raw) {
        String tips = fieldString(raw, "tips");
        if (tips.isEmpty()) tips = fieldString(raw, "hint");
        if (tips.isEmpty()) tips = fieldString(raw, "title");
        if (tips.isEmpty()) return "";
        String out = tips;
        int from = 0;
        while (true) {
            int k = out.indexOf("{{", from);
            if (k < 0) break;
            int e = out.indexOf("}}", k);
            if (e < 0) break;
            String key = out.substring(k + 2, e).trim();
            String name = "";
            // template 里每项形如 {"key":1,"name":"对方"}
            String kp = "\"key\":";
            int p = raw.indexOf(kp);
            while (p >= 0) {
                int q = p + kp.length();
                while (q < raw.length() && Character.isWhitespace(raw.charAt(q))) q++;
                int v = q;
                while (v < raw.length() && Character.isDigit(raw.charAt(v))) v++;
                if (v > q && key.equals(raw.substring(q, v))) {
                    int np = raw.indexOf("\"name\"", v);
                    if (np >= 0) {
                        int colon = raw.indexOf(':', np);
                        int q1 = raw.indexOf('"', colon + 1);
                        if (q1 >= 0) {
                            StringBuilder nm = new StringBuilder();
                            boolean esc = false;
                            for (int x = q1 + 1; x < raw.length(); x++) {
                                char ch = raw.charAt(x);
                                if (esc) {
                                    esc = false;
                                    if (ch == 'n') nm.append('\n');
                                    else if (ch == 't') nm.append('\t');
                                    else nm.append(ch);
                                    continue;
                                }
                                if (ch == '\\') { esc = true; continue; }
                                if (ch == '"') break;
                                nm.append(ch);
                            }
                            name = nm.toString();
                        }
                    }
                    break;
                }
                p = raw.indexOf(kp, p + kp.length());
            }
            out = out.substring(0, k) + name + out.substring(e + 2);
            from = k + name.length();
        }
        out = out.replaceAll("\\{\\{\\d+\\}\\}", "").trim();
        return out;
    }

    private static final class Out {
        int type;
        String text;
    }

    /**
     * 一条消息 → ChatLab 的 type + content。
     * 尽量照参考仓库 douyin-chat-export 的判定顺序：
     * 语音 / 视频 / 表情 / 图片 / 分享 / 系统消息 / 其它卡片。
     */
    private static Out classify(String raw, int messageType, String plain) {
        Out o = new Out();
        o.type = 0;
        String awe = MsgCard.str(raw, "aweType");
        int aweInt = intOf(awe, -1);
        String duration = MsgCard.str(raw, "duration");
        boolean hasResource = raw.contains("\"resource_url\"");
        boolean hasVideoPayload = raw.contains("\"video\":{") && raw.contains("\"vid\"");
        boolean isImagePayload = aweInt == 2702 || aweInt == 2703 || aweInt == 2704
                || messageType == 2 || messageType == 3 || messageType == 12
                || messageType == 14 || messageType == 27 || messageType == 77;

        // ---- 语音：109 / 501 / 17 / aweType 10900，或带 duration + resource_url 的音频
        boolean voiceType = messageType == 109 || messageType == 501 || messageType == 17
                || aweInt == 10900;
        boolean voiceShape = hasResource && !duration.isEmpty() && !hasVideoPayload && !isImagePayload
                && (raw.contains("\"voice_wave\"") || raw.contains("\"audio_content_type\"")
                        || raw.contains("\"ai_audio_text\"") || messageType == 0);
        if (voiceType || voiceShape) {
            int dur = intOf(duration, 0);
            if (dur > 1000) dur = (dur + 500) / 1000;
            String label = dur > 0 ? ("[语音 " + dur + "秒]") : "[语音]";
            String tr = MsgCard.str(raw, "ai_audio_text").trim();
            if (tr.isEmpty()) tr = MsgCard.str(raw, "audio_text").trim();
            o.type = 0;
            o.text = tr.isEmpty() ? label : (label + " " + tr);
            return o;
        }

        // ---- 视频：作品卡 / video payload / msg 8
        boolean isVideo = messageType == 8 || hasVideoPayload
                || raw.contains("\"awemeType\"") || raw.contains("\"itemId\"")
                || raw.contains("\"item_id\"") || raw.contains("\"content_title\"")
                || raw.contains("\"content_name\"");
        if (isVideo) {
            String itemId = MsgCard.str(raw, "itemId");
            if (itemId.isEmpty()) itemId = MsgCard.str(raw, "item_id");
            String title = MsgCard.str(raw, "content_title");
            if (title.isEmpty()) title = MsgCard.str(raw, "title");
            if (title.isEmpty()) title = MsgCard.str(raw, "desc");
            String author = MsgCard.str(raw, "content_name");
            if (author.isEmpty()) author = MsgCard.str(raw, "author");
            if (author.isEmpty()) author = MsgCard.str(raw, "nickname");
            int awemeType = intOf(MsgCard.str(raw, "awemeType"), 0);
            int imgCount = intOf(MsgCard.str(raw, "image_count"), 0);
            boolean photo = awemeType == 68 || imgCount > 0;
            StringBuilder t = new StringBuilder(photo ? "[图文]" : "[视频]");
            if (!duration.isEmpty()) {
                int dur = intOf(duration, 0);
                if (dur > 1000) dur = (dur + 500) / 1000;
                if (dur > 0) t.append(" ").append(dur).append("秒");
            }
            if (!title.isEmpty()) t.append(" ").append(title);
            if (!author.isEmpty()) t.append(" | @").append(author);
            if (!itemId.isEmpty()) t.append(" | https://www.douyin.com/video/").append(itemId);
            o.type = 24;
            o.text = t.toString();
            return o;
        }

        // ---- 表情包（msg 5/72/112，aweType 5101/11200）
        if (messageType == 5 || messageType == 72 || messageType == 112
                || aweInt == 5101 || aweInt == 11200 || aweInt == 500 || aweInt == 501
                || aweInt == 507 || aweInt == 508 || aweInt == 510 || aweInt == 514 || aweInt == 516) {
            String nm = MsgCard.str(raw, "display_name");
            if (nm.isEmpty()) nm = MsgCard.str(raw, "name");
            o.type = 5;
            o.text = nm.isEmpty() ? "[表情]" : ("[" + nm + "]");
            return o;
        }

        // ---- 图片
        if (isImagePayload) {
            int cnt = intOf(MsgCard.str(raw, "image_count"), 0);
            if (cnt > 1) { o.type = 0; o.text = "[图集 " + cnt + " 张]"; }
            else { o.type = 1; o.text = "[图片]"; }
            return o;
        }

        // ---- 用户名片：name + secUID/uid
        String secUid = MsgCard.str(raw, "secUID");
        if (secUid.isEmpty()) secUid = MsgCard.str(raw, "sec_uid");
        if (secUid.isEmpty()) secUid = MsgCard.str(raw, "uid");
        String cardName = MsgCard.str(raw, "name");
        if (!cardName.isEmpty() && !secUid.isEmpty()) {
            String desc = MsgCard.str(raw, "desc");
            String link = "https://www.douyin.com/user/" + secUid;
            o.type = 27;
            o.text = "[用户名片] " + cardName + (desc.isEmpty() ? "" : " | " + desc) + " | " + link;
            return o;
        }

        // ---- 转发聊天记录
        if (messageType == Cards.MSG_MERGE) {
            o.type = 26;
            o.text = plain.isEmpty() ? "[转发的聊天记录]" : ("[转发聊天记录] " + plain);
            return o;
        }

        // ---- 系统消息
        if (messageType == Cards.MSG_SYSTEM || aweInt == 9000 || aweInt == 193
                || raw.contains("\"tips\"")) {
            if (aweInt == 9000) {
                String title = MsgCard.str(raw, "title");
                o.type = 0;
                o.text = title.isEmpty() ? "[一起看视频]" : ("[一起看视频] " + title);
                return o;
            }
            String rendered = renderTips(raw);
            if (!rendered.isEmpty()) { o.type = 0; o.text = "[系统] " + rendered; return o; }
            if (!plain.isEmpty()) { o.type = 0; o.text = plain; return o; }
            o.type = 0;
            o.text = raw.trim().isEmpty() ? "[系统消息]" : raw.trim();
            return o;
        }

        // ---- 直播间 / 音乐 / 商品 / 链接 / 文件 / 红包 / 位置
        if (aweInt == 21 || raw.contains("\"room_id\"")) {
            String title = MsgCard.str(raw, "title");
            if (title.isEmpty()) title = MsgCard.str(raw, "nickname");
            o.type = 0;
            o.text = "[直播间]" + (title.isEmpty() ? "" : " " + title);
            return o;
        }
        if (aweInt == 22 || raw.contains("\"music_title\"")) {
            String title = MsgCard.str(raw, "music_title");
            if (title.isEmpty()) title = MsgCard.str(raw, "title");
            o.type = 0;
            o.text = "[音乐]" + (title.isEmpty() ? "" : " " + title);
            return o;
        }
        if (aweInt == 92 || aweInt == 41 || aweInt == 11029 || raw.contains("\"product_id\"")) {
            String title = MsgCard.str(raw, "title");
            if (title.isEmpty()) title = MsgCard.str(raw, "name");
            o.type = 24;
            o.text = "[分享商品]" + (title.isEmpty() ? "" : " " + title);
            return o;
        }
        if (messageType == Cards.MSG_FILE) {
            String fn = MsgCard.str(raw, "file_name");
            if (fn.isEmpty()) fn = MsgCard.str(raw, "name");
            o.type = 0;
            o.text = "[文件]" + (fn.isEmpty() ? "" : " " + fn);
            return o;
        }
        if (messageType == Cards.MSG_REDPACKET || (messageType != 7 && raw.contains("\"red_packet\""))) {
            o.type = 0;
            o.text = "[红包]";
            return o;
        }
        if (messageType == Cards.MSG_LOCATION || raw.contains("\"poi_name\"")
                || (raw.contains("\"latitude\"") && raw.contains("\"longitude\""))) {
            String po = MsgCard.str(raw, "poi_name");
            if (po.isEmpty()) po = MsgCard.str(raw, "name");
            o.type = 0;
            o.text = "[位置]" + (po.isEmpty() ? "" : " " + po);
            return o;
        }
        if (raw.contains("\"link_url\"") || raw.contains("\"web_url\"") || raw.contains("\"schema\"")) {
            String title = MsgCard.str(raw, "title");
            if (title.isEmpty()) title = MsgCard.str(raw, "desc");
            String url = MsgCard.str(raw, "link_url");
            if (url.isEmpty()) url = MsgCard.str(raw, "web_url");
            o.type = 24;
            o.text = "[链接]" + (title.isEmpty() ? "" : " " + title)
                    + (url.isEmpty() ? "" : " | " + url);
            return o;
        }

        // ---- 纯文本
        if (!plain.isEmpty()) {
            o.type = 0;
            o.text = plain;
            return o;
        }
        String tx = MsgCard.str(raw, "text");
        if (tx.isEmpty()) tx = MsgCard.str(raw, "description");
        if (tx.isEmpty()) tx = MsgCard.str(raw, "display_name");
        if (tx.isEmpty()) tx = raw.trim();
        o.type = 0;
        o.text = tx.isEmpty() ? "[消息]" : tx;
        return o;
    }


    private static String safeName(String s) {
        if (s == null) s = "";
        s = s.replaceAll("[<>:\"/\\\\|?*\\x00-\\x1f]+", "_").trim();
        s = s.replaceAll("\\s+", "_");
        if (s.length() > 60) s = s.substring(0, 60);
        if (s.isEmpty()) s = "conversation";
        return s;
    }

    // ------------------------------------------------------------ 生成 JSONL

    public static String buildJsonl(ImClient.Conv cv, List<ImClient.Msg> msgs) {
        if (cv == null) return "";
        if (msgs == null) msgs = new ArrayList<ImClient.Msg>();
        String convName = safeName(PageChats.displayName(cv)).replace('_', ' ').trim();
        if (convName.isEmpty()) convName = "conversation";
        boolean group = cv.type == 2;
        String displayName = group ? convName : ("与" + convName + "的对话");
        long me = Self.uid();
        String meUid = me > 0 ? String.valueOf(me) : "";
        String meName = AppState.myNick == null || AppState.myNick.isEmpty() ? "我" : AppState.myNick;

        // 收集成员：自己 + 发送者 + 单聊对方
        Map<String, String> members = new LinkedHashMap<String, String>();
        if (!meUid.isEmpty()) members.put(meUid, meName);
        if (cv.toUserId > 0) {
            String uid = String.valueOf(cv.toUserId);
            members.put(uid, nameOf(uid, convName, group));
        }
        for (ImClient.Msg m : msgs) {
            if (m == null || m.sender == 0) continue;
            String uid = String.valueOf(m.sender);
            if (members.containsKey(uid)) continue;
            members.put(uid, nameOf(uid, convName, group));
        }

        StringBuilder sb = new StringBuilder(msgs.size() * 160 + 512);
        sb.append("{\"_type\":\"header\",\"chatlab\":{\"version\":\"0.0.2\",\"exportedAt\":")
                .append(System.currentTimeMillis() / 1000L)
                .append(",\"generator\":\"douim-app\"},\"meta\":{\"name\":")
                .append(jsonStr(displayName))
                .append(",\"platform\":\"douyin\",\"type\":")
                .append(jsonStr(group ? "group" : "private"))
                .append(",\"ownerId\":").append(jsonStr(meUid));
        if (group) sb.append(",\"groupId\":").append(jsonStr(cv.conversationId));
        sb.append("}}\n");

        for (Map.Entry<String, String> e : members.entrySet()) {
            sb.append("{\"_type\":\"member\",\"platformId\":").append(jsonStr(e.getKey()))
                    .append(",\"accountName\":").append(jsonStr(e.getValue())).append("}\n");
        }

        for (ImClient.Msg m : msgs) {
            if (m == null) continue;
            String uid = String.valueOf(m.sender);
            String name = members.get(uid);
            if (name == null) name = nameOf(uid, convName, group);
            String raw = m.content == null ? "" : m.content;
            String plain = Json.plainText(raw).trim();
            Out out = classify(raw, m.messageType, plain);
            int ctype = out.type;
            String text = out.text;
            sb.append("{\"_type\":\"message\",\"sender\":").append(jsonStr(uid))
                    .append(",\"accountName\":").append(jsonStr(name))
                    .append(",\"timestamp\":").append(toSec(m.createTime))
                    .append(",\"type\":").append(ctype)
                    .append(",\"content\":").append(jsonStr(text))
                    .append(",\"platformMessageId\":").append(jsonStr(String.valueOf(m.serverMsgId)));
            if (m.refMsgId > 0) {
                String rid = "srv_" + m.refMsgId;
                sb.append(",\"replyTo\":{\"replyTo\":").append(jsonStr(rid)).append("}");
                sb.append(",\"replyToMessageId\":").append(jsonStr(rid));
            }
            sb.append("}\n");
        }
        return sb.toString();
    }

    private static String nameOf(String uid, String convName, boolean group) {
        String nm = AppState.nameOf(uid);
        if (nm != null && !nm.isEmpty()) return nm;
        long want = 0;
        try { want = Long.parseLong(uid); } catch (Throwable ignored) { }
        if (want != 0 && want == Self.uid()) {
            if (AppState.myNick != null && !AppState.myNick.isEmpty()) return AppState.myNick;
            return "我";
        }
        if (!group && convName != null && !convName.isEmpty()) return convName;
        return "用户" + uid;
    }

    /** 取一个会话的消息：内存缓存 → 本地存档。 */
    public static List<ImClient.Msg> localMsgs(ImClient.Conv cv) {
        if (cv == null) return new ArrayList<ImClient.Msg>();
        List<ImClient.Msg> cached = PageChats.MSG_CACHE.get(cv.conversationId);
        if (cached != null && !cached.isEmpty()) return new ArrayList<ImClient.Msg>(cached);
        List<ImClient.Msg> saved = Archive.loadMsgs(cv.conversationId);
        return saved == null ? new ArrayList<ImClient.Msg>() : saved;
    }

    // ------------------------------------------------------------ 保存

    /** 写到手机 Download/（API 29+ 走 MediaStore，不需要存储权限）。 */
    public static String saveFile(Context ctx, String filename, byte[] data, String mime) throws Exception {
        if (Build.VERSION.SDK_INT >= 29) {
            ContentValues cv = new ContentValues();
            cv.put(MediaStore.Downloads.DISPLAY_NAME, filename);
            cv.put(MediaStore.Downloads.MIME_TYPE, mime);
            cv.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
            Uri uri = ctx.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
            if (uri == null) throw new IllegalStateException("拿不到保存位置");
            OutputStream os = ctx.getContentResolver().openOutputStream(uri);
            if (os == null) throw new IllegalStateException("写不了文件");
            try {
                os.write(data);
                os.flush();
            } finally {
                try { os.close(); } catch (Throwable ignored) { }
            }
            return "Download/" + filename;
        }
        File dir = new File(Environment.getExternalStorageDirectory(), "Download");
        if (!dir.exists()) dir.mkdirs();
        File out = new File(dir, filename);
        FileOutputStream fo = new FileOutputStream(out);
        try { fo.write(data); fo.flush(); } finally { fo.close(); }
        return "Download/" + filename;
    }

    /** 导出单个会话，返回保存路径。 */
    public static String exportOne(Context ctx, ImClient.Conv cv, List<ImClient.Msg> msgs) throws Exception {
        String jsonl = buildJsonl(cv, msgs);
        String name = safeName(PageChats.displayName(cv));
        String filename = "douim-" + name + "-" + System.currentTimeMillis() + ".jsonl";
        return saveFile(ctx, filename, jsonl.getBytes(StandardCharsets.UTF_8), "application/x-ndjson");
    }

    /** 导出多个会话为 zip，返回保存路径。 */
    public static String exportMany(Context ctx, List<ImClient.Conv> convs) throws Exception {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        ZipOutputStream zo = new ZipOutputStream(bo);
        int count = 0;
        for (ImClient.Conv cv : convs) {
            if (cv == null) continue;
            List<ImClient.Msg> msgs = localMsgs(cv);
            if (msgs.isEmpty()) continue;
            String entryName = safeName(PageChats.displayName(cv)) + "-" + cv.shortId + ".jsonl";
            zo.putNextEntry(new ZipEntry(entryName));
            zo.write(buildJsonl(cv, msgs).getBytes(StandardCharsets.UTF_8));
            zo.closeEntry();
            count++;
        }
        zo.finish();
        zo.close();
        if (count == 0) throw new IllegalStateException("没有可导出的本地聊天记录");
        String filename = "douim-chats-" + System.currentTimeMillis() + ".zip";
        return saveFile(ctx, filename, bo.toByteArray(), "application/zip");
    }
}
