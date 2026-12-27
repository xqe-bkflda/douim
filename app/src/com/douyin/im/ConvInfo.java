package com.douyin.im;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/**
 * 会话信息面板（用户 2026-11 第 2 条）。
 *
 * 以前长按一个会话弹的是「打开 / 复制 uid / 复制 cid …」一串操作项，
 * 得一项项点，还看不到全貌。现在直接摊开成一张资料卡：
 * 每一行「字段名 值」，**长按那一行就把值复制走**（不用先进菜单）。
 *
 * 私聊：昵称 / uid / 归属地 / 抖音号 / 注册时间 / 添加时间 / conversation_id
 * 群聊：群名 / conversation_id / short_id / sec_uid / 群主 / 建群时间 / 入群时间
 * 底部按钮：私聊「拉黑」「复制全部」；群聊「退群」「复制全部」。
 *
 * 数据都尽量走已有缓存（cv 里已经是拉过的），归地和注册时间才额外请求
 * ProfileApi.peerInfo —— 那个接口有严格限流（约 8~10 次后 status_code 8），
 * 所以只在打开面板时问一次，拿不到就整行不显示（用户明确说过「没有就不显示」）。
 */
final class ConvInfo {

    private ConvInfo() { }

    /** 本类没有 Activity 引用，借主线程 Handler 回 UI。 */
    private static void ui(final Runnable r) {
        new android.os.Handler(android.os.Looper.getMainLooper()).post(r);
    }

    /** 一行「字段名 / 值」。值可以为空 —— 空行直接不加入面板。 */
    private static final class Field {
        final String label;
        final String value;
        Field(String l, String v) {
            label = l;
            value = v == null ? "" : v.trim();
        }
        boolean ok() { return !value.isEmpty(); }
    }

