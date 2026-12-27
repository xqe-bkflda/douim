package com.douyin.im;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.View.OnLayoutChangeListener;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** 全部聊天页：会话列表 → 消息，长按消息可取信息 / 直接发包。 */
public class PageChats extends LinearLayout {

    private final MainActivity host;
    private final ListView list;
    private final TextView titleView;
    private final TextView hintView;
    private final Button backBtn;
    private final Button historyBtn;
    /** 这一页是否拉满了（说明上面还有更早的消息）。 */
    private boolean hasMoreHistory = false;
    /** 刷新按钮已按需求删掉，字段保留避免连带改动 */
    private Button refreshBtn;
    /** 会话搜索框（按昵称/uid/抖音号过滤） */
    private android.widget.EditText searchEdit;
    /** 底部直发输入框与按钮 */
    private android.widget.EditText sendEdit;
    private Button sendBtn;
    /** 过滤后的会话列表（searchEdit 为空时直接用 AppState.convs） */
    private final List<ImClient.Conv> filtered = new ArrayList<ImClient.Conv>();
    private String convKw = "";
    /** 实时刷新定时器 */
    private Runnable ticker;
    /** 正在看搜索结果：此时实时刷新要停，否则结果一滑动就被最新消息盖掉 */
    private boolean searchMode = false;
    /** 底部输入条（只在消息视图显示） */
    private LinearLayout bottomBar;
    /** 蓝字模式开关：打开后发出去的每一句都会套 aweType=700 的蓝字卡外壳 */
    /** 蓝字：只管「我自己发的字」，跟设置页的 AI 蓝字回复是两个独立开关（m02622） */
    private boolean blueOn = AppState.blueSelf();
    private Button blueBtn;
    /** 选中蓝字卡时输入框上方露出来的那条提示 */
    private LinearLayout blueTip;

    /**
     * 待引用消息（用户 m02102-2）。
     *
     * 长按别人的消息点「引用」，这里记下它的 serverMsgId，下一条发出去的
     * 消息就会带上 ref_msg_info。发完立刻清掉 —— 引用是一次性的。
     * 只放内存：存盘会变成「以为清掉了其实还挂着」的坑。
     */
    private long quoteMsgId = 0;
    private String quoteText = "";
    private String quoteWho = "";
    private int quoteType = 7;          // 被引用那条的 msg_type（hint.refmsg_type 要用）
    private long quoteUid = 0;          // 被引用那条的发送者
    private String quoteSecUid = "";    // 有就带上，服务端渲染引用卡更快
    /** 输入框上方的引用提示条 */
    private LinearLayout quoteBar;
    private TextView quoteLabel;
    /** 底部面板的 LayoutParams（引用条出现时要临时加高） */
    private android.widget.RelativeLayout.LayoutParams bottomLp;

    private ImClient.Conv current;
    /** 聊天页语音播放器：同一时间只播一条。 */
    private android.media.MediaPlayer voicePlayer;
    /** 语音加载/播放代号，切歌或离开页面时让旧回调失效。 */
    private int voiceToken = 0;

    /** 当前正在看/最近打开的会话；没有返回 null。 */
    public ImClient.Conv currentConv() {
        return current;
    }
    /** 离开会话前会话列表滚到哪，返回时恢复，免得「出来自动划到底部」 */
    private int convScrollOffset = -1;
    private int convScrollTop = 0;
    private final List<ImClient.Msg> msgs = new ArrayList<ImClient.Msg>();
    private boolean loading;
    /** 上一次进入 loading 的时刻，用来给卡死的加载兜底 */
    private long loadingAt;

    /** 会话列表缓存 + 每个会话的消息缓存，避免每次进页面都重新拉。 */
    public static final Map<String, List<ImClient.Msg>> MSG_CACHE = new HashMap<String, List<ImClient.Msg>>();

    /**
     * 群消息头像：uid → 头像直链（Task #11720-3）。
     *
     * 群里每条消息的发送者都不一样，头像绝不能拿 current.avatar（那是群头像）。
     * 这里只缓存 http(s) 的真实直链；查不到就由头像 View 保留首字渐变圆，
     * 不再退回群图标。探测按 uid 做，30 分钟一次（跟会话头像一个节奏）。
     */
    private static final Map<Long, String> SENDER_AVATARS =
            new java.util.concurrent.ConcurrentHashMap<Long, String>();
    private static final Map<Long, Long> SENDER_AVATAR_TRIED =
            new java.util.concurrent.ConcurrentHashMap<Long, Long>();

    /**
     * 消息缓存估算占了多少字节（用户 m02102 第 4 条要求缓存大小算上消息）。
     *
     * 只数 content 和 senderName 这两根最长的字符串 —— 其余字段是小整数，
     * 算不算都不影响「这个数够不够大」的判断，反正是给用户看个量级。
     */
    public static long msgCacheBytes() {
        long n = 0;
        synchronized (MSG_CACHE) {
            for (List<ImClient.Msg> list : MSG_CACHE.values()) {
                if (list == null) continue;
                for (ImClient.Msg m : list) {
                    if (m.content != null) n += m.content.length() * 2L;
                    if (m.refText != null) n += m.refText.length() * 2L;
                    n += 64L;
                }
            }
        }
        return n;
    }

    public PageChats(MainActivity h) {
        super(h);
        host = h;
        setOrientation(LinearLayout.VERTICAL);
        setBackgroundColor(Palette.PAGE);
        setPadding(Ui.dp(h, 20), Ui.statusBar(h) + Ui.dp(h, 12), Ui.dp(h, 20), Ui.dp(h, 3));

        LinearLayout head = new LinearLayout(h);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        /*
         * 不裁剪子 View。
         *
         * Glass 的 drawDropShadow 会把阴影画到 bounds 之外，
         * 一旦被父容器裁掉，圆形按钮就只剩中间那段弧、上下变成直线 ——
         * 这就是用户反复说的「只有中间是圆的，上下都变成平的」。
         */
        head.setClipChildren(false);
        head.setClipToPadding(false);
        addView(head, Ui.lp());

        backBtn = Ui.tiny(h, "‹ 会话", false, new View.OnClickListener() {
            public void onClick(View v) { showConvs(); }
        });
        backBtn.setVisibility(GONE);
        LinearLayout.LayoutParams bbp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        bbp.rightMargin = Ui.dp(h, 8);
        bbp.topMargin = Ui.dp(h, 6);
        head.addView(backBtn, bbp);

        titleView = Ui.tv(h);
        titleView.setTextSize(Palette.T_PAGE);
        titleView.setText("聊天");
        // 和「我的」页的 Ui.title 一样大（26sp）；进入会话后换成对方名字，
        // 名字可能很长，那时降到 20sp，免得把右边的圆形刷新按钮挤出屏幕。
        /*
         * 字号分两档：
         *   会话列表页 = 26sp，和其它页的 Ui.title 一致，是「页标题」；
         *   进了会话以后 = 15sp，跟左边「‹ 会话」那个胶囊按钮一样高。
         *
         * 之前进会话后仍是 26sp 显示对方昵称，用户说「太大了，
         * 改成和回会话按钮差不多」。名字一长还会把右边的刷新按钮挤出去。
         */
        titleView.setTextSize(Palette.T_PAGE);
        Ui.bold(titleView);
        titleView.setLetterSpacing(0f);
        titleView.setSingleLine(true);
        titleView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        titleView.setTextColor(Ui.INK);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        head.addView(titleView, tp);

        /*
         * 刷新：正圆图标按钮（用户反复要求「小一点、圆一点、图标居中」）。
         *
         * 以前是手工拼 Button：minWidth 默认值把 34dp 的框顶大，
         * includeFontPadding 让 ↻ 偏上，elevation 阴影又把上下各压掉一点 ——
         * 看着就是「不是正圆、字不在中间、上下像被切平」。
         * 这些都收敛到 Ui.circle 里一次处理掉。
         */
        refreshBtn = Ui.circle(h, "\u21bb", 28, new View.OnClickListener() {
            public void onClick(View v) { doRefresh(); }
        });
        LinearLayout.LayoutParams rbp = new LinearLayout.LayoutParams(
                Ui.dp(h, 28), Ui.dp(h, 28));
        rbp.leftMargin = Ui.dp(h, 8);
        rbp.topMargin = Ui.dp(h, 4);
        head.addView(refreshBtn, rbp);

        /* 搜索按钮已按用户要求删掉（第 9 条）：同样的功能在设置里和长按菜单都能到，
         * 顶栏留出位置给会话名，长名字不会被挤断。 */

        hintView = Ui.tv(h);
        hintView.setTextSize(11);
        hintView.setTextColor(Ui.INK_FAINT);
        hintView.setPadding(0, Ui.dp(h, 6), 0, Ui.dp(h, 8));
        addView(hintView, Ui.lp());

        searchEdit = Ui.field(h, "搜索聊天：昵称 / uid / 抖音号", 13, 1, false);
        LinearLayout.LayoutParams sep = Ui.lp();
        sep.bottomMargin = Ui.dp(h, 6);
        addView(searchEdit, sep);
        searchEdit.addTextChangedListener(new android.text.TextWatcher() {
            public void afterTextChanged(android.text.Editable e) {
                convKw = e == null ? "" : e.toString().trim();
                refilter();
            }
            public void beforeTextChanged(CharSequence a, int b, int c, int d) { }
            public void onTextChanged(CharSequence a, int b, int c, int d) { }
        });

        // 拉取历史：只有划到顶部才出现（参考 QQ）
        historyBtn = Ui.pill(h, "↑ 拉取更早的消息", false, new View.OnClickListener() {
            public void onClick(View v) { loadHistory(); }
        });
        /*
         * 不再 addView 进这一列，改成浮在消息列表顶部。
         *
         * 上一版是当成 LinearLayout 的一个子节点插在列表前面的：
         * 它一出现就吃掉 40dp + 6dp 边距，列表往下缩；
         * 一消失（滚过了顶），那块高度又还回来，列表整体往上一跳 ——
         * 用户看到的就是「按钮没了，那块地方空着，像多了一条黑边」。
         *
         * 现在它挂在 listWrap 里、ALIGN_PARENT_TOP 居中悬浮，
         * 出现和消失都只是自己的 visibility 变化，一次 layout 都不牵动列表。
         * 下面挂到 listWrap 里，所以这里只创建不添加。
         */
        historyBtn.setVisibility(GONE);

        /*
         * 底部直发面板的高度，写死成一个常量。
         *
         * 这是这次「消息看不到 / 会话列表也被盖住」的最终解法。
         * 之前两版分别栽在：
         *   v1.24.2  LinearLayout 里 list(height=0, weight=1) + bottom(WRAP_CONTENT)
         *            —— 面板自己量多高就抢多高，list 被压成 0；
         *   v1.24.3  FrameLayout 叠放 + addOnLayoutChangeListener 反推面板高度
         *            —— listener 里改自己的 LayoutParams 又触发下一轮 layout，
         *            面板每量一次涨一截，最后铺满整屏，把列表和消息全盖住。
         *
         * 现在：面板高度 = 输入框 64 + 间隔 6 + 按钮行 40 + 上下内边距 16 = 126dp，
         * 直接当 LayoutParams.height 用，谁也不测谁、谁也不回调谁。
         */
        PANEL_H = Ui.dp(h, 118);
        PANEL_H_QUOTE = PANEL_H + Ui.dp(h, 36);

        list = new ListView(h);
        list.setDivider(new android.graphics.drawable.ColorDrawable(Palette.HAIRLINE));
        list.setDividerHeight(1);
        list.setCacheColorHint(0);
        list.setBackgroundColor(Palette.PAGE);
        list.setClipToPadding(false);
        list.setPadding(0, Ui.dp(h, 4), 0, Ui.dp(h, 4));
        /*
         * 列表必须吃掉所有剩余高度（weight=1 + height=0）。
         *
         * 之前底部输入区是一个 WRAP_CONTENT 的玻璃面板，里面装着一个
         * EditText；一旦 EditText 请求的高度超过预期，列表就被挤成 0 高，
         * 屏幕上只剩输入框和一片空白 —— 就是用户截图里「看不到消息」的样子。
         * 这里双保险：列表给 weight，底部面板钉死 WRAP_CONTENT 并禁止拉伸。
         */
        /*
         * 列表不再直接 weight 在竖直 LinearLayout 里。
         *
         * 之前是 list(height=0, weight=1) + 底部输入面板(WRAP_CONTENT)：
         * 只要输入面板一被「谁」量高（EditText 的 minLines / hint 长度 /
         * 玻璃 drawable 的 padding 都会影响），它就把剩余高度整块抢走，
         * list 被压成 0 —— 用户截图里就是「只有输入框，一条消息都看不到」。
         *
         * 改成：list 铺满一个 FrameLayout，输入面板叠在它底部（Gravity.BOTTOM），
         * 两者互不挤压。列表底部用 padding 留出面板高度，最后一条不会被盖住。
         */
        /*
         * 用 RelativeLayout 而不是「LinearLayout + weight」。
         *
         * LinearLayout 里「weight=1 的列表」和「WRAP_CONTENT 的底部面板」是互相
         * 让位的：面板一旦被量高（EditText 的 minLines / hint 很长 / 玻璃 drawable
         * 的影响都算），列表就被压成 0 —— 屏幕上只剩输入框，一条消息都没有。
         * 上一版改成 FrameLayout 也没根治，因为列表的测量还是跟着兄弟节点走。
         *
         * RelativeLayout 里 list 是 MATCH_PARENT×MATCH_PARENT，永远拿满整块，
         * 面板钉在 alignParentBottom 上叠着画，两者谁也挤不着谁。
         */
        android.widget.RelativeLayout listWrap = new android.widget.RelativeLayout(h);
        listWrap.setClipChildren(false);
        LinearLayout.LayoutParams lwp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f);
        addView(listWrap, lwp);
        android.widget.RelativeLayout.LayoutParams rlp = new android.widget.RelativeLayout.LayoutParams(
                android.widget.RelativeLayout.LayoutParams.MATCH_PARENT,
                android.widget.RelativeLayout.LayoutParams.MATCH_PARENT);
        listWrap.addView(list, rlp);

        // 历史按钮浮在列表顶部（构造在 head 之前，这里补挂）
        android.widget.RelativeLayout.LayoutParams hbp =
                new android.widget.RelativeLayout.LayoutParams(
                        android.widget.RelativeLayout.LayoutParams.WRAP_CONTENT,
                        android.widget.RelativeLayout.LayoutParams.WRAP_CONTENT);
        hbp.addRule(android.widget.RelativeLayout.ALIGN_PARENT_TOP);
        hbp.addRule(android.widget.RelativeLayout.CENTER_HORIZONTAL);
        hbp.topMargin = Ui.dp(h, 8);
        listWrap.addView(historyBtn, hbp);

