package com.douyin.im;

/*
 * 把一条消息的 content 认成「人看得懂的卡片」。
 *
 * 以前聊天页对非文字消息只有一个办法：Json.plainText 抠文字，抠不到就把
 * 原始 JSON 截 80 个字显示 —— 于是视频卡、图片卡、表情卡全变成了一串
 * `{"aweType":0,"awemeType":68,"content_name":"…"` 的乱码（用户 m02557 第 5 条）。
 *
 * 这里做的事：认类型 → 抠标题 → 抠作者 → 抠封面直链，聊天页拿这几个字段
 * 画成「封面 + 标题 + 作者」，原 JSON 只在长按菜单里看。
 */
public final class MsgCard {

    public static final int KIND_NONE = 0;
    public static final int KIND_VIDEO = 1;    // 抖音视频 / 图文作品
    public static final int KIND_IMAGE = 2;    // 聊天图片
    public static final int KIND_EMOJI = 3;    // 表情包
    public static final int KIND_LIVE = 4;     // 直播间
    public static final int KIND_MUSIC = 5;    // 音乐
    public static final int KIND_WEB = 6;      // 网页 / 小程序
    public static final int KIND_GOOD = 7;     // 商品
    public static final int KIND_OTHER = 8;    // 认不出来的卡片
    public static final int KIND_VOICE = 9;    // 语音消息
    public static final int KIND_USER = 10;    // 用户名片
    public static final int KIND_SYSTEM = 11;  // 系统消息
    public static final int KIND_FILE = 12;    // 文件
    public static final int KIND_REDPACKET = 13; // 红包
    public static final int KIND_LOCATION = 14;  // 位置

    public int kind = KIND_NONE;
    public String title = "";
    public String sub = "";
    public String img = "";
    /** 卡片角标上的类型字，例如「视频」「图片」「表情」。 */
    public String tag = "";

    /**
     * 原图直链（resource_url.origin_url_list[0]）。
     *
     * 和 {@link #img} 的区别：img 可能是 inline_pic 内嵌的缩略图 / 加密 CDN 链，
     * 而 origin 一定是「原图那张密文」，配合 {@link #skey} 解密后才是用户要的清晰图。
     * 详情页点开大图就走这条，取不到才退回 img。
     */
    public String origin = "";
    /** resource_url.skey：64 位 hex，AES-256-GCM 的密钥，见 ImgDec。 */
    public String skey = "";

    /**
     * 次优大图直链（resource_url.large_url_list[0]，或 medium 兜底）。
     *
     * 存在的理由：README 实测 origin 是 **HEIC**，而 HEIC 要靠系统解码器
     * （API 28+ 的 ImageDecoder）。有些 ROM 阉过 HEIF，origin 解出来是 null ——
     * 这时候如果退回 inline_pic，用户看到的还是 160×355 的缩略图，
     * 体感就是「点了大图还是糊的」。
     *
     * large 是 **WebP 461×1024**（同一把 skey 不同 IV，一样要解密），
     * 比缩略图清楚一个数量级，任何 Android 版本都能解。
     * 所以兜底顺序是：origin(HEIC) → large(WebP) → inline_pic。
     */
    public String large = "";

    /**
     * 最小尺寸（resource_url.thumb_url_list[0]）。
     *
     * 用途：origin(HEIC) 和 large(WebP) 都解不出来时的最后一档 ——
     * 它也是**密文**，但同样用 skey 解，解出来是 WebP 3290B / 约 160 像素。
     * 关键点：宁可解一张小的，也别去裸下这些 URL —— 裸下拿到的是密文，
     * 文件头认不出来，贴上去就是一块灰。
     */
    public String thumb = "";

    /** 语音消息：音频直链、解密 key、时长（毫秒）、转写文字。 */
    public String audio = "";
    public String audioSkey = "";
    public long durationMs = 0;
    public String transcript = "";

    public boolean isCard() {
        return kind != KIND_NONE;
    }

    /**
     * 有没有图可以显示。
     *
     * 加上加密原图那一路：用户这次贴的消息里 `inline_pic` 是空字符串、
     * `use_origin_image` 是 0，`img` 抠出来就是空的 —— 但 resource_url 里
     * origin/large 的直链和 skey 都在，图完全画得出来。
     * 旧判据只看 img，于是这种消息被当成「没图」，气泡只剩个空框。
     */
    public boolean hasImg() {
        if (img != null && (img.startsWith("http") || img.startsWith("data:image"))) return true;
        return canDecrypt();
    }

    public static MsgCard of(ImClient.Msg m) {
        if (m == null) return none();
        return of(m.content, m.messageType);
    }

