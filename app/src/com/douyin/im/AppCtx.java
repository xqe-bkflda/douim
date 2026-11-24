package com.douyin.im;

import android.content.Context;

/** 全局 Application Context 持有者，给没有 Context 的类（AutoReply 等）取系统服务用 */
public final class AppCtx {

    private static Context app;

    private AppCtx() {
    }

    public static void init(Context c) {
        if (c == null) return;
        app = c.getApplicationContext();
    }

    public static Context get() {
        return app;
    }
}
