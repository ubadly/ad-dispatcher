package com.addispatcher.tv;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.KeyEvent;
import android.view.View;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import com.addispatcher.tv.cache.CacheManager;
import com.addispatcher.tv.core.Api;
import com.addispatcher.tv.core.Config;
import com.addispatcher.tv.core.DebugStatus;
import com.addispatcher.tv.core.DpadHatKeyMapper;
import com.addispatcher.tv.core.DeviceInfo;
import com.addispatcher.tv.core.HeartbeatScheduler;
import com.addispatcher.tv.core.Logs;
import com.addispatcher.tv.core.SnGenerator;
import com.addispatcher.tv.core.StatusText;
import android.widget.LinearLayout;
import com.addispatcher.tv.mqtt.MqttService;
import com.addispatcher.tv.plan.Plan;
import com.addispatcher.tv.player.Player;
import com.addispatcher.tv.report.Reporter;
import com.google.gson.JsonObject;

import java.io.File;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 主界面：TV 播放 + 遥控器焦点导航 + 策略调度。
 */
public class MainActivity extends Activity implements MqttService.Listener, Player.PlayListener {
    private static volatile MainActivity statusInstance;
    private Player player;
    private CacheManager cache;
    private TextView tvApiStatus;
    private TextView tvMqttStatus;
    private String supplementalStatus = "";
    private TextView tvTitle;
    private TextView btnSetting;
    private TextView btnClearCache;
    private ProgressBar progress;
    private View focusView;
    private View topBar;
    private View bottomBar;
    // 无广告可播时的全屏状态层（覆盖播放器，居中显示状态说明）。
    private View statusLayer;
    private TextView tvStatusTitle;
    private TextView tvStatusDevice;
    private TextView tvStatusSn;
    private TextView tvExitHint;
    private final com.addispatcher.tv.core.BackExitController backExit = new com.addispatcher.tv.core.BackExitController();
    private static final long BARS_AUTO_HIDE_TOUCH_MS = 5000L;
    private static final long BARS_AUTO_HIDE_REMOTE_MS = 15000L;
    private final Runnable hideExitHint = () -> {
        if (tvExitHint != null) {
            if (tvExitHint.isFocused()) clearFocus();
            tvExitHint.setVisibility(View.GONE);
        }
    };
    private boolean barsVisible = false;
    private final Runnable heartbeatRunnable = this::reportStatus;
    private final Runnable autoHideBars = this::hideBars;

    private Plan currentPlan;
    private volatile Plan.Slot currentSlot;
    // 仅主线程访问：提前下载完成的时段，返回前台时可立即开始首播。
    private Plan.Slot readySlot;
    private boolean itemDownloadPending;
    private File deferredItemFile;
    private int currentIndex = -1;
    private String sn;
    private final Handler handler = new Handler(Looper.getMainLooper());
    // 下载/上报执行器：单线程，保证素材顺序下载、状态上报不并发。
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    // 独立下载线程：排队等名额时会长时间阻塞，不能占用 executor（否则心跳/上报会停）。
    private final ExecutorService downloadExecutor = Executors.newSingleThreadExecutor();
    private final Set<String> protectedHashes = new HashSet<>();
    private String activeSlotKey = ""; // 当前激活 slot 的标识，用于检测切换
    private final Runnable nextRunnable = this::next;
    private volatile boolean playbackActive = true;
    // 下载代次：每次新策略推送递增，旧代次的下载结果被丢弃（实现"放弃旧下载"）。
    private final java.util.concurrent.atomic.AtomicInteger downloadEpoch = new java.util.concurrent.atomic.AtomicInteger(0);
    private boolean planSwitchedByPush = false; // 是否因推送切换过策略（用于 toast）
    private boolean statusPolling = false; // 待审核/已禁用状态轮询是否已启动
    private boolean configPolling = false; // 配置轮询（MQTT 配置变更自动重连）是否已启动
    // 设备是否处于「未审核」状态：用于区分占位文案（待审核 / 已审核但后台没配广告）。
    private volatile boolean pendingReview = false;

    // 主界面存活标记：守护服务据此判断是否需要重新拉起（被系统回收后自动恢复播放/心跳/轮询）。
    private static volatile boolean mainAlive = false;

    /** 主界面是否存活（供 GuardService 判断是否需要拉起）。 */
    public static boolean isAlive() {
        return mainAlive;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        mainAlive = true;
        setContentView(R.layout.activity_main);

        // 长亮：阻止黑屏。
        getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        statusInstance = this;
        sn = SnGenerator.get(this);
        Config.load(this); // 加载持久化的后端地址
        Logs.init(getFilesDir());
        Logs.i("MainActivity created, sn=" + sn + ", baseUrl=" + Config.baseUrl);

        // 初始化调试状态。
        DebugStatus.sn = sn;
        DebugStatus.baseUrl = Config.baseUrl;
        DebugStatus.appVersion = com.addispatcher.tv.BuildConfig.VERSION_NAME;
        DebugStatus.androidVersion = android.os.Build.VERSION.RELEASE;
        // 探测设备能力。
        try {
            DebugStatus.capabilityJson = com.addispatcher.tv.core.DeviceCapability.detect().toString();
        } catch (Exception e) {
            DebugStatus.capabilityJson = "{}";
        }

        cache = new CacheManager(this);
        topBar = findViewById(R.id.top_bar);
        bottomBar = findViewById(R.id.bottom_bar);
        tvApiStatus = findViewById(R.id.tv_api_status);
        tvMqttStatus = findViewById(R.id.tv_mqtt_status);
        tvTitle = findViewById(R.id.tv_title);
        btnSetting = findViewById(R.id.btn_setting);
        btnClearCache = findViewById(R.id.btn_clear_cache);
        progress = findViewById(R.id.progress);
        // 播放端已去掉进度展示，保持隐藏，避免任何旧状态残留。
        if (progress != null) progress.setVisibility(View.GONE);
        statusLayer = findViewById(R.id.status_layer);
        tvStatusTitle = findViewById(R.id.tv_status_title);
        tvStatusDevice = findViewById(R.id.tv_status_device);
        tvStatusSn = findViewById(R.id.tv_status_sn);
        tvExitHint = findViewById(R.id.tv_exit_hint);
        // 状态文字允许自动换行：不同电视屏幕比例/字号下也能完整显示，不被裁掉。
        for (TextView tv : new TextView[]{tvStatusTitle, tvStatusDevice, tvStatusSn}) {
            if (tv != null) {
                tv.setSingleLine(false);
                tv.setHorizontallyScrolling(false);
                tv.setEllipsize(null);
            }
        }
        player = new Player(this, findViewById(R.id.player_container), this);
        applyCurrentRotationToUi();
        // 网页素材点击也触发设置栏显隐切换。
        player.setWebTapListener(() -> toggleBars());

        // 点击屏幕空白处切换顶部/底部栏的显示与隐藏。
        View rootView = findViewById(R.id.root);
        rootView.setOnTouchListener((v, event) -> {
            if (event.getAction() == android.view.MotionEvent.ACTION_DOWN) {
                com.addispatcher.tv.core.RemoteFocusState.clearTouchFocus(rootView);
            }
            return false;
        });
        rootView.setOnClickListener(v -> toggleBars());

        setupFocusNavigation();
        MqttService.setListener(this);
        Api.setConfigListener(intervalMs -> runOnUiThread(this::rescheduleHeartbeat));
        // 心跳回包兜底：设备被禁用/移出时立即停止播放（防止 MQTT 通知丢失）。
        Reporter.setStatusListener(() -> runOnUiThread(() -> {
            if (!"已禁用".equals(supplementalStatus)) {
                onDeviceDisabled();
            }
        }));
        startService(new Intent(this, MqttService.class));
        // 守护服务 + 定时保活（4.4 权限宽松，多手段防后台起不动）。
        startService(new Intent(this, com.addispatcher.tv.core.GuardService.class));
        com.addispatcher.tv.core.KeepAliveReceiver.schedule(this);

        bootstrap();
        startHeartbeat();
        startConfigPolling();
        startCacheCleanScheduler();
        startLogCleanScheduler();
        startSlotScheduler();
        // 版本检测改为手动：启动不自动检查，仅设置页手动触发或后台 check_version 指令。

        // 启动即显示状态占位：在拿到第一份策略之前不黑屏，也方便现场一眼看出当前状态。
        // bootstrap 返回后会按实际状态刷新文案；若 bootstrap 超时/失败，下面兜底会改为「暂无播放策略」。
        if (statusLayer != null && statusLayer.getVisibility() != View.VISIBLE) {
            showStatusLayer("正在加载…", deviceName(), snLine());
        }
        handler.postDelayed(() -> {
            if (statusLayer != null && statusLayer.getVisibility() == View.VISIBLE
                    && "正在加载…".equals(tvStatusTitle.getText().toString())
                    && currentPlan == null && currentSlot == null) {
                showNoContent("暂无播放策略", "离线");
            }
        }, 10000);
    }

    /** 手动检查版本更新（设置页触发或后台 check_version 指令）。 */
    private void checkVersion() {
        com.addispatcher.tv.update.Updater.check(MainActivity.this, sn, new com.addispatcher.tv.update.Updater.Callback() {
            @Override public void onNewVersion(String v, String c) { setStatus("新版本 " + v); }
            @Override public void onDownloaded(File apk) { com.addispatcher.tv.update.Updater.install(MainActivity.this, apk); }
            @Override public void onError(String e) { Logs.e("update check failed", null); }
        });
    }

    private void setupFocusNavigation() {
        View.OnFocusChangeListener focusListener = (v, hasFocus) -> {
            if (hasFocus) {
                v.setBackgroundResource(R.drawable.bg_focus);
                focusView = v;
            } else {
                v.setBackgroundResource(R.drawable.bg_btn_secondary_tv);
                if (focusView == v) focusView = null;
            }
        };
        btnSetting.setBackgroundResource(R.drawable.bg_btn_secondary_tv);
        btnClearCache.setBackgroundResource(R.drawable.bg_btn_secondary_tv);
        disableSystemFocusHighlight(btnSetting);
        disableSystemFocusHighlight(btnClearCache);
        btnSetting.setOnFocusChangeListener(focusListener);
        btnClearCache.setOnFocusChangeListener(focusListener);

        btnSetting.setOnClickListener(v -> {
            // 触摸直击：清掉远程焦点态，避免下轮触摸点击时残留标志亮蓝框。
            com.addispatcher.tv.core.RemoteFocusState.clearTouchFocus(findViewById(R.id.root));
            openSettings();
        });
        btnClearCache.setOnClickListener(v -> {
            com.addispatcher.tv.core.RemoteFocusState.clearTouchFocus(findViewById(R.id.root));
            clearCache();
            Toast.makeText(this, "已清理非保护缓存", Toast.LENGTH_SHORT).show();
        });

        btnSetting.setNextFocusRightId(R.id.btn_clear_cache);
        btnSetting.setNextFocusDownId(R.id.btn_clear_cache);
        btnClearCache.setNextFocusLeftId(R.id.btn_setting);
        btnClearCache.setNextFocusUpId(R.id.btn_setting);
    }

