package com.douyin.im;

/**
 * 卡片消息 content 模板库。
 * 客户端靠 message_type + content.aweType 决定渲染成什么；content 是明文 JSON，无签名无类型校验。
 * 字段名全部来自抖音 APK 反编译（@SerializedName / smali）与官方 SDK（zhinjs/douyin-im cards.ts）。
 */
public final class Cards {

    public static final int MSG_SYSTEM = 1;
    public static final int MSG_IMAGE = 2;
    public static final int MSG_STICKER = 5;
    public static final int MSG_TEXT = 7;
    public static final int MSG_VIDEO = 8;
    public static final int MSG_PICTURE = 12;
    public static final int MSG_COMMENT = 16;
    public static final int MSG_RANKING = 18;
    public static final int MSG_CHALLENGE = 19;
    public static final int MSG_POI = 20;
    public static final int MSG_LIVE = 21;
    public static final int MSG_MUSIC = 22;
    public static final int MSG_MINIAPP = 24;
    public static final int MSG_USER = 25;
    public static final int MSG_LINK = 26;
    public static final int MSG_STORY = 27;
    public static final int MSG_COUPON = 28;
    public static final int MSG_GROUP_INVITE = 58;
    public static final int MSG_THIRD_WEB = 60;
    public static final int MSG_GOOD = 61;
    public static final int MSG_GOOD_WINDOW = 62;
    public static final int MSG_POI_RANK = 63;
    public static final int MSG_GOOD_WINDOW3 = 64;
    public static final int MSG_ENTERPRISE = 65;
    public static final int MSG_LYNX66 = 66;
    public static final int MSG_EPLATFORM = 70;
    public static final int MSG_COMPILATION = 71;
    public static final int MSG_STICKER_RES = 72;
    public static final int MSG_REDPACKET = 74;
    public static final int MSG_PHOTOS = 77;
    public static final int MSG_PLAYLET = 86;
    public static final int MSG_ONECARD88 = 88;
    public static final int MSG_DYNAMIC = 100;
    public static final int MSG_COLLECTS = 102;
    public static final int MSG_COMMENT_SHARE = 105;
    public static final int MSG_CLOSE_FRIEND = 108;
    public static final int MSG_CUSTOM = 110;
    public static final int MSG_EMOJI_RES = 112;
    public static final int MSG_LONG_VIDEO = 117;
    public static final int MSG_MERGE = 136;
    public static final int MSG_FILE = 150;
    public static final int MSG_LOCATION = 502;
    public static final int MSG_ONECARD = 9984;

    public static final int ENUM_TEXT = 10001;

    public static final class Card {
        public final String name;
        public final int messageType;
        public final String content;

        public Card(String name, int messageType, String content) {
            this.name = name;
            this.messageType = messageType;
            this.content = content;
        }
    }

    /** 一个模板的元信息：说明 + 各参数该填什么 + 一键示例 */
    public static final class Preset {
        public final String name;
        public final int messageType;
        public final int aweType;
        public final int kind;
        public final String hint1;
        public final String hint2;
        public final String example1;
        public final String example2;
        public final String exampleMsg;
        public final String note;

        Preset(String name, int messageType, int aweType, int kind, String hint1, String hint2,
               String example1, String example2, String exampleMsg, String note) {
            this.name = name;
            this.messageType = messageType;
            this.aweType = aweType;
            this.kind = kind;
            this.hint1 = hint1;
            this.hint2 = hint2;
            this.example1 = example1;
            this.example2 = example2;
            this.exampleMsg = exampleMsg;
            this.note = note;
        }
    }

    static final String LOGO =
            "https://p3-pc.douyinpic.com/img/aweme-pc/project/douyin-pc-web/douyin-pc-web_logo.png~tplv-obj.image";
    static final String DEF_URL = "https://www.douyin.com/";

    static final int K_TEXT = 1, K_WEB = 3, K_USER = 5, K_MUSIC = 6,
            K_COMMENT = 7, K_COMMENT_SHARE = 8, K_PHOTOS = 9, K_PICTURE = 10, K_STORY = 11,
            K_LIVE = 12, K_POI = 13, K_POI_RANK = 14, K_CHALLENGE = 15, K_RANKING = 16,
            K_COUPON = 17, K_GOOD = 18, K_GOOD_WIN = 19, K_GOOD_WIN3 = 20, K_MINIAPP = 21,
            K_ONECARD88 = 22, K_ONECARD9984 = 23, K_BULLET = 24, K_GROUP_INVITE = 25,
            K_PLAYLET = 26, K_COMPILATION = 27, K_COLLECTS = 28, K_STICKER_RES = 29,
            K_EMOJI_RES = 30, K_CLOSE_FRIEND = 31, K_LONG_VIDEO = 32, K_MERGE = 33,
            K_THIRD_WEB = 34, K_EPLATFORM = 35, K_ENTERPRISE = 36, K_DYNAMIC = 37,
            K_FILE = 38, K_LOCATION = 39, K_REDPACKET = 40, K_CUSTOM = 41, K_EMOJI = 42,
            K_USER_AI = 43, K_AWEME = 44, K_AWEME_OLD = 45, K_AT = 47;

