package com.addispatcher.tv.core;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * 后端 API 封装 + bootstrap 结果模型。
 */
public final class Api {
    private Api() {}

    /** 配置更新回调（由 MainActivity 注入，用于立即重排心跳定时器）。 */
    public interface ConfigListener {
        void onHeartbeatIntervalChanged(long intervalMs);
    }
    private static volatile ConfigListener configListener;
    public static void setConfigListener(ConfigListener l) { configListener = l; }

    /** bootstrap 返回结果。 */
    public static class BootstrapResult {
        public String planStatus = "new";   // unchanged | changed | new
        public JsonObject plan;             // 策略（changed/new 时）
        // -1 表示旧后端未下发状态；不能把缺失的授权信息当成未授权。
        public int deviceStatus = -1;
        public JsonObject mqtt;
        public JsonObject cache = new JsonObject();
        public long heartbeatInterval = 10;
        public long settingsIdleReturnSeconds = SettingsIdlePolicy.DEFAULT_TIMEOUT_MS / 1000L;
        public String deviceName = "";             // 云端设备名称（后台改名权威）
        public String versionUrl = "";
        public JsonObject defaultScaleMode = new JsonObject();
        public int defaultRotation = 0;
        /** 全局默认过渡动画（bootstrap/config 下发，仅兜底）。 */
        public String defaultTransition = "";
        /** 全局默认过渡时长（毫秒，0 = 不下发）。 */
        public int defaultTransitionDuration = 0;
    }

    public static BootstrapResult bootstrap(android.content.Context ctx, String sn, String localPlanHash) {
        BootstrapResult r = new BootstrapResult();
        JsonObject body = new JsonObject();
        body.addProperty("sn", sn);
        body.addProperty("plan_hash", localPlanHash == null ? "" : localPlanHash);
        // bootstrap 本身在后台线程调用，marketName 可能执行 shell getprop，不阻塞主线程。
        String localName = Config.cloudDeviceName.isEmpty() ? DeviceInfo.fullDeviceName(ctx) : Config.cloudDeviceName;
        body.addProperty("name", localName);
        body.addProperty("model", DeviceInfo.model());
        body.addProperty("manufacturer", DeviceInfo.manufacturer());
        body.addProperty("brand", DeviceInfo.brand());
        body.addProperty("android_version", android.os.Build.VERSION.RELEASE);
        body.addProperty("app_version", com.addispatcher.tv.BuildConfig.VERSION_NAME);
        body.addProperty("app_version_code", com.addispatcher.tv.BuildConfig.VERSION_CODE);
        body.addProperty("total_storage", DeviceInfo.totalStorage());
        body.addProperty("available_storage", DeviceInfo.availableStorage());
        body.addProperty("wifi_info", DeviceInfo.wifiInfo(ctx));
        body.addProperty("ip", DeviceInfo.localIp(ctx));
        body.addProperty("network_type", DeviceInfo.networkType(ctx));
        body.addProperty("cpu_model", DeviceInfo.cpuModel());
        body.addProperty("cpu_cores", DeviceInfo.cpuCores());
        body.addProperty("total_ram", DeviceInfo.totalRAM());
        DeviceInfo.addScreenInfo(body, ctx);

        try {
            String resp = HttpClient.post(Config.baseUrl + "/api/device/bootstrap", sn, body.toString());
            JsonObject data = successfulData(resp);
            if (!data.has("plan_status") || !data.get("plan_status").isJsonPrimitive()
                    || !data.getAsJsonPrimitive("plan_status").isString()) return null;
            r.planStatus = data.get("plan_status").getAsString();
            r.plan = data.has("plan") && !data.get("plan").isJsonNull() ? data.getAsJsonObject("plan") : null;
            switch (r.planStatus) {
                case "disabled":
                case "pending":
                case "no_plan":
                case "unchanged":
                    break;
                case "changed":
                case "new":
                    if (r.plan == null) return null;
                    break;
                default:
                    return null;
            }
            int expectedStatus = "pending".equals(r.planStatus) ? 0 : "disabled".equals(r.planStatus) ? 2 : 1;
            int status = readDeviceStatus(data);
            if (status >= 0 && (status == 3 ? 2 : status) != expectedStatus) return null;
            r.deviceStatus = status >= 0 ? status : expectedStatus;
            if (data.has("mqtt")) r.mqtt = data.getAsJsonObject("mqtt");
            if (data.has("cache")) r.cache = data.getAsJsonObject("cache");
            if (data.has("heartbeat_interval") && !data.get("heartbeat_interval").isJsonNull())
                r.heartbeatInterval = data.get("heartbeat_interval").getAsLong();
            if (data.has("settings_idle_return_seconds") && !data.get("settings_idle_return_seconds").isJsonNull())
                r.settingsIdleReturnSeconds = data.get("settings_idle_return_seconds").getAsLong();
            if (data.has("device_name") && !data.get("device_name").isJsonNull())
                r.deviceName = data.get("device_name").getAsString();
            if (data.has("version_url") && !data.get("version_url").isJsonNull())
                r.versionUrl = data.get("version_url").getAsString();
            if (data.has("default_scale_mode") && data.get("default_scale_mode").isJsonObject())
                r.defaultScaleMode = data.getAsJsonObject("default_scale_mode");
                if (data.has("default_rotation") && !data.get("default_rotation").isJsonNull()) {
                    r.defaultRotation = Config.normalizeRotation(data.get("default_rotation").getAsInt(), 0);
                }
            parseTransition(data, r);
            if (data.has("device_secret") && !data.get("device_secret").isJsonNull()) {
                String secret = data.get("device_secret").getAsString();
                Config.deviceSecret = secret;
                // 持久化：重启 App 后不再依赖 bootstrap 成功就能继续签名调用接口。
                Config.saveDeviceSecret(ctx, secret);
            }
            applyConfig(r);
        } catch (Exception e) {
            Logs.e("bootstrap failed", e);
            // 网络抖动、5xx、超时等都不是「禁用/无策略」的权威状态。
            return null;
        }
        return r;
    }

