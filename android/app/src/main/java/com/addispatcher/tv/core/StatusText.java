package com.addispatcher.tv.core;

/** 播放页右上角两行状态文案。label 常规色，状态值由 UI 单独着色。 */
public final class StatusText {
    private StatusText() {}

    public static String apiLine(boolean online) {
        return "API: " + (online ? "在线" : "离线");
    }

    public static String mqttLine(boolean online) {
        return "MQTT: " + (online ? "在线" : "离线");
    }

    public static String mqttUnconfigured() {
        return "MQTT: 未配置";
    }
}
