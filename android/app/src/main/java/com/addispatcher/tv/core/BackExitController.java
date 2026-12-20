package com.addispatcher.tv.core;

/**
 * 返回退出确认的纯逻辑状态：去抖、3 秒提示窗口、生命周期重置。
 * 用外部时钟而非 Android SystemClock，便于单元测试。
 */
public final class BackExitController {
    private static final long DEBOUNCE_MS = 250L;
    private static final long HINT_MS = 3000L;

    private boolean hasLastBack = false;
    private long lastBackEventMs = 0L;
    private boolean hintVisible = false;
    private long hintStartedMs = 0L;
    private boolean lastResultExit = false;

    /** 返回 true 表示本次按键被接受：首次显示提示，或提示窗口内再次返回退出。 */
    public synchronized boolean onBackPressed(long nowMs) {
        lastResultExit = false;
        if (hasLastBack && nowMs - lastBackEventMs < DEBOUNCE_MS) {
            return false;
        }
        hasLastBack = true;
        lastBackEventMs = nowMs;
        if (hintVisible && nowMs - hintStartedMs <= HINT_MS) {
            hintVisible = false;
            lastResultExit = true;
            return true;
        }
        hintVisible = true;
        hintStartedMs = nowMs;
        return true;
    }

    /** 本次被接受的返回是否应当退出。只在 onBackPressed 返回 true 后有意义。 */
    public synchronized boolean consumeExit() {
        return consumeExit(true);
    }

    /**
     * 本次被接受的返回是否应当退出。allowExit=false 用于 MQTT 遥控返回：
     * 仍消费本次退出意图，但不真正退出页面。
     */
    public synchronized boolean consumeExit(boolean allowExit) {
        boolean exit = lastResultExit && allowExit;
        lastResultExit = false;
        return exit;
    }

    /** 3 秒提示到期。 */
    public synchronized void expireHint() {
        hintVisible = false;
    }

    /** Activity 重新回到前台时清空确认状态，避免切后台回来后一次返回直接退出。 */
    public synchronized void onResume() {
        hasLastBack = false;
        hintVisible = false;
        lastResultExit = false;
    }
}
