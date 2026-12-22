package com.addispatcher.tv.mqtt;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;

import com.addispatcher.tv.core.AppForegroundLauncher;
import com.addispatcher.tv.core.Config;
import com.addispatcher.tv.core.DebugStatus;
import com.addispatcher.tv.core.Logs;
import com.addispatcher.tv.core.RemoteCommand;
import com.addispatcher.tv.core.RemoteCommandDispatcher;
import com.addispatcher.tv.core.SnGenerator;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import org.eclipse.paho.client.mqttv3.IMqttDeliveryToken;
import org.eclipse.paho.client.mqttv3.MqttCallback;
import org.eclipse.paho.client.mqttv3.MqttClient;
import org.eclipse.paho.client.mqttv3.MqttConnectOptions;
import org.eclipse.paho.client.mqttv3.MqttMessage;
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence;

import java.util.LinkedHashMap;

/**
 * MQTT 长连接服务：订阅下行主题，指数退避重连，解析指令回调。
 */
public class MqttService extends Service {
    private static final String TAG = "MqttService";

    public interface Listener {
        void onCommand(String type, JsonObject payload);
        /** 携带后台 msg_id 的命令回调；默认实现回退到旧接口。 */
        default void onCommand(String type, JsonObject payload, String msgID) {
            onCommand(type, payload);
        }
        void onPlanNotify(String planHash);
    }

    private static volatile Listener listener;
    private volatile MqttClient client;
    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    // Paho 同步 API 的连接、订阅和 QoS 1 发布可能等待网络；必须串行放到工作线程。
    private HandlerThread ioThread;
    private Handler handler;
    private volatile boolean destroyed;
    private boolean retryPending;
    private int retryCount = 0;
    // 当前已连接使用的配置指纹：与最新配置一致时不重连，避免每 60 秒白白断线重连。
    private volatile String connectedFingerprint = "";
    // 最近一次尝试连接的配置指纹：用于「没连上但配置没变时不打断退避重试」。
    private volatile String lastAttemptFingerprint = "";
    // MQTT QoS 1 允许重复投递；保存最近处理过的下行 msg_id，防止遥控/清缓存等动作重复执行。
    private static final int MAX_HANDLED_MSG_IDS = 256;
    private final Object handledMsgLock = new Object();
    private final java.util.HashSet<String> inFlightMsgIds = new java.util.HashSet<>();
    private final LinkedHashMap<String, Long> handledMsgIds = new LinkedHashMap<String, Long>(MAX_HANDLED_MSG_IDS, 0.75f, true);

    /** 返回 true 表示消息已完成或正在处理；新消息会先进入 in-flight。 */
    private boolean isDuplicateMessage(String msgID) {
        if (msgID == null || msgID.trim().isEmpty()) return false;
        synchronized (handledMsgLock) {
            if (handledMsgIds.containsKey(msgID) || inFlightMsgIds.contains(msgID)) return true;
            inFlightMsgIds.add(msgID);
            return false;
        }
    }

    /** 只有处理完成才进入已处理缓存；异常时移除 in-flight，允许 QoS 1 重试。 */
    private void completeMessage(String msgID, boolean success) {
        if (msgID == null || msgID.trim().isEmpty()) return;
        synchronized (handledMsgLock) {
            inFlightMsgIds.remove(msgID);
            if (!success) return;
            handledMsgIds.put(msgID, System.currentTimeMillis());
            while (handledMsgIds.size() > MAX_HANDLED_MSG_IDS) {
                String oldest = handledMsgIds.keySet().iterator().next();
                handledMsgIds.remove(oldest);
            }
        }
    }

    /** 当前配置指纹：broker:port|user|prefix。任一变化都需要重建连接。 */
    private String configFingerprint() {
        return Config.mqttBroker + ":" + Config.mqttPort + "|"
                + Config.mqttUsername + "|" + Config.mqttClientPrefix + "|" + Config.mqttUseTLS;
    }

    /**
     * 配置变更检查（由 MainActivity 的 bootstrap / 配置轮询调用，任意线程）。
     * 配置与当前连接一致且连接正常 → 什么都不做；否则重建连接。
     *
     * 若服务实例尚未创建（刚 startService 还没走完 onCreate），置 restartNeeded，
     * 等 onStartCommand 启动时按最新配置连接，避免这一轮配置被丢掉。
     */
    public static void onConfigUpdated() {
        MqttService svc = instance;
        if (svc == null) {
            restartNeeded = true;
            return;
        }
        svc.handler.post(svc::applyConfigIfChanged);
    }