    private static void disableSystemFocusHighlight(View view) {
        if (android.os.Build.VERSION.SDK_INT >= 26 && view != null) {
            view.setDefaultFocusHighlightEnabled(false);
        }
    }

    /** 选择与播放窗口方向相同的启动入口，系统绘制设置页之前就能确定方向。 */
    private void openSettings() {
        startActivity(new Intent(this, SettingsActivity.forOrientation(getRequestedOrientation())));
    }

    private void bootstrap() {
        executor.execute(() -> {
            DebugStatus.apiStatus = "连接中";
            runOnUiThread(this::updateConnectionStatus);
            long start = System.currentTimeMillis();
            String localHash = Plan.loadLocalHash(cache.cacheDir());
            Api.BootstrapResult tmp;
            try {
                tmp = Api.bootstrap(MainActivity.this, sn, localHash);
            } catch (Exception e) {
                tmp = null;
            }
            final Api.BootstrapResult r = tmp;
            long latency = System.currentTimeMillis() - start;
            DebugStatus.apiLatencyMs = latency;
            DebugStatus.lastBootstrapMs = System.currentTimeMillis();
            if (r == null) {
                // bootstrap 失败（网络/服务器短暂异常）：若已有策略，保持当前素材继续播放；
                // 只有冷启动没有可播内容时才尝试本地缓存兜底，绝不把瞬时失败当成禁用。
                DebugStatus.apiStatus = "失败";
                handler.post(this::updateConnectionStatus);
                DebugStatus.apiError = "bootstrap 暂时不可用";
                handler.post(this::fallbackToLocalPlan);
                return;
            }
            handler.post(() -> {
                updateConnectionStatus();
                // bootstrap 已拿到 MQTT 配置：按指纹决定是否重连（配置没变不重连）。
                startService(new Intent(this, MqttService.class));
                MqttService.onConfigUpdated();
                // pending = 未审核；no_plan = 已审核但后台没配策略（两者占位文案不同）。
                pendingReview = "pending".equals(r.planStatus);
                if ("disabled".equals(r.planStatus)) {
                    // 设备已被禁用：停止播放并清空展示。
                    DebugStatus.apiStatus = "已连接";
                    updateConnectionStatus();
                    onDeviceDisabled();
                } else if ("pending".equals(r.planStatus)) {
                    // 未审核：停播并显示「设备尚未通过审核」，同时轮询等待审核。
                    DebugStatus.apiStatus = "已连接";
                    updateConnectionStatus();
                    DebugStatus.apiError = "";
                    stopPlaybackAndClearLocal();
                    showNoContent("设备尚未通过审核", "待审核");
                    startPendingPolling();
                } else if ("no_plan".equals(r.planStatus)) {
                    // 已审核但后台没有生效策略：停播并显示「暂无播放策略」，不回退旧缓存。
                    DebugStatus.apiStatus = "已连接";
                    updateConnectionStatus();
                    DebugStatus.apiError = "";
                    stopPlaybackAndClearLocal();
                    showNoContent("暂无播放策略", "在线");
                    startStatusPolling();
                } else if ("unchanged".equals(r.planStatus)) {
                    DebugStatus.apiStatus = "已连接";
                    updateConnectionStatus();
                    DebugStatus.apiError = "";
                    setStatus("在线");
                    // unchanged 时后端不返回 plan，但本地有完整策略缓存 + 素材缓存。
                    // 优先加载本地缓存策略，失败再拉取。
                    if (currentPlan != null && !localHash.isEmpty() && localHash.equals(currentPlan.planHash)) {
                        return; // 同一策略重新连上时不销毁正在播放的画面。
                    }
                    JsonObject local = Plan.loadLocalPlan(cache.cacheDir());
                    if (local != null) {
                        applyPlan(Plan.parse(local), true);
                    } else {
                        executor.execute(() -> {
                            try {
                                String resp = com.addispatcher.tv.core.HttpClient.get(Config.baseUrl + "/api/device/plan", sn);
                                JsonObject p = Api.readPlanResponse(resp);
                                handler.post(() -> acceptPlanReply(p, true));
                            } catch (Exception e) {
                                Logs.e("reload plan on unchanged failed", e);
                                handler.post(this::fallbackToLocalPlan);
                            }
                        });
                    }
                } else if (r.plan != null) {
                    DebugStatus.apiStatus = "已连接";
                    updateConnectionStatus();
                    DebugStatus.apiError = "";
                    acceptPlanReply(r.plan, false);
                    if (currentPlan != null) setStatus("在线");
                } else {
                    // 兜底：API 正常但既没状态也没策略，按「暂无播放策略」处理，不回退旧缓存。
                    DebugStatus.apiStatus = "已连接";
                    updateConnectionStatus();
                    DebugStatus.apiError = "";
                    onNoPlanFromServer();
                }
            });
        });
    }

    private void acceptPlanReply(JsonObject plan, boolean fromCache) {
        if (plan == null) {
            onNoPlanFromServer();
            return;
        }
        try {
            Plan parsed = Plan.parse(plan);
            if (parsed.planHash.isEmpty()) throw new IllegalArgumentException("missing plan_hash");
            if (currentPlan != null && parsed.planHash.equals(currentPlan.planHash)) return;
            Plan.saveLocalPlan(cache.cacheDir(), plan);
            applyPlan(parsed, fromCache);
        } catch (RuntimeException e) {
            Logs.e("invalid plan payload, keep current playback", e);
        }
    }

    /** 停播并清空本地策略（用于未审核 / 无策略 / 被禁用等「不该播放」的状态）。 */
    private void stopPlaybackAndClearLocal() {
        Plan.clearLocal(cache.cacheDir());
        currentPlan = null;
        currentSlot = null;
        resetSlotPlayback();
        activeSlotKey = "";
        protectedHashes.clear();
        downloadEpoch.incrementAndGet(); // 让在途下载失效
        handler.removeCallbacks(nextRunnable);
        player.stopCurrent();
        progress.setVisibility(View.GONE);
        DebugStatus.planName = "";
        DebugStatus.planHash = "";
        DebugStatus.planDetail = "";
    }

    /** 后端明确返回「当前没有策略」时调用（API 与 MQTT 都正常）。
     *
     * 设计意图：后台没有配策略 = 不希望这台设备展示广告，因此**不能**回退到旧缓存继续播，
     * 而是停播并把屏幕切换成状态说明。设备仍继续心跳 / 配置轮询，后台一旦下发策略会自动恢复。
     */
    private void onNoPlanFromServer() {
        Logs.i("no plan from server, stop playback and show placeholder");
        stopPlaybackAndClearLocal();
        // 未审核与「已审核但没配策略」文案不同。
        if (pendingReview) {
            showNoContent("设备尚未通过审核", "待审核");
            startPendingPolling();
        } else {
            showNoContent("暂无播放策略", "在线");
            // 轮询等待后台配置策略，1 分钟内自动恢复播放。
            startStatusPolling();
        }
        // 状态占位层只展示状态信息，信息栏保持隐藏；用户点击屏幕时再显示，5 秒后自动隐藏。
        hideBars();
    }

    /** 设备被禁用/移出管理：立即停止播放、清空本地策略，不再继续展示广告素材。 */
    private void onDeviceDisabled() {
        Logs.i("device disabled by admin, stop playback");
        // 释放可能占用的下载名额，避免队列卡住其他设备。
        cache.releaseSlot(sn);
        stopPlaybackAndClearLocal();
        handler.removeCallbacks(autoHideBars);
        player.releaseAll();
        // 禁用同样是「没有广告可播」，用统一的状态占位层展示，避免黑屏。
        showNoContent("设备已被禁用", "已禁用");
        // 状态占位层只展示状态信息，信息栏保持隐藏；用户点击屏幕时再显示，5 秒后自动隐藏。
        hideBars();
        // 兜底轮询：管理员恢复设备后，即使 MQTT 通知丢失也能自动回到播放。
        startStatusPolling();
    }

    /** 待审核轮询：定时重新 bootstrap，状态变为已管理后自动停止。 */
    private void startPendingPolling() {
        startStatusPolling();
    }

    /**
     * 状态轮询：待审核 / 已禁用 / 暂无播放策略 时定时重新 bootstrap。
     *
     * 目的：这些状态下终端没有可播内容，如果只靠 MQTT 通知，通知丢失就会一直停在占位页。
     * 定时重新 bootstrap 后，管理员审核通过 / 恢复设备 / 新建策略，终端都能在 1 分钟内自动回到播放。
     */
    private void startStatusPolling() {
        if (statusPolling) return;
        statusPolling = true;
        handler.postDelayed(new Runnable() {
            @Override public void run() {
                String st = supplementalStatus;
                // 无内容可播的状态都要轮询：待审核 / 已禁用 / 在线但当前没有生效策略。
                boolean noContent = "待审核".equals(st) || "已禁用".equals(st) || currentPlan == null;
                if (noContent) {
                    Logs.i("status polling bootstrap, status=" + st);
                    bootstrap();
                }
                if (noContent) {
                    handler.postDelayed(this, 60 * 1000);
                } else {
                    statusPolling = false;
                }
            }
        }, 60 * 1000);
    }

