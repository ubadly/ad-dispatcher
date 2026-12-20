package com.addispatcher.tv;

import android.app.Activity;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;

import com.addispatcher.tv.cache.CacheManager;
import com.addispatcher.tv.core.Config;
import com.addispatcher.tv.core.DebugStatus;
import com.addispatcher.tv.core.DpadHatKeyMapper;
import com.addispatcher.tv.core.Logs;
import com.addispatcher.tv.core.RemoteCommandAction;
import com.addispatcher.tv.core.SnGenerator;
import com.addispatcher.tv.update.UpdateStatusText;
import com.addispatcher.tv.update.Updater;

import java.io.File;
import com.addispatcher.tv.mqtt.MqttService;

/**
 * 设置页：后端地址配置、设备信息、连接状态、手动清理缓存、检查更新、自启指引。
 */
public class SettingsActivity extends Activity {
    public static final String EXTRA_ROTATION = "settings_rotation";
    private int launchRotation = -1;
    private static final int[] REMOTE_FOCUS_ORDER = {
            R.id.btn_retry_mqtt,
            R.id.btn_save_url,
            R.id.btn_manual_clean,
            R.id.btn_check_update,
            R.id.btn_boot_guide,
            R.id.btn_back
            // 输入框与项目主页链接不参与遥控焦点：仅触摸点击进入编辑态。
    };

    private static volatile SettingsActivity remoteInstance;

    private volatile boolean remoteResumed = false;
    private boolean shouldPickFocusOnNextKey = true; // 触摸后切遥控，首次方向键出焦点

    public static SettingsActivity instanceForRemote() {
        SettingsActivity a = remoteInstance;
        if (a == null || a.isFinishing() || a.isDestroyed() || !a.remoteResumed) return null;
        return a;
    }

    private CacheManager cache;
    private TextView tvSn;
    private TextView tvInfo;
    private TextView tvDebug;
    private TextView tvCacheSummary;
    private android.widget.LinearLayout cacheList;
    private android.widget.ScrollView rootScrollView;
    private EditText etBaseUrl;
    private TextView btnCheckUpdate;
    private String latestVersionName = "";
    private String latestChangelog = "";
    private boolean hasNewVersion = false;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private long lastInteractionMs = 0L;

    /** 每次遥控/触摸/按键操作都调用：重置设置页自动返回播放页的空闲计时。 */
    public void noteInteraction() {
        lastInteractionMs = android.os.SystemClock.elapsedRealtime();
    }

    private final Runnable idleReturnRunnable = new Runnable() {
        @Override public void run() {
            if (isFinishing() || isDestroyed() || !com.addispatcher.tv.core.AppForegroundTracker.isForeground()) {
                return;
            }
            long timeout = Config.settingsIdleReturnMs;
            // 弹窗（如更新下载）进行中不自动退出，避免打断下载/安装流程；
            // 持续把计时基线上移，弹窗关闭后重新计时。
            if (currentDialog != null && currentDialog.isShowing()) {
                noteInteraction();
                handler.postDelayed(this, 1000);
                return;
            }
            if (timeout > 0 && android.os.SystemClock.elapsedRealtime() - lastInteractionMs >= timeout) {
                Logs.i("settings idle timeout, return to player after " + (timeout / 1000) + "s");
                finish();
                return;
            }
            handler.postDelayed(this, 1000);
        }
    };