    /** 连接看门狗周期：每 30 秒检测一次连接状态，僵死/断开时立即重连。 */
    private static final long WATCHDOG_INTERVAL_MS = 30_000L;
    /** 看门狗 runnable：连接不在「已连接」或「退避重试中」状态时强制重建。 */
    private final Runnable watchdog = new Runnable() {
        @Override public void run() {
            if (destroyed) return;
            checkConnectionHealth();
            handler.postDelayed(this, WATCHDOG_INTERVAL_MS);
        }
    };

    /** 在服务线程内比对指纹，只在真正变化时重连。 */
    private void applyConfigIfChanged() {
        String current = configFingerprint();
        boolean brokerEmpty = Config.mqttBroker == null || Config.mqttBroker.isEmpty();
        boolean connected = client != null && client.isConnected();
        if (brokerEmpty) {
            // 没有任何可用配置：断开并等待下一次轮询。
            handler.removeCallbacks(connectRunnable);
            retryPending = false;
            closeClient(true);
            lastAttemptFingerprint = "";
            DebugStatus.mqttStatus = "未连接";
            DebugStatus.mqttError = "未配置 broker";
            notifyStatusChanged();
            return;
        }
        // 已连上且配置没变：不重连（这就是用户要的「一样就不要重新连接」）。
        if (connected && current.equals(connectedFingerprint)) {
            return;
        }
        // 没连上、但正在重试同一份配置：不要打断当前的退避重连，否则每 60 秒把重试计时清零。
        if (!connected && current.equals(lastAttemptFingerprint)) {
            return;
        }
        Logs.i("mqtt config changed, reconnecting: " + current);
        restartConnection();
    }

    /**
     * 看门狗：检测连接健康度。
     * - 已连接 → 正常，不打扰；
     * - 未连接且无待执行的重试任务（退避计时被清/任务丢失，如 doze 后 handler 被清空）→ 立即重建；
     * - 有待执行重试 → 退避重连已在路上，不打断。
     */
    private void checkConnectionHealth() {
        if (Config.mqttBroker == null || Config.mqttBroker.isEmpty()) return;
        boolean connected = client != null && client.isConnected();
        if (connected) return;
        // handler 里还有排队的 connect 任务 → 退避重试进行中，不要打断计时。
        if (!retryPending) {
            Logs.w("mqtt watchdog: disconnected with no retry pending, reconnecting now");
            restartConnection();
        }
    }

    /** 供 report_now 上报成功后发送 ack（避免持有 Activity 引用）。 */
    public static MqttService instanceForAck() {
        return instance;
    }
    /** report_now 回执前确认 MQTT 仍可发布。 */
    public boolean isConnectedForAck() {
        MqttClient current = client;
        return current != null && current.isConnected();
    }

    /** MQTT 状态变化时通知主界面刷新右上角两行状态。 */
    private void notifyStatusChanged() {
        android.os.Handler ui = new android.os.Handler(android.os.Looper.getMainLooper());
        ui.post(() -> {
            com.addispatcher.tv.MainActivity activity = com.addispatcher.tv.MainActivity.instanceForStatus();
            if (activity != null) activity.refreshConnectionStatus();
        });
    }

    public static void setListener(Listener l) {
        listener = l;
    }

    /** TV 设备不需要常驻通知：只保留 START_STICKY + 定时保活，避免系统反复弹「正在运行」。 */

    /** 强制重连（设置页保存地址后调用）。 */
    public static void reconnect() {
        restartNeeded = true;
    }

    /** 立即在服务线程内重建连接（配置变化 / 手动重连共用）。 */
    private void restartConnection() {
        if (destroyed) return;
        handler.removeCallbacks(connectRunnable);
        retryPending = false;
        closeClient(true);
        lastAttemptFingerprint = "";
        retryCount = 0;
        queueConnect(0L);
    }

    private void closeClient(boolean announceOffline) {
        MqttClient old = client;
        if (old != null && announceOffline) publishOnline(false);
        client = null;
        connectedFingerprint = "";
        if (old != null) {
            try { if (old.isConnected()) old.disconnect(1000L); } catch (Exception ignored) {}
            try { old.close(); } catch (Exception ignored) {}
        }
    }

    private static volatile boolean restartNeeded = false;
    // 当前服务实例：供配置轮询直接触发比对（没有实例时说明服务未起，由 startService 拉起）。
    private static volatile MqttService instance;