    /**
     * 显示全屏状态层（无广告可播时）。
     *
     * @param title  主标题，例如「暂无播放策略」「设备尚未通过审核」
     * @param device 设备名称（型号-后缀），传 null 表示不显示
     * @param snLine SN 行（小字），传 null 表示不显示
     */
    private void showStatusLayer(String title, String device, String snLine) {
        if (statusLayer == null) return;
        // 先停掉当前播放，避免占位层下面还有旧广告在动。
        player.stopCurrent();
        progress.setVisibility(View.GONE);
        handler.removeCallbacks(nextRunnable);

        tvStatusTitle.setText(title == null ? "" : title);
        if (device == null || device.isEmpty()) {
            tvStatusDevice.setVisibility(View.GONE);
        } else {
            tvStatusDevice.setText(device);
            tvStatusDevice.setVisibility(View.VISIBLE);
        }
        if (snLine == null || snLine.isEmpty()) {
            tvStatusSn.setVisibility(View.GONE);
        } else {
            tvStatusSn.setText(snLine);
            tvStatusSn.setVisibility(View.VISIBLE);
        }
        statusLayer.setVisibility(View.VISIBLE);
    }

    /** 隐藏状态层（有广告可播时）。 */
    private void hideStatusLayer() {
        if (statusLayer != null && statusLayer.getVisibility() == View.VISIBLE) {
            statusLayer.setVisibility(View.GONE);
        }
    }

    /** 设备身份两行文案：优先后台名称，其次本地友好名称，第二行 SN（小字，可自动换行）。 */
    private String deviceName() {
        try {
            if (Config.cloudDeviceName != null && !Config.cloudDeviceName.trim().isEmpty()) {
                return Config.cloudDeviceName.trim();
            }
            return DeviceInfo.displayName(this);
        } catch (Exception e) {
            return "";
        }
    }

    private void refreshDeviceNameDisplay() {
        handler.post(() -> {
            if (statusLayer != null && statusLayer.getVisibility() == View.VISIBLE) {
                String title = tvStatusTitle != null ? tvStatusTitle.getText().toString() : "";
                showStatusLayer(title, deviceName(), snLine());
            }
        });
    }

    private String snLine() {
        return "SN " + sn;
    }

    /**
     * 没有可播放的广告时显示占位，而不是黑屏。
     * 这是「后台不希望展示广告」的正常状态，不应回退到旧缓存。
     */
    private void showNoContent(String title, String status) {
        setStatus(status);
        tvTitle.setText(title);
        showStatusLayer(title, deviceName(), snLine());
    }

    /** 服务器/MQTT 连不上时的兜底：保留当前播放，冷启动才加载本地缓存策略。 */
    private void fallbackToLocalPlan() {
        // 网络短暂波动不能重置正在播放的策略，否则会先黑屏/提示错误，随后又恢复。
        if (currentPlan != null) {
            Logs.w("transient bootstrap failure, keep current playback");
            return;
        }
        startStatusPolling();
        if ("待审核".equals(supplementalStatus) || "已禁用".equals(supplementalStatus)) return;
        JsonObject local = Plan.loadLocalPlan(cache.cacheDir());
        if (local != null) {
            Logs.i("offline fallback: use local cached plan");
            hideStatusLayer();
            Plan cachedPlan = Plan.parse(local);
            applyPlan(cachedPlan, true);
            setStatus("离线播放");
            tvTitle.setText(cachedPlan.name.isEmpty() ? "离线播放中" : cachedPlan.name);
        } else {
            // 无任何本地缓存：显示占位说明，而不是空白屏幕。
            showNoContent("暂无播放策略", "离线");
        }
    }

    /** 触摸唤出控制栏：只显示，不抢焦点，避免手动点击出现遥控选择态。 */
    private void showBarsForTouch() {
        showBars(BARS_AUTO_HIDE_TOUCH_MS, false);
    }

    /** 遥控 OK 唤出控制栏：显示并聚焦设置按钮。 */
    private void showBarsForRemote() {
        // Web/MQTT/物理 OK 唤出控制栏时进入遥控焦点态，按钮才会显示蓝色选中框。
        com.addispatcher.tv.core.RemoteFocusState.begin();
        showBars(BARS_AUTO_HIDE_REMOTE_MS, true);
    }

    private void showBars(long autoHideDelayMs, boolean focusSetting) {
        barsVisible = true;
        handler.removeCallbacks(autoHideBars);
        if (topBar != null) topBar.setVisibility(View.VISIBLE);
        if (bottomBar != null) bottomBar.setVisibility(View.VISIBLE);
        handler.postDelayed(autoHideBars, autoHideDelayMs);
        if (focusSetting && btnSetting != null) {
            requestFocusSafely(btnSetting);
        }
    }

    /** Web/MQTT 遥控 OK：控制栏隐藏时显示并聚焦；已显示时返回 false 交给 dispatcher 点击当前按钮。 */
    public boolean onRemoteOk() {
        if (!barsVisible) {
            showBarsForRemote();
            return true;
        }
        return false;
    }

    /** Web/MQTT 遥控方向键：广告页控制栏只有设置/清理缓存两个目标。 */
    public boolean onRemoteDirection(int direction) {
        if (!barsVisible) {
            // 遥控方向键首次唤出控制栏时，默认落到“设置”；触摸路径不调用这里。
            showBarsForRemote();
            return true;
        }
        View target = null;
        if (direction == View.FOCUS_LEFT) {
            target = btnClearCache.isFocused() ? btnSetting : null;
        } else if (direction == View.FOCUS_RIGHT) {
            target = btnSetting.isFocused() ? btnClearCache : null;
        } else if (direction == View.FOCUS_DOWN || direction == View.FOCUS_UP) {
            target = btnClearCache.isFocused() ? btnSetting : btnClearCache;
        }
        if (target == null && !btnSetting.isFocused() && !btnClearCache.isFocused()) {
            // 控制栏可见但触摸/Activity 切换清掉焦点时，方向键必须能恢复到首个目标。
            target = btnSetting;
        }
        if (target == null) return false;
        requestFocusSafely(target);
        return target.isFocused();
    }

    private static void requestFocusSafely(View v) {
        if (v == null) return;
        com.addispatcher.tv.core.RemoteFocusState.prepare(v);
        v.clearFocus();
        if (!v.requestFocus()) v.requestFocusFromTouch();
    }

    private void toggleBars() {
        if (barsVisible) {
            hideBars();
            return;
        }
        showBarsForTouch();
    }

    private void hideBars() {
        barsVisible = false;
        handler.removeCallbacks(autoHideBars);
        if (topBar != null) topBar.setVisibility(View.GONE);
        if (bottomBar != null) bottomBar.setVisibility(View.GONE);
        clearFocus();
    }

    /**
     * 应用新策略：
     * - 若已有正在播放的策略：继续播旧的，静默下载新素材，全部就绪后才切换（+ toast）。
     * - 若无播放中策略（冷启动）：下载后直接激活。
     * - 下载期间又来新策略：epoch 递增，旧下载结果被丢弃，只下载最新。
     */
    private void applyPlan(Plan plan, boolean fromCache) {
        // 新策略推送：递增 epoch，使旧的下载任务失效。
        final int epoch = downloadEpoch.incrementAndGet();
        final int[] loading = new int[]{0, 0};
        final java.util.Set<String> missing = new java.util.HashSet<>();
        for (Plan.Slot s : plan.slots) {
            if (!s.preload) continue;
            for (Plan.Item it : s.items) {
                if (!it.assetHash.isEmpty() && !cache.has(it.assetHash)) missing.add(it.assetHash);
            }
        }
        loading[1] = missing.size();
        final android.view.View loadingView = findLoadingProgressView();
        if (loadingView != null) {
            if (missing.isEmpty()) {
                loadingView.setVisibility(View.GONE);
            } else {
                updateLoadingProgress(loadingView, 0, missing.size());
            }
        }
        // 冷启动（无播放中策略）时显示加载提示。
        if (currentPlan == null) {
            tvTitle.setText("正在加载素材资源...");
            setStatus("加载中");
        }
        // 新策略总是静默加载：先收集待下载的 preload 素材。
        // 用独立下载线程：排队等名额可能阻塞很久，不能占用心跳/上报用的 executor。
        downloadExecutor.execute(() -> {
            // 先算出真正缺失的素材；全都已缓存时无需排队占名额。
            boolean needDownload = false;
            for (Plan.Slot s : plan.slots) {
                if (!s.preload) continue;
                for (Plan.Item it : s.items) {
                    if (!it.assetHash.isEmpty() && !cache.has(it.assetHash)) {
                        needDownload = true;
                        break;
                    }
                }
                if (needDownload) break;
            }
            // 下载排队：同一时刻只有 N 台设备下载（默认 1 = 严格串行，一台下完再下一台）。
            boolean slotAcquired = false;
            if (needDownload) {
                try {
                    cache.acquireSlot(sn, () -> downloadEpoch.get() != epoch);
                    slotAcquired = true;
                } catch (Exception e) {
                    Logs.e("acquire download slot failed", e);
                    String msg = e.getMessage() == null ? "" : e.getMessage();
                    // 策略已切换：放弃本次。
                    if (downloadEpoch.get() != epoch) return;
                    // 设备被禁用/未审核：不激活策略。
                    if (msg.contains("not allowed")) return;
                    // 其他异常（后端暂不可用）：继续尝试下载，失败由单素材重试兜底。
                }
            }
            try {
                // 逐一下载 preload=true 的缺失素材；每次下载前检查 epoch 是否仍是最新。
                for (Plan.Slot s : plan.slots) {
                    if (!s.preload) continue;
                    for (Plan.Item it : s.items) {
                        if (it.assetHash.isEmpty() || cache.has(it.assetHash)) continue;
                        // 下载期间有新策略进来 → 放弃当前下载。
                        if (downloadEpoch.get() != epoch) {
                            Logs.i("abandon stale plan download");
                            return;
                        }
                        // 每下完一个素材续期一次名额（防止大文件下载期间 lease 超时被回收）。
                        if (slotAcquired) {
                            try {
                                cache.acquireSlot(sn, () -> downloadEpoch.get() != epoch, true);
                            } catch (Exception ignored) {}
                        }
                        // 单个素材失败重试一次（断点续传，第二次会从断点继续）。
                        for (int attempt = 1; attempt <= 2; attempt++) {
                            try {
                                cache.download(sn, Config.baseUrl, it.assetHash, pct -> {
                                    // 进度回调在读流线程里同步执行：只更新内存，绝不在这里发 HTTP。
                                    // 否则一次慢请求会把下载卡住（还占着全局下载名额，其他设备一起排队）。
                                    cache.setProgress(it.assetHash, pct);
                                    reportCacheProgressThrottled();
                                });
                                cache.clearProgress(it.assetHash);
                                Reporter.assetDownload(sn, it.assetHash, true, slotDesc(s), "");
                                // 单个素材下载完成即上报，后台可实时看到缓存进度推进。
                                reportCacheNow();
                                loading[0]++;
                                updateLoadingProgressOnUi(epoch, loadingView, loading[0], loading[1]);
                                break;
                            } catch (Exception e) {
                                cache.clearProgress(it.assetHash);
                                Logs.e("predownload failed " + it.assetHash + " attempt=" + attempt, e);
                                if (attempt == 2) {
                                    Reporter.assetDownload(sn, it.assetHash, false, slotDesc(s), e.getMessage());
                                    reportCacheNow();
                                    loading[0]++;
                                    updateLoadingProgressOnUi(epoch, loadingView, loading[0], loading[1]);
                                } else {
                                    try { Thread.sleep(3000); } catch (InterruptedException ie) {
                                        Thread.currentThread().interrupt();
                                        return;
                                    }
                                }
                            }
                        }
                    }
                }
            } finally {
                // 释放名额，放行下一台排队设备（无论成功、失败还是被新策略打断）。
                if (slotAcquired) cache.releaseSlot(sn);
            }
            // 若下载期间被新策略取代，放弃切换。
            if (downloadEpoch.get() != epoch) return;
            // 下载完成 → 切换到新策略。
            handler.post(() -> {
                if (downloadEpoch.get() == epoch) activatePlan(plan, fromCache);
            });
        });
    }

