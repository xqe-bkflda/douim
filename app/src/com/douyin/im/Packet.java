package com.douyin.im;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * /发包 {json} 指令：把我自己发的那段 JSON 原样当消息内容发出去。
 *
 * 用法（都是我自己在抖音里发，别人发的不理）：
 *   /发包 {"aweType":2502,"uid":"123","name":"x",...}
 *   /发包 t26 {"link_url":"https://...","title":"a","desc":"b"}
 *   /发包 msg=8 {"itemId":"...","cover_url":{...}}
 *
 * 类型判定顺序：
 *   1) /发包 后面紧跟的强制类型（t26 / msg=26 / msg_type=26）
 *   2) JSON 里自带的 "msg_type" / "msgType"
 *   3) JSON 里的 "aweType" 查表
 *   4) JSON 的字段特征（link_url / itemId / music_id / poi_id ...）
 *   5) 都没认出来 → 当文本（msg_type=7）发，正文就是这串 JSON
 */
public final class Packet {

    public static final String CMD = "/发包";

    public static final class Parsed {
        public int messageType = 7;
        public String content = "";
        public boolean ok = false;
        public String note = "";
        public boolean asText = false;
    }

    /** 这条消息是不是 /发包 指令 */
    public static boolean matches(String text) {
        if (text == null) return false;
        String t = text.trim();
        return t.startsWith(CMD) || t.startsWith("／发包");
    }

    public static Parsed parse(String raw) {
        Parsed p = new Parsed();
        if (raw == null) {
            p.note = "空内容";
            return p;
        }
        String t = raw.trim().replace('／', '/');
        int at = t.indexOf(CMD);
        if (at < 0) {
            p.note = "没找到 " + CMD;
            return p;
        }
        String rest = t.substring(at + CMD.length()).trim();

        // 1) 强制类型
        int forced = -1;
        Matcher m = Pattern.compile("^(?:t|msg|msg_type|msgType|type)\\s*=?\\s*(\\d{1,6})\\b")
                .matcher(rest);
        if (m.find()) {
            try {
                forced = Integer.parseInt(m.group(1));
            } catch (Exception ignored) {
            }
            rest = rest.substring(m.end()).trim();
        }

        // 2) 抠 JSON
        int start = rest.indexOf('{');
        if (start < 0) {
            p.note = "后面没有 JSON。写法：" + CMD + " {\"aweType\":2502,...}";
            return p;
        }
        int end = matchBrace(rest, start);
        if (end < 0) {
            p.note = "JSON 大括号不配对（可能是复制被截断了）";
            return p;
        }
        String json = rest.substring(start, end + 1);

        // 3) 定类型
        int fromJson = jsonInt(json, "msg_type");
        if (fromJson <= 0) fromJson = jsonInt(json, "msgType");
        int type;
        String why;
        if (forced > 0) {
            type = forced;
            why = "指令指定";
        } else if (fromJson > 0) {
            type = fromJson;
            why = "JSON 里写的 msg_type";
        } else {
            type = pickMsgType(json);
            why = type > 0 ? "按字段猜的" : "没认出来，当文本发";
        }
        if (type <= 0) type = Cards.MSG_TEXT;

        p.messageType = type;
        p.content = json;
        p.ok = true;
        p.asText = (type == Cards.MSG_TEXT);
        p.note = why + " msg_type=" + type + "，长度 " + json.length();
        return p;
    }

    /** 按 aweType / 字段特征猜 msg_type；认不出来返回 0 */
    public static int pickMsgType(String j) {
        // aweType 查表（先查显式表，再查 PRESETS 里登记的）
        int awe = jsonInt(j, "aweType");
        if (awe <= 0) awe = jsonInt(j, "awe_type");
        if (awe > 0) {
            int t = aweToMsg(awe);
            if (t > 0) return t;
        }

        /*
         * 动态卡（Lynx / im_dynamic_patch）必须最先认。
         * 它的 raw_data 里塞着一整张卡片的所有字段，room_id、poi_id、item_id
         * 全都有 —— 顺着往下走会被当成直播间(21)或作品(8)，发出去 checkCode=2。
         */
        if (j.contains("\"im_dynamic_patch\"")) return Cards.MSG_CUSTOM; // 110
        if (awe >= 110000 && awe < 111000) return Cards.MSG_CUSTOM;       // 110144 / 110204 这类
        if (awe == 110204) return Cards.MSG_CUSTOM;

        // 字段特征
        if (j.contains("\"link_url\"")) return Cards.MSG_LINK;              // 26
        if (j.contains("\"aweme_invite_card\"")) return Cards.MSG_GROUP_INVITE; // 58
        if (j.contains("\"comment_id\"") || j.contains("\"comment_secuid\"")) return Cards.MSG_COMMENT_SHARE; // 105
        if (j.contains("\"music_id\"")) return Cards.MSG_MUSIC;            // 22
        if (j.contains("\"poi_id\"") && !j.contains("\"poi_rank\"")) return Cards.MSG_POI; // 20
        if (j.contains("\"rank_code\"")) return Cards.MSG_POI_RANK;        // 63
        if (j.contains("\"challenge_id\"")) return Cards.MSG_CHALLENGE;    // 19
        if (j.contains("\"room_id\"") || j.contains("\"room_owner_id\"")) return Cards.MSG_LIVE; // 21
        if (j.contains("\"coupon_id\"")) return Cards.MSG_COUPON;          // 28
        if (j.contains("\"product_id\"")) return Cards.MSG_GOOD;           // 61
        if (j.contains("\"app_id\"") && j.contains("\"app_name\"")) return Cards.MSG_MINIAPP; // 24
        if (j.contains("\"series_id\"")) return Cards.MSG_PLAYLET;         // 86
        if (j.contains("\"mix_id\"")) return Cards.MSG_COMPILATION;        // 71
        if (j.contains("\"collects_id\"")) return Cards.MSG_COLLECTS;      // 102
        if (j.contains("\"origin_conv_id\"")) return Cards.MSG_MERGE;      // 136
        if (j.contains("\"episode_id\"") || j.contains("\"album_id\"")) return Cards.MSG_LONG_VIDEO; // 117
        if (j.contains("\"emoji_resource_id\"")) return Cards.MSG_EMOJI_RES; // 112
        if (j.contains("\"sticker_id\"")) return Cards.MSG_STICKER_RES;    // 72
        if (j.contains("\"data_size\"") && j.contains("\"md5\"")) return Cards.MSG_FILE; // 150
        if (j.contains("\"image_count\"") || j.contains("\"cover_url_v2\"")) return Cards.MSG_PHOTOS; // 77
        if (j.contains("\"story_id\"") || j.contains("\"from_gallery\"")) return Cards.MSG_STORY; // 27
        if (j.contains("\"itemId\"") || j.contains("\"item_id\"")
                || j.contains("\"content_name\"") || j.contains("\"secUID\"")) return Cards.MSG_VIDEO; // 8
        if (j.contains("\"resource_url\"")) return Cards.MSG_PICTURE;      // 12
        if (j.contains("\"actions\"") && j.contains("\"content\"")) return Cards.MSG_EPLATFORM; // 70
        return 0;
    }

