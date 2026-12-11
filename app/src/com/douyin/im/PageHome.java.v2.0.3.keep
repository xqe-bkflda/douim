package com.douyin.im;

import android.content.Intent;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * 个人页（我的）：渐变头部 + 账号信息（状态 / uid / 抖音号 / cookie）+ 登录。
 * 后台保活、通知权限已移到设置页。
 */
public class PageHome extends ScrollView {

    private final MainActivity host;

    private final TextView nameView;
    private final TextView subView;
    /** 头像：先画「抖」字渐变圆，拿到真实头像后由 Img 换成圆形位图 */
    private final TextView avatar;
    private final TextView heroStatus;
    private final TextView runValue;
    private final TextView uidValue;
    private final TextView idValue;
    /** 账号注册时间（秒级时间戳 → 格式化），拿不到显示「—」 */
    private final TextView regValue;
    /** 实名 / 手机号 / 归属地：拿不到整行藏起来，别在界面上留一排「—」 */
    private final LinearLayout nameRow, idRow, mobileRow, regionRow;
    private final TextView nameValue, idValue2, mobileValue, regionValue;
    private final TextView cookieValue;
    private final LinearLayout loginRow;
    private final LinearLayout afterRow;
    private android.widget.EditText dyEdit;
    private TextView dyOut;
    private android.widget.EditText nickEdit;
    private android.widget.EditText avatarEdit;
    private android.widget.Button profileBtn;
    private TextView profileOut;
    /**
     * dsh 没连上时的提示条（放在渐变卡片正下方）。
     *
     * 用户要求：探活失败就在首页显眼位置告诉他「打开 dsh」或者「切成外部 API」，
     * 而不是只往日志里写一行——那行没人会去看。
     */
    private LinearLayout dshTip;
    /** 红条里的那行字，refresh() 会按实际原因改文案 */
    private TextView dshTipTxt;
    /** 第一次用的引导卡：点「我知道了」才永久消失（SP 键 firstRunTipDone） */
    private LinearLayout firstTip;

