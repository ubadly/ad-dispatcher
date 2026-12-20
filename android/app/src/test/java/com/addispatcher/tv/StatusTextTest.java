package com.addispatcher.tv;

public final class StatusTextTest {
    public static void main(String[] args) {
        eq("API: 在线", com.addispatcher.tv.core.StatusText.apiLine(true));
        eq("API: 离线", com.addispatcher.tv.core.StatusText.apiLine(false));
        eq("MQTT: 在线", com.addispatcher.tv.core.StatusText.mqttLine(true));
        eq("MQTT: 离线", com.addispatcher.tv.core.StatusText.mqttLine(false));
        eq("MQTT: 未配置", com.addispatcher.tv.core.StatusText.mqttUnconfigured());
    }

    private static void eq(String want, String got) {
        if (!want.equals(got)) throw new AssertionError("want " + want + ", got " + got);
    }
}