    /** aweType → msg_type（覆盖常见的；没登记返回 0） */
    public static int aweToMsg(int awe) {
        switch (awe) {
            case 700: return Cards.MSG_TEXT;          // 7  文本
            case 200: return Cards.MSG_COMMENT;       // 16 评论
            case 26:
            case 2604:
            case 2605:
            case 2606:
            case 2611: return Cards.MSG_LINK;         // 26 网页卡
            case 800: return Cards.MSG_VIDEO;         // 8  作品
            case 2502: return Cards.MSG_USER;         // 25 用户名片
            case 2401:
            case 2402: return Cards.MSG_MINIAPP;      // 24 小程序
            case 2700: return Cards.MSG_STORY;        // 27 故事图片
            case 5101: return Cards.MSG_STICKER;      // 5  表情
            case 5201: return Cards.MSG_LOCATION;     // 502 位置（非标准，仅兜底）
            case 6400: return Cards.MSG_GOOD_WINDOW3;// 64 橱窗 V3
            case 6001: return Cards.MSG_THIRD_WEB;    // 60 第三方网页
            case 8800: return Cards.MSG_ONECARD88;    // 88 OneCard
            case 998401: return Cards.MSG_ONECARD;    // 9984
            case 10501: return Cards.MSG_COMMENT_SHARE; // 105 评论分享
            case 10800: return Cards.MSG_CLOSE_FRIEND;  // 108 密友
            case 11200: return Cards.MSG_EMOJI_RES;     // 112 表情资源
            case 11700: return Cards.MSG_LONG_VIDEO;    // 117 长视频
            case 15001: return Cards.MSG_FILE;          // 150 文件
            case 2131847415: return Cards.MSG_LIVE;     // 21 直播间
            case 110204: return Cards.MSG_CUSTOM;     // 110 动态卡 / Lynx 卡（im_dynamic_patch）
            default: break;
        }
        // 兜底：PRESETS 里登记的 aweType
        for (int i = 0; i < Cards.PRESETS.length; i++) {
            if (Cards.PRESETS[i].aweType == awe && Cards.PRESETS[i].messageType > 0) {
                return Cards.PRESETS[i].messageType;
            }
        }
        return 0;
    }

    // ---------------------------------------------------------------- 工具

    /** 从 start 位置的大括号找配对结束位置；字符串里的括号不算 */
    static int matchBrace(String s, int start) {
        int depth = 0;
        boolean inStr = false;
        boolean esc = false;
        for (int i = start; i < s.length(); i++) {
            char c = s.charAt(i);
            if (inStr) {
                if (esc) {
                    esc = false;
                } else if (c == '\\') {
                    esc = true;
                } else if (c == '"') {
                    inStr = false;
                }
                continue;
            }
            if (c == '"') {
                inStr = true;
            } else if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0) return i;
            }
        }
        return -1;
    }

    /** 抓 "key": 后面的整数（只看对象顶层以外也无所谓，够用） */
    static int jsonInt(String j, String key) {
        String k = "\"" + key + "\"";
        int i = j.indexOf(k);
        if (i < 0) return -1;
        int p = i + k.length();
        while (p < j.length() && (j.charAt(p) == ' ' || j.charAt(p) == ':')) p++;
        int s = p;
        if (p < j.length() && (j.charAt(p) == '-' || j.charAt(p) == '+')) p++;
        while (p < j.length() && Character.isDigit(j.charAt(p))) p++;
        if (p == s) return -1;
        try {
            return Integer.parseInt(j.substring(s, p));
        } catch (Exception e) {
            return -1;
        }
    }

    /** 发之前给用户看的说明 */
    public static String help() {
        return CMD + " 用法：\n"
                + "  " + CMD + " {\"aweType\":2502,\"uid\":\"...\",\"name\":\"...\"}   ← 自动认类型\n"
                + "  " + CMD + " t26 {\"link_url\":\"https://...\"}                ← 强制 msg_type=26\n"
                + "  " + CMD + " msg=8 {\"itemId\":\"...\"}                       ← 同上，另一种写法\n"
                + "  认不出类型就当文本发（msg_type=7），正文是这串 JSON";
    }

    private Packet() {
    }
}
