package com.addispatcher.tv.core;

/** 心跳间隔与命令回执关联工具。 */
public final class HeartbeatPolicy {
    public static final long MIN_INTERVAL_MS = 10 * 1000L;

    private HeartbeatPolicy() {}

    /** 后台下发过小的间隔时按最小 10 秒执行，避免老设备被高频请求拖垮。 */
    public static long normalizeMs(long intervalMs) {
        return intervalMs < MIN_INTERVAL_MS ? MIN_INTERVAL_MS : intervalMs;
    }

    /** 命令 msg_id 为空时不应回 ack，否则后台无法关联。 */
    public static boolean canAck(String msgID) {
        return msgID != null && !msgID.isEmpty();
    }
}