    public static MsgCard of(String content, int messageType) {
        MsgCard c = new MsgCard();
        if (content == null) return c;
        String s = content.trim();
        if (s.isEmpty() || "{}".equals(s) || "[]".equals(s)) return c;
        // 撤回的空壳不当卡片，交给调用方走「撤回」分支
        if (s.contains("Recall Content Hided") || s.contains("recall_content")
                || s.contains("\"recalled\"")) {
            return c;
        }

        boolean isJson = s.charAt(0) == '{' || s.charAt(0) == '[';
        if (!isJson) return c;

        String awe = str(s, "aweType");
        int aweType = num(awe, -1);

        // ---- 语音（109/501/17/10900，或带 voice_wave / audio_content_type / ai_audio_text） ----
        boolean voiceMsg = messageType == 109 || messageType == 501 || messageType == 17
                || aweType == 10900 || aweType == 109 || aweType == 501;
        boolean voiceShape = !voiceMsg
                && (s.indexOf("\"voice_wave\"") >= 0
                    || s.indexOf("\"audio_content_type\"") >= 0
                    || s.indexOf("\"ai_audio_text\"") >= 0)
                && (s.indexOf("\"resource_url\"") >= 0 || s.indexOf("\"duration\"") >= 0);
        if (voiceMsg || voiceShape) {
            c.kind = KIND_VOICE;
            c.tag = "语音";
            long dur = 0;
            try { dur = Long.parseLong(str(s, "duration").trim()); } catch (Throwable ignored) { }
            if (dur > 0 && dur < 1000L) dur = dur * 1000L;   // 秒 → 毫秒兜底
            c.durationMs = dur;
            long sec = dur > 0 ? (dur + 500L) / 1000L : 0;
            c.title = sec > 0 ? ("语音 " + sec + " 秒") : "语音";
            c.sub = firstNonEmpty(str(s, "ai_audio_text"), str(s, "audio_text"));
            c.transcript = c.sub;
            java.util.List<String> us = urlsOfAny(s, "resource_url");
            if (us.isEmpty()) us = urlsOfAny(s, "url_list");
            if (!us.isEmpty()) c.audio = us.get(0);
            c.audioSkey = str(s, "skey");
            return c;
        }

        // ---- 用户名片 ----
        boolean userCard = messageType == 25
                || (messageType != 7
                    && (s.indexOf("\"secUID\"") >= 0 || s.indexOf("\"sec_uid\"") >= 0)
                    && s.indexOf("\"name\"") >= 0
                    && s.indexOf("\"itemId\"") < 0 && s.indexOf("\"item_id\"") < 0
                    && s.indexOf("\"awemeType\"") < 0);
        if (userCard) {
            String nm = firstNonEmpty(str(s, "name"), str(s, "nickname"));
            if (!nm.isEmpty()) {
                c.kind = KIND_USER;
                c.tag = "名片";
                c.title = nm;
                c.sub = firstNonEmpty(str(s, "desc"), str(s, "signature"));
                c.img = imageOf(s);
                return c;
            }
        }

        // ---- 系统消息 ----
        if (messageType == 1 || aweType == 193 || aweType == 9000
                || (messageType != 7 && s.indexOf("\"tips\"") >= 0 && s.indexOf("\"resource_url\"") < 0)) {
            c.kind = KIND_SYSTEM;
            c.tag = "系统";
            if (aweType == 9000) {
                c.title = firstNonEmpty(str(s, "title"), "一起看视频");
            } else {
                String tips = renderTips(s);
                c.title = tips.isEmpty() ? firstNonEmpty(str(s, "title"), str(s, "hint"), "系统消息") : tips;
            }
            return c;
        }

        // ---- 文件 / 红包 / 位置 ----
        if (messageType == 150 || (messageType != 7 && s.indexOf("\"file_name\"") >= 0
                && s.indexOf("\"file_size\"") >= 0)) {
            c.kind = KIND_FILE;
            c.tag = "文件";
            c.title = firstNonEmpty(str(s, "file_name"), str(s, "name"), "文件");
            c.sub = firstNonEmpty(str(s, "file_size"), str(s, "size"));
            return c;
        }
        if (messageType == 74 || (messageType != 7 && s.indexOf("\"red_packet\"") >= 0)) {
            c.kind = KIND_REDPACKET;
            c.tag = "红包";
            c.title = "红包";
            return c;
        }
        // 位置：必须真的是位置卡。富文本消息 richTextInfos[] 里每一项也带 "location":0，
        // 不能再只看 "location" 三个词，否则普通文字消息会被认成位置。
        boolean locationCard = messageType == 502
                || s.indexOf("\"poi_name\"") >= 0
                || (s.indexOf("\"latitude\"") >= 0 && s.indexOf("\"longitude\"") >= 0);
        if (locationCard) {
            c.kind = KIND_LOCATION;
            c.tag = "位置";
            c.title = firstNonEmpty(str(s, "poi_name"), str(s, "name"), "位置");
            c.sub = firstNonEmpty(str(s, "address"), str(s, "city"));
            return c;
        }

        /*
         * ---- 表情包 ----
         *
         * 这里原来写的是 `messageType == 5 || messageType == 8 || aweType == 5 || aweType == 8`，
         * 而 Cards.MSG_VIDEO 就是 8 —— 结果所有视频作品卡（aweType 800）全被当成表情，
         * 还去下了 content_thumb 那张 100x100 的作者头像（用户 m03102-1/4）。
         *
         * 表情真正的 msg_type：5 STICKER / 72 STICKER_RES / 112 EMOJI_RES；
         * 表情卡的 aweType 是 5101，不是 5；作品卡的 aweType 是 800。
         */
        boolean emojiMsg = messageType == 5 || messageType == 72 || messageType == 112;
        if (emojiMsg || aweType == 5101 || aweType == 11200) {
            c.kind = KIND_EMOJI;
            c.tag = "表情";
            c.title = firstNonEmpty(str(s, "display_name"), str(s, "name"));
            if (c.title.isEmpty()) c.title = "表情包";
            c.sub = "";
            c.img = imageOf(s);
            if (c.img.isEmpty()) c.img = urlOfAny(s, "static_url", "animate_url", "url", "image_url");
            return c;
        }

        /*
         * ---- 聊天图片 ----
         *
         * ⚠ 这里最要命的坑：**聊天图片的主类型就是 msg_type = 2**（Cards.MSG_IMAGE），
         * 而下面原来只写了 3 / 14 / 27 —— 唯独漏了 2。
         * 结果群里发的普通图片全掉到最后一档「卡片（类型 2）」，
         * 既拿不到 resource_url 也没有封面，这就是「看不到群里的图片」（m06048）。
         *
         * 明确是图片的几个 msg_type 全列上：
         *   2  MSG_IMAGE     普通聊天图片（最常见，群聊里几乎都是这个）
         *   3  MSG_STORY     旧版图片
         *   12 MSG_PICTURE   老版本 picture
         *   14 新版 IMAGE
         *   27 MSG_STORY     故事图
         *   77 MSG_PHOTOS    图集（多图）
         * aweType 2 / 800 / 2700 是老式图片卡的标记，一并认。
         */
        boolean imgMsg = messageType == 2 || messageType == 3 || messageType == 12
                || messageType == 14 || messageType == 27 || messageType == 77;
        /*
         * 两条兜底判据，都必须排除作品卡：
         *
         *   · resource_url：抖音作品有时也带这个字段；
         *   · aweType == 800：**awemeCard（视频作品卡）最外层就是 aweType 800**
         *     （见 Cards.awemeCard），无脑认 800 会把所有视频当图片 ——
         *     这和 m03102 那次「视频被识别成表情包」是同一类错误。
         *     真正的聊天图片 pictureCard 也是 800，但没有 itemId。
         *   · aweType == 2 / 2700（imageCard / storyPicture）无 itemId，安全。
         */
        boolean hasAwemeId = s.indexOf("\"itemId\"") >= 0 || s.indexOf("\"item_id\"") >= 0;
        boolean hasResUrl = s.indexOf("\"resource_url\"") >= 0 && !hasAwemeId;
        boolean plainPicture = (aweType == 2 || aweType == 2700 || aweType == 800) && !hasAwemeId;
        if (imgMsg || plainPicture || hasResUrl) {
            c.kind = KIND_IMAGE;
            c.tag = messageType == 77 ? "图集" : "图片";
            c.title = c.tag;
            int w = num(str(s, "cover_width"), 0);
            int h = num(str(s, "cover_height"), 0);
            if (w > 0 && h > 0) c.title = c.tag + " " + w + " × " + h;
            int cnt = num(str(s, "image_count"), 0);
            if (cnt > 1) c.title = c.title + "（" + cnt + " 张）";
            c.img = imageOf(s);
            // 有些老卡把直链直接写在 resource_url / image_url 里
            if (c.img.isEmpty()) c.img = urlOfAny(s, "resource_url", "url", "image_url", "origin_url");
            fillEncrypted(c, s);
            return c;
        }

        /*
         * ---- 抖音作品（视频 / 图文 / 含模板锚点的作品） ----
         *
         * 这一段必须排在「音乐」「直播」前面。
         *
         * 用户 m03594-1 的视频卡里有个 `anchor_info` 对象，里面带
         * `"music_id":"7707220628521617427"`（拍同款模板的配乐 id），
         * 而下面原来的音乐判定是「content 里出现 music_id 就是音乐卡」——
         * 于是所有带模板锚点的视频都被认成音乐卡，封面还用了音乐的抠法。
         * 作品卡的特征字段（awemeType / itemId / content_title / content_name）
         * 才是权威判据，先认它。
         */
        boolean looksAweme = s.indexOf("\"awemeType\"") >= 0
                || s.indexOf("\"itemId\"") >= 0
                || s.indexOf("\"item_id\"") >= 0
                || s.indexOf("\"content_title\"") >= 0
                || s.indexOf("\"content_name\"") >= 0;
        if (looksAweme) {
            int awemeType = num(str(s, "awemeType"), 0);
            int imgCount = num(str(s, "image_count"), 0);
            c.kind = KIND_VIDEO;
            if (awemeType == 68 || imgCount > 0) {
                c.tag = "图文";
            } else {
                c.tag = "视频";
            }
            c.title = firstNonEmpty(
                    str(s, "content_title"),
                    str(s, "title"),
                    str(s, "desc"),
                    str(s, "content_name"));
            c.sub = firstNonEmpty(
                    str(s, "content_name"),
                    str(s, "author"),
                    str(s, "nickname"));
            if (c.title.isEmpty() && c.sub.isEmpty()) c.title = c.tag;
            // 标题和作者撞了（有些卡两个字段写同一个值）就别重复显示
            if (c.title.equals(c.sub)) c.sub = "";
            c.img = coverOf(s);
            return c;
        }

        /*
         * ---- 图床兜底：content 里有图床直链就按图片画 ----
         *
         * 服务端下发的图片消息并不总是带干净的 aweType / resource_url：
         * 有的把图塞在 url_list 里、有的整条是富文本（message_type 给的是 7），
         * 于是上面几条判据全部落空，MsgCard 返回 none，气泡就把 JSON 前 80 个字
         * 当正文显示出来了（用户 m08418：图明明缓存了，外面却是 JSON）。
         *
         * 判据：出现图片 CDN 域名，或者 inline_pic / data:image 这种内嵌图。
         *
         * ⚠ 位置必须排在 looksAweme 之后 —— 作品卡的 cover_url 同样是
         *   douyinpic.com 域名，先认作品才不会把视频当图片
         *   （和 m03102 / m06048 是同一类顺序错误）。
         */
        boolean looksPicture = s.indexOf("douyinpic.com") >= 0
                || s.indexOf("douyinstatic.com") >= 0
                || s.indexOf("tos-cn-") >= 0
                || s.indexOf("inline_pic") >= 0
                || s.indexOf("data:image") >= 0;
        if (looksPicture) {
            String u = imageOf(s);
            if (u.isEmpty()) {
                u = urlOfAny(s, "resource_url", "url", "image_url", "origin_url",
                        "static_url", "url_list", "cover_url");
            }
            /*
             * 抠不到直链也照样画成图片卡（只是没图）。
             *
             * 以前这里 return c（none），气泡就退到 brief(raw) 把 JSON 前 80 字
             * 当正文显示 —— 用户 m08542-1 图一里那条绿色气泡就是这种。
             * 明明知道它是图片，露一段 `=im_103&se=false&sc=image&biz_tag=...`
             * 的乱码比显示一个空图框更糟。直链后面 MediaCache 会再试，
             * 缓存里有图就会自己贴上来。
             */
            c.kind = KIND_IMAGE;
            c.tag = "图片";
            c.title = c.tag;
            int w = num(str(s, "cover_width"), 0);
            int h = num(str(s, "cover_height"), 0);
            if (w > 0 && h > 0) c.title = c.tag + " " + w + " × " + h;
            int cnt = num(str(s, "image_count"), 0);
            if (cnt > 1) c.title = c.title + "（" + cnt + " 张）";
            if (u.isEmpty()) c.title = c.title + "（直链还没拿到）";
            c.img = u;
            fillEncrypted(c, s);
            return c;
        }

        // ---- 直播间 ----
        if (aweType == 21 || s.indexOf("\"room_id\"") >= 0) {
            c.kind = KIND_LIVE;
            c.tag = "直播";
            c.title = firstNonEmpty(str(s, "title"), str(s, "owner_name"), str(s, "nickname"));
            if (c.title.isEmpty()) c.title = "直播间";
            c.sub = firstNonEmpty(str(s, "owner_name"), str(s, "nickname"));
            c.img = coverOf(s);
            return c;
        }

        // ---- 音乐 ----
        /*
         * 只认真正的音乐分享卡：aweType 22，或顶层有 music 对象。
         * 光看 "music_id" 会把带「拍同款」锚点的视频也吃进来（见上面那段注释）。
         */
        if (aweType == 22 || s.indexOf("\"music\":{") >= 0 || s.indexOf("\"music_title\"") >= 0) {
            c.kind = KIND_MUSIC;
            c.tag = "音乐";
            c.title = firstNonEmpty(str(s, "name"), str(s, "title"), str(s, "music_title"));
            if (c.title.isEmpty()) c.title = "音乐";
            c.sub = str(s, "author");
            c.img = coverOf(s);
            return c;
        }

        // ---- 商品 ----
        if (aweType == 92 || aweType == 41 || s.indexOf("\"product_id\"") >= 0) {
            c.kind = KIND_GOOD;
            c.tag = "商品";
            c.title = firstNonEmpty(str(s, "title"), str(s, "name"), str(s, "desc"));
            if (c.title.isEmpty()) c.title = "商品";
            c.img = coverOf(s);
            return c;
        }

        // ---- 网页 / 小程序 / 其它链接卡 ----
        if (s.indexOf("\"link_url\"") >= 0 || s.indexOf("\"schema\"") >= 0
                || s.indexOf("\"web_url\"") >= 0) {
            c.kind = KIND_WEB;
            c.tag = "链接";
            c.title = firstNonEmpty(str(s, "title"), str(s, "desc"), str(s, "name"));
            if (c.title.isEmpty()) c.title = "链接卡片";
            c.sub = firstNonEmpty(str(s, "desc"), str(s, "sub_title"));
            if (c.title.equals(c.sub)) c.sub = "";
            c.img = coverOf(s);
            return c;
        }

        // ---- 认不出来的卡片：只要不是纯文字卡，就当卡片处理 ----
        if (messageType != 7 && messageType != 0) {
            c.kind = KIND_OTHER;
            c.tag = "卡片";
            c.title = "卡片（类型 " + messageType + "）";
            return c;
        }

        return c;
    }

