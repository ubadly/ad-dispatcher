package com.addispatcher.tv.core;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * 全局常量与运行时配置。
 */
public final class Config {
    private Config() {}

    // 默认服务地址：构建时从环境变量 DEFAULT_BASE_URL 注入（BuildConfig），设置页可修改。
    public static volatile String baseUrl = com.addispatcher.tv.BuildConfig.DEFAULT_BASE_URL;
    public static volatile String deviceSecret = "";
    // 云端设备名称：后台修改后，App 重启/bootstrap 时同步；为空则使用本地系统生成名称。
    public static volatile String cloudDeviceName = "";

    // 缓存参数（bootstrap 下发）。
    public static volatile long maxCacheSize = 1024L * 1024 * 1024; // 1GB
    public static volatile int assetExpireDays = 30;
    public static volatile long cleanCheckIntervalMs = 6 * 3600 * 1000L; // 6 小时

    // 心跳间隔。
    public static volatile long heartbeatIntervalMs = 10 * 1000L;

    // 设置页无操作自动返回播放页（毫秒，0=不自动返回）。默认 180 秒，由 bootstrap/config 下发覆盖。
    public static volatile long settingsIdleReturnMs = SettingsIdlePolicy.DEFAULT_TIMEOUT_MS;

    // MQTT 配置。
    public static volatile String mqttBroker = "";
    public static volatile int mqttPort = 1883;
    public static volatile String mqttUsername = "";
    public static volatile String mqttPassword = "";
    public static volatile String mqttClientPrefix = "ad-";
    public static volatile boolean mqttUseTLS = false;

    public static synchronized void clearMqtt() {
        mqttBroker = "";
        mqttPort = 1883;
        mqttUsername = "";
        mqttPassword = "";
        mqttClientPrefix = "ad-";
        mqttUseTLS = false;
    }

    // 缓存目录。
    public static final String CACHE_DIR = "assets";
    public static final String SN_PREF = "agent_config";

    private static final String KEY_BASE_URL = "base_url";
    private static final String KEY_DEVICE_SECRET = "device_secret";
    private static final String KEY_CLOUD_DEVICE_NAME = "cloud_device_name";
    private static final String KEY_SCALE_MODE = "scale_mode";
    private static final String KEY_SCALE_MODE_SET = "scale_mode_set";
    private static final String KEY_DEVICE_VOLUME = "device_volume";
    private static final String KEY_DEVICE_MUTED = "device_muted";
    private static final String KEY_DEVICE_ROTATION = "device_rotation";
    private static final String KEY_DEFAULT_ROTATION = "default_rotation";
    private static final String KEY_TRANSITION_MODE = "transition_mode";
    private static final String KEY_TRANSITION_DURATION = "transition_duration";

    // 显示配置（设备级指令覆盖）：scaleConfigSet=true 表示后台单独下发过该设备。
    public static volatile ScaleConfig scaleConfig = ScaleConfig.fill();
    public static volatile boolean scaleConfigSet = false;
    // 全局默认显示配置（bootstrap/config 下发），只用于未配置项的兜底。
    public static volatile ScaleConfig defaultScaleConfig = ScaleConfig.fill();

    // 设备音量（设备级）：-1 表示从未下发，跟随素材自身音量。
    public static volatile int deviceVolume = -1;
    public static volatile boolean deviceMuted = false;
    // 素材切换过渡动画（设备级 MQTT transition 指令覆盖，持久化）。
    public static volatile String transitionMode = com.addispatcher.tv.core.Transition.NONE;
    // transitionPersisted=true 表示后台对该设备单独下发过过渡指令（clearTransition 后复位）。
    public static volatile boolean transitionPersisted = false;
    // 设备级过渡时长：-1 表示未下发，使用内置默认 350ms。
    public static volatile int transitionDuration = -1;
    // 全局默认过渡动画/时长（bootstrap default_transition 下发，仅兜底）。
    public static volatile String defaultTransitionMode = com.addispatcher.tv.core.Transition.NONE;
    public static volatile int defaultTransitionDurationMs = com.addispatcher.tv.core.Transition.DEFAULT_DURATION_MS;
    // 设备级旋转覆盖：-1 表示跟随素材；0/90/180/270 为后台远程指令。
    public static volatile int deviceRotation = -1;
    // 系统默认旋转：仅在没有设备级/素材级配置时使用。
    public static volatile int defaultRotation = 0;
    // 当前 UI 整体旋转角度：屏幕预览上报按此角度旋转，保证与真实画面一致。
    public static volatile int currentUIRotation = 0;