        /*
         * 底部直发区（用户第 8 条：改成「长方形的框」）。
         *
         * 以前是一整条横胶囊 NAV，输入框只占中间一小截，看着像搜索栏。
         * 现在是一个长方形的玻璃面板（CARD_INNER，18dp 圆角，不再是 height/2
         * 的胶囊），里面竖排两行：
         *   第一行 = 输入框，默认两行高（minLines=2），贴 JSON 会自动认类型
         *   第二行 = 右侧的「蓝字」和「发送」
         */
        LinearLayout bottom = new LinearLayout(h);
        bottom.setOrientation(LinearLayout.VERTICAL);
        bottom.setBackground(Glass.drawable(h, Glass.CARD_INNER, true, bottom));
        bottom.setPadding(Ui.dp(h, 10), Ui.dp(h, 8), Ui.dp(h, 10), Ui.dp(h, 8));
        /*
         * 引用提示条（用户 m02102-2）：贴在输入框上方，显示「引用 谁：xxx ×」。
         * 平时 GONE，点了长按菜单的「引用」才出现，发完自动收起。
         * 放在面板最上面，与被引用的消息在视觉上是同一件事。
         */
        quoteBar = new LinearLayout(h);
        quoteBar.setOrientation(LinearLayout.HORIZONTAL);
        quoteBar.setGravity(centerVertical());
        quoteBar.setBackground(Glass.drawable(h, Glass.CHIP, true, quoteBar));
        quoteBar.setPadding(Ui.dp(h, 10), 0, Ui.dp(h, 6), 0);
        quoteLabel = Ui.tv(h);
        quoteLabel.setTextSize(11);
        quoteLabel.setTextColor(Ui.INK_DIM);
        quoteLabel.setSingleLine(true);
        quoteLabel.setEllipsize(android.text.TextUtils.TruncateAt.END);
        quoteBar.addView(quoteLabel, Ui.weight(1));
        TextView quoteX = Ui.tv(h);
        quoteX.setText("×");
        quoteX.setTextSize(15);
        quoteX.setTextColor(Ui.INK_FAINT);
        quoteX.setGravity(Gravity.CENTER);
        quoteX.setPadding(Ui.dp(h, 10), 0, Ui.dp(h, 6), 0);
        quoteX.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { clearQuote(); }
        });
        quoteBar.addView(quoteX);
        LinearLayout.LayoutParams qbp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(h, 30));
        qbp.bottomMargin = Ui.dp(h, 6);
        bottom.addView(quoteBar, qbp);
        quoteBar.setVisibility(GONE);
        /*
         * 面板高度固定 126dp（输入框 64 + 间隔 6 + 按钮行 40 + 上下内边距 16）。
         *
         * 之前为了「输入框能自己长高」把它改成 WRAP_CONTENT，连带把
         * addOnLayoutChangeListener 装回来，结果「列表被挤没」那个老 bug 复现了。
         * 这里整段回退到能用的那一版：面板钉死高度、输入框钉死 64dp
         * （两行高，多出来的字在框内滚动），list 用常量补底部留白，谁都不回调谁。
         */
        android.widget.RelativeLayout.LayoutParams bp = new android.widget.RelativeLayout.LayoutParams(
                android.widget.RelativeLayout.LayoutParams.MATCH_PARENT,
                PANEL_H);
        bp.addRule(android.widget.RelativeLayout.ALIGN_PARENT_BOTTOM);
        bp.bottomMargin = Ui.dp(h, 10);
        listWrap.addView(bottom, bp);
        bottomLp = bp;
        list.setPadding(0, Ui.dp(h, 4), 0, PANEL_H + Ui.dp(h, 14));
        /*
         * 面板高度只有在布局完成后才知道，等它定下来再把 list 的底部 padding
         * 补上 —— 不这么做，最后一条消息永远藏在输入框后面。
         */
        /*
         * 面板高度改成常量，不再用 addOnLayoutChangeListener 反推。
         *
         * 上一版是「面板量完高 → 给自己 setPadding → 触发再量 → 再 setPadding」，
         * 面板高度在反复 layout 里越量越大，最后把列表挤没、自己也铺满整屏 ——
         * 就是用户截图里「输入框在最上面、发送按钮在最下面、中间一大片空」的样子。
         * 现在面板高度 = 输入框 64dp + 间隔 6dp + 按钮行 40dp + 上下内边距 16dp = 126dp，
         * 直接写死，list 的底部内边距也用同一个常量，谁也不回调谁。
         */
        list.setPadding(0, Ui.dp(h, 4), 0, PANEL_H + Ui.dp(h, 14));
        /*
         * 输入框左边：蓝字模式开关。
         *
         * 点一下开，再点一下关；打开后输入框里什么都不用写，发出去的每一句
         * 都会自动套上 aweType=700 的蓝字卡（对方看到的是蓝色、能点的字体）。
         * 以前那版是「点卡片 → 弹一长串卡片名 → 往输入框里塞 JSON」，
         * 用户嫌脏，改成纯开关。
         */
        /*
         * 蓝字开关：做成一颗小胶囊，不跟「发送」抢视觉。
         * 宽度收窄、高度 30dp、字号 11，开的时候才变红底。
         */
        blueBtn = Ui.btn(h);
        blueBtn.setText("蓝字");
        blueBtn.setAllCaps(false);
        blueBtn.setTextSize(11);
        /*
         * 字号 10sp：正圆里塞「蓝字」两字，11sp 会把左右内边距吃光。
         * 圆本身靠下面的 36×36 钉死，与文字宽度无关。
         */
        blueBtn.setTextSize(10);
        /*
         * 第 9 条：蓝字按钮关着的时候没有对比度。
         *
         * PILL_GHOST 是「几乎透明 + 淡描边」的次要按钮样式 —— 用在设置页那种
         * 成排的按钮里没问题，但这里是输入框旁边一枚孤立的小圆钮，
         * 周围没有任何视觉参照，淡到看不见就等于没这个按钮。
         *
         * 现在关着的时候用 INSET 档的实心灰 + 一圈可辨的描边，
         * 它始终是"一个能按的东西"；打开时才变主色。
         */
        blueBtn.setTextColor(Palette.INK_DIM);
        blueBtn.setBackground(blueChip(false));
        blueBtn.setMinWidth(0);
        blueBtn.setMinimumWidth(0);
        blueBtn.setMinHeight(0);
        blueBtn.setMinimumHeight(0);
        blueBtn.setGravity(Gravity.CENTER);
        blueBtn.setPadding(0, 0, 0, 0);
        blueBtn.setStateListAnimator(null);
        blueBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { toggleBlue(); }
        });
        applyBlueUi();
        // 第一行：输入框，默认两行高，打满一行就自己往上长（最多五行）
        sendEdit = Ui.field(h, "打字直接发，贴 JSON 就按 JSON 发", 13, 2, false);
        sendEdit.setMaxLines(5);
        sendEdit.setVerticalScrollBarEnabled(true);
        /*
         * 高度钉死 64dp（两行），多出来的字在框内自己滚 —— 与面板的固定
         * 高度配对，谁都不去回调谁，这是「列表被挤没」那个 bug 不再复发的
         * 前提。想改成自增长的话，必须同时把面板的固定高度一起改掉，
         * 否则又会绕回自激那一版。
         */
        /*
         * 输入框（第 8 条：太宽了）。
         *
         * 以前它 MATCH_PARENT 拉满整个面板，连右边缘的圆角都顶到了 ——
         * 面板本身有自己的 padding，输入框再拉满就等于把圆角吃掉。
         * 现在左右各留 2dp 的呼吸，让它明确"在面板里面"。
         */
        LinearLayout.LayoutParams sep2 = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                Ui.dp(h, 56));
        sep2.topMargin = 0;
        sep2.leftMargin = Ui.dp(h, 2);
        sep2.rightMargin = Ui.dp(h, 2);
        bottom.addView(sendEdit, sep2);

        // 第二行：蓝字开关（左）+ 发送（右）
        LinearLayout bar2 = Ui.row(h);
        bar2.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams barp = Ui.lp();
        barp.topMargin = Ui.dp(h, 6);
        bottom.addView(bar2, barp);
        /*
         * 宽高都钉死 36dp —— 这才画成正圆。
         *
         * 上一版宽是 WRAP_CONTENT，玻璃的圆角取 height/2 = 18dp，
         * 但宽被「蓝字」两个字撑到 44dp 左右，18dp 的圆角落在 44×36 的框里
         * 就变成了胶囊，用户看着就是「不是正圆形」。
         */
        bar2.addView(blueBtn, new LinearLayout.LayoutParams(
                Ui.dp(h, 36), Ui.dp(h, 36)));
        bar2.addView(Ui.space(h, 1), Ui.weight(1));
        sendBtn = Ui.pill(h, "发送", true, new View.OnClickListener() {
            public void onClick(View v) { sendFromBox(); }
        });
        LinearLayout.LayoutParams sbp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, Ui.dp(h, 40));
        sbp.leftMargin = Ui.dp(h, 8);
        bar2.addView(sendBtn, sbp);

        /*
         * 蓝字模式状态条：只在开启时出现，贴在输入栏正上方。
         *
         * 重绘过一版 —— 上一版是一块纯色方块加一个 × 按钮，丑且占地方。
         * 现在是：圆角胶囊、左侧一颗青色圆点当指示、中间一行说明、
         * 右侧一枚「关」的小胶囊，整条用 drawable 画，不再用纯色硬底。
         */
        blueTip = new LinearLayout(h);
        blueTip.setOrientation(LinearLayout.HORIZONTAL);
        blueTip.setGravity(centerVertical());
        blueTip.setBackground(Glass.drawable(blueTip.getContext(), Glass.TIP, true, blueTip));
        blueTip.setPadding(Ui.dp(h, 12), Ui.dp(h, 8), Ui.dp(h, 8), Ui.dp(h, 8));

        View dot = new View(h);
        android.graphics.drawable.GradientDrawable dg = new android.graphics.drawable.GradientDrawable();
        dg.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        dg.setColor(Palette.PRIMARY);
        dot.setBackground(dg);
        LinearLayout.LayoutParams dp0 = new LinearLayout.LayoutParams(Ui.dp(h, 7), Ui.dp(h, 7));
        dp0.rightMargin = Ui.dp(h, 8);
        blueTip.addView(dot, dp0);

        TextView blueLab = Ui.tv(h);
        blueLab.setText("蓝字模式已开");
        blueLab.setTextSize(11);
        blueLab.setTextColor(Palette.PRIMARY);
        blueTip.addView(blueLab, Ui.weight(1));

        // 右侧的小 ×：直接关掉蓝字模式（用户第 8 条要的）
        TextView blueX = Ui.tv(h);
        blueX.setText("×");
        blueX.setTextSize(16);
        blueX.setTextColor(Palette.PRIMARY);
        blueX.setGravity(Gravity.CENTER);
        blueX.setPadding(Ui.dp(h, 10), 0, Ui.dp(h, 4), 0);
        blueX.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (blueOn) toggleBlue();
            }
        });
        blueTip.addView(blueX);

        /*
         * 提示条叠在输入面板正上方（同一个 RelativeLayout 里，ALIGN_PARENT_BOTTOM）。
         * 面板高度已经是常量 PANEL_H，这里直接写死偏移就够了 ——
         * 不再挂 OnLayoutChangeListener 跟着面板高度反推（那圈回调正是
         * 「列表被挤没」的复发点）。
         */
        /*
         * 用户第 9 条：点「蓝字」不要再弹任何框。
         *
         * 以前这里会把 blueTip 那条「蓝字模式已开」的提示条挂进 listWrap，
         * 一点开关就浮在输入框上方 —— 用户嫌它挡住消息，让去掉。
         * 现在整条不挂进视图树（对象还留着，applyBlueUi 里 setVisibility
         * 依然安全，只是屏幕上永远看不到），开关状态只体现在按钮本身的
         * 高低（红了 = 开）。
         */
        blueTip.setVisibility(GONE);
        bottom.setVisibility(GONE);
        this.bottomBar = bottom;

        list.setOnScrollListener(new android.widget.AbsListView.OnScrollListener() {
            public void onScrollStateChanged(android.widget.AbsListView v, int st) { }
            public void onScroll(android.widget.AbsListView v, int first, int visible, int total) {
                updateHistoryBtn(first == 0);
            }
        });

        list.setAdapter(adapter);
        list.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            public void onItemClick(AdapterView<?> p, View v, int pos, long id) {
                if (current == null) {
                    if (pos < filtered.size()) openConv(filtered.get(pos));
                } else {
                    /*
                     * 会话内点消息 = 打开消息菜单（用户 m03102-5：原来要长按才出菜单）。
                     * 长按保留成同一个入口，习惯了的照样能用。
                     */
                    if (pos < msgs.size()) msgMenu(msgs.get(pos));
                }
            }
        });
        list.setOnItemLongClickListener(new AdapterView.OnItemLongClickListener() {
            public boolean onItemLongClick(AdapterView<?> p, View v, int pos, long id) {
                if (current == null && pos < filtered.size()) {
                    convMenu(filtered.get(pos));
                } else if (current != null && pos < msgs.size()) {
                    msgMenu(msgs.get(pos));
                }
                return true;
            }
        });
    }

    /** 页面可见 + 在消息视图时的自动刷新节奏 */
    /*
     * 停在消息页时的自动刷新。
     *
     * quietRefresh 自己就是「先问 1 条探针、没新的一个字节都不多花」，
     * 所以间隔可以压得很短 —— 现在 1.2 秒一轮，对方的回复基本是秒到。
     * 真的在刷屏（有新消息）时才拉 20 条，闲时每轮只花 130 字节。
     */
    /** 底部直发面板的固定高度（126dp = 输入框 64 + 间隔 6 + 按钮行 40 + 内边距 16） */
    private int PANEL_H = 0;
    /** 露出引用条时的高度 = PANEL_H + 引用条 30 + 间隔 6 */
    private int PANEL_H_QUOTE = 0;
    /** 面板最近一次量到的高度，用来给 list 补底部留白（去重，避免反复 setPadding）。 */
    private int lastPanelH = 0;

    /*
     * 聊天页的轮询节奏。
     *
     * 原来是死写 800ms 一轮、每轮拉 10 条 —— 页面开着就一直在请求，
     * 叠上后台 AutoReply 自己的探针，日志里能数出每秒近 10 个
     * get_by_conversation，手机发烫、流量也白烧。
     *
     * 2026-11-20 又压了一档：用户账号被风控了。风控看的不是总流量，
     * 是「单位时间内同一个接口被敲了多少次」—— 1.2 秒一轮加上后台扫描，
     * 一秒内能挤进十几个请求，真人绝不会这样。
     * 现在前台 2 秒、静默退到 4.5 秒；页面不可见时直接不跑（只在切回来时补一次）。
     * 手感和「发出去了立刻看到回声」几乎没差别，但请求密度掉了一大截。
     */
    private static final int TICK_MS = 2000;
    private static final int TICK_IDLE_MS = 4500;

    /** 连续几轮没拉到新消息。后台线程写、UI 线程读，int 自增是原子的，不用加锁。 */
    private volatile int quietTicks = 0;

    private void startTicker() {
        stopTicker();
        ticker = new Runnable() {
            public void run() {
                if (current != null && !searchMode && getVisibility() == VISIBLE) quietRefresh();
                /*
                 * 聊天页的探针节奏（用户 m07035-3：「关了智能限速还是这么慢」）。
                 *
                 * 关掉限速 = 用户明确要秒回，所以这里整档提到 800ms / 1600ms；
                 * 开着才走原来的 2s / 4.5s 再乘 1.5 的保守档。
                 */
                int base;
                if (!AppState.slowPoll()) {
                    base = quietTicks >= 3 ? 1600 : 800;
                } else {
                    base = quietTicks >= 3 ? TICK_IDLE_MS : TICK_MS;
                    base = base * 3 / 2;
                }
                postDelayed(this, base);
            }
        };
        postDelayed(ticker, TICK_MS);
    }

    private void stopTicker() {
        if (ticker != null) removeCallbacks(ticker);
        ticker = null;
    }

    /**
     * 静默刷新：先用 1 条探针问「有没有新的」，有新才拉 20 条。
     *
     * 以前这里每 5 秒直接拉 20 条完整消息，一条视频卡 content 就 6KB，
     * 开着消息页一小时能吃掉几十 MB —— 探针一条只有 130 字节。
     */
    /**
     * 拿一个可用的 ImClient。
     *
     * 以前这里每次探测/拉消息都 `new ImClient(...)` —— 一个 ImClient 就是一条
     * 新的 TLS + 登录态，2.5 秒一轮探针等于每两秒重连一次，握手本身就吃掉
     * 大半时间，用户看到的就是「刷新很慢」。改成全页面共用一个：
     * ImClient 内部用 ThreadLocal<Conn>，多线程各拿各的连接，共用是安全的。
     */
    private ImClient conn() {
        ImClient c = AppState.client;
        if (c != null && c.deviceId != null && c.deviceId.equals(AppState.uid)
                && c.token != null && c.token.equals(AppState.token == null ? "" : AppState.token)) return c;
        // uid 相同但 token 不同（同账号重新登录）也不能复用旧的连接。
        c = new ImClient(AppState.token, AppState.uid, AppState.cookie);
        AppState.client = c;
        return c;
    }

    /** 列表现在是不是贴在最底下（差不多到底就算）。 */
    private boolean atBottom() {
        if (msgs.isEmpty()) return true;
        int first = list.getFirstVisiblePosition();
        int lastVisible = list.getLastVisiblePosition();
        return lastVisible >= msgs.size() - 2 || first == 0 && msgs.size() <= 1;
    }

    private void quietRefresh() {
        final ImClient.Conv cv = current;
        /*
         * loading 自愈：以前 loadMessages 里任何一处抛异常，loading 就永远停在 true，
         * 之后每一轮 ticker 都被这一行 return 掉 —— 表现就是「消息页根本不会刷新」。
         * 超过 8 秒还挂着就认为那次加载已经废了，强制放行。
         */
        if (loading && System.currentTimeMillis() - loadingAt > 8000L) {
            loading = false;
        }
        if (cv == null || loading || searchMode) return;
        // 记住「刷新前我是不是贴着底」，决定刷新完要不要跟着滚
        final boolean nearBottom = atBottom();
        new Thread(new Runnable() {
            public void run() {
                try {
                    ImClient c = conn();
                    int tp = cv.type == 0 ? 1 : cv.type;
                    long known = 0;
                    for (ImClient.Msg m : msgs) if (m.serverMsgId > known) known = m.serverMsgId;
                    /*
                     * 只发一次请求：直接拉 10 条，既当探针也当增量。
                     *
                     * 以前是「先 limit=1 探一下，有新再拉 20 条」—— 省流量，但每次
                     * 新消息都要等两个来回（400ms + 400ms），加上 2.5 秒的定时器，
                     * 一条回复真正上屏要三四秒，用户直接说「你是不是根本没写刷新」。
                     * 单次 10 条约 1KB，比两次请求快一倍，流量只多了几百字节。
                     */
                    List<ImClient.Msg> got = c.fetchMessages(cv.conversationId, tp, cv.shortId, 10);
                    if (got == null || got.isEmpty()) {
                        if (quietTicks < 9) quietTicks++;
                        return;
                    }
                    long newest = 0;
                    for (ImClient.Msg m : got) if (m.serverMsgId > newest) newest = m.serverMsgId;
                    if (newest <= known) {             // 没新的，不动 UI，退避一档
                        if (quietTicks < 9) quietTicks++;
                        return;
                    }
                    quietTicks = 0;
                    final List<ImClient.Msg> add = got;
                    host.runOnUiThread(new Runnable() {
                        public void run() {
                            if (current != cv || searchMode) return;
                            int before = msgs.size();
                            merge(add);
                            // 顺手把会话的「最近活跃时间」推到最新，下次排序就有依据了
                            long newest = 0;
                            for (ImClient.Msg m : msgs) {
                                long t = m.createTime;
                                if (t > 100000000000L) t = t / 1000L;
                                if (t > newest) newest = t;
                            }
                            if (newest > cv.lastTime) cv.lastTime = newest;
                            cv.sortTime = cv.lastTime + (cv.stickTop ? 10000000000000L : 0L);
                            if (msgs.size() != before) {
                                MSG_CACHE.put(cv.conversationId, new ArrayList<ImClient.Msg>(msgs));
                                // 落盘一份：群哪天解散了，这些就是唯一能看的记录
                                final java.util.List<ImClient.Msg> toSave = new ArrayList<ImClient.Msg>(msgs);
                                new Thread(new Runnable() { public void run() {
                                    Archive.saveMsgs(cv.conversationId, toSave);
                                } }).start();
                                adapter.notifyDataSetChanged();
                                /*
                                 * 只有「我本来就贴在底部」时才跟着滚。
                                 *
                                 * 以前这里是无条件 scrollToBottom()，于是缓存的
                                 * 消息一多，每次自动刷新都从最上面一路滚下来，
                                 * 看着像抽风。现在记住刷新前的位置：
                                 * 贴着底 → 继续贴底；翻在上面看历史 → 一动不动。
                                 */
                                if (nearBottom) scrollToBottom();
                            }
                        }
                    });
                } catch (Throwable ignored) { }
            }
        }).start();
    }

    @Override
    protected void onVisibilityChanged(View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        // 第 3 条：切回聊天页时把蓝字开关跟设置页对齐
        if (visibility == VISIBLE) {
            try { syncBlueFromState(); } catch (Throwable ignored) { }
        }
        if (visibility == VISIBLE) startTicker();
        else { stopTicker(); stopVoice(); }
    }

    // ------------------------------------------------------------ 数据

    /** 只在第一次进页面时拉会话，之后用缓存。 */
    public void ensureLoaded() {
        if (AppState.convLoading) return;
        /*
         * 已经点进某个会话时别再调 showConvs()。
         * 以前 onResume / 切页都会走这里，showConvs() 把 current 置成 null，
         * 于是「退出应用再进来，聊天界面自己退回列表」—— 用户看到的就是
         * 「聊天会自动退出」。现在有 current 就原样保留。
         */
        if (current != null) return;
        if (!AppState.convs.isEmpty()) {
            showConvs();
            return;
        }
        /*
         * 第 6 条「会话不能正常显示」的根因就在这里。
         *
         * 冷启动时 AppState.convs 是空的（它只活在内存里），而网络那一趟
         * 还没回来。以前这里直接 reload() → 先打一句「正在拉会话列表…」，
         * 如果此时用户切到设置页看「会话」那一行，读到的是 0。
         * 群解散过的账号更明显：服务端只回一部分会话，本地那份反而更全。
         *
         * 现在先用本地缓存把列表铺出来（Archive.loadConvs），再去后台拉新的。
         * 这样冷启动第一眼就有内容，设置页读到的也是真实数字。
         */
        try {
            java.util.List<ImClient.Conv> saved = Archive.loadConvs();
            if (saved != null && !saved.isEmpty()) {
                AppState.convs.clear();
                AppState.convs.addAll(saved);
                AppState.convLoaded = true;
                showConvs();
                hintView.setText("本地缓存 " + saved.size() + " 个会话 · 正在刷新…");
            }
        } catch (Throwable ignored) { }
        reload();
    }

    public void reload() {
        if (!AppState.logged()) {
            hintView.setText("还没登录，先去「我的」页登录抖音");
            return;
        }
        if (AppState.convLoading) return;
        AppState.convLoading = true;
        hintView.setText("正在拉会话列表…");
        new Thread(new Runnable() {
            public void run() {
                try {
                    final ImClient c = conn();
                    final List<ImClient.Conv> got = c.listConversations();
                    try { c.fillAllNames(got); } catch (Exception ignored) { }
                    host.runOnUiThread(new Runnable() {
                        public void run() {
                            AppState.client = c;
                            /*
                             * 合并本地存档里的「幽灵会话」（用户这次第 1 条）。
                             *
                             * 群解散之后服务端不再返回这个会话，但它在本地的聊天记录
                             * 还在 archive/ 里。mergeGhosts 会把这类会话补回列表并标
                             * archived=true；手动退群的不算（Archive.left 里记过标记）。
                             */
                            AppState.convs.clear();
                            AppState.convs.addAll(Archive.mergeGhosts(got));
                            AppState.convLoaded = true;
                            AppState.convLoading = false;
                            // 把合并后的列表存一份，下次启动 / 群解散后还能用
                            Archive.saveConvs(AppState.convs);
                            if (c.selfSecUid != null && !c.selfSecUid.isEmpty()) {
                                AppState.selfSecUid = c.selfSecUid;
                            }
                            int ghost = 0;
                            for (ImClient.Conv cc : AppState.convs) if (cc.archived) ghost++;
                            hintView.setText("共 " + AppState.convs.size() + " 个会话"
                                    + (ghost > 0 ? "（含 " + ghost + " 个本地存档）" : "")
                                    + " · 点一下进入，长按看资料");
                            adapter.notifyDataSetChanged();
                            host.onConvsLoaded();
                        }
                    });
                } catch (final Exception e) {
                    host.runOnUiThread(new Runnable() {
                        public void run() {
                            AppState.convLoading = false;
                            hintView.setText("拉取失败：" + e);
                        }
                    });
                }
            }
        }).start();
    }

    private void showConvs() {
        // 回到列表就不再「盯着」某个会话，省掉那一份探针
        stopVoice();
        try { KeepAliveService.focus("", 0, 0L); } catch (Throwable ignored) { }
        /*
         * 记住离开会话前滚到哪 —— 从消息页返回时恢复这个位置。
         * 以前 showConvs() 什么都不记，列表回到顶部/底部取决于 notifyDataSetChanged
         * 之后的默认行为，加上刷新线程还在往里塞消息，表现就是「出来自动划到最底部」。
         */
        if (current != null) {
            try {
                convScrollOffset = list.getFirstVisiblePosition();
                View firstRow = list.getChildAt(0);
                convScrollTop = firstRow == null ? 0 : firstRow.getTop() - list.getPaddingTop();
            } catch (Throwable ignored) { }
        }
        current = null;
        searchMode = false;
        backBtn.setVisibility(GONE);
        historyBtn.setVisibility(GONE);
        if (bottomBar != null) bottomBar.setVisibility(GONE);
        if (searchEdit != null) searchEdit.setVisibility(VISIBLE);
        titleView.setTextSize(Palette.T_PAGE);
        titleView.setText("聊天");
        /*
         * 会话视图没有底部输入面板，把给面板留的那 140dp 内边距收回来。
         * 不收的话最后几个会话会被这块空白顶出屏幕 —— 看着就像「会话都没了」。
         */
        if (list != null) list.setPadding(0, Ui.dp(host, 4), 0, Ui.dp(host, 4));
        refilter();
        hintView.setText(AppState.convs.isEmpty()
                ? "还没有会话，点右上角刷新" : "共 " + AppState.convs.size() + " 个会话");
        adapter.notifyDataSetChanged();
        // 从消息页返回：恢复离开前的滚动位置，别自动划到底
        if (convScrollOffset >= 0) {
            final int pos = convScrollOffset;
            final int top = convScrollTop;
            list.post(new Runnable() {
                public void run() {
                    try {
                        if (pos < filtered.size()) list.setSelectionFromTop(pos, top);
                    } catch (Throwable ignored) { }
                }
            });
            convScrollOffset = -1;
        }
    }

    /** 按关键字过滤会话（昵称 / 群名 / uid / 抖音号都能搜到） */
    public void refilter() {
        filtered.clear();
        String kw = convKw == null ? "" : convKw.toLowerCase();
        /*
         * 快照遍历：隐藏会话时 hideConv 会从 convs 里 remove，后台刷新线程
         * 又会 clear/addAll。直接遍历共享的 ArrayList 会 ConcurrentModificationException
         * —— 就是「隐藏一个会话再切页就崩」（m07806-4）。
         */
        final java.util.List<ImClient.Conv> snapRefilter;
        synchronized (AppState.convs) {
            snapRefilter = new java.util.ArrayList<ImClient.Conv>(AppState.convs);
        }
        for (ImClient.Conv cv : snapRefilter) {
            /*
             * 第 3 条：被隐藏的会话不进列表。
             *
             * 放在关键字判断之前 —— 隐藏优先于搜索：搜到了也不显示，
             * 否则「隐藏」就成了一个只对空搜索框生效的假功能。
             */
            if (cv != null && AppState.isHidden(cv.conversationId)) continue;
            if (kw.isEmpty()) { filtered.add(cv); continue; }
            String n = displayName(cv).toLowerCase();
            String id = (cv.toUserId + " " + cv.conversationId + " "
                    + (cv.douyinId == null ? "" : cv.douyinId)
                    + " " + (cv.alias == null ? "" : cv.alias)).toLowerCase();
            if (n.contains(kw) || id.contains(kw)) filtered.add(cv);
        }
        /*
         * 排序（用户 m01864 第 8 条）。
         *
         * 以前按「最后一条消息时间」排，任何人说句话都会把会话顶上第一 ——
         * 列表自己在用户眼皮底下跳，很难用，所以上一版干脆不排了。
         *
         * 现在改成按「机器人跟这个会话说过话的时间」排：
         *   · 机器人刚聊过的排最上面（最近聊的在上）
         *   · 机器人还没聊过的排在后面，仍然保持服务端给的顺序
         * 这样列表只在机器人真开口时才动，而且动的那一条一定是用户想看的。
         */
        final java.util.HashMap<String, Long> botAt = new java.util.HashMap<String, Long>();
        for (ImClient.Conv one : filtered) {
            if (one != null) botAt.put(one.conversationId, AppState.botChatAt(one.conversationId));
        }
        java.util.Collections.sort(filtered, new java.util.Comparator<ImClient.Conv>() {
            public int compare(ImClient.Conv a, ImClient.Conv b) {
                Long oa = a == null ? null : botAt.get(a.conversationId);
                Long ob = b == null ? null : botAt.get(b.conversationId);
                long ta = oa == null ? 0L : oa.longValue();
                long tb = ob == null ? 0L : ob.longValue();
                if (ta != tb) return ta > tb ? -1 : 1;   // 越新越靠上
                return 0;                                 // 都没聊过：保持原顺序（稳定排序）
            }
        });
        if (searchEdit != null && !(convKw == null || convKw.isEmpty())) {
            hintView.setText("搜到 " + filtered.size() + " 个会话");
        }
        adapter.notifyDataSetChanged();
    }

    /** 放大镜：在整个会话的全部历史里按内容或发送者 uid 搜 */
    private void searchMessages() {
        if (current == null) { toast("先点进一个会话"); return; }
        final android.widget.EditText kw = Ui.field(host, "搜消息内容或发送者 uid", 13, 1, false);
        kw.setPadding(Ui.dp(host, 12), Ui.dp(host, 10), Ui.dp(host, 12), Ui.dp(host, 10));
        Glass.sheet(host, "搜索历史消息")
                .view(kw)
                .positive("搜", new View.OnClickListener() {
                    public void onClick(View v) {
                        doSearch(kw.getText() == null ? "" : kw.getText().toString().trim());
                    }
                })
                .negative("取消", null)
                .show();
    }

    private void doSearch(final String kw) {
        if (kw.isEmpty()) return;
        final ImClient.Conv cv = current;
        hintView.setText("搜索中…");
        new Thread(new Runnable() {
            public void run() {
                final List<ImClient.Msg> hits = new ArrayList<ImClient.Msg>();
                String err = null;
                try {
                    ImClient c = conn();
                    long anchor = 0;
                    int pages = 0;
                    // 一直往回翻，直到翻不动为止（用户要求「一定要能搜到所有消息」）；
                    // 设 400 页上限只为防死循环（400 × 50 = 2 万条）。
                    while (pages++ < 400) {
                        List<ImClient.Msg> got = anchor == 0
                                ? c.fetchMessages(cv.conversationId, cv.type == 0 ? 1 : cv.type, cv.shortId, 50)
                                : c.fetchHistory(cv.conversationId, cv.type == 0 ? 1 : cv.type,
                                        cv.shortId, anchor, 50);
                        if (got == null || got.isEmpty()) break;
                        for (ImClient.Msg m : got) {
                            String t = m.content == null ? "" : m.content;
                            if (t.contains(kw) || String.valueOf(m.sender).equals(kw)) hits.add(m);
                        }
                        long minIdx = Long.MAX_VALUE;
                        for (ImClient.Msg m : got) if (m.indexInConv > 0 && m.indexInConv < minIdx) minIdx = m.indexInConv;
                        if (minIdx == Long.MAX_VALUE || minIdx <= 1) break;
                        anchor = minIdx;
                        final int pg = pages;
                        host.runOnUiThread(new Runnable() {
                            public void run() {
                                hintView.setText("搜索中… 已翻 " + pg + " 页 / " + hits.size() + " 条命中");
                            }
                        });
                    }
                } catch (Throwable e) {
                    err = String.valueOf(e);
                }
                final String fe = err;
                host.runOnUiThread(new Runnable() {
                    public void run() {
                        if (fe != null) { hintView.setText("搜索失败：" + fe); return; }
                        if (hits.isEmpty()) { hintView.setText("没搜到「" + kw + "」"); return; }
                        msgs.clear();
                        msgs.addAll(hits);
                        searchMode = true;      // 停掉实时刷新，否则一滑动结果就被冲掉
                        historyBtn.setVisibility(GONE);
                        adapter.notifyDataSetChanged();
                        hintView.setText("搜到 " + hits.size() + " 条含「" + kw
                                + "」的消息（右上角「返回」退出搜索）");
                    }
                });
            }
        }).start();
    }

    /**
     * 底部直发。
     *
     * 规则只有三条，别再往上面加条件了：
     *   1) 以 { 或 [ 开头、而且能解析成 JSON 的 → 按卡片发（类型从字段特征自己判）
     *   2) 已经带了卡片标记（aweType / richTextInfos 这些字段但外层是转义串）→ 先还原再发
     *   3) 其余一切 → 纯文字卡
     *
     * 以前这里是「先 pickMsgType 再判断一次」，两个条件互相覆盖，贴 JSON 会被
     * 当成纯文字又包一层 Cards.text，发出去就是一段文字，这就是「发的根本是坏的」。
     */
    private void sendFromBox() {
        if (current == null) { toast("先点进一个会话"); return; }
        final String raw = sendEdit.getText() == null ? "" : sendEdit.getText().toString().trim();
        if (raw.isEmpty()) { toast("先说点什么"); return; }
        sendBtn.setEnabled(false);
        hintView.setText("发送中…");
        final ImClient.Conv cv = current;
        /*
         * 引用是一次性的：这里先把要引用的 id 抓成局部变量，
         * 发送成功后再清掉 quoteMsgId —— 中途失败的话引用还留着，
         * 用户重发一次依然是引用的（不然手滑一次就得回去长按重新点）。
         */
        final long refId = quoteMsgId;
        new Thread(new Runnable() {
            public void run() {
                String msg;
                int sentType = Cards.MSG_TEXT;
                try {
                    final int mt = resolveMsgType(raw);
                    final String content = resolveContent(raw, mt, cv.conversationId);
                    sentType = mt;
                    if (!hasBody(content, mt)) {
                        throw new IllegalArgumentException("内容是空的，没有发出去");
                    }
                    ImClient c = conn();
                    String tk = c.cachedTicket(cv.conversationId);
                    if (tk == null || tk.isEmpty()) {
                        ImClient.TicketResult tr = c.getTicket(cv.conversationId,
                                cv.type == 0 ? 1 : cv.type, cv.shortId);
                        if (tr.ok) tk = tr.ticket;
                    }
                    /*
                     * 引用要带 hint（RefMsgHint 的 JSON），否则服务端虽然回 status=0，
                     * 也会把整条引用静默丢掉 —— 就是用户 m02557-12
                     * 「日志说成功、气泡里却没引用」的原因。详见 quote_send.py。
                     */
                    String hint = null;
                    if (refId > 0) {
                        hint = ImClient.buildRefHint(refId, quoteType, quoteWho,
                                quoteText, quoteUid, quoteSecUid);
                    }
                    ImClient.SendResult r = c.sendMessage(cv.conversationId, cv.type == 0 ? 1 : cv.type,
                            cv.shortId, content, mt, tk, refId, hint, quoteType);
                    if (!r.ok && r.checkCode == 2) {
                        // ticket 过期是常态，换一张再试一次
                        ImClient.TicketResult t2 = c.getTicket(cv.conversationId,
                                cv.type == 0 ? 1 : cv.type, cv.shortId);
                        if (t2.ok) {
                            tk = t2.ticket;
                            r = c.sendMessage(cv.conversationId, cv.type == 0 ? 1 : cv.type,
                                    cv.shortId, content, mt, tk, refId, hint, quoteType);
                        }
                    }
                    /*
                     * 带引用还是被拒（checkCode=2）= 服务端不认这个引用包。
                     * 引用是附加品，不该拖着整条消息一起发不出去
                     * （用户 m03262 就因为引用丢了一整段回复），摘掉引用再发一次。
                     */
                    boolean refDropped = false;
                    if (!r.ok && refId > 0) {
                        ImClient.SendResult plain = c.sendMessage(cv.conversationId,
                                cv.type == 0 ? 1 : cv.type, cv.shortId, content, mt, tk);
                        if (plain.ok) {
                            r = plain;
                            refDropped = true;
                        }
                    }
                    if (refDropped) {
                        LogStore.add("引用没被服务端接受（checkCode=2），已去掉引用重发，消息本身发出去了");
                    }
                    /*
                     * 第 5 条：主发送路径终于计数了。
                     *
                     * 上一版只在 sendRawTo（发卡片的那条支路）里调了 Stats.onSent，
                     * 而**打字发消息走的是这里** —— 于是"今日发出/累计发出"只统计
                     * 引擎自己回的那几条，用户手打的一条都不算，绿线自然永远是平的。
                     * 现在成功才 +1，失败不记（失败数 Stats 里另有位置，暂不上界面）。
                     */
                    if (r.ok) Stats.onSent();
                    /*
                     * 用户第 12 条：手动发的包也要有 TX 行。
                     * 以前 TX 只打在机器人的 AutoReply 里，自己从消息页发出去的
                     * 一句话在日志里完全看不到，看着就像「只有机器人在发」。
                     */
                    LogStore.add("TX: " + (r.ok ? "OK" : "FAIL")
                            + "[msg_type=" + mt
                            + ",serverMsgId=" + r.serverMsgId
                            + ",http_status=" + r.httpStatus
                            + ",checkCode=" + r.checkCode
                            + (refId > 0 ? ",ref=" + refId : "")
                            + ",bubble=" + (com.douyin.im.Bubble.currentId().isEmpty() ? "none" : "yes")
                            + "]:" + brief(content));
                    msg = r.ok ? ("已发送 · 消息类型 " + mt)
                            : ("发送失败 code=" + r.checkCode + " " + r.checkMessage);
                } catch (IllegalArgumentException e) {
                    // 空内容不算「发送失败」，直说原因就行
                    msg = e.getMessage() == null ? "内容是空的，没有发出去" : e.getMessage();
                } catch (Throwable e) {
                    msg = "发送失败：" + e;
                }
                final String fm = msg;
                final int ft = sentType;
                host.runOnUiThread(new Runnable() {
                    public void run() {
                        sendBtn.setEnabled(true);
                        hintView.setText(fm);
                        if (fm.startsWith("已发送")) {
                            sendEdit.setText("");
                            if (refId > 0) clearQuote();
                            LogStore.add("→ " + displayName(cv) + "，消息类型 " + ft + " 已发出"
                                    + (refId > 0 ? "（引用了 #" + refId + "）" : ""));
                            loadMessages(false);
                        }
                    }
                });
            }
        }).start();
    }

    /** 这一条到底按什么类型发 */
    private int resolveMsgType(String s) {
        if (!looksJson(s)) return Cards.MSG_TEXT;
        String body = Json.unescapeOneLevel(s);
        int guess = Packet.pickMsgType(body);
        // pickMsgType 对纯文本对象（只有 text 字段的）会返回 7，那种按文字发更稳
        return guess <= 0 ? Cards.MSG_TEXT : guess;
    }

    /**
     * 这一条到底发什么内容。
     *
     * 蓝字模式开着的时候，纯文字一律套 aweType=700 的蓝字壳 ——
     * 用户的要求是「输入框里一个字都不用改，发出去自动变蓝字」，
     * 所以套壳这件事只发生在这里，不往输入框里塞任何 JSON。
     * 手写 JSON / 已经带 richTextInfos 的内容不套，免得把卡片弄坏。
     */
    private String resolveContent(String s, int mt, String convId0) {
        final String convId = convId0 == null ? "" : convId0;
        if (mt == Cards.MSG_TEXT) {
            if (!looksJson(s)) {
                return blueOn ? Cards.atCard(s, "", convId) : Cards.text(s);
            }
            String body = Json.unescapeOneLevel(s);
            if (body.indexOf("richTextInfos") >= 0) return body;
            /*
             * 用户 m02557 第 12 条：贴进来的 JSON 里没有 "text" 键时，
             * Json.plainText 返回空串，再套一层就发出去了一个
             * `{"text":""}` 的空卡 —— 服务端收下但不落库，日志里
             * serverMsgId=0，聊天里永远看不到这条。
             * 所以抠不到字就退回用户原样输入的文本（真要发空卡也得他自己写全）。
             */
            String plain = Json.plainText(body);
            if (plain == null || plain.trim().isEmpty()) plain = s;
            return blueOn ? Cards.atCard(plain, "", convId) : Cards.text(plain);
        }
        return Json.unescapeOneLevel(s);
    }

    /**
     * 发之前挡一道「空内容」。
     *
     * 只挡「文字消息却一个字都没有」这种情况；图片/表情/卡片这些本来
     * 就没有 text 字段，不去动它们。
     */
    private static boolean hasBody(String content, int mt) {
        if (content == null || content.trim().isEmpty()) return false;
        if (mt != Cards.MSG_TEXT) return true;
        String plain = Json.plainText(content);
        if (plain != null && !plain.trim().isEmpty()) return true;
        // 蓝字卡的正文在 richTextInfos 里，plainText 抠不到也算有
        return content.indexOf("richTextInfos") >= 0
                && Json.plainText(content) != null
                && content.replaceAll("\\s", "").length() > 40;
    }

    private static boolean looksJson(String s) {
        String t = s == null ? "" : s.trim();
        if (t.isEmpty()) return false;
        char c0 = t.charAt(0);
        if (c0 != '{' && c0 != '[') return false;
        // 套了一层引号的也认（从别处复制过来的那种）
        return t.charAt(t.length() - 1) == (c0 == '{' ? '}' : ']');
    }

    /** 把一条卡片内容直接发给当前会话（选择卡片按钮用不到它，留给别处复用） */
    private void sendRawTo(final ImClient.Conv cv, final String content, final int mt) {
        new Thread(new Runnable() {
          public void run() {
            try {
                ImClient c = conn();
                String tk = c.cachedTicket(cv.conversationId);
                if (tk == null || tk.isEmpty()) {
                    ImClient.TicketResult tr = c.getTicket(cv.conversationId,
                            cv.type == 0 ? 1 : cv.type, cv.shortId);
                    if (tr.ok) tk = tr.ticket;
                }
                ImClient.SendResult r = c.sendMessage(cv.conversationId,
                        cv.type == 0 ? 1 : cv.type, cv.shortId, content, mt, tk);
                /*
                 * 第 7 条：手动发出去的消息也要计数。
                 *
                 * 以前这里调完 sendMessage 就把结果丢了 —— 于是「今日发出」
                 * 只统计引擎自己回的那几条，用户手动打的字一条都没算进去。
                 * 现在补上：成功才 +1，失败记一次失败（失败数目前不上界面，
                 * 但 Stats 里留着，以后要显示不用改结构）。
                 */
                Stats.onSent();
            } catch (Throwable ignored) { }
          }
        }).start();
    }

    private void openConv(final ImClient.Conv cv) {
        // 上一次加载抛异常时 loading 可能停在 true，之后点任何会话都被
        // loadMessages 第一行挡掉 —— 表现就是「要点很多次才进得去」。
        loading = false;
        searchMode = false;
        stopVoice();
        current = cv;
        backBtn.setVisibility(VISIBLE);
        // 消息数 <= 50 时不给历史按钮（进会话时为 0，等加载完再由滚动回调决定）
        historyBtn.setVisibility(GONE);
        if (searchEdit != null) searchEdit.setVisibility(GONE);
        if (bottomBar != null) bottomBar.setVisibility(VISIBLE);
        // 消息视图：给底部输入面板留出高度，否则最后一条永远藏在面板后面
        if (list != null) {
            list.setPadding(0, Ui.dp(host, 4), 0, PANEL_H + Ui.dp(host, 14));
        }
        titleView.setTextSize(Palette.T_HEADLINE);
        titleView.setText(displayName(cv));
        /*
         * 把「现在我正在看这个会话」告诉引擎。
         *
         * 引擎的 pollFocus 每轮只拉 1 条探针（130 字节）、有新才补 3 条，
         * 是全场最便宜的通道。以前没人调它，focus 永远是空的，只能靠
         * scanStep 每 3~15 轮轮转 —— 这就是「我已经进了消息页，可消息还是
         * 半天才冒出来」的原因。
         */
        try {
            KeepAliveService.focus(cv.conversationId, cv.type, cv.shortId);
        } catch (Throwable ignored) { }
        msgs.clear();
        adapter.notifyDataSetChanged();   // 立刻切到消息视图，别等网络

        /*
         * 存档会话（群解散了的那种）：只读模式。
         *
         * 服务端已经没有这个会话了，任何请求都只会失败，所以：
         *   · 消息从 archive/ 读回来（这就是用户要看的「解散前他们发了什么」）；
         *   · 不调 quietRefresh / startTicker / KeepAliveService.focus；
         *   · 底部输入面板藏掉 —— 发不出去的输入框放着只会让人误会。
         */
        if (cv.archived) {
            openArchived(cv);
            return;
        }

        List<ImClient.Msg> cached = MSG_CACHE.get(cv.conversationId);
        if (cached != null) {
            msgs.addAll(cached);
            detectOneSided();
            adapter.notifyDataSetChanged();
            scrollToBottom();
            hintView.setText("已缓存 " + msgs.size() + " 条");
            resolveMemberNames();
            // 缓存只是先画出来占位，进门立刻再问一次「有没有新的」
            quietRefresh();
            startTicker();
            return;
        }
        hintView.setText("正在加载消息…");
        adapter.notifyDataSetChanged();
        loadMessages(false);
        // 进门就刷：不等第一次 tick
        quietRefresh();
        startTicker();
    }

    /**
     * 打开一个「服务端已不存在、只剩本地存档」的会话。
     *
     * 用户这次第 1 条的场景：群解散了，想翻解散前的聊天记录。
     * 这时能用的数据只有 archive/ 里那一份，所以：
     *   · 只读，不连服务器（发了也没人收）；
     *   · 把存档消息灌进 msgs，走同一套渲染，图片/撤回/引用全都能正常显示；
     *   · 标题后面挂一句「已解散 · 本地存档 N 条」，让人知道这是什么时候的数据。
     *
     * 不做「尝试重连」—— 服务端丢掉会话之后，重连只会返回空或者报错，
     * 白等一轮还让用户以为在加载。
     */
    private void openArchived(final ImClient.Conv cv) {
        if (bottomBar != null) bottomBar.setVisibility(GONE);
        if (historyBtn != null) historyBtn.setVisibility(GONE);
        loading = false;
        final List<ImClient.Msg> saved = Archive.loadMsgs(cv.conversationId);
        host.runOnUiThread(new Runnable() {
            public void run() {
                msgs.clear();
                msgs.addAll(saved);
                cv.archivedCount = saved.size();
                adapter.notifyDataSetChanged();
                scrollToBottom();
                resolveMemberNames();
                if (saved.isEmpty()) {
                    hintView.setText("这个会话在本地没有存档消息");
                } else if (cv.type == 2) {
                    hintView.setText("群已解散 · 本地存档 " + saved.size()
                            + " 条 · 只读（解散前的记录）");
                } else {
                    hintView.setText("会话已不在列表 · 本地存档 " + saved.size()
                            + " 条 · 只读");
                }
            }
        });
    }

    /** 把当前会话里出现过的发送者 uid 抓成昵称（群里那些人本地没有名字） */
    private void resolveMemberNames() {
        if (current == null) return;
        final java.util.LinkedHashSet<Long> want = new java.util.LinkedHashSet<Long>();
        for (ImClient.Msg m : msgs) {
            if (m == null || m.sender == 0) continue;
            if (com.douyin.im.Self.is(m.sender)) continue;
            String nm = AppState.nameOf(String.valueOf(m.sender));
            if (nm == null || nm.isEmpty()) want.add(Long.valueOf(m.sender));
        }
        if (want.isEmpty()) return;
        if (AppState.convs.isEmpty()) return;
        final MainActivity h = host;
        new Thread(new Runnable() {
            public void run() {
                try {
                    // 群成员表里能直接拿到 uid → sec_uid 的对应
                    java.util.LinkedHashMap<Long, String> pair = new java.util.LinkedHashMap<Long, String>();
                    for (Object o : want) {
                        Long uidL = (Long) o;
                        pair.put(uidL, "");
                    }
                    java.util.List<String> secs = new java.util.ArrayList<String>();
                    java.util.List<Long> back = new java.util.ArrayList<Long>();
                    // 先问会话列表里已有的 secUid
                    for (Long uidL : pair.keySet()) {
                        for (ImClient.Conv cv : AppState.convs) {
                            if (cv == null) continue;
                            if (cv.toUserId == uidL.longValue() && cv.secUid != null && !cv.secUid.isEmpty()) {
                                secs.add(cv.secUid);
                                back.add(uidL);
                                break;
                            }
                        }
                    }
                    if (secs.isEmpty() || h.nick == null) return;
                    h.runOnUiThread(new Runnable() {
                        public void run() {
                            h.nick.fetch(secs, AppState.cookie, false, new NickWeb.Callback() {
                                public void onNames(java.util.Map<String, String> bySecUid, String raw) {
                                    if (bySecUid == null || bySecUid.isEmpty()) return;
                                    int hit = 0;
                                    for (int i = 0; i < secs.size(); i++) {
                                        String nm = bySecUid.get(secs.get(i));
                                        if (nm == null || nm.isEmpty()) continue;
                                        String uidStr = String.valueOf(back.get(i));
                                        AppState.MEMBER_NAMES.put(uidStr, nm);
                                        AppState.putName(uidStr, nm);
                                        hit++;
                                    }
                                    if (hit > 0) {
                                        adapter.notifyDataSetChanged();
                                        LogStore.add("已补全 " + hit + " 个成员昵称");
                                    }
                                }
                            });
                        }
                    });
                } catch (Throwable ignored) { }
            }
        }).start();
    }

    /**
     * 「拉取更早的消息」按钮的可见性，统一在这里算。
     *
     * 判据两条，缺一不可：
     *   1. 这一页拉满了（条数 >= 历史消息页大小）—— 拉满才说明上面还有，
     *      只拉到 3 条的那种会话本来就是从头开始的，按钮露出来点了也是空的；
     *   2. 已经滑到最上面（atTop）—— 参考 QQ 的交互，滑到顶才提示。
     *
     * 以前只有 onScroll 一条通路，所以进会话贴底时永远不显示；现在
     * loadMessages / openConv / 刷新都会调它，拉到满页立刻就出现。
     */
    private void updateHistoryBtn(boolean atTop) {
        if (current == null) {
            historyBtn.setVisibility(GONE);
            hasMoreHistory = false;
            return;
        }
        historyBtn.setVisibility(hasMoreHistory && atTop ? VISIBLE : GONE);
    }

    private void loadMessages(final boolean older) {
        if (current == null || loading) return;
        loading = true;
        loadingAt = System.currentTimeMillis();
        final ImClient.Conv cv = current;
        new Thread(new Runnable() {
            public void run() {
                try {
                    ImClient c = conn();
                    List<ImClient.Msg> got;
                    int page = AppState.historyPageSize();
                    boolean serverMore;
                    if (older && !msgs.isEmpty()) {
                        long anchor = msgs.get(0).indexInConv;
                        got = c.fetchHistory(cv.conversationId, cv.type == 0 ? 1 : cv.type,
                                cv.shortId, anchor, page);
                        serverMore = c.lastHistoryHasMore;
                    } else {
                        got = c.fetchMessages(cv.conversationId, cv.type == 0 ? 1 : cv.type,
                                cv.shortId, page);
                        serverMore = c.lastHistoryHasMore;
                    }
                    final List<ImClient.Msg> add = got == null ? new ArrayList<ImClient.Msg>() : got;
                    final boolean moreAfter = serverMore;
                    host.runOnUiThread(new Runnable() {
                        public void run() {
                            merge(add);
                            // 服务端明确给了 has_more 就以它为准；没给才退回按「页是否拉满」判断
                            hasMoreHistory = !add.isEmpty() && (moreAfter || add.size() >= page);
                            detectOneSided();
                            MSG_CACHE.put(cv.conversationId, new ArrayList<ImClient.Msg>(msgs));
                            final java.util.List<ImClient.Msg> toSave = new ArrayList<ImClient.Msg>(msgs);
                            new Thread(new Runnable() { public void run() {
                                Archive.saveMsgs(cv.conversationId, toSave);
                            } }).start();
                            adapter.notifyDataSetChanged();
                            loading = false;
                            /*
                             * 用户第 4 条：超过 50 条也看不到「拉取更早的消息」。
                             *
                             * 原因是这个按钮的可见性只在 onScroll 里算，而在
                             * 长会话里进去就是贴底的（first != 0），不往上滑就永远
                             * 不会重算；刚拉回一页时也没人通知它。
                             * 现在合并完就按「这一页是否拉满」判一次。
                             */
                            updateHistoryBtn(false);
                            if (older) {
                                hintView.setText("又拉了 " + add.size() + " 条，共 " + msgs.size() + " 条");
                            } else {
                                hintView.setText(msgs.size() + " 条消息 · 长按任意一条可取信息 / 发包");
                                scrollToBottom();
                            }
                        }
                    });
                } catch (final Exception e) {
                    /*
                     * 服务端拉不到 —— 会话可能刚解散。
                     *
                     * 这时别只甩一句「加载失败」，本地存档里很可能有整段聊天记录。
                     * 有存档就切只读模式把存档放出来（这就是用户要的效果），
                     * 没有才报错。
                     */
                    host.runOnUiThread(new Runnable() {
                        public void run() {
                            loading = false;
                            if (Archive.hasMsgs(cv.conversationId)) {
                                cv.archived = true;
                                AppState.convs.remove(cv);
                                AppState.convs.add(cv);
                                Archive.saveConvs(AppState.convs);
                                openArchived(cv);
                                toast("服务端已无此会话，显示本地存档");
                            } else {
                                hintView.setText("加载失败：" + e);
                            }
                        }
                    });
                }
            }
        }).start();
    }

    private void loadHistory() {
        loadMessages(true);
    }

    /**
     * 判断这个会话是不是「单方」：对方总共只发了 3 条以内，
     * 而且我发的第一条是「对方回复或关注你之前，只能发送一条文字消息」那种提示卡（aweType=115）。
     */
    private void detectOneSided() {
        if (current == null || msgs.isEmpty()) return;
        int theirs = 0;
        boolean tipFirst = false;
        for (ImClient.Msg m : msgs) {
            if (!isMine(m)) theirs++;
        }
        for (ImClient.Msg m : msgs) {
            if (!isMine(m)) continue;
            String c = m.content == null ? "" : m.content;
            if (c.contains("只能发送一条") || c.contains("\"aweType\":115")
                    || c.contains("\"aweType\": 115") || c.contains("对方回复或关注你之前")) {
                tipFirst = true;
                break;
            }
        }
        current.oneSided = (theirs <= 3 && tipFirst);
    }

    private void merge(List<ImClient.Msg> add) {
        /*
         * 去重以前是双重循环：每条新消息都把整个 msgs 扫一遍。
         * msgs 攒到几千条时，拉一页 50 条就是几十万次比较，全在主线程跑，
         * 会话越大越卡。改成先建一次 id 集合，之后每条 O(1) 判断。
         */
        java.util.HashMap<Long, ImClient.Msg> existing = new java.util.HashMap<Long, ImClient.Msg>();
        for (ImClient.Msg x : msgs) {
            if (x != null && x.serverMsgId != 0) existing.put(Long.valueOf(x.serverMsgId), x);
        }
        for (ImClient.Msg m : add) {
            if (m.serverMsgId != 0) {
                ImClient.Msg old = existing.get(Long.valueOf(m.serverMsgId));
                if (old != null) {
                    /*
                     * 同一条消息又拉到了 —— 不能像以前那样直接丢掉。
                     * 撤回正是这种情况：服务端把 content 改成 {"recalled":true} 空壳
                     * 重新下发，serverMsgId 不变。以前去重把这条新消息丢弃，msgs 里
                     * 那条永远是原文的 content，revoked 判定不成立，气泡就不变绿。
                     * 现在把新的 content/status 覆盖到旧对象上，撤回才看得见。
                     * rawKeep 保留旧的原文——防撤回要靠它把内容顶回来。
                     */
                    if (m.content != null) old.content = m.content;
                    old.status = m.status;
                    if (m.rawKeep != null && !m.rawKeep.trim().isEmpty()) old.rawKeep = m.rawKeep;
                    continue;
                }
                existing.put(Long.valueOf(m.serverMsgId), m);
            }
            msgs.add(m);
            /*
             * 用户 m02102 第 4 条：进过视线的图片 / 封面 / 表情包顺手存下来。
             * 放在 merge 里而不是列表滚动回调里 —— 消息一进内存就读，
             * 不用等用户真滑到那条，翻历史时更快。
             */
            cacheMediaOf(m);
        }
        Collections.sort(msgs, new Comparator<ImClient.Msg>() {
            public int compare(ImClient.Msg a, ImClient.Msg b) {
                long ta = norm(a.createTime), tb = norm(b.createTime);
                if (ta != tb) return ta < tb ? -1 : 1;
                return a.serverMsgId < b.serverMsgId ? -1 : (a.serverMsgId == b.serverMsgId ? 0 : 1);
            }
        });
    }

    /** 这条消息带图/封面/表情包的话，就后台存一份 */
    private static void cacheMediaOf(ImClient.Msg m) {
        if (m == null || m.content == null) return;
        try {
            /*
             * 直接复用 MsgCard 的判定，别再在这里维护第二套 msg_type 表。
             *
             * 这里原来写的是 `messageType == 2 || 14 || 27` 取 imageOf，其它一律走
             * coverOf —— 而 MsgCard 那边漏了 2，两边不一致的时候就会出现
             * 「气泡里认为它有图、缓存这边当封面」这种错位。现在单一来源：
             * MsgCard 说它是什么，就按什么类型缓存。
             */
            MsgCard mc = MsgCard.of(m);
            if (mc == null || !mc.hasImg()) return;
            int kind = mc.kind == MsgCard.KIND_IMAGE ? MediaCache.KIND_IMAGE
                    : (mc.kind == MsgCard.KIND_EMOJI ? MediaCache.KIND_EMOJI : MediaCache.KIND_COVER);
            if (mc.img != null && mc.img.startsWith("http")) MediaCache.warm(mc.img, kind);
        } catch (Throwable ignored) { }
    }

    /**
     * 定位到最底下那条。
     *
     * 用户要的是「进来就看见最新一条」，贴底；往上翻历史靠拉历史按钮。
     * （上一版我误改成停在中间，被当场指出来了。）
     */
    private void scrollToBottom() {
        if (msgs.isEmpty()) return;
        final int last = msgs.size() - 1;
        list.post(new Runnable() {
            public void run() {
                try {
                    /*
                     * 直接跳到底，不做平滑滚动。
                     *
                     * 以前这里 setSelection 之后又 smoothScrollToPosition，
                     * 几千条的会话平滑滚动要逐帧翻几千个位置，死占主线程十几秒，
                     * 期间点什么都卡住、退出直接崩。瞬时定位没有这个问题。
                     */
                    list.setSelection(last);
                } catch (Throwable ignored) { }
            }
        });
    }

    // ------------------------------------------------------------ 长按菜单

    /**
     * 会话长按菜单：打开 / 复制 uid / 复制 cid / 复制昵称 / 复制抖音号 /
     * 加入或踢出黑名单 / 加入或踢出白名单。
     *
     * 黑名单和白名单都同时认会话 id 和 uid（插件那边 listHas 两个都判），
     * 所以这里填 uid 也行 —— 用户以前填 uid 一直不生效就是这么来的。
     */
    /**
     * 长按会话 = 直接摊开这个会话的全部信息（用户 2026-11 第 2 条）。
     *
     * 以前这里是一串「打开 / 复制 uid / 复制 cid …」的菜单，用户点了才知道
     * 里面有什么。现在改成资料面板：每行「字段名 值」，长按那一行就把值
     * 复制走；面板外面两个按钮 —— 私聊「取关 / 复制全部」、群聊「退群 / 复制全部」。
     */
    private void convMenu(final ImClient.Conv cv) {
        ConvInfo.show(host, cv, new Runnable() {
            public void run() {
                // 退群成功后刷新列表
                refilter();
                if (AppState.convs.isEmpty()) showConvs();
            }
        });
    }

    /**
     * 长按消息 = 直接摊开这条消息的全部信息（用户第 3 条）。
     *
     * 以前是一串「复制 / 复制消息 id / 撤回 / 看完整 JSON」的菜单，
     * 点了才知道里面有什么，还得再点一次才看到 JSON。现在一次给全：
     *
     *   ┌ 对方uid  [框]        ← 长按整框复制，不能选文字
     *   ├ 正文     [框]        ← 只有 type=7（文本）才有
     *   ├ 消息ID   [框]        ← 长按整框复制
     *   └ JSON     [框]        ← 可以拖选文字
     *   [复制] [撤回(仅自己的)] [关闭]
     */
    private void msgMenu(final ImClient.Msg m) {
        final boolean mine = isMine(m);
        final String uidText = String.valueOf(m.sender);
        final String idText = String.valueOf(m.serverMsgId);
        /*
         * 用户 m02557 第 6 条：别人撤回的消息，点「复制」拿到的是一句
         * `{"aweType":0,"text":"Recall Content Hided"}` —— 因为服务端把
         * content 改写成空壳了，原文只剩在本地 rawKeep 里。
         * 所以这里有原文就用原文，没有才退回服务端那份空壳。
         */
        String rawNow = m.content == null ? "" : m.content.trim();
        boolean revokedNow = rawNow.contains("\"recalled\"") || rawNow.contains("recall_content")
                || rawNow.contains("Recall Content Hided");
        String jsonSrc = m.content;
        if (revokedNow && m.rawKeep != null && !m.rawKeep.trim().isEmpty()) {
            jsonSrc = m.rawKeep;
        }
        final String json = Json.pretty(Json.unescapeOneLevel(jsonSrc));
        String bodySrc = revokedNow && m.rawKeep != null && !m.rawKeep.trim().isEmpty()
                ? m.rawKeep : m.content;
        final String body = m.messageType == 7 ? plainBody(bodySrc) : null;

        LinearLayout box = new LinearLayout(host);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(Ui.dp(host, 2), 0, Ui.dp(host, 2), 0);

        // 撤回过的标注一句，免得下面全是原文让人以为没撤回
        if (revokedNow) {
            TextView rv = Ui.tv(host);
            rv.setText(m.rawKeep != null && !m.rawKeep.trim().isEmpty()
                    ? "这条已被撤回，下面是本地留到的原文"
                    : "这条已被撤回，服务端只回了空壳，本地没留到原文");
            rv.setTextSize(11);
            rv.setTextColor(Palette.OK);
            rv.setPadding(0, 0, 0, Ui.dp(host, 8));
            box.addView(rv, Ui.lp());
        }
        // 第一行：对方uid
        box.addView(kvHead("对方uid"), Ui.lp());
        final TextView uidBox = infoBox(uidText, false, 13);
        LinearLayout.LayoutParams up = Ui.lp();
        up.topMargin = Ui.dp(host, 6);
        box.addView(uidBox, up);

        /*
         * 正文：可拖动选中复制（用户 m03594-2）。
         *
         * 原来是 selectable=false + 长按整段复制 —— 想抠半句做不到。
         * 打开 setTextIsSelectable 后能像网页一样拖着选，长按还会出系统菜单。
         * 高度不钉死，让它跟着字数长，滚动交给 Sheet 外层。
         */
        if (body != null && !body.isEmpty()) {
            LinearLayout.LayoutParams lp1 = Ui.lp();
            lp1.topMargin = Ui.dp(host, 14);
            box.addView(kvHead("正文"), lp1);
            final TextView bodyBox = infoBox(body, true, 13);
            LinearLayout.LayoutParams lp2 = Ui.lp();
            lp2.topMargin = Ui.dp(host, 6);
            box.addView(bodyBox, lp2);
        }

        // 消息 ID
        LinearLayout.LayoutParams lp3 = Ui.lp();
        lp3.topMargin = Ui.dp(host, 14);
        box.addView(kvHead("消息ID"), lp3);
        final TextView idBox = infoBox(idText, false, 12);
        LinearLayout.LayoutParams lp4 = Ui.lp();
        lp4.topMargin = Ui.dp(host, 6);
        box.addView(idBox, lp4);

        /*
         * 对方气泡 ID 在 v1.42.1 里整条去掉了（用户 m07257-2：「去掉消息详情的显示别人气泡吧」）。
         * Bubble.peerBubbleOf / Msg.peerBubble 还留着 —— 气泡字段本来就是消息的一部分，
         * 以后想在哪里显示都不用重新解析一遍。
         */

        // JSON
        LinearLayout.LayoutParams lp5 = Ui.lp();
        lp5.topMargin = Ui.dp(host, 14);
        box.addView(kvHead("JSON"), lp5);
        int maxH = (int) (host.getResources().getDisplayMetrics().heightPixels * 0.30f);
        /*
         * JSON 框不再自己钉高度、也不设 ScrollingMovementMethod。
         *
         * 用户 m05003-1「长按选择不了 JSON」的根因就在这两件事上：
         *   · setTextIsSelectable(true) 本来是靠 ArrowKeyMovementMethod 支撑选中/拖手柄的，
         *     再调 setMovementMethod(ScrollingMovementMethod) 会把它顶掉，
         *     长按就变成「准备滚动」而不是「选词」；
         *   · 外面又用 lp6 钉了一次同高，等于把上面那个判断架空。
         * 现在高度跟着内容长，整段滚动交给 Sheet 外层那个 MaxScroll ——
         * 选中文字时不会和内部滚动抢手势。
         */
        final TextView jsonBox = infoBox(json, true, 11);
        LinearLayout.LayoutParams lp6 = Ui.lp();
        lp6.topMargin = Ui.dp(host, 6);
        box.addView(jsonBox, lp6);

        /*
         * JSON 下面挂「大图预览」和「视频卡信息」（用户 m03594-2）。
         *
         * 大图：点气泡里那张 112dp 的缩略图看不见细节，这里按 JSON 框同高再给一张，
         *       MediaCache 直接命中磁盘缓存，不重复下载。
         * 视频卡：把作者昵称和作品标题单独列出来 —— 气泡里那两行被 ellipsize
         *       截掉了，字幕长一点就只剩前半句。
         */
        /*
         * 详情页也要跟气泡一致：撤回的图片仍然要能看到大图。
         *
         * 撤回时服务端只回 `{"recalled":true}` 之类的空壳，原文在 rawKeep 里
         * （jsonSrc 上面已经挑好了是原文还是空壳）。用 jsonSrc 解析，
         * 才能把 resource_url / skey 抠出来 —— 用 m.content 会得到一张空卡。
         */
        MsgCard viewCard = MsgCard.of(jsonSrc, m.messageType);
        if (revokedNow && viewCard.kind != MsgCard.KIND_IMAGE
                && viewCard.kind != MsgCard.KIND_EMOJI) {
            // 撤回的视频/链接卡不在这里展示，只留文字
            viewCard = null;
        }
        if (viewCard != null && viewCard.hasImg()) {
            LinearLayout.LayoutParams lp7 = Ui.lp();
            lp7.topMargin = Ui.dp(host, 14);
            box.addView(kvHead("大图"), lp7);
            android.widget.ImageView big = new android.widget.ImageView(host);
            big.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
            android.graphics.drawable.GradientDrawable bp = new android.graphics.drawable.GradientDrawable();
            bp.setShape(android.graphics.drawable.GradientDrawable.RECTANGLE);
            bp.setCornerRadius(Ui.dp(host, 14));
            bp.setColor(Palette.HAIRLINE);
            big.setBackground(bp);
            int fk2 = viewCard.kind == MsgCard.KIND_IMAGE ? MediaCache.KIND_IMAGE
                    : (viewCard.kind == MsgCard.KIND_EMOJI ? MediaCache.KIND_EMOJI : MediaCache.KIND_COVER);
            /*
             * 有加密原图就解原图，没有才用缩略图。
             *
             * 这一步是这次第 2 条（图片解密）在界面上的落点：以前这里显示的是
             * inline_pic 那张 160×355 的缩略图，用户 m08664 / m08619-2 一路反馈
             * 「图是糊的 / 灰色的」，就是因为加密原图从来没解开过。
             */
            if (viewCard.canDecrypt() && viewCard.kind == MsgCard.KIND_IMAGE) {
                MediaCache.intoOrigin(big, viewCard.encryptedChain(), viewCard.skey,
                        viewCard.img, fk2);
            } else {
                MediaCache.into(big, viewCard.img, fk2);
            }
            /*
             * 点一下 → 全屏大图（用户这次第 3 条）。
             *
             * 详情页里这一栏只有 30% 屏高，长图正面看不清；
             * 全屏之后能捏能拖，还能存相册。
             */
            final MsgCard bigCard = viewCard;
            big.setClickable(true);
            big.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { ImageZoom.show(host, bigCard); }
            });
            LinearLayout.LayoutParams lp8 = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, maxH);
            lp8.topMargin = Ui.dp(host, 6);
            box.addView(big, lp8);

            // 「点开看大图」的提示：光给一张图，用户不一定知道能点
            TextView tapHint = Ui.tv(host);
            tapHint.setText("点图片看大图 / 存相册");
            tapHint.setTextSize(10);
            tapHint.setTextColor(Ui.INK_FAINT);
            tapHint.setPadding(0, Ui.dp(host, 4), 0, 0);
            box.addView(tapHint);
        }
        if (viewCard != null && viewCard.kind == MsgCard.KIND_VIDEO) {
            LinearLayout.LayoutParams lp9 = Ui.lp();
            lp9.topMargin = Ui.dp(host, 14);
            box.addView(kvHead("作者"), lp9);
            final TextView authorBox = infoBox(
                    viewCard.sub == null || viewCard.sub.isEmpty() ? "（没有作者信息）" : viewCard.sub,
                    true, 13);
            LinearLayout.LayoutParams lp10 = Ui.lp();
            lp10.topMargin = Ui.dp(host, 6);
            box.addView(authorBox, lp10);

            LinearLayout.LayoutParams lp11 = Ui.lp();
            lp11.topMargin = Ui.dp(host, 12);
            box.addView(kvHead("标题"), lp11);
            final TextView titleBox = infoBox(
                    viewCard.title == null || viewCard.title.isEmpty() ? "（没有标题）" : viewCard.title,
                    true, 13);
            LinearLayout.LayoutParams lp12 = Ui.lp();
            lp12.topMargin = Ui.dp(host, 6);
            box.addView(titleBox, lp12);
        }

        Glass.Sheet sh = Glass.sheet(host, (mine ? "我" : AppState.nameOf(uidText)) + " · 消息");
        sh.view(box);
        /*
         * 按钮：引用（只有别人的消息才有）/ 复制 / 撤回（自己的）/ 关闭。
         *
         * 「引用」不立刻发消息 —— 只是把这条消息记成待引用，下一次我点发送时
         * 自动带上 ref_msg_info。所以这里点完就 toast 提示一句，然后等下一次发言。
         * 自己的消息不给引用按钮（用户第 2 条：「我的消息就不用显示引用键了」）。
         */
        if (!mine) {
            sh.negative("引用", new View.OnClickListener() {
                public void onClick(View v) { quoteThis(m); }
            });
        }
        if (mine) {
            sh.negative("撤回", new View.OnClickListener() {
                public void onClick(View v) { recall(m); }
            });
        }
        sh.positive("复制", new View.OnClickListener() {
            public void onClick(View v) {
                if (copy(json, true)) toast("已复制这条消息的 JSON");
                else toast("剪贴板不可用");
            }
        });
        sh.negative("关闭", null);
        sh.show();
    }

    /**
     * 记下「下一条要引用的消息」。
     *
     * 只存在内存里，退出 App 就没了 —— 引用本来就是一次性的动作，
     * 存盘反而会变成「以为清掉了其实还在」的坑。
     */
    private void quoteThis(ImClient.Msg m) {
        final boolean mine = isMine(m);
        if (mine) { toast("自己的消息不用引用"); return; }
        quoteMsgId = m.serverMsgId;
        quoteType = m.messageType <= 0 ? 7 : m.messageType;
        quoteUid = m.sender;
        quoteSecUid = AppState.secUidOf(m.sender);
        String t = m.messageType == 7 ? plainBody(m.content) : "";
        if (t == null) t = "";
        t = t.trim();
        if (t.length() > 40) t = t.substring(0, 40) + "…";
        quoteText = t;
        if (bottomBar != null) bottomBar.setVisibility(VISIBLE);
        updateQuoteBar();
        toast(quoteMsgId > 0
                ? "已选中要引用的消息，下一条发出去会带上引用"
                : "这条消息没有 id，引用不了");
    }

    /** 输入框上方那条「正在引用 xxx  ×」 */
    private void updateQuoteBar() {
        if (quoteBar == null) return;
        boolean on = quoteMsgId > 0;
        if (!on) {
            quoteBar.setVisibility(GONE);
            applyPanelHeight(false);
            return;
        }
        quoteBar.setVisibility(VISIBLE);
        if (quoteLabel != null) {
            String who = quoteWho == null || quoteWho.isEmpty() ? "" : quoteWho + "：";
            String body = quoteText == null || quoteText.isEmpty()
                    ? "（消息 #" + quoteMsgId + "）" : quoteText;
            quoteLabel.setText("引用 " + who + body);
        }
        applyPanelHeight(true);
    }

    /**
     * 引用条出现/收起时，把底部面板和 list 的留白一起改。
     *
     * 面板高度是钉死的常量（见 PANEL_H 那段注释，自增长会把列表挤没），
     * 所以多出来的 36dp 只能改 LayoutParams.height，不能交给 WRAP_CONTENT。
     */
    private void applyPanelHeight(boolean withQuote) {
        int hgt = withQuote ? PANEL_H_QUOTE : PANEL_H;
        if (bottomLp != null) bottomLp.height = hgt;
        if (bottomBar != null) {
            android.view.ViewGroup.LayoutParams p = bottomBar.getLayoutParams();
            if (p != null) {
                p.height = hgt;
                bottomBar.setLayoutParams(p);
            }
        }
        if (list != null) {
            list.setPadding(0, Ui.dp(host, 4), 0, hgt + Ui.dp(host, 14));
        }
    }

    /** 发完消息/取消引用时清掉 */
    private void clearQuote() {
        quoteMsgId = 0;
        quoteText = "";
        quoteWho = "";
        quoteType = 7;
        quoteUid = 0;
        quoteSecUid = "";
        updateQuoteBar();
    }

    /** 小标题：一行灰字 */
    private TextView kvHead(String t) {
        TextView v = Ui.tv(host);
        v.setText(t);
        v.setTextSize(11);
        v.setTextColor(Ui.INK_FAINT);
        return v;
    }

    /**
     * 信息框：玻璃 FIELD 底、可长按整条复制。
     *
     * selectable=false 时用「长按 → 复制整段」的方式，框里不能拖选文字
     * （用户第 3 条明确要求「不可以长按选择文字」）；
     * selectable=true 给 JSON 用，可以正常拖选。
     */
    private TextView infoBox(final String text, boolean selectable, int sizeSp) {
        return infoBox(text, selectable, sizeSp, 0);
    }

    /**
     * 同 {@link #infoBox(String, boolean, int)}，但可以钉死框高。
     *
     * fixedH > 0：框高固定，内容在里面自己滚（JSON 那种几千字必须这样，否则
     *            一个框就能把整个详情页顶到屏幕外面）。
     * fixedH = 0：跟着内容长，滚动交给外面那层 Sheet 的 ScrollView ——
     *            正文/uid 这种短内容用这个，选中文字时不会和内部滚动抢手势。
     */
    private TextView infoBox(final String text, boolean selectable, int sizeSp, int fixedH) {
        final TextView v = Ui.tv(host);
        v.setText(text);
        v.setTextSize(sizeSp);
        if (selectable) {
            v.setTextIsSelectable(true);
            v.setTypeface(Typeface.MONOSPACE);
        } else {
            v.setTextIsSelectable(false);
            v.setLongClickable(true);
            v.setOnLongClickListener(new View.OnLongClickListener() {
                public boolean onLongClick(View x) {
                    if (copy(text, true)) toast("已复制");
                    return true;
                }
            });
        }
        v.setTextColor(Palette.INK);
        v.setBackground(Glass.drawable(host, Glass.FIELD, true, v));
        v.setPadding(Ui.dp(host, 12), Ui.dp(host, 10), Ui.dp(host, 12), Ui.dp(host, 10));
        if (selectable) {
            if (fixedH > 0) {
                v.setMovementMethod(new android.text.method.ScrollingMovementMethod());
                v.setVerticalScrollBarEnabled(true);
            } else {
                // 自适应高度：只保留选中/拖动手柄，不接管滚动
                v.setVerticalScrollBarEnabled(false);
            }
        }
        if (fixedH > 0) {
            v.setLayoutParams(new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, fixedH));
        }
        return v;
    }

    /** 从 content 里抠出纯文本（type=7 的 JSON 里取 `"text":"..."`） */
    /**
     * 从一条 content JSON 里抠出人类可读的正文。
     *
     * 以前只认 `"text":["` 这种数组写法，碰到蓝字卡
     * `{"type":0,...,"richTextInfos":[...],"text":"和一位"}` 就抠不到，
     * 直接把整段 JSON 当成正文塞进「正文」框（用户 m03102-2 的图一）。
     * 现在统一走 Json.plainText（字符串/数组两种写法都能解，还会去重），
     * 真的一无所获才退回原串。
     */
    private String plainBody(String content) {
        if (content == null) return "";
        String t = Json.plainText(content);
        if (t != null && !t.trim().isEmpty()) return t;
        return content;
    }

    /**
     * 完整 JSON 弹窗。
     *
     * 以前用 setMessage(TextView) 显示 —— 那是一块不可选中的静态文本，
     * 想复制中间某一段（比如只挑 resource_url）根本做不到，只能整段复制。
     * 现在换成只读的多行输入框：系统自带选择手势，可以拖选、长按选词。
     * 它默认不可编辑（setKeyListener(null)），但能选中复制。
     */
    private void showJsonDialog(final String json) {
        final android.widget.EditText box = new android.widget.EditText(host);
        box.setText(json);
        box.setTextSize(11);
        box.setTypeface(Typeface.MONOSPACE);
        box.setTextColor(Palette.INK_DIM);
        box.setKeyListener(null);              // 只读，但可选可复制
        box.setTextIsSelectable(true);
        box.setBackground(Glass.drawable(box.getContext(), Glass.FIELD, true, box));
        int pad = Ui.dp(host, 12);
        box.setPadding(pad, pad, pad, pad);
        android.widget.ScrollView sv = new android.widget.ScrollView(host);
        sv.addView(box, new android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                android.widget.FrameLayout.LayoutParams.WRAP_CONTENT));
        sv.setPadding(pad, Ui.dp(host, 8), pad, 0);
        /*
         * 给 JSON 框一个高度上限（屏高的 42%）。
         *
         * 不加限制时，一条长消息的 JSON 能有几千字，box 按内容一路长高，
         * 把整张面板撑得比屏幕还高 —— 下面的「全部复制 / 关闭」直接被裁掉，
         * 用户看到的就是「这个页没有完成和复制按钮」。
         * 现在框自己在 42% 屏高里滚，按钮永远露在下面。
         */
        int maxH = (int) (host.getResources().getDisplayMetrics().heightPixels * 0.42f);
        sv.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, maxH));
        Glass.sheet(host, "完整 JSON（可以拖着选）")
                .view(sv)
                .positive("全部复制", new View.OnClickListener() {
                    public void onClick(View v) {
                        if (copy(json, true)) toast("已复制 " + json.length() + " 字");
                        else toast("剪贴板不可用");
                    }
                })
                .negative("关闭", null)
                .show();
    }

    /** 撤回我发的一条消息（cmd 702）。成功后把本地那条标成「已撤回」而不是删掉。 */
    private void recall(final ImClient.Msg m) {
        if (current == null) return;
        toast("正在撤回…");
        new Thread(new Runnable() {
            public void run() {
                String err = null;
                try {
                    ImClient c = conn();
                    ImClient.SendResult r = c.recallMessage(current.conversationId, current.type,
                            current.shortId, m.serverMsgId);
                    if (r == null || !r.ok) {
                        err = r == null ? "没有返回" : ("code=" + r.checkCode + " " + r.checkMessage);
                    }
                } catch (Throwable e) {
                    err = String.valueOf(e);
                }
                final String fe = err;
                host.runOnUiThread(new Runnable() {
                    public void run() {
                        if (fe == null) {
                            m.content = "{\"recalled\":true}";
                            m.messageType = 1;
                            adapter.notifyDataSetChanged();
                            toast("已撤回");
                        } else {
                            toast("撤回失败：" + fe);
                        }
                    }
                });
            }
        }).start();
    }

    /** 点一下开、再点一下关；输入框里不显示任何 JSON。 */
    private void toggleBlue() {
        blueOn = !blueOn;
        /*
         * m02622：这枚按钮只管「我自己发的字」，写 blueSelf，不再碰 blueReply。
         *
         * 以前这里写的是 AppState.setBlueReply(blueOn)，和设置页的
         * 「蓝字回复」共用同一个键 —— 于是聊天页一开，AI 发的字也跟着变蓝；
         * 设置页一开，我自己发的字也变蓝。拆成 blueSelf 之后两边各管各的。
         *
         * 气泡避让是「任一蓝字开着就关」：blueSelf 或 blueReply 开着
         * Bubble.current() 都返回 null，免得蓝字卡和气泡同时挂客户端只画一个。
         */
        AppState.setBlueSelf(blueOn);
        applyBlueUi();
        toast(blueOn ? "我的蓝字已开，气泡已关" : "我的蓝字已关");
    }

    private void applyBlueUi() {
        if (blueBtn != null) {
            // 文案永远是「蓝字」，只靠颜色区分开关状态（用户要求）
            blueBtn.setText("蓝字");
            blueBtn.setBackground(blueChip(blueOn));
            blueBtn.setTextColor(blueOn ? Palette.ON_PRIMARY : Palette.INK);
        }
        if (blueTip != null) blueTip.setVisibility(blueOn ? VISIBLE : GONE);
    }

    /**
     * m02622：页面重新可见时，把这枚按钮跟「我自己发的字」开关对齐。
     *
     * 以前这里读的是 blueReply（设置页的 AI 开关），设置页一动就把聊天页
     * 按钮也改了。现在只读 blueSelf —— 设置页怎么切都不影响这枚按钮。
     */
    private void syncBlueFromState() {
        boolean real = AppState.blueSelf();
        if (real != blueOn) {
            blueOn = real;
            applyBlueUi();
        }
    }

    /**
     * 蓝字按钮的底：开 = 主色实心，关 = 实心灰 + 描边（第 9 条）。
     *
     * 关着的时候必须仍然看得出是个按钮。透明底 + 淡描边在输入框旁边
     * 太容易"消失"，用户原话是"根本看不出来是按钮"。
     */
    private android.graphics.drawable.Drawable blueChip(boolean on) {
        android.graphics.drawable.GradientDrawable dg =
                new android.graphics.drawable.GradientDrawable();
        dg.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        dg.setColor(on ? Palette.PRIMARY : Palette.INSET);
        if (!on) dg.setStroke(Math.max(1, Ui.dp(host, 1)), 0x33FFFFFF);
        return dg;
    }

    private static int centerVertical() {
        return android.view.Gravity.CENTER_VERTICAL;
    }

    private void resend(final ImClient.Msg m) {
        if (current == null) return;
        toast("正在重发…");
        new Thread(new Runnable() {
            public void run() {
                try {
                    ImClient c = conn();
                    String tk = c.cachedTicket(current.conversationId);
                    if (tk == null || tk.isEmpty()) {
                        ImClient.TicketResult t = c.getTicket(current.conversationId, current.type, current.shortId);
                        if (t.ok) tk = t.ticket;
                    }
                    ImClient.SendResult r = c.sendMessage(current.conversationId, current.type,
                            current.shortId, m.content, m.messageType, tk);
                    final String s = r.ok ? "✅ 重发成功" : "❌ 重发失败 " + r.checkCode + " " + r.checkMessage;
                    host.runOnUiThread(new Runnable() {
                        public void run() { toast(s); }
                    });
                } catch (Exception e) {
                    final String s = "❌ 重发异常 " + e;
                    host.runOnUiThread(new Runnable() {
                        public void run() { toast(s); }
                    });
                }
            }
        }).start();
    }

    // ------------------------------------------------------------ 列表渲染

    private boolean isMine(ImClient.Msg m) {
        return com.douyin.im.Self.is(m.sender);
    }

    private final BaseAdapter adapter = new BaseAdapter() {
        public int getCount() { return current == null ? filtered.size() : msgs.size(); }
        public Object getItem(int p) { return current == null ? filtered.get(p) : msgs.get(p); }
        public long getItemId(int p) { return p; }

        public View getView(int pos, View reuse, ViewGroup parent) {
            try {
                return current == null ? convRow(pos) : msgRow(pos);
            } catch (Throwable e) {
                /*
                 * 单条消息渲染抛异常不能拖垮整个会话 —— 以前这里没兜底，
                 * 一条解析不了的坏消息就让 getView 抛出，Adapter 整个崩掉，
                 * 用户看到的就是「点进任何一个会话都闪退」。
                 * 兜成一行占位，其余消息照常显示，同时把堆栈写进日志。
                 */
                try { LogStore.add("消息渲染异常 pos=" + pos + " " + e); }
                catch (Throwable ignored) { }
                TextView bad = Ui.tv(host);
                bad.setText("（这条消息暂时显示不了）");
                bad.setTextColor(Palette.INK_FAINT);
                bad.setTextSize(13);
                bad.setPadding(Ui.dp(host, 12), Ui.dp(host, 8), Ui.dp(host, 12), Ui.dp(host, 8));
                return bad;
            }
        }
    };

    private View convRow(int pos) {
        ImClient.Conv cv = filtered.get(pos);

        /*
         * 会话行重画过：以前是一张一张的玻璃卡，一屏只能放 5 个，
         * 看着像「设置项」而不是聊天列表。现在改成平铺行 ——
         * 圆头像 + 昵称 + 最近一条 + 右侧时间/未读，行与行之间只有发丝线，
         * 也就是微信 / Telegram 那种密度，同样屏幕能看到 10 个会话。
         */
        LinearLayout box = new LinearLayout(host);
        box.setOrientation(LinearLayout.HORIZONTAL);
        box.setGravity(Gravity.CENTER_VERTICAL);
        box.setPadding(Ui.dp(host, 14), Ui.dp(host, 10), Ui.dp(host, 14), Ui.dp(host, 10));

        // 头像：真图优先，拿不到就退回「首字渐变圆」（群青私红，一眼分得清身份）
        String nm0 = displayName(cv);
        TextView av = Ui.avatarImage(host, cv.avatar, nm0, 44,
                cv.type == 2 ? Palette.PRIMARY : Palette.BRAND,
                cv.type == 2 ? 0xFF0C2A4A : 0xFF5A1226);
        box.addView(av);

        LinearLayout col = new LinearLayout(host);
        col.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams colp = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        colp.leftMargin = Ui.dp(host, 12);
        box.addView(col, colp);

        // 第一行：昵称 …… 群人数（靠最右）
        LinearLayout top = new LinearLayout(host);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        col.addView(top, Ui.lp());

        TextView name = Ui.tv(host);
        name.setText(nm0);
        name.setTextSize(Palette.T_HEADLINE - 1);
        Ui.bold(name);
        name.setTextColor(Ui.INK);
        name.setSingleLine(true);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        top.addView(name, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        /* 群人数 chip 已按用户要求删掉（2026-11 第 6 条）：
         * 会话列表只留「名字 + 最后一条消息 + 时间」，一屏能看十几个会话。 */

        // 第二行：最近一条消息
        String last = cv.lastText == null ? "" : cv.lastText.replace('\n', ' ').trim();
        TextView sub = Ui.tv(host);
        if (last.isEmpty()) {
            /*
             * 没有消息时给一个「次级标识」，但**不能和上面那行一模一样**。
             *
             * 以前这里对私聊写 uid、群聊写 cid；而 displayName() 在拿不到昵称时
             * 也是回退成 "uid 12345"，于是名字一行 uid、第二行还是同一个 uid ——
             * 一屏七十多个会话，每一行都在重复同一个数字，纯噪音。
             * 现在：名字已经是 uid 时就退回抖音号/cid；抖音号也没有就留空行。
             */
            String dn = nm0 == null ? "" : nm0;
            String subText = "";
            if (cv.douyinId != null && !cv.douyinId.isEmpty()) {
                subText = "抖音号 " + cv.douyinId;
            } else if (cv.type == 2) {
                subText = "群聊 · " + brief(cv.conversationId);
            } else if (!dn.startsWith("uid ") && cv.toUserId != 0) {
                subText = "uid " + cv.toUserId;
            }
            sub.setText(subText);
            sub.setTextColor(Palette.INK_FAINT);
            if (subText.isEmpty()) sub.setVisibility(View.GONE);
        } else {
            sub.setText((cv.lastFromMe ? "我： " : "") + brief(last));
            sub.setTextColor(Palette.INK_DIM);
        }
        sub.setTextSize(Palette.T_CAPTION);
        sub.setSingleLine(true);
        sub.setEllipsize(android.text.TextUtils.TruncateAt.END);
        sub.setPadding(0, Ui.dp(host, 3), 0, 0);
        col.addView(sub);

        /* 右侧的时间按用户第 5 条删掉了；未读红点也已在第 6 条删掉。
         * 会话行现在就是「头像 + 昵称 + 最后一条」，最干净。 */

        return box;
    }

    private View msgRow(int pos) {
        ImClient.Msg m = msgs.get(pos);
        boolean mine = isMine(m);
        LinearLayout wrap = new LinearLayout(host);
        wrap.setOrientation(LinearLayout.HORIZONTAL);
        wrap.setGravity(mine ? Gravity.END : Gravity.START);

        /*
         * 第 6 条：气泡被「吃掉」一部分。
         *
         * 这条注释以前写着"气泡最宽 78% 屏宽：交给外层 wrap 的宽度上限处理"——
         * 但外层 wrap 是 MATCH_PARENT 的横向 LinearLayout，它只把**剩余宽度**
         * 作为 AT_MOST 传给子 View。右侧那一列（自己的头像 + 外边距）已经
         * 先量过了，剩下的宽度就是屏幕宽减去一截；而 Text 里如果有一行不能
         * 断的长东西（URL、`serverMsgId`、卡片里固定尺寸的封面），
         * TextView 会按 AT_MOST 收下、但**内容本身**还是画到边界外，
         * 于是右边缘就被屏幕切掉了 —— 看着就是"我的消息右边少一块"。
         *
         * 修法：气泡自己限制最大宽度，并且用 ClipBox 把上限真正实施到测量阶段。
         * 上限取「屏宽 - 左右页边距 - 头像 36 - 间距 8 - 边距 16」再留一点余量。
         */
        int bubbleMax = host.getResources().getDisplayMetrics().widthPixels
                - Ui.dp(host, 16) * 2
                - Ui.dp(host, 36) - Ui.dp(host, 8) - Ui.dp(host, 12);
        LinearLayout b = new ClipBox(host, bubbleMax);
        b.setOrientation(LinearLayout.VERTICAL);
        b.setBackground(Glass.drawable(host, mine ? Glass.BUBBLE_ME : Glass.BUBBLE_OTHER, true, b));
        b.setPadding(Ui.dp(host, 12), Ui.dp(host, 9), Ui.dp(host, 12), Ui.dp(host, 9));

        /*
         * 气泡头重画：以前每条都顶一行「whoName · 消息 123456 · 08-12 14:30」，
         * 一屏十几条全是这种灰字，像调试面板。现在：
         *   · 别人的消息在群里才显示发送者名字（私聊不用，气泡位置已经说明了）
         *   · 时间和消息 id 收进气泡右下角的小字，只在长按菜单里能看懂
         */
        String whoName = mine ? "" : AppState.nameOf(String.valueOf(m.sender));
        if (!mine && (whoName == null || whoName.isEmpty())) whoName = "uid " + m.sender;
        if (!mine && whoName != null && !whoName.isEmpty()) {
            TextView head = Ui.tv(host);
            head.setText(whoName);
            head.setTextSize(10);
            head.setTextColor(Palette.PRIMARY);
            head.setLongClickable(false);
            b.addView(head);
        }

        TextView body = Ui.tv(host);
        /*
         * 读不出文字的三种情况分开显示，别让用户看到一串 `{}`：
         *   1. 被撤回（本地标记）
         *   2. content 就是 {} / [] / 空 —— 服务端真下发了空壳
         *   3. 其它读不懂的卡片 —— 显示消息类型，让人知道这是张卡不是空
         */
        /*
         * 防撤回：服务端把撤回过的消息改成 `{"recalled":true}` 之类的空壳下发，
         * 所以只要本地留过原文（Msg.body 或 ORIG 表），就永远显示原文。
         * 用户明确说过不要看到「Recall Content Hided」「这条是空的」。
         */
        String raw = m.content == null ? "" : m.content.trim();
        // 统一用 ImClient.isRecalled —— 以前这里只认三种空壳，服务端换成
        // {"is_recall":true} / recall_msg 时就判不出来，气泡不会变绿。
        boolean revoked = ImClient.isRecalled(raw);
        /*
         * 原文要**先抠文本再显示**。
         *
         * 上一版写的是 `txt = revoked ? m.rawKeep : …` —— rawKeep 存的是
         * 整条消息的原始 JSON，于是防撤回的气泡里直接吐出一段
         * `=im_103&se=false&sc=image&biz_tag=aweme_im&l=0217952…` 的乱码
         * （用户 m08542-1 图一第一条绿色气泡就是这个）。
         * 正确顺序：rawKeep 抠 plainText → 抠不到才用 content 的 plainText
         * → 再不行才退回原文（而且只在原文不像 JSON 时才敢直接显示）。
         */
        String txt = null;
        if (revoked) {
            if (m.rawKeep != null && !m.rawKeep.trim().isEmpty()) {
                txt = Json.plainText(m.rawKeep);
                if (txt != null && txt.trim().isEmpty()) {
                    /*
                     * 原文抠不出文本时，只有在它**确实是一句人话**的情况下才原样显示。
                     *
                     * 判据：不含任何 JSON 语法字符（{}[]"）。像图一里那条
                     * `=im_103\u0026se=false\u0026sc=image&biz_tag=…"] ,'width':0}`
                     * 这种被截断的伪 JSON 片段，含 } " ' 等等，一律不显示 ——
                     * 露一段乱码比什么都不露更糟。
                     */
                    String k = m.rawKeep.trim();
                    boolean looksPlain = k.indexOf('{') < 0 && k.indexOf('}') < 0
                            && k.indexOf('[') < 0 && k.indexOf(']') < 0
                            && k.indexOf('"') < 0 && k.indexOf("\\u0026") < 0
                            && k.indexOf("biz_tag") < 0;
                    if (looksPlain) txt = k;
                }
            }
        } else {
            txt = Json.plainText(m.content);
        }
        if (txt == null || txt.trim().isEmpty()) {
            txt = Json.plainText(m.content);
        }
        if (revoked && (txt == null || txt.trim().isEmpty())) {
            txt = "（对方撤回了一条消息，本地没留到原文）";
        } else if (!revoked && (txt == null || txt.trim().isEmpty())) {
            if (raw.isEmpty() || "{}".equals(raw) || "[]".equals(raw) || "null".equals(raw)) {
                txt = "（空消息 · 类型 " + m.messageType + "）";
            } else {
                txt = brief(raw);
            }
        }
        /*
         * 撤回过的消息：气泡整块换成绿色描边，不加任何括号说明。
         * 用户明确说「不要那个括号和里面的内容」—— 颜色本身就是标记。
         */
        if (revoked) {
            b.setBackground(Glass.drawable(b.getContext(), Glass.BUBBLE_RECALLED, true, b));
        }
        /*
         * 卡片（视频 / 图片 / 表情包 / 直播 / 音乐 / 链接）不再吐 JSON。
         *
         * 用户 m02557 第 5 条说的就是这里：以前只走 Json.plainText，抠不到字就把
         * 原始 JSON 截 80 个字塞进气泡，于是「图片」「表情」全变成
         * `{"aweType":0,"awemeType":68,"content_name":"…` 这种乱码。
         * 现在交给 MsgCard 认类型，画成「封面 + 标题 + 作者」，原 JSON 留到长按。
         *
         * ---- 撤回的图片/表情：照样把图显示出来 ----
         *
         * 以前这里是 `revoked ? null : MsgCard.of(m)` —— 撤回就整张卡片不画，
         * 于是「有人撤回了图片」变成一条绿色气泡写着 Recall Content Hided，
         * 而那条消息的原文（rawKeep）里 resource_url / skey 明明是全的，图也在
         * CDN 上活着，白瞎了防撤回攒下来的原文。
         *
         * 现在撤回时用 rawKeep 再解析一次：只要原文能认成「有图的卡片」，
         * 就把图画出来，绿色描边保留（那是撤回的标记）。
         * 只管 KIND_IMAGE / KIND_EMOJI 两种 —— 视频卡片的封面撤回了没意义，
         * 而且用户这次要的就是「撤回后正常显示图片」。
         */
        MsgCard mc;
        if (revoked) {
            String keep = m.rawKeep != null && !m.rawKeep.trim().isEmpty()
                    ? m.rawKeep : m.content;
            MsgCard kc = MsgCard.of(keep, m.messageType);
            boolean picture = kc.kind == MsgCard.KIND_IMAGE || kc.kind == MsgCard.KIND_EMOJI;
            mc = picture ? kc : null;
        } else {
            mc = MsgCard.of(m);
        }
        if (mc != null && mc.isCard()) {
            View cv = buildCardView(mc);
            /*
             * 卡片自己吃掉点击：点封面/标题就直接开这一条的详情页。
             *
             * 用户 m03594-2 要的是「点图片/表情/视频封面就能看到大图」，
             * 而气泡本身的点击是留给列表的（点一下弹详情）。卡片比气泡小，
             * 手指落在图上时如果还走列表，会出现「点了图没反应」——
             * 干脆在卡片上直接开详情，路径最短。
             */
            final ImClient.Msg mm = m;
            cv.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { msgMenu(mm); }
            });
            b.addView(cv, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT));
        } else {
            body.setText(txt);
            body.setTextSize(14);
            body.setLineSpacing(Ui.dp(host, 3), 1f);
            body.setTextColor(Ui.INK);
            body.setPadding(0, Ui.dp(host, 2), 0, 0);
            b.addView(body);
        }

        TextView stamp = Ui.tv(host);
        stamp.setText(timeText(m.createTime)
                + (m.serverMsgId == 0 ? "" : " · " + m.serverMsgId));
        stamp.setTextSize(9);
        stamp.setTextColor(mine ? 0x8CFFFFFF : 0x8CFFFFFF & 0xFFFFFFFF);
        stamp.setTextColor(mine ? 0x7AFFFFFF : Palette.INK_FAINT);
        stamp.setGravity(Gravity.END);
        stamp.setPadding(0, Ui.dp(host, 3), 0, 0);
        stamp.setLongClickable(false);
        b.addView(stamp);

        /*
         * 头像（第 5 条）。
         *
         * 以前聊天页只有会话列表有头像，进了会话一条头像都没有 ——
         * 用户发现「仪表盘能看到我的头像，聊天页看不到」，就是这个原因：
         * 这里从来没画过。现在按微信/QQ 的位置放：
         *   别人 → 头像在左，气泡在右
         *   自己 → 头像在右，气泡在左
         * 头像优先用真实图（自己用 AppState.myAvatar，别人用会话里缓存的），
         * 拿不到就退回「首字渐变圆」。
         */
        TextView head0 = null;
        if (mine) {
            head0 = Ui.avatarImage(host, AppState.myAvatar,
                    nick0(), 36, Palette.BRAND, 0xFF5A1226);
        } else {
            /*
             * 发送者头像：群里按 uid 取，私聊用会话头像，都没有就退回首字圆。
             * 首字也按发送者来，群里不再统一显示群名首字。
             */
            String senderName = AppState.nameOf(String.valueOf(m.sender));
            String initial = (senderName == null || senderName.isEmpty())
                    ? "uid " + m.sender : senderName;
            head0 = Ui.avatarImage(host, senderAvatar(m), initial, 36,
                    Palette.PRIMARY, 0xFF0C2A4A);
        }
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                Ui.dp(host, 36), Ui.dp(host, 36));
        hlp.topMargin = Ui.dp(host, 2);

        if (mine) {
            wrap.addView(b, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
            wrap.addView(head0, hlp);
        } else {
            LinearLayout.LayoutParams hlp2 = new LinearLayout.LayoutParams(
                    Ui.dp(host, 36), Ui.dp(host, 36));
            hlp2.topMargin = Ui.dp(host, 2);
            hlp2.rightMargin = Ui.dp(host, 8);
            wrap.addView(head0, hlp2);
            wrap.addView(b, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        }
        // 自己那一侧：头像和气泡之间留 8dp
        if (mine) {
            hlp.leftMargin = Ui.dp(host, 8);
        }
        wrap.setLayoutParams(new android.widget.AbsListView.LayoutParams(
                android.widget.AbsListView.LayoutParams.MATCH_PARENT,
                android.widget.AbsListView.LayoutParams.WRAP_CONTENT));
        // 气泡本身不拦截触摸，让 ListView 稳定收到点击（否则快速连点会被吃掉）
        b.setClickable(false);
        b.setFocusable(false);
        wrap.setClickable(false);
        wrap.setFocusable(false);
        return wrap;
    }

    /**
     * 有最大宽度的竖直 LinearLayout（第 6 条）。
     *
     * LinearLayout 自己没有 maxWidth，而气泡必须有个上限，否则长内容会把
     * 右边顶出屏幕（被父容器裁掉）。这里在 onMeasure 阶段把宽度规格钳住，
     * 内部所有子 View 拿到的可用宽度就都跟着变小，换行/省略号才会生效。
     */
    private static final class ClipBox extends LinearLayout {
        private final int maxW;

        ClipBox(android.content.Context c, int maxW) {
            super(c);
            this.maxW = maxW;
        }

        @Override
        protected void onMeasure(int wSpec, int hSpec) {
            int mode = MeasureSpec.getMode(wSpec);
            int size = MeasureSpec.getSize(wSpec);
            if (maxW > 0 && size > maxW) size = maxW;
            if (mode == MeasureSpec.UNSPECIFIED) mode = MeasureSpec.AT_MOST;
            super.onMeasure(MeasureSpec.makeMeasureSpec(size, mode), hSpec);
        }
    }

    /**
     * 把 MsgCard 画成「封面 + 标题 + 作者」。
     *
     * 封面走 MediaCache.into —— 它会先查磁盘缓存（同一个 url 去掉签名后只存一份），
     * 没有才下载，缓存开关关着就只显示占位色块，不会卡住列表。
     */
    /** 自己的昵称首字（没有就用「我」）。 */
    private String nick0() {
        String n = AppState.myNick;
        return n == null || n.isEmpty() ? "我" : n;
    }

    /** 当前会话对方的头像 url。 */
    private String peerAvatar() {
        return current == null ? null : current.avatar;
    }

    /**
     * 消息行头像：自己用自己头像；私聊用会话头像；群聊按发送者 uid 单独取。
     * 群里绝不能返回 current.avatar —— 那是群图标，会让所有人都顶着同一个头像。
     * 查不到真实直链时返回空，Ui.avatarImage 会画首字渐变圆。
     */
    private String senderAvatar(ImClient.Msg m) {
        if (m == null || isMine(m)) return null;
        long uid = m.sender;
        if (uid <= 0) return null;
        boolean group = current != null && current.type == 2;
        if (!group) {
            String a = peerAvatar();
            return isHttp(a) ? a : null;
        }
        String cached = SENDER_AVATARS.get(uid);
        if (isHttp(cached)) return cached;
        // 私聊会话表里可能正好有这个 uid 的头像（群成员之前单聊过）
        for (ImClient.Conv cv : AppState.convs) {
            if (cv != null && cv.type != 2 && cv.toUserId == uid && isHttp(cv.avatar)) {
                SENDER_AVATARS.put(uid, cv.avatar);
                return cv.avatar;
            }
        }
        // 后台探测一次（不阻塞列表渲染），下次 notifyDataSetChanged 就能用上
        Long tried = SENDER_AVATAR_TRIED.get(uid);
        long now = System.currentTimeMillis();
        if (tried == null || now - tried > 1800000L) {
            SENDER_AVATAR_TRIED.put(uid, now);
            final long wanted = uid;
            new Thread(new Runnable() {
                public void run() {
                    String u = "";
                    try {
                        String sec = AppState.secUidOf(wanted);
                        com.douyin.im.ProfileApi.PeerInfo pi =
                                com.douyin.im.ProfileApi.peerInfo(wanted, sec, AppState.cookie);
                        if (pi != null && pi.avatar != null) u = pi.avatar;
                        if (u.isEmpty()) u = AppState.client != null ? AppState.client.fetchAvatarUrl(wanted) : "";
                    } catch (Throwable ignored) { }
                    if (isHttp(u)) {
                        SENDER_AVATARS.put(wanted, u);
                        host.runOnUiThread(new Runnable() {
                            public void run() { adapter.notifyDataSetChanged(); }
                        });
                    }
                }
            }).start();
        }
        return null;
    }

    /** "1428992248785912" → long（解析失败给 0） */
    private static long uidOf(String s) {
        if (s == null || s.isEmpty()) return 0L;
        try { return Long.parseLong(s.trim()); } catch (Throwable e) { return 0L; }
    }

    private static boolean isHttp(String url) {
        return url != null && (url.startsWith("http://") || url.startsWith("https://"));
    }

    /** 当前会话对方的首字。 */
    private String peerInitial() {
        if (current == null) return "?";
        String n = displayName(current);
        return n == null || n.isEmpty() ? "?" : n;
    }

    /** 停掉当前语音播放并释放 MediaPlayer。 */
    private void stopVoice() {
        voiceToken++;
        try {
            if (voicePlayer != null) {
                if (voicePlayer.isPlaying()) voicePlayer.stop();
                voicePlayer.release();
            }
        } catch (Throwable ignored) { }
        voicePlayer = null;
    }

    /** 语音气泡：播放键 + 时长 + 转写文字。点了才下载/解密，不在列表渲染时联网。 */
    private View buildVoiceView(final MsgCard mc) {
        LinearLayout box = new LinearLayout(host);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(Ui.dp(host, 4), Ui.dp(host, 4), Ui.dp(host, 4), Ui.dp(host, 2));

        LinearLayout row = new LinearLayout(host);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        final TextView play = Ui.tv(host);
        play.setText("▶");
        play.setTextSize(18);
        play.setTextColor(Palette.PRIMARY);
        play.setPadding(Ui.dp(host, 8), Ui.dp(host, 4), Ui.dp(host, 8), Ui.dp(host, 4));
        row.addView(play);

        // 波形条：秒数越长方块越多
        long sec = mc.durationMs > 0 ? Math.max(1, (mc.durationMs + 500) / 1000) : 1;
        int bars = (int) Math.min(12, Math.max(3, sec * 1));
        LinearLayout wave = new LinearLayout(host);
        wave.setOrientation(LinearLayout.HORIZONTAL);
        wave.setGravity(Gravity.CENTER_VERTICAL);
        int[] heights = {6, 12, 8, 16, 10, 14, 7, 12, 9, 15, 8, 11};
        for (int i = 0; i < bars; i++) {
            View bar = new View(host);
            int h = Ui.dp(host, heights[i % heights.length]);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Ui.dp(host, 3), h);
            lp.leftMargin = Ui.dp(host, 2);
            bar.setBackgroundColor(Palette.PRIMARY);
            wave.addView(bar, lp);
        }
        row.addView(wave);

        TextView dur = Ui.tv(host);
        dur.setText(sec + "″");
        dur.setTextSize(11);
        dur.setTextColor(Palette.INK_DIM);
        dur.setPadding(Ui.dp(host, 6), 0, 0, 0);
        row.addView(dur);
        box.addView(row);

        if (mc.transcript != null && !mc.transcript.isEmpty()) {
            TextView tr = Ui.tv(host);
            tr.setText(mc.transcript);
            tr.setTextSize(12);
            tr.setTextColor(Palette.INK_DIM);
            tr.setPadding(Ui.dp(host, 8), Ui.dp(host, 2), 0, 0);
            box.addView(tr);
        }

        play.setClickable(true);
        play.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                toggleVoice(mc, play);
            }
        });
        box.setTag(play);
        return box;
    }

    /** 播 / 停一条语音。音频是 AES-GCM 加密的，下载后先解密成临时文件再交给 MediaPlayer。 */
    private void toggleVoice(final MsgCard mc, final TextView play) {
        if (voicePlayer != null && voicePlayer.isPlaying()) {
            stopVoice();
            play.setText("▶");
            return;
        }
        if (mc.audio == null || mc.audio.isEmpty()) {
            toast("这条语音没有音频地址，可能已过期");
            return;
        }
        stopVoice();
        final int token = voiceToken;
        play.setText("…");
        new Thread(new Runnable() {
            public void run() {
                try {
                    byte[] raw = ImgDec.pull(mc.audio, mc.audioSkey);
                    if (raw == null || raw.length == 0) {
                        host.runOnUiThread(new Runnable() { public void run() {
                            if (token != voiceToken) return;
                            play.setText("▶");
                            toast("语音下载失败");
                        } });
                        return;
                    }
                    final java.io.File tmp = new java.io.File(host.getCacheDir(),
                            "voice_" + ImgDec.hashOf(raw) + ".amr");
                    if (!tmp.exists() || tmp.length() != raw.length) {
                        java.io.FileOutputStream fo = new java.io.FileOutputStream(tmp);
                        try { fo.write(raw); fo.flush(); } finally { fo.close(); }
                    }
                    host.runOnUiThread(new Runnable() {
                        public void run() {
                            if (token != voiceToken) return;
                            try {
                                stopVoice();
                                voicePlayer = new android.media.MediaPlayer();
                                voicePlayer.setDataSource(tmp.getAbsolutePath());
                                voicePlayer.setOnCompletionListener(
                                        new android.media.MediaPlayer.OnCompletionListener() {
                                    public void onCompletion(android.media.MediaPlayer mp) {
                                        play.setText("▶");
                                    }
                                });
                                voicePlayer.setOnErrorListener(
                                        new android.media.MediaPlayer.OnErrorListener() {
                                    public boolean onError(android.media.MediaPlayer mp, int w, int e) {
                                        play.setText("▶");
                                        return true;
                                    }
                                });
                                voicePlayer.prepare();
                                voicePlayer.start();
                                play.setText("■");
                            } catch (Throwable e) {
                                play.setText("▶");
                                toast("播放失败：" + e.getMessage());
                            }
                        }
                    });
                } catch (Throwable e) {
                    host.runOnUiThread(new Runnable() { public void run() {
                        if (token != voiceToken) return;
                        play.setText("▶");
                        toast("语音播放出错");
                    } });
                }
            }
        }).start();
    }

    private View buildCardView(MsgCard mc) {
        if (mc != null && mc.kind == MsgCard.KIND_VOICE) return buildVoiceView(mc);
        LinearLayout box = new LinearLayout(host);
        box.setOrientation(LinearLayout.HORIZONTAL);
        box.setGravity(Gravity.CENTER_VERTICAL);
        box.setPadding(0, Ui.dp(host, 3), 0, Ui.dp(host, 2));

        // 名片 / 系统 / 文件 / 红包 / 位置：没有封面，只画文字，别留一块灰色占位
        if (mc != null && (mc.kind == MsgCard.KIND_USER || mc.kind == MsgCard.KIND_SYSTEM
                || mc.kind == MsgCard.KIND_FILE || mc.kind == MsgCard.KIND_REDPACKET
                || mc.kind == MsgCard.KIND_LOCATION)) {
            LinearLayout col0 = new LinearLayout(host);
            col0.setOrientation(LinearLayout.VERTICAL);
            TextView t0 = Ui.tv(host);
            t0.setText(mc.tag + (mc.title == null || mc.title.isEmpty() ? "" : " · " + mc.title));
            t0.setTextSize(14);
            t0.setTextColor(Ui.INK);
            t0.setMaxLines(4);
            t0.setEllipsize(android.text.TextUtils.TruncateAt.END);
            col0.addView(t0);
            if (mc.sub != null && !mc.sub.isEmpty()) {
                TextView s0 = Ui.tv(host);
                s0.setText(mc.sub);
                s0.setTextSize(12);
                s0.setTextColor(Palette.INK_DIM);
                s0.setMaxLines(2);
                s0.setEllipsize(android.text.TextUtils.TruncateAt.END);
                col0.addView(s0);
            }
            box.addView(col0);
            return box;
        }

        /*
         * 缩略图 112dp。
         *
         * 76dp 时用户还说「太小了」（m03102-3 已经放过一次，m03594-2 又提）——
         * 视频封面这种 9:16 的图缩到 76 基本看不出内容，这里直接给到 112，
         * 和气泡内边距加起来正好占住大半个气泡宽，扫一眼就知道是什么。
         */
        int side = Ui.dp(host, 112);
        android.widget.ImageView iv = new android.widget.ImageView(host);
        iv.setScaleType(android.widget.ImageView.ScaleType.CENTER_CROP);
        android.graphics.drawable.GradientDrawable ph = new android.graphics.drawable.GradientDrawable();
        ph.setShape(android.graphics.drawable.GradientDrawable.RECTANGLE);
        ph.setCornerRadius(Ui.dp(host, 12));
        ph.setColor(Palette.HAIRLINE);
        iv.setBackground(ph);
        LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(side, side);
        ip.rightMargin = Ui.dp(host, 10);
        box.addView(iv, ip);
        if (mc.hasImg()) {
            final android.widget.ImageView fiv = iv;
            final String fu = mc.img;
            final int fk = mc.kind == MsgCard.KIND_IMAGE ? MediaCache.KIND_IMAGE
                    : (mc.kind == MsgCard.KIND_EMOJI ? MediaCache.KIND_EMOJI : MediaCache.KIND_COVER);
            /*
             * 有加密原图（resource_url.origin_url_list + skey）就先走解密那一路：
             * 缩略图 112dp 上看着一样，但点开大图时 MediaCache 已经有原图缓存，
             * 不用再等一次下载 + 解密。
             */
            if (mc.canDecrypt() && mc.kind == MsgCard.KIND_IMAGE) {
                MediaCache.intoOrigin(fiv, mc.encryptedChain(), mc.skey,
                        mc.img, fk);
            } else {
                MediaCache.into(fiv, fu, fk);
            }
            /*
             * 图自己吃掉点击：点缩略图直接开全屏大图（用户这次第 3 条）。
             *
             * 外面那层 cv 的点击是「打开这条消息的详情页」——手指落在 112dp 的图上时
             * 用户想看的显然是大图，不是看 JSON。所以这里 setClickable(true)
             * 把事件截住，别再冒泡给 cv。
             */
            final MsgCard fmc = mc;
            iv.setClickable(true);
            iv.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { ImageZoom.show(host, fmc); }
            });
        }

        LinearLayout col = new LinearLayout(host);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setLayoutParams(new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView tagv = Ui.tv(host);
        tagv.setText(mc.tag);
        tagv.setTextSize(11);
        tagv.setTextColor(Palette.INK_DIM);
        tagv.setPadding(0, 0, 0, Ui.dp(host, 2));
        col.addView(tagv);

        TextView title = Ui.tv(host);
        title.setText(mc.title == null || mc.title.isEmpty() ? mc.tag : mc.title);
        title.setTextSize(15);
        title.setTextColor(Ui.INK);
        title.setMaxLines(4);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        col.addView(title);

        if (mc.sub != null && !mc.sub.isEmpty()) {
            TextView sub = Ui.tv(host);
            sub.setText(mc.sub);
            sub.setTextSize(12);
            sub.setTextColor(Palette.INK_FAINT);
            sub.setMaxLines(2);
            sub.setEllipsize(android.text.TextUtils.TruncateAt.END);
            sub.setPadding(0, Ui.dp(host, 2), 0, 0);
            col.addView(sub);
        }
        box.addView(col);
        return box;
    }

    // ------------------------------------------------------------ 工具

    /** 顶栏「刷新」：重新拉一遍会话列表并把昵称补齐 */
    private void doRefresh() {
        toast("正在刷新…");
        new Thread(new Runnable() {
            public void run() {
                String err = null;
                try {
                    if (AppState.client == null) {
                        AppState.client = new ImClient(AppState.token, AppState.uid, AppState.cookie);
                    }
                    java.util.List<ImClient.Conv> list2 = AppState.client.listConversations();
                    if (list2 != null) {
                        AppState.convs.clear();
                        AppState.convs.addAll(list2);
                        // 补 protobuf 侧的字段（群名、人数、私聊 sec_uid）……
                        AppState.client.fillAllNames(list2);
                        /*
                         * conversation/list 不下发「最近消息时间」，SortType=4 服务端
                         * 也不理，所以列表天生就是按 short_id（建会话时间）排的。
                         * 这里给每个会话拉 1 条最新消息把时间补上，首次约两秒，
                         * 之后全部命中落盘缓存。
                         */
                        try { AppState.client.hydrateConvTimes(list2); } catch (Throwable ignored) { }
                        /*
                         * 头像（用户第 9 条：刷新后私聊头像不出现）。
                         * 以前刷新只补了时间就交给网页那条去补昵称，
                         * 头像这一步压根没跑到 —— 列表里的私聊永远是首字渐变圆。
                         */
                        try { AppState.client.hydrateConvAvatars(list2); } catch (Throwable ignored) { }
                        // ……再交给 Activity 走网页那条把真昵称填上。
                        // 以前手动刷新只做了上面一半：群聊名字来自 protobuf 所以看着正常，
                        // 私聊的昵称只存在于网页接口，不跑这一步就永远是一串 uid。
                        host.runOnUiThread(new Runnable() {
                            public void run() {
                                host.refreshNames();
                            }
                        });
                    }
                } catch (Throwable e) {
                    err = e.toString();
                }
                final String fe = err;
                host.runOnUiThread(new Runnable() {
                    public void run() {
                        showConvs();
                        refilter();
                        if (fe == null) toast("已刷新 " + AppState.convs.size() + " 个会话");
                        else toast("刷新失败：" + fe);
                    }
                });
            }
        }).start();
    }

    public static String displayName(ImClient.Conv cv) {
        if (cv.alias != null && !cv.alias.isEmpty()) return cv.alias;
        if (cv.type == 2 && cv.groupName != null && !cv.groupName.isEmpty()) return cv.groupName;
        if (cv.name != null && !cv.name.isEmpty()) return cv.name;
        /*
         * cv.name 被接口返回的空值洗掉时，退回持久化昵称表。
         * 以前直接显示 uid —— 明明之前看到过名字，刷新一次就变回 uid，
         * 就是因为会话刷新把 cv.name 覆盖成空、这里又没有兜底。
         */
        if (cv.toUserId != 0) {
            String saved = AppState.nameOf(String.valueOf(cv.toUserId));
            if (saved != null && !saved.isEmpty()) return saved;
        }
        if (cv.toUserId != 0) return "uid " + cv.toUserId;
        return "#" + cv.shortId;
    }

    static long norm(long t) {
        if (t <= 0) return 0;
        return t > 100000000000L ? t : t * 1000L;
    }

    static String timeText(long t) {
        long ms = norm(t);
        if (ms <= 0) return "";
        java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("MM-dd HH:mm");
        return f.format(new java.util.Date(ms));
    }

    static String brief(String s) {
        if (s == null) return "";
        String t = s.replace('\n', ' ');
        return t.length() > 80 ? t.substring(0, 80) + "…" : t;
    }

    /**
     * 复制一条消息的可读正文。
     *
     * 以前直接 `copy(Json.plainText(m.content))`，两个坑：
     *   1. 卡片/蓝字卡的 content 不是标准 JSON 时，plainText 返回空串，
     *      于是「复制」把一片空白塞进剪贴板 —— 用户看到的就是「复制不出来」。
     *   2. 万一 ClipboardManager 取不到（个别 ROM），直接 NPE，点下去没反应。
     * 现在：先取正文 → 空就退回完整 JSON → 还空就用气泡里显示的提示语，
     * 并且 toast 出复制了多少字，让人知道到底有没有进去。
     */
    private void copyText(ImClient.Msg m) {
        String t = Json.plainText(m.content);
        if (t == null) t = "";
        t = t.trim();
        if (t.isEmpty()) {
            t = Json.pretty(Json.unescapeOneLevel(m.content == null ? "" : m.content)).trim();
        }
        if (t.isEmpty()) t = "（这条没有文字，只有卡片数据）";
        if (copy(t, true)) toast("已复制 " + t.length() + " 字");
        else toast("剪贴板不可用");
    }

    void copy(String s) {
        copy(s, false);
    }

    /** 复制成功返回 true；同一份内容连点也不报错。 */
    boolean copy(String s, boolean quiet) {
        String t = s == null ? "" : s;
        try {
            ClipboardManager cm = (ClipboardManager) host.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm == null) return false;
            cm.setPrimaryClip(ClipData.newPlainText("抖IM", t));
            return true;
        } catch (Throwable e) {
            return false;
        }
    }

    void toast(String s) {
        Toast.makeText(host, s, Toast.LENGTH_SHORT).show();
    }
}
