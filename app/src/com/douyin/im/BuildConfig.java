package com.douyin.im;

/**
 * 版本信息唯一来源。
 * 每次改动都要改这里的 VERSION / CODE，以及 AndroidManifest.xml 的 versionName / versionCode。
 */
public final class BuildConfig {

    /** 显示用的版本号 */
    public static final String VERSION = "douim-v3.5.25";

    /** 内部递增版本号（每次发版 +1） */
    public static final int CODE = 438;

    /** 作者 */
    public static final String AUTHOR = "github.com/xqe_bkflda";

    /**
     * 调试构建开关。
     *
     * ⚠️ 发版前必须是 false，否则下面这些「方便开发」的行为会一起带出去：
     *   · 登录页把本地保存的 cookie 自动填到输入框（DEBUG_AUTOFILL_COOKIE）
     *
     * 打调试包时用：{@code ./andtool/build.sh douyin-im-app --debug}
     */
    public static final boolean DEBUG = false;

    /**
     * 登录页自动把本地 cookie 填进输入框。
     *
     * 只有测试时才该开：它会把一整套登录凭据明文铺在一个可编辑的输入框里，
     * 截图、录屏、给人看一眼都会漏。正式包里关掉，用户要重新注入就自己粘贴。
     */
    public static final boolean DEBUG_AUTOFILL_COOKIE = DEBUG;

    private BuildConfig() { }
}
