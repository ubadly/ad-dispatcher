package com.addispatcher.tv.core;

/**
 * 全局调试状态：记录 API / MQTT 连接状态及关键运行数据，供界面展示。
 * 字段均为静态可变，界面通过 Handler 定时刷新读取。
 */
public final class DebugStatus {
    private DebugStatus() {}

    // ---- API 状态 ----
    public static volatile String apiStatus = "未连接";   // 未连接 / 连接中 / 已连接 / 失败
    public static volatile String apiError = "";
    public static volatile long apiLatencyMs = -1;        // 最近一次 bootstrap 耗时
    public static volatile long lastBootstrapMs = 0;      // 最近一次 bootstrap 时间戳
    public static volatile long lastHeartbeatMs = 0;      // 最近一次心跳时间戳

    // ---- MQTT 状态 ----
    public static volatile String mqttStatus = "未连接";   // 未连接 / 连接中 / 已连接 / 重连中 / 失败
    public static volatile String mqttBroker = "";
    public static volatile int mqttPort = 0;
    public static volatile int mqttRetryCount = 0;
    public static volatile String mqttError = "";

    // ---- 运行数据 ----
    public static volatile String sn = "";
    public static volatile String baseUrl = "";
    public static volatile String planHash = "";
    public static volatile String planName = "";
    public static volatile String planDetail = ""; // 策略排期详情（多时段日期规则+时间段，多行）
    public static volatile long cacheSize = 0;
    public static volatile long availableStorage = 0;
    public static volatile long totalStorage = 0;
    public static volatile String currentAssetHash = "";
    public static volatile int playProgress = 0;
    public static volatile int playProgressTotal = 0;
    public static volatile int progress = 0;
    public static volatile int progressPercent = 0;
    public static volatile String ip = "";
    public static volatile String networkType = "unknown";
    public static volatile String lastError = "";
    public static volatile String appVersion = "1.0.0";
    public static volatile String androidVersion = "";

    // ---- 屏幕与能力 ----
    public static volatile int screenWidth = 0;
    public static volatile int screenHeight = 0;
    public static volatile float screenDensity = 0;
    public static volatile String capabilityJson = ""; // 设备能力（编解码器/图片格式）
}
