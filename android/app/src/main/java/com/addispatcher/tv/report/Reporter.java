package com.addispatcher.tv.report;

import com.addispatcher.tv.core.Config;
import com.addispatcher.tv.core.HttpClient;
import com.addispatcher.tv.core.Logs;
import com.google.gson.JsonObject;

/**
 * 状态与事件上报。
 */
public final class Reporter {
    private Reporter() {}

    /** 设备状态回调：心跳回包中若发现设备已被禁用/移出，通知主界面立即停止播放。 */
    public interface StatusListener {
        void onDisabled();
    }
    private static volatile StatusListener statusListener;

    public static void setStatusListener(StatusListener l) {
        statusListener = l;
    }

    public static void heartbeat(String sn, boolean online, String planHash, String assetHash,
                                 int progress, long cacheSize, long available, String appVersion) {
        heartbeat(sn, online, planHash, assetHash, progress, cacheSize, available, appVersion, "", "", 0);
    }

    public static void heartbeat(String sn, boolean online, String planHash, String assetHash,
                                 int progress, long cacheSize, long available, String appVersion,
                                 String androidVersion, String ip, long totalStorage) {
        heartbeat(sn, online, planHash, assetHash, progress, cacheSize, available, appVersion,
                androidVersion, ip, totalStorage, 0, 0, 0f);
    }

    public static void heartbeat(String sn, boolean online, String planHash, String assetHash,
                                 int progress, long cacheSize, long available, String appVersion,
                                 String androidVersion, String ip, long totalStorage,
                                 int screenWidth, int screenHeight, float screenDensity) {
        JsonObject body = new JsonObject();
        body.addProperty("online", online);
        // MQTT 在线必须来自实际 MQTT 连接状态；API 在线只代表 HTTP 可达，不能代表设备可下发命令。
        body.addProperty("mqtt_online", "已连接".equals(com.addispatcher.tv.core.DebugStatus.mqttStatus));
        body.addProperty("current_plan_hash", planHash == null ? "" : planHash);
        body.addProperty("current_asset_hash", assetHash == null ? "" : assetHash);
        body.addProperty("progress", progress);
        body.addProperty("position_ms", com.addispatcher.tv.core.DebugStatus.progress);
        body.addProperty("cache_size", cacheSize);
        body.addProperty("available_storage", available);
        body.addProperty("network", com.addispatcher.tv.core.DebugStatus.networkType == null
                ? "unknown" : com.addispatcher.tv.core.DebugStatus.networkType);
        body.addProperty("app_version", appVersion);
        body.addProperty("app_version_code", com.addispatcher.tv.BuildConfig.VERSION_CODE);
        body.addProperty("android_version", androidVersion == null ? "" : androidVersion);
        body.addProperty("ip", ip == null ? "" : ip);
        body.addProperty("total_storage", totalStorage);
        if (screenWidth > 0) body.addProperty("screen_width", screenWidth);
        if (screenHeight > 0) body.addProperty("screen_height", screenHeight);
        if (screenDensity > 0) body.addProperty("screen_density", screenDensity);
        // 当前生效显示配置（含设备级覆盖标记）。
        String scaleJson = Config.scaleConfigSet ? Config.scaleConfig.toJson() : Config.defaultScaleConfig.toJson();
        body.add("scale_config", com.google.gson.JsonParser.parseString(scaleJson));
        body.addProperty("scale_config_device_override", Config.scaleConfigSet);
        // 设备能力（编解码器/图片格式）。
        String cap = com.addispatcher.tv.core.DebugStatus.capabilityJson;
        if (cap != null && !cap.isEmpty()) {
            try {
                body.add("capability", com.google.gson.JsonParser.parseString(cap));
            } catch (Exception ignored) {}
        }
        body.addProperty("play_progress", com.addispatcher.tv.core.DebugStatus.playProgress);
        body.addProperty("play_progress_total", com.addispatcher.tv.core.DebugStatus.playProgressTotal);
        body.addProperty("error", com.addispatcher.tv.core.DebugStatus.lastError == null
                ? "" : com.addispatcher.tv.core.DebugStatus.lastError);
        try {
            String resp = HttpClient.post(Config.baseUrl + "/api/device/heartbeat", sn, body.toString());
            // 兜底：MQTT 通知丢失时，通过心跳回包发现设备已被禁用/移出。
            StatusListener l = statusListener;
            if (l != null && resp != null && !resp.isEmpty()) {
                try {
                    JsonObject obj = com.google.gson.JsonParser.parseString(resp).getAsJsonObject();
                    if (obj.has("code") && obj.get("code").getAsInt() == 200 && obj.has("data")) {
                        JsonObject data = obj.getAsJsonObject("data");
                        int st = data.has("status") ? data.get("status").getAsInt() : 1;
                        if (st == 2 || st == 3) l.onDisabled();
                    }
                } catch (Exception ignored) {}
            }
        } catch (Exception e) {
            Logs.e("heartbeat failed", e);
        }
    }