    private static MsgCard none() {
        return new MsgCard();
    }

    /**
     * 把「加密原图」那一路抠出来：resource_url.origin_url_list[0] + skey。
     *
     * 为什么要跟 img 分开（README-img-decrypt 的三条结论）：
     *   · img 现在多半是 inline_pic 内嵌的缩略图 —— 能看，但只有 160×355；
     *   · 原图 URL 拿下来是**密文**（application/octet-stream，首字节 1d5b9dfb…），
     *     必须先 AES-256-GCM 解，密钥就是同一棵树里的 skey；
     *   · 解密后 origin 是 **HEIC**，large/medium/thumb 是 WebP。
     *
     * 所以这里只负责「把钥匙和门牌号交出去」，真解密在 ImgDec / MediaCache 里做。
     * 只认 origin_url_list —— 用户要的是原图，thumb 那条 MediaCache 已经走了。
     */
    static void fillEncrypted(MsgCard c, String s) {
        if (c == null || s == null) return;
        String sk = str(s, "skey");
        if (sk == null || sk.isEmpty()) return;
        String o = firstOf(s, "origin_url_list");
        String lg = firstOf(s, "large_url_list");
        if (lg.isEmpty()) lg = firstOf(s, "medium_url_list");
        String th = firstOf(s, "thumb_url_list");
        if (o.isEmpty() && lg.isEmpty() && th.isEmpty()) return;
        c.skey = sk.trim();
        c.origin = o;
        c.large = lg;
        c.thumb = th;
        /*
         * 把「密文直链」从 img 里摘掉。
         *
         * 这条消息的 inline_pic 是空字符串，于是 imageOf() 走到
         * scanHttpImage()，捞到的第一条 http 就是 large_url_list 里那条**密文**
         * 地址 —— 拿它当兜底图，into() 下完认不出文件头、直接删文件，
         * 用户看到的就是一个空框。既然有 skey，兜底也该走解密，
         * 所以这里把跟 oid 对得上的密文地址清空，让兜底链只走
         * origin → large → thumb（三档都用 skey 解）。
         */
        if (c.img != null && !c.img.isEmpty() && isEncryptedUrlOf(c.img, s)) {
            c.img = "";
        }
    }