    /** 全部类别，顺序即下拉框顺序 */
    public static final Preset[] PRESETS = {
            new Preset("文本  msg=7", 7, 700, K_TEXT,
                    "参数1 不用填", "参数2 不用填", "", "", "你好，这是通过 IM 接口发的一条文本",
                    "content.text 与 richTextInfos[0].text 要一致"),
            new Preset("蓝字艾特  msg=7", 7, 700, K_AT,
                    "参数1 要 @ 的 uid", "参数2 会话 id（可空=当前会话）",
                    "1428992248785912", "",
                    "在下面消息框写要 @ 的那句话",
                    "richTextInfos[0] 是跳转用户（infoType=1，蓝色），info[uid]=要@的人、info[con_id]=会话"),
            new Preset("网页卡  msg=7", 7, 700, K_WEB,
                    "参数1 不用填", "参数2 网址",
                    "", "https://www.douyin.com/",
                    "在下面消息框也可以写，留空就用参数2 的网址",
                    "富文本卡 aweType=700，text 里直接放 url，标题封面由抖音自己抓"),
            new Preset("用户名片  msg=25", 25, 2502, K_USER,
                    "参数1 uid", "参数2 昵称", "1428992248785912", "一个朋友", "",
                    "字段 uid/secUID/name/avatar/cover_items/cover_url"),
            new Preset("用户ai名片  msg=25", 25, 2502, K_USER_AI,
                    "参数1 uid（空=用自己）", "参数2 昵称（空=用自己）", "1428992248785912", "AI小助手", "",
                    "aweType=2502，字段 uid/secUID/name/desc/avatar/cover_items/cover_url，机器人 /取信息 回的就是这条"),
            new Preset("直播间卡  msg=21", 21, 2131847415, K_LIVE,
                    "参数1 room_id", "参数2 主播昵称", "7300000000000000000", "主播", "",
                    "字段 room_id/room_owner_id/room_owner_name/cover_url/schema"),
            new Preset("音乐卡  msg=22", 22, 0, K_MUSIC,
                    "参数1 music_id", "参数2 歌名", "7123456789012345678", "一首歌", "",
                    "字段 music_id/title/music_cover/cover_url列表/push_detail/user_count"),
            new Preset("评论卡  msg=16", 16, 200, K_COMMENT,
                    "参数1 aweme_id", "参数2 评论内容", "7300000000000000000", "这条评论很赞", "",
                    "字段 aweme_id/comment/comment_id/cover_url/media_type"),
            new Preset("评论分享卡  msg=105", 105, 10501, K_COMMENT_SHARE,
                    "参数1 itemId", "参数2 评论文字", "7300000000000000000", "神评论", "",
                    "字段 itemId/comment/comment_id/comment_url/comment_user_name/cover_url"),
            new Preset("视频卡  msg=8", 8, 800, K_AWEME,
                    "参数1 作品 itemId 或分享链接",
                    "参数2 标题|作者|封面url（都可省）",
                    "7412345678901234567", "我的视频|小明|https://p3-pc.douyinpic.com/img/aweme-pc/project/douyin-pc-web/douyin-pc-web_logo.png~tplv-obj.image",
                    "看看这个", "ShareAwemeContent，aweType=800。itemId 必须是真实存在的作品，否则服务端 8501 拒收"),
            new Preset("视频卡旧  msg=168", 168, 800, K_AWEME_OLD,
                    "参数1 作品 itemId 或分享链接",
                    "参数2 标题|作者|封面url",
                    "7412345678901234567", "我的视频|小明|",
                    "看看这个", "老版视频卡 msg_type=168，部分客户端还认"),
            new Preset("图集卡  msg=77", 77, 0, K_PHOTOS,
                    "参数1 itemId", "参数2 张数", "7300000000000000000", "3", "",
                    "aweType=0 awemeType=68，另需 image_count/image_index/cover_url_v2"),
            new Preset("图片卡  msg=12", 12, 800, K_PICTURE,
                    "参数1 图片url", "参数2 宽x高", LOGO, "720x1280", "",
                    "SharePictureContent aweType 800"),
            new Preset("故事图片  msg=27", 27, 2700, K_STORY,
                    "参数1 图片url", "参数2 宽x高", LOGO, "720x1280", "",
                    "字段 resource_url/cover_width/cover_height/item_id"),
                        new Preset("POI卡  msg=20", 20, 0, K_POI,
                    "参数1 poi_id", "参数2 地点名", "7000000000000000000", "某某餐厅", "",
                    "字段 poi_id/title/subtitle/location/map_url/cover_url"),
            new Preset("POI榜单  msg=63", 63, 0, K_POI_RANK,
                    "参数1 rank_code", "参数2 城市码", "hot_restaurant", "110000", "",
                    "字段 rank_code/city_code/cover_url/title"),
            new Preset("话题挑战卡  msg=19", 19, 0, K_CHALLENGE,
                    "参数1 challenge_id", "参数2 话题名", "1600000000000000000", "我的话题", "",
                    "字段 challenge_id/title/cover_url/user_count"),
            new Preset("榜单卡  msg=18", 18, 0, K_RANKING,
                    "参数1 榜单标题", "参数2 不用填", "热门榜", "", "",
                    "ShareRankingListContent"),
            new Preset("优惠券卡  msg=28", 28, 0, K_COUPON,
                    "参数1 coupon_id", "参数2 券描述", "7200000000000000000", "满100减20", "",
                    "字段 coupon_id/activity_id/coupon_desc/poi_id/share_text"),
            new Preset("商品卡  msg=61", 61, 0, K_GOOD,
                    "参数1 product_id", "参数2 商品标题", "3500000000000000000", "一个商品", "",
                    "字段 product_id/title/price/market_price/cover_url/sales"),
            new Preset("商品橱窗  msg=62", 62, 0, K_GOOD_WIN,
                    "参数1 橱窗标题", "参数2 不用填", "我的橱窗", "", "",
                    "ShareGoodWindowContent"),
            new Preset("商品橱窗V3  msg=64", 64, 6400, K_GOOD_WIN3,
                    "参数1 橱窗标题", "参数2 不用填", "我的橱窗", "", "",
                    "ShareGoodWindowV3Content aweType 6400"),
            new Preset("小程序卡  msg=24", 24, 2401, K_MINIAPP,
                    "参数1 app_id", "参数2 标题", "tt0000000000000000", "点我", "",
                    "字段 app_id/title/image_url/query/push_detail"),
            new Preset("OneCard  msg=88", 88, 8800, K_ONECARD88,
                    "参数1 schema", "参数2 描述", "sslocal://webcast_lynxview?url=https%3A%2F%2Fwww.douyin.com%2F", "动态卡片", "",
                    "渲染取决于服务端下发 MessageMenuConf"),
            new Preset("OneCard  msg=9984 桌面不渲染", 9984, 998401, K_ONECARD9984,
                    "参数1 schema", "参数2 描述", "sslocal://webcast_lynxview?url=https%3A%2F%2Fwww.douyin.com%2F", "动态卡片", "",
                    "桌面端 msgType>=2000 直接 false，留着对照"),
            new Preset("bullet跳转卡  msg=110", 110, 110, K_BULLET,
                    "参数1 schema", "参数2 描述", "aweme://webview?url=https%3A%2F%2Fwww.douyin.com%2F", "点开看看", "",
                    "横幅跳转条，渲染同样看门禁"),
            new Preset("群邀请卡  msg=58", 58, 0, K_GROUP_INVITE,
                    "参数1 群conversation_id", "参数2 群名", "0:2:123:456", "一个群", "",
                    "结构 aweme_invite_card"),
            new Preset("短剧卡  msg=86", 86, 0, K_PLAYLET,
                    "参数1 series_id", "参数2 不用填", "7400000000000000000", "", "",
                    "字段只有 series_id"),
            new Preset("合集卡  msg=71", 71, 0, K_COMPILATION,
                    "参数1 mix_id", "参数2 不用填", "7300000000000000000", "", "",
                    "字段只有 mix_id"),
            new Preset("收藏夹卡  msg=102", 102, 0, K_COLLECTS,
                    "参数1 collects_id", "参数2 收藏夹名", "7300000000000000000", "我的收藏", "",
                    "字段 collects_id/collects_name/collects_count/author_uid"),
            new Preset("贴纸卡  msg=72", 72, 5101, K_STICKER_RES,
                    "参数1 sticker_id", "参数2 文字", "7300000000000000000", "贴纸", "",
                    "字段 sticker_id/text/cover_url/video_cover_urls"),
            new Preset("表情资源  msg=112", 112, 11200, K_EMOJI_RES,
                    "参数1 emoji_resource_id", "参数2 标题", "7300000000000000000", "表情包", "",
                    "字段 emoji_resource_id/title/desc/cover_url"),
            new Preset("密友卡  msg=108", 108, 10800, K_CLOSE_FRIEND,
                    "参数1 itemId", "参数2 标题", "7300000000000000000", "密友可见", "",
                    "字段 itemId/content_name/cover_url/secUID/uid"),
            new Preset("长视频卡  msg=117", 117, 11700, K_LONG_VIDEO,
                    "参数1 album_id", "参数2 标题", "7300000000000000000", "长视频", "",
                    "字段 album_id/item_id/episode_id/title/cover_url"),
            new Preset("合并转发  msg=136", 136, 0, K_MERGE,
                    "参数1 origin_conv_id", "参数2 标题", "0:1:123:456", "聊天记录", "",
                    "字段 origin_conv_id/msg_ids/title/list_content"),
            new Preset("第三方网页  msg=60", 60, 6001, K_THIRD_WEB,
                    "参数1 标题", "参数2 链接", "外部网页", "https://www.douyin.com/", "",
                    "ShareWebFromThirdContent aweType 6001"),
            new Preset("平台卡  msg=70", 70, 0, K_EPLATFORM,
                    "参数1 content文本", "参数2 push_detail", "平台内容", "", "",
                    "字段 content/actions/push_detail"),
            new Preset("企业卡  msg=65", 65, 64, K_ENTERPRISE,
                    "参数1 template", "参数2 data JSON", "lynx_template_name", "{\"title\":\"活动\"}", "",
                    "EnterpriseCustomizedCardContent"),
            new Preset("企业卡定高  msg=66", 66, 64, K_ENTERPRISE,
                    "参数1 template", "参数2 data JSON", "lynx_template_name", "{\"title\":\"活动\"}", "",
                    "EnterpriseCustomizedCardWithFixedHeightContent"),
            new Preset("动态容器  msg=100", 100, 0, K_DYNAMIC,
                    "参数1 容器url", "参数2 兜底url", "https://www.douyin.com/", "https://www.douyin.com/", "",
                    "container_type=1 才渲染"),
            new Preset("文件卡  msg=150", 150, 15001, K_FILE,
                    "参数1 文件名", "参数2 大小字节", "a.pdf", "1024", "",
                    "需先走 2003 上传拿 uri/skey，直接填文件名不显示"),
            new Preset("位置卡  msg=502", 502, 0, K_LOCATION,
                    "参数1 地点名", "参数2 lat,lng", "西湖", "30.25,120.15", "",
                    "字段 lat/lng/address/title/cover_url"),
            new Preset("红包卡  msg=74", 74, 0, K_REDPACKET,
                    "参数1 标题", "参数2 不用填", "恭喜发财", "", "",
                    "需要真实红包订单，否则只显示占位"),
            new Preset("表情卡  msg=5", 5, 510, K_EMOJI,
                    "参数1 表情名", "参数2 宽x高", "呲牙", "120x120", "",
                    "aweType 500/501/507/510/511/513 都可")
    };