    public PageHome(MainActivity h) {
        super(h);
        host = h;
        setBackgroundColor(0x00000000);
        setFillViewport(true);

        LinearLayout root = new LinearLayout(h);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(Ui.dp(h, 20), Ui.statusBar(h) + Ui.dp(h, 14), Ui.dp(h, 20), Ui.dp(h, 30));
        addView(root);

        // ================= 大标题 =================
        root.addView(Ui.title(h, "我的", null));

        // 资料行：红圆头像 + 昵称 + uid，右边一个小状态胶囊
        LinearLayout prof = new LinearLayout(h);
        prof.setOrientation(LinearLayout.HORIZONTAL);
        prof.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams profp = Ui.lp();
        profp.topMargin = Ui.dp(h, 12);
        root.addView(prof, profp);

        avatar = Ui.tv(h);
        avatar.setText("抖");
        avatar.setTextSize(22);
        Ui.bold(avatar);
        avatar.setTextColor(0xFFFFFFFF);
        avatar.setGravity(Gravity.CENTER);
        avatar.setBackground(roundFill(0xFF3A3D48, 0xFF1E2029));
        prof.addView(avatar, new LinearLayout.LayoutParams(Ui.dp(h, 58), Ui.dp(h, 58)));

        LinearLayout pcol = new LinearLayout(h);
        pcol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams pcolp = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        pcolp.leftMargin = Ui.dp(h, 14);
        prof.addView(pcol, pcolp);

        nameView = Ui.tv(h);
        nameView.setText("抖IM");
        nameView.setTextSize(20);
        Ui.bold(nameView);
        nameView.setTextColor(Ui.INK);
        nameView.setSingleLine(true);
        nameView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        pcol.addView(nameView, Ui.lp());

        subView = Ui.tv(h);
        subView.setText("抖音私信，群聊机器人");
        subView.setTextSize(11);
        subView.setTextColor(Ui.INK_FAINT);
        subView.setPadding(0, Ui.dp(h, 4), 0, 0);
        pcol.addView(subView, Ui.lp());

        heroStatus = Ui.tv(h);
        heroStatus.setTextSize(11);
        heroStatus.setTextColor(Ui.INK_DIM);
        heroStatus.setPadding(Ui.dp(h, 10), Ui.dp(h, 5), Ui.dp(h, 10), Ui.dp(h, 5));
        heroStatus.setBackground(Glass.drawable(h, Glass.CHIP, true, heroStatus));
        LinearLayout.LayoutParams hsp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        hsp.leftMargin = Ui.dp(h, 8);
        prof.addView(heroStatus, hsp);

        /*
         * 用户第 5 条：点名字和点头像必须是两件事。
         *
         * 原来两个 View 共用同一个监听器，一点就弹「改账号名字和头像」那张
         * 大杂烩，昵称和头像挤在一个框里。现在拆开：
         *   · 点名字（含右边 uid 那一列）→ 只弹「改昵称」
         *   · 点头像（那个圆）→ 只弹「换头像」
         */
        View.OnClickListener clickName = new View.OnClickListener() {
            public void onClick(View v) { showNickDialog(); }
        };
        View.OnClickListener clickAvatar = new View.OnClickListener() {
            public void onClick(View v) { showAvatarDialog(); }
        };
        avatar.setOnClickListener(clickAvatar);
        pcol.setOnClickListener(clickName);
        nameView.setOnClickListener(clickName);
        subView.setOnClickListener(clickName);
        /*
         * 用户第 2 条：长按昵称下面那行 uid 直接复制自己的 uid。
         * 用长按而不是点击 —— 点击仍然是「改昵称」。
         */
        subView.setLongClickable(true);
        subView.setOnLongClickListener(new View.OnLongClickListener() {
            public boolean onLongClick(View v) {
                return copyUid();
            }
        });

        // ================= dsh 断线提示（平时隐藏） =================
        dshTip = new LinearLayout(h);
        dshTip.setOrientation(LinearLayout.HORIZONTAL);
        dshTip.setGravity(android.view.Gravity.CENTER_VERTICAL);
        dshTip.setBackground(Glass.drawable(h, Glass.TIP, true, dshTip));
        dshTip.setPadding(Ui.dp(h, 14), Ui.dp(h, 12), Ui.dp(h, 14), Ui.dp(h, 12));
        dshTip.setVisibility(View.GONE);

        TextView tipTxt = Ui.tv(h);
        tipTxt.setText("dsh 没连上 —— 打开 dsh，或者去设置里切成外部 API");
        tipTxt.setTextSize(12);
        tipTxt.setTextColor(0xFFFFB8C4);
        tipTxt.setLineSpacing(Ui.dp(h, 2), 1f);
        dshTip.addView(tipTxt, Ui.weight(1));
        dshTipTxt = tipTxt;

        TextView tipGo = Ui.pill(h, "去设置", true, new View.OnClickListener() {
            public void onClick(View v) { host.gotoPage(MainActivity.PAGE_SET); }
        });
        dshTip.addView(tipGo);

        LinearLayout.LayoutParams tlp = Ui.lp();
        tlp.topMargin = Ui.dp(h, 12);
        root.addView(dshTip, tlp);

        // ================= 第一次用的引导（点「我知道了」才消失） =================
        /*
         * 用户要求：第一次打开就把「有两套后端、各自要配什么」讲清楚，
         * 别让人自己去设置页里猜。只有点了「我知道了」才永久关闭
         * （SharedPreferences 里记 firstRunTipDone）。
         */
        firstTip = new LinearLayout(h);
        firstTip.setOrientation(LinearLayout.VERTICAL);
        firstTip.setBackground(Glass.drawable(h, Glass.TIP, true, firstTip));
        firstTip.setPadding(Ui.dp(h, 16), Ui.dp(h, 14), Ui.dp(h, 16), Ui.dp(h, 14));

        TextView ftTitle = Ui.tv(h);
        ftTitle.setText("先把这两件事配好，机器人才会说话");
        ftTitle.setTextSize(14);
        Ui.bold(ftTitle);
        ftTitle.setTextColor(0xFFFFFFFF);
        firstTip.addView(ftTitle, Ui.lp());

        TextView ftBody = Ui.tv(h);
        ftBody.setText("① 直接用外部 API：去「设置 → 外部 API」填 API 地址、API Key、模型名，"
                + "再把代聊后端切成「用外部 API」。三个都填了才有用。\n\n"
                + "② 用 dsh 代聊：先在本机装我们的 dsh 插件 douim-link，"
                + "按插件里的说明把它连上，再在设置里选「用 dsh」。"
                + "这样它才能用本机工具帮你干活。\n\n"
                + "两套只能选一套，随时可以在设置里换。");
        ftBody.setTextSize(12);
        ftBody.setTextColor(0xFFD3D9E4);
        ftBody.setLineSpacing(Ui.dp(h, 4), 1f);
        ftBody.setPadding(0, Ui.dp(h, 10), 0, 0);
        firstTip.addView(ftBody, Ui.lp());

        LinearLayout ftRow = Ui.row(h);
        LinearLayout.LayoutParams ftlp = Ui.lp();
        ftlp.topMargin = Ui.dp(h, 12);
        firstTip.addView(ftRow, ftlp);
        ftRow.addView(Ui.pill(h, "去设置填 API", true, new View.OnClickListener() {
            public void onClick(View v) { host.gotoPage(MainActivity.PAGE_SET); }
        }), Ui.weight(1));
        ftRow.addView(Ui.space(h, 8));
        ftRow.addView(Ui.pill(h, "我知道了", false, new View.OnClickListener() {
            public void onClick(View v) { dismissFirstTip(); }
        }), Ui.weight(1));

        LinearLayout.LayoutParams ftp = Ui.lp();
        ftp.topMargin = Ui.dp(h, 12);
        root.addView(firstTip, ftp);

        // ================= 账号 =================
        root.addView(Ui.groupLabel(h, "账号"));

        LinearLayout c1 = Ui.card(h);
        root.addView(c1);

        runValue = row(c1, "运行状态", "未登录");
        divider(c1);
        uidValue = row(c1, "uid", "—");
        // 用户第 2 条：长按「账号 → uid」那一行也复制自己的 uid
        uidValue.setLongClickable(true);
        uidValue.setOnLongClickListener(new View.OnLongClickListener() {
            public boolean onLongClick(View v) {
                return copyUid();
            }
        });
        divider(c1);
        idValue = row(c1, "抖音号", "—");
        divider(c1);
        /*
         * 下面四项都是「有就显示，没有就整行藏起来」：
         *   姓名 / 身份证 ← privacy/info/query catalog 201 (AUTH_INFO)
         *   手机号        ← catalog 100 (ACCOUNT_MOBILE)
         *   归属地        ← profile/self 的 store_region（cn-xx）
         * 全打码，服务端就是这么给的，别想着还原。
         */
        RowRef rn = rowR(c1, "姓名", "");
        nameRow = rn.row;
        nameValue = rn.value;
        divider(c1);
        RowRef ri = rowR(c1, "身份证", "");
        idRow = ri.row;
        idValue2 = ri.value;
        divider(c1);
        RowRef rm = rowR(c1, "手机号", "");
        mobileRow = rm.row;
        mobileValue = rm.value;
        divider(c1);
        RowRef rg = rowR(c1, "归属地", "");
        regionRow = rg.row;
        regionValue = rg.value;
        divider(c1);
        /*
         * 注册时间：只有 /aweme/v1/user/profile/self/ 的 register_time 才是真注册时间；
         * IM 的 Profile.create_time 是「IM 资料创建时间」，老账号能差好几年，别用错。
         * 对方没公开或老账号没回填时这里是 0，显示「—」。
         */
        regValue = row(c1, "注册时间", "—");
        divider(c1);

        TextView ckLabel = Ui.tv(h);
        ckLabel.setText("cookie");
        ckLabel.setTextSize(11);
        ckLabel.setTextColor(Ui.INK_FAINT);
        ckLabel.setPadding(0, Ui.dp(h, 10), 0, Ui.dp(h, 6));
        c1.addView(ckLabel);

        cookieValue = Ui.tv(h);
        cookieValue.setTextSize(10);
        cookieValue.setTypeface(Typeface.MONOSPACE);
        cookieValue.setTextIsSelectable(true);
        cookieValue.setTextColor(0xFFA8B0BE);
        cookieValue.setBackground(Glass.drawable(cookieValue.getContext(), Glass.CARD_INNER, true, cookieValue));
        cookieValue.setPadding(Ui.dp(h, 12), Ui.dp(h, 10), Ui.dp(h, 12), Ui.dp(h, 10));
        cookieValue.setMaxLines(4);
        c1.addView(cookieValue, Ui.lp());

        LinearLayout r1 = Ui.row(h);
        LinearLayout.LayoutParams r1p = Ui.lp();
        r1p.topMargin = Ui.dp(h, 12);
        c1.addView(r1, r1p);

        loginRow = Ui.row(h);
        loginRow.addView(Ui.pill(h, "登录抖音", true, new View.OnClickListener() {
            public void onClick(View v) {
                host.startActivity(new Intent(host, LoginActivity.class));
            }
        }), Ui.weight(1));

        afterRow = Ui.row(h);
        afterRow.addView(Ui.pill(h, "重新登录", false, new View.OnClickListener() {
            public void onClick(View v) {
                host.startActivity(new Intent(host, LoginActivity.class));
            }
        }), Ui.weight(1));
        afterRow.addView(Ui.space(h, 8));
        afterRow.addView(Ui.pill(h, "导出 cookie", false, new View.OnClickListener() {
            public void onClick(View v) { host.exportCookie(); }
        }), Ui.weight(1));

        c1.addView(loginRow, Ui.lp());
        c1.addView(afterRow, Ui.lp());

        // ================= 指令列表 =================
        /*
         * 指令不再套玻璃卡：十一条一模一样的框，整页像调试面板。
         * 现在是「命令 + 说明」两列，行与行之间一条发丝线。
         * 用户要求：去掉了「指令」下面那行说明，也去掉了长按复制
         * （[fd] 不是给人用的指令，是写给 AI 的分段标记，所以不在这里列）。
         */
        root.addView(Ui.groupLabel(h, "指令"));

        LinearLayout c2 = new LinearLayout(h);
        c2.setOrientation(LinearLayout.VERTICAL);
        root.addView(c2, Ui.lp());

        commandRow(c2, "/取信息", "把我上面那条消息的 JSON 取出来发我");
        commandRow(c2, "/取信息 5", "取上面第 5 条消息的 JSON");
        commandRow(c2, "/发包 {json}", "把这段 JSON 原样发出去，自动判断类型");
        commandRow(c2, "/发包 t26 {json}", "指定 msg_type=26 再发（t 后面写类型）");
        commandRow(c2, "/id", "回复当前会话的 conversation_id");
        commandRow(c2, "/new", "开新对话，之前的上下文全忘掉");
        commandRow(c2, "/reset", "同上，/清空上下文 也行");
        commandRow(c2, "/blackadd", "这个会话以后不再回（把对方加进黑名单）");
        commandRow(c2, "/rmblack", "这个会话恢复正常回复（从黑名单移除）");
        commandRow(c2, "/cai xxx", "只有我本人能用：把 xxx 直接交给 AI，前缀不会传给它");
        commandRow(c2, "/算命", "查我的账号大概是什么时候注册的（19 位 uid 能到秒）");
        commandRow(c2, "/算命 uid", "查指定 uid 的注册时间；只有我本人和管理员能用");

        refresh();
    }