    /** 取某个 `xxx_url_list` 数组的第一个直链（EncryptUrlModel 那几个键都是这个形状）。 */
    private static String firstOf(String s, String key) {
        java.util.List<String> us = urlsOfAny(s, key);
        return us.isEmpty() ? "" : us.get(0);
    }

    /**
     * 这条消息有没有「值得解密」的原图。
     *
     * 加密原图和普通直链的判定不一样：加密的 URL 带 `~tplv-x-get:` 模板名
     * 或者走 tos-cn 的 uploadv2 路径，而普通聊天图是 `sc=image` 的签名链。
     * 不过硬分这两类容易错判，所以只要 skey 是 hex 就当需要解密 —— 
     * skey 不是 hex 的时候 ImgDec 那边会原样返回，也不会把好图弄坏。
     */
    public boolean canDecrypt() {
        boolean hasUrl = (origin != null && origin.startsWith("http"))
                || (large != null && large.startsWith("http"));
        return hasUrl && ImgDec.isHex(skey);
    }

    /**
     * 解密候选链，按清晰度从高到低：
     *   origin(HEIC, 原尺寸) → large(WebP 461×1024) → medium/thumb(WebP 小图)
     *
     * 为什么给一串而不是一个：这三档的**格式不一样**（README 第四节实测表），
     * origin 是 HEIC，要靠 API 28+ 的 HEIF 解码器。ROM 阉过 HEIF 时
     * origin 能解密但解不成位图，这时候必须顺着往下试，
     * 不能直接退回 inline_pic（那张更糊，而且这条消息里 inline_pic 本来就是空的）。
     */
    public String[] encryptedChain() {
        java.util.List<String> out = new java.util.ArrayList<>();
        for (String u : new String[]{origin, large, thumb}) {
            if (u != null && u.startsWith("http") && !out.contains(u)) out.add(u);
        }
        return out.toArray(new String[0]);
    }