    /** 策略资源加载进度：只显示“资源加载中 x/y”，不暴露素材详情。 */
    private android.view.View findLoadingProgressView() {
        return findViewById(R.id.tv_loading_progress);
    }

    private void updateLoadingProgressOnUi(final int epoch, final android.view.View view,
                                            final int done, final int total) {
        handler.post(() -> {
            if (downloadEpoch.get() != epoch || view == null) return;
            updateLoadingProgress(view, done, total);
        });
    }

    private void updateLoadingProgress(android.view.View view, int done, int total) {
        if (!(view instanceof android.widget.TextView)) return;
        ((android.widget.TextView) view).setText("资源加载中 " + done + "/" + total);
        view.setVisibility(View.VISIBLE);
    }

    private void hideLoadingProgress() {
        android.view.View view = findLoadingProgressView();
        if (view != null) view.setVisibility(View.GONE);
    }

    /** 真正激活策略（切换播放），此时素材已就绪。 */
    private void activatePlan(Plan plan, boolean fromCache) {
        handler.removeCallbacks(nextRunnable);
        // 新策略切换：释放旧视频句柄。
        player.releaseAll();
        hideStatusLayer();
        currentPlan = plan;
        currentSlot = null;
        resetSlotPlayback();
        activeSlotKey = "";
        protectedHashes.clear();
        protectedHashes.addAll(plan.assetHashes());
        Plan.saveLocalHash(cache.cacheDir(), plan.planHash);
        tvTitle.setText(plan.name.isEmpty() ? "播放中" : plan.name);
        // 策略已激活，状态从「加载中」切回「在线」。
        hideStatusLayer();
        setStatus("在线");
        hideLoadingProgress();
        // 策略激活后上报缓存清单，后台可看到这台设备已缓存哪些素材。
        reportCacheState();
        // 生成策略排期详情（多行完整展示，不截断）。
        DebugStatus.planName = plan.name;
        DebugStatus.planHash = plan.planHash;
        DebugStatus.planDetail = buildPlanDetail(plan);
        // 提示新策略切换。
        if (planSwitchedByPush) {
            Toast.makeText(this, "新策略已切换", Toast.LENGTH_SHORT).show();
            planSwitchedByPush = false;
        }
        // 预热所有网页素材（后台渲染，切换时直接展示）。
        for (Plan.Slot s : plan.slots) {
            for (Plan.Item it : s.items) {
                if (it.type == 3) {
                    player.prewarmWeb(it);
                }
            }
        }
        // 直接切换到当前命中 slot（素材已就绪，不需再下载）。
        switchToActiveSlot();
    }

    private void resetSlotPlayback() {
        readySlot = null;
        currentIndex = -1;
        itemDownloadPending = false;
        deferredItemFile = null;
        handler.removeCallbacks(nextRunnable);
    }

    /** 找到当前时间命中的 slot，命中变化时切换播放。 */
    private void switchToActiveSlot() {
        if (currentPlan == null) return;
        Plan.Slot active = findActiveSlot(currentPlan);
        if (active == null) {
            // 无命中时段（策略存在，但当前时间不在任何生效时段内）：
            // 同样视为「没有广告可播」，停播并显示占位，而不是留一块黑屏。
            tvTitle.setText(currentPlan.name.isEmpty() ? "无生效时段" : currentPlan.name);
            player.stopCurrent();
            currentSlot = null;
            resetSlotPlayback();
            activeSlotKey = "";
            showNoContent("暂无播放策略", "在线");
            return;
        }
        if (active.items == null || active.items.isEmpty()) {
            // 命中时段但没配素材：同上，按无广告处理。
            player.stopCurrent();
            currentSlot = null;
            resetSlotPlayback();
            activeSlotKey = "";
            showNoContent("暂无播放策略", "在线");
            return;
        }
        hideStatusLayer();
        String key = slotDesc(active);
        if (key.equals(activeSlotKey) && currentSlot != null) {
            return; // 未变化
        }
        // 命中变化：切换。
        activeSlotKey = key;
        currentSlot = active;
        resetSlotPlayback();
        // 顶部栏只显示策略名，时段详情在设置页查看。
        tvTitle.setText(currentPlan.name.isEmpty() ? "播放中" : currentPlan.name);
        Reporter.slotActivate(sn, key, active.startTime, active.endTime);
        // 素材已在 applyPlan 阶段预下载完成，这里直接播放（个别 preload=false 的到点补下）。
        downloadExecutor.execute(() -> {
            // 到点补下同样走排队，避免所有设备在时段开始时一起抢带宽。
            boolean needDownload = false;
            for (Plan.Item it : active.items) {
                if (!it.assetHash.isEmpty() && !cache.has(it.assetHash)) {
                    needDownload = true;
                    break;
                }
            }
            boolean slotAcquired = false;
            if (needDownload) {
                try {
                    cache.acquireSlot(sn, () -> currentSlot != active);
                    slotAcquired = true;
                } catch (Exception e) {
                    Logs.e("acquire download slot failed (slot)", e);
                }
            }
            try {
                for (Plan.Item it : active.items) {
                    if (it.assetHash.isEmpty() || cache.has(it.assetHash)) continue;
                    if (currentSlot != active) return;
                    try {
                        cache.download(sn, Config.baseUrl, it.assetHash);
                        Reporter.assetDownload(sn, it.assetHash, true, slotDesc(active), "");
                    } catch (Exception e) {
                        Logs.e("lazy download failed " + it.assetHash, e);
                        Reporter.assetDownload(sn, it.assetHash, false, slotDesc(active), e.getMessage());
                    }
                }
            } finally {
                if (slotAcquired) cache.releaseSlot(sn);
            }
            // 下载完成时若播放页在后台，保留「可首播」状态，onResume 会继续。
            handler.post(() -> {
                if (currentSlot != active) return;
                readySlot = active;
                if (currentIndex < 0) next();
            });
        });
    }

    private void next() {
        // 后台只保活 MQTT，不推进播放队列。
        if (!playbackActive || itemDownloadPending) return;
        // 先清掉所有待执行的自动切换，避免「视频播完」和「展示时长到点」各触发一次，连跳两条。
        handler.removeCallbacks(nextRunnable);
        if (currentPlan == null || currentSlot == null || currentSlot.items.isEmpty()) return;
        final Plan.Slot playingSlot = currentSlot;
        final int selectedIndex = (currentIndex + 1) % playingSlot.items.size();
        currentIndex = selectedIndex;
        final Plan.Item item = playingSlot.items.get(selectedIndex);
        // 即将展示素材：收起状态占位层。
        hideStatusLayer();

        if (item.type == 3) {
            playScheduledItem(item, null, currentSlot);
            progress.setVisibility(View.GONE);
            scheduleNext(item);
            return;
        }
        File f = cache.fileFor(item.assetHash);
        if (!f.exists()) {
            // 缺失则尝试下载（同样排队，避免多设备同时抢带宽），失败跳过。
            itemDownloadPending = true;
            downloadExecutor.execute(() -> {
                boolean acquired = false;
                try {
                    cache.acquireSlot(sn, () -> currentSlot != playingSlot);
                    acquired = true;
                } catch (Exception e) {
                    Logs.e("acquire slot failed (next)", e);
                }
                if (currentSlot != playingSlot) {
                    if (acquired) cache.releaseSlot(sn);
                    return;
                }
                try {
                    cache.download(sn, Config.baseUrl, item.assetHash);
                    Reporter.assetDownload(sn, item.assetHash, true, slotDesc(playingSlot), "");
                    handler.post(() -> {
                        if (currentSlot != playingSlot || currentIndex != selectedIndex) return;
                        itemDownloadPending = false;
                        if (playbackActive) {
                            playScheduledItem(item, f, playingSlot);
                            scheduleNext(item);
                        } else {
                            deferredItemFile = f;
                        }
                    });
                } catch (Exception e) {
                    Logs.e("asset download failed " + item.assetHash, e);
                    Reporter.assetDownload(sn, item.assetHash, false, slotDesc(playingSlot), e.getMessage());
                    Reporter.playErrorEvent(sn, item.assetHash, e.getMessage());
                    handler.post(() -> {
                        if (currentSlot != playingSlot || currentIndex != selectedIndex) return;
                        itemDownloadPending = false;
                        if (playbackActive) handler.postDelayed(nextRunnable, 3000L);
                        else currentIndex = -1; // 回到播放页后重新尝试，不能停在空画面。
                    });
                } finally {
                    if (acquired) cache.releaseSlot(sn);
                }
            });
            return;
        }
        playScheduledItem(item, f, currentSlot);
        // 播放端不展示视频进度条，避免遮挡画面和频繁刷新导致资源浪费。
        progress.setVisibility(View.GONE);
        // 图片/视频都按展示时长调度下一个；duration<=0 表示不限时长（一直播到外部切换）。
        scheduleNext(item);
    }

