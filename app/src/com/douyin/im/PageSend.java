package com.douyin.im;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Typeface;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;

/** 发卡页：选会话 → 选卡片 → 改 JSON → 发，发完这里直接显示状态。 */
public class PageSend extends ScrollView {

    private final MainActivity host;
    private final Spinner convSpinner;
    private final Spinner cardSpinner;
    private final EditText msgEdit, arg1Edit, arg2Edit, jsonEdit;
    private final TextView hintView, infoView, statusView;
    private boolean previewLocked;

    public PageSend(MainActivity h) {
        super(h);
        host = h;
        setBackgroundColor(Palette.PAGE);
        setFillViewport(true);

        LinearLayout root = new LinearLayout(h);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(Ui.dp(h, 20), Ui.statusBar(h) + Ui.dp(h, 14), Ui.dp(h, 20), Ui.dp(h, 30));
        addView(root);

        root.addView(Ui.title(h, "发送", "JSON 可以自定义"));

        // ---- 会话
        LinearLayout c1 = Ui.card(h);
        LinearLayout.LayoutParams c1top = Ui.lp();
        c1top.topMargin = Ui.dp(h, 14);
        root.addView(c1, c1top);
        LinearLayout pickRow = Ui.row(h);
        TextView pick = Ui.tv(h);
        /*
         * 用户第 6 条：原来那行「① 选择要发给谁」是青色小标题，
         * 现在换成普通灰白字「选择发送对象」，和其它小标题统一。
         */
        pick.setText("选择发送对象");
        pick.setTextSize(12);
        pick.setTextColor(Ui.INK_DIM);
        pickRow.addView(pick, Ui.weight(1));
        pickRow.addView(Ui.circle(h, "\u21bb", 26, new View.OnClickListener() {
            public void onClick(View v) { refreshAll(); }
        }), new LinearLayout.LayoutParams(Ui.dp(h, 26), Ui.dp(h, 26)));
        LinearLayout.LayoutParams prp = Ui.lp();
        prp.bottomMargin = Ui.dp(h, 8);
        c1.addView(pickRow, prp);
        convSpinner = new Spinner(h);
        convSpinner.setBackground(Glass.drawable(convSpinner.getContext(), Glass.FIELD, true, convSpinner));
        convSpinner.setPopupBackgroundDrawable(Glass.drawable(convSpinner.getContext(), Glass.PANEL, true, convSpinner));
        convSpinner.setPadding(Ui.dp(h, 12), Ui.dp(h, 4), Ui.dp(h, 12), Ui.dp(h, 4));
        LinearLayout.LayoutParams csp = Ui.lp();
        csp.topMargin = Ui.dp(h, 2);
        c1.addView(convSpinner, csp);
        convSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            public void onItemSelected(AdapterView<?> p, View v, int pos, long id) {
                showInfo();
                if (!restoring) remember();   // 选中就存下来，退出重进照样是它
            }
            public void onNothingSelected(AdapterView<?> p) { }
        });
        infoView = Ui.tv(h);
        infoView.setTextSize(10);
        infoView.setTypeface(Typeface.MONOSPACE);
        infoView.setTextIsSelectable(true);
        infoView.setTextColor(Palette.INK_DIM);
        infoView.setBackground(Glass.drawable(infoView.getContext(), Glass.CARD_INNER, true, infoView));
        infoView.setPadding(Ui.dp(h, 12), Ui.dp(h, 10), Ui.dp(h, 12), Ui.dp(h, 10));
        infoView.setText("未选择会话");
        LinearLayout.LayoutParams ip = Ui.lp();
        ip.topMargin = Ui.dp(h, 10);
        c1.addView(infoView, ip);

        // ---- 类型
        LinearLayout c2 = Ui.card(h);
        root.addView(c2);
        c2.addView(Ui.section(h, "类型"));
        cardSpinner = new Spinner(h);
        cardSpinner.setBackground(Glass.drawable(cardSpinner.getContext(), Glass.FIELD, true, cardSpinner));
        cardSpinner.setPopupBackgroundDrawable(Glass.drawable(cardSpinner.getContext(), Glass.PANEL, true, cardSpinner));
        cardSpinner.setPadding(Ui.dp(h, 12), Ui.dp(h, 4), Ui.dp(h, 12), Ui.dp(h, 4));
        darkSpinner(cardSpinner, Cards.PRESET_NAMES);
        c2.addView(cardSpinner, Ui.lp());
        cardSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            public void onItemSelected(AdapterView<?> p, View v, int pos, long id) {
                showHint(pos);
                updatePreview();
            }
            public void onNothingSelected(AdapterView<?> p) { }
        });

        hintView = Ui.tv(h);
        hintView.setTextSize(11);
        hintView.setTextIsSelectable(true);
        hintView.setTextColor(Palette.INK_DIM);
        hintView.setPadding(0, Ui.dp(h, 8), 0, Ui.dp(h, 2));
        c2.addView(hintView, Ui.lp());

        msgEdit = Ui.field(h, "要发的文字 / 卡片标题", 15, 2, false);
        c2.addView(msgEdit);
        arg1Edit = Ui.field(h, "参数1：链接 / itemId / 图片 url", 13, 1, false);
        c2.addView(arg1Edit);
        arg2Edit = Ui.field(h, "参数2：副标题 / 作者名", 13, 1, false);
        c2.addView(arg2Edit);

        TextWatcher tw = new TextWatcher() {
            public void afterTextChanged(Editable s) { updatePreview(); }
            public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            public void onTextChanged(CharSequence s, int a, int b, int c) { }
        };
        msgEdit.addTextChangedListener(tw);
        arg1Edit.addTextChangedListener(tw);
        arg2Edit.addTextChangedListener(tw);

        // ---- JSON
        LinearLayout c3 = Ui.card(h);
        root.addView(c3);
        c3.addView(Ui.section(h, "将要发出的 content（可手动修改）"));
        jsonEdit = Ui.edit(h);
        jsonEdit.setTextSize(11);
        jsonEdit.setTypeface(Typeface.MONOSPACE);
        jsonEdit.setTextColor(Palette.INK);
        jsonEdit.setHintTextColor(Palette.INK_FAINT);
        jsonEdit.setMinLines(5);
        jsonEdit.setGravity(Gravity.TOP | Gravity.START);
        jsonEdit.setHint("{\"aweType\":700,\"text\":\"…\"}");
        jsonEdit.setBackground(Glass.drawable(jsonEdit.getContext(), Glass.FIELD, true, jsonEdit));
        jsonEdit.setPadding(Ui.dp(h, 12), Ui.dp(h, 10), Ui.dp(h, 12), Ui.dp(h, 10));
        c3.addView(jsonEdit, Ui.lp());

        LinearLayout r1 = Ui.row(h);
        c3.addView(r1);
        r1.addView(Ui.pill(h, "填示例", false, new View.OnClickListener() {
            public void onClick(View v) { fillExample(); }
        }), Ui.weight(1));
        r1.addView(Ui.space(h, 6));
        r1.addView(Ui.pill(h, "粘贴", false, new View.OnClickListener() {
            public void onClick(View v) { paste(); }
        }), Ui.weight(1));
        r1.addView(Ui.space(h, 6));
        r1.addView(Ui.pill(h, "还原转义", false, new View.OnClickListener() {
            public void onClick(View v) { unescape(); }
        }), Ui.weight(1));

        LinearLayout r2 = Ui.row(h);
        c3.addView(r2);
        r2.addView(Ui.pill(h, "发送", true, new View.OnClickListener() {
            public void onClick(View v) { send(); }
        }), Ui.weight(1));

        // ---- 状态
        LinearLayout c4 = Ui.card(h);
        root.addView(c4);
        c4.addView(Ui.section(h, "发送状态"));
        statusView = Ui.tv(h);
        statusView.setTextSize(11);
        statusView.setTypeface(Typeface.MONOSPACE);
        statusView.setTextIsSelectable(true);
        statusView.setTextColor(Palette.INK_DIM);
        statusView.setBackground(Glass.drawable(statusView.getContext(), Glass.LOG_BOX, true, statusView));
        statusView.setPadding(Ui.dp(h, 12), Ui.dp(h, 10), Ui.dp(h, 12), Ui.dp(h, 10));
        statusView.setMinLines(3);
        statusView.setText("还没发过。");
        c4.addView(statusView, Ui.lp());

        showHint(0);
        updatePreview();
    }

    // ------------------------------------------------------------ 会话

    /**
     * 重建会话下拉。
     *
     * 以前每次都 setSelection(0)，所以只要切页 / 退出重进，发包对象就被拽回第一个会话。
     * 现在先把当前选中的 conversation_id 记下来（prior 优先，其次 SharedPreferences），
     * 重建后按 id 找回去；找不到才退到第一条。
     */

    /**
     * 给 Spinner 套上深色下拉行。
     *
     * 系统 Spinner 弹出的下拉是个 ListPopupWindow，行用的是
     * {@code android.R.layout.simple_spinner_dropdown_item} —— 白底黑字。
     * setPopupBackgroundDrawable 只改外面那层框，行自己的背景在国内 ROM 上
     * 依然是白的，所以点开来是「黑框里一排白条」。
     *
     * 这里换成一个自己写的 Adapter：行 = 一个透明的 TextView，
     * 颜色跟着 Palette 走。收起状态用 spinner_row.xml（已经是透明的）。
     */
    private static void darkSpinner(Spinner sp, String[] items) {
        sp.setAdapter(new DarkAdapter(sp.getContext(), items));
    }

    /** Spinner 的深色适配器：收起行和下拉行都用同一套样式。 */
    private static final class DarkAdapter extends android.widget.BaseAdapter {
        private final android.content.Context ctx;
        private final String[] items;

        DarkAdapter(android.content.Context c, String[] items) {
            this.ctx = c;
            this.items = items == null ? new String[0] : items;
        }

        public int getCount() { return items.length; }
        public Object getItem(int i) { return i >= 0 && i < items.length ? items[i] : null; }
        public long getItemId(int i) { return i; }

        public View getView(int pos, View convert, android.view.ViewGroup parent) {
            android.widget.TextView t = make(convert, parent);
            t.setText(items[pos]);
            t.setTextColor(Palette.INK);
            t.setTextSize(Palette.T_BODY);
            return t;
        }

        @Override
        public View getDropDownView(int pos, View convert, android.view.ViewGroup parent) {
            android.widget.TextView t = make(convert, parent);
            t.setText(items[pos]);
            t.setTextSize(Palette.T_BODY);
            /*
             * 下拉行：透明底 + 触摸高亮。
             *
             * 需要一个 selector 才能让「手指按在哪一行」看得出来，
             * 但 selector 是 XML，这里直接用 StateListDrawable 拼一个。
             */
            android.graphics.drawable.StateListDrawable sl =
                    new android.graphics.drawable.StateListDrawable();
            android.graphics.drawable.ColorDrawable pressed =
                    new android.graphics.drawable.ColorDrawable(Palette.BLOCK);
            android.graphics.drawable.ColorDrawable normal =
                    new android.graphics.drawable.ColorDrawable(0x00000000);
            sl.addState(new int[]{android.R.attr.state_pressed}, pressed);
            sl.addState(new int[]{}, normal);
            t.setBackground(sl);
            t.setTextColor(Palette.INK);
            t.setPadding(Ui.dp(ctx, 16), Ui.dp(ctx, 12), Ui.dp(ctx, 16), Ui.dp(ctx, 12));
            return t;
        }

        private android.widget.TextView make(View convert, android.view.ViewGroup parent) {
            android.widget.TextView t;
            if (convert instanceof android.widget.TextView) {
                t = (android.widget.TextView) convert;
            } else {
                t = Ui.tv(ctx);
                t.setSingleLine(true);
                t.setGravity(android.view.Gravity.CENTER_VERTICAL);
                t.setMinHeight(Ui.dp(ctx, 48));
            }
            Ui.font(t);
            return t;
        }
    }

    public void refreshConvs() {
        String prior = sendConvId;
        if (prior == null || prior.isEmpty()) {
            prior = AppState.sp().getString("sendConv", "");
        }
        ArrayAdapter<ImClient.Conv> a = new ArrayAdapter<ImClient.Conv>(host,
                android.R.layout.simple_spinner_item, AppState.convs) {
            @Override
            public View getView(int pos, View convert, android.view.ViewGroup parent) {
                android.widget.TextView t = convert instanceof android.widget.TextView
                        ? (android.widget.TextView) convert : Ui.tv(host);
                ImClient.Conv c = getItem(pos);
                t.setText(c == null ? "（没有会话）" : PageChats.displayName(c));
                t.setTextColor(Palette.INK);
                t.setTextSize(Palette.T_BODY);
                t.setSingleLine(true);
                t.setEllipsize(android.text.TextUtils.TruncateAt.END);
                t.setMinHeight(Ui.dp(host, 44));
                t.setGravity(android.view.Gravity.CENTER_VERTICAL);
                t.setPadding(0, 0, 0, 0);
                Ui.font(t);
                return t;
            }

            @Override
            public View getDropDownView(int pos, View convert, android.view.ViewGroup parent) {
                android.widget.TextView t = convert instanceof android.widget.TextView
                        ? (android.widget.TextView) convert : Ui.tv(host);
                ImClient.Conv c = getItem(pos);
                t.setText(c == null ? "（没有会话）" : PageChats.displayName(c));
                t.setTextColor(Palette.INK);
                t.setTextSize(Palette.T_BODY);
                t.setSingleLine(true);
                t.setEllipsize(android.text.TextUtils.TruncateAt.END);
                t.setPadding(Ui.dp(host, 16), Ui.dp(host, 12), Ui.dp(host, 16), Ui.dp(host, 12));
                Ui.font(t);
                return t;
            }
        };
        restoring = true;
        convSpinner.setAdapter(a);
        int at = -1;
        if (prior != null && !prior.isEmpty()) {
            for (int i = 0; i < AppState.convs.size(); i++) {
                if (prior.equals(AppState.convs.get(i).conversationId)) { at = i; break; }
            }
        }
        if (at >= 0) convSpinner.setSelection(at);
        else if (!AppState.convs.isEmpty()) convSpinner.setSelection(0);
        restoring = false;
        showInfo();
    }

    /** 当前发包对象（离开页面时也留着，下次进来恢复） */
    private String sendConvId = "";

    /** 重新拉一遍全部聊天，拉完把当前选择保回去 */
    private void refreshAll() {
        toast("正在重新拉取会话…");
        final String keep = picked() == null ? sendConvId : picked().conversationId;
        new Thread(new Runnable() {
            public void run() {
                String err = null;
                try {
                    if (AppState.client == null) {
                        AppState.client = new ImClient(AppState.token, AppState.uid, AppState.cookie);
                    }
                    java.util.List<ImClient.Conv> list = AppState.client.listConversations();
                    if (list != null) {
                        AppState.convs.clear();
                        AppState.convs.addAll(list);
                        try { AppState.client.fillAllNames(list); } catch (Throwable ignored) { }
                        // 单聊的昵称不在 conversation/list 里（那边只给群名），
                        // 要靠网页端签名器去 im/user/info 查，否则列表里全是 uid。
                        /*
                         * 私聊昵称必须等网页端查完再回 UI，否则列表先画一遍
                         * （只有 uid），昵称回来了也没人再画 —— 用户看到的就是
                         * 「刷新拉不到私聊昵称」。这里用 latch 同步等最多 20 秒。
                         */
                        try {
                            java.util.List<String> secs = new java.util.ArrayList<String>();
                            for (ImClient.Conv cv : list) {
                                if (cv.type == 1 && cv.secUid != null && cv.secUid.length() > 0
                                        && (cv.name == null || cv.name.isEmpty())) {
                                    secs.add(cv.secUid);
                                }
                            }
                            if (!secs.isEmpty()) {
                                final NickWeb nw = host.ensureNick();
                                final java.util.List<String> fs = secs;
                                final java.util.List<ImClient.Conv> fl = list;
                                final java.util.concurrent.CountDownLatch latch =
                                        new java.util.concurrent.CountDownLatch(1);
                                if (nw == null) {
                                    latch.countDown();
                                } else {
                                    nw.fetch(fs, AppState.cookie, false, new NickWeb.Callback() {
                                        public void onNames(java.util.Map<String, String> bySec, String raw) {
                                            try {
                                                if (bySec != null && !bySec.isEmpty()) {
                                                    for (ImClient.Conv cv : fl) {
                                                        String n = bySec.get(cv.secUid);
                                                        if (n != null && !n.isEmpty()) {
                                                            cv.name = n;
                                                            AppState.putName(String.valueOf(cv.toUserId), n);
                                                        }
                                                    }
                                                }
                                            } catch (Throwable ignored) { }
                                            latch.countDown();
                                        }
                                    });
                                    try { latch.await(20, java.util.concurrent.TimeUnit.SECONDS); }
                                    catch (Throwable ignored) { }
                                }
                            }
                        } catch (Throwable ignored) { }
                    }
                } catch (Throwable e) {
                    err = e.toString();
                }
                final String fe = err;
                final String fk = keep;
                host.runOnUiThread(new Runnable() {
                    public void run() {
                        sendConvId = fk;
                        refreshConvs();
                        if (fe == null) toast("已刷新 " + AppState.convs.size() + " 个会话");
                        else toast("刷新失败：" + fe);
                    }
                });
            }
        }).start();
    }

    private void toast(String s) {
        android.widget.Toast.makeText(host, s, android.widget.Toast.LENGTH_SHORT).show();
    }

    /** 正在重建下拉时为 true，挡住 setAdapter 自动触发的假回调把选择冲掉 */
    private boolean restoring = false;

    /** 记住选中的会话，退出重进不再被重置 */
    private void remember() {
        rememberPicked();
    }

    public void rememberPicked() {
        ImClient.Conv cv = picked();
        if (cv == null) return;
        sendConvId = cv.conversationId;
        android.content.SharedPreferences.Editor e = AppState.sp().edit();
        e.putString("sendConv", cv.conversationId);
        e.putInt("sendConvType", cv.type == 0 ? 1 : cv.type);
        e.putLong("sendConvShort", cv.shortId);
        e.apply();
    }

    public void setConv(String conversationId) {
        for (int i = 0; i < AppState.convs.size(); i++) {
            if (AppState.convs.get(i).conversationId.equals(conversationId)) {
                convSpinner.setSelection(i);
                return;
            }
        }
    }

    private ImClient.Conv picked() {
        Object o = convSpinner.getSelectedItem();
        if (o instanceof ImClient.Conv) return (ImClient.Conv) o;
        return AppState.convs.isEmpty() ? null : AppState.convs.get(0);
    }

    private void showInfo() {
        ImClient.Conv cv = picked();
        infoView.setText(cv == null ? "未选择会话" : cv.detail());
    }

    // ------------------------------------------------------------ 类型 / JSON

    private void showHint(int pos) {
        if (pos < 0 || pos >= Cards.PRESETS.length) return;
        Cards.Preset p = Cards.PRESETS[pos];
        StringBuilder sb = new StringBuilder();
        sb.append("msg_type = ").append(p.messageType);
        if (p.aweType != 0) sb.append("   aweType = ").append(p.aweType);
        sb.append('\n').append(p.hint1);
        if (p.hint2 != null && !p.hint2.isEmpty()) sb.append("   ").append(p.hint2);
        if (p.note != null && !p.note.isEmpty()) sb.append('\n').append(p.note);
        hintView.setText(sb.toString());
    }

    private Cards.Card build() {
        int idx = cardSpinner.getSelectedItemPosition();
        String typed = msgEdit.getText().toString();
        String a1 = arg1Edit.getText().toString();
        String a2 = arg2Edit.getText().toString();
        return Cards.preset(idx, typed, a1, a2);
    }

    private void updatePreview() {
        if (previewLocked) return;
        Cards.Card c = build();
        previewLocked = true;
        jsonEdit.setText(c.content);
        previewLocked = false;
    }

    private void fillExample() {
        int idx = cardSpinner.getSelectedItemPosition();
        if (idx < 0 || idx >= Cards.PRESETS.length) return;
        Cards.Preset p = Cards.PRESETS[idx];
        msgEdit.setText(p.exampleMsg);
        arg1Edit.setText(p.example1);
        arg2Edit.setText(p.example2);
    }

    private void paste() {
        ClipboardManager cm = (ClipboardManager) host.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm == null || !cm.hasPrimaryClip()) { status("剪贴板是空的"); return; }
        CharSequence cs = cm.getPrimaryClip().getItemAt(0).coerceToText(host);
        if (cs == null) { status("剪贴板是空的"); return; }
        String s = Json.pretty(Json.unescapeOneLevel(cs.toString()));
        previewLocked = true;
        jsonEdit.setText(s);
        previewLocked = false;
        status("📋 已粘贴 " + s.length() + " 字，判定 msg_type = " + Packet.pickMsgType(s));
    }

    private void unescape() {
        String raw = jsonEdit.getText().toString();
        String out = Json.pretty(Json.unescapeOneLevel(raw));
        previewLocked = true;
        jsonEdit.setText(out);
        previewLocked = false;
        status("还原转义：" + raw.length() + " 字 → " + out.length() + " 字"
                + "\n判定 msg_type = " + Packet.pickMsgType(out));
    }

    /** 从聊天页送过来的 JSON：先还原转义再判类型。 */
    public void loadJson(String content) {
        String s = Json.pretty(Json.unescapeOneLevel(content));
        previewLocked = true;
        jsonEdit.setText(s);
        previewLocked = false;
        int guess = Packet.pickMsgType(s);
        for (int i = 0; i < Cards.PRESETS.length; i++) {
            if (Cards.PRESETS[i].messageType == guess) { cardSpinner.setSelection(i); break; }
        }
        status("📥 已从聊天界面取到 JSON（判定 msg_type = " + guess + "）");
    }

    // ------------------------------------------------------------ 发送

    private void send() {
        final ImClient.Conv cv = picked();
        if (cv == null || cv.conversationId.isEmpty()) { status("⚠️ 先选一个会话"); return; }

        Cards.Card card = build();
        String edited = jsonEdit.getText().toString().trim();
        if (!edited.isEmpty() && !edited.equals(card.content)) {
            int guess = Packet.pickMsgType(edited);
            card = new Cards.Card(card.name + "（已手改）", guess, edited);
        }
        final Cards.Card send = card;
        final String content = send.content;

        status("→ 发送 " + send.name + " 到 " + cv.conversationId + "\n  msg_type = " + send.messageType);
        new Thread(new Runnable() {
            public void run() {
                try {
                    ImClient c = new ImClient(AppState.token, AppState.uid, AppState.cookie);
                    String tk = c.cachedTicket(cv.conversationId);
                    if (tk == null || tk.isEmpty()) {
                        ImClient.TicketResult t = c.getTicket(cv.conversationId, cv.type, cv.shortId);
                        if (t.ok) { tk = t.ticket; cv.ticket = t.ticket; }
                    }
                    ImClient.SendResult r = c.sendMessage(cv.conversationId, cv.type,
                            cv.shortId, content, send.messageType, tk);
                    // 发卡页发出去的也算「发出」（和聊天页 / 引擎 / LocalApi 一致）
                    if (r.ok) Stats.onSent();
                    if (!r.ok && (r.httpStatus == 2 || r.checkCode == 2)) {
                        ImClient.TicketResult t = c.getTicket(cv.conversationId, cv.type, cv.shortId);
                        if (t.ok) {
                            cv.ticket = t.ticket;
                            r = c.sendMessage(cv.conversationId, cv.type,
                                    cv.shortId, content, send.messageType, t.ticket);
                        }
                    }
                    final ImClient.SendResult rr = r;
                    host.runOnUiThread(new Runnable() {
                        public void run() {
                            StringBuilder sb = new StringBuilder();
                            sb.append(rr.ok ? "✅ 发送成功" : "❌ 发送失败");
                            sb.append("\n  msg_type = ").append(send.messageType);
                            sb.append("\n  serverMsgId = ").append(rr.serverMsgId);
                            sb.append("\n  http_status = ").append(rr.httpStatus);
                            sb.append("\n  checkCode = ").append(rr.checkCode);
                            if (rr.checkMessage != null && !rr.checkMessage.isEmpty()) {
                                sb.append("\n  check = ").append(rr.checkMessage);
                            }
                            statusView.setText(sb.toString());
                        }
                    });
                } catch (final Exception e) {
                    host.runOnUiThread(new Runnable() {
                        public void run() { status("❌ 异常：" + e); }
                    });
                }
            }
        }).start();
    }

    private void status(String s) {
        statusView.setText(s);
    }
}