    /** 该先解哪张：有 origin 就 origin，没有就用 large。 */
    public String bestEncrypted() {
        if (origin != null && origin.startsWith("http")) return origin;
        return large == null ? "" : large;
    }

    /**
     * 这条 URL 是不是 EncryptUrlModel 里的密文地址。
     *
     * 判据用 oid：密文 URL 的路径里一定带 `uploadv2_xxx` / oid 的最后一段，
     * 而且带 `~tplv-x-get:` 这个模板名。普通聊天图的签名链没有这个模板。
     */
    private static boolean isEncryptedUrlOf(String url, String content) {
        if (url == null || url.isEmpty()) return false;
        String oid = str(content, "oid");
        if (!oid.isEmpty()) {
            int slash = oid.lastIndexOf('/');
            String tail = slash >= 0 ? oid.substring(slash + 1) : oid;
            if (!tail.isEmpty() && url.contains(tail)) return true;
        }
        return url.contains("~tplv-x-get:");
    }

    // ------------------------------------------------------------ 抠字段

    /** 取第一个 key 的字符串值（只认同一层的，够用）。 */
    static String str(String s, String key) {
        if (s == null || key == null) return "";
        String pat = "\"" + key + "\"";
        int i = s.indexOf(pat);
        if (i < 0) return "";
        int c = s.indexOf(':', i + pat.length());
        if (c < 0) return "";
        int p = c + 1;
        while (p < s.length() && Character.isWhitespace(s.charAt(p))) p++;
        if (p >= s.length()) return "";
        char q = s.charAt(p);
        if (q == '"') {
            int e = p + 1;
            StringBuilder sb = new StringBuilder();
            while (e < s.length()) {
                char ch = s.charAt(e);
                if (ch == '\\' && e + 1 < s.length()) {
                    char nx = s.charAt(e + 1);
                    if (nx == 'n') sb.append('\n');
                    else if (nx == 't') sb.append('\t');
                    else if (nx == '"') sb.append('"');
                    else if (nx == '\\') sb.append('\\');
                    else if (nx == '/') sb.append('/');
                    else if (nx == 'u' && e + 5 < s.length()) {
                        try {
                            sb.append((char) Integer.parseInt(s.substring(e + 2, e + 6), 16));
                            e += 6;
                            continue;
                        } catch (Exception ignored) {
                            sb.append(nx);
                        }
                    } else sb.append(nx);
                    e += 2;
                    continue;
                }
                if (ch == '"') break;
                sb.append(ch);
                e++;
            }
            return sb.toString().trim();
        }
        if (q == '{' || q == '[') return "";
        int e = p;
        while (e < s.length() && ",}]".indexOf(s.charAt(e)) < 0) e++;
        return s.substring(p, e).trim();
    }