    private final Runnable refreshRunnable = new Runnable() {
        @Override public void run() {
            if (com.addispatcher.tv.core.ReturnToPlayerSignal.consume()) {
                Toast.makeText(SettingsActivity.this, "收到新策略，返回播放页", Toast.LENGTH_SHORT).show();
                finish();
                return;
            }
            refreshDebugInfo();
            refreshCacheInfo();
            handler.postDelayed(this, 1000);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        launchRotation = Config.normalizeRotation(
                getIntent().getIntExtra(EXTRA_ROTATION, -1), -1);
        // 在 super.onCreate 和首帧布局之前锁定方向，避免先按 manifest/sensor 方向绘制一帧再旋回目标方向。
        applySettingsRotation();
        super.onCreate(savedInstanceState);
        remoteInstance = this;
        setContentView(R.layout.activity_settings);
        adaptSettingsPanels();
        final View settingsRoot = findViewById(R.id.settings_scroll);
        if (settingsRoot != null) {
            settingsRoot.setOnTouchListener((v, event) -> {
                if (event.getAction() == android.view.MotionEvent.ACTION_DOWN) {
                    com.addispatcher.tv.core.RemoteFocusState.clearTouchFocus(settingsRoot);
                }
                return false;
            });
        }

        // 长亮。
        getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        cache = new CacheManager(this);
        tvSn = findViewById(R.id.tv_sn);
        tvInfo = findViewById(R.id.tv_info);
        tvDebug = findViewById(R.id.tv_debug);
        tvCacheSummary = findViewById(R.id.tv_cache_summary);
        cacheList = findViewById(R.id.cache_list);
        rootScrollView = findViewById(R.id.settings_scroll);
        rootScrollView.setSmoothScrollingEnabled(true);
        etBaseUrl = findViewById(R.id.et_base_url);
        btnCheckUpdate = findViewById(R.id.btn_check_update);

        // 禁止自动弹出输入法：打开设置页不弹键盘；输入框需点击后才进入编辑态。
        getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN);
        // 点击输入框进入编辑态（触摸和遥控确认都走这里）；焦点框由 setupInputFocusStyle 统一处理。
        etBaseUrl.setOnClickListener(v -> enterInputEditMode());

        String sn = SnGenerator.get(this);
        tvSn.setText("设备 SN: " + sn);
        String name = Config.cloudDeviceName == null || Config.cloudDeviceName.trim().isEmpty()
                ? com.addispatcher.tv.core.DeviceInfo.displayName(this)
                : Config.cloudDeviceName.trim();
        tvInfo.setText("设备名称: " + name + "\n型号: " + android.os.Build.MODEL + "\n系统: Android " + android.os.Build.VERSION.RELEASE
                + " (API " + android.os.Build.VERSION.SDK_INT + ")\n应用版本: "
                + com.addispatcher.tv.BuildConfig.VERSION_NAME + " (" + com.addispatcher.tv.BuildConfig.VERSION_CODE + ")");

        // 回显已保存的后端地址。
        etBaseUrl.setText(Config.savedBaseUrl(this));
        etBaseUrl.setInputType(android.text.InputType.TYPE_CLASS_TEXT);
        // 默认不可编辑：只有点击输入框（或遥控选中后按确认）才进入编辑态；光标移出后自动恢复。
        setInputEditable(false);
        setupInputFocusStyle(etBaseUrl);

        setupFocus(findViewById(R.id.btn_save_url));
        setupFocus(findViewById(R.id.btn_manual_clean));
        setupFocus(findViewById(R.id.btn_check_update));
        setupFocus(findViewById(R.id.btn_boot_guide));
        setupFocus(findViewById(R.id.btn_back));
        setupFocus(findViewById(R.id.btn_retry_mqtt));
        // 项目主页：普通文本超链，触摸可点，但不参与遥控焦点/选中态。
        findViewById(R.id.btn_project).setFocusable(false);

        // 允许物理/远程 DPAD 聚焦；触摸时由 root 的 clearTouchFocus 统一处理，不主动聚焦按钮。
        for (int id : REMOTE_FOCUS_ORDER) {
            View v = findViewById(id);
            if (v != null) {
                v.setFocusable(true);
            }
        }

        findViewById(R.id.btn_save_url).setOnClickListener(v -> {
            String url = etBaseUrl.getText().toString().trim();
            if (url.isEmpty() || !(url.startsWith("http://") || url.startsWith("https://"))) {
                Toast.makeText(this, "请输入合法的地址，如 http://192.168.1.100:8080", Toast.LENGTH_LONG).show();
                return;
            }
            if (com.addispatcher.tv.BuildConfig.REQUIRE_HTTPS && !url.startsWith("https://")) {
                Toast.makeText(this, "正式版本必须使用 HTTPS 地址", Toast.LENGTH_LONG).show();
                return;
            }
            Config.saveBaseUrl(this, url);
            DebugStatus.baseUrl = Config.baseUrl;
            Toast.makeText(this, "已保存，正在重连...", Toast.LENGTH_SHORT).show();
            // 触发立即重载：重启 MQTT 服务 + 主界面重新 bootstrap。
            reload();
        });
        findViewById(R.id.btn_manual_clean).setOnClickListener(v -> {
            CacheManager.CleanResult r = cache.clearAll(new java.util.HashSet<>());
            Updater.clearCache(SettingsActivity.this);
            Toast.makeText(this, "已清理 " + r.count + " 个文件，释放 " + (r.freed / 1024) + " KB", Toast.LENGTH_SHORT).show();
        });
        // 触摸只负责点击；不主动设焦点态、不留蓝色选中背景。
        View btnCheckUpdateView = findViewById(R.id.btn_check_update);
        setUpdateButtonTouchBehavior(btnCheckUpdateView);
        btnCheckUpdateView.setOnClickListener(v -> onUpdateButtonClicked());
        findViewById(R.id.btn_boot_guide).setOnClickListener(v ->
                Toast.makeText(this, getString(R.string.boot_start_guide), Toast.LENGTH_LONG).show());
        findViewById(R.id.btn_retry_mqtt).setOnClickListener(v -> {
            MqttService.reconnect();
            Toast.makeText(this, "已尝试重新连接 MQTT", Toast.LENGTH_SHORT).show();
        });
        findViewById(R.id.btn_back).setOnClickListener(v -> finish());
        findViewById(R.id.btn_project).setOnClickListener(v -> {
            try {
                android.content.Intent i = new android.content.Intent(android.content.Intent.ACTION_VIEW,
                        android.net.Uri.parse("https://github.com/ubadly/ad-dispatcher"));
                startActivity(i);
            } catch (Exception e) {
                Toast.makeText(this, "无法打开浏览器", Toast.LENGTH_SHORT).show();
            }
        });

        // 不设置默认焦点：用户手动滑动到哪里就停在哪里，焦点守卫已移除。
        noteInteraction();
        // 布局完成后把页面滚回顶部并清掉任何初始焦点（系统可能把初始焦点给输入框，
        // ScrollView 跟随滚动到底部区域——遥控首次方向键时按钮全部判定屏外，只滚不聚焦）。
        rootScrollView.post(() -> {
            rootScrollView.scrollTo(0, 0);
            View f = getCurrentFocus();
            if (f != null) f.clearFocus();
        });
        refreshDebugInfo();
        handler.postDelayed(refreshRunnable, 1000);
        handler.postDelayed(idleReturnRunnable, 1000);
        // 打开设置页静默检测一次：只更新入口状态，不弹窗。
        handler.postDelayed(() -> checkUpdate(false), 500);
    }

    /** 竖屏/窄屏设备使用单列面板；横屏电视保留双列信息布局。 */
    private void adaptSettingsPanels() {
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        boolean narrow = getResources().getConfiguration().orientation
                == android.content.res.Configuration.ORIENTATION_PORTRAIT
                || dm.widthPixels < dm.heightPixels;
        if (!narrow) return;
        int[] ids = {R.id.settings_info_panels, R.id.settings_config_panels};
        for (int id : ids) {
            android.widget.LinearLayout panels = findViewById(id);
            if (panels == null) continue;
            panels.setOrientation(android.widget.LinearLayout.VERTICAL);
            for (int i = 0; i < panels.getChildCount(); i++) {
                View child = panels.getChildAt(i);
                android.widget.LinearLayout.LayoutParams lp =
                        (android.widget.LinearLayout.LayoutParams) child.getLayoutParams();
                lp.width = android.view.ViewGroup.LayoutParams.MATCH_PARENT;
                lp.height = android.view.ViewGroup.LayoutParams.WRAP_CONTENT;
                lp.weight = 0f;
                lp.rightMargin = 0;
                lp.topMargin = i == 0 ? 0 : 16;
                child.setLayoutParams(lp);
            }
        }
    }

    /** 保存地址后立即重载：重连 MQTT + 重新 bootstrap。 */
    private void reload() {
        // 1. MQTT 服务强制重连。
        MqttService.reconnect();
        startService(new android.content.Intent(this, MqttService.class));
        // 2. 主界面重新 bootstrap（通过静态标志通知）。
        com.addispatcher.tv.core.ReloadSignal.requestBootstrap();
    }

    /** 更新入口状态。 */
    private void setUpdateState(UpdateStatusText.State st) {
        if (btnCheckUpdate != null) {
            btnCheckUpdate.setText(UpdateStatusText.label(st));
            btnCheckUpdate.setTag(st);
        }
    }

    private boolean checkingUpdate = false;
    private boolean pendingShowUpdateDialog = false;
    private long lastUpdateButtonActionMs = 0L;

    /** 更新入口点击：已发现新版时直接弹窗；检查中则记下待弹窗意图，避免重复请求。 */
    private void onUpdateButtonClicked() {
        if (currentDialog != null && currentDialog.isShowing()) return;
        long now = android.os.SystemClock.uptimeMillis();
        if (now - lastUpdateButtonActionMs < 400L) return;
        lastUpdateButtonActionMs = now;

        if (hasNewVersion || isUpdateStateHasNew()) {
            if (latestVersionName == null || latestVersionName.isEmpty()) {
                // 文案显示有新版但内容丢失：明确提示用户正在重新获取，避免看起来卡住。
                Toast.makeText(this, "更新内容缺失，正在重新获取…", Toast.LENGTH_SHORT).show();
                pendingShowUpdateDialog = true;
                if (!checkingUpdate) checkUpdate(false);
                return;
            }
            showUpdateDialog(latestVersionName, latestChangelog);
            return;
        }
        if (checkingUpdate) {
            pendingShowUpdateDialog = true;
            return;
        }
        checkUpdate(true);
    }

    private boolean isUpdateStateHasNew() {
        if (btnCheckUpdate == null) return false;
        Object tag = btnCheckUpdate.getTag();
        if (tag instanceof UpdateStatusText.State) {
            return UpdateStatusText.State.HAS_NEW.equals(tag);
        }
        return UpdateStatusText.label(UpdateStatusText.State.HAS_NEW).equals(btnCheckUpdate.getText().toString());
    }

    /** 检测更新。showProgress=true 时点击入口现场检测，发现新版直接弹窗。 */
    private void checkUpdate(final boolean showProgress) {
        checkingUpdate = true;
        if (btnCheckUpdate != null) btnCheckUpdate.setEnabled(true);
        setUpdateState(UpdateStatusText.State.CHECKING);
        Updater.check(this, SnGenerator.get(this), new Updater.Callback() {
            @Override
            public void onNewVersion(final String versionName, final String changelog) {
                runOnUiThread(() -> {
                    checkingUpdate = false;
                    if (btnCheckUpdate != null) btnCheckUpdate.setEnabled(true);
                    boolean shouldShow = showProgress || pendingShowUpdateDialog;
                    pendingShowUpdateDialog = false;
                    if (versionName == null || versionName.isEmpty()) {
                        hasNewVersion = false;
                        setUpdateState(UpdateStatusText.State.IDLE);
                        if (shouldShow) Toast.makeText(SettingsActivity.this, "已经是最新版本了", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    hasNewVersion = true;
                    latestVersionName = versionName;
                    latestChangelog = changelog == null ? "" : changelog;
                    setUpdateState(UpdateStatusText.State.HAS_NEW);
                    if (shouldShow) showUpdateDialog(versionName, changelog);
                });
            }

            @Override
            public void onDownloaded(File apk) {
                runOnUiThread(() -> Updater.install(SettingsActivity.this, apk));
            }

            @Override
            public void onError(String error) {
                runOnUiThread(() -> {
                    checkingUpdate = false;
                    pendingShowUpdateDialog = false;
                    if (btnCheckUpdate != null) btnCheckUpdate.setEnabled(true);
                    setUpdateState(UpdateStatusText.State.IDLE);
                    if (showProgress) Toast.makeText(SettingsActivity.this, "检测失败: " + error, Toast.LENGTH_SHORT).show();
                });
            }
        });
    }

    private android.app.Dialog currentDialog;

    /** 弹窗存在时，把遥控动作投递到弹窗窗口，避免在 Activity 焦点上误操作。 */
    public boolean dispatchRemoteKeyToDialog(String action) {
        android.app.Dialog dialog = currentDialog;
        if (dialog == null || !dialog.isShowing() || dialog.getWindow() == null) return false;
        noteInteraction();
        try {
            android.view.View decor = dialog.getWindow().getDecorView();

            // 自定义更新弹窗：物理键和 MQTT 遥控统一走 handleUpdateDialogKey。
            android.widget.ScrollView logScroll = (android.widget.ScrollView) decor.findViewById(R.id.update_log_scroll);
            View update = decor.findViewById(R.id.btn_update_now);
            View cancel = decor.findViewById(R.id.btn_update_cancel);
            if (update != null && cancel != null && logScroll != null) {
                int keyCode;
                if (RemoteCommandAction.CLICK.equals(action)) {
                    keyCode = KeyEvent.KEYCODE_DPAD_CENTER;
                } else if (RemoteCommandAction.BACK.equals(action)) {
                    keyCode = KeyEvent.KEYCODE_BACK;
                } else if (RemoteCommandAction.FOCUS_UP.equals(action)) {
                    keyCode = KeyEvent.KEYCODE_DPAD_UP;
                } else if (RemoteCommandAction.FOCUS_DOWN.equals(action)) {
                    keyCode = KeyEvent.KEYCODE_DPAD_DOWN;
                } else if (RemoteCommandAction.FOCUS_LEFT.equals(action)) {
                    keyCode = KeyEvent.KEYCODE_DPAD_LEFT;
                } else {
                    keyCode = KeyEvent.KEYCODE_DPAD_RIGHT;
                }
                long now = android.os.SystemClock.uptimeMillis();
                return handleUpdateDialogKey(dialog, logScroll, update, cancel,
                        keyCode, new KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0));
            }

            if (RemoteCommandAction.CLICK.equals(action)) {
                android.view.View focused = decor.findFocus();
                if (focused != null && focused.performClick()) return true;
            }
            int keyCode = RemoteCommandAction.BACK.equals(action) ? KeyEvent.KEYCODE_BACK
                    : RemoteCommandAction.FOCUS_UP.equals(action) ? KeyEvent.KEYCODE_DPAD_UP
                    : RemoteCommandAction.FOCUS_DOWN.equals(action) ? KeyEvent.KEYCODE_DPAD_DOWN
                    : RemoteCommandAction.FOCUS_LEFT.equals(action) ? KeyEvent.KEYCODE_DPAD_LEFT
                    : RemoteCommandAction.FOCUS_RIGHT.equals(action) ? KeyEvent.KEYCODE_DPAD_RIGHT
                    : KeyEvent.KEYCODE_DPAD_CENTER;
            long now = android.os.SystemClock.uptimeMillis();
            decor.dispatchKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0));
            decor.dispatchKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0));
            return true;
        } catch (Exception e) {
            Logs.e("dispatch remote key to dialog failed", e);
            return false;
        }
    }

    /** 存在弹窗时，返回键只关闭弹窗，不触发退出应用。 */
    public boolean dismissCurrentDialog() {
        if (currentDialog != null && currentDialog.isShowing()) {
            currentDialog.dismiss();
            currentDialog = null;
            return true;
        }
        return false;
    }

    /** 更新弹窗（自定义 TV Dialog：可滚动日志 + 大焦点按钮，遥控/触摸均可操作）。 */
    private void showUpdateDialog(final String versionName, final String changelog) {
        runOnUiThread(() -> {
            dismissCurrentDialog();
            final android.app.Dialog dialog = new android.app.Dialog(SettingsActivity.this);
            // 系统默认 Dialog 主题顶部会保留一块 Title 区域，这里用纯内容布局避免黑条。
            dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
            dialog.setContentView(R.layout.dialog_update);
            dialog.setCancelable(true);
            dialog.setOnCancelListener(d -> {
                if (currentDialog == dialog) currentDialog = null;
            });
            dialog.setOnDismissListener(d -> {
                if (currentDialog == dialog) currentDialog = null;
            });
            dialog.setOnKeyListener((d, keyCode, event) -> {
                if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
                if (keyCode == KeyEvent.KEYCODE_BACK) {
                    dialog.dismiss();
                    return true;
                }
                // logScroll/btnUpdate/btnCancel 在下面 findViewById 后才可用，
                // 这里用 dialog.findViewById 实时取，避免捕获未初始化变量。
                return handleUpdateDialogKey(dialog,
                        (android.widget.ScrollView) dialog.findViewById(R.id.update_log_scroll),
                        dialog.findViewById(R.id.btn_update_now),
                        dialog.findViewById(R.id.btn_update_cancel),
                        keyCode, event);
            });

            TextView title = (TextView) dialog.findViewById(R.id.tv_update_title);
            TextView detail = (TextView) dialog.findViewById(R.id.tv_update_detail);
            final android.widget.ScrollView logScroll =
                    (android.widget.ScrollView) dialog.findViewById(R.id.update_log_scroll);
            TextView btnUpdate = (TextView) dialog.findViewById(R.id.btn_update_now);
            TextView btnCancel = (TextView) dialog.findViewById(R.id.btn_update_cancel);

            if (title != null) title.setText("发现新版本 " + versionName);
            if (detail != null) {
                detail.setText(changelog == null || changelog.isEmpty() ? "（无更新说明）" : changelog);
            }
            setupDialogFocusButton(btnUpdate, R.drawable.bg_btn_secondary, v -> {
                dialog.dismiss();
                downloadUpdate();
            });
            setupDialogFocusButton(btnCancel, R.drawable.bg_btn_secondary, v -> dialog.dismiss());
            setupDialogFocusNavigation(logScroll, btnUpdate, R.id.btn_update_now,
                    btnCancel, R.id.btn_update_cancel);

            Window window = dialog.getWindow();
            if (window != null) {
                WindowManager.LayoutParams lp = window.getAttributes();
                lp.width = (int) (getResources().getDisplayMetrics().widthPixels * 0.72f);
                lp.height = (int) (getResources().getDisplayMetrics().heightPixels * 0.80f);
                window.setAttributes(lp);
            }

            currentDialog = dialog;
            dialog.show();
            if (logScroll != null) {
                com.addispatcher.tv.core.RemoteFocusState.prepare(logScroll);
                logScroll.requestFocus();
                if (!logScroll.isFocused()) logScroll.requestFocusFromTouch();
            } else if (btnUpdate != null) {
                com.addispatcher.tv.core.RemoteFocusState.prepare(btnUpdate);
                btnUpdate.requestFocus();
                if (!btnUpdate.isFocused()) btnUpdate.requestFocusFromTouch();
            }
        });
    }

    private void setupDialogFocusButton(View button, int normalBackground, View.OnClickListener onClick) {
        if (button == null) return;
        // 弹窗按钮同样用原生 focus selector（见 setupFocus 注释）。
        button.setBackgroundResource(R.drawable.bg_btn_secondary_tv);
        if (android.os.Build.VERSION.SDK_INT >= 26) {
            button.setDefaultFocusHighlightEnabled(false);
        }
        button.setOnClickListener(onClick);
    }

    private View dialogRootOf(View view) {
        View root = view.getRootView();
        return root == null ? view : root;
    }

    /** 弹窗焦点：上下滚动日志；日志到底后再按下进入按钮；按钮上按上回到日志；左右切按钮。 */
    private void setupDialogFocusNavigation(final android.widget.ScrollView logScroll,
                                             final View first, final int firstId,
                                             final View second, final int secondId) {
        if (first == null || second == null) return;
        first.setNextFocusRightId(secondId);
        first.setNextFocusLeftId(secondId);
        first.setNextFocusUpId(firstId);
        first.setNextFocusDownId(firstId);
        second.setNextFocusRightId(firstId);
        second.setNextFocusLeftId(firstId);
        second.setNextFocusUpId(firstId);
        second.setNextFocusDownId(secondId);
        if (logScroll != null) {
            logScroll.setOnKeyListener((v, keyCode, event) ->
                    handleUpdateDialogKey(null, logScroll, first, second, keyCode, event));
        }
        View.OnKeyListener listener = (v, keyCode, event) ->
                handleUpdateDialogKey(null, logScroll, first, second, keyCode, event);
        first.setOnKeyListener(listener);
        second.setOnKeyListener(listener);
    }

    /** update/cancel 的确认键直接触发点击，返回键不在这里处理。 */
    private boolean handleUpdateDialogKey(final android.app.Dialog dialog,
                                           final android.widget.ScrollView logScroll,
                                           final View update, final View cancel,
                                           int keyCode, KeyEvent event) {
        if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            if (dialog != null) {
                dialog.dismiss();
                return true;
            }
            return false;
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER) {
            View focused = logScroll == null ? null : logScroll.getRootView().findFocus();
            if (focused != null && focused.isClickable() && focused.performClick()) return true;
            return false;
        }
        if (keyCode != KeyEvent.KEYCODE_DPAD_UP && keyCode != KeyEvent.KEYCODE_DPAD_DOWN
                && keyCode != KeyEvent.KEYCODE_DPAD_LEFT && keyCode != KeyEvent.KEYCODE_DPAD_RIGHT) {
            return false;
        }

        View focused = logScroll == null ? null : logScroll.getRootView().findFocus();
        boolean onButton = focused == update || focused == cancel;

        if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
            if (onButton) {
                focusView(logScroll);
                return true;
            }
            if (logScroll != null) {
                logScroll.scrollBy(0, -80);
                return true;
            }
            return false;
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
            if (onButton) return false;
            if (logScroll != null && logScroll.canScrollVertically(1)) {
                logScroll.scrollBy(0, 80);
                return true;
            }
            focusView(update);
            return true;
        }
        if (onButton) {
            View target = focused == update ? cancel : update;
            focusView(target);
            return true;
        }
        focusView(update);
        return true;
    }

    private void focusView(View v) {
        if (v == null) return;
        com.addispatcher.tv.core.RemoteFocusState.prepare(v);
        v.requestFocus();
        if (!v.isFocused()) v.requestFocusFromTouch();
    }

    /** 下载最新版本（用户点击「更新」后触发），带进度条。 */
    private void downloadUpdate() {
        runOnUiThread(() -> {
            android.app.AlertDialog.Builder b = new android.app.AlertDialog.Builder(SettingsActivity.this);
            b.setTitle("正在下载更新");
            final android.widget.ProgressBar bar = new android.widget.ProgressBar(SettingsActivity.this, null, android.R.attr.progressBarStyleHorizontal);
            bar.setMax(100);
            bar.setPadding(24, 24, 24, 24);
            b.setView(bar);
            b.setCancelable(false);
            final android.app.AlertDialog dialog = b.show();
            currentDialog = dialog;
            dialog.setOnDismissListener(d -> {
                if (currentDialog == dialog) currentDialog = null;
            });

            Updater.downloadLatest(SettingsActivity.this, SnGenerator.get(SettingsActivity.this), new Updater.Callback() {
                @Override
                public void onNewVersion(String versionName, String changelog) {}
                @Override
                public void onProgress(int percent) {
                    runOnUiThread(() -> {
                        if (percent >= 0) bar.setProgress(percent);
                        else bar.setIndeterminate(true);
                    });
                }
                @Override
                public void onDownloaded(File apk) {
                    runOnUiThread(() -> {
                        dialog.dismiss();
                        Updater.install(SettingsActivity.this, apk);
                    });
                }
                @Override
                public void onError(String error) {
                    runOnUiThread(() -> {
                        dialog.dismiss();
                        Toast.makeText(SettingsActivity.this, "下载失败: " + error, Toast.LENGTH_SHORT).show();
                    });
                }
            });
        });
    }

    /** 刷新调试信息面板。 */
    private void refreshDebugInfo() {
        StringBuilder sb = new StringBuilder();
        sb.append("API: ").append(DebugStatus.apiStatus);
        if (DebugStatus.apiError != null && !DebugStatus.apiError.isEmpty()) {
            sb.append(" (").append(DebugStatus.apiError).append(")");
        }
        if (DebugStatus.apiLatencyMs >= 0) {
            sb.append(" · ").append(DebugStatus.apiLatencyMs).append("ms");
        }
        sb.append("\n");
        sb.append("MQTT: ").append(DebugStatus.mqttStatus);
        if (DebugStatus.mqttBroker != null && !DebugStatus.mqttBroker.isEmpty()) {
            sb.append(" · ").append(DebugStatus.mqttBroker).append(":").append(DebugStatus.mqttPort);
        }
        if (DebugStatus.mqttRetryCount > 0) {
            sb.append(" · 重连").append(DebugStatus.mqttRetryCount).append("次");
        }
        if (DebugStatus.mqttError != null && !DebugStatus.mqttError.isEmpty()) {
            sb.append("\nMQTT错误: ").append(DebugStatus.mqttError);
        }
        sb.append("\n");
        sb.append("后端: ").append(DebugStatus.baseUrl);
        sb.append("\n");
        sb.append("策略: ").append(DebugStatus.planName.isEmpty() ? "-" : DebugStatus.planName);
        sb.append("\n");
        // 排期详情：多行完整展示，不截断。
        if (DebugStatus.planDetail != null && !DebugStatus.planDetail.isEmpty()) {
            sb.append(DebugStatus.planDetail).append("\n");
        }
        sb.append("缓存: ").append(fmtSize(DebugStatus.cacheSize))
          .append(" / 可用 ").append(fmtSize(DebugStatus.availableStorage));
        tvDebug.setText(sb.toString());

        // MQTT 未连接时显示重试按钮；隐藏前先清焦点，避免焦点残留在不可见控件。
        View btnRetry = findViewById(R.id.btn_retry_mqtt);
        if (btnRetry != null) {
            boolean connected = "已连接".equals(DebugStatus.mqttStatus);
            int vis = connected ? View.GONE : View.VISIBLE;
            if (btnRetry.getVisibility() != vis) {
                if (!connected && btnRetry.isFocused()) btnRetry.clearFocus();
                btnRetry.setVisibility(vis);
            }
        }
    }

    /**
     * 刷新策略素材缓存情况：列出当前策略的全部素材，标注「已缓存 / 缓存中(进度) / 未缓存」。
     */
    private void refreshCacheInfo() {
        if (cacheList == null || tvCacheSummary == null) return;
        // 直接读本地 plan.json（策略落盘位置），无需额外持久化。
        com.google.gson.JsonObject planObj = com.addispatcher.tv.plan.Plan.loadLocalPlan(cache.cacheDir());
        if (planObj == null) {
            tvCacheSummary.setText("当前无策略");
            cacheList.removeAllViews();
            return;
        }
        try {
            com.addispatcher.tv.plan.Plan plan = com.addispatcher.tv.plan.Plan.parse(planObj);
            java.util.List<String> hashes = plan.assetHashes();
            if (hashes.isEmpty()) {
                tvCacheSummary.setText("策略「" + plan.name + "」没有文件素材");
                cacheList.removeAllViews();
                return;
            }
            java.util.Map<String, Integer> downloading = cache.downloadingProgress();
            int cachedCount = 0;
            for (String h : hashes) if (cache.has(h)) cachedCount++;
            tvCacheSummary.setText("策略「" + (plan.name.isEmpty() ? "未命名" : plan.name) + "」：已缓存 "
                    + cachedCount + " / " + hashes.size() + " 个素材");

            // 复用已有行，避免每秒 removeAllViews 重建导致滚动中页面跳动。
            while (cacheList.getChildCount() > hashes.size()) {
                cacheList.removeViewAt(cacheList.getChildCount() - 1);
            }
            for (int i = 0; i < hashes.size(); i++) {
                String h = hashes.get(i);
                TextView row;
                if (i < cacheList.getChildCount() && cacheList.getChildAt(i) instanceof TextView) {
                    row = (TextView) cacheList.getChildAt(i);
                } else {
                    row = new TextView(this);
                    row.setTextSize(13);
                    row.setPadding(0, 6, 0, 6);
                    cacheList.addView(row, i);
                }
                boolean cached = cache.has(h);
                Integer pct = downloading.get(h);
                String state;
                int color;
                if (cached) {
                    state = "已缓存";
                    color = 0xFF22C55E;
                } else if (pct != null) {
                    state = "缓存中 " + pct + "%";
                    color = 0xFFF59E0B;
                } else {
                    state = "未缓存";
                    color = 0xFF94A3B8;
                }
                String shortHash = h.length() > 12 ? h.substring(0, 12) + "…" : h;
                String text = "• " + shortHash + "    " + state;
                if (!text.equals(row.getText().toString())) row.setText(text);
                row.setTextColor(color);
            }
        } catch (Exception e) {
            tvCacheSummary.setText("策略解析失败");
        }
    }

    private static String fmtSize(long n) {        if (n < 1024) return n + "B";
        if (n < 1024 * 1024) return (n / 1024) + "KB";
        if (n < 1024 * 1024 * 1024) return (n / 1024 / 1024) + "MB";
        return (n / 1024 / 1024 / 1024) + "GB";
    }

    private final DpadHatKeyMapper dpadHat = new DpadHatKeyMapper();

    @Override
    public boolean dispatchGenericMotionEvent(android.view.MotionEvent event) {
        try {
            if ((event.getSource() & android.view.InputDevice.SOURCE_JOYSTICK) != 0
                    && event.getAction() == android.view.MotionEvent.ACTION_MOVE) {
                noteInteraction();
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
            Logs.e("settings motion D-pad failed", e);
        }
        return super.dispatchGenericMotionEvent(event);
    }

    /** 单一焦点顺序表：Web/MQTT/物理 DPAD 都只改变焦点，不主动滚动。 */
    public boolean handleRemoteDirection(int direction) {
        if (isFinishing() || isDestroyed()) return false;
        noteInteraction();
        if (currentDialog != null && currentDialog.isShowing()) return false;
        if (direction != View.FOCUS_UP && direction != View.FOCUS_DOWN
                && direction != View.FOCUS_LEFT && direction != View.FOCUS_RIGHT) return false;

        if (isInputFocused()) {
            // 输入框获得焦点时，按任意方向都退出编辑态；上/左继续走焦点顺序回到上方按钮。
            setInputEditable(false);
            hideKeyboardFor(etBaseUrl);
        }

        View cur = getCurrentFocus();
        int pos = indexOfFocusId(cur == null ? View.NO_ID : cur.getId());
        // 下/右 = 顺序向后；上/左 = 顺序向前。
        int step = (direction == View.FOCUS_DOWN || direction == View.FOCUS_RIGHT) ? 1 : -1;
        int[] visible = new int[REMOTE_FOCUS_ORDER.length];
        int visibleCount = 0;
        for (int id : REMOTE_FOCUS_ORDER) {
            View v = findViewById(id);
            if (v != null && v.getVisibility() == View.VISIBLE && v.isFocusable()) {
                visible[visibleCount++] = id;
            }
        }
        java.util.List<Integer> visibleIds = new java.util.ArrayList<Integer>();
        for (int i = 0; i < visibleCount; i++) visibleIds.add(visible[i]);
        if (visibleIds.isEmpty()) return false;

        int next;
        if (pos < 0) {
            // 无焦点时优先浏览信息面板：只有当前方向已经没有可滚动内容，
            // 才从当前屏幕可见按钮中接管焦点，避免刚进设置页就跳到保存按钮。
            int visibleOnScreen = visibleAtScreenCenter(visibleIds, step);
            if (visibleOnScreen < 0 && rootScrollView != null
                    && rootScrollView.canScrollVertically(step)) {
                return scrollRoot(step);
            }
            shouldPickFocusOnNextKey = false;
            next = visibleOnScreen;
            if (next < 0) {
                next = step > 0 ? 0 : visibleIds.size() - 1;
            }
        } else {
            int currentId = REMOTE_FOCUS_ORDER[pos];
            int explicitId = directionalTargetId(currentId, direction, visibleIds);
            if (explicitId != View.NO_ID) {
                next = visibleIds.indexOf(explicitId);
            } else {
                int currentVisibleIndex = visibleIds.indexOf(currentId);
                next = com.addispatcher.tv.core.RemoteFocusOrder.nextVisibleIndex(
                        visibleIds, currentVisibleIndex, step);
                if (next < 0) {
                    // 到达按钮区边界后继续按方向键，先释放焦点并逐段滚动信息面板，
                    // 不把焦点钉死在保存/返回按钮上。
                    if ((direction == View.FOCUS_UP || direction == View.FOCUS_DOWN)
                            && rootScrollView != null && rootScrollView.canScrollVertically(step)) {
                        View focused = getCurrentFocus();
                        if (focused != null) focused.clearFocus();
                        return scrollRoot(step);
                    }
                    next = currentVisibleIndex;
                }
            }
        }
        View target = findViewById(visibleIds.get(next));
        if (target == null) return false;
        shouldPickFocusOnNextKey = false;
        bringFocusTargetIntoView(target);
        // 与稳定版一致直接 requestFocus；触摸屏窗口处于 touch mode 时会静默失败
        // （「重启后正常、碰一下屏幕就失效」反复出现的根因），此时用官方的
        // requestFocusFromTouch 兜底：专为 touch mode 设计，成功后窗口退出 touch mode，
        // 后续 DPAD 导航回归系统原生行为。不要用 prepare()（setFocusableInTouchMode
        // 永久改状态，副作用更多）。
        target.requestFocus(direction);
        if (!target.isFocused()) {
            target.requestFocusFromTouch();
        }
        return target.isFocused();
    }

    /** 电视横屏操作区的二维导航：同一列上下移动，同一行左右移动。 */
    private int directionalTargetId(int currentId, int direction, java.util.List<Integer> visibleIds) {
        int target = View.NO_ID;
        if (currentId == R.id.btn_manual_clean) {
            if (direction == View.FOCUS_RIGHT) target = R.id.btn_check_update;
            else if (direction == View.FOCUS_UP) target = R.id.btn_save_url;
            else if (direction == View.FOCUS_DOWN) target = R.id.btn_boot_guide;
        } else if (currentId == R.id.btn_check_update) {
            if (direction == View.FOCUS_LEFT) target = R.id.btn_manual_clean;
            else if (direction == View.FOCUS_UP) target = R.id.btn_save_url;
            else if (direction == View.FOCUS_DOWN) target = R.id.btn_back;
        } else if (currentId == R.id.btn_boot_guide) {
            if (direction == View.FOCUS_RIGHT) target = R.id.btn_back;
            else if (direction == View.FOCUS_UP) target = R.id.btn_manual_clean;
        } else if (currentId == R.id.btn_back) {
            if (direction == View.FOCUS_LEFT) target = R.id.btn_boot_guide;
            else if (direction == View.FOCUS_UP) target = R.id.btn_check_update;
        }
        return target != View.NO_ID && visibleIds.contains(target) ? target : View.NO_ID;
    }

    /** 焦点已在边界/屏内无可聚焦按钮时，继续按上/下滚动整页；返回 true 表示按键被消费。
     *  滚动后保持 pick=true：下一帧按钮已滚入屏内，下次方向键可直接进入聚焦，
     *  否则纯遥控场景一次滚动失败后永远只在滚动、焦点框永不出现。 */
    private boolean scrollRoot(int step) {
        if (rootScrollView == null) return false;
        shouldPickFocusOnNextKey = true;
        int before = rootScrollView.getScrollY();
        rootScrollView.smoothScrollBy(0, step * Math.max(120, rootScrollView.getHeight() / 3));
        return before != rootScrollView.getScrollY() || rootScrollView.canScrollVertically(step);
    }

    /**
     * 触摸后无焦点时，从当前屏幕真正可见的按钮中挑一个作为起点：
     * 下/右取屏幕内第一个，上/左取屏幕内最后一个，避免焦点跳回列表顶部。
     */
    private int visibleAtScreenCenter(java.util.List<Integer> visibleIds, int step) {
        if (visibleIds.isEmpty()) return -1;
        int first = -1;
        int last = -1;
        int[] rootLoc = new int[2];
        int rootH = 0;
        if (rootScrollView != null) {
            rootScrollView.getLocationOnScreen(rootLoc);
            rootH = rootScrollView.getHeight();
        }
        for (int i = 0; i < visibleIds.size(); i++) {
            View v = findViewById(visibleIds.get(i));
            if (v == null || v.getVisibility() != View.VISIBLE) continue;
            // 用屏幕绝对坐标判定可见性：getLocalVisibleRect 在该 ROM（MIUI 竖屏旋转）
            // 的 ScrollView 内恒返回 false（实测 top/height 正常也 false），不可依赖。
            int[] loc = new int[2];
            v.getLocationOnScreen(loc);
            int top = loc[1] - rootLoc[1];
            int bottom = top + v.getHeight();
            if (bottom > 0 && top < rootH) {
                if (first < 0) first = i;
                last = i;
            }
        }
        if (step > 0) return first >= 0 ? first : -1;
        return last >= 0 ? last : -1;
    }

    private static int indexOfFocusId(int id) {
        for (int i = 0; i < REMOTE_FOCUS_ORDER.length; i++) {
            if (REMOTE_FOCUS_ORDER[i] == id) return i;
        }
        return -1;
    }

    private void bringFocusTargetIntoView(View target) {
        if (rootScrollView == null || target == null) return;
        int[] loc = new int[2];
        target.getLocationOnScreen(loc);
        int[] rootLoc = new int[2];
        rootScrollView.getLocationOnScreen(rootLoc);
        int top = loc[1] - rootLoc[1];
        int bottom = top + target.getHeight();
        if (top < 0) rootScrollView.scrollBy(0, top - 24);
        else if (bottom > rootScrollView.getHeight()) {
            rootScrollView.scrollBy(0, bottom - rootScrollView.getHeight() + 24);
        }
    }

    private void focusInitialButton() {
        View saveUrl = findViewById(R.id.btn_save_url);
        if (saveUrl == null) return;
        saveUrl.requestFocus();
        if (!saveUrl.isFocused()) saveUrl.requestFocusFromTouch();
    }

    /** Web/MQTT 遥控 BACK：统一按“弹窗 → 输入框 → 返回播放页”处理。 */
    public void handleRemoteBack() {
        noteInteraction();
        if (dismissCurrentDialog()) return;
        if (isInputFocused()) {
            hideKeyboardAndBlurInput();
            focusInitialButton();
            return;
        }
        finish();
    }

    @Override
    public boolean dispatchTouchEvent(android.view.MotionEvent event) {
        // 任何触摸（含输入框点击、滚动）都算一次操作，重置自动返回倒计时。
        noteInteraction();
        if (event.getAction() == android.view.MotionEvent.ACTION_UP) {
            shouldPickFocusOnNextKey = true; // 松手后，切到遥控的首次方向键出焦点
        }
        return super.dispatchTouchEvent(event);
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        // 任意物理遥控按键都算一次操作；在弹窗/输入态时也一并重置。
        noteInteraction();
        try {
            int keyCode = event.getKeyCode();
            if (keyCode == KeyEvent.KEYCODE_DPAD_UP || keyCode == KeyEvent.KEYCODE_DPAD_DOWN
                    || keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                // 实体遥控器方向键：进入遥控焦点态，设置页按钮才显示蓝色选中态。
                com.addispatcher.tv.core.RemoteFocusState.begin();
                if (event.getAction() == KeyEvent.ACTION_DOWN) {
                    int direction = keyCode == KeyEvent.KEYCODE_DPAD_UP ? View.FOCUS_UP
                            : keyCode == KeyEvent.KEYCODE_DPAD_DOWN ? View.FOCUS_DOWN
                            : keyCode == KeyEvent.KEYCODE_DPAD_LEFT ? View.FOCUS_LEFT
                            : View.FOCUS_RIGHT;
                    // 弹窗显示时 handleRemoteDirection 返回 false，未处理的按键必须
                    // 穿透到下面的 dialog 分支（更新弹窗的上下键在「立即更新/稍后」间移动）。
                    if (handleRemoteDirection(direction)) return true;
                }
            }
            if (currentDialog != null && currentDialog.isShowing()) {
                if (keyCode == KeyEvent.KEYCODE_BACK
                        || keyCode == KeyEvent.KEYCODE_DPAD_UP
                        || keyCode == KeyEvent.KEYCODE_DPAD_DOWN
                        || keyCode == KeyEvent.KEYCODE_DPAD_LEFT
                        || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT
                        || keyCode == KeyEvent.KEYCODE_DPAD_CENTER
                        || keyCode == KeyEvent.KEYCODE_ENTER) {
                    // 更新弹窗显示时，方向键/确认键必须由 Dialog 独占，否则会穿透到设置页，
                    // 造成背景焦点从“发现新版本”移动到“开机自启指引”。
                    if (currentDialog.onKeyDown(keyCode, event)) return true;
                    return keyCode != KeyEvent.KEYCODE_BACK;
                }
                return true;
            }
            if (isInputFocused() && event.getKeyCode() == KeyEvent.KEYCODE_DPAD_DOWN
                    && event.getAction() == KeyEvent.ACTION_DOWN) {
                // 退出编辑态，但不要消费按键：让系统把焦点从输入框移到下面的「保存地址」。
                setInputEditable(false);
                hideKeyboardFor(etBaseUrl);
            }
        } catch (Exception ignored) {}
        return super.dispatchKeyEvent(event);
    }

    /** 输入框默认不可编辑，仅点击后进入编辑态；非编辑态保留 focusable 供遥控方向键选中（显示焦点框），但不参与触摸焦点。 */
    private void setInputEditable(boolean editable) {
        etBaseUrl.setFocusable(true);
        etBaseUrl.setFocusableInTouchMode(editable);
        etBaseUrl.setEnabled(true); // enabled=false 会连带丢失焦点框选择态
        etBaseUrl.setCursorVisible(editable);
        // 用 inputType=none 临时屏蔽输入；保留 focusable 才能让遥控方向键选中它。
        etBaseUrl.setInputType(editable ? android.text.InputType.TYPE_CLASS_TEXT
                : android.text.InputType.TYPE_NULL);
    }

    /** 输入框焦点框：只要持有焦点就显示焦点框（遥控选中态），与是否处于编辑态无关。 */
    private void setupInputFocusStyle(EditText input) {
        input.setOnFocusChangeListener((v, hasFocus) -> {
            input.setBackgroundResource(hasFocus ? R.drawable.bg_input_focus : R.drawable.bg_panel);
            if (!hasFocus) {
                // 焦点移出：自动退出编辑态，恢复不可编辑。
                setInputEditable(false);
                hideKeyboardFor(input);
            } else {
                input.post(() -> {
                    if (input.hasFocus()) input.setSelection(input.getText().length());
                });
            }
        });
        input.setOnTouchListener((v, event) -> {
            if (event.getAction() == MotionEvent.ACTION_DOWN) {
                com.addispatcher.tv.core.RemoteFocusState.clearTouchFocus(findViewById(R.id.settings_scroll));
                setInputEditable(true);
                input.setBackgroundResource(R.drawable.bg_panel);
            }
            return false;
        });
    }

    /** 点击输入框（含遥控确认键触发的 performClick）：进入编辑态并弹出输入法。 */
    private void enterInputEditMode() {
        setInputEditable(true);
        etBaseUrl.requestFocus();
        etBaseUrl.setSelection(etBaseUrl.getText().length());
        android.view.inputmethod.InputMethodManager imm =
                (android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (imm != null) imm.showSoftInput(etBaseUrl, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT);
    }

    private boolean isInputFocused() {
        // 只以输入框是否持有焦点为准；isAcceptingText() 在输入法隐藏后仍可能为 true，
        // 会导致返回键一直被误判为“退出编辑态”，最终无法返回播放页。
        return etBaseUrl != null && etBaseUrl.isFocused();
    }

    private void hideKeyboardFor(EditText input) {
        android.view.inputmethod.InputMethodManager imm =
                (android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (imm != null) imm.hideSoftInputFromWindow(input.getWindowToken(), 0);
    }

    private void hideKeyboardAndBlurInput() {
        setInputEditable(false);
        etBaseUrl.clearFocus();
        hideKeyboardFor(etBaseUrl);
    }

    @Override
    public void onBackPressed() {
        handleRemoteBack();
    }

    @Override
    public void onConfigurationChanged(android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        handler.post(this::applySettingsRotation);
    }

    /** 设置页使用播放页传入的实际方向；无传入值时才回退设备/系统默认。 */
    private void applySettingsRotation() {
        int rotation = launchRotation >= 0
                ? launchRotation
                : (Config.deviceRotation >= 0 ? Config.deviceRotation : Config.defaultRotation);
        com.addispatcher.tv.core.UiRotation.applySystemOrientation(this, rotation);
    }

    @Override
    protected void onPause() {
        super.onPause();
        remoteResumed = false;
        handler.removeCallbacks(idleReturnRunnable);
        com.addispatcher.tv.core.AppForegroundTracker.onActivityPaused(this);
    }

    @Override
    protected void onResume() {
        super.onResume();
        remoteResumed = true;
        com.addispatcher.tv.core.AppForegroundTracker.onActivityResumed(this);
        com.addispatcher.tv.preview.PreviewController.onActivityResumed(this);
        applySettingsRotation();
        handler.removeCallbacks(refreshRunnable);
        handler.postDelayed(refreshRunnable, 1000);
        noteInteraction(); // 从后台回到设置页重新计时
        handler.removeCallbacks(idleReturnRunnable);
        handler.postDelayed(idleReturnRunnable, 1000);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (remoteInstance == this) remoteInstance = null;
        currentDialog = null;
        handler.removeCallbacksAndMessages(null);
    }

    private void ensureVisibleInScroll(final View v) {
        if (rootScrollView == null || v == null) return;
        // 不主动 smoothScrollTo：ScrollView 会在子 View requestFocus 后自行把焦点带到可见区域。
        // 主动滚动会和焦点引擎的 bringIntoView 叠加，造成“先翻页再跳动”。
    }

    /** 触摸点击按钮时清除遥控焦点态，保证只执行点击、不留下蓝色选中态。 */
    private void setUpdateButtonTouchBehavior(View button) {
        button.setOnTouchListener((v, event) -> {
            if (event.getAction() == MotionEvent.ACTION_DOWN) {
                com.addispatcher.tv.core.RemoteFocusState.clearTouchFocus(findViewById(R.id.settings_scroll));
            }
            return false;
        });
    }

    /**
     * 设置页按钮焦点高亮：由 bg_btn_secondary_tv 的 state_focused/state_pressed
     * selector 统一渲染。Java 只负责确保控件可聚焦和滚动位置，不再手动替换背景，
     * 避免触摸焦点、MQTT 焦点和实体 DPAD 焦点互相覆盖。
     */
    private void setupFocus(View v) {
        if (v == null) return;
        v.setBackgroundResource(R.drawable.bg_btn_secondary_tv);
        v.setFocusable(true);
        if (android.os.Build.VERSION.SDK_INT >= 26) {
            v.setDefaultFocusHighlightEnabled(false);
        }
        v.setOnFocusChangeListener((view, hasFocus) -> {
            view.setBackgroundResource(hasFocus
                    ? R.drawable.bg_focus : R.drawable.bg_btn_secondary_tv);
            if (hasFocus) {
                ensureVisibleInScroll(view);
                com.addispatcher.tv.core.Logs.i("settings focus gained id=" + view.getId()
                        + " res=" + view.getResources().getResourceName(view.getId()));
            }
        });
    }
}