    /**
     * 点名字 → 只改昵称。
     *
     * 用户第 5 条：点我的页的名字，弹改名字输入框；点头像才弹换头像。
     * 两张弹窗各自独立，不再塞在一起。
     */
    private void showNickDialog() {
        final LinearLayout box = new LinearLayout(host);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(Ui.dp(host, 18), Ui.dp(host, 12), Ui.dp(host, 18), Ui.dp(host, 6));

        TextView tip = Ui.tv(host);
        tip.setText("改完之后抖音那边也会同步，需要一点时间才刷新。");
        tip.setTextSize(11);
        tip.setTextColor(Ui.INK_FAINT);
        tip.setLineSpacing(Ui.dp(host, 2), 1f);
        box.addView(tip);

        final android.widget.EditText ne = Ui.field(host, "新昵称", 14, 1, false);
        String cur = AppState.myNick == null ? "" : AppState.myNick;
        if (cur.length() > 0) ne.setText(cur);
        LinearLayout.LayoutParams nep = Ui.lp();
        nep.topMargin = Ui.dp(host, 10);
        box.addView(ne, nep);

        profileOut = Ui.tv(host);
        profileOut.setTextSize(11);
        profileOut.setTypeface(Typeface.MONOSPACE);
        profileOut.setTextColor(Ui.INK_DIM);
        profileOut.setTextIsSelectable(true);
        profileOut.setPadding(0, Ui.dp(host, 10), 0, 0);
        profileOut.setText("");
        box.addView(profileOut);

        Glass.sheet(host, "改昵称")
                .view(box)
                .positive("保存", new View.OnClickListener() {
                    public void onClick(View v) {
                        String t = ne.getText() == null ? "" : ne.getText().toString().trim();
                        if (t.isEmpty()) { toast("昵称不能为空"); return; }
                        commitNick(t);
                    }
                })
                .negative("取消", null)
                .show();
    }