    private static int num(String v, int def) {
        if (v == null || v.isEmpty()) return def;
        try {
            return Integer.parseInt(v.trim());
        } catch (Exception ignored) {
            return def;
        }
    }

    private static String firstNonEmpty(String... vs) {
        for (String v : vs) {
            if (v != null && !v.trim().isEmpty() && !"null".equals(v)) return v.trim();
        }
        return "";
    }

    /** 图片直链：resource_url / url_list。 */
    static String imageOf(String s) {
        /*
         * ⚠ 顺序很关键：**先 inline_pic，再 CDN 直链**。
         *
         * 上一版这里开头就是 `AutoReply.imageUrlOf(s)` 命中即返回 —— 那条
         * 拿到的正是 EncryptUrlModel 的加密 CDN 链接，于是永远走不到内嵌图，
         * 图框一直是灰的（用户 m08664「还是灰色的」）。代码和注释写反了，
         * 这次把开头那两行删掉，让下面的顺序真正生效。
         *
         * 用户 m08664 那条 aweType=2702 / from_gallery=1 的消息，resource_url
         * 里给的是 `EncryptUrlModel`（smali32/.../chat/media/EncryptUrlModel.smali，
         * 字段 large_url_list / medium_url_list / origin_url_list / thumb_url_list / skey）——
         * 类名就写着 Encrypt。实测三条 URL 全部返回 200 但
         * `Content-Type: application/octet-stream`、首字节 `1d5b9dfb…`、
         * 熵 1.0，**没有任何图片文件头**（RIFF/JPEG/PNG 全不匹配）——
         * 拿下来是密文。
         *
         * 同一棵 JSON 里的 inline_pic 反而是**明文 WebP**：
         * base64 出 `RIFF....WEBP`，VP8 chunk 160x355（PIL 解过，能出图）。
         * 缩略图也比灰框强。
         *
         * CDN 那条留作兜底：普通聊天图片（不走 EncryptUrlModel）的 URL 能直下。
         */
        String inl = AutoReply.imageOf(s);
        if (inl != null && inl.startsWith("data:image")) return inl;
        String hit = scanHttpImage(s);
        if (!hit.isEmpty()) return hit;
        return "";
    }