    /** 启动时从 SharedPreferences 加载本地配置。 */
    public static synchronized void load(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(SN_PREF, Context.MODE_PRIVATE);
        String saved = sp.getString(KEY_BASE_URL, "");
        if (saved != null && !saved.trim().isEmpty()) {
            baseUrl = saved.trim();
        }
        // 设备密钥必须持久化：否则 App 重启后若 bootstrap 失败，后续心跳/配置轮询/下载
        // 全部签名失败，只能重启或等网络恢复重新 bootstrap，违背「无人值守自愈」目标。
        String savedSecret = sp.getString(KEY_DEVICE_SECRET, "");
        if (savedSecret != null && !savedSecret.isEmpty()) {
            deviceSecret = savedSecret;
        }
        String savedDeviceName = sp.getString(KEY_CLOUD_DEVICE_NAME, "");
        if (savedDeviceName != null) cloudDeviceName = savedDeviceName;
        String savedScale = sp.getString(KEY_SCALE_MODE, "");
        if (!savedScale.isEmpty()) scaleConfig = ScaleConfig.fromJson(savedScale);
        scaleConfigSet = sp.getBoolean(KEY_SCALE_MODE_SET, false);
        deviceVolume = sp.getInt(KEY_DEVICE_VOLUME, -1);
        deviceMuted = sp.getBoolean(KEY_DEVICE_MUTED, false);
        deviceRotation = normalizeRotation(sp.getInt(KEY_DEVICE_ROTATION, -1), -1);
        defaultRotation = normalizeRotation(sp.getInt(KEY_DEFAULT_ROTATION, 0), 0);
        String savedTransition = sp.getString(KEY_TRANSITION_MODE, "");
        if (Transition.isValid(savedTransition)) {
            transitionMode = savedTransition;
            transitionPersisted = true;
        }
        transitionDuration = sp.getInt(KEY_TRANSITION_DURATION, -1);
    }

    /** 保存设备签名密钥（bootstrap 下发），持久化后重启 App 仍可签名。 */
    public static synchronized void saveDeviceSecret(Context ctx, String secret) {
        if (secret == null || secret.isEmpty()) return;
        deviceSecret = secret;
        if (ctx != null) {
            ctx.getSharedPreferences(SN_PREF, Context.MODE_PRIVATE)
                    .edit().putString(KEY_DEVICE_SECRET, secret).apply();
        }
    }

    /** 保存云端设备名称（MQTT 改名或 bootstrap 拉取后调用）。 */
    public static synchronized void saveCloudDeviceName(Context ctx, String name) {
        cloudDeviceName = name == null ? "" : name.trim();
        if (ctx != null) {
            ctx.getSharedPreferences(SN_PREF, Context.MODE_PRIVATE)
                    .edit().putString(KEY_CLOUD_DEVICE_NAME, cloudDeviceName).apply();
        }
    }

    /** 保存后端地址（供设置页调用）。 */
    public static synchronized void saveBaseUrl(Context ctx, String url) {
        String u = url == null ? "" : url.trim();
        // 去掉末尾斜杠，避免拼接出 //。
        while (u.endsWith("/")) {
            u = u.substring(0, u.length() - 1);
        }
        if (u.isEmpty()) return;
        baseUrl = u;
        ctx.getSharedPreferences(SN_PREF, Context.MODE_PRIVATE)
                .edit().putString(KEY_BASE_URL, u).apply();
    }

