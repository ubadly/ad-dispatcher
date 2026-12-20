package com.addispatcher.tv.core;

/** 跨组件信号：后台推送新策略时，让设置页返回播放页。 */
public final class ReturnToPlayerSignal {
    private ReturnToPlayerSignal() {}

    private static volatile boolean requested = false;

    public static void request() {
        requested = true;
    }

    public static boolean consume() {
        boolean v = requested;
        requested = false;
        return v;
    }
}
