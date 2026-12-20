package com.addispatcher.tv.core;

import android.os.Handler;

/** 心跳定时器的排程与重排（避免配置更新后旧 Runnable 继续按旧间隔触发）。 */
public final class HeartbeatScheduler {
    private HeartbeatScheduler() {}

    public static void schedule(Handler handler, Runnable task, long intervalMs) {
        if (handler == null || task == null) return;
        handler.postDelayed(task, HeartbeatPolicy.normalizeMs(intervalMs));
    }

    public static void reschedule(Handler handler, Runnable task, long intervalMs) {
        if (handler == null || task == null) return;
        handler.removeCallbacks(task);
        schedule(handler, task, intervalMs);
    }
}