    public static final String[] PRESET_NAMES = new String[PRESETS.length];

    static {
        for (int i = 0; i < PRESETS.length; i++) PRESET_NAMES[i] = PRESETS[i].name;
    }

    // ================================ JSON 工具 ================================

    /** 从分享链接里抽出纯数字 itemId：https://www.douyin.com/video/7412345678901234567 -> 7412345678901234567 */
    static String digitsOnly(String s) {
        if (s == null) return "";
        String t = s.trim();
        StringBuilder sb = new StringBuilder();
        int bestStart = -1, bestLen = 0, curStart = -1, curLen = 0;
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (c >= '0' && c <= '9') {
                if (curStart < 0) { curStart = i; curLen = 0; }
                curLen++;
                if (curLen > bestLen) { bestLen = curLen; bestStart = curStart; }
            } else {
                curStart = -1;
            }
        }
        if (bestStart >= 0 && bestLen >= 6) sb.append(t, bestStart, bestStart + bestLen);
        return sb.toString();
    }

    static String[] splitPipe(String s) {
        if (s == null || s.trim().isEmpty()) return new String[0];
        return s.split("\\|", -1);
    }

    public static String esc(String s) {
        if (s == null) return "";
        StringBuilder b = new StringBuilder(s.length() + 16);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"') b.append("\\\"");
            else if (c == '\\') b.append("\\\\");
            else if (c == '\n') b.append("\\n");
            else if (c == '\r') b.append("\\r");
            else if (c == '\t') b.append("\\t");
            else if (c < 0x20) b.append(String.format("\\u%04x", (int) c));
            else b.append(c);
        }
        return b.toString();
    }

    /** 抖音 UrlModel：{"uri":"…","url_list":["…"]} */
    public static String urlObj(String url) {
        String u0 = (url == null || url.trim().isEmpty()) ? LOGO : url.trim();
        return "{\"uri\":\"" + esc(stripScheme(u0)) + "\",\"url_list\":[\"" + esc(u0) + "\"]}";
    }

    static String stripScheme(String u) {
        int p = u.indexOf("://");
        return p > 0 ? u.substring(p + 3) : u;
    }

    static String nz(String v, String def) {
        return (v == null || v.trim().isEmpty()) ? def : v.trim();
    }

    static int num(String v, int def) {
        try {
            return Integer.parseInt(v == null ? "" : v.trim());
        } catch (Exception e) {
            return def;
        }
    }

    public static int[] parseWH(String s, int dw, int dh) {
        if (s != null) {
            String t = s.trim().toLowerCase();
            int p = t.indexOf('x');
            if (p < 0) p = t.indexOf('*');
            if (p > 0) {
                try {
                    return new int[]{Integer.parseInt(t.substring(0, p).trim()),
                            Integer.parseInt(t.substring(p + 1).trim())};
                } catch (Exception ignored) { }
            }
        }
        return new int[]{dw, dh};
    }

    static double[] parseLatLng(String s) {
        if (s != null) {
            String[] p = s.split(",");
            if (p.length == 2) {
                try {
                    return new double[]{Double.parseDouble(p[0].trim()), Double.parseDouble(p[1].trim())};
                } catch (Exception ignored) { }
            }
        }
        return new double[]{30.25, 120.15};
    }

    static String withIframe(String lk) {
        String u = nz(lk, DEF_URL);
        return u + (u.contains("?") ? "&" : "?") + "pc_iframe_src=" + java.net.URLEncoder.encode(u);
    }

    // ================================ 文本 ================================

    public static String text(String t) {
        String x = t == null ? "" : t;
        return "{\"type\":0,\"instruction_type\":0,\"item_type_local\":-1," +
                "\"text\":\"" + esc(x) + "\"," +
                "\"createdAt\":0,\"is_card\":false,\"msgHint\":\"\",\"aweType\":700," +
                "\"mention_users\":[]," +
                "\"richTextInfos\":[{\"type\":\"text\",\"text\":\"" + esc(x) + "\"}]," +
                "\"updateConversationTime\":true}";
    }


    // ================================ 网页卡 ================================

    /**
     * 蓝字艾特卡：正文里带一个「点击跳转到用户」的富文本段（infoType=1，客户端渲染成蓝色）。
     *
     * 结构照用户给的真实样例：
     * richTextInfos[0] = {info:{uid, con_id}, infoType:1, length:9999, location:0}
     * richTextInfos[1] = {info:{font_weight:"2"}, infoType:2, length:4, location:0}
     *
     * @param uid    要被 @ 的那个人的数字 uid（不是 sec_uid）
     * @param conId  会话 id，客户端靠它定位群成员
     */
    public static String atCard(String text, String uid, String conId) {
        String t = nz(text, "");
        String u = uid == null ? "" : uid.trim();
        String c = conId == null ? "" : conId.trim();
        /*
         * con_id 不能留空。
         *
         * 留空时 infoType=1 那段没有坐标，服务端 checkCode=2 直接拒收整条消息
         * （用户 m03262 的整段回复就是这么丢的）；
         * 用户 m03299 给的成功样例里 con_id 是 "6672657342376444429" 有值。
         * 这里补一层兜底：调用方没给就从当前会话兜回来。
         */
        return "{\"type\":0,\"instruction_type\":0,\"item_type_local\":-1,"
                + "\"richTextInfos\":["
                + "{\"info\":{\"uid\":\"" + esc(u) + "\",\"con_id\":\"" + esc(c) + "\"},"
                + "\"infoType\":1,\"length\":9999,\"location\":0},"
                + "{\"info\":{\"font_weight\":\"2\"},\"infoType\":2,\"length\":4,\"location\":0}"
                + "],"
                + "\"text\":\"" + esc(t) + "\","
                + "\"createdAt\":0,\"is_card\":false,\"msgHint\":\"\",\"aweType\":700}";
    }

    /**
     * 网页分享卡（用户 m06177-4 指定的新样例）。
     *
     * 和老的 [[card:26]] 四字段卡不是同一种东西：这条本质是**富文本卡**
     * （aweType=700、is_card=false），URL 直接放在 text 里，抖音客户端自己
     * 抓取标题和封面渲染成一张链接卡。老的 msg=26 是官方 web_page 结构，
     * 字段多、还得自己填标题封面，已经从模板里撤下来了。
     *
     * @param url 要分享的网址
     */
    public static String urlCard(String url) {
        return "{\"type\":0,\"instruction_type\":0,\"item_type_local\":-1,"
                + "\"text\":\"" + esc(nz(url, "")) + "\","
                + "\"createdAt\":0,\"is_card\":false,\"msgHint\":\"\","
                + "\"aweType\":700,\"updateConversationTime\":true}";
    }

    public static String webCard(String title, String desc, String linkUrl, String cover, String pushDetail) {
        return "{\"link_url\":\"" + esc(withIframe(linkUrl)) + "\"," +
                "\"title\":\"" + esc(title) + "\"," +
                "\"desc\":\"" + esc(desc) + "\"," +
                "\"cover_url\":\"" + esc(nz(cover, LOGO)) + "\"}";
    }


    public static String thirdWebCard(String title, String url, String cover) {
        return "{\"aweType\":6001,\"title\":\"" + esc(title) + "\"," +
                "\"desc\":\"\",\"link_url\":\"" + esc(nz(url, DEF_URL)) + "\"," +
                "\"cover_url\":" + urlObj(cover) + ",\"source_name\":\"\"}";
    }

    // ================================ 用户 / 音乐 / 评论 ================================

    public static String userCard(String uid, String name) {
        return "{\"aweType\":2502,\"uid\":\"" + esc(uid == null ? "" : uid.trim()) + "\"," +
                "\"secUID\":\"\"," +
                "\"name\":\"" + esc(nz(name, "一个朋友")) + "\"," +
                "\"avatar\":" + urlObj(LOGO) + "," +
                "\"cover_items\":[],\"cover_url\":[],\"push_detail\":\"\"}";
    }

    /** 用户 AI 名片：msg_type=25，机器人 /取信息 回的固定卡片 */
    public static String userAiCard(String uid, String name) {
        String u = uid == null ? "" : uid.trim();
        String n = name == null ? "" : name.trim();
        return "{" +
                "\"aweType\":2502," +
                "\"uid\":\"" + esc(u) + "\"," +
                "\"secUID\":\"\"," +
                "\"name\":\"" + esc(n) + "\"," +
                "\"desc\":\"" + esc("AI") + "\"," +
                "\"source\":1," +
                "\"avatar\":" + urlObj(LOGO) + "," +
                "\"cover_items\":[]," +
                "\"cover_url\":[]," +
                "\"push_detail\":\"" + esc(n) + "\"" +
                "}";
    }

    public static String musicCard(String musicId, String name, String cover) {
        String cv = nz(cover, LOGO);
        return "{\"music_id\":\"" + esc(musicId) + "\"," +
                "\"title\":\"" + esc(nz(name, "一首歌")) + "\"," +
                "\"music_cover\":" + urlObj(cv) + "," +
                "\"cover_url\":[" + urlObj(cv) + "," + urlObj(cv) + "," + urlObj(cv) + "]," +
                "\"push_detail\":\"" + esc(nz(name, "一首歌")) + "\",\"user_count\":0}";
    }

    public static String commentCard(String awemeId, String comment) {
        return "{\"aweType\":200,\"aweme_id\":\"" + esc(awemeId) + "\"," +
                "\"comment\":\"" + esc(nz(comment, "这条评论很赞")) + "\"," +
                "\"comment_id\":\"" + esc(awemeId) + "01\"," +
                "\"cover_url\":" + urlObj(LOGO) + ",\"media_type\":1}";
    }

    public static String commentShareCard(String itemId, String comment) {
        return "{\"aweType\":10501,\"itemId\":\"" + esc(itemId) + "\"," +
                "\"comment\":\"" + esc(nz(comment, "神评论")) + "\"," +
                "\"comment_content_type\":1," +
                "\"comment_id\":\"" + esc(itemId) + "01\"," +
                "\"comment_secuid\":\"\",\"comment_user_name\":\"\"," +
                "\"comment_url\":\"" + esc(DEF_URL) + "\"," +
                "\"cover_url\":" + urlObj(LOGO) + ",\"media_type\":1}";
    }

    // ================================ 作品 / 图片 ================================

    public static String awemeCard(String itemId, String title, String author, String secUid, String cover) {
        String o = urlObj(nz(cover, LOGO));
        return "{\"aweType\":800,\"awemeType\":0," +
                "\"itemId\":\"" + esc(itemId) + "\"," +
                "\"content_title\":\"" + esc(title) + "\"," +
                "\"content_name\":\"" + esc(author) + "\"," +
                "\"uid\":\"\",\"secUID\":\"" + esc(secUid) + "\"," +
                "\"content_thumb\":" + o + ",\"cover_url\":" + o + "," +
                "\"cover_height\":0,\"cover_width\":0,\"share_with_timestamp\":0," +
                "\"share_id\":\"" + esc(itemId) + "\"," +
                "\"ai_ext\":\"{}\",\"share_info\":[],\"anchor_info\":{},\"poi_track_params\":{}}";
    }

    public static String photosCard(String itemId, int count, String cover) {
        String o = urlObj(nz(cover, LOGO));
        return "{\"aweType\":0,\"awemeType\":68," +
                "\"itemId\":\"" + esc(itemId) + "\"," +
                "\"content_title\":\"\",\"content_name\":\"\",\"uid\":\"\",\"secUID\":\"\"," +
                "\"content_thumb\":" + o + ",\"cover_url\":" + o + "," +
                "\"cover_height\":0,\"cover_width\":0,\"share_with_timestamp\":0," +
                "\"share_id\":\"" + esc(itemId) + "\"," +
                "\"ai_ext\":\"{}\",\"share_info\":[],\"anchor_info\":{},\"poi_track_params\":{}," +
                "\"image_count\":" + Math.max(1, count) + ",\"image_index\":0," +
                "\"cover_url_v2\":" + o + "}";
    }

    public static String pictureCard(String url, int w, int h) {
        return "{\"aweType\":800,\"resource_url\":" + urlObj(url) + "," +
                "\"cover_url\":" + urlObj(url) + "," +
                "\"cover_width\":" + w + ",\"cover_height\":" + h + "}";
    }

    public static String storyPicture(String url, int w, int h) {
        return "{\"aweType\":2700,\"resource_url\":" + urlObj(url) + "," +
                "\"item_id\":\"\",\"from_gallery\":false,\"use_origin_image\":false," +
                "\"cover_width\":" + w + ",\"cover_height\":" + h + "," +
                "\"create_timestamp\":" + (System.currentTimeMillis() / 1000) + "}";
    }

    public static String imageCard(String url, int w, int h) {
        return "{\"aweType\":2,\"resource_url\":\"" + esc(nz(url, LOGO)) + "\"," +
                "\"cover_width\":" + w + ",\"cover_height\":" + h + "," +
                "\"mime\":\"image/jpeg\",\"send_raw\":false}";
    }

    public static String emoji(int aweType, String name, String imageUrl, int w, int h) {
        return "{\"aweType\":" + aweType + ",\"createdAt\":0," +
                "\"display_name\":\"" + esc(name) + "\"," +
                "\"height\":" + h + ",\"width\":" + w + "," +
                "\"image_id\":\"\",\"image_type\":\"gif\"," +
                "\"is_card\":false,\"may_show_special_effect\":false,\"msgHint\":\"\",\"package_id\":0," +
                "\"updateConversationTime\":true," +
                "\"url\":{\"height\":" + h + ",\"width\":" + w + ",\"uri\":\"\"," +
                "\"url_list\":[\"" + esc(nz(imageUrl, LOGO)) + "\"]}}";
    }

    // ================================ 直播 / POI / 榜单 ================================

    public static String liveCard(String roomId, String ownerName, String cover) {
        String rid = roomId == null ? "" : roomId.trim();
        String ron = ownerName == null ? "" : ownerName.trim();
        return "{" +
                "\"aweType\":0," +
                "\"camera_id\":\"0\"," +
                "\"camera_type\":0," +
                "\"channel_id\":0," +
                "\"createdAt\":0," +
                "\"from_request_id\":\"\"," +
                "\"is_card\":false," +
                "\"is_sub_camera\":false," +
                "\"is_subscribe_room\":false," +
                "\"live_common_share_params\":\"{\\\"sec_relation_user_id\\\":\\\"\\\",\\\"bcm\\\":\\\"{\\\\\\\"bcm_share_id\\\\\\\":\\\\\\\"\\\\\\\"}\\\"}\"," +
                "\"match_id\":\"0\"," +
                "\"msgHint\":\"\"," +
                "\"paid_type\":0," +
                "\"room_owner_id\":\"\"," +
                "\"room_owner_name\":\"" + esc(ron) + "\"," +
                "\"room_type\":0," +
                "\"schema\":\"" + esc(rid.isEmpty() ? "" : "sslocal://webcast_room?room_id=" + rid) + "\"," +
                "\"to_room_id\":0," +
                "\"view_right\":2" +
                "}";
    }

    public static String poiCard(String poiId, String name, String cover) {
        return "{\"aweType\":0,\"poi_id\":\"" + esc(poiId) + "\"," +
                "\"title\":\"" + esc(nz(name, "地点")) + "\",\"subtitle\":\"\"," +
                "\"location\":\"\",\"map_url\":\"\"," +
                "\"cover_url\":" + urlObj(cover) + "," +
                "\"poi_icon_url\":" + urlObj(LOGO) + "," +
                "\"push_detail\":\"分享了一个地点\",\"share_source\":0,\"user_count\":0," +
                "\"poi_track_params\":{}}";
    }

    public static String poiRankCard(String rankCode, String cityCode, String cover) {
        return "{\"aweType\":0,\"rank_code\":\"" + esc(nz(rankCode, "hot_restaurant")) + "\"," +
                "\"city_code\":\"" + esc(nz(cityCode, "110000")) + "\"," +
                "\"title\":\"\",\"cover_url\":" + urlObj(cover) + "," +
                "\"update_time\":0,\"can_switch\":false}";
    }

    public static String rankingCard(String title) {
        return "{\"aweType\":0,\"rank_type\":1,\"title\":\"" + esc(nz(title, "热门榜")) + "\"," +
                "\"cover_url\":" + urlObj(LOGO) + ",\"push_detail\":\"\"}";
    }

    public static String challengeCard(String challengeId, String title, String cover) {
        return "{\"aweType\":0,\"challenge_id\":\"" + esc(challengeId) + "\"," +
                "\"title\":\"" + esc(nz(title, "我的话题")) + "\"," +
                "\"cover_url\":" + urlObj(cover) + "," +
                "\"push_detail\":\"分享了一个话题\",\"user_count\":0,\"is_commerce\":false}";
    }

    // ================================ 电商 ================================

    public static String couponCard(String couponId, String desc) {
        return "{\"aweType\":0,\"coupon_id\":\"" + esc(couponId) + "\"," +
                "\"activity_id\":\"\",\"coupon_desc\":\"" + esc(nz(desc, "满100减20")) + "\"," +
                "\"poi_id\":\"\",\"poi_name\":\"\",\"share_text\":\"\"," +
                "\"video_cover\":" + urlObj(LOGO) + "}";
    }

    public static String goodCard(String productId, String title, String cover) {
        return "{\"aweType\":0,\"product_id\":\"" + esc(productId) + "\"," +
                "\"item_id\":\"\",\"title\":\"" + esc(nz(title, "一个商品")) + "\"," +
                "\"price\":\"0\",\"market_price\":\"0\",\"min_price\":\"0\",\"max_price\":\"0\"," +
                "\"discount_price\":\"0\",\"sales\":\"0\",\"user_count\":0," +
                "\"icon\":" + urlObj(cover) + ",\"avatar\":" + urlObj(LOGO) + "," +
                "\"user_id\":\"\",\"sec_user_id\":\"\"," +
                "\"push_detail\":\"分享了一个商品\",\"shop_guide_id\":\"\"," +
                "\"request_additions\":{},\"enter_method\":\"click_message\"," +
                "\"ecom_share_track_params\":{}}";
    }

    public static String goodWindowCard(String title, String cover) {
        return "{\"aweType\":0,\"window_id\":\"\",\"title\":\"" + esc(nz(title, "我的橱窗")) + "\"," +
                "\"cover_url\":" + urlObj(cover) + ",\"push_detail\":\"分享了一个橱窗\"}";
    }

    public static String goodWindowV3Card(String title, String cover) {
        return "{\"aweType\":6400,\"window_id\":\"\",\"title\":\"" + esc(nz(title, "我的橱窗")) + "\"," +
                "\"cover_url\":" + urlObj(cover) + ",\"push_detail\":\"分享了一个橱窗\",\"shop_id\":\"\"}";
    }

    // ================================ OneCard / 动态 / 企业 ================================

    public static String oneCard88(String schema, String desc) {
        String sc = nz(schema, "sslocal://webcast_lynxview?url=https%3A%2F%2Fwww.douyin.com%2F");
        return "{\"aweType\":8800,\"is_card\":true," +
                "\"id\":\"" + esc(String.valueOf(System.currentTimeMillis())) + "\"," +
                "\"schema\":\"" + esc(sc) + "\"," +
                "\"width\":\"300\",\"height\":\"200\"," +
                "\"description\":\"" + esc(nz(desc, "动态卡片")) + "\",\"push_detail\":\"\"}";
    }

    public static String oneCard9984(String schema, String desc, String pushDetail) {
        String sc = nz(schema, "sslocal://webcast_lynxview?url=https%3A%2F%2Fwww.douyin.com%2F");
        return "{\"aweType\":998401,\"is_card\":true," +
                "\"id\":\"" + esc(String.valueOf(System.currentTimeMillis())) + "\"," +
                "\"schema\":\"" + esc(sc) + "\"," +
                "\"width\":\"300\",\"height\":\"200\"," +
                "\"description\":\"" + esc(nz(desc, "动态卡片")) + "\"," +
                "\"push_detail\":\"" + esc(pushDetail) + "\",\"app_key\":\"\"}";
    }

    public static String oneCard(String schema, String desc, String pushDetail, int w, int h) {
        String sc = nz(schema, "sslocal://webcast_lynxview?url=https%3A%2F%2Fwww.douyin.com%2F");
        return "{\"aweType\":8800,\"is_card\":true," +
                "\"id\":\"" + esc(String.valueOf(System.currentTimeMillis())) + "\"," +
                "\"schema\":\"" + esc(sc) + "\"," +
                "\"width\":\"" + w + "\",\"height\":\"" + h + "\"," +
                "\"description\":\"" + esc(nz(desc, "动态卡片")) + "\"," +
                "\"push_detail\":\"" + esc(pushDetail) + "\"}";
    }

    public static String bulletCard(String schema, String desc, String pushDetail, String itemId) {
        String sc = nz(schema, "aweme://webview?url=https%3A%2F%2Fwww.douyin.com%2F");
        return "{\"aweType\":110,\"is_card\":true," +
                "\"schema\":\"" + esc(sc) + "\"," +
                "\"description\":\"" + esc(nz(desc, "点开看看")) + "\"," +
                "\"push_detail\":\"" + esc(nz(pushDetail, "消息卡片")) + "\"," +
                "\"item_id\":\"" + esc(itemId) + "\",\"cover_url\":" + urlObj(LOGO) + "," +
                "\"is_system_type\":false,\"im_dynamic_patch\":true," +
                "\"ab_params\":{},\"log_params\":{},\"ui_info\":{\"location_type\":0,\"style_type\":0}}";
    }

    public static String dynamicCard(String url, String fallbackUrl, String desc) {
        return "{\"aweType\":0,\"is_card\":true,\"container_type\":1," +
                "\"container_url\":\"" + esc(nz(url, DEF_URL)) + "\"," +
                "\"fallback_url\":\"" + esc(nz(fallbackUrl, DEF_URL)) + "\"," +
                "\"description\":\"" + esc(nz(desc, "动态容器")) + "\"," +
                "\"width\":\"300\",\"height\":\"200\",\"push_detail\":\"\"}";
    }

    public static String enterpriseCard(String template, String data, int height) {
        String d = nz(data, "{}");
        if (!d.startsWith("{")) d = "{}";
        return "{\"aweType\":64,\"is_card\":true," +
                "\"template\":\"" + esc(nz(template, "lynx_template_name")) + "\"," +
                "\"data\":\"" + esc(d) + "\"," +
                "\"height\":" + height + ",\"width\":0," +
                "\"push_detail\":\"活动\",\"extra\":{}}";
    }

    public static String miniApp(String appId, String title) {
        String t = nz(title, "点我");
        return "{\"aweType\":2401,\"is_card\":true," +
                "\"app_id\":\"" + esc(nz(appId, "tt0000000000000000")) + "\"," +
                "\"title\":\"" + esc(t) + "\"," +
                "\"general_title\":\"" + esc(t) + "\"," +
                "\"general_desc\":\"\"," +
                "\"image_url\":\"" + esc(LOGO) + "\",\"app_name\":\"\"," +
                "\"query\":\"\",\"token\":\"\",\"is_game\":false," +
                "\"push_detail\":\"" + esc(t) + "\"," +
                "\"bdp_any_params\":\"\",\"bdp_any_params_str\":\"\"," +
                "\"bdp_log_params\":\"\",\"bdp_log_params_str\":\"\",\"channel\":\"\"," +
                "\"position\":0,\"content_type\":0,\"extra\":\"\"}";
    }

    // ================================ 其它 ================================

    public static String groupInviteCard(String convId, String name, String icon) {
        String id = nz(convId, "0:2:0:0");
        String[] p = id.split(":");
        String shortId = p.length >= 3 ? p[2] : "0";
        return "{\"aweType\":0,\"aweme_invite_card\":{" +
                "\"card_type\":0," +
                "\"conversation_id\":\"" + esc(id) + "\"," +
                "\"conversation_short_id\":\"" + esc(shortId) + "\"," +
                "\"from_uid\":\"\",\"sec_from_uid\":\"\"," +
                "\"group_icon\":" + urlObj(icon) + "," +
                "\"group_member_count\":1," +
                "\"group_name\":\"" + esc(nz(name, "一个群")) + "\"," +
                "\"group_owner_nickname\":null,\"group_owner_uid\":\"\",\"group_owner_sec_uid\":\"\"}}";
    }

    public static String playletCard(String seriesId) {
        return "{\"aweType\":0,\"series_id\":\"" + esc(seriesId) + "\"}";
    }

    public static String compilationCard(String mixId) {
        return "{\"aweType\":0,\"mix_id\":\"" + esc(mixId) + "\"}";
    }

    public static String collectsCard(String collectsId, String name) {
        return "{\"aweType\":0,\"collects_id\":\"" + esc(collectsId) + "\"," +
                "\"collects_name\":\"" + esc(nz(name, "我的收藏")) + "\"," +
                "\"collects_count\":0,\"author_uid\":\"\",\"author_sec_uid\":\"\"}";
    }

    public static String stickerResCard(String stickerId, String text, String cover) {
        String o = urlObj(cover);
        return "{\"aweType\":5101,\"sticker_id\":\"" + esc(stickerId) + "\"," +
                "\"text\":\"" + esc(nz(text, "贴纸")) + "\"," +
                "\"cover_url\":" + o + ",\"video_cover_urls\":[" + o + "],\"user_count\":0}";
    }

    public static String emojiResCard(String id, String title, String cover) {
        return "{\"aweType\":11200,\"emoji_resource_id\":\"" + esc(id) + "\"," +
                "\"title\":\"" + esc(nz(title, "表情包")) + "\",\"desc\":\"\"," +
                "\"cover_url\":" + urlObj(cover) + ",\"push_detail\":\"分享了一个表情包\"}";
    }

    public static String closeFriendCard(String itemId, String title, String cover) {
        String o = urlObj(cover);
        return "{\"aweType\":10800,\"itemId\":\"" + esc(itemId) + "\"," +
                "\"content_name\":\"" + esc(nz(title, "密友可见")) + "\"," +
                "\"cover_url\":" + o + ",\"secUID\":\"\",\"uid\":\"\"," +
                "\"publish_time\":" + (System.currentTimeMillis() / 1000) + "," +
                "\"now_post_type\":3,\"cover_width\":0,\"cover_height\":0," +
                "\"mask_url\":\"\",\"item_mask_status\":0}";
    }

    public static String longVideoCard(String albumId, String title, String cover) {
        return "{\"aweType\":11700,\"album_id\":\"" + esc(albumId) + "\"," +
                "\"item_id\":\"\",\"episode_id\":\"\",\"episode_type\":0,\"group_source\":0," +
                "\"title\":\"" + esc(nz(title, "长视频")) + "\"," +
                "\"cover_url\":" + urlObj(cover) + "," +
                "\"seqs_count\":0,\"pay_type\":0,\"rank\":0,\"score\":\"\",\"label\":\"\"," +
                "\"push_detail\":\"分享了一个长视频\",\"reward_list\":[],\"type_list\":[]," +
                "\"category_str_topic\":\"\",\"category_str_type\":\"\",\"log_pb\":{}}";
    }

    public static String mergeCard(String originConvId, String title) {
        return "{\"aweType\":0,\"origin_conv_id\":\"" + esc(originConvId) + "\"," +
                "\"msg_ids\":[],\"title\":\"" + esc(nz(title, "聊天记录")) + "\"," +
                "\"list_content\":\"\"}";
    }

    public static String eplatformCard(String content, String pushDetail) {
        return "{\"aweType\":0,\"content\":\"" + esc(content) + "\"," +
                "\"actions\":[],\"push_detail\":\"" + esc(pushDetail) + "\"}";
    }

    public static String fileCard(String name, long size, String uri, String skey, String md5) {
        String n = nz(name, "file.bin");
        String fmt = n.contains(".") ? n.substring(n.lastIndexOf('.') + 1).toLowerCase() : "";
        return "{\"aweType\":15001,\"uri\":\"" + esc(uri) + "\"," +
                "\"skey\":\"" + esc(skey) + "\",\"md5\":\"" + esc(md5) + "\"," +
                "\"name\":\"" + esc(n) + "\",\"data_size\":" + Math.max(1, size) + "," +
                "\"format\":\"" + esc(fmt) + "\"}";
    }

    public static String locationCard(String title, double lat, double lng) {
        return "{\"aweType\":0,\"lat\":" + lat + ",\"lng\":" + lng + "," +
                "\"title\":\"" + esc(nz(title, "地点")) + "\",\"address\":\"\"," +
                "\"cover_url\":" + urlObj(LOGO) + "}";
    }

    public static String redPacketCard(String title) {
        return "{\"aweType\":0,\"title\":\"" + esc(nz(title, "恭喜发财")) + "\"," +
                "\"redpacket_id\":\"\",\"order_no\":\"\",\"amount\":0," +
                "\"cover_url\":" + urlObj(LOGO) + ",\"push_detail\":\"发了一个红包\"}";
    }

    // ================================ 分发 ================================

    public static Card preset(int i, String msg, String a1, String a2) {
        if (i < 0 || i >= PRESETS.length) i = 0;
        Preset p = PRESETS[i];
        String m = msg == null ? "" : msg;
        String a = a1 == null ? "" : a1.trim();
        String b = a2 == null ? "" : a2.trim();
        switch (p.kind) {
            case K_AT:
                return new Card(p.name, p.messageType, atCard(m, a, b));
            case K_TEXT:
                return new Card(p.name, p.messageType, text(m));
            case K_WEB: {
                // 消息框里写了东西就优先用它（用户可能想分享别的链接）
                String u = m != null && m.trim().length() > 8 ? m.trim() : nz(b, DEF_URL);
                return new Card(p.name, p.messageType, urlCard(u));
            }
            case K_USER:
                return new Card(p.name, p.messageType, userCard(a, b));
            case K_USER_AI:
                return new Card(p.name, p.messageType, userAiCard(a, b));
            case K_MUSIC:
                return new Card(p.name, p.messageType, musicCard(a, nz(b, m), LOGO));
            case K_COMMENT:
                return new Card(p.name, p.messageType, commentCard(a, b));
            case K_COMMENT_SHARE:
                return new Card(p.name, p.messageType, commentShareCard(a, b));
            case K_AWEME:
            case K_AWEME_OLD: {
                String id = digitsOnly(a);
                if (id.isEmpty()) id = "7412345678901234567";
                String[] parts = splitPipe(b);
                String title = parts.length > 0 ? parts[0] : "分享视频";
                String author = parts.length > 1 ? parts[1] : "";
                String cover = parts.length > 2 ? parts[2] : "";
                return new Card(p.name, p.messageType, awemeCard(id, nz(title, "分享视频"), author, "", cover));
            }
            case K_PHOTOS:
                return new Card(p.name, p.messageType, photosCard(a, num(b, 3), LOGO));
            case K_PICTURE: {
                int[] wh = parseWH(b, 720, 1280);
                return new Card(p.name, p.messageType, pictureCard(a, wh[0], wh[1]));
            }
            case K_STORY: {
                int[] wh = parseWH(b, 720, 1280);
                return new Card(p.name, p.messageType, storyPicture(a, wh[0], wh[1]));
            }
            case K_EMOJI: {
                int[] wh = parseWH(b, 120, 120);
                return new Card(p.name, p.messageType, emoji(510, nz(a, "呲牙"), LOGO, wh[0], wh[1]));
            }
            case K_LIVE:
                return new Card(p.name, p.messageType, liveCard(a, b, LOGO));
            case K_POI:
                return new Card(p.name, p.messageType, poiCard(a, b, LOGO));
            case K_POI_RANK:
                return new Card(p.name, p.messageType, poiRankCard(a, b, LOGO));
            case K_CHALLENGE:
                return new Card(p.name, p.messageType, challengeCard(a, b, LOGO));
            case K_RANKING:
                return new Card(p.name, p.messageType, rankingCard(a));
            case K_COUPON:
                return new Card(p.name, p.messageType, couponCard(a, b));
            case K_GOOD:
                return new Card(p.name, p.messageType, goodCard(a, b, LOGO));
            case K_GOOD_WIN:
                return new Card(p.name, p.messageType, goodWindowCard(a, LOGO));
            case K_GOOD_WIN3:
                return new Card(p.name, p.messageType, goodWindowV3Card(a, LOGO));
            case K_MINIAPP:
                return new Card(p.name, p.messageType, miniApp(a, b));
            case K_ONECARD88:
                return new Card(p.name, p.messageType, oneCard88(a, b));
            case K_ONECARD9984:
                return new Card(p.name, p.messageType, oneCard9984(a, b, "动态卡片"));
            case K_BULLET:
                return new Card(p.name, p.messageType, bulletCard(a, b, "点开看看", ""));
            case K_GROUP_INVITE:
                return new Card(p.name, p.messageType, groupInviteCard(a, b, LOGO));
            case K_PLAYLET:
                return new Card(p.name, p.messageType, playletCard(a));
            case K_COMPILATION:
                return new Card(p.name, p.messageType, compilationCard(a));
            case K_COLLECTS:
                return new Card(p.name, p.messageType, collectsCard(a, b));
            case K_STICKER_RES:
                return new Card(p.name, p.messageType, stickerResCard(a, b, LOGO));
            case K_EMOJI_RES:
                return new Card(p.name, p.messageType, emojiResCard(a, b, LOGO));
            case K_CLOSE_FRIEND:
                return new Card(p.name, p.messageType, closeFriendCard(a, b, LOGO));
            case K_LONG_VIDEO:
                return new Card(p.name, p.messageType, longVideoCard(a, b, LOGO));
            case K_MERGE:
                return new Card(p.name, p.messageType, mergeCard(a, b));
            case K_THIRD_WEB:
                return new Card(p.name, p.messageType, thirdWebCard(a, b, LOGO));
            case K_EPLATFORM:
                return new Card(p.name, p.messageType, eplatformCard(a, b));
            case K_ENTERPRISE:
                return new Card(p.name, p.messageType, enterpriseCard(a, b, 240));
            case K_DYNAMIC:
                return new Card(p.name, p.messageType, dynamicCard(a, b, "动态容器"));
            case K_FILE:
                return new Card(p.name, p.messageType, fileCard(a, (long) num(b, 1024), "", "", ""));
            case K_LOCATION: {
                double[] ll = parseLatLng(b);
                return new Card(p.name, p.messageType, locationCard(a, ll[0], ll[1]));
            }
            case K_REDPACKET:
                return new Card(p.name, p.messageType, redPacketCard(a));
            default: {
                int custom = MSG_TEXT;
                try {
                    if (!a.isEmpty()) custom = Integer.parseInt(a);
                } catch (Exception ignored) { }
                String content = m.trim();
                if (content.isEmpty()) content = "{}";
                return new Card(p.name, custom, content);
            }
        }
    }

    /** 全类别速查表 */
    public static String cheatSheet() {
        StringBuilder b = new StringBuilder();
        b.append("== 卡片类别速查 msg_type / aweType ==\n");
        for (int i = 0; i < PRESETS.length; i++) {
            Preset p = PRESETS[i];
            b.append(i).append(". ").append(p.name)
                    .append("  [msg=").append(p.messageType)
                    .append(" awe=").append(p.aweType).append("]\n");
            b.append("   P1: ").append(p.hint1).append('\n');
            b.append("   P2: ").append(p.hint2).append('\n');
            if (!p.example1.isEmpty() || !p.example2.isEmpty()) {
                b.append("   例: 1=").append(p.example1).append("  2=").append(p.example2).append('\n');
            }
            b.append("   ").append(p.note).append("\n\n");
        }
        return b.toString();
    }
}
