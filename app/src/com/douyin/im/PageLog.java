package com.douyin.im;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Typeface;
import android.os.Looper;
import android.text.Layout;
import android.view.Gravity;
import android.view.View;
import android.view.ViewTreeObserver;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** 日志页：全部日志 + 过滤 + 清空 + 保存到本地。 */
public class PageLog extends LinearLayout {

    private final MainActivity host;
    private final EditText filterEdit;
    private final TextView logView;
    private final TextView countView;
    /** 日志容器：自动滚动要操作它，所以得留字段 */
    private ScrollView scroller;
    /** 自动滚动开关（默认开）。关掉后新日志进来自动停在上次看的位置。 */
    private boolean autoScroll = true;
    private Button autoBtn;
    /** 全局日志订阅句柄 */
    private LogStore.Sink sink;
    /** 分类开关胶囊（用户第 1 条：每个类别一种颜色，可以单独关掉） */
    private final java.util.ArrayList<Button> catBtns = new java.util.ArrayList<Button>();
    private boolean dirty = false;
    private boolean refreshPending = false;

    /**
     * 显示上限：不管自动滚动开还是关，都只画最近 600 条。
     *
     * 以前关掉自动滚动会放宽到 8000 条 —— 那是个坑：切开关的瞬间内容从
     * 600 行暴涨到几千行，TextView 要重新排版整段文本，scrollY 被夹、
     * 位置漂移全在这一下发生。统一 600 之后，切开关不再改变内容长度，
     * 这一整类抖动直接消失。LogStore 内存里仍然是 20000 行，搜索和导出不受影响。
     */
    private static final int MAX_SHOWN = 600;
    /** 自动滚动开着时的合并重绘间隔 */
    private static final int LIVE_RENDER_MS = 300;
    /**
     * 关掉自动滚动后的重绘间隔。
     *
     * 用户此刻在看旧内容，末尾追加多少行都跟他没关系；几千行的
     * SpannableStringBuilder 每 300ms 重建一次纯属白烧 CPU，放到 1s。
     */
    private static final int IDLE_RENDER_MS = 1000;

    // ------------------------------------------------------------------
    // 滚动锚点（本次修复的核心）
    //
    // 用户报障：关掉自动滚动之后，页面还是会自己往上滑。
    //
    // 旧实现记绝对 scrollY，在 render() 里 setText 之后用 logView.post 把它
    // scrollTo 回去。四个病根叠在一起：
    //
    //   1) View.post 的回调**不保证**排在 measure/layout 之后 —— 它只是往主
    //      线程队列塞一条消息，而布局是 Choreographer 的遍历消息，谁先跑看
    //      运气。跑在前面时 getHeight() 还是旧值，算出来的 max 偏小，
    //      scrollTo 被夹小；紧接着 keepY = y 把这个**被夹小的值**记成新基准，
    //      于是每 300ms 掉一截，看起来就是自己一路往上滑。
    //   2) setText → requestLayout，真正的布局在 render() 返回之后才跑。
    //      那次布局会把 scrollY 夹回新范围，此时 programmatic 早就是 false，
    //      夹出来的值被 onScrollChanged 当成「用户滚到了这里」写进 keepY。
    //   3) 可滚范围算成 logView.getHeight() - scroller.getHeight()，漏掉
    //      ScrollView 自己的上下 padding（这里各 10dp），永远比真实范围小
    //      20dp，每轮再被拉上去一点。
    //   4) 显示窗口只留最新 N 条，每来一行就挤掉最前面一行，内容整体上移；
    //      像素位置不动，眼睛盯的那一行就一行一行往上跑。
    //
    // 现在不记像素，记**哪一行**：
    //   - 锚点 = 该行在 LogStore 里的绝对序号（dropped() + 下标；头部裁剪时
    //     序号不变）+ 行内字符偏移（长行会折行，只记行号不够）+ 相对该行
    //     顶部行的像素偏移。日志只往末尾追加、只从头部裁剪，序号就是稳定身份。
    //   - 还原时机改到 OnPreDraw：measure/layout 已经跑完、还没绘制的时刻，
    //     TextView 的 Layout 一定是新的，一次到位，不闪不跳。
    //   - 布局期间产生的所有 onScrollChanged 一律被 frozen 挡掉，不进锚点。
    //   - 可滚范围用 ScrollView 自己的公式（含 padding），不再手工瞎算。
    // ------------------------------------------------------------------

    /** 每个显示行在正文里的起始字符下标 */
    private int[] lineStarts = new int[0];
    /** 每个显示行的绝对序号（LogStore.dropped() + 全量下标） */
    private long[] lineSeq = new long[0];
    /** 当前显示了多少行 */
    private int shownLines = 0;
    /** 上一次 render 时 LogStore 全量有多少行 */
    private int fullSize = 0;
    /** 上一次 render 时 LogStore 头部已经被丢掉多少行 */
    private long fullDropped = 0;

