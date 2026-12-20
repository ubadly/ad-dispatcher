package com.addispatcher.tv.core;

/**
 * 设置页「无操作自动返回播放页」超时策略。
 *
 * 后端下发的秒数：>0 使用配置值；缺失/非法/0 时不自动返回；
 * 最大值限制为 24 小时，避免误配导致定时器溢出的长时间等待。
 */
public final class SettingsIdlePolicy {
    private SettingsIdlePolicy() {}

    public static final long DEFAULT_TIMEOUT_MS = 180 * 1000L;
    private static final long MAX_TIMEOUT_MS = 24 * 60 * 60 * 1000L;

    /** 把后端下发的秒数转换成毫秒；返回 0 表示禁用自动返回。 */
    public static long timeoutMs(Object seconds) {
        if (seconds == null) return DEFAULT_TIMEOUT_MS;
        long value;
        try {
            if (seconds instanceof Number) value = ((Number) seconds).longValue();
            else value = Long.parseLong(String.valueOf(seconds).trim());
        } catch (Exception e) {
            return DEFAULT_TIMEOUT_MS;
        }
        if (value <= 0) return 0L;
        if (value > MAX_TIMEOUT_MS / 1000L) return MAX_TIMEOUT_MS;
        return value * 1000L;
    }
}