    /**
     * 点头像 → 只换头像（相册 + 直链两种方式）。
     */
    private void showAvatarDialog() {
        final LinearLayout box = new LinearLayout(host);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(Ui.dp(host, 18), Ui.dp(host, 6), Ui.dp(host, 18), Ui.dp(host, 6));

        TextView aTip = Ui.tv(host);
        aTip.setText("选图会先传到图床换成直链，再交给抖音。也可以直接填图片直链。");
        aTip.setTextSize(11);
        aTip.setTextColor(Ui.INK_FAINT);
        aTip.setLineSpacing(Ui.dp(host, 2), 1f);
        box.addView(aTip);

        avatarEdit = Ui.field(host, "图片直链（可空，直接选图更方便）", 13, 1, false);
        LinearLayout.LayoutParams aep = Ui.lp();
        aep.topMargin = Ui.dp(host, 10);
        box.addView(avatarEdit, aep);

        LinearLayout ar = Ui.row(host);
        LinearLayout.LayoutParams arp = Ui.lp();
        arp.topMargin = Ui.dp(host, 10);
        box.addView(ar, arp);
        ar.addView(Ui.pill(host, "从相册选图", false, new View.OnClickListener() {
            public void onClick(View v) { pickImage(); }
        }), Ui.weight(1));
        ar.addView(Ui.space(host, 8));
        ar.addView(Ui.pill(host, "换头像", true, new View.OnClickListener() {
            public void onClick(View v) { submitAvatar(null); }
        }), Ui.weight(1));

        profileOut = Ui.tv(host);
        profileOut.setTextSize(11);
        profileOut.setTypeface(Typeface.MONOSPACE);
        profileOut.setTextColor(Ui.INK_DIM);
        profileOut.setTextIsSelectable(true);
        profileOut.setPadding(0, Ui.dp(host, 10), 0, 0);
        profileOut.setText("");
        box.addView(profileOut);

        Glass.sheet(host, "换头像")
                .view(box)
                .negative("关闭", null)
                .show();
    }