    /**
     * 全文扫 http 直链，返回第一个像图片的。
     *
     * 用户 m08619-2 贴的那条 content 暴露了两个必须处理的坑：
     *
     * ① 键名不是 `url_list`，而是 `large_url_list` / `origin_url_list` /
     *    `thumb_url_list` / `medium_url_list` —— 所有按 `"url_list"`（带前引号）
     *    去找的解析器一律落空。
     * ② URL 里的 `&` 全写成 `\u0026`。上一版扫到反斜杠就当 URL 结束，
     *    于是截出 `…?lk3s=9698d6d2`，把 `x-expires` / `x-signature` 全丢了，
     *    CDN 必然 403 —— 图框一直是灰的，正是这个原因。
     *
     * 所以先把转义还原、再做扫描，扫描时不再把反斜杠当分隔符。
     */
    private static String scanHttpImage(String s) {
        if (s == null || s.isEmpty()) return "";
        String t = unescape(s);
        int p = 0;
        while (true) {
            int i = t.indexOf("http", p);
            if (i < 0) return "";
            int j = i;
            while (j < t.length()) {
                char ch = t.charAt(j);
                if (ch == ' ' || ch == '"' || ch == '\'' || ch == ','
                        || ch == ']' || ch == '}' || ch == ')' || ch == '\\'
                        || ch == '\n' || ch == '\r' || ch == '\t') {
                    break;
                }
                j++;
            }
            String u = t.substring(i, j).trim();
            p = j > i ? j : i + 4;
            if (!u.startsWith("http")) continue;
            // 作者头像是 100x100 的小图，绝不能用（m03102 踩过）
            if (u.contains("avatar")) continue;
            if (u.contains("douyinpic.com") || u.contains("douyinstatic.com")
                    || u.contains("tos-cn-") || u.contains("amemv.com")
                    || u.contains("snssdk.com")) {
                return u;
            }
        }
    }

    /** 把 JSON 里那几种转义还原成原字符（`&` 尤其关键，签名参数靠它分隔）。 */
    private static String unescape(String s) {
        if (s == null) return "";
        return s.replace("\\u0026", "&")
                .replace("\\u003d", "=")
                .replace("\\u002F", "/")
                .replace("\\/", "/");
    }

    /**
     * 封面直链。
     *
     * ⚠ 绝对不要用 content_thumb —— 那是**作者头像**，不是封面。
     * 实测 content_thumb.url_list[0] 的 uri 含 `aweme-avatar/`、query 带 `sc=avatar`，
     * 尺寸只有 100x100，改成 720x720 还是同一张头像（用户 m03102-4/7 就是踩了这个）。
     *
     * 优先级照 media_dl.py 的 pick_cover_url()：
     *   cover_url 里挑不带 ~tplv 的 /obj/ 原图（比模板图大 30%）
     *   → cover_url 任意一张
     *   → mask_url（有的卡才有）
     *   → poster / dynamic_cover / cover / thumb_url / static_url（兜底）
     */
    static String coverOf(String s) {
        if (s == null) return "";
        java.util.List<String> covers = urlsOfAny(s, "cover_url");
        for (String u : covers) {
            if (u.contains("/obj/") && !u.contains("~tplv")) return u;
        }
        if (!covers.isEmpty()) return covers.get(0);
        for (String k : new String[]{"mask_url", "poster", "cover_url_v2",
                "dynamic_cover", "origin_cover", "cover", "thumb_url", "static_url"}) {
            String u = urlOfAny(s, k);
            if (!u.isEmpty()) return u;
        }
        return "";
    }

    /**
     * 取某个 key 下的一批直链。
     *
     * ⚠ 这个函数必须同时认**两种形状**，踩过一次坑（本次反馈「还是缩略图」的根因）：
     *
     *   ① 嵌套对象（作品卡那种）
     *        "cover_url": { "url_list": ["https://..."] }
     *
     *   ② 直接是字符串数组（EncryptUrlModel，也就是加密原图）
     *        "origin_url_list": ["https://...?~tplv-x-get:.image?..."]
     *        "large_url_list":  ["..."]
     *
     * 旧版只按 ① 去找 `"url_list"` 这个子键，于是 ② 那种一把就落空 →
     * fillEncrypted 拿不到 origin → canDecrypt() 永远 false → 界面一路退回
     * inline_pic 那张 160×355 的缩略图。README 第二节的字段表写得很清楚：
     * origin/large/medium/thumb 四个 `*_url_list` 就是裸数组，不是对象。
     *
     * 所以现在：先看 key 后面跟的是 `[` 还是 `{`。
     *   `[` → 直接读这个数组；
     *   `{` → 在对象里找 url_list 子键，再读它的数组。
     */
    private static java.util.List<String> urlsOfAny(String s, String key) {
        java.util.List<String> out = new java.util.ArrayList<>();
        if (s == null || key == null) return out;
        String pat = "\"" + key + "\"";
        int i = s.indexOf(pat);
        if (i < 0) return out;
        int c = s.indexOf(':', i + pat.length());
        if (c < 0) return out;
        int p = c + 1;
        while (p < s.length() && Character.isWhitespace(s.charAt(p))) p++;
        if (p >= s.length()) return out;

        int arrStart = -1;
        if (s.charAt(p) == '[') {
            arrStart = p;                       // 形状 ②：裸数组
        } else if (s.charAt(p) == '{') {
            // 形状 ①：对象里再找 url_list
            int objEnd = matchBracket(s, p, '{', '}');
            if (objEnd < 0) return out;
            int j = s.indexOf("\"url_list\"", p);
            if (j < 0 || j > objEnd) return out;
            int q = s.indexOf(':', j);
            if (q < 0) return out;
            int a = q + 1;
            while (a < s.length() && Character.isWhitespace(s.charAt(a))) a++;
            if (a >= s.length() || s.charAt(a) != '[') return out;
            arrStart = a;
        } else if (s.charAt(p) == '"') {
            // 极少数卡直接把单个 URL 写成字符串
            int q1 = p, q2 = s.indexOf('"', p + 1);
            if (q2 > q1) {
                String u = clean(s.substring(q1 + 1, q2));
                if (u.startsWith("http")) out.add(u);
            }
            return out;
        }
        if (arrStart < 0) return out;

        int arrEnd = matchBracket(s, arrStart, '[', ']');
        if (arrEnd < 0) arrEnd = Math.min(s.length(), arrStart + 4000);
        String arr = s.substring(arrStart + 1, arrEnd);
        int k = 0;
        while (true) {
            int q1 = arr.indexOf('"', k);
            if (q1 < 0) break;
            int q2 = arr.indexOf('"', q1 + 1);
            if (q2 < 0) break;
            String u = clean(arr.substring(q1 + 1, q2));
            if (u.startsWith("http")) out.add(u);
            k = q2 + 1;
        }
        return out;
    }