    /** 锚点行的绝对序号 */
    private long anchorSeq = -1;
    /** 锚点行内的字符偏移 */
    private int anchorInLine = 0;
    /** 视口顶部到锚点所在视觉行顶部的像素 */
    private int anchorDelta = 0;
    private boolean anchorValid = false;

    /** 有待还原的位置 */
    private boolean pendingRestore = false;
    /** 有待贴到底部 */
    private boolean pendingBottom = false;
    /** 贴底还要再补一帧（内容变高后视口要跟上，见 applyPendingScroll） */
    private boolean bottomPending2 = false;
    /**
     * setText 到锚点还原完成之间为 true。
     *
     * 这段时间里 ScrollView 会因为重新布局把 scrollY 归零/夹小，那些
     * onScrollChanged 全是布局副作用，不能当成「用户滚到了这里」。
     */
    private boolean frozen = false;

    /** 手指是不是正按在日志上 */
    private boolean touching = false;
    /** 当前显示窗口在 LogStore 全量里的起点 */
    private int winBase = 0;
    /** 当前显示窗口覆盖了多少行 */
    private int winCount = 0;
    /**
     * 窗口滞后余量（行）。
     *
     * 锚点离窗口上下边缘都还有 MARGIN 行时，窗口原地不动；只有快顶到边缘才
     * 挪一次。没有它，窗口每滚一行就重排一次，白烧 CPU 还闪。
     */
    private static final int MARGIN = 80;
    /** 上一次真正送进 TextView 的正文 —— 内容没变就不 setText，躲掉无谓重排 */
    private String lastText = null;
    /** 等新 Layout 的帧数上限 —— 防止「永远等不到」变成无限重绘 */
    private int waitFrames = 0;
    private static final int MAX_WAIT_FRAMES = 8;

    /** 布局完成、绘制之前校一次滚动位置 —— 唯一「Layout 一定是最新的」时机 */
    private final ViewTreeObserver.OnPreDrawListener preDraw =
            new ViewTreeObserver.OnPreDrawListener() {
                public boolean onPreDraw() {
                    applyPendingScroll();
                    return true;
                }
            };

    public PageLog(MainActivity h) {
        super(h);
        host = h;
        setOrientation(VERTICAL);
        setBackgroundColor(Palette.PAGE);
        setPadding(Ui.dp(h, 20), Ui.statusBar(h) + Ui.dp(h, 14), Ui.dp(h, 20), Ui.dp(h, 14));

        addView(Ui.title(h, "日志", "引擎日志 · 实时刷新"));

        /*
         * 这一行原本显示「第 x-y 行 · 共 N 行 · 上限 600」。
         *
         * 用户这次第 4 条：「把日志显示行数的字删了」—— 那就整行不显示。
         * 字段和 setText 调用都留着（下面还有几处会写它），只是永远不挂到界面上，
         * 免得以后想放回来还得改一遍布局；GONE 掉不会占高度，视觉上等于没有。
         */
        countView = Ui.tv(h);
        countView.setTextSize(11);
        countView.setTextColor(Ui.INK_FAINT);
        countView.setPadding(0, Ui.dp(h, 2), 0, Ui.dp(h, 10));
        countView.setVisibility(GONE);
        addView(countView);

        filterEdit = Ui.edit(h);
        filterEdit.setHint("过滤：输入关键字，只看含它的行");
        filterEdit.setTextSize(12);
        filterEdit.setSingleLine(true);
        filterEdit.setTextColor(Palette.INK);
        filterEdit.setHintTextColor(Palette.INK_FAINT);
        filterEdit.setBackground(Glass.drawable(filterEdit.getContext(), Glass.FIELD, true, filterEdit));
        filterEdit.setPadding(Ui.dp(h, 12), Ui.dp(h, 8), Ui.dp(h, 12), Ui.dp(h, 8));

        /*
         * 第 6 条：搜索框和「自动滚动」放同一行，按钮在右边。
         *
         * 以前是上下两行：搜索框占满一行，自动滚动自己再占一行 ——
         * 一进日志页，上面五分之一全是控件，一条日志都看不见。
         * 现在并成一行：搜索框吃掉剩余宽度，按钮固定 38dp 跟在右边。
         */
        LinearLayout searchRow = new LinearLayout(h);
        searchRow.setOrientation(LinearLayout.HORIZONTAL);
        searchRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams srp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        srp.topMargin = Ui.dp(h, 10);
        addView(searchRow, srp);

        LinearLayout.LayoutParams fep = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        searchRow.addView(filterEdit, fep);
        filterEdit.addTextChangedListener(new android.text.TextWatcher() {
            public void afterTextChanged(android.text.Editable s) { render(); }
            public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            public void onTextChanged(CharSequence s, int a, int b, int c) { }
        });

        /*
         * 这一行只放「自动滚动」一枚小胶囊。
         *
         * 注意 addView 必须自己传 LayoutParams：Ui.row() 造出来的容器自己带的是
         * WRAP_CONTENT，但把它 addView 到 PageLog（竖直 LinearLayout）时如果不传参数，
         * 它会拿到默认的 MATCH_PARENT 高度 —— 于是这一行把整块剩余空间吃掉，
         * 下面的分类条和日志框全被挤成 0 高。
         */
        /*
         * 这一行高度钉死 38dp，不靠 WRAP_CONTENT。
         *
         * Ui.row() 自带的是 WRAP_CONTENT；一旦 addView 时拿不到正确的参数，
         * 这一行在某些测量路径下会被撑得很高，把下面的分类条和日志框挤掉。
         * 高度写死之后不依赖任何测量结果，谁来量都是 38dp。
         */
        autoBtn = Ui.pill(h, "自动滚动 开", false, new View.OnClickListener() {
            public void onClick(View v) {
                autoScroll = !autoScroll;
                if (autoScroll) {
                    anchorValid = false;
                } else {
                    frozen = false;
                    captureAnchor();
                }
                applyAutoUi();
                if (autoScroll) requestBottom();
                toast(autoScroll ? "已开启自动滚动" : "已关闭自动滚动");
            }
        });
        LinearLayout.LayoutParams abp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, Ui.dp(h, 36));
        abp.leftMargin = Ui.dp(h, 8);
        searchRow.addView(autoBtn, abp);
        applyAutoUi();