    static void show(final Context ctx, final ImClient.Conv cv,
                     final Runnable afterLeave) {
        if (ctx == null || cv == null) return;
        final String cid = cv.conversationId == null ? "" : cv.conversationId;
        final String nm = PageChats.displayName(cv);
        final int type = cv.type;

        Glass.Sheet sheet = Glass.sheet(ctx, type == 2 ? "群聊资料" : "对话资料");

        // 面板主体滚起来，字段多的时候不至于顶到屏幕外
        ScrollView sc = new ScrollView(ctx);
        sc.setVerticalScrollBarEnabled(false);
        final LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);
        sc.addView(col, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));

        // 先把能立刻拿到的填进去（同时把「值」控件按字段名建索引）
        final java.util.Map<String, TextView> rowOf = new java.util.HashMap<String, TextView>();
        java.util.List<Field> fields = new java.util.ArrayList<Field>();
        if (type == 2) buildGroup(cv, nm, fields);
        else buildSingle(cv, nm, fields);
        fill(ctx, col, fields, rowOf);

        // 私聊：再异步补「归属地 + 注册时间」（App 侧接口，profile/other）
        // 群聊：异步补 core_info（群主 / 建群时间 / sec_uid 只有 cmd 901 才有）
        final TextView loading = Ui.tv(ctx);
        if (type == 2) {
            loading.setText("正在查群的详细资料…");
            loading.setTextSize(11);
            loading.setTextColor(Ui.INK_FAINT);
            loading.setPadding(0, Ui.dp(ctx, 8), 0, 0);
            col.addView(loading);
        } else {
            loading.setText("正在查归属地…");
            loading.setTextSize(11);
            loading.setTextColor(Ui.INK_FAINT);
            loading.setPadding(0, Ui.dp(ctx, 8), 0, 0);
            col.addView(loading);
        }

        sheet.view(sc);

        // 底部按钮
        final String[] all = new String[]{""};
        if (type == 2) {
            sheet.negative("复制全部", new View.OnClickListener() {
                public void onClick(View v) {
                    copy(ctx, all[0], "已复制这个群的全部信息");
                }
            });
            sheet.neutral("导出聊天", new View.OnClickListener() {
                public void onClick(View v) { exportConvChat(ctx, cv); }
            });
            sheet.positive("退群", new View.OnClickListener() {
                public void onClick(View v) {
                    confirmLeave(ctx, cv, afterLeave);
                }
            });
        } else {
            sheet.negative("复制全部", new View.OnClickListener() {
                public void onClick(View v) {
                    copy(ctx, all[0], "已复制这个对话的全部信息");
                }
            });
            sheet.neutral("导出聊天", new View.OnClickListener() {
                public void onClick(View v) { exportConvChat(ctx, cv); }
            });
            /*
             * 第 3 条：把「拉黑」改成「隐藏」。
             *
             * 之前点它是真拉黑（走 /aweme/v1/im/set/chat_block/）——
             * 那是**服务端行为**：对方再发消息你收不到，等于永久断了这条线，
             * 而且拉黑容易被人发现（对方发不出去会起疑）。
             *
             * 用户要的只是「别在我聊天列表里看见这个人」，不取关、不拉黑、
             * 服务端完全不知情。所以现在纯本地：往 hidden 名单里加一条，
             * 立刻从列表里摘掉，一个请求都不发。想恢复去设置里清空这个名字单。
             */
            sheet.positive("隐藏", new View.OnClickListener() {
                public void onClick(View v) {
                    int n = AppState.hideConv(cv.conversationId);
                    LogStore.add("Setting: [隐藏会话] " + PageChats.displayName(cv));
                    Toast.makeText(ctx, "已隐藏，不再显示在聊天页（共 " + n + " 个）",
                            Toast.LENGTH_SHORT).show();
                    if (afterLeave != null) afterLeave.run();
                }
            });
        }
        sheet.show();

        if (type == 2) {
            /*
             * 群的 core_info 在长按这一刻通常是空的 —— 会话列表那条路
             * 只解析了 ConversationCoreInfo.name，没解析 12/18/30。
             * 这里补一次 cmd 901，回来把「群主 / 群创建时间 / sec_uid」就地填上。
             */
            new Thread(new Runnable() {
                public void run() {
                    try {
                        ImClient c = AppState.client;
                        if (c != null) {
                            c.fillCoreInfo(cv);
                            /*
                             * core_info 的 owner 字段号不可靠（m02557-11：
                             * 用户自己建的群显示成别人当群主）。长按打开资料卡
                             * 这一刻正好可以打一次 participants_list，
                             * 用每个成员的 role 反推真群主。
                             */
                            c.resolveOwner(cv);
                        }
                    } catch (Throwable ignored) { }
                    ui(new Runnable() {
                        public void run() {
                            col.removeView(loading);
                            // sec_uid 优先 cv.secUid（与发包页 detail() 同源），
                            // secConvId 只是兜底（多数群服务端不下发）
                            String secShown = cv.secUid == null ? "" : cv.secUid;
                            if (secShown.isEmpty()) secShown = cv.secConvId == null ? "" : cv.secConvId;
                            fillRow(rowOf, "sec_uid", secShown.isEmpty() ? "（这个群没有）" : secShown);
                            String owner = cv.ownerName;
                            if ((owner == null || owner.isEmpty()) && cv.ownerUid > 0) {
                                owner = AppState.nameOf(String.valueOf(cv.ownerUid));
                            }
                            if (owner == null || owner.isEmpty() || owner.startsWith("uid ")) {
                                owner = cv.ownerUid > 0 ? "uid " + cv.ownerUid : "（拿不到）";
                            }
                            fillRow(rowOf, "群主", owner);
                            fillRow(rowOf, "群创建时间",
                                    cv.createTime > 0 ? MainActivity.fmtDay(cv.createTime) : "（拿不到）");
                            if (cv.groupName != null && !cv.groupName.isEmpty()) {
                                fillRow(rowOf, "群昵称", cv.groupName);
                            }
                            refreshAllText(col, all);
                        }
                    });
                }
            }).start();
        }
        if (type != 2) {
            final long peer = cv.toUserId;
            final String sec = cv.secUid == null ? "" : cv.secUid;
            new Thread(new Runnable() {
                public void run() {
                    final ProfileApi.PeerInfo p = ProfileApi.peerInfo(peer, sec, AppState.cookie);
                    ui(new Runnable() {
                        public void run() {
                            col.removeView(loading);
                            java.util.List<Field> extra = new java.util.ArrayList<Field>();
                            /*
                             * 归属地优先二级（省·市）：README8 说 ip_location_v2 才是
                             * 「省·市」，ip_location 只有省。二级拿不到才退回。
                             */
                            String region = p.ipLocationV2;
                            if (region == null || region.isEmpty()) region = p.ipLocation;
                            if (region == null || region.isEmpty()) region = ProfileApi.regionName(p.region);
                            TextView rr = rowOf.get("IP 归属地");
                            if (rr != null) rr.setText(region == null || region.isEmpty() ? "（拿不到）" : region);
                            TextView rt = rowOf.get("注册时间");
                            if (rt != null) {
                                /*
                                 * 服务端有真值就用真值；没有就保留 uid 推算的那一版，
                                 * 绝不能覆盖成「拿不到」—— 那样等于把已经算准的 19 位号也废了。
                                 */
                                UidEra.Info era = UidEra.best(peer, cv.shortId, p.registerTime);
                                rt.setText(era.text());
                            }
                            // 抖音号/昵称顺手补：会话里常常只有 uid
                            TextView rid = rowOf.get("抖音号");
                            if (rid != null && (rid.getText() == null || rid.getText().length() == 0
                                    || "…".equals(rid.getText().toString()))
                                    && p.uniqueId != null && !p.uniqueId.isEmpty()) {
                                rid.setText(p.uniqueId);
                            }
                            if (p.nickname != null && !p.nickname.isEmpty()
                                    && (cv.name == null || cv.name.isEmpty())) {
                                TextView rn = rowOf.get("昵称");
                                if (rn != null) rn.setText(p.nickname);
                            }
                            if (p.avatar != null && !p.avatar.isEmpty()) {
                                cv.avatar = p.avatar;      // 顺带给会话列表用
                            }
                            // 复制全部：把当前面板里所有「字段：值」重新扫一遍
                            refreshAllText(col, all);
                        }
                    });
                }
            }).start();
        }
        refreshAllText(col, all);
    }

    // ------------------------------------------------------------- 字段组装

    /**
     * 私聊资料卡。
     *
     * 字段顺序严格按用户 m15060-2 给的那一份：
     *   对方昵称 / 对方 uid / 对方 IP 归属地 / 对方抖音号 /
     *   对方注册时间 / 我添加对方的时间 / 对方的 conversation_id
     * 归属地与注册时间要联网（profile/other），先留空，异步补上。
     */
    private static void buildSingle(ImClient.Conv cv, String nm,
                                    java.util.List<Field> out) {
        out.add(new Field("昵称", nm));
        out.add(new Field("uid", cv.toUserId > 0 ? String.valueOf(cv.toUserId) : ""));
        out.add(new Field("IP 归属地", "…"));           // 占位，peerInfo 回来填
        out.add(new Field("抖音号", cv.douyinId == null || cv.douyinId.isEmpty() ? "…" : cv.douyinId));
        /*
         * 注册时间（用户 m02102-1 要加回来）。
         *
         * 三条来源，可信度差得远，界面上要说清楚是哪一种：
         *   1. profile/other 的 register_time —— 服务端真值，秒级，但常被 Argus 拦；
         *   2. 19 位 uid 的 uid>>32 —— 精确到秒（README17 实测 22/22）；
         *   3. 老号（16 位及以下）—— 反解不出来，只能按号段给年代区间。
         *
         * 先用 uid 本地算一版（不联网、不耗配额），peerInfo 回来若有真值再覆盖。
         */
        UidEra.Info era = UidEra.of(cv.toUserId, cv.shortId);
        out.add(new Field("注册时间", era.text()));
        /*
         * 「加好友时间」（用户 m16910-4）。
         *
         * 用户原话是「那个项就是你之前放在私聊右边的文字」—— 会话列表右侧
         * 原先那个时间就是 cv.createTime（ConversationCoreInfo.create_time，
         * 私聊里等于建立会话那一刻 = 加好友/首次私信）。
         * 服务端没有单独的「加好友时间」字段，这个就是最接近的口径。
         */
        out.add(new Field("加好友时间", cv.createTime > 0 ? MainActivity.fmtDay(cv.createTime) : "…"));
        out.add(new Field("conversation_id", cv.conversationId));
    }

    /**
     * 群聊资料卡（用户 m15060-2 + m16567-10 的项，一条都不许省）。
     *
     * 之前这里有个坑：`fill()` 会把「值为空」的行整行跳过，而群聊的
     * create_time / owner / sec_uid 只有 fillCoreInfo（cmd 901）跑过才有值，
     * 会话列表那条路径上经常是空的 —— 结果用户长按群聊，看到的是一张
     * 只剩「群昵称 + conversation_id」的残缺卡，还以为我只改了私聊。
     *
     * 现在改成：所有项一律先占位 `…` 全部画出来，随后异步补真值（见 show()），
     * 补不到就写「（拿不到）」，至少字段是齐的、位置是固定的。
     */
    private static void buildGroup(ImClient.Conv cv, String nm,
                                   java.util.List<Field> out) {
        out.add(new Field("群昵称", cv.groupName == null || cv.groupName.isEmpty() ? nm : cv.groupName));
        out.add(new Field("conversation_id", cv.conversationId));
        out.add(new Field("short_id", cv.shortId != 0 ? String.valueOf(cv.shortId) : "…"));
        /*
         * sec_uid 取 cv.secUid —— 与发包页「会话信息」里打印的是同一个字段
         * （ImClient.Conv.detail()：`if (!secUid.isEmpty()) sb.append("\nsec_uid = ")`）。
         *
         * 之前这里错用了 cv.secConvId（ConversationCoreInfo.security_conversation_id，
         * field 30 / ConversationInfoV2 field 54），那个只有私密会话才有值，
         * 绝大多数群服务端根本不下发 —— 用户看到的就是「连群的 secuid 都获取不了了」。
         * secUid 的两个来源：ConversationInfoV2.user_info(20).sec_uid(5)，
         * 以及 first_page_participants(6) 里 Participant.sec_uid(5)。
         */
        String secShown = cv.secUid == null ? "" : cv.secUid;
        if (secShown.isEmpty()) secShown = cv.secConvId == null ? "" : cv.secConvId;
        out.add(new Field("sec_uid", secShown.isEmpty() ? "…" : secShown));
        String owner = cv.ownerName;
        if ((owner == null || owner.isEmpty()) && cv.ownerUid > 0) {
            owner = AppState.nameOf(String.valueOf(cv.ownerUid));
        }
        if ((owner == null || owner.isEmpty()) || owner.startsWith("uid ")) {
            owner = cv.ownerUid > 0 ? "uid " + cv.ownerUid : "…";
        }
        out.add(new Field("群主", owner));
        out.add(new Field("群创建时间", cv.createTime > 0 ? MainActivity.fmtDay(cv.createTime) : "…"));
        // 「我入群时间」按用户 m16910-3 删掉：网页端拿不到 MemberInfo.create_time，
        // 之前显示的其实是群创建时间加「（近似）」，是错的，不如不显示。
    }

    /** 把有值的行逐条加进面板；每行可长按复制该行值。 */
    private static void fill(Context ctx, LinearLayout col, java.util.List<Field> fields) {
        fill(ctx, col, fields, null);
    }

    /**
     * 同 fill，但把每行的「值」控件按字段名记下来 ——
     * 归属地/注册时间这类要联网的字段先占位，异步回来时直接改那两行的文字，
     * 位置才不会跑到面板最下面（用户要求字段顺序固定）。
     */
    private static void fill(Context ctx, LinearLayout col, java.util.List<Field> fields,
                             java.util.Map<String, TextView> index) {
        for (final Field f : fields) {
            if (!f.ok()) continue;
            LinearLayout r = new LinearLayout(ctx);
            r.setOrientation(LinearLayout.HORIZONTAL);
            r.setGravity(Gravity.CENTER_VERTICAL);
            r.setPadding(0, Ui.dp(ctx, 9), 0, Ui.dp(ctx, 9));

            TextView k = Ui.tv(ctx);
            k.setText(f.label);
            k.setTextSize(12);
            k.setTextColor(Ui.INK_FAINT);
            r.addView(k, new LinearLayout.LayoutParams(Ui.dp(ctx, 96),
                    LinearLayout.LayoutParams.WRAP_CONTENT));

            TextView v = Ui.tv(ctx);
            v.setText(f.value);
            v.setTextSize(13);
            v.setTextColor(Ui.INK);
            v.setTextIsSelectable(true);   // 也能直接选中一段复制
            v.setLineSpacing(Ui.dp(ctx, 2), 1f);
            r.addView(v, new LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            r.setOnLongClickListener(new View.OnLongClickListener() {
                public boolean onLongClick(View x) {
                    copy(ctx, f.value, "已复制" + f.label);
                    return true;
                }
            });
            col.addView(r);
            if (index != null) index.put(f.label, v);

            View dv = new View(ctx);
            dv.setBackgroundColor(0x12FFFFFF);
            col.addView(dv, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, 1));
        }
    }

    /** 就地改某一行的值（字段名找不到就什么都不做） */
    private static void fillRow(java.util.Map<String, TextView> rowOf, String label, String v) {
        if (rowOf == null) return;
        TextView t = rowOf.get(label);
        if (t != null) t.setText(v == null ? "" : v);
    }

    /** 把面板里所有「字段 值」重新拼成一个字符串，供「复制全部」用。 */
    private static void refreshAllText(LinearLayout col, String[] out) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < col.getChildCount(); i++) {
            View v = col.getChildAt(i);
            if (!(v instanceof LinearLayout)) continue;
            LinearLayout r = (LinearLayout) v;
            if (r.getChildCount() != 2) continue;
            View a = r.getChildAt(0);
            View b = r.getChildAt(1);
            if (!(a instanceof TextView) || !(b instanceof TextView)) continue;
            String key = ((TextView) a).getText().toString();
            String val = ((TextView) b).getText().toString();
            if (key.isEmpty() || val.isEmpty()) continue;
            sb.append(key).append("：").append(val).append('\n');
        }
        out[0] = sb.toString();
    }

    // ------------------------------------------------------------- 动作

    /** 导出这个会话的本地聊天记录（ChatLab JSONL），存到手机 Download/。 */
    private static void exportConvChat(final Context ctx, final ImClient.Conv cv) {
        if (ctx == null || cv == null) return;
        Toast.makeText(ctx, "正在导出聊天记录…", Toast.LENGTH_SHORT).show();
        new Thread(new Runnable() {
            public void run() {
                try {
                    final java.util.List<ImClient.Msg> msgs = ChatExport.localMsgs(cv);
                    if (msgs.isEmpty()) {
                        ui(new Runnable() { public void run() {
                            Toast.makeText(ctx, "这个会话本地还没有消息，先打开它加载一下",
                                    Toast.LENGTH_SHORT).show();
                        } });
                        return;
                    }
                    final String path = ChatExport.exportOne(ctx, cv, msgs);
                    ui(new Runnable() { public void run() {
                        Toast.makeText(ctx, "已导出 " + msgs.size() + " 条到 " + path,
                                Toast.LENGTH_LONG).show();
                    } });
                } catch (final Exception e) {
                    ui(new Runnable() { public void run() {
                        Toast.makeText(ctx, "导出失败：" + e.getMessage(),
                                Toast.LENGTH_SHORT).show();
                    } });
                }
            }
        }).start();
    }

    private static void confirmLeave(final Context ctx, final ImClient.Conv cv,
                                     final Runnable afterLeave) {
        Glass.sheet(ctx, "退群")
                .message("退出「" + PageChats.displayName(cv) + "」？\n"
                        + "退群之后对方还能看到你之前的消息，但你不会再收到这个群的新消息。")
                .negative("取消", null)
                .positive("确定退群", new View.OnClickListener() {
                    public void onClick(View v) {
                        new Thread(new Runnable() {
                            public void run() {
                                boolean ok = false;
                                String why = "";
                                try {
                                    ImClient c = AppState.client;
                                    if (c == null) {
                                        why = "还没登录";
                                    } else {
                                        ok = c.leaveConversation(cv);
                                        if (!ok) why = "服务端没确认（可能不是群成员，或需要群主解散）";
                                    }
                                } catch (Throwable e) {
                                    why = String.valueOf(e);
                                }
                                final boolean fok = ok;
                                final String fwhy = why;
                                ui(new Runnable() {
                                    public void run() {
                                        if (fok) {
                                            /*
                                             * 记一笔「我主动退的」。
                                             *
                                             * 用户这次明确说过手动退群的例外：
                                             * 「如果本地有备份就不会不显示这个群（注意 手动退群的就算了）」。
                                             * 所以退群成功后写 left 标记，Archive.mergeGhosts
                                             * 看到标记就不再把这个群挂回列表。
                                             * 标记要在 remove 之前写，免得中间被刷新抢跑。
                                             */
                                            Archive.markLeft(cv.conversationId);
                                            AppState.convs.remove(cv);
                                            Toast.makeText(ctx, "已退群", Toast.LENGTH_SHORT).show();
                                            if (afterLeave != null) afterLeave.run();
                                        } else {
                                            Toast.makeText(ctx, "退群失败：" + fwhy,
                                                    Toast.LENGTH_LONG).show();
                                        }
                                    }
                                });
                            }
                        }).start();
                    }
                })
                .show();
    }

    /**
     * 拉黑一个私聊对象。
     *
     * 走 IM 的 web 接口，不需要 Argus 签名（对比：取关那条要签名，所以永远 error 8）。
     * 拉黑之后对方再发消息你收不到，但聊天记录都在。
     */
    private static void doBlock(final Context ctx, final ImClient.Conv cv,
                                 final Runnable afterBlock) {
        Glass.sheet(ctx, "拉黑")
                .message("拉黑「" + PageChats.displayName(cv) + "」？\n"
                        + "拉黑后对方发的消息你不会再收到，聊天记录不受影响。")
                .negative("取消", null)
                .positive("确定拉黑", new View.OnClickListener() {
                    public void onClick(View v) {
                        new Thread(new Runnable() {
                            public void run() {
                                final String err = ImClient.setChatBlock(
                                        cv, true, AppState.cookie);
                                if (!err.isEmpty() && !ImClient.lastBlockRaw.isEmpty()) {
                                    LogStore.add("拉黑失败 " + cv.toUserId + "：「" + err
                                            + "」原始=" + ImClient.lastBlockRaw);
                                }
                                /*
                                 * 拉黑成功后本地也记一笔（写进黑名单 + 从列表移除）。
                                 *
                                 * 服务端拉了黑只是「对方再发消息你收不到」，
                                 * 会话本身还挂在列表里 —— 用户要的是「拉黑了就别让我看见」。
                                 * 所以这里做两件事：
                                 *   ① 把 conversation_id 写进本地黑名单（代聊引擎也不会再回它）
                                 *   ② 从 AppState.convs 里摘掉，界面立刻消失
                                 * 拉黑失败也照做 —— 本地的意图先执行，别让用户等网络。
                                 */
                                if (err.isEmpty()) LogStore.add("已拉黑 " + cv.toUserId);
                                AppState.blackAdd(cv.conversationId);
                                final boolean removed;
                                synchronized (AppState.convs) {
                                    removed = AppState.convs.remove(cv);
                                }
                                try { Archive.saveConvs(AppState.convs); } catch (Throwable ignored) { }
                                ui(new Runnable() {
                                    public void run() {
                                        Toast.makeText(ctx,
                                                err.isEmpty()
                                                        ? (removed ? "已拉黑，已从列表移除" : "已拉黑")
                                                        : "拉黑失败：" + err,
                                                Toast.LENGTH_LONG).show();
                                        if (afterBlock != null) afterBlock.run();
                                    }
                                });
                            }
                        }).start();
                    }
                })
                .show();
    }

    private static void copy(Context ctx, String s, String tip) {
        if (s == null || s.isEmpty()) {
            Toast.makeText(ctx, "没有内容可复制", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            ClipboardManager cm = (ClipboardManager)
                    ctx.getSystemService(Context.CLIPBOARD_SERVICE);
            cm.setPrimaryClip(ClipData.newPlainText("douim", s));
            Toast.makeText(ctx, tip, Toast.LENGTH_SHORT).show();
        } catch (Throwable e) {
            Toast.makeText(ctx, "复制失败", Toast.LENGTH_SHORT).show();
        }
    }
}