    private static final int FOREGROUND_NOTIFICATION_ID = 4101;
    private static final String FOREGROUND_CHANNEL_ID = "mqtt_connection";

    /** Android 8+ 后台限制下保持 MQTT 长连接；低重要性通知不打断电视播放。 */
    private void startMqttForeground() {
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                NotificationChannel channel = new NotificationChannel(
                        FOREGROUND_CHANNEL_ID, "播控 MQTT 连接", NotificationManager.IMPORTANCE_LOW);
                channel.setDescription("保持电视终端接收远程指令");
                NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
                if (nm != null) nm.createNotificationChannel(channel);
            }
            Intent launch = new Intent(this, com.addispatcher.tv.MainActivity.class);
            launch.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            PendingIntent pending = PendingIntent.getActivity(this, 0, launch,
                    Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
            Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(this, FOREGROUND_CHANNEL_ID)
                    : new Notification.Builder(this);
            Notification notification = builder
                    .setSmallIcon(com.addispatcher.tv.R.mipmap.ic_launcher)
                    .setContentTitle("广告播控终端")
                    .setContentText("正在保持远程连接")
                    .setContentIntent(pending)
                    .setOngoing(true)
                    .setShowWhen(false)
                    .build();
            startForeground(FOREGROUND_NOTIFICATION_ID, notification);
            Logs.i("mqtt foreground service started");
        } catch (Throwable t) {
            Logs.w("mqtt foreground start failed: " + t.getMessage());
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        startMqttForeground();
        ioThread = new HandlerThread("ad-mqtt-io");
        ioThread.start();
        handler = new Handler(ioThread.getLooper());
        instance = this;
        handler.post(() -> queueConnect(0L));
        // 连接看门狗：周期检测断线/僵死，无重试排队时立即重建。
        handler.postDelayed(watchdog, WATCHDOG_INTERVAL_MS);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (restartNeeded) {
            restartNeeded = false;
            // 配置可能已变化，强制重建连接（会先撤销 onCreate 排的首次 connect）。
            handler.post(this::restartConnection);
        }
        return START_STICKY;
    }

    /** 用户从最近任务划掉时，服务被移除前重启自身（4.4 上有效）。 */
    @Override
    public void onTaskRemoved(Intent rootIntent) {
        super.onTaskRemoved(rootIntent);
        Logs.w("task removed, restart service");
        Intent restart = new Intent(getApplicationContext(), MqttService.class);
        restart.setPackage(getPackageName());
        startService(restart);
    }

    private void connect() {
        if (destroyed || isConnectedForAck()) return;
        String sn = SnGenerator.get(this);
        if (Config.mqttBroker == null || Config.mqttBroker.isEmpty()) {
            // 无 MQTT 配置时：不重试，等待 bootstrap 下发配置后由 reconnect() 触发连接。
            DebugStatus.mqttStatus = "未连接";
            notifyStatusChanged();
            DebugStatus.mqttError = "未配置 broker";
            closeClient(true);
            retryCount = 0;
            return;
        }
        if (com.addispatcher.tv.BuildConfig.REQUIRE_HTTPS && !Config.mqttUseTLS) {
            DebugStatus.mqttStatus = "配置错误";
            notifyStatusChanged();
            DebugStatus.mqttError = "正式版本要求 MQTT TLS";
            return;
        }
        DebugStatus.mqttStatus = "连接中";
            notifyStatusChanged();
        DebugStatus.mqttBroker = Config.mqttBroker;
        DebugStatus.mqttPort = Config.mqttPort;
        lastAttemptFingerprint = configFingerprint();
        try {
            // clientId 用「型号 + 随机5字符」，便于在 broker 端区分多台设备。
            String clientId = buildClientId();
            String scheme = Config.mqttUseTLS ? "ssl://" : "tcp://";
            final MqttClient attempt = new MqttClient(scheme + Config.mqttBroker + ":" + Config.mqttPort,
                    clientId, new MemoryPersistence());
            attempt.setTimeToWait(10_000L);
            client = attempt;
            MqttConnectOptions opts = new MqttConnectOptions();
            opts.setCleanSession(true);
            opts.setAutomaticReconnect(false);
            opts.setConnectionTimeout(10);
            opts.setKeepAliveInterval(30);
            if (!Config.mqttUsername.isEmpty()) opts.setUserName(Config.mqttUsername);
            if (!Config.mqttPassword.isEmpty()) opts.setPassword(Config.mqttPassword.toCharArray());

            // 遗嘱消息：异常断线时由 broker 代发 "离线"（Paho 1.2.5 的 setWill 只接受 topic+payload）。
            try {
                byte[] willPayload = "{\"online\":false}".getBytes("UTF-8");
                opts.setWill("device/" + sn + "/online", willPayload, 1, true);
            } catch (Exception e) {
                Logs.w("set will failed: " + e.getMessage());
            }

            attempt.setCallback(new MqttCallback() {
                @Override public void connectionLost(Throwable cause) {
                    handler.post(() -> {
                        if (destroyed || client != attempt) return;
                        Logs.w("mqtt lost: " + (cause != null ? cause.getMessage() : ""));
                        scheduleRetry();
                    });
                }
                @Override public void messageArrived(String topic, MqttMessage message) {
                    if (!destroyed && client == attempt) handleMessage(topic, new String(message.getPayload()));
                }
                @Override public void deliveryComplete(IMqttDeliveryToken token) {}
            });
            attempt.connect(opts);
            if (destroyed) return;
            attempt.subscribe("device/" + sn + "/notify", 1);
            attempt.subscribe("device/" + sn + "/cmd", 1);
            retryCount = 0;
            connectedFingerprint = lastAttemptFingerprint;
            DebugStatus.mqttStatus = "已连接";
            notifyStatusChanged();
            DebugStatus.mqttError = "";
            DebugStatus.mqttRetryCount = 0;
            // 在线声明（retained）：后台收到后把该设备标记为 MQTT 在线。
            publishOnline(true);
            Logs.i("mqtt connected");
        } catch (Exception e) {
            Logs.e("mqtt connect failed", e);
            DebugStatus.mqttStatus = "失败";
            notifyStatusChanged();
            DebugStatus.mqttError = e.getMessage();
            scheduleRetry();
        }
    }

