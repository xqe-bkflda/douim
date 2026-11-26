package com.douyin.im;

import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * 首页 = 仪表盘（3.2.0 重做）。
 *
 * 版式照 FlClash 的手机首页抄，从上到下四块：
 *
 *   ① 状态卡：左边「状态 + 运行中」胶囊、头像昵称 uid、两栏数据（运行时长 / 归属），
 *      右边一颗**大圆按钮**。它是整页唯一带柔光的元素 —— 只有它能改变一切。
 *   ② 消息卡：今日收到 / 今日发出 两个数字 + 各自一条小时曲线。
 *   ③ 模式卡：分段控件（用 dsh / 用外部 API）。
 *   ④ 保活卡：一个开关。
 *
 * 再往下才是「账号」「指令」这些低频但必须留着的东西 —— 折叠起来默认收起。
 * 旧版是一屏十几张卡片全铺开，滑三次才到底。
 */
public class PageHome extends ScrollView {

    private final MainActivity host;

    // 状态卡
    private final TextView nameView;
    private final TextView subView;
    private final TextView avatarView;
    private final TextView statusChip;
    private final TextView runTime;
    private final TextView orgValue;
    private final BigButton bigButton;

    // 消息卡
    private final TextView recvNum, sentNum, recvTotal, sentTotal;
    private final Spark recvSpark, sentSpark;

    // 内存卡
    private final TextView memValue, memDetail;
    private final android.widget.ProgressBar memBar;

    /** 运行时长 / 统计每秒重算用 */
    private final android.os.Handler ticker = new android.os.Handler(android.os.Looper.getMainLooper());
    private boolean ticking;
    /** 上一次画到图上的小时分布，用来判断要不要重绘 */
    private int[] lastRecvHours, lastSentHours;


    // 账号区（常展开）
    private final LinearLayout accountBox;

    private final TextView uidValue, idValue, regValue;
    private final TextView nameValue, idValue2, mobileValue, regionValue;
    private final LinearLayout nameRow, idRow, mobileRow, regionRow;
    private final TextView cookieValue;
    private final LinearLayout loginRow, afterRow;

    // 提示
    private final LinearLayout dshTip;
    private final TextView dshTipTxt;
    private final LinearLayout firstTip;

    private TextView profileOut;

    public PageHome(MainActivity h) {
        super(h);
        host = h;
        setBackgroundColor(Palette.PAGE);
        setFillViewport(true);
        setVerticalScrollBarEnabled(false);
        setClipToPadding(false);

        LinearLayout root = new LinearLayout(h);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(Ui.dp(h, Palette.PAD_PAGE), Ui.statusBar(h) + Ui.dp(h, 12),
                Ui.dp(h, Palette.PAD_PAGE), Ui.dp(h, 120));
        addView(root);

        // ================================================================ 页头
        LinearLayout head = new LinearLayout(h);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        root.addView(head, Ui.lp());

        TextView title = Ui.tv(h);
        title.setText("仪表盘");
        title.setTextSize(Palette.T_PAGE);
        Ui.bold(title);
        title.setLetterSpacing(0f);
        head.addView(title, Ui.weight(1));

        // 右上角原来有个「三个点 → 设置」的图标按钮，用户第 14 条要求去掉：
        // 底部 dock 已经有「设置」，页头再放一个是重复入口。

        // ================================================================ ① 状态卡
        LinearLayout statusCard = new LinearLayout(h);
        statusCard.setOrientation(LinearLayout.HORIZONTAL);
        statusCard.setBackground(Glass.drawable(h, Glass.CARD));
        statusCard.setPadding(Ui.dp(h, Palette.PAD_CARD_H), Ui.dp(h, Palette.PAD_CARD_V),
                Ui.dp(h, 8), Ui.dp(h, Palette.PAD_CARD_V));
        LinearLayout.LayoutParams scp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        scp.topMargin = Ui.dp(h, 14);
        root.addView(statusCard, scp);

        LinearLayout left = new LinearLayout(h);
        left.setOrientation(LinearLayout.VERTICAL);
        statusCard.addView(left, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        // 卡片头：小图标 + 「状态」+ 状态胶囊
        LinearLayout chipRow = new LinearLayout(h);
        chipRow.setOrientation(LinearLayout.HORIZONTAL);
        chipRow.setGravity(Gravity.CENTER_VERTICAL);
        left.addView(chipRow, Ui.lp());

        TextView statusIcon = iconText(h, Ic.STATUS, Palette.INK_DIM, 16);
        chipRow.addView(statusIcon, new LinearLayout.LayoutParams(Ui.dp(h, 16), Ui.dp(h, 16)));
        TextView cap = Ui.tv(h);
        cap.setText("状态");
        cap.setTextSize(Palette.T_FOOT);
        Ui.bold(cap);
        cap.setTextColor(Palette.INK_DIM);
        LinearLayout.LayoutParams capLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        capLp.leftMargin = Ui.dp(h, 6);
        chipRow.addView(cap, capLp);

        statusChip = Ui.tv(h);
        statusChip.setText("未登录");
        statusChip.setTextSize(Palette.T_TINY);
        Ui.bold(statusChip);
        statusChip.setPadding(Ui.dp(h, 9), Ui.dp(h, 4), Ui.dp(h, 9), Ui.dp(h, 4));
        statusChip.setBackground(Glass.drawable(h, Glass.CHIP));
        LinearLayout.LayoutParams chipLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        chipLp.leftMargin = Ui.dp(h, 8);
        chipRow.addView(statusChip, chipLp);

        // 头像 + 昵称
        LinearLayout nameRow2 = new LinearLayout(h);
        nameRow2.setOrientation(LinearLayout.HORIZONTAL);
        nameRow2.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams nrp = Ui.lp();
        nrp.topMargin = Ui.dp(h, 14);
        left.addView(nameRow2, nrp);

        avatarView = Ui.tv(h);
        avatarView.setText("抖");
        avatarView.setTextSize(15);
        Ui.bold(avatarView);
        avatarView.setTextColor(0xFFFFFFFF);
        avatarView.setGravity(Gravity.CENTER);
        avatarView.setIncludeFontPadding(false);
        avatarView.setBackground(roundFill(Palette.BRAND, 0xFF8A1630));
        LinearLayout.LayoutParams avLp = new LinearLayout.LayoutParams(Ui.dp(h, 40), Ui.dp(h, 40));
        avLp.rightMargin = Ui.dp(h, 10);
        nameRow2.addView(avatarView, avLp);
        /*
         * 第 14 条：点头像 = 换头像。
         *
         * 直接跳系统相册（ACTION_PICK），选完由 MainActivity.onActivityResult
         * 的 0x4711 分支读字节、回传 onPickedImage —— 那条链路本来就有
         * （在设置页的「改头像」按钮上用过），这里只是把它挂到头像本身。
         */
        avatarView.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { pickAvatar(); }
        });