    /** 统一播放入口：单素材永远循环且不触发自身切换动画。 */
    private void playScheduledItem(Plan.Item item, File file, Plan.Slot slot) {
        if (slot != null && slot.items != null && slot.items.size() == 1) {
            player.playSingleLoop(item, file, slot);
        } else {
            player.play(item, file, slot);
        }
    }

    private void scheduleNext(Plan.Item item) {
        if (!playbackActive) return;
        // 单素材策略只循环当前素材，不重新 play，也不触发素材切换动画。
        if (currentSlot != null && currentSlot.items != null && currentSlot.items.size() == 1) {
            return;
        }
        // duration <= 0 表示不限时长：不调度切换（视频/图片/网页一直循环，直到外部指令或时段切换）。
        if (item.duration <= 0) {
            return;
        }
        int delay = item.duration * 1000;
        // 视频时长上限保护：展示时长超过视频本身长度时，按视频长度切（循环播放除外）。
        handler.postDelayed(nextRunnable, delay);
    }

    /** 找到当前时间命中的 slot（日期规则 + 时间区间），无则返回 null。 */
    private Plan.Slot findActiveSlot(Plan plan) {
        java.util.Calendar now = java.util.Calendar.getInstance();
        int weekday = now.get(java.util.Calendar.DAY_OF_WEEK); // 1=周日 … 7=周六
        weekday = (weekday == 1) ? 7 : (weekday - 1);          // 转 1=周一 … 7=周日
        String today = String.format(java.util.Locale.US, "%04d-%02d-%02d",
                now.get(java.util.Calendar.YEAR),
                now.get(java.util.Calendar.MONTH) + 1,
                now.get(java.util.Calendar.DAY_OF_MONTH));
        String hhmm = String.format(java.util.Locale.US, "%02d:%02d",
                now.get(java.util.Calendar.HOUR_OF_DAY),
                now.get(java.util.Calendar.MINUTE));

        for (Plan.Slot s : plan.slots) {
            if (!s.enabled) continue;
            if (s.dateType == 0) {
                if (!s.weekdays.contains(weekday)) continue;
            } else {
                if (!today.equals(s.date)) continue;
            }
            // 时间区间（半开，end 边界不包含）。
            if (hhmm.compareTo(s.startTime) >= 0 && hhmm.compareTo(s.endTime) < 0) {
                return s;
            }
        }
        return null;
    }

    /** slot 的人类可读描述（用于日志/事件）。 */
    private String slotDesc(Plan.Slot s) {
        String datePart = s.dateType == 1 ? s.date : "每周" + s.weekdays.toString();
        return datePart + " " + s.startTime + "-" + s.endTime;
    }