    /** 生成 clientId：沿用原策略（前缀 + SN），SN 截断缩短长度。 */
    private String buildClientId() {
        String sn = SnGenerator.get(this);
        // SN 32 字符过长，截断到 16 字符保持 clientId 简短。
        if (sn.length() > 16) sn = sn.substring(0, 16);
        return Config.mqttClientPrefix + sn;
    }

    /** 发布在线/离线声明（retained，broker 会保留最后一条，后台随时可读）。 */
    private void publishOnline(boolean online) {
        MqttClient c = client;
        // 非正常断网由 MQTT 遗嘱标记离线；不要为了发 offline 再发起一次同步连接。
        if (c == null || !c.isConnected()) return;
        try {
            JsonObject obj = new JsonObject();
            obj.addProperty("online", online);
            MqttMessage msg = new MqttMessage(obj.toString().getBytes("UTF-8"));
            msg.setQos(1);
            msg.setRetained(true);
            c.publish("device/" + SnGenerator.get(this) + "/online", msg);
        } catch (Exception e) {
            Logs.w("publish online failed: " + e.getMessage());
        }
    }

    private void handleMessage(String topic, String payload) {
        try {
            JsonObject obj = JsonParser.parseString(payload).getAsJsonObject();
            String type = obj.has("type") ? obj.get("type").getAsString() : "";
            String msgID = obj.has("msg_id") ? obj.get("msg_id").getAsString() : "";
            JsonObject p = obj.has("payload") ? obj.getAsJsonObject("payload") : new JsonObject();
            // 过期指令丢弃。
            if (obj.has("expires_at")) {
                long exp = obj.get("expires_at").getAsLong();
                if (exp > 0 && exp < System.currentTimeMillis() / 1000) {
                    Logs.w("drop expired cmd " + type);
                    return;
                }
            }
            if (isDuplicateMessage(msgID)) {
                Logs.i("drop duplicate mqtt message type=" + type + " msg_id=" + msgID);
                return;
            }
            if ("plan_notify".equals(type)) {
                AppForegroundLauncher.bringToFrontEventually(this);
                String hash = p.has("plan_hash") ? p.get("plan_hash").getAsString() : "";
                if (listener != null) listener.onPlanNotify(hash);
            } else if (com.addispatcher.tv.core.PreviewCommand.TYPE_START.equals(type)) {
                // 屏幕预览开始：解析参数（含缺省/钳制）后交给 PreviewController，不回执。
                com.addispatcher.tv.core.PreviewCommand.StartOptions opts =
                        com.addispatcher.tv.core.PreviewCommand.parseStart(p.toString());
                uiHandler.post(() -> com.addispatcher.tv.preview.PreviewController.getInstance()
                        .start(opts.sessionId, opts.intervalMs, opts.maxWidth, opts.quality));
            } else if (com.addispatcher.tv.core.PreviewCommand.TYPE_STOP.equals(type)) {
                // 屏幕预览停止：解析会话 ID 后停止；空 ID/旧 stop 不再误杀新会话。
                final String stopId = com.addispatcher.tv.core.PreviewCommand.parseStop(p.toString());
                uiHandler.post(() -> com.addispatcher.tv.preview.PreviewController.getInstance()
                        .stopForSession(stopId));
            } else if (com.addispatcher.tv.core.PreviewCommand.TYPE_NOW.equals(type)) {
                // 手动抓一帧：运行中才有效；不回执。
                uiHandler.post(() -> com.addispatcher.tv.preview.PreviewController.getInstance().captureNow());
            } else if ("plan_switch".equals(type)) {
                AppForegroundLauncher.bringToFrontEventually(this);
                if (listener != null) listener.onCommand(type, p, msgID);
            } else if ("bring_to_front".equals(type) || "foreground".equals(type)) {
                AppForegroundLauncher.bringToFrontEventually(this);
                if (msgID != null && !msgID.isEmpty()) {
                    MqttService svc = instanceForAck();
                    if (svc != null) svc.ack(msgID, type, true, "");
                }
            } else if (RemoteCommand.TYPE.equals(type)) {
                AppForegroundLauncher.bringToFront(this);
                String cmd = p.has("cmd") ? p.get("cmd").getAsString() : "";
                RemoteCommandDispatcher.dispatch(this, cmd, msgID);
            } else if (listener != null) {
                listener.onCommand(type, p, msgID);
            }
            completeMessage(msgID, true);
        } catch (Exception e) {
            completeMessage(extractMsgID(payload), false);
            Logs.e("mqtt handle message failed", e);
        }
    }