    /** 完整状态上报：MQTT report_now 指令触发，成功/失败由调用方回 ack。 */
    public static boolean reportFullStatus(String sn, String msgID) {
        JsonObject body = new JsonObject();
        body.addProperty("msg_id", msgID == null ? "" : msgID);
        body.addProperty("mqtt_online", "已连接".equals(com.addispatcher.tv.core.DebugStatus.mqttStatus));
        body.addProperty("online", true);
        body.addProperty("cache_size", com.addispatcher.tv.core.DebugStatus.cacheSize);
        body.addProperty("current_plan_hash", com.addispatcher.tv.core.DebugStatus.planHash == null ? "" : com.addispatcher.tv.core.DebugStatus.planHash);
        body.addProperty("current_asset_hash", com.addispatcher.tv.core.DebugStatus.currentAssetHash == null ? "" : com.addispatcher.tv.core.DebugStatus.currentAssetHash);
        body.addProperty("play_progress", com.addispatcher.tv.core.DebugStatus.playProgress);
        body.addProperty("play_progress_total", com.addispatcher.tv.core.DebugStatus.playProgressTotal);
        body.addProperty("progress", com.addispatcher.tv.core.DebugStatus.progressPercent);
        body.addProperty("app_version", com.addispatcher.tv.BuildConfig.VERSION_NAME);
        body.addProperty("app_version_code", com.addispatcher.tv.BuildConfig.VERSION_CODE);
        body.addProperty("android_version", android.os.Build.VERSION.RELEASE);
        body.addProperty("ip", com.addispatcher.tv.core.DebugStatus.ip == null ? "" : com.addispatcher.tv.core.DebugStatus.ip);
        body.addProperty("available_storage", com.addispatcher.tv.core.DebugStatus.availableStorage);
        body.addProperty("total_storage", com.addispatcher.tv.core.DebugStatus.totalStorage);
        body.addProperty("network", com.addispatcher.tv.core.DebugStatus.networkType == null
                ? "unknown" : com.addispatcher.tv.core.DebugStatus.networkType);
        body.addProperty("error", com.addispatcher.tv.core.DebugStatus.lastError == null
                ? "" : com.addispatcher.tv.core.DebugStatus.lastError);
        String scaleJson = Config.scaleConfigSet ? Config.scaleConfig.toJson() : Config.defaultScaleConfig.toJson();
        body.add("scale_config", com.google.gson.JsonParser.parseString(scaleJson));
        body.addProperty("scale_config_device_override", Config.scaleConfigSet);
        JsonObject storage = new JsonObject();
        storage.addProperty("available", com.addispatcher.tv.core.DebugStatus.availableStorage);
        body.add("storage", storage);
        if (com.addispatcher.tv.core.DebugStatus.screenWidth > 0) {
            body.addProperty("screen_width", com.addispatcher.tv.core.DebugStatus.screenWidth);
            body.addProperty("screen_height", com.addispatcher.tv.core.DebugStatus.screenHeight);
            body.addProperty("screen_density", com.addispatcher.tv.core.DebugStatus.screenDensity);
        }
        String cap = com.addispatcher.tv.core.DebugStatus.capabilityJson;
        if (cap != null && !cap.isEmpty()) {
            try {
                body.add("capability", com.google.gson.JsonParser.parseString(cap));
            } catch (Exception ignored) {}
        }
        try {
            String resp = HttpClient.post(Config.baseUrl + "/api/device/report/status", sn, body.toString());
            if (resp == null || resp.isEmpty()) return false;
            com.google.gson.JsonObject obj = com.google.gson.JsonParser.parseString(resp).getAsJsonObject();
            return obj.has("code") && obj.get("code").getAsInt() == 200;
        } catch (Exception e) {
            Logs.e("report full status failed", e);
            return false;
        }
    }