        /*
         * 分类开关：每一类一枚小胶囊，颜色就是那一类日志的颜色。
         * 关掉的类别在下面 render() 里整行跳过 —— 用户点一下就能把
         * 「上传/下载」这种刷屏的藏起来，只看消息。
         */
        /*
         * 第 1 条：分类按钮平铺满宽度。
         *
         * 原来是横向 ScrollView + 每枚 WRAP_CONTENT 的小胶囊 —— 五个分类
         * 只占屏幕左边三分之一，右边一大片空着，还得左右滑才能看全。
         * 五类正好能均分一行，那就均分：不用滑、不用猜、每个档位一样宽。
         */
        LinearLayout catRow = new LinearLayout(h);
        catRow.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < LogCat.COUNT; i++) {
            final int cat = i;
            Button b = Ui.btn(h);
            b.setText(LogCat.name(cat));
            b.setTextSize(10);
            b.setAllCaps(false);
            b.setTextColor(LogCat.isOff(cat) ? Palette.INK_FAINT : LogCat.color(cat));
            Ui.bold(b);
            b.setMinWidth(0);
            b.setMinimumWidth(0);
            b.setMinHeight(0);
            b.setMinimumHeight(0);
            b.setHeight(Ui.dp(h, 30));
            b.setPadding(Ui.dp(h, 10), 0, Ui.dp(h, 10), 0);
            b.setBackground(Glass.drawable(h, Glass.CHIP, true, b));
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                    0, Ui.dp(h, 30), 1f);
            if (i > 0) clp.leftMargin = Ui.dp(h, 5);
            b.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    LogCat.setOff(cat, !LogCat.isOff(cat));
                    refreshCat();
                    render();
                    toast(LogCat.isOff(cat) ? ("已隐藏「" + LogCat.name(cat) + "」") : ("已显示「" + LogCat.name(cat) + "」"));
                }
            });
            catBtns.add(b);
            catRow.addView(b, clp);
        }
        LinearLayout.LayoutParams csp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(h, 34));
        csp.topMargin = Ui.dp(h, 8);
        addView(catRow, csp);


        ScrollView sc = new ScrollView(h);
        scroller = sc;
        sc.setBackground(Glass.drawable(sc.getContext(), Glass.LOG_BOX, true, sc));
        sc.setPadding(Ui.dp(h, 10), Ui.dp(h, 10), Ui.dp(h, 10), Ui.dp(h, 10));
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f);
        sp.topMargin = Ui.dp(h, 10);
        sp.bottomMargin = Ui.dp(h, 4);
        addView(sc, sp);

        logView = Ui.tv(h);
        logView.setTextSize(11);
        logView.setTypeface(Typeface.MONOSPACE);
        logView.setTextColor(Palette.INK_DIM);
        logView.setTextIsSelectable(true);
        logView.setLongClickable(true);
        /*
         * 这里**不能**再额外 setFocusable(true) / setFocusableInTouchMode(true)。
         *
         * 用户 m08125-2：「一长按就自动往上滚」。
         * 病根是可聚焦：长按开始选字时 TextView 抢焦点，ScrollView 收到
         * requestChildFocus 会主动滚到「让焦点可见」的位置 —— 一个几千行的
         * TextView，焦点矩形在最上面，于是整页瞬间弹回顶部。
         * 文字选中只需要 setTextIsSelectable(true)（它内部会处理焦点），
         * 不要再手动加一遍。
         */
        sc.addView(logView, Ui.lp());

        /*
         * 记住用户滚到了哪一行。
         *
         * 用 ViewTreeObserver.OnScrollChangedListener 而不是 setOnScrollChangeListener：
         * 后者要 API 23，而这个项目的 minSdk 是 21。
         */
        sc.getViewTreeObserver().addOnScrollChangedListener(
                new ViewTreeObserver.OnScrollChangedListener() {
                    public void onScrollChanged() {
                        if (frozen) return;             // 布局副作用，不是用户意图
                        if (autoScroll) return;         // 自动滚动时不需要锚点
                        captureAnchor();
                    }
                });

        /*
         * 触摸冻结改在 dispatchTouchEvent 里做（见文件末尾的 override）。
         *
         * 上一版把 OnTouchListener 挂在 ScrollView 上 —— 那是错的：
         * TextView 是 selectable 的，ACTION_DOWN 会被它先消费掉，
         * ScrollView 的 onTouchEvent 根本不会被调用，listener 永远不触发，
         * touching 永远是 false，冻结等于没写。
         * 用户 m08168「还是不行」就是这个原因。
         */

        // 订阅全局日志：引擎每写一行都会回调 onLine，这里收到就增量刷。
        // 以前根本没注册，只有切页/改过滤才 render，所以看起来「不实时」。
        sink = new LogStore.Sink() {
            public void onLine(String line) { onNewLine(line); }
        };
        LogStore.register(sink);

        addPreDraw();
        render();
    }

    /**
     * 「自动滚动」按钮的外观（第 6 条）。
     *
     * 之前的毛病：构造时按钮是 Ui.pill(..., false, ...) —— 次按钮配色，
     * 字是 INK（白）；只有点过一次之后 onClick 里才把它改成 PRIMARY 蓝。
     * 所以「一开始白、关掉再打开才是蓝」。
     * 现在初始和切换都调这一个方法，打开=蓝、关闭=灰，从一开始就一致。
     */
    private void applyAutoUi() {
        if (autoBtn == null) return;
        autoBtn.setText(autoScroll ? "自动滚动 开" : "自动滚动 关");
        autoBtn.setTextColor(autoScroll ? Palette.PRIMARY : Palette.INK_DIM);
        Glass.apply(autoBtn, Glass.PILL_GHOST);
    }

    private void addPreDraw() {
        if (scroller == null) return;
        ViewTreeObserver vto = scroller.getViewTreeObserver();
        if (vto.isAlive()) {
            vto.removeOnPreDrawListener(preDraw);
            vto.addOnPreDrawListener(preDraw);
        }
    }

    private void removePreDraw() {
        if (scroller == null) return;
        ViewTreeObserver vto = scroller.getViewTreeObserver();
        if (vto.isAlive()) vto.removeOnPreDrawListener(preDraw);
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        addPreDraw();
    }

    @Override
    protected void onDetachedFromWindow() {
        removePreDraw();
        LogStore.unregister(sink);
        super.onDetachedFromWindow();
    }

    /** 新日志到达：攒一下再刷一次，避免高频写日志把 UI 拖死 */
    private void onNewLine(String line) {
        // LogStore.add 是引擎线程调的，这里的状态都只该在主线程动
        if (Looper.myLooper() != Looper.getMainLooper()) {
            post(new Runnable() {
                public void run() { onNewLine(line); }
            });
            return;
        }
        if (getVisibility() != VISIBLE) {
            dirty = true;
            return;
        }
        dirty = true;
        if (touching) return;      // 手指在日志上：等抬手再刷，否则选区会被 setText 冲掉
        if (refreshPending) return;
        refreshPending = true;
        postDelayed(new Runnable() {
            public void run() {
                refreshPending = false;
                if (dirty) {
                    dirty = false;
                    render();
                }
            }
        }, autoScroll ? LIVE_RENDER_MS : IDLE_RENDER_MS);
    }

    /** 切回这一页时补一次刷新（之前在后台攒下的日志在这里补上） */
    @Override
    protected void onVisibilityChanged(View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        if (visibility == VISIBLE) {
            dirty = false;
            addPreDraw();
            render();
        }
    }

    /** 一行日志用什么颜色 —— 全交给 LogCat 按前缀判类。 */
    private static int colorOf(String line) {
        return LogCat.color(LogCat.of(line));
    }

    /**
     * 顶部那行计数。
     *
     * 说清三件事：窗口现在盖的是哪一段、内存里一共有多少、上限是多少。
     * 用户提过要「日志条数显示上限 600 条」，直接把 600 写出来，
     * 免得他以为日志丢了 —— 其实内存里 20000 行都在，只是没全画出来。
     */
    private String countText(String kw, int shown, int base) {
        long from = fullDropped + base + 1;
        long to = fullDropped + base + shown;
        if (to < from) to = from;
        StringBuilder s = new StringBuilder();
        if (!kw.isEmpty()) s.append("匹配 ").append(shown).append(" 行 · ");
        s.append("第 ").append(from).append('-').append(to).append(" 行");
        s.append(" · 共 ").append(fullSize).append(" 行");
        s.append(" · 上限 ").append(MAX_SHOWN);
        return s.toString();
    }

    /** 分类胶囊的选中/关闭状态回显 */
    private void refreshCat() {
        for (int i = 0; i < catBtns.size(); i++) {
            Button b = catBtns.get(i);
            b.setTextColor(LogCat.isOff(i) ? Palette.INK_FAINT : LogCat.color(i));
        }
    }

    // ------------------------------------------------------------------
    // 锚点
    // ------------------------------------------------------------------

    /** 现在视口顶部是哪一行、偏了多少像素 —— 记下来 */
    private void captureAnchor() {
        if (scroller == null || logView == null || shownLines <= 0) return;
        /*
         * 视图还没有尺寸时不许采锚点。
         *
         * 切页 / 抽屉盖住 / 键盘弹起这些时刻，ScrollView 会被排成 0 高，
         * 里面的 scrollY 被夹到 0，onScrollChanged 照样会响。旧代码这时会
         * 老老实实把「顶部是第 0 行」记成锚点 —— 而锚点是**跨 render 存活**的，
         * 记坏一次就再也修不回来：之后每一帧都把你往顶部拉。
         * 这就是「刚打开好好的，搞了几下就坏了」。
         */
        if (scroller.getHeight() <= 0 || logView.getHeight() <= 0) return;
        Layout l = logView.getLayout();
        if (l == null || l.getLineCount() <= 0) return;
        int y = scroller.getScrollY();
        int vline = l.getLineForVertical(y);
        if (vline < 0) vline = 0;
        if (vline >= l.getLineCount()) vline = l.getLineCount() - 1;
        int off = l.getLineStart(vline);
        int idx = indexOfChar(off);
        if (idx < 0) return;
        anchorSeq = lineSeq[idx];
        anchorInLine = Math.max(0, off - lineStarts[idx]);
        anchorDelta = y - l.getLineTop(vline);
        anchorValid = true;
    }

    /** 把锚点那一行重新滚回视口顶部 */
    private void applyAnchor(Layout l) {
        if (!anchorValid || shownLines <= 0) return;
        /*
         * 锚点那一行已经被窗口头部裁掉了 —— 用户在看的内容已经不在正文里。
         *
         * 旧写法靠 indexOfSeq 的兜底（找不到就返回 0），于是每次重绘都把视口
         * 拉回第一行；而新日志还在往末尾涨、头部还在裁，屏幕上就是文字一行行
         * 往上爬。日志攒得越多爬得越快，所以「刚开好好的，刷一会儿就坏了」。
         *
         * 现在什么都不动：像素位置保持原样，锚点重新落到当前顶部那行。
         */
        if (anchorSeq < lineSeq[0]) {
            anchorValid = false;
            captureAnchor();
            return;
        }
        int idx = indexOfSeq(anchorSeq);
        if (idx < 0) return;
        int off = lineStarts[idx] + anchorInLine;
        int end = (idx + 1 < shownLines) ? lineStarts[idx + 1] : logView.getText().length();
        if (off > end) off = end;
        if (off < 0) off = 0;
        int vline = l.getLineForOffset(off);
        if (vline < 0) vline = 0;
        int y = l.getLineTop(vline) + anchorDelta;
        if (y < 0) y = 0;
        scroller.scrollTo(0, y);
    }

    /** 最大的 i 使 lineStarts[i] <= off（即 off 落在第 i 行里） */
    private int indexOfChar(int off) {
        int lo = 0, hi = shownLines - 1, ans = -1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            if (lineStarts[mid] <= off) { ans = mid; lo = mid + 1; }
            else hi = mid - 1;
        }
        return ans < 0 ? 0 : ans;
    }

    /** 绝对序号 seq 落在哪一行；已被头部裁掉就给第一行（离它最近） */
    private int indexOfSeq(long seq) {
        if (shownLines <= 0) return -1;
        int lo = 0, hi = shownLines - 1, ans = -1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            if (lineSeq[mid] <= seq) { ans = mid; lo = mid + 1; }
            else hi = mid - 1;
        }
        return ans < 0 ? 0 : ans;
    }

    /**
     * ScrollView 真实的可滚范围。
     *
     * 必须带上 ScrollView 自己的上下 padding —— ScrollView.scrollTo 内部就是
     * 按 child.getHeight() - (getHeight() - padTop - padBottom) 夹的。
     * 少算 padding 会让目标位置永远差 20dp，位置一轮一轮往上缩。
     */
    private int scrollRange() {
        if (scroller == null || logView == null) return 0;
        int viewport = scroller.getHeight() - scroller.getPaddingTop() - scroller.getPaddingBottom();
        return Math.max(0, logView.getHeight() - viewport);
    }

    /**
     * 贴底 —— **只走这一个入口**。
     *
     * 这里踩过两次坑，记下来别再犯：
     *
     * ① `scrollTo(0, Integer.MAX_VALUE)` 不能用。ScrollView 内部夹取是
     *    `(y + viewport > child) ? max(0, child - viewport) : y`，
     *    y 传 MAX_VALUE 时加法溢出成负数，条件不成立，mScrollY 被原样设成
     *    21 亿 —— 屏幕直接空白（用户 m08542-2）。
     *
     * ② 先用 `fullScroll(FOCUS_DOWN)` 再补一次精确对齐也不行，那是**滚两次**。
     *    两次之间只要有一个值算得不一样，肉眼看到的就是上下抖
     *    （用户 m08619-1「怎么又变成上下滚动了」）。
     *
     * 所以现在只用 `Layout.getLineTop(lineCount)` 算一次精确位置、滚一次。
     * 它不依赖 View 的测量高度（Layout 是文本布局，行数一定），
     * setText 之后只要 Layout 换成新的就准。
     */
    private void alignBottomExact() {
        if (scroller == null || logView == null) return;
        Layout l = logView.getLayout();
        if (l == null || l.getLineCount() <= 0) return;
        int y = l.getLineTop(l.getLineCount())
                - scroller.getHeight() + logView.getPaddingBottom();
        scroller.scrollTo(0, Math.max(0, y));
    }

    /** 贴底（记账版）：等布局完成后再校一次，别在这里同步滚 */
    private void requestBottom() {
        pendingBottom = true;
        bottomPending2 = false;
        if (scroller != null) scroller.postInvalidate();
    }

    /**
     * 布局已完成、即将绘制 —— 在这里校位置。
     *
     * 只有这里才能保证 TextView.getLayout() 已经是新文本的 Layout。
     * 还没布局完（getLayout() 为 null 或还是旧文本）就再排一帧，别急着改。
     */
    private void applyPendingScroll() {
        if (scroller == null || logView == null) { frozen = false; return; }
        if (!pendingBottom && !pendingRestore) { frozen = false; return; }
        Layout l = logView.getLayout();
        boolean ready = l != null && l.getText() == logView.getText() && l.getLineCount() > 0;
        if (!ready) {
            /*
             * 还没重新布局。等一帧再来 —— 但不能无限等：万一这帧永远不来
             * （文本没变、没有重绘），frozen 会一直挂住，之后用户滚动就记不进
             * 锚点了。等满 MAX_WAIT_FRAMES 帧就放弃这次还原。
             */
            if (++waitFrames <= MAX_WAIT_FRAMES) {
                scroller.postInvalidate();
                return;
            }
            waitFrames = 0;
            if (pendingBottom) {
                pendingBottom = false;
                alignBottomExact();
            }
            // 还原做不到就放弃，绝不拿旧 Layout 去套新文本 —— 那会算到错误的位置
            pendingRestore = false;
            frozen = false;
            return;
        }
        waitFrames = 0;

        if (pendingBottom) {
            pendingBottom = false;
            alignBottomExact();
        }
        if (pendingRestore) {
            pendingRestore = false;
            applyAnchor(l);
        }
        frozen = false;                     // 位置已经落定，之后的滚动才算用户意图

        /*
         * 自动滚动时 preDraw 就够了吗？不够。
         *
         * preDraw 跑在「布局完成、即将绘制」这一刻，Layout 已经是新文本，
         * 但 ScrollView 自己的高度要等这一帧 measure 完才定。所以这一帧
         * 算出来的 y 可能还差一点点，下一帧补一次就到位 —— 且**只补一次**，
         * 不会出现来回滚的观感（两次滚之间的差值就是视觉抖动）。
         */
        if (bottomPending2 && scroller != null) {
            bottomPending2 = false;
            scroller.post(new Runnable() {
                public void run() { alignBottomExact(); }
            });
        }
    }

    // ------------------------------------------------------------------
    // 渲染
    // ------------------------------------------------------------------

    public void render() {
        List<String> full = LogStore.all();
        fullSize = full.size();
        fullDropped = LogStore.dropped();

        /*
         * 先记住用户此刻看的是哪一行。
         *
         * 必须排在最前面：窗口要按锚点决定从哪开始截，而且 setText 一跑
         * Layout 就换成新的了，那时再采就是采自己的布局副作用。
         */
        if (!autoScroll && !frozen) captureAnchor();

        /*
         * 显示窗口：固定 600 行，起点由锚点决定，并且**带滞后**。
         *
         * 自动滚动开着 / 还没有锚点 → 贴末尾（最新 600 条）。
         *
         * 自动滚动关着：
         *   · 锚点还舒舒服服待在当前窗口里（离上下边缘都超过 MARGIN 行）
         *     → 窗口**原地不动**，base 沿用上一次的值。
         *   · 锚点快顶到边缘了 → 把窗口挪一次，让锚点回到从上往下四分之一处
         *     （上面 150 行够往上翻，下面 450 行够往下翻）。挪动那一帧由
         *     applyAnchor 把像素补回去，视觉上不动。
         *
         * 为什么这样就再也不飘：
         *   base 冻结 + anchorSeq 冻结 ⇒ 拼出来的正文跟上一轮一字不差 ⇒
         *   下面 same 判断直接跳过 setText ⇒ 一次重排都没有 ⇒ 位置零漂移。
         *   新日志全落在窗口之外，根本进不来。
         *
         * 为什么锚点必须留在窗口里：一旦被窗口头部裁掉，indexOfSeq 找不到
         * 只能退回第 0 行，scrollTo 就把视口拉到最顶上 —— 这是「一刷新就
         * 跳回顶部」的成因，也是旧代码 base 恒等于 size-600 时的老毛病：
         * 每来一行窗口就整体前滑一行，内容上移而像素不动，眼睛盯的那行就
         * 一行行往上跑。日志攒得越多跑得越快，所以现象是「刚打开好好的，
         * 刷一会儿就坏了」。
         *
         * LogStore 内存里仍是 20000 行，搜索和导出不受影响。
         */
        int limit = MAX_SHOWN;
        int base;
        if (autoScroll || !anchorValid) {
            base = Math.max(0, full.size() - limit);
        } else {
            long anchorIdx = anchorSeq - fullDropped;
            if (anchorIdx < 0) anchorIdx = 0;               // 已经被 LogStore 裁掉了
            /*
             * 滞后：锚点还舒舒服服待在当前窗口里（离上下边缘都超过 MARGIN 行）
             * 就**不动窗口**。只有快顶到边缘了，才把窗口挪一次，让锚点回到从上
             * 往下四分之一处 —— 上面留 150 行够往上翻，下面留 450 行够往下翻。
             *
             * 这一条就是「不再自己往上滑」的根：用户不动手，anchorSeq 不动，
             * base 也不动，拼出来的正文跟上一轮一字不差，下面 same 判断直接
             * 跳过 setText —— 一次重排都没有，位置零漂移。
             *
             * 为什么不能省掉这个判断、每帧都按锚点重算：那样子每次滚动都整段
             * 重排一次，白烧 CPU，还会闪。
             *
             * 为什么锚点必须留在窗口里：一旦被窗口头部裁掉，indexOfSeq 找不到
             * 只能退回第 0 行，scrollTo 就把视口拉到最顶上 —— 这是「一刷新就
             * 跳回顶部」的成因。
             */
            int rel = (int) (anchorIdx - winBase);
            boolean steady = winCount > 0 && rel >= MARGIN && rel < winCount - MARGIN;
            base = steady ? winBase : (int) Math.max(0L, anchorIdx - limit / 4);
        }
        int end = Math.min(full.size(), base + limit);
        full = new ArrayList<String>(full.subList(base, end));
        winBase = base;
        winCount = end - base;

        String kw = filterEdit.getText().toString().trim();
        String kwLower = kw.toLowerCase();

        /*
         * 有选区就不动正文（用户 m08125-2 / m08168：长按选字时页面弹回顶部）。
         *
         * setText() 会**销毁当前选区**，选区一没，TextView 会把
         * 「选择起点」重新滚进视口 —— 起点在几千行的最前面，于是整页弹到顶部。
         * 这跟位置记什么完全无关，是 TextView 自己的行为。
         *
         * 所以：只要用户选着字（getSelectionStart != getSelectionEnd），
         * 这一轮就只更新计数，正文一个字都不碰。用户点一下取消选中后自然恢复。
         */
        if (logView.getSelectionEnd() > logView.getSelectionStart()) {
            countView.setText("共 " + fullSize + " 行（选着字，先不刷新）");
            return;
        }

        // 锚点已经在方法开头采过了，这里只负责拼正文
        android.text.SpannableStringBuilder sb = new android.text.SpannableStringBuilder();
        int cap = Math.max(16, full.size());
        int[] starts = new int[cap];
        long[] seqs = new long[cap];
        int shown = 0;
        for (int i = 0; i < full.size(); i++) {
            String line = full.get(i);
            if (!kwLower.isEmpty() && line.toLowerCase().indexOf(kwLower) < 0) continue;
            if (LogCat.isOff(LogCat.of(line))) continue;
            if (shown >= starts.length) {
                starts = Arrays.copyOf(starts, starts.length * 2);
                seqs = Arrays.copyOf(seqs, seqs.length * 2);
            }
            starts[shown] = sb.length();
            seqs[shown] = fullDropped + base + i;
            sb.append(line).append('\n');
            sb.setSpan(new android.text.style.ForegroundColorSpan(colorOf(line)),
                    starts[shown], sb.length(), android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            shown++;
        }
        if (shown == 0) {
            sb.append(kw.isEmpty() ? "（还没有日志）" : "（没有匹配「" + kw + "」的行）");
            starts[0] = 0;
            seqs[0] = fullDropped + Math.max(0, fullSize - 1);
            shown = 1;
        }
        lineStarts = Arrays.copyOf(starts, shown);
        lineSeq = Arrays.copyOf(seqs, shown);
        shownLines = shown;

        /*
         * 正文没变就一个字都不碰。
         *
         * 关掉自动滚动、锚点又已经滑出末尾窗口之后，窗口是冻结的：每来一行
         * 日志拼出来的正文跟上一轮一模一样。这时候还 setText 一遍，TextView
         * 会重新排版整段文本、把 scrollY 夹一次、再发一串 onScrollChanged ——
         * 全是白干，而且正是位置漂移的来源。内容相同就直接跳过。
         */
        String text = sb.toString();
        boolean same = lastText != null && lastText.equals(text);
        if (same) {
            frozen = false;                 // 没有重排，不需要冻结，也不需要还原
            pendingRestore = false;
            pendingBottom = false;
            /*
             * 正文没变 —— 这时候**什么都不做**。
             *
             * 上一版在这里 `if (autoScroll) snapBottom()`，而 snapBottom 是
             * 立刻滚一次；同一轮 render 的 preDraw 里又会 alignBottomExact
             * 再滚一次，两次位置不完全相同 → 肉眼看到上下抖
             * （用户 m08619-1「怎么又变成上下滚动了」）。
             *
             * 正文没变就意味着布局没变，位置本来就不该动。
             */
            countView.setText(countText(kw, shown, base));
            return;
        }
        lastText = text;

        frozen = true;                      // 从这里到 preDraw 之间的滚动事件一律不采信
        pendingRestore = !autoScroll;
        pendingBottom = autoScroll;
        bottomPending2 = autoScroll;

        logView.setText(sb);
        countView.setText(countText(kw, shown, base));

        // 文本没变时 setText 不触发重绘，preDraw 也就不会来；这里兜一下
        scroller.postInvalidate();
    }

    public void append(String line) {
        // 直接重渲染会丢滚动位置，所以只在页面可见时按增量刷
        if (getVisibility() == VISIBLE) render();
    }

    /**
     * 手指按在日志页上时冻结重绘。
     *
     * 为什么 override dispatchTouchEvent 而不是给某个子 view 挂 listener：
     * 事件是从这里往下发的，无论 TextView 怎么消费都跑不掉 —— 这是唯一
     * 能保证「整个接触期间（含拖动选字手柄）」都被覆盖的位置。
     *
     * 返回 super 的结果，选中、滚动、长按全部照常工作。
     */
    @Override
    public boolean dispatchTouchEvent(android.view.MotionEvent e) {
        int a = e.getActionMasked();
        if (a == android.view.MotionEvent.ACTION_DOWN) {
            // 先把待还原的位置落定，再交给用户 —— 否则用户一碰就丢掉还原
            applyPendingScroll();
            touching = true;
            // 手指已经按上来了，后面所有滚动都是用户意图，别再当布局副作用丢掉
            frozen = false;
            pendingRestore = false;
            pendingBottom = false;
        } else if (a == android.view.MotionEvent.ACTION_UP
                || a == android.view.MotionEvent.ACTION_CANCEL) {
            touching = false;
            if (dirty) {
                dirty = false;
                render();
            }
        }
        return super.dispatchTouchEvent(e);
    }

    /** 下载日志：写一份到手机 Download/DSH-Go 下，用户能直接翻出来 */
    private void download() {
        try {
            java.io.File dir = new java.io.File(
                    android.os.Environment.getExternalStorageDirectory(), "Download/DSH-Go");
            //noinspection ResultOfMethodCallIgnored
            if (!dir.exists()) dir.mkdirs();
            String name = "douim-log-" + System.currentTimeMillis() + ".txt";
            java.io.File out = new java.io.File(dir, name);
            java.io.FileOutputStream fo = new java.io.FileOutputStream(out);
            try {
                StringBuilder sb = new StringBuilder();
                for (String l : LogStore.all()) sb.append(l).append('\n');
                fo.write(sb.toString().getBytes("UTF-8"));
            } finally {
                fo.close();
            }
            toast("已保存到 Download/DSH-Go/" + name);
        } catch (Throwable e) {
            toast("保存失败：" + e);
        }
    }

    private void copy(String text, String tip) {
        try {
            ClipboardManager cm = (ClipboardManager) host.getSystemService(Context.CLIPBOARD_SERVICE);
            cm.setPrimaryClip(ClipData.newPlainText("douim-log", text));
            toast(tip);
        } catch (Throwable e) {
            toast("复制失败：" + e);
        }
    }

    private void toast(String s) {
        Toast.makeText(host, s, Toast.LENGTH_SHORT).show();
    }
}