    static JsonObject successfulData(String response) {
        JsonObject envelope = JsonParser.parseString(response).getAsJsonObject();
        JsonElement code = envelope.get("code");
        JsonElement data = envelope.get("data");
        if (code == null || !code.isJsonPrimitive() || !code.getAsJsonPrimitive().isNumber()
                || code.getAsDouble() != 200 || data == null || !data.isJsonObject()) {
            throw new IllegalArgumentException("invalid device API response");
        }
        return data.getAsJsonObject();
    }

    /** 只采信明确、合法的设备状态；旧版回包缺字段时返回未知状态。 */
    static int readDeviceStatus(JsonObject data) {
        JsonElement value = data.get("device_status");
        JsonElement authorized = data.get("device_authorized");
        int status = -1;
        if (value != null && !value.isJsonNull()) {
            if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) {
                throw new IllegalArgumentException("invalid device_status");
            }
            status = value.getAsInt();
            if (status < 0 || status > 3 || value.getAsDouble() != status) {
                throw new IllegalArgumentException("invalid device_status");
            }
        }
        if (authorized != null && !authorized.isJsonNull()) {
            if (!authorized.isJsonPrimitive() || !authorized.getAsJsonPrimitive().isBoolean()) {
                throw new IllegalArgumentException("invalid device_authorized");
            }
            boolean allowed = authorized.getAsBoolean();
            if (status >= 0 && allowed != (status == 1)) {
                throw new IllegalArgumentException("conflicting device authorization");
            }
            if (status < 0) status = allowed ? 1 : 2;
        }
        return status;
    }

    /** 只有明确的 plan:null 表示无策略；坏回包/错误状态必须保留正在播放的内容。 */
    public static JsonObject readPlanResponse(String response) {
        JsonElement plan = successfulData(response).get("plan");
        if (plan == null) throw new IllegalArgumentException("missing plan in device API response");
        return plan.isJsonNull() ? null : plan.getAsJsonObject();
    }

    /**
     * 解析全局默认过渡动画。后端下发 JSON 对象 {"mode":"fade","duration":350}
     * （与 scale_config 同构），终端按对象读取；兼容旧字符串形式。
     */
    private static void parseTransition(JsonObject data, BootstrapResult r) {
        if (!data.has("default_transition") || data.get("default_transition").isJsonNull()) return;
        if (data.get("default_transition").isJsonObject()) {
            JsonObject o = data.getAsJsonObject("default_transition");
            if (o.has("mode") && !o.get("mode").isJsonNull()) {
                r.defaultTransition = o.get("mode").getAsString();
            }
            if (o.has("duration") && !o.get("duration").isJsonNull()) {
                r.defaultTransitionDuration = o.get("duration").getAsInt();
            }
        } else if (data.get("default_transition").isJsonPrimitive()) {
            r.defaultTransition = data.get("default_transition").getAsString();
        }
    }

    /**
     * 仅拉取配置（不含策略），用于周期轮询。
     * 返回 null 表示请求失败；成功时会把配置写入 Config。
     *
     * @return 本次拉到的 MQTT 配置，供调用方判断是否需要重连
     */
    public static BootstrapResult pullConfig(String sn) {
        BootstrapResult r = new BootstrapResult();
        try {
            String resp = HttpClient.get(Config.baseUrl + "/api/device/config", sn);
            JsonObject data = successfulData(resp);
            r.deviceStatus = readDeviceStatus(data);
            if (data.has("mqtt")) r.mqtt = data.getAsJsonObject("mqtt");
            if (data.has("cache")) r.cache = data.getAsJsonObject("cache");
            if (data.has("heartbeat_interval") && !data.get("heartbeat_interval").isJsonNull())
                r.heartbeatInterval = data.get("heartbeat_interval").getAsLong();
            if (data.has("settings_idle_return_seconds") && !data.get("settings_idle_return_seconds").isJsonNull())
                r.settingsIdleReturnSeconds = data.get("settings_idle_return_seconds").getAsLong();
            if (data.has("device_name") && !data.get("device_name").isJsonNull())
                r.deviceName = data.get("device_name").getAsString();
            if (data.has("version_url") && !data.get("version_url").isJsonNull())
                r.versionUrl = data.get("version_url").getAsString();
            if (data.has("default_scale_mode") && data.get("default_scale_mode").isJsonObject())
                r.defaultScaleMode = data.getAsJsonObject("default_scale_mode");
                if (data.has("default_rotation") && !data.get("default_rotation").isJsonNull()) {
                    r.defaultRotation = Config.normalizeRotation(data.get("default_rotation").getAsInt(), 0);
                }
            parseTransition(data, r);
            applyConfig(r);
            return r;
        } catch (Exception e) {
            Logs.e("pull config failed", e);
            return null;
        }
    }

    private static void applyConfig(BootstrapResult r) {
        if (r.deviceName != null && !r.deviceName.isEmpty()) {
            Config.saveCloudDeviceName(null, r.deviceName);
        }
        if (r.deviceStatus == 0 || r.deviceStatus == 2 || r.deviceStatus == 3) {
            // 明确取消授权时停止接收旧 MQTT 指令；缺字段或请求错误不改变连接。
            Config.clearMqtt();
        } else if (r.mqtt != null && !r.mqtt.entrySet().isEmpty()) {
            // broker 为空时保留原值，避免一次异常响应把可用配置清空。
            String broker = str(r.mqtt, "broker", "");
            if (!broker.isEmpty()) Config.mqttBroker = broker;
            int port = intv(r.mqtt, "port", 0);
            if (port > 0) Config.mqttPort = port;
            Config.mqttUsername = str(r.mqtt, "username", "");
            Config.mqttPassword = str(r.mqtt, "password", "");
            Config.mqttClientPrefix = str(r.mqtt, "client_prefix", "ad-");
            Config.mqttUseTLS = boolv(r.mqtt, "use_tls", false);
        }
        if (r.cache != null) {
            Config.maxCacheSize = longv(r.cache, "max_cache_size", Config.maxCacheSize);
            Config.assetExpireDays = intv(r.cache, "asset_expire_days", Config.assetExpireDays);
            // 后台配置项单位是「小时」（页面标注：扫描周期(小时)），终端需要换算成毫秒。
            long intervalHours = longv(r.cache, "clean_check_interval", Config.cleanCheckIntervalMs / 3600000L);
            if (intervalHours > 0) {
                Config.cleanCheckIntervalMs = intervalHours * 3600000L;
            }
        }
        Config.defaultScaleConfig = ScaleConfig.from(r.defaultScaleMode);
        Config.saveDefaultRotation(null, r.defaultRotation);
        // 全局默认过渡动画：仅在设备级未单独下发（transitionMode 仍为 none 且未持久化）时兜底。
        if (r.defaultTransition != null && Transition.isValid(r.defaultTransition)
                && !Config.transitionPersisted) {
            Config.defaultTransitionMode = r.defaultTransition;
        }
        if (r.defaultTransitionDuration > 0 && !Config.transitionPersisted) {
            Config.defaultTransitionDurationMs = Transition.normalizeDuration(r.defaultTransitionDuration);
        }
        // 设置页空闲自动返回：由后台下发， polls 立即生效（设置页的定时器每次 tick 读取最新值）。
        Config.settingsIdleReturnMs = SettingsIdlePolicy.timeoutMs(r.settingsIdleReturnSeconds);
        if (r.heartbeatInterval > 0) {
            long next = com.addispatcher.tv.core.HeartbeatPolicy.normalizeMs(r.heartbeatInterval * 1000L);
            boolean changed = next != Config.heartbeatIntervalMs;
            Config.heartbeatIntervalMs = next;
            if (changed && configListener != null) configListener.onHeartbeatIntervalChanged(next);
        }
    }

    /** 下载名额申请结果。 */
    public static class SlotResult {
        public boolean allowed;
        public int position;
        public int waitSeconds;
        public String error = "";
        /** 设备被禁用/未审核（403）：不应继续重试。 */
        public boolean forbidden;
    }

    /**
     * 申请下载名额：同一时刻只有 N 台设备下载（全局队列，后台可配，默认 1 = 严格串行）。
     * 未获准时按 waitSeconds 退避后重试，直到拿到名额为止。
     */
    public static SlotResult acquireDownloadSlot(String sn) {
        SlotResult r = new SlotResult();
        // 队列已改为全局，plan_hash 字段仅为兼容旧后端保留。
        JsonObject body = new JsonObject();
        body.addProperty("plan_hash", "");
        try {
            String resp = HttpClient.post(Config.baseUrl + "/api/device/download/acquire", sn, body.toString());
            JsonObject obj = JsonParser.parseString(resp).getAsJsonObject();
            if (obj.get("code").getAsInt() != 200) {
                r.error = obj.has("msg") ? obj.get("msg").getAsString() : "acquire failed";
                return r;
            }
            JsonObject data = obj.getAsJsonObject("data");
            r.allowed = data.has("allowed") && data.get("allowed").getAsBoolean();
            r.position = data.has("position") ? data.get("position").getAsInt() : 0;
            r.waitSeconds = data.has("wait_seconds") ? data.get("wait_seconds").getAsInt() : 10;
        } catch (Exception e) {
            r.error = e.getMessage();
            // 403：设备被禁用/未审核，继续重试没有意义。
            r.forbidden = e.getMessage() != null && e.getMessage().contains("403");
        }
        return r;
    }

    /** 释放下载名额（下载完成或失败后必须调用，否则队列会卡住下一台设备）。 */
    public static void releaseDownloadSlot(String sn) {
        JsonObject body = new JsonObject();
        body.addProperty("plan_hash", "");
        try {
            HttpClient.post(Config.baseUrl + "/api/device/download/release", sn, body.toString());
        } catch (Exception e) {
            Logs.w("release download slot failed: " + e.getMessage());
        }
    }

    public static String str(JsonObject o, String k, String def) {
        if (o == null || !o.has(k) || o.get(k).isJsonNull()) return def;
        return o.get(k).getAsString();
    }
    public static boolean boolv(JsonObject o, String k, boolean def) {
        if (o == null || !o.has(k) || o.get(k).isJsonNull()) return def;
        return o.get(k).getAsBoolean();
    }
    public static int intv(JsonObject o, String k, int def) {
        if (o == null || !o.has(k) || o.get(k).isJsonNull()) return def;
        return o.get(k).getAsInt();
    }
    public static long longv(JsonObject o, String k, long def) {
        if (o == null || !o.has(k) || o.get(k).isJsonNull()) return def;
        return o.get(k).getAsLong();
    }
}