    private void toast(String s) {
        android.widget.Toast.makeText(host, s, android.widget.Toast.LENGTH_SHORT).show();
    }

    /** 选图：走系统相册，结果在 MainActivity 收 */
    private void pickImage() {
        try {
            android.content.Intent it = new android.content.Intent(android.content.Intent.ACTION_GET_CONTENT);
            it.setType("image/*");
            it.addCategory(android.content.Intent.CATEGORY_OPENABLE);
            host.startActivityForResult(android.content.Intent.createChooser(it, "选一张图"), 0x4711);
        } catch (Throwable e) {
            profileOut.setText("打开相册失败：" + e);
        }
    }

    /** MainActivity 拿到图片字节后回调这里 */
    public void onPickedImage(final byte[] img) {
        if (img == null || img.length == 0) { profileOut.setText("没读到图片"); return; }
        profileOut.setText("拿到图片 " + (img.length / 1024) + "KB，开始上传…");
        submitAvatar(img);
    }

    /** 只改昵称（弹窗里点「修改」时调这个） */
    private void commitNick(final String nick) {
        if (nick == null || nick.trim().isEmpty()) { toast("昵称不能为空"); return; }
        toast("正在提交新昵称…");
        if (profileOut != null) profileOut.setText("提交中…");
        new Thread(new Runnable() {
            public void run() {
                final StringBuilder sb = new StringBuilder();
                try {
                    /*
                     * 改昵称只有 web 接口认。
                     *
                     * /aweme/v1/commit/user/ 用网页 sessionid 打过去一律 http=403 或
                     * 「用户未登录」—— 它要的是 Android App 的登录态 + a_bogus 签名。
                     * 网页自己的 /aweme/v1/web/commit/user/ 由页面里的签名器补签，
                     * 所以这里交给隐藏 WebView 去发。
                     */
                    String r = host.signCommit("nickname", "uid=" + AppState.uid + "&nickname=" + nick);
                    sb.append("改昵称 → ").append(r);
                    if (r != null && (r.contains("\"status_code\":0") || r.contains("\"status_code\": 0"))) {
                        AppState.myNick = nick;
                        AppState.save("selfName", nick);
                    }
                } catch (Throwable e) {
                    sb.append("失败：").append(e);
                }
                final String fm = sb.toString().trim();
                host.runOnUiThread(new Runnable() {
                    public void run() {
                        if (profileOut != null) profileOut.setText(fm);
                        toast(fm.contains("status_code\":0") ? "昵称改好了" : "看下面那行返回");
                        refresh();
                    }
                });
            }
        }).start();
    }