    private static String extractMsgID(String payload) {
        try {
            JsonObject obj = JsonParser.parseString(payload).getAsJsonObject();
            return obj.has("msg_id") ? obj.get("msg_id").getAsString() : "";
        } catch (Exception ignored) {
            return "";
        }
    }

    private void scheduleRetry() {
        if (destroyed) return;
        closeClient(false);
        retryCount++;
        DebugStatus.mqttRetryCount = retryCount;
        DebugStatus.mqttStatus = "重连中";
        notifyStatusChanged();
        long delay = Math.min(60000, 1000L * (1 << Math.min(retryCount, 6))); // 指数退避，封顶 60s
        Logs.w("mqtt retry in " + delay + "ms");
        queueConnect(delay);
    }

    private void queueConnect(long delay) {
        handler.removeCallbacks(connectRunnable);
        retryPending = handler.postDelayed(connectRunnable, delay);
    }

    private final Runnable connectRunnable = () -> {
        retryPending = false;
        connect();
    };

    /** 发送回执；保留旧签名，msg_id 为空时生成随机 ID。 */
    public void ack(String type, boolean ok, String error) {
        ack(java.util.UUID.randomUUID().toString(), type, ok, error);
    }

    /** 发送回执，msg_id 必须与后台下发的指令一致。 */
    public void ack(String msgID, String type, boolean ok, String error) {
        if (destroyed) return;
        handler.post(() -> publishAck(msgID, type, ok, error));
    }

    private void publishAck(String msgID, String type, boolean ok, String error) {
        if (destroyed || !isConnectedForAck()) return;
        try {
            String sn = SnGenerator.get(this);
            JsonObject obj = new JsonObject();
            obj.addProperty("msg_id", msgID == null ? "" : msgID);
            obj.addProperty("type", type);
            obj.addProperty("ok", ok);
            obj.addProperty("error", error == null ? "" : error);
            obj.addProperty("ts", System.currentTimeMillis() / 1000);
            MqttMessage msg = new MqttMessage(obj.toString().getBytes("UTF-8"));
            msg.setQos(1);
            client.publish("device/" + sn + "/ack", msg);
        } catch (Exception e) {
            Logs.e("ack failed", e);
        }
    }

    @Override
    public void onDestroy() {
        destroyed = true;
        if (instance == this) instance = null;
        uiHandler.removeCallbacksAndMessages(null);
        handler.removeCallbacksAndMessages(null);
        handler.post(() -> closeClient(true));
        ioThread.quitSafely();
        stopForeground(true);
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