    public static void event(String sn, String eventType, String content, boolean success, JsonObject extra) {
        JsonObject body = new JsonObject();
        body.addProperty("event_type", eventType);
        body.addProperty("content", content);
        body.addProperty("success", success);
        if (extra != null) body.add("extra", extra);
        // event 可能从主线程调用（时段激活、播放异常等）：HTTP 必须异步，
        // 否则 Android 11+ 直接抛 NetworkOnMainThreadException，事件上报全部丢失。
        EVENT_EXECUTOR.execute(() -> {
            try {
                HttpClient.post(Config.baseUrl + "/api/device/report/event", sn, body.toString());
            } catch (Exception e) {
                Logs.e("report event failed", e);
            }
        });
    }

    /** 事件上报专用单线程：串行发送，避免突发事件并发抢带宽；进程生命周期与 App 一致。 */
    private static final java.util.concurrent.ExecutorService EVENT_EXECUTOR =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "reporter-event");
                t.setDaemon(true);
                return t;
            });

    public static void cacheCleanEvent(String sn, int count, long freed, String failed) {
        JsonObject extra = new JsonObject();
        extra.addProperty("count", count);
        extra.addProperty("freed", freed);
        extra.addProperty("failed", failed);
        event(sn, "cache_clean", "缓存清理: " + count + " 个文件, 释放 " + freed + " 字节", true, extra);
    }

    public static void playErrorEvent(String sn, String assetHash, String error) {
        JsonObject extra = new JsonObject();
        extra.addProperty("asset_hash", assetHash);
        extra.addProperty("error", error);
        event(sn, "play_error", "播放异常: " + error, false, extra);
    }

    public static void assetDownload(String sn, String assetHash, boolean ok, String slotDesc, String error) {
        JsonObject extra = new JsonObject();
        extra.addProperty("asset_hash", assetHash);
        extra.addProperty("slot", slotDesc == null ? "" : slotDesc);
        if (error != null) extra.addProperty("error", error);
        event(sn, "asset_download", ok ? "资源下载成功: " + assetHash : "资源下载失败: " + assetHash, ok, extra);
    }

    public static void slotActivate(String sn, String slotDesc, String startTime, String endTime) {
        JsonObject extra = new JsonObject();
        extra.addProperty("slot", slotDesc == null ? "" : slotDesc);
        extra.addProperty("start_time", startTime);
        extra.addProperty("end_time", endTime);
        event(sn, "slot_activate", "广告时段生效: " + slotDesc, true, extra);
    }

    /**
     * 上报本地缓存清单：已缓存素材 + 本次清理的素材 + 正在下载的进度。
     * 后台「策略详情」据此展示每台设备的素材缓存情况。
     */
    public static void reportCache(String sn, java.util.List<String> cached,
                                   java.util.List<String> cleared, java.util.Map<String, Integer> downloading) {
        reportCache(sn, cached, cleared, downloading, null);
    }

    /**
     * 上报本地缓存清单（带文件大小）。
     * sizes: asset_hash -> 文件字节数，后端直接入库，无需反查。
     */
    public static void reportCache(String sn, java.util.List<String> cached,
                                   java.util.List<String> cleared, java.util.Map<String, Integer> downloading,
                                   java.util.Map<String, Long> sizes) {
        JsonObject body = new JsonObject();
        if (cached != null) {
            com.google.gson.JsonArray arr = new com.google.gson.JsonArray();
            for (String h : cached) arr.add(h);
            body.add("cached", arr);
        }
        if (cleared != null && !cleared.isEmpty()) {
            com.google.gson.JsonArray arr = new com.google.gson.JsonArray();
            for (String h : cleared) arr.add(h);
            body.add("cleared", arr);
        }
        if (downloading != null && !downloading.isEmpty()) {
            JsonObject m = new JsonObject();
            for (java.util.Map.Entry<String, Integer> e : downloading.entrySet()) {
                m.addProperty(e.getKey(), e.getValue());
            }
            body.add("downloading", m);
        }
        if (sizes != null && !sizes.isEmpty()) {
            JsonObject m = new JsonObject();
            for (java.util.Map.Entry<String, Long> e : sizes.entrySet()) {
                m.addProperty(e.getKey(), e.getValue());
            }
            body.add("sizes", m);
        }
        try {
            HttpClient.post(Config.baseUrl + "/api/device/report/cache", sn, body.toString());
        } catch (Exception e) {
            Logs.e("report cache failed", e);
        }
    }
}