    /**
     * 换头像：img 非空 = 刚选的本地图（先传图床拿直链），
     * img 为空 = 用输入框里的直链。拿到直链后再走抖音的两步上传。
     */
    private void submitAvatar(final byte[] img) {
        final String direct = avatarEdit.getText() == null ? "" : avatarEdit.getText().toString().trim();
        if ((img == null || img.length == 0) && direct.isEmpty()) {
            profileOut.setText("先选图或填一个图片直链"); return;
        }
        profileOut.setText("提交中…");
        new Thread(new Runnable() {
            public void run() {
                final StringBuilder sb = new StringBuilder();
                try {
                    /*
                     * 有字节就直接传给抖音，不再绕图床。
                     *
                     * 之前是「先传到公网图床拿直链 → 再让抖音去下载那个直链」，
                     * 这条路有两个致命问题：
                     *   1) catbox 在国内根本连不上，第一步就卡死超时；
                     *   2) 就算拿到直链，commit 里的 avatar_uri 要的是
                     *      /aweme/v1/upload/image/ 返回的 tos-cn-... 对象名，
                     *      不是公网 URL —— 塞 URL 服务端会 200 但静默不改。
                     * 手里已经有图片字节，直接 multipart 传给抖音拿真 uri 就完了。
                     */
                    String uri;
                    if (img != null && img.length > 0) {
                        sb.append("上传到抖音…\n");
                        uri = ImClient.uploadImage(img, "avatar.jpg", AppState.cookie);
                    } else {
                        sb.append("从直链下载…\n");
                        uri = ImClient.uploadAvatar(direct, AppState.cookie);
                    }
                    sb.append("拿到 uri → ").append(uri).append('\n');
                    String r = host.signCommit("avatar", "uid=" + AppState.uid + "&avatar_uri="
                            + java.net.URLEncoder.encode(uri, "UTF-8"));
                    sb.append("改头像 → ").append(r);
                } catch (Throwable e) {
                    sb.append("失败：").append(e);
                }
                final String fm = sb.toString().trim();
                host.runOnUiThread(new Runnable() {
                    public void run() {
                        profileOut.setText(fm);
                        refresh();
                    }
                });
            }
        }).start();
    }

    /** 一行指令：左边红色等宽命令，右边灰色说明 */
    private void commandRow(LinearLayout card, String cmd, String desc) {
        LinearLayout r = new LinearLayout(host);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(0, Ui.dp(host, 12), 0, Ui.dp(host, 12));
        card.addView(r, Ui.lp());

        TextView c = Ui.tv(host);
        c.setText(cmd);
        c.setTextSize(13);
        c.setTypeface(Typeface.MONOSPACE);
        c.setTextColor(0xFF4FE3EC);
        c.setSingleLine(true);
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        r.addView(c, cp);

        TextView d = Ui.tv(host);
        d.setText(desc);
        d.setTextSize(11);
        d.setTextColor(Ui.INK_FAINT);
        d.setGravity(Gravity.END);
        d.setMaxLines(2);
        LinearLayout.LayoutParams dpx = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1.15f);
        dpx.leftMargin = Ui.dp(host, 10);
        r.addView(d, dpx);