    /**
     * 从 open 位置找配对的右括号，返回下标（找不到 -1）。
     *
     * 要跳过字符串字面量里的括号 —— 抖音的签名 URL 里经常带 `[` `]`
     * （比如 `x-signature=...` 的 base64 变体），不跳就会提前截断，
     * 拿到的 URL 后半段全丢，CDN 必然 403。
     */
    private static int matchBracket(String s, int open, char l, char r) {
        int depth = 0;
        boolean inStr = false;
        for (int i = open; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (inStr) {
                if (ch == '\\') { i++; continue; }
                if (ch == '"') inStr = false;
                continue;
            }
            if (ch == '"') { inStr = true; continue; }
            if (ch == l) depth++;
            else if (ch == r) {
                depth--;
                if (depth == 0) return i;
            }
        }
        return -1;
    }

    /**
     * 在某个 key 之后找第一个直链。
     *
     * 直接复用 {@link #urlsOfAny}，不再自己写一套扫描 ——
     * 两套扫描逻辑就是这个 bug 的来源：urlsOfAny 只认嵌套对象，
     * urlOfAny 自己又认字符串，改一边忘一边就出现「有的卡能取、加密图取不到」。
     * 现在只留一条路径，形状判断全在 urlsOfAny 里。
     */
    private static String urlOfAny(String s, String... keys) {
        if (s == null) return "";
        for (String k : keys) {
            java.util.List<String> us = urlsOfAny(s, k);
            for (String u : us) {
                if (u.startsWith("http") || u.startsWith("data:image")) return u;
            }
        }
        return "";
    }


    /** 把系统消息 tips 里的 {{n}} 按 template 的名字组替换掉。 */
    static String renderTips(String s) {
        String out = firstNonEmpty(str(s, "tips"), str(s, "hint"), str(s, "title"));
        if (out.isEmpty()) return "";
        int from = 0;
        while (true) {
            int k = out.indexOf("{{", from);
            if (k < 0) break;
            int e = out.indexOf("}}", k);
            if (e < 0) break;
            String key = out.substring(k + 2, e).trim();
            String name = "";
            String kp = "\"key\":";
            int p = s.indexOf(kp);
            while (p >= 0) {
                int q = p + kp.length();
                while (q < s.length() && Character.isWhitespace(s.charAt(q))) q++;
                int v = q;
                while (v < s.length() && Character.isDigit(s.charAt(v))) v++;
                if (v > q && key.equals(s.substring(q, v))) {
                    int np = s.indexOf("\"name\"", v);
                    if (np >= 0) {
                        int colon = s.indexOf(':', np);
                        int q1 = s.indexOf('"', colon + 1);
                        if (q1 >= 0) {
                            StringBuilder nm = new StringBuilder();
                            boolean esc = false;
                            for (int x = q1 + 1; x < s.length(); x++) {
                                char ch = s.charAt(x);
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
                p = s.indexOf(kp, p + kp.length());
            }
            out = out.substring(0, k) + name + out.substring(e + 2);
            from = k + name.length();
        }
        return out.replaceAll("\\{\\{\\d+\\}\\}", "").trim();
    }

    private static String clean(String u) {
        if (u == null) return "";
        return u.replace("\\/", "/")
                .replace("\\u0026", "&")
                .replace("\\u003d", "=")
                .replace("\\u002F", "/")
                .trim();
    }
}