    /** 读取已保存的后端地址。 */
    public static String savedBaseUrl(Context ctx) {
        return ctx.getSharedPreferences(SN_PREF, Context.MODE_PRIVATE)
                .getString(KEY_BASE_URL, baseUrl);
    }

    /** 保存显示比例（后台 scale_mode 指令），持久化后重启 App 依然生效。 */
    public static synchronized void saveScaleConfig(Context ctx, ScaleConfig cfg) {
        scaleConfig = cfg == null ? ScaleConfig.fill() : cfg;
        scaleConfigSet = true;
        ctx.getSharedPreferences(SN_PREF, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_SCALE_MODE, scaleConfig.toJson())
                .putBoolean(KEY_SCALE_MODE_SET, true)
                .apply();
    }

    public static synchronized void clearScaleConfig(Context ctx) {
        scaleConfig = ScaleConfig.fill();
        scaleConfigSet = false;
        ctx.getSharedPreferences(SN_PREF, Context.MODE_PRIVATE)
                .edit()
                .remove(KEY_SCALE_MODE)
                .putBoolean(KEY_SCALE_MODE_SET, false)
                .apply();
    }

    /** 保存设备级音量（后台 volume 指令），持久化后重启 App 依然生效。 */
    public static synchronized void saveDeviceVolume(Context ctx, int volume, boolean muted) {
        deviceVolume = Math.max(0, Math.min(100, volume));
        deviceMuted = muted;
        ctx.getSharedPreferences(SN_PREF, Context.MODE_PRIVATE)
                .edit()
                .putInt(KEY_DEVICE_VOLUME, deviceVolume)
                .putBoolean(KEY_DEVICE_MUTED, deviceMuted)
                .apply();
    }

    public static synchronized void saveDeviceRotation(Context ctx, int rotation) {
        deviceRotation = normalizeRotation(rotation, -1);
        ctx.getSharedPreferences(SN_PREF, Context.MODE_PRIVATE)
                .edit().putInt(KEY_DEVICE_ROTATION, deviceRotation).apply();
    }

    public static synchronized void clearDeviceRotation(Context ctx) {
        deviceRotation = -1;
        ctx.getSharedPreferences(SN_PREF, Context.MODE_PRIVATE)
                .edit().remove(KEY_DEVICE_ROTATION).apply();
    }

    /** 保存设备级过渡动画（后台 transition 指令），持久化后重启 App 依然生效。 */
    public static synchronized void saveTransition(Context ctx, String mode, int durationMs) {
        if (mode != null && Transition.isValid(mode)) {
            transitionMode = mode;
            transitionPersisted = true;
        }
        if (durationMs > 0) transitionDuration = Transition.normalizeDuration(durationMs);
        ctx.getSharedPreferences(SN_PREF, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_TRANSITION_MODE, transitionMode)
                .putInt(KEY_TRANSITION_DURATION, transitionDuration)
                .apply();
    }

    /** 清除设备级过渡配置（reset 指令），恢复跟随素材/全局默认。 */
    public static synchronized void clearTransition(Context ctx) {
        transitionMode = Transition.NONE;
        transitionPersisted = false;
        transitionDuration = -1;
        ctx.getSharedPreferences(SN_PREF, Context.MODE_PRIVATE)
                .edit()
                .remove(KEY_TRANSITION_MODE)
                .remove(KEY_TRANSITION_DURATION)
                .apply();
    }

    public static synchronized void saveDefaultRotation(Context ctx, int rotation) {
        defaultRotation = normalizeRotation(rotation, 0);
        if (ctx != null) {
            ctx.getSharedPreferences(SN_PREF, Context.MODE_PRIVATE)
                    .edit().putInt(KEY_DEFAULT_ROTATION, defaultRotation).apply();
        }
    }

    /** 只接受 0/90/180/270；其他值回落到 allowedFallback。 */
    public static int normalizeRotation(int value, int allowedFallback) {
        return value == 0 || value == 90 || value == 180 || value == 270 ? value : allowedFallback;
    }
}