        View line = new View(host);
        line.setBackgroundColor(0x14FFFFFF);
        card.addView(line, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Math.max(1, Ui.dp(host, 1) / 2)));
    }

    // ------------------------------------------------------------ 小部件

    private TextView row(LinearLayout card, String label, String value) {
        return rowR(card, label, value).value;
    }

    /**
     * 复制自己的 uid 到剪贴板。
     *
     * 用户第 2 条：长按「昵称下面的 uid」或「账号 → uid」直接复制。
     * 没登录时不给复制，免得把空串或占位符「—」塞进剪贴板。
     */
    private boolean copyUid() {
        String uid = AppState.uid;
        if (uid == null || uid.trim().isEmpty()) {
            toast("还没登录，没有 uid");
            return true;
        }
        try {
            android.content.ClipboardManager cm =
                    (android.content.ClipboardManager) host.getSystemService(
                            android.content.Context.CLIPBOARD_SERVICE);
            cm.setPrimaryClip(android.content.ClipData.newPlainText("uid", uid));
            toast("已复制 uid " + uid);
        } catch (Throwable e) {
            toast("剪贴板不可用");
        }
        return true;
    }

    /** 一行「标签 + 值」，同时把整行拿出来，方便整行 GONE。 */
    private static final class RowRef {
        LinearLayout row;
        TextView value;
    }

    private RowRef rowR(LinearLayout card, String label, String value) {
        LinearLayout r = new LinearLayout(host);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(0, Ui.dp(host, 12), 0, Ui.dp(host, 12));
        card.addView(r, Ui.lp());

        TextView l = Ui.tv(host);
        l.setText(label);
        l.setTextSize(13);
        l.setTextColor(0xFFA6AEBF);
        r.addView(l, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView v = Ui.tv(host);
        v.setText(value);
        v.setTextSize(13);
        v.setTextColor(0xFFF4F6FA);
        v.setGravity(Gravity.END);
        r.addView(v);

        RowRef out = new RowRef();
        out.row = r;
        out.value = v;
        return out;
    }

    private void divider(LinearLayout card) {
        View v = new View(host);
        v.setBackgroundColor(0x1FFFFFFF);
        card.addView(v, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Math.max(1, Ui.dp(host, 1) / 2)));
    }

    /** 关掉首次引导并永久记住（下次启动不再出现） */
    private void dismissFirstTip() {
        try {
            AppState.sp().edit().putBoolean("firstRunTipDone", true).apply();
        } catch (Throwable ignored) { }
        if (firstTip != null) firstTip.setVisibility(View.GONE);
    }

    /** 首次引导只看这一次：没点过「我知道了」就一直显示 */
    private void applyFirstTip() {
        if (firstTip == null) return;
        boolean done = false;
        try {
            done = AppState.sp().getBoolean("firstRunTipDone", false);
        } catch (Throwable ignored) { }
        firstTip.setVisibility(done ? View.GONE : View.VISIBLE);
    }

    // ------------------------------------------------------------ 刷新

    public void refresh() {
        boolean logged = AppState.logged();
        boolean keep = KeepAliveService.isRunning();

        /*
         * dsh 探活结果：MainActivity.probeDsh() 拿到结论后写进 AppState.dshOk，
         * 这里只负责显示。没登录、或者已经在用外部 API 的时候不提示 ——
         * 那两种情况下 dsh 死不死都无所谓。
         */
        if (dshTip != null) {
            boolean needTip = logged && AppState.useDsh() && !AppState.dshOk;
            /*
             * 以前红条永远只说「dsh 没连上」，用户根本没法判断是端口没起、
             * 还是插件没跑。现在按 LocalApi 的记账分开说。
             */
            if (needTip && dshTipTxt != null) {
                /*
                 * 用户 m05003-4「我根本没装 dsh，它还是叫我去下载 dsh 插件」。
                 *
                 * 原来的三条文案主语全是「插件」，等于默认所有人都装了 dsh。
                 * 现在先说「不打算用 dsh 该怎么办」（切成外部 API，一句话就能办），
                 * 把插件那些话放到后半句，装没装都能对上号。
                 */
                if (!com.douyin.im.LocalApi.isListening()) {
                    dshTipTxt.setText("机器人在等 dsh 回话，但本地接口没起来（端口 "
                            + AppState.apiPort() + " 被占用？）—— 去设置换个端口；"
                            + "不用 dsh 的话，把代聊后端切成外部 API 就行");
                } else {
                    long idle = com.douyin.im.LocalApi.pluginIdleMs();
                    String port = String.valueOf(com.douyin.im.LocalApi.currentPort());
                    if (idle < 0) {
                        dshTipTxt.setText("端口 " + port + " 已经开着，但还没有插件连上来。"
                                + "没装 dsh 就去设置里把代聊后端切成外部 API；"
                                + "装了 dsh 就打开它，确认 douim-link 在跑");
                    } else {
                        dshTipTxt.setText("端口 " + port + " 开着，dsh 插件 "
                                + (idle / 1000) + " 秒没来过了 —— 打开 dsh 让它连回来，"
                                + "或者去设置切成外部 API");
                    }
                }
            }
            dshTip.setVisibility(needTip ? View.VISIBLE : View.GONE);
        }
        applyFirstTip();

        String nick = AppState.myNick == null ? "" : AppState.myNick;
        nameView.setText(nick.isEmpty() ? "抖IM" : nick);
        subView.setText(logged && AppState.uid != null && !AppState.uid.isEmpty()
                ? "uid " + AppState.uid : "抖音私信 · 群聊机器人");

        /*
         * 状态胶囊：跑起来是绿的，只是登录了是暖灰，没登录是冷灰。
         * 绿 = 一切正常，这是不用读文字就能看懂的信号。
         */
        if (logged && keep) {
            heroStatus.setText("机器人运行中");
            heroStatus.setTextColor(0xFF9CFFC2);
            heroStatus.setBackground(Glass.drawable(host, Glass.CHIP_OK, true, heroStatus));
        } else if (logged) {
            heroStatus.setText("已登录 · 未监听");
            heroStatus.setTextColor(0xFFFFD9A0);
            heroStatus.setBackground(Glass.drawable(host, Glass.CHIP, true, heroStatus));
        } else {
            heroStatus.setText("未登录");
            heroStatus.setTextColor(Ui.INK_DIM);
            heroStatus.setBackground(Glass.drawable(host, Glass.CHIP, true, heroStatus));
        }

        runValue.setText(!logged ? "未登录"
                : (keep ? "运行中" : "已登录（引擎未启动）"));
        runValue.setTextColor(!logged ? 0xFFA6AEBF : (keep ? 0xFF4FE3EC : 0xFFF4F6FA));

        uidValue.setText(logged && !AppState.uid.isEmpty() ? AppState.uid : "—");

        String dy = AppState.selfDouyinId == null ? "" : AppState.selfDouyinId;
        idValue.setText(dy.isEmpty() ? "—" : dy);

        regValue.setText(MainActivity.fmtDay(AppState.myRegisterTime));

        /* 这几项「没有就不显示」—— 空串就把整行收起来，连分隔线一起 */
        bindOptional(nameRow, nameValue, AppState.myRealName);
        bindOptional(idRow, idValue2, AppState.myIdCard);
        bindOptional(mobileRow, mobileValue, AppState.myMobile);
        /*
         * 归属地优先显示二级（省·市），没有二级就退回一级。
         * README8 的两级在不同嵌套层，AppState 里分开存了。
         */
        String regionShow = AppState.myRegionDetail;
        if (regionShow == null || regionShow.isEmpty()) regionShow = AppState.myRegion;
        bindOptional(regionRow, regionValue, regionShow);

        // 真实头像：拿到直链就换成圆形位图，拿不到就保留「抖」字
        String av = AppState.myAvatar == null ? "" : AppState.myAvatar;
        if (!av.isEmpty()) {
            if (avatar.getTag(R.id.avatar_url) == null
                    || !av.equals(String.valueOf(avatar.getTag(R.id.avatar_url)))) {
                avatar.setTag(R.id.avatar_url, av);
                Img.into(avatar, av);
            }
        } else if (avatar.getTag(R.id.avatar_url) != null) {
            // 换号了：把旧头像清掉，恢复首字兜底
            avatar.setTag(R.id.avatar_url, null);
            avatar.setText("抖");
            avatar.setBackground(roundFill(0xFF3A3D48, 0xFF1E2029));
        }

        String ck = AppState.cookie == null ? "" : AppState.cookie;
        cookieValue.setText(ck.isEmpty()
                ? "（还没拿到 cookie，先去登录）"
                : (ck.length() > 160 ? ck.substring(0, 160) + "…" : ck));

        loginRow.setVisibility(logged ? GONE : VISIBLE);
        afterRow.setVisibility(logged ? VISIBLE : GONE);
    }

    /** 有值就显示，空值把整行收掉（用户要求「没有的话就不显示」，其它项同理）。 */
    /** 头像用的圆形渐变底：头像要一眼认出是谁，所以不用玻璃，用品牌红。 */
    private android.graphics.drawable.Drawable roundFill(int c1, int c2) {
        android.graphics.drawable.GradientDrawable dg =
                new android.graphics.drawable.GradientDrawable(
                        android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                        new int[]{c1, c2});
        dg.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        return dg;
    }

    private void bindOptional(LinearLayout row, TextView value, String v) {
        if (row == null || value == null) return;
        String s = v == null ? "" : v.trim();
        boolean on = !s.isEmpty() && !"—".equals(s);
        row.setVisibility(on ? VISIBLE : GONE);
        value.setText(on ? s : "");
    }
}
