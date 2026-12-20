package com.addispatcher.tv.core;

/**
 * 跨组件重载信号：设置页保存地址后，通知主界面重新 bootstrap。
 */
public final class ReloadSignal {
    private ReloadSignal() {}

    private static volatile boolean bootstrapRequested = false;

    public static void requestBootstrap() {
        bootstrapRequested = true;
    }

    public static boolean consumeBootstrap() {
        boolean v = bootstrapRequested;
        bootstrapRequested = false;
        return v;
    }
}