    /** 构建策略排期详情（多行，每个 slot 一行，完整展示不截断）。 */
    private String buildPlanDetail(Plan plan) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < plan.slots.size(); i++) {
            Plan.Slot s = plan.slots.get(i);
            if (i > 0) sb.append("\n");
            sb.append("时段").append(i + 1).append(": ");
            if (s.dateType == 1) {
                sb.append(s.date);
            } else {
                sb.append("每周").append(weekdaysCn(s.weekdays));
            }
            sb.append(" ").append(s.startTime).append("-").append(s.endTime);
            sb.append(" (").append(s.items.size()).append("个素材");
            if (s.preload) sb.append(", 预加载");
            sb.append(")");
        }
        return sb.toString();
    }

    private String weekdaysCn(java.util.List<Integer> weekdays) {
        if (weekdays == null || weekdays.isEmpty()) return "[]";
        String[] names = {"", "一", "二", "三", "四", "五", "六", "日"};
        StringBuilder sb = new StringBuilder();
        for (Integer w : weekdays) {
            if (w >= 1 && w <= 7) sb.append(names[w]);
        }
        return sb.toString();
    }

    /** 启动时段轮询：每 30s 检查当前命中 slot 是否变化。 */
    private void startSlotScheduler() {
        handler.postDelayed(new Runnable() {
            @Override public void run() {
                switchToActiveSlot();
                handler.postDelayed(this, 30 * 1000);
            }
        }, 30 * 1000);
    }

    @Override
    public void onError(Plan.Item item, String error) {
        String message = error == null || error.isEmpty() ? "播放异常" : error;
        DebugStatus.lastError = message;
        Reporter.playErrorEvent(sn, item == null ? "" : item.assetHash, message);
        // 播放失败切下一条前先移除已排队的定时切换，避免连跳两条。
        handler.removeCallbacks(nextRunnable);
        handler.post(nextRunnable);
    }

    @Override
    public void onVideoDurationReached(Plan.Item item) {
        // 视频自然播完：切下一个素材（即使配置了循环也打断）。
        // 这里必须先撤销 scheduleNext 排的定时任务，否则两者各推一次，会直接跳过下一个素材。
        handler.removeCallbacks(nextRunnable);
        handler.post(nextRunnable);
    }

    // ---- MQTT 回调 ----

    @Override
    public void onCommand(String type, JsonObject payload) {
        onCommand(type, payload, "");
    }

    @Override
    public void onCommand(String type, JsonObject payload, String msgID) {
        handler.post(() -> {
            switch (type) {
                case "disabled":
                    // 设备被禁用/移出管理：立即停止播放，清空本地策略，不再展示素材。
                    onDeviceDisabled();
                    break;
                case "approved":
                    // 设备已被管理员审核通过：立即重新 bootstrap 拉取策略。
                    Toast.makeText(this, "设备已审核通过，正在加载策略...", Toast.LENGTH_SHORT).show();
                    bootstrap();
                    break;
                case "plan_switch":
                case "plan_notify":
                    // 后台推送新策略时，若用户正在设置页，立即返回播放页。
                    com.addispatcher.tv.core.ReturnToPlayerSignal.request();
                    // 标记为推送切换，激活时 toast 提示。
                    planSwitchedByPush = true;
                    executor.execute(() -> {
                        String resp;
                        try {
                            resp = com.addispatcher.tv.core.HttpClient.get(Config.baseUrl + "/api/device/plan", sn);
                            JsonObject p = Api.readPlanResponse(resp);
                            handler.post(() -> acceptPlanReply(p, false));
                            if (msgID != null && !msgID.isEmpty()) {
                                MqttService planSvc = MqttService.instanceForAck();
                                if (planSvc != null) planSvc.ack(msgID, "plan_switch", true, "");
                            }
                        } catch (Exception e) {
                            if (msgID != null && !msgID.isEmpty()) {
                                com.addispatcher.tv.mqtt.MqttService planSvc = com.addispatcher.tv.mqtt.MqttService.instanceForAck();
                                if (planSvc != null) planSvc.ack(msgID, "plan_switch", false, e.getMessage() == null ? "拉取策略失败" : e.getMessage());
                            }
                            Logs.e("plan switch failed", e);
                        }
                    });
                    break;
                case "device_name": {
                    String newName = payload.has("name") && !payload.get("name").isJsonNull()
                            ? payload.get("name").getAsString() : "";
                    Config.saveCloudDeviceName(this, newName);
                    refreshDeviceNameDisplay();
                    Toast.makeText(this, "设备名称已更新", Toast.LENGTH_SHORT).show();
                    com.addispatcher.tv.mqtt.MqttService nameSvc = com.addispatcher.tv.mqtt.MqttService.instanceForAck();
                    if (nameSvc != null) nameSvc.ack(msgID, "device_name", true, "");
                    break;
                }
                case "volume": {
                    int vol;
                    if (payload.has("volume_delta") && !payload.get("volume_delta").isJsonNull()) {
                        // 相对调节：基于设备当前音量（首次使用按系统媒体音量推算）。
                        int delta = payload.get("volume_delta").getAsInt();
                        int base = Config.deviceVolume;
                        if (base < 0) {
                            base = 50;
                            try {
                                android.media.AudioManager am = (android.media.AudioManager) getSystemService(AUDIO_SERVICE);
                                if (am != null) {
                                    int max = am.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC);
                                    int cur = am.getStreamVolume(android.media.AudioManager.STREAM_MUSIC);
                                    if (max > 0) base = Math.round(cur * 100f / max);
                                }
                            } catch (Exception ignored) {}
                        }
                        vol = Math.max(0, Math.min(100, base + delta));
                    } else {
                        vol = payload.has("volume") ? payload.get("volume").getAsInt() : 50;
                    }
                    boolean muted = payload.has("muted") && payload.get("muted").getAsBoolean();
                    if (!payload.has("muted") && vol > 0 && Config.deviceMuted) {
                        // 加减音量时自动取消静音，避免「音量变了但仍无声」。
                        Config.deviceMuted = false;
                    }
                    // 同时调整系统媒体音量 + 播放器音量，并持久化（重启后依然生效）。
                    player.setDeviceVolume(vol, muted);
                    Toast.makeText(this, muted ? "已静音" : ("音量 " + vol), Toast.LENGTH_SHORT).show();
                    com.addispatcher.tv.mqtt.MqttService volumeSvc = com.addispatcher.tv.mqtt.MqttService.instanceForAck();
                    if (volumeSvc != null) volumeSvc.ack(msgID, "volume", true, "");
                    break;
                }
                case "input_text": {
                    // 后台遥控文字输入：写入当前网页素材的输入框并提交。
                    String text = payload.has("text") && !payload.get("text").isJsonNull()
                            ? payload.get("text").getAsString() : "";
                    if (!text.isEmpty()) {
                        player.injectWebText(text);
                        Toast.makeText(this, "已输入文字", Toast.LENGTH_SHORT).show();
                    }
                    com.addispatcher.tv.mqtt.MqttService svc = com.addispatcher.tv.mqtt.MqttService.instanceForAck();
                    if (svc != null) svc.ack(msgID, "input_text", true, "");
                    break;
                }
                case "scale_mode": {
                    // 显示模式指令：scale_config 为结构化配置，reset 清除设备级覆盖。
                    boolean reset = payload.has("reset") && payload.get("reset").getAsBoolean();
                    com.addispatcher.tv.core.ScaleConfig cfg = null;
                    if (payload.has("scale_config") && payload.get("scale_config").isJsonObject()) {
                        cfg = com.addispatcher.tv.core.ScaleConfig.from(payload.getAsJsonObject("scale_config"));
                    }
                    if (reset) {
                        Config.clearScaleConfig(this);
                        replayCurrentItem();
                        Toast.makeText(this, "显示模式已恢复默认", Toast.LENGTH_SHORT).show();
                    } else if (cfg != null) {
                        Config.saveScaleConfig(this, cfg);
                        player.setScaleConfig(cfg);
                        Toast.makeText(this, "显示模式已更新", Toast.LENGTH_SHORT).show();
                    }
                    reportStatus();
                    com.addispatcher.tv.mqtt.MqttService svc = com.addispatcher.tv.mqtt.MqttService.instanceForAck();
                    if (svc != null) svc.ack(msgID, "scale_mode", true, "");
                    break;
                }
                case "rotation": {
                    // 旋转指令与 volume 同模型：设备级覆盖，reset 后恢复素材/系统默认。
                    boolean reset = payload.has("reset") && payload.get("reset").getAsBoolean();
                    if (reset) {
                        Config.clearDeviceRotation(this);
                        replayCurrentItem();
                        Toast.makeText(this, "旋转方向已恢复默认", Toast.LENGTH_SHORT).show();
                    } else {
                        int rotation = payload.has("rotation") && !payload.get("rotation").isJsonNull()
                                ? payload.get("rotation").getAsInt() : -1;
                        rotation = Config.normalizeRotation(rotation, -1);
                        if (rotation >= 0) {
                            Config.saveDeviceRotation(this, rotation);
                            applyCurrentRotationToUi();
                            replayCurrentItem();
                            Toast.makeText(this, "旋转方向已设为 " + rotation + "°", Toast.LENGTH_SHORT).show();
                        }
                    }
                    reportStatus();
                    com.addispatcher.tv.mqtt.MqttService svc = com.addispatcher.tv.mqtt.MqttService.instanceForAck();
                    if (svc != null) svc.ack(msgID, "rotation", true, "");
                    break;
                }
                case "transition": {
                    // 素材切换过渡动画指令：mode 预设 + duration 毫秒；reset 恢复默认。
                    boolean reset = payload.has("reset") && payload.get("reset").getAsBoolean();
                    if (reset) {
                        com.addispatcher.tv.core.Config.clearTransition(this);
                        Toast.makeText(this, "切换动画已恢复默认", Toast.LENGTH_SHORT).show();
                    } else {
                        String mode = payload.has("mode") && !payload.get("mode").isJsonNull()
                                ? payload.get("mode").getAsString() : "";
                        int dur = payload.has("duration") && !payload.get("duration").isJsonNull()
                                ? payload.get("duration").getAsInt() : 0;
                        if (!com.addispatcher.tv.core.Transition.isValid(mode)) {
                            com.addispatcher.tv.mqtt.MqttService trSvc = com.addispatcher.tv.mqtt.MqttService.instanceForAck();
                            if (trSvc != null) trSvc.ack(msgID, "transition", false, "invalid mode: " + mode);
                            Toast.makeText(this, "切换动画指令无效", Toast.LENGTH_SHORT).show();
                            break;
                        }
                        com.addispatcher.tv.core.Config.saveTransition(this, mode, dur);
                        Toast.makeText(this, "切换动画已设为 " + mode, Toast.LENGTH_SHORT).show();
                    }
                    reportStatus();
                    com.addispatcher.tv.mqtt.MqttService svc = com.addispatcher.tv.mqtt.MqttService.instanceForAck();
                    if (svc != null) svc.ack(msgID, "transition", true, "");
                    break;
                }
                case "clear_log": {
                    boolean ok = com.addispatcher.tv.core.Logs.clearLogs();
                    com.addispatcher.tv.core.Logs.i("logs cleared by admin command");
                    Toast.makeText(this, ok ? "运行日志已清除" : "运行日志清除失败", Toast.LENGTH_SHORT).show();
                    com.addispatcher.tv.mqtt.MqttService logSvc = com.addispatcher.tv.mqtt.MqttService.instanceForAck();
                    if (logSvc != null) logSvc.ack(msgID, "clear_log", ok, ok ? "" : "clear logs failed");
                    break;
                }
                case "upload_log": {
                    uploadRuntimeLogs(msgID);
                    break;
                }
                case "reboot":
                    reboot();
                    com.addispatcher.tv.mqtt.MqttService rebootSvc = com.addispatcher.tv.mqtt.MqttService.instanceForAck();
                    if (rebootSvc != null) rebootSvc.ack(msgID, "reboot", true, "");
                    break;
                case "clear_cache":
                    clearCache();
                    com.addispatcher.tv.mqtt.MqttService cacheSvc = com.addispatcher.tv.mqtt.MqttService.instanceForAck();
                    if (cacheSvc != null) cacheSvc.ack(msgID, "clear_cache", true, "");
                    break;
                case "report_now":
                    reportFullStatus(msgID);
                    break;
                case "check_version":
                    checkVersion();
                    com.addispatcher.tv.mqtt.MqttService versionSvc = com.addispatcher.tv.mqtt.MqttService.instanceForAck();
                    if (versionSvc != null) versionSvc.ack(msgID, "check_version", true, "");
                    break;
            }
        });
    }

    @Override
    public void onPlanNotify(String planHash) {
        // 与 plan_switch 相同处理：拉取新策略。
        onCommand("plan_switch", new JsonObject());
    }

    private void clearCache() {
        // 记录清理前的缓存，作为「已清理」上报给后端。
        java.util.List<String> before = cache.cachedHashes();
        CacheManager.CleanResult r = cache.clearAll(protectedHashes);
        Reporter.cacheCleanEvent(sn, r.count, r.freed, r.failed.toString());
        Toast.makeText(this, "已清理 " + r.count + " 个文件", Toast.LENGTH_SHORT).show();
        // 上报最新缓存清单：清理前有、清理后无的素材标记为「已清理」。
        final java.util.List<String> remaining = cache.cachedHashes();
        java.util.Set<String> remainSet = new java.util.HashSet<>(remaining);
        java.util.List<String> cleared = new java.util.ArrayList<>();
        for (String h : before) if (!remainSet.contains(h)) cleared.add(h);
        executor.execute(() -> {
            try {
                // 清理后剩余清单必须带上文件大小，否则后端会把已有大小当成「未上报」。
                Reporter.reportCache(sn, remaining, cleared, cache.downloadingProgress(), cache.cachedSizes());
            } catch (Exception e) {
                Logs.e("report cache state failed", e);
            }
        });
    }

    /** 上报本地缓存清单：已缓存 + 本次清理的素材（带文件大小，便于后台展示）。 */
    private void reportCacheState() {
        executor.execute(() -> {
            try {
                Reporter.reportCache(sn, cache.cachedHashes(), null, cache.downloadingProgress(), cache.cachedSizes());
            } catch (Exception e) {
                Logs.e("report cache state failed", e);
            }
        });
    }

    // ---- 下载进度上报节流 ----
    // 进度回调在 OkHttp 读流线程里同步触发；发出 HTTP 会直接卡住下载，进而拖住全局下载名额。
    // 这里只置脏标记，由上报线程按最小间隔合并发送。
    private static final long CACHE_REPORT_MIN_INTERVAL_MS = 2000L;
    private volatile long lastCacheReportAt = 0L;
    private volatile boolean cacheReportPending = false;

    /** 进度变化：最多每 2 秒真正上报一次，避免频繁请求拖慢下载。 */
    private void reportCacheProgressThrottled() {
        long now = android.os.SystemClock.elapsedRealtime();
        if (now - lastCacheReportAt < CACHE_REPORT_MIN_INTERVAL_MS) {
            // 被节流丢弃的那次不能丢结果：安排一次延迟补发，保证最后一个进度也能上屏。
            if (!cacheReportPending) {
                cacheReportPending = true;
                handler.postDelayed(this::flushPendingCacheReport, CACHE_REPORT_MIN_INTERVAL_MS);
            }
            return;
        }
        lastCacheReportAt = now;
        cacheReportPending = false;
        reportCacheState();
    }

    /** 补发被节流合并掉的最后一次进度。 */
    private void flushPendingCacheReport() {
        if (!cacheReportPending) return;
        cacheReportPending = false;
        lastCacheReportAt = android.os.SystemClock.elapsedRealtime();
        reportCacheState();
    }

    /** 关键节点（单素材下载完成/失败）立即上报，不受节流限制。 */
    private void reportCacheNow() {
        lastCacheReportAt = android.os.SystemClock.elapsedRealtime();
        cacheReportPending = false;
        reportCacheState();
    }

    /** 打包并上传本地运行日志，回执由 MQTT 发送。 */
    private void uploadRuntimeLogs(final String msgID) {
        executor.execute(() -> {
            com.addispatcher.tv.mqtt.MqttService svc = com.addispatcher.tv.mqtt.MqttService.instanceForAck();
            File zip = com.addispatcher.tv.core.Logs.zipLogs(getCacheDir(), sn);
            if (zip == null || !zip.exists()) {
                if (svc != null) svc.ack(msgID, "upload_log", false, "no logs");
                return;
            }
            try {
                byte[] data = readAllBytesCompat(zip);
                com.addispatcher.tv.core.HttpClient.postBytes(
                        Config.baseUrl + "/api/device/report/log", sn, "application/zip", data);
                if (svc != null) svc.ack(msgID, "upload_log", true, "");
            } catch (Exception e) {
                Logs.e("upload runtime logs failed", e);
                if (svc != null) svc.ack(msgID, "upload_log", false,
                        e.getMessage() == null ? "upload failed" : e.getMessage());
            } finally {
                if (zip.exists()) zip.delete();
            }
        });
    }

    private static byte[] readAllBytesCompat(File f) throws java.io.IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        java.io.FileInputStream in = new java.io.FileInputStream(f);
        try {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return out.toByteArray();
        } finally {
            in.close();
        }
    }

    /** 将当前生效旋转应用到主界面整体内容层。 */
    private void applyCurrentRotationToUi() {
        int rotation = player == null ? Config.defaultRotation : player.effectiveRotation();
        com.addispatcher.tv.core.UiRotation.applySystemOrientation(this, rotation);
    }

    /** 统一刷新上报快照，心跳与 report_now 共用，避免完整上报拿到旧值。 */
    private void snapshotRuntimeStatus() {
        long cacheSize = cacheSize();
        long available = availableStorage();
        long total = totalStorage();
        String ip = localIp();
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        DebugStatus.cacheSize = cacheSize;
        DebugStatus.availableStorage = available;
        DebugStatus.totalStorage = total;
        DebugStatus.ip = ip;
        DebugStatus.networkType = com.addispatcher.tv.core.DeviceInfo.networkType(this);
        DebugStatus.screenWidth = dm.widthPixels;
        DebugStatus.screenHeight = dm.heightPixels;
        DebugStatus.screenDensity = dm.density;
        DebugStatus.planHash = currentPlan != null ? currentPlan.planHash : "";
        DebugStatus.planName = currentPlan != null ? currentPlan.name : "";
        DebugStatus.currentAssetHash = currentIndex >= 0 && currentSlot != null && !currentSlot.items.isEmpty()
                ? currentSlot.items.get(currentIndex).assetHash : "";
        DebugStatus.playProgress = currentIndex >= 0 ? currentIndex + 1 : 0;
        DebugStatus.playProgressTotal = currentSlot == null ? 0 : currentSlot.items.size();
        int positionMs = player != null && player.isPlayingVideo() ? player.currentPosition() : 0;
        int durationMs = player != null && player.isPlayingVideo() ? player.duration() : 0;
        DebugStatus.progress = positionMs;
        DebugStatus.progressPercent = durationMs > 0
                ? Math.max(0, Math.min(100, Math.round(positionMs * 100f / durationMs))) : 0;
        DebugStatus.lastHeartbeatMs = System.currentTimeMillis();
    }

    private void reportFullStatus(final String msgID) {
        executor.execute(() -> {
            try {
                snapshotRuntimeStatus();
                MqttService service = MqttService.instanceForAck();
                if (service == null || !service.isConnectedForAck()) {
                    Logs.w("report_now ack skipped: mqtt disconnected");
                }
                if (Reporter.reportFullStatus(sn, msgID)) {
                    if (service != null) service.ack(msgID, "report_now", true, "");
                } else {
                    if (service != null) service.ack(msgID, "report_now", false, "status upload failed");
                }
            } catch (Exception e) {
                MqttService service = MqttService.instanceForAck();
                if (service != null) service.ack(msgID, "report_now", false, e.getMessage() == null ? "unknown error" : e.getMessage());
                Logs.e("report full status failed", e);
            }
        });
    }

    private void reportStatus() {
        executor.execute(() -> {
            snapshotRuntimeStatus();
            long cacheSize = DebugStatus.cacheSize;
            long available = DebugStatus.availableStorage;
            long total = DebugStatus.totalStorage;
            String ip = DebugStatus.ip;
            String androidVer = android.os.Build.VERSION.RELEASE;
            int screenW = DebugStatus.screenWidth;
            int screenH = DebugStatus.screenHeight;
            float density = DebugStatus.screenDensity;
            Reporter.heartbeat(sn, true, currentPlan != null ? currentPlan.planHash : "",
                    currentIndex >= 0 && currentSlot != null && !currentSlot.items.isEmpty() ? currentSlot.items.get(currentIndex).assetHash : "",
                    player != null && player.isPlayingVideo() ? player.currentPosition() : 0,
                    cacheSize, available, com.addispatcher.tv.BuildConfig.VERSION_NAME, androidVer, ip, total, screenW, screenH, density);
        });
    }

    /** 获取本机 WiFi IP 地址。 */
    private String localIp() {
        // 优先 WiFi。
        try {
            android.net.wifi.WifiManager wm = (android.net.wifi.WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
            int ipInt = wm.getConnectionInfo().getIpAddress();
            if (ipInt != 0) {
                return String.format(java.util.Locale.US, "%d.%d.%d.%d",
                        (ipInt & 0xff), (ipInt >> 8 & 0xff), (ipInt >> 16 & 0xff), (ipInt >> 24 & 0xff));
            }
        } catch (Exception ignored) {}
        // 回退：遍历所有网络接口（兼容以太网有线连接）。
        try {
            java.util.Enumeration<java.net.NetworkInterface> nis = java.net.NetworkInterface.getNetworkInterfaces();
            while (nis.hasMoreElements()) {
                java.net.NetworkInterface ni = nis.nextElement();
                if (ni.isLoopback() || !ni.isUp()) continue;
                java.util.Enumeration<java.net.InetAddress> addrs = ni.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    java.net.InetAddress addr = addrs.nextElement();
                    if (addr.isLoopbackAddress()) continue;
                    if (addr instanceof java.net.Inet4Address) {
                        String ip = addr.getHostAddress();
                        // 跳过链路本地 169.254 地址。
                        if (ip != null && !ip.startsWith("169.254")) {
                            return ip;
                        }
                    }
                }
            }
        } catch (Exception ignored) {}
        return "";
    }

    private long totalStorage() {
        File dir = cache.cacheDir();
        try {
            android.os.StatFs sf = new android.os.StatFs(dir.getAbsolutePath());
            return sf.getTotalBytes();
        } catch (Exception e) {
            return 0;
        }
    }

    private void startHeartbeat() {
        HeartbeatScheduler.schedule(handler, heartbeatRunnable, Config.heartbeatIntervalMs);
    }

    /** 后台下发新心跳间隔后，取消旧定时任务并按新周期重排。 */
    private void rescheduleHeartbeat() {
        HeartbeatScheduler.reschedule(handler, heartbeatRunnable, Config.heartbeatIntervalMs);
    }

    /**
     * 配置轮询：每 60 秒拉一次 /api/device/config。
     *
     * 关键点：**不做「API 在线才轮询」的前置判断**。
     * 启动时 API 还没通、或中途后端短暂不可用都很常见，一旦用「在线」作为轮询前提，
     * 就会永远停在失败状态，只能靠重启 App 恢复。这里始终按固定周期重试：
     * - 请求失败：什么也不改，等下一轮（已加载的本地策略照常播放）。
     * - 请求成功：写回配置；MQTT 配置与当前连接一致时 MqttService 不会重连。
     */
    private static final long CONFIG_POLL_INTERVAL_MS = 60 * 1000L;

    private void startConfigPolling() {
        if (configPolling) return;
        configPolling = true;
        handler.postDelayed(new Runnable() {
            @Override public void run() {
                executor.execute(() -> {
                    try {
                        Api.BootstrapResult r;
                        if (Config.deviceSecret == null || Config.deviceSecret.isEmpty()) {
                            // 还没有密钥（首次安装 bootstrap 失败）：/api/device/config 需要签名，
                            // 此时必然 401。改走无需签名的 bootstrap 拿到密钥与配置。
                            r = Api.bootstrap(MainActivity.this, sn, Plan.loadLocalHash(cache.cacheDir()));
                        } else {
                            r = Api.pullConfig(sn);
                        }
                        if (r != null) {
                            DebugStatus.apiStatus = "已连接";
                            // updateConnectionStatus 摸 TextView，必须回主线程；
                            // 直接调用会抛 CalledFromWrongThreadException，配置轮询从此失效。
                            runOnUiThread(MainActivity.this::updateConnectionStatus);
                            DebugStatus.apiError = "";
                            DebugStatus.lastBootstrapMs = System.currentTimeMillis();
                            // 仅确认的授权状态才能停播，旧版配置回包缺少状态或网络失败不能误判。
                            handler.post(() -> {
                                startService(new Intent(MainActivity.this, MqttService.class));
                                MqttService.onConfigUpdated();
                                if (r.deviceStatus == 0) {
                                    pendingReview = true;
                                    stopPlaybackAndClearLocal();
                                    showNoContent("设备尚未通过审核", "待审核");
                                    startPendingPolling();
                                } else if (r.deviceStatus == 2 || r.deviceStatus == 3) {
                                    pendingReview = false;
                                    if (!"已禁用".equals(supplementalStatus)) onDeviceDisabled();
                                }
                            });
                        }
                    } catch (Exception e) {
                        // 后端暂不可用：保持现状，下一轮继续尝试。
                        Logs.w("config poll failed: " + e.getMessage());
                    } finally {
                        handler.postDelayed(this, CONFIG_POLL_INTERVAL_MS);
                    }
                });
            }
        }, CONFIG_POLL_INTERVAL_MS);
    }

    private void startCacheCleanScheduler() {
        handler.postDelayed(new Runnable() {
            @Override public void run() {
                executor.execute(() -> {
                    CacheManager.CleanResult r = cache.clean(protectedHashes);
                    if (r.count > 0) Reporter.cacheCleanEvent(sn, r.count, r.freed, r.failed.toString());
                });
                handler.postDelayed(this, Config.cleanCheckIntervalMs);
            }
        }, Config.cleanCheckIntervalMs);
    }

    private static final long LOG_CLEAN_INTERVAL_MS = 6L * 60 * 60 * 1000;

    /** 运行日志独立定时清理，与素材缓存清理完全分开。 */
    private void startLogCleanScheduler() {
        handler.postDelayed(new Runnable() {
            @Override public void run() {
                executor.execute(() -> {
                    int removed = com.addispatcher.tv.core.Logs.cleanupOldLogs();
                    if (removed > 0) Logs.i("cleaned " + removed + " old log files");
                });
                handler.postDelayed(this, LOG_CLEAN_INTERVAL_MS);
            }
        }, LOG_CLEAN_INTERVAL_MS);
    }

    private long cacheSize() {
        long total = 0;
        File[] files = cache.cacheDir().listFiles();
        if (files != null) for (File f : files) if (f.isFile()) total += f.length();
        return total;
    }

    private long availableStorage() {
        File dir = cache.cacheDir();
        try {
            android.os.StatFs sf = new android.os.StatFs(dir.getAbsolutePath());
            return sf.getAvailableBytes();
        } catch (Exception e) {
            return 0;
        }
    }

    private void setStatus(String s) {
        supplementalStatus = s == null ? "" : s;
        updateConnectionStatus();
    }

    /** 供 MQTT 服务状态回调刷新右上角状态。 */
    public void refreshConnectionStatus() {
        runOnUiThread(this::updateConnectionStatus);
    }

    /** 当前主界面实例；MQTT 服务不应持有 Activity 引用。 */
    public static MainActivity instanceForStatus() {
        return statusInstance;
    }

    /** For in-app MQTT remote commands only. */
    public static MainActivity instanceForRemote() {
        return statusInstance;
    }

    /** 右上角固定两行：API / MQTT 各自显示在线或离线；业务状态只作为内部标记。 */
    private void updateConnectionStatus() {
        if (tvApiStatus == null || tvMqttStatus == null) return;
        boolean apiOnline = "已连接".equals(DebugStatus.apiStatus);
        boolean mqttOnline = "已连接".equals(DebugStatus.mqttStatus);
        boolean mqttUnconfigured = "未配置 broker".equals(DebugStatus.mqttError);
        int onlineColor = Color.parseColor("#22C55E");
        int offlineColor = Color.parseColor("#EF4444");
        int idleColor = Color.parseColor("#9CA3AF");
        tvApiStatus.setText(StatusText.apiLine(apiOnline));
        tvApiStatus.setTextColor(apiOnline ? onlineColor : offlineColor);
        if (mqttUnconfigured && !mqttOnline) {
            tvMqttStatus.setText(StatusText.mqttUnconfigured());
            tvMqttStatus.setTextColor(idleColor);
        } else {
            tvMqttStatus.setText(StatusText.mqttLine(mqttOnline));
            tvMqttStatus.setTextColor(mqttOnline ? onlineColor : offlineColor);
        }
    }

    /** 当前素材按新的优先级重新应用显示配置（用于 reset 后立即生效）。 */
    private void replayCurrentItem() {
        if (currentSlot == null || currentIndex < 0 || currentIndex >= currentSlot.items.size()) return;
        Plan.Item item = currentSlot.items.get(currentIndex);
        if (item.type == 3) return;
        java.io.File f = cache.fileFor(item.assetHash);
        if (f != null && f.exists()) playScheduledItem(item, f, currentSlot);
    }

    private void reboot() {
        // 优先尝试重启设备（需要 root），失败则重启 App 自身。
        try {
            Process p = Runtime.getRuntime().exec(new String[]{"su", "-c", "reboot"});
            p.waitFor();
            // su 执行成功（exit 0），设备正在重启。
            return;
        } catch (Exception e) {
            Logs.w("device reboot failed (no root), fallback to app restart");
        }
        // 无 root：重启 App 自身。
        restartApp();
    }

    /** 重启 App：结束当前进程并拉起主界面。 */
    private void restartApp() {
        Toast.makeText(this, "正在重启应用...", Toast.LENGTH_SHORT).show();
        Intent intent = new Intent(this, MainActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        // 延迟重启，让 toast 显示出来。
        handler.postDelayed(() -> {
            startActivity(intent);
            android.os.Process.killProcess(android.os.Process.myPid());
        }, 800);
    }

    private final DpadHatKeyMapper dpadHat = new DpadHatKeyMapper();

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        int keyCode = event.getKeyCode();
        if (keyCode == KeyEvent.KEYCODE_DPAD_UP || keyCode == KeyEvent.KEYCODE_DPAD_DOWN
                || keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
            // 实体遥控器方向键：先进入遥控焦点态，背景按钮才会显示蓝色选中态。
            com.addispatcher.tv.core.RemoteFocusState.begin();
            if (!barsVisible) {
                // 控制栏隐藏时按方向键：与 OK 一致，唤出控制栏并聚焦，避免「按了没反应」。
                if (event.getAction() == KeyEvent.ACTION_DOWN) showBarsForRemote();
                return true;
            }
            int direction = keyCode == KeyEvent.KEYCODE_DPAD_UP ? View.FOCUS_UP
                    : keyCode == KeyEvent.KEYCODE_DPAD_DOWN ? View.FOCUS_DOWN
                    : keyCode == KeyEvent.KEYCODE_DPAD_LEFT ? View.FOCUS_LEFT : View.FOCUS_RIGHT;
            if (onRemoteDirection(direction)) return true;
        }
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            // MIUI / 遥控器 / 三键路径可能派发 DOWN 或 UP；统一在 DOWN 处理，UP 只吞掉避免重复。
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                handleBackPressed();
            }
            return true;
        }
        // 播放页 OK：显示控制栏并聚焦设置按钮；已显示时交给当前焦点按钮处理。
        if (event.getKeyCode() == KeyEvent.KEYCODE_DPAD_CENTER
                || event.getKeyCode() == KeyEvent.KEYCODE_ENTER) {
            if (!barsVisible) {
                if (event.getAction() == KeyEvent.ACTION_DOWN) showBarsForRemote();
                return true;
            }
        }
        return super.dispatchKeyEvent(event);
    }

    @Override
    public boolean dispatchGenericMotionEvent(android.view.MotionEvent event) {
        try {
            if ((event.getSource() & android.view.InputDevice.SOURCE_JOYSTICK) != 0
                    && event.getAction() == android.view.MotionEvent.ACTION_MOVE) {
                int keyCode = dpadHat.onAxis(
                        event.getAxisValue(android.view.MotionEvent.AXIS_HAT_X),
                        event.getAxisValue(android.view.MotionEvent.AXIS_HAT_Y));
                if (keyCode != 0) {
                    long now = android.os.SystemClock.uptimeMillis();
                    dispatchKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0));
                    dispatchKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0));
                    return true;
                }
            }
        } catch (Exception e) {
            Logs.e("generic motion D-pad failed", e);
        }
        return super.dispatchGenericMotionEvent(event);
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            return true;
        }
        // 方向键在 dispatchKeyEvent 已处理；OK 键不吞：控制栏显示时需要让焦点按钮收到 OK 触发点击。
        if (keyCode == KeyEvent.KEYCODE_DPAD_UP || keyCode == KeyEvent.KEYCODE_DPAD_DOWN
                || keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_MENU || keyCode == KeyEvent.KEYCODE_INFO) {
            openSettings();
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    public void onBackPressed() {
        handleBackPressed();
    }

    private void handleBackPressed() {
        handleBackPressed(true);
    }

    /** 物理遥控/触摸返回走 allowExit=true；MQTT 遥控返回只消费退出意图，不退出播放页。 */
    private void handleBackPressed(boolean allowExit) {
        // 控制栏显示时，第一次返回只隐藏控制栏；再次返回才进入退出确认。
        if (barsVisible) {
            hideBars();
            backExit.onResume();
            if (tvExitHint != null) tvExitHint.setVisibility(View.GONE);
            handler.removeCallbacks(hideExitHint);
            return;
        }
        long now = android.os.SystemClock.uptimeMillis();
        if (!backExit.onBackPressed(now)) return;
        // 网页素材优先处理返回键（回退网页历史）。
        if (player.handleBack()) return;
        if (backExit.consumeExit(allowExit)) {
            finish();
            return;
        }
        // 播放页（含正常播放 / 正在加载 / 无策略 / 待审核 / 离线兜底）统一走确认退出。
        String statusText = tvTitle != null && tvTitle.getText() != null ? tvTitle.getText().toString() : "";
        boolean inPlayerScreen = currentPlan != null || currentSlot != null
                || (statusLayer != null && statusLayer.getVisibility() == View.VISIBLE)
                || !statusText.isEmpty();
        if (inPlayerScreen) {
            showExitHint(allowExit);
            return;
        }
        if (allowExit) finish();
    }

    /** MQTT 遥控 BACK：连续两次返回后也不退出 MainActivity。 */
    public void handleRemoteBack() {
        handleBackPressed(false);
    }

    /** 显示返回退出确认提示；3 秒后自动消失，不影响播放。 */
    private void showExitHint() {
        showExitHint(true);
    }

    private void showExitHint(boolean allowRemoteExit) {
        handler.removeCallbacks(hideExitHint);
        if (tvExitHint != null) {
            tvExitHint.setText(allowRemoteExit ? "再次返回即可退出"
                    : "再次返回即可退出（遥控返回不会退出）");
            tvExitHint.setVisibility(View.VISIBLE);
        }
        handler.postDelayed(hideExitHint, 3000);
    }

    /** 清除当前焦点，避免焦点残留在隐藏控件上。 */
    private void clearFocus() {
        View current = getCurrentFocus();
        if (current != null) current.clearFocus();
        focusView = null;
    }

    @Override
    public void onConfigurationChanged(android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        handler.post(this::applyCurrentRotationToUi);
    }

    @Override
    protected void onPause() {
        super.onPause();
        com.addispatcher.tv.core.AppForegroundTracker.onActivityPaused(this);
        handler.removeCallbacks(hideExitHint);
        if (tvExitHint != null) {
            if (tvExitHint.isFocused()) clearFocus();
            tvExitHint.setVisibility(View.GONE);
        }
        playbackActive = false;
        handler.removeCallbacks(nextRunnable);
        player.pause();
    }

    @Override
    protected void onResume() {
        super.onResume();
        com.addispatcher.tv.core.AppForegroundTracker.onActivityResumed(this);
        playbackActive = true;
        // 屏幕预览：注册根 View（preview 可能早已 running，注册即生效）。
        com.addispatcher.tv.preview.PreviewController.onActivityResumed(this);
        backExit.onResume();
        applyCurrentRotationToUi();
        // 设置页返回时优先恢复已有素材；若 TextureView 已被 ROM 销毁，则无动画重建，避免黑屏。
        player.restoreAfterResume();
        if (currentSlot != null && !itemDownloadPending) {
            if (currentIndex < 0 && readySlot == currentSlot) {
                next();
            } else if (currentIndex >= 0 && currentIndex < currentSlot.items.size()) {
                Plan.Item item = currentSlot.items.get(currentIndex);
                if (deferredItemFile != null) {
                    File file = deferredItemFile;
                    deferredItemFile = null;
                    hideStatusLayer();
                    playScheduledItem(item, file, currentSlot);
                }
                scheduleNext(item);
            }
        }
        // 从权限页/后台返回时，确保保活服务都在运行（权限授予后自动恢复）。
        startService(new Intent(this, MqttService.class));
        startService(new Intent(this, com.addispatcher.tv.core.GuardService.class));
        // 设置页保存地址后返回，立即重新 bootstrap。
        if (com.addispatcher.tv.core.ReloadSignal.consumeBootstrap()) {
            Config.load(this);
            DebugStatus.baseUrl = Config.baseUrl;
            Logs.i("reload after base url change, baseUrl=" + Config.baseUrl);
            bootstrap();
        }
    }

    @Override
    protected void onDestroy() {
        mainAlive = false;
        synchronized (MainActivity.class) {
            if (statusInstance == this) statusInstance = null;
        }
        Api.setConfigListener(null);
        super.onDestroy();
        // 清掉所有定时任务（心跳 / 配置轮询 / 状态轮询 / 切素材 / 自动隐藏栏），
        // 避免 Activity 销毁后 handler 任务还在跑；重新拉起会由 onCreate 重新启动。
        handler.removeCallbacksAndMessages(null);
        player.releaseAll();
        executor.shutdownNow();
        downloadExecutor.shutdownNow();
    }
}