        LinearLayout nameCol = new LinearLayout(h);
        nameCol.setOrientation(LinearLayout.VERTICAL);
        nameRow2.addView(nameCol, Ui.weight(1));

        nameView = Ui.tv(h);
        nameView.setText("抖IM");
        nameView.setTextSize(19);
        Ui.bold(nameView);
        nameView.setSingleLine(true);
        nameView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        nameCol.addView(nameView, Ui.lp());
        /*
         * 第 14 条：点昵称 = 换昵称。
         *
         * 弹一个只有输入框的小面板，不跳新页面 —— 改个昵称不值得离开仪表盘。
         * 昵称走 ImClient.updateNick（commit/user 接口），失败会把原因 toast 出来。
         */
        nameView.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { askNick(); }
        });

        subView = Ui.tv(h);
        subView.setText("抖音私信 · 群聊机器人");
        subView.setTextSize(Palette.T_TINY);
        subView.setTextColor(Palette.INK_FAINT);
        subView.setSingleLine(true);
        LinearLayout.LayoutParams svp = Ui.lp();
        svp.topMargin = Ui.dp(h, 2);
        nameCol.addView(subView, svp);

        // 两栏数据
        LinearLayout stats = new LinearLayout(h);
        stats.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams stp = Ui.lp();
        stp.topMargin = Ui.dp(h, 16);
        left.addView(stats, stp);

        LinearLayout c1 = statCol(h, "运行时长");
        runTime = (TextView) c1.getChildAt(1);
        stats.addView(c1, Ui.weight(1));

        LinearLayout c2 = statCol(h, "账号");
        orgValue = (TextView) c2.getChildAt(1);
        LinearLayout.LayoutParams c2lp = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        c2lp.leftMargin = Ui.dp(h, 10);
        stats.addView(c2, c2lp);

        // 右边那颗大按钮
        FrameLayout rightBox = new FrameLayout(h);
        // 注意：rightBox 是加进 LinearLayout 的，参数必须是 LinearLayout.LayoutParams
        LinearLayout.LayoutParams rbp = new LinearLayout.LayoutParams(
                Ui.dp(h, 92), LinearLayout.LayoutParams.MATCH_PARENT);
        statusCard.addView(rightBox, rbp);

        bigButton = new BigButton(h);
        FrameLayout.LayoutParams bbp = new FrameLayout.LayoutParams(Ui.dp(h, 76), Ui.dp(h, 76));
        bbp.gravity = Gravity.CENTER;
        bbp.rightMargin = Ui.dp(h, 2);
        rightBox.addView(bigButton, bbp);
        bigButton.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { onBigButton(); }
        });

        // ================================================================ ② 消息卡
        LinearLayout msgCard = Ui.card(h);
        root.addView(msgCard);

        cardHeader(h, Ic.ACTIVITY, "消息", msgCard);

        LinearLayout speed = new LinearLayout(h);
        speed.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams spd = Ui.lp();
        spd.topMargin = Ui.dp(h, 10);
        msgCard.addView(speed, spd);

        // 收到
        LinearLayout up = new LinearLayout(h);
        up.setOrientation(LinearLayout.VERTICAL);
        up.setBackground(Glass.drawable(h, Glass.CARD_INNER));
        up.setPadding(Ui.dp(h, 14), Ui.dp(h, 12), Ui.dp(h, 14), 0);
        speed.addView(up, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        rowIconLabel(h, Ic.DOWN, "今日收到", up);
        recvNum = figure(h);
        up.addView(recvNum, Ui.lp());
        recvTotal = unit(h, "总计 0");
        up.addView(recvTotal, Ui.lp());
        recvSpark = new Spark(h);
        recvSpark.setColor(Palette.PRIMARY);
        LinearLayout.LayoutParams rsp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(h, 46));
        rsp.topMargin = Ui.dp(h, 8);
        up.addView(recvSpark, rsp);

        // 发出
        LinearLayout down = new LinearLayout(h);
        down.setOrientation(LinearLayout.VERTICAL);
        down.setBackground(Glass.drawable(h, Glass.CARD_INNER));
        down.setPadding(Ui.dp(h, 14), Ui.dp(h, 12), Ui.dp(h, 14), 0);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        dlp.leftMargin = Ui.dp(h, 10);
        speed.addView(down, dlp);

        rowIconLabel(h, Ic.UP, "今日发出", down);
        sentNum = figure(h);
        down.addView(sentNum, Ui.lp());
        sentTotal = unit(h, "总计 0");
        down.addView(sentTotal, Ui.lp());
        sentSpark = new Spark(h);
        sentSpark.setColor(Palette.OK);
        LinearLayout.LayoutParams ssp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(h, 46));
        ssp.topMargin = Ui.dp(h, 8);
        down.addView(sentSpark, ssp);

        // ================================================================ ③ 内存卡
        /*
         * 用户第 12 条：照 FlClash 的 Memory info 加一块。
         *
         * FlClash 那块是「总占用 + 分项 + 一条比例条」。这里对应成
         * 「进程 PSS + 堆已用/上限 + 一条比例条」—— Android 上没有 Core
         * 可拆，拆虚拟机的堆对用户也没意义。
         */
        LinearLayout memCard = Ui.card(h);
        root.addView(memCard);
        cardHeader(h, Ic.MEMORY, "内存", memCard);

        LinearLayout memRow = new LinearLayout(h);
        memRow.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams mrp = Ui.lp();
        mrp.topMargin = Ui.dp(h, 10);
        memCard.addView(memRow, mrp);

        memValue = Ui.tv(h);
        memValue.setText("—");
        memValue.setTextSize(Palette.T_DISPLAY - 8);
        Ui.bold(memValue);
        memValue.setLetterSpacing(-0.02f);
        memValue.setIncludeFontPadding(false);
        memRow.addView(memValue, Ui.lp());

        memDetail = unit(h, "");
        memRow.addView(memDetail, Ui.lp());

        memBar = new android.widget.ProgressBar(h, null, android.R.attr.progressBarStyleHorizontal);
        memBar.setMax(100);
        memBar.setProgress(0);
        memBar.setProgressDrawable(progressBar());
        LinearLayout.LayoutParams mbp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(h, 6));
        mbp.topMargin = Ui.dp(h, 8);
        memCard.addView(memBar, mbp);

        // ================================================================ 提示条
        dshTip = new LinearLayout(h);
        dshTip.setOrientation(LinearLayout.HORIZONTAL);
        dshTip.setGravity(Gravity.CENTER_VERTICAL);
        dshTip.setBackground(Glass.drawable(h, Glass.TIP));
        dshTip.setPadding(Ui.dp(h, 14), Ui.dp(h, 9), Ui.dp(h, 8), Ui.dp(h, 9));
        dshTip.setVisibility(View.GONE);
        LinearLayout.LayoutParams dtp = Ui.lp();
        dtp.topMargin = Ui.dp(h, 12);
        root.addView(dshTip, dtp);

        dshTipTxt = Ui.tv(h);
        dshTipTxt.setTextSize(Palette.T_TINY);
        dshTipTxt.setTextColor(Palette.ON_WARN_SOFT);
        dshTipTxt.setLineSpacing(Ui.dp(h, 2), 1f);
        dshTip.addView(dshTipTxt, Ui.weight(1));

        TextView tipGo = Ui.tiny(h, "去设置", false, new View.OnClickListener() {
            public void onClick(View v) { host.gotoPage(MainActivity.PAGE_SET); }
        });
        dshTip.addView(tipGo);

        // 首次使用引导
        firstTip = new LinearLayout(h);
        firstTip.setOrientation(LinearLayout.VERTICAL);
        firstTip.setBackground(Glass.drawable(h, Glass.TIP));
        firstTip.setPadding(Ui.dp(h, 16), Ui.dp(h, 14), Ui.dp(h, 16), Ui.dp(h, 14));
        LinearLayout.LayoutParams ftp = Ui.lp();
        ftp.topMargin = Ui.dp(h, 12);
        root.addView(firstTip, ftp);

        TextView ftTitle = Ui.tv(h);
        ftTitle.setText("先把这两件事配好，机器人才会说话");
        ftTitle.setTextSize(Palette.T_FOOT + 1);
        Ui.bold(ftTitle);
        firstTip.addView(ftTitle);

        TextView ftBody = Ui.tv(h);
        ftBody.setText("① 直接用外部 API：去「设置 → 代聊」填 API 地址、Key、模型名，"
                + "再把上面那张卡切成「用外部 API」。三个都填了才有用。\n\n"
                + "② 用 dsh 代聊：先装我们的 dsh 插件 douim-link，按插件说明连上，"
                + "再把上面那张卡切成「用 dsh」。这样它才能用本机工具帮你干活。\n\n"
                + "两套只能选一套，随时可以换。");
        ftBody.setTextSize(Palette.T_TINY);
        ftBody.setTextColor(Palette.INK_DIM);
        ftBody.setLineSpacing(Ui.dp(h, 4), 1f);
        ftBody.setPadding(0, Ui.dp(h, 8), 0, 0);
        firstTip.addView(ftBody);

        LinearLayout ftRow = new LinearLayout(h);
        ftRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams ftrp = Ui.lp();
        ftrp.topMargin = Ui.dp(h, 12);
        firstTip.addView(ftRow, ftrp);
        ftRow.addView(Ui.pill(h, "去设置", true, new View.OnClickListener() {
            public void onClick(View v) { host.gotoPage(MainActivity.PAGE_SET); }
        }), Ui.weight(1));
        ftRow.addView(Ui.space(h, 8));
        ftRow.addView(Ui.pill(h, "我知道了", false, new View.OnClickListener() {
            public void onClick(View v) { dismissFirstTip(); }
        }), Ui.weight(1));

        // ================================================================ 账号资料（常展开）
        /*
         * 用户第 11 条：默认展开，并且维持这个样子、把旁边的展开箭头删掉。
         * 既然不折叠了，那块「账号资料 + 箭头」的折叠头就是纯多余的一行 ——
         * 直接删掉，内容并进一张卡片。
         */
        accountBox = new LinearLayout(h);
        accountBox.setOrientation(LinearLayout.VERTICAL);
        root.addView(accountBox, Ui.lp());

        LinearLayout accCard = new LinearLayout(h);
        accCard.setOrientation(LinearLayout.VERTICAL);
        accCard.setBackground(Glass.drawable(h, Glass.CARD));
        accCard.setPadding(Ui.dp(h, Palette.PAD_CARD_H), Ui.dp(h, 6),
                Ui.dp(h, Palette.PAD_CARD_H), Ui.dp(h, 14));
        LinearLayout.LayoutParams acp = Ui.lp();
        acp.topMargin = Ui.dp(h, Palette.GAP_CARD * 2);
        accountBox.addView(accCard, acp);

        // 卡片自己的小标题
        LinearLayout accHead = new LinearLayout(h);
        accHead.setOrientation(LinearLayout.HORIZONTAL);
        accHead.setGravity(Gravity.CENTER_VERTICAL);
        accHead.setPadding(0, Ui.dp(h, 14), 0, Ui.dp(h, 4));
        accCard.addView(accHead, Ui.lp());

        TextView accIcon = iconText(h, Ic.USER, Palette.INK_DIM, 16);
        LinearLayout.LayoutParams aip = new LinearLayout.LayoutParams(Ui.dp(h, 16), Ui.dp(h, 16));
        aip.rightMargin = Ui.dp(h, 7);
        accHead.addView(accIcon, aip);

        TextView accLabel = Ui.tv(h);
        accLabel.setText("账号资料");
        accLabel.setTextSize(Palette.T_FOOT);
        Ui.bold(accLabel);
        accLabel.setTextColor(Palette.INK_DIM);
        accHead.addView(accLabel);

        uidValue = row(accCard, "uid", "—");
        uidValue.setLongClickable(true);
        uidValue.setOnLongClickListener(new View.OnLongClickListener() {
            public boolean onLongClick(View v) { return copyUid(); }
        });
        divider(accCard);
        idValue = row(accCard, "抖音号", "—");
        divider(accCard);
        regValue = row(accCard, "注册时间", "—");
        divider(accCard);

        RowRef rn = rowR(accCard, "姓名", "");
        nameRow = rn.row;
        nameValue = rn.value;
        divider(accCard);
        RowRef ri = rowR(accCard, "身份证", "");
        idRow = ri.row;
        idValue2 = ri.value;
        divider(accCard);
        RowRef rm = rowR(accCard, "手机号", "");
        mobileRow = rm.row;
        mobileValue = rm.value;
        divider(accCard);
        RowRef rg = rowR(accCard, "归属地", "");
        regionRow = rg.row;
        regionValue = rg.value;

        TextView ckLabel = Ui.tv(h);
        ckLabel.setText("cookie");
        ckLabel.setTextSize(Palette.T_TINY);
        ckLabel.setTextColor(Palette.INK_FAINT);
        ckLabel.setPadding(0, Ui.dp(h, 14), 0, Ui.dp(h, 6));
        accCard.addView(ckLabel);

        cookieValue = Ui.tv(h);
        cookieValue.setTextSize(10);
        cookieValue.setTypeface(Typeface.MONOSPACE);
        cookieValue.setTextIsSelectable(true);
        cookieValue.setTextColor(Palette.INK_DIM);
        cookieValue.setBackground(Glass.drawable(h, Glass.CARD_INNER));
        cookieValue.setPadding(Ui.dp(h, 12), Ui.dp(h, 10), Ui.dp(h, 12), Ui.dp(h, 10));
        cookieValue.setMaxLines(3);
        accCard.addView(cookieValue, Ui.lp());

        profileOut = Ui.tv(h);
        profileOut.setTextSize(Palette.T_TINY);
        profileOut.setTypeface(Typeface.MONOSPACE);
        profileOut.setTextColor(Palette.INK_DIM);
        profileOut.setTextIsSelectable(true);
        profileOut.setPadding(0, Ui.dp(h, 10), 0, 0);
        accCard.addView(profileOut);

        loginRow = new LinearLayout(h);
        loginRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams lrp = Ui.lp();
        lrp.topMargin = Ui.dp(h, 14);
        accCard.addView(loginRow, lrp);
        loginRow.addView(Ui.pill(h, "登录抖音", true, new View.OnClickListener() {
            public void onClick(View v) {
                host.startActivity(new Intent(host, LoginActivity.class));
            }
        }), Ui.weight(1));

        afterRow = new LinearLayout(h);
        afterRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams arp = Ui.lp();
        arp.topMargin = Ui.dp(h, 14);
        accCard.addView(afterRow, arp);
        afterRow.addView(Ui.pill(h, "重新登录", false, new View.OnClickListener() {
            public void onClick(View v) {
                host.startActivity(new Intent(host, LoginActivity.class));
            }
        }), Ui.weight(1));
        afterRow.addView(Ui.space(h, 8));
        afterRow.addView(Ui.pill(h, "导出 cookie", false, new View.OnClickListener() {
            public void onClick(View v) { host.exportCookie(); }
        }), Ui.weight(1));

        // ================================================================ 指令（常展开）
        LinearLayout cmdFold = new LinearLayout(h);
        cmdFold.setOrientation(LinearLayout.VERTICAL);
        root.addView(cmdFold, Ui.lp());

        LinearLayout cmdCard = new LinearLayout(h);
        cmdCard.setOrientation(LinearLayout.VERTICAL);
        cmdCard.setBackground(Glass.drawable(h, Glass.CARD));
        cmdCard.setPadding(Ui.dp(h, Palette.PAD_CARD_H), Ui.dp(h, 6),
                Ui.dp(h, Palette.PAD_CARD_H), Ui.dp(h, 10));
        LinearLayout.LayoutParams chp = Ui.lp();
        chp.topMargin = Ui.dp(h, Palette.GAP_CARD);
        cmdFold.addView(cmdCard, chp);

        LinearLayout cmdHead = new LinearLayout(h);
        cmdHead.setOrientation(LinearLayout.HORIZONTAL);
        cmdHead.setGravity(Gravity.CENTER_VERTICAL);
        cmdHead.setPadding(0, Ui.dp(h, 14), 0, Ui.dp(h, 4));
        cmdCard.addView(cmdHead, Ui.lp());

        TextView cmdIcon = iconText(h, Ic.DOC, Palette.INK_DIM, 16);
        LinearLayout.LayoutParams cip = new LinearLayout.LayoutParams(Ui.dp(h, 16), Ui.dp(h, 16));
        cip.rightMargin = Ui.dp(h, 7);
        cmdHead.addView(cmdIcon, cip);

        TextView cmdLabel = Ui.tv(h);
        cmdLabel.setText("指令");
        cmdLabel.setTextSize(Palette.T_FOOT);
        Ui.bold(cmdLabel);
        cmdLabel.setTextColor(Palette.INK_DIM);
        cmdHead.addView(cmdLabel);

        commandRow(cmdCard, "/取信息", "把我上面那条消息的 JSON 取出来发我");
        commandRow(cmdCard, "/取信息 5", "取上面第 5 条消息的 JSON");
        commandRow(cmdCard, "/发包 {json}", "把这段 JSON 原样发出去");
        commandRow(cmdCard, "/发包 t26 {json}", "指定 msg_type=26 再发");
        commandRow(cmdCard, "/id", "回复当前会话的 conversation_id");
        commandRow(cmdCard, "/new", "开新对话，之前的上下文全忘掉");
        commandRow(cmdCard, "/blackadd", "这个会话以后不再回");
        commandRow(cmdCard, "/rmblack", "这个会话恢复正常回复");
        commandRow(cmdCard, "/cai xxx", "只有我本人能用：把 xxx 直接交给 AI");
        commandRow(cmdCard, "/算命", "查我的账号大概是什么时候注册的");

        refresh();
    }

    // ---------------------------------------------------------------- 建件小工具

    /** 一个 canvas 图标包成 View。 */
    private TextView iconText(final MainActivity c, final int glyph,
                              final int color, final int sizeDp) {
        final int col = color;
        TextView v = new TextView(c) {
            private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

            @Override
            protected void onDraw(Canvas canvas) {
                // 不调 super：不画文字，只画图标（背景由 background 阶段负责）
                Ic.draw(canvas, glyph, getWidth() / 2f, getHeight() / 2f,
                        Math.min(getWidth(), getHeight()), col);
            }
        };
        v.setBackgroundColor(Color.TRANSPARENT);
        return v;
    }

    private LinearLayout statCol(MainActivity c, String label) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        TextView k = Ui.tv(c);
        k.setText(label);
        k.setTextSize(Palette.T_TINY);
        k.setTextColor(Palette.INK_FAINT);
        k.setIncludeFontPadding(false);
        l.addView(k);
        TextView v = Ui.tv(c);
        v.setText("—");
        v.setTextSize(Palette.T_FOOT + 2);
        Ui.bold(v);
        v.setTextColor(Palette.INK);
        v.setSingleLine(true);
        v.setEllipsize(android.text.TextUtils.TruncateAt.END);
        v.setIncludeFontPadding(false);
        LinearLayout.LayoutParams vp = Ui.lp();
        vp.topMargin = Ui.dp(c, 4);
        l.addView(v, vp);
        return l;
    }

    private void cardHeader(MainActivity c, int glyph, String title, LinearLayout parent) {
        LinearLayout r = new LinearLayout(c);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        parent.addView(r, Ui.lp());

        TextView icon = iconText(c, glyph, Palette.INK_DIM, 16);
        LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(Ui.dp(c, 16), Ui.dp(c, 16));
        ip.rightMargin = Ui.dp(c, 7);
        r.addView(icon, ip);

        TextView t = Ui.tv(c);
        t.setText(title);
        t.setTextSize(Palette.T_FOOT);
        Ui.bold(t);
        t.setTextColor(Palette.INK_DIM);
        r.addView(t, Ui.weight(1));
    }

    private void rowIconLabel(MainActivity c, int glyph, String label, LinearLayout parent) {
        LinearLayout r = new LinearLayout(c);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        parent.addView(r, Ui.lp());
        TextView icon = iconText(c, glyph, Palette.INK_DIM, 13);
        LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(Ui.dp(c, 13), Ui.dp(c, 13));
        ip.rightMargin = Ui.dp(c, 5);
        r.addView(icon, ip);
        TextView t = Ui.tv(c);
        t.setText(label);
        t.setTextSize(Palette.T_CAPTION);
        t.setTextColor(Palette.INK_DIM);
        r.addView(t);
    }

    /** 仪表盘大数字：34sp 粗体、紧字距（FlClash 的 display 档）。 */
    private TextView figure(MainActivity c) {
        TextView v = Ui.tv(c);
        v.setText("0");
        v.setTextSize(Palette.T_DISPLAY);
        Ui.bold(v);
        v.setTextColor(Palette.INK);
        v.setLetterSpacing(-0.03f);
        v.setIncludeFontPadding(false);
        LinearLayout.LayoutParams p = Ui.lp();
        p.topMargin = Ui.dp(c, 6);
        v.setLayoutParams(p);
        return v;
    }

    private TextView unit(MainActivity c, String t) {
        TextView v = Ui.tv(c);
        v.setText(t);
        v.setTextSize(Palette.T_TINY);
        v.setTextColor(Palette.INK_FAINT);
        v.setIncludeFontPadding(false);
        return v;
    }

    // ---------------------------------------------------------------- 大圆按钮

    /**
     * 状态卡右边那颗大圆按钮。
     *
     * FlClash 用的是「八角星形」的本体 + 一圈同色柔光。这里照抄这两个特征，
     * 内容按抖IM 的需要画：
     *   未登录 → 人像，点了去登录
     *   未运行 → 播放三角，点了起引擎
     *   运行中 → 暂停双竖条，点了停引擎
     */
    private final class BigButton extends View {
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint icon = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final Path glowPath = new Path();
        private final RectF rf = new RectF();
        private final RectF gf = new RectF();

        /** 0 = 未登录, 1 = 已登录未运行, 2 = 运行中 */
        private int mode = 0;

        BigButton(MainActivity c) {
            super(c);
            fill.setStyle(Paint.Style.FILL);
            glow.setStyle(Paint.Style.FILL);
            icon.setStyle(Paint.Style.FILL);
            setClickable(true);
            setFocusable(true);
        }

        void setMode(int m) {
            if (mode != m) {
                mode = m;
                invalidate();
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            float d = getResources().getDisplayMetrics().density;
            float cx = w / 2f, cy = h / 2f;
            float r = Math.min(w, h) / 2f - 12 * d;

            int c = mode == 0 ? Palette.INSET : Palette.PRIMARY;

            // 柔光：同色 16%，比本体大一圈
            gf.set(cx - r - 7 * d, cy - r - 7 * d, cx + r + 7 * d, cy + r + 7 * d);
            Squircle.round(glowPath, gf, (r + 7 * d) * 0.62f, 3.0f);
            glow.setColor(Palette.alpha(c, 0.16f));
            canvas.drawPath(glowPath, glow);

            // 八角星形本体（超椭圆指数 3.0 最接近 FlClash 那个形状）
            rf.set(cx - r, cy - r, cx + r, cy + r);
            Squircle.round(path, rf, r * 0.62f, 3.0f);
            fill.setColor(c);
            canvas.drawPath(path, fill);

            // 图标
            if (mode == 2) {
                float bw = r * 0.15f, bh = r * 0.60f, gap = r * 0.19f;
                RectF l = new RectF(cx - gap - bw, cy - bh / 2, cx - gap, cy + bh / 2);
                RectF rr = new RectF(cx + gap, cy - bh / 2, cx + gap + bw, cy + bh / 2);
                icon.setColor(0xFFFFFFFF);
                canvas.drawRoundRect(l, bw / 2, bw / 2, icon);
                canvas.drawRoundRect(rr, bw / 2, bw / 2, icon);
            } else if (mode == 1) {
                Path tri = new Path();
                tri.moveTo(cx - r * 0.22f, cy - r * 0.34f);
                tri.lineTo(cx + r * 0.36f, cy);
                tri.lineTo(cx - r * 0.22f, cy + r * 0.34f);
                tri.close();
                icon.setColor(0xFFFFFFFF);
                canvas.drawPath(tri, icon);
            } else {
                Ic.draw(canvas, Ic.USER, cx, cy, r * 0.86f, Palette.INK_DIM);
            }
        }
    }

    // ---------------------------------------------------------------- 交互

    private void onBigButton() {
        if (!AppState.logged()) {
            host.startActivity(new Intent(host, LoginActivity.class));
            return;
        }
        if (KeepAliveService.isRunning()) host.stopEngineFromUi();
        else host.startEngineFromUi();
        postDelayed(new Runnable() {
            public void run() { refresh(); }
        }, 700);
    }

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

    private void toast(String s) {
        android.widget.Toast.makeText(host, s, android.widget.Toast.LENGTH_SHORT).show();
    }


    private void dismissFirstTip() {
        try {
            AppState.sp().edit().putBoolean("firstRunTipDone", true).apply();
        } catch (Throwable ignored) { }
        if (firstTip != null) firstTip.setVisibility(View.GONE);
    }

    private void applyFirstTip() {
        if (firstTip == null) return;
        boolean done = false;
        try {
            done = AppState.sp().getBoolean("firstRunTipDone", false);
        } catch (Throwable ignored) { }
        firstTip.setVisibility(done ? View.GONE : View.VISIBLE);
    }

    // ---------------------------------------------------------------- 刷新

    public void refresh() {
        boolean logged = AppState.logged();
        boolean keep = KeepAliveService.isRunning();

        // ---- 状态胶囊
        if (logged && keep) {
            statusChip.setText("运行中");
            statusChip.setTextColor(Palette.ON_OK_SOFT);
            statusChip.setBackground(Glass.drawable(host, Glass.CHIP_OK));
            bigButton.setMode(2);
        } else if (logged) {
            statusChip.setText("已登录 · 未运行");
            statusChip.setTextColor(Palette.ON_WARN_SOFT);
            statusChip.setBackground(warnChip());
            bigButton.setMode(1);
        } else {
            statusChip.setText("未登录");
            statusChip.setTextColor(Palette.INK_DIM);
            statusChip.setBackground(Glass.drawable(host, Glass.CHIP));
            bigButton.setMode(0);
        }

        // ---- 名字 / uid
        String nick = AppState.myNick == null ? "" : AppState.myNick;
        nameView.setText(nick.isEmpty() ? "抖IM" : nick);
        subView.setText(logged && AppState.uid != null && !AppState.uid.isEmpty()
                ? "uid " + AppState.uid : "抖音私信 · 群聊机器人");

        // ---- 头像
        String av = AppState.myAvatar == null ? "" : AppState.myAvatar;
        if (!av.isEmpty()) {
            if (avatarView.getTag(R.id.avatar_url) == null
                    || !av.equals(String.valueOf(avatarView.getTag(R.id.avatar_url)))) {
                avatarView.setTag(R.id.avatar_url, av);
                Img.into(avatarView, av);
            }
        } else if (avatarView.getTag(R.id.avatar_url) != null) {
            avatarView.setTag(R.id.avatar_url, null);
            avatarView.setText("抖");
            avatarView.setBackground(roundFill(Palette.BRAND, 0xFF8A1630));
        }

        // ---- 两栏数据
        AutoReply eng = AutoReply.current();
        /*
         * 运行时长从**引擎的启动时刻**算，而不是 statUpMs() 抓一次快照。
         *
         * 以前这里只在 refresh() 时取一次，而 refresh() 只有切页 / 状态变化才调，
         * 所以数字会定在那里不动 —— 用户第 2 条说的「不会实时更新」就是这个。
         * 现在由一个 1 秒的 ticker 每帧重算，页面不可见时停掉。
         */
        runTime.setText(keep && eng != null ? hms(eng.statUpMs()) : "0s");
        startTicker(keep && eng != null);

        String region = AppState.myRegionDetail;
        if (region == null || region.isEmpty()) region = AppState.myRegion;
        orgValue.setText(logged ? (region == null || region.isEmpty() ? "—" : region) : "—");

        /*
         * 消息统计。
         *
         * 「今日」和「累计」都从 Stats 拿（已落盘，重启不丢）；
         * 24 小时曲线也来自 Stats。AutoReply 里那套只作为本次运行的实时值兜底，
         * 有 Stats 就不用它了 —— 否则重启之后曲线是空的。
         */
        /*
         * 统计走同一个 syncStats()，别再在这里抄第二份。
         *
         * 两处各写一遍的话，迟早会出现「切页进来是一个数、ticker 刷过之后
         * 又变回另一个数」这种自相矛盾的状态。
         */
        syncStats();

        // ---- 内存
        refreshMemory();

        // ---- dsh 提示
        if (dshTip != null) {
            boolean needTip = logged && AppState.useDsh() && !AppState.dshOk;
            if (needTip && dshTipTxt != null) {
                if (!com.douyin.im.LocalApi.isListening()) {
                    dshTipTxt.setText("本地接口没起来（端口 " + AppState.apiPort()
                            + " 被占用？）—— 去设置换端口；不用 dsh 就切成外部 API");
                } else {
                    long idle = com.douyin.im.LocalApi.pluginIdleMs();
                    String port = String.valueOf(com.douyin.im.LocalApi.currentPort());
                    if (idle < 0) {
                        dshTipTxt.setText("端口 " + port + " 开着，但还没有插件连上来。"
                                + "没装 dsh 就切成外部 API；装了就让 douim-link 跑起来");
                    } else {
                        dshTipTxt.setText("端口 " + port + " 开着，插件 "
                                + (idle / 1000) + " 秒没来过了");
                    }
                }
            }
            dshTip.setVisibility(needTip ? View.VISIBLE : View.GONE);
        }
        applyFirstTip();

        // ---- 账号区
        uidValue.setText(logged && AppState.uid != null && !AppState.uid.isEmpty()
                ? AppState.uid : "—");
        String dy = AppState.selfDouyinId == null ? "" : AppState.selfDouyinId;
        idValue.setText(dy.isEmpty() ? "—" : dy);
        regValue.setText(MainActivity.fmtDay(AppState.myRegisterTime));

        bindOptional(nameRow, nameValue, AppState.myRealName);
        bindOptional(idRow, idValue2, AppState.myIdCard);
        bindOptional(mobileRow, mobileValue, AppState.myMobile);
        String regionShow = AppState.myRegionDetail;
        if (regionShow == null || regionShow.isEmpty()) regionShow = AppState.myRegion;
        bindOptional(regionRow, regionValue, regionShow);

        String ck = AppState.cookie == null ? "" : AppState.cookie;
        cookieValue.setText(ck.isEmpty()
                ? "（还没拿到 cookie，先去登录）"
                : (ck.length() > 160 ? ck.substring(0, 160) + "…" : ck));

        loginRow.setVisibility(logged ? View.GONE : View.VISIBLE);
        afterRow.setVisibility(logged ? View.VISIBLE : View.GONE);
    }

    // ---------------------------------------------------------------- 运行时长 ticker

    /**
     * 每 1 秒重算一次运行时长。
     *
     * 只在「引擎在跑 且 页面可见」时才跑 —— 页面切走就停，别让一个后台
     * Handler 白白唤醒 CPU（这机器在前台已经够忙了）。
     */
    private void startTicker(boolean run) {
        if (run && !ticking) {
            ticking = true;
            ticker.postDelayed(tickTask, 1000L);
        } else if (!run && ticking) {
            ticking = false;
            ticker.removeCallbacks(tickTask);
        }
    }

    private final Runnable tickTask = new Runnable() {
        public void run() {
            if (!ticking) return;
            AutoReply eng = AutoReply.current();
            if (getVisibility() == View.VISIBLE) {
                if (eng != null) runTime.setText(hms(eng.statUpMs()));
                /*
                 * 第 1 条：统计数字也要跟着这个 ticker 刷。
                 *
                 * 以前这里只更新运行时长 —— 而「今日收到/发出」只在 refresh()
                 * 里读一次，refresh() 又只有切页或状态变化才调。用户发完一条
                 * 消息回到仪表盘，数字还是发之前那个，看着就像"不实时"。
                 *
                 * 现在每秒对一次数：数值没变就什么都不做（setText 同值也会
                 * 触发 measure，白烧 CPU），变了才写。
                 */
                syncStats();
            }
            ticker.postDelayed(this, 1000L);
        }
    };

    /**
     * 只刷新「今日收到/发出 + 累计 + 两张曲线」，不碰其它卡片。
     *
     * 单独抽出来是因为 ticker 每秒调一次，不能顺手把整个 refresh() 跑一遍 ——
     * refresh() 里有内存统计、dsh 探活文案、头像比对，每秒跑一次太浪费。
     */
    private void syncStats() {
        long recv = Stats.recvToday();
        long sent = Stats.sentToday();
        long totalR = Stats.recvTotal();
        long totalS = Stats.sentTotal();

        setTextIfChanged(recvNum, String.valueOf(recv));
        setTextIfChanged(sentNum, String.valueOf(sent));
        setTextIfChanged(recvTotal, "累计 " + totalR);
        setTextIfChanged(sentTotal, "累计 " + totalS);

        int[] hours = Stats.hours();
        int[] sentHours = Stats.sentHours();
        if (!sameInts(hours, lastRecvHours)) {
            lastRecvHours = hours;
            recvSpark.setInts(hours);
        }
        if (!sameInts(sentHours, lastSentHours)) {
            lastSentHours = sentHours;
            sentSpark.setInts(sentHours);
        }
    }

    /** setText 同值也会触发 measure/layout，能省就省 */
    private static void setTextIfChanged(TextView v, String t) {
        if (v == null) return;
        CharSequence cur = v.getText();
        if (cur == null || !cur.toString().equals(t)) v.setText(t);
    }

    private static boolean sameInts(int[] a, int[] b) {
        if (a == b) return true;
        if (a == null || b == null || a.length != b.length) return false;
        for (int i = 0; i < a.length; i++) if (a[i] != b[i]) return false;
        return true;
    }

    @Override
    protected void onDetachedFromWindow() {
        ticking = false;
        ticker.removeCallbacksAndMessages(null);
        super.onDetachedFromWindow();
    }

    // ---------------------------------------------------------------- 内存

    /**
     * 内存卡（用户第 12 条，照 FlClash 的 Memory info）。
     *
     * FlClash 那块显示「总占用 + 应用/Core 分项 + 一条比例条」。
     * 这里对应成：本进程 RSS + 堆已用/上限 + 一条比例条。
     * 数据来源是 {@link android.os.Debug.MemoryInfo}，不需要任何权限。
     */
    private void refreshMemory() {
        try {
            android.os.Debug.MemoryInfo mi = new android.os.Debug.MemoryInfo();
            android.os.Debug.getMemoryInfo(mi);
            long total = mi.getTotalPss() * 1024L;          // PSS 才是「我真正占了这么多物理内存」

            Runtime rt = Runtime.getRuntime();
            long heapUsed = rt.totalMemory() - rt.freeMemory();
            long heapMax = rt.maxMemory();

            memValue.setText(human(total));
            memDetail.setText("堆 " + human(heapUsed) + " / " + human(heapMax));
            int pct = heapMax <= 0 ? 0 : (int) (heapUsed * 100L / heapMax);
            if (pct < 0) pct = 0;
            if (pct > 100) pct = 100;
            memBar.setProgress(pct);
        } catch (Throwable e) {
            memValue.setText("—");
            memDetail.setText("读不到");
        }
    }

    private static String human(long bytes) {
        if (bytes < 1024L) return bytes + " B";
        double kb = bytes / 1024.0;
        if (kb < 1024) return String.format(java.util.Locale.US, "%.1f KB", kb);
        double mb = kb / 1024.0;
        if (mb < 1024) return String.format(java.util.Locale.US, "%.1f MB", mb);
        return String.format(java.util.Locale.US, "%.2f GB", mb / 1024.0);
    }

    private static long sumOf(int[] a) {
        if (a == null) return 0;
        long s = 0;
        for (int v : a) s += v;
        return s;
    }

    /** 内存条：圆角、主色、没有系统默认的丑边。 */
    private android.graphics.drawable.Drawable progressBar() {
        android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
        bg.setColor(Palette.BLOCK);
        bg.setCornerRadius(Ui.dp(host, 3));

        android.graphics.drawable.GradientDrawable fg = new android.graphics.drawable.GradientDrawable();
        fg.setColor(Palette.PRIMARY);
        fg.setCornerRadius(Ui.dp(host, 3));

        android.graphics.drawable.LayerDrawable layers =
                new android.graphics.drawable.LayerDrawable(new android.graphics.drawable.Drawable[]{bg, fg});
        // 第二个 Layer 只按进度画（clip 由 ProgressBar 自己做）
        layers.setId(0, android.R.id.background);
        layers.setId(1, android.R.id.progress);
        return layers;
    }

    private android.graphics.drawable.Drawable warnChip() {
        android.graphics.drawable.GradientDrawable dg =
                new android.graphics.drawable.GradientDrawable();
        dg.setColor(Palette.WARN_SOFT);
        dg.setCornerRadius(Ui.dp(host, Palette.R_FULL));
        return dg;
    }

    private android.graphics.drawable.Drawable roundFill(int c1, int c2) {
        android.graphics.drawable.GradientDrawable dg =
                new android.graphics.drawable.GradientDrawable(
                        android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                        new int[]{c1, c2});
        dg.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        return dg;
    }

    /** 毫秒 → 3h21m / 12m05s */
    private static String hms(long ms) {
        long sec = ms / 1000L;
        long h = sec / 3600L;
        long m = (sec % 3600L) / 60L;
        long s = sec % 60L;
        if (h > 0) return h + "h" + (m < 10 ? "0" : "") + m + "m";
        if (m > 0) return m + "m" + (s < 10 ? "0" : "") + s + "s";
        return s + "s";
    }

    // ---------------------------------------------------------------- 行

    private static final class RowRef {
        LinearLayout row;
        TextView value;
    }

    private TextView row(LinearLayout card, String label, String value) {
        return rowR(card, label, value).value;
    }

    private RowRef rowR(LinearLayout card, String label, String value) {
        LinearLayout r = new LinearLayout(host);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(0, Ui.dp(host, 13), 0, Ui.dp(host, 13));
        card.addView(r, Ui.lp());

        TextView l = Ui.tv(host);
        l.setText(label);
        l.setTextSize(Palette.T_FOOT);
        l.setTextColor(Palette.INK_DIM);
        r.addView(l, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView v = Ui.tv(host);
        v.setText(value);
        v.setTextSize(Palette.T_FOOT);
        v.setTextColor(Palette.INK);
        v.setGravity(Gravity.END);
        r.addView(v);

        RowRef out = new RowRef();
        out.row = r;
        out.value = v;
        return out;
    }

    private void divider(LinearLayout card) {
        View v = new View(host);
        v.setBackgroundColor(Palette.HAIRLINE);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Math.max(1, Ui.dp(host, 1) / 2));
        v.setLayoutParams(p);
        card.addView(v);
    }

    private void bindOptional(LinearLayout row, TextView value, String v) {
        if (row == null || value == null) return;
        String s = v == null ? "" : v.trim();
        boolean on = !s.isEmpty() && !"—".equals(s);
        row.setVisibility(on ? View.VISIBLE : View.GONE);
        value.setText(on ? s : "");
    }

    private void commandRow(LinearLayout card, String cmd, String desc) {
        LinearLayout r = new LinearLayout(host);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(0, Ui.dp(host, 11), 0, Ui.dp(host, 11));
        card.addView(r, Ui.lp());

        TextView c = Ui.tv(host);
        c.setText(cmd);
        c.setTextSize(Palette.T_CAPTION);
        c.setTypeface(Typeface.MONOSPACE);
        c.setTextColor(Palette.PRIMARY);
        c.setSingleLine(true);
        r.addView(c, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView d = Ui.tv(host);
        d.setText(desc);
        d.setTextSize(Palette.T_TINY);
        d.setTextColor(Palette.INK_FAINT);
        d.setGravity(Gravity.END);
        d.setMaxLines(2);
        LinearLayout.LayoutParams dpx = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1.15f);
        dpx.leftMargin = Ui.dp(host, 10);
        r.addView(d, dpx);
    }

    // ---------------------------------------------------------------- 选图回调

    public void onPickedImage(final byte[] img) {
        if (img == null || img.length == 0) {
            if (profileOut != null) profileOut.setText("没读到图片");
            return;
        }
        if (profileOut != null) profileOut.setText("拿到图片 " + (img.length / 1024) + "KB");
        submitAvatar(img);
    }

    /** 打开系统相册挑一张图当头像（第 14 条） */
    private void pickAvatar() {
        try {
            android.content.Intent it = new android.content.Intent(
                    android.content.Intent.ACTION_PICK,
                    android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI);
            it.setType("image/*");
            host.startActivityForResult(it, 0x4711);
        } catch (Throwable e) {
            toast("打不开相册：" + e.getMessage());
        }
    }

    /** 弹面板改昵称（第 14 条） */
    private void askNick() {
        final android.widget.EditText ed = Ui.field(host,
                "新的昵称", 16, 1, false);
        ed.setText(AppState.myNick == null ? "" : AppState.myNick);
        ed.setSelection(ed.getText().length());
        new android.app.AlertDialog.Builder(host)
                .setTitle("改昵称")
                .setView(ed)
                .setNegativeButton("取消", null)
                .setPositiveButton("保存", new android.content.DialogInterface.OnClickListener() {
                    public void onClick(android.content.DialogInterface d, int w) {
                        String nick = ed.getText().toString().trim();
                        if (nick.isEmpty()) { toast("不能是空的"); return; }
                        commitNick(nick);
                    }
                }).show();
    }

    private void commitNick(final String nick) {
        toast("提交中…");
        new Thread(new Runnable() {
            public void run() {
                final String r;
                try {
                    r = host.signCommit("nickname", "uid=" + AppState.uid
                            + "&nickname=" + java.net.URLEncoder.encode(nick, "UTF-8"));
                    // 本地先落盘，下次启动立刻显示新名字，不用等刷新
                    AppState.setMyNick(nick);
                } catch (Throwable e) {
                    host.runOnUiThread(new Runnable() {
                        public void run() { toast("失败：" + e.getMessage()); }
                    });
                    return;
                }
                host.runOnUiThread(new Runnable() {
                    public void run() {
                        nameView.setText(nick);
                        toast(r.contains("\"status_code\":0") || r.contains("nickname")
                                ? "已改成「" + nick + "」" : "提交了：" + r);
                        LogStore.add("Setting: [昵称] → " + nick);
                    }
                });
            }
        }).start();
    }

    private void submitAvatar(final byte[] img) {
        if (profileOut != null) profileOut.setText("提交中…");
        new Thread(new Runnable() {
            public void run() {
                final StringBuilder sb = new StringBuilder();
                try {
                    if (img == null || img.length == 0) throw new IllegalStateException("no bytes");
                    sb.append("上传到抖音…\n");
                    String uri = ImClient.uploadImage(img, "avatar.jpg", AppState.cookie);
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
                        if (profileOut != null) profileOut.setText(fm);
                        refresh();
                    }
                });
            }
        }).start();
    }
}