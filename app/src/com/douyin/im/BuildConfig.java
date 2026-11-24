package com.douyin.im;

/**
 * 版本信息唯一来源。
 * 每次改动都要改这里的 VERSION / CODE，以及 AndroidManifest.xml 的 versionName / versionCode。
 */
public final class BuildConfig {

    /** 显示用的版本号 */
    public static final String VERSION = "douim-v2.0.0";

    /** 内部递增版本号（每次发版 +1） */
    public static final int CODE = 350;

    /** 作者 */
    public static final String AUTHOR = "github.com/xqe_bkflda";

    private BuildConfig() { }
}
