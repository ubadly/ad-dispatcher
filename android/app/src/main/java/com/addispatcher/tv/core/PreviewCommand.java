package com.addispatcher.tv.core;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * 屏幕预览 MQTT 指令解析：preview_start / preview_stop / capture_now。
 * 与后端 preview 包保持一致：缺省字段用默认值，越界字段钳制到合法区间。
 */
public final class PreviewCommand {
    private PreviewCommand() {}

    public static final String TYPE_START = "preview_start";
    public static final String TYPE_STOP = "preview_stop";
    public static final String TYPE_NOW = "capture_now";

    // 与后端 session.go 对齐的默认值与钳制区间。
    public static final int DEFAULT_INTERVAL_MS = 1000;
    public static final int DEFAULT_MAX_WIDTH = 480;
    public static final int DEFAULT_QUALITY = 45;
    public static final int MIN_INTERVAL_MS = 250;
    public static final int MAX_INTERVAL_MS = 5000;
    public static final int MIN_WIDTH = 160;
    public static final int MAX_WIDTH = 1280;
    public static final int MIN_QUALITY = 20;
    public static final int MAX_QUALITY = 80;

    /** preview_start 参数。 */
    public static final class StartOptions {
        public String sessionId = "";
        public int intervalMs = DEFAULT_INTERVAL_MS;
        public int maxWidth = DEFAULT_MAX_WIDTH;
        public int quality = DEFAULT_QUALITY;
    }

    public static StartOptions parseStart(String json) {
        StartOptions o = new StartOptions();
        JsonObject obj = parse(json);
        if (obj == null) return o;
        // session_id 为对象/数组等非字符串时返回默认空串，而不是让 getAsString 抛异常丢掉整条消息。
        o.sessionId = strOf(obj, "session_id");
        o.intervalMs = clampInt(intOf(obj, "interval_ms"), DEFAULT_INTERVAL_MS,
                MIN_INTERVAL_MS, MAX_INTERVAL_MS);
        o.maxWidth = clampInt(intOf(obj, "max_width"), DEFAULT_MAX_WIDTH,
                MIN_WIDTH, MAX_WIDTH);
        o.quality = clampInt(intOf(obj, "quality"), DEFAULT_QUALITY,
                MIN_QUALITY, MAX_QUALITY);
        return o;
    }

    public static String parseStop(String json) {
        JsonObject obj = parse(json);
        if (obj == null) return "";
        return strOf(obj, "session_id");
    }

    public static String parseNow(String json) {
        JsonObject obj = parse(json);
        if (obj == null) return "";
        return strOf(obj, "session_id");
    }

    /** 解析失败返回 null，调用方用默认值兜底。 */
    private static JsonObject parse(String json) {
        if (json == null || json.trim().isEmpty()) return null;
        try {
            return JsonParser.parseString(json).getAsJsonObject();
        } catch (Exception e) {
            return null;
        }
    }

    private static String strOf(JsonObject o, String key) {
        if (!o.has(key) || o.get(key).isJsonNull()) return "";
        JsonElement e = o.get(key);
        if (!e.isJsonPrimitive() || !e.getAsJsonPrimitive().isString()) return "";
        return e.getAsString();
    }

    private static int intOf(JsonObject o, String key) {
        if (!o.has(key) || o.get(key).isJsonNull()) return 0;
        try {
            return o.get(key).getAsInt();
        } catch (Exception e) {
            return 0;
        }
    }

    /** v 为 0 时用默认值，否则钳制到 [min, max]（与后端 clampInt 一致）。 */
    private static int clampInt(int v, int def, int min, int max) {
        if (v == 0) v = def;
        if (v < min) return min;
        if (v > max) return max;
        return v;
    }
}
