package com.addispatcher.tv.preview;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.view.View;

import com.addispatcher.tv.core.Config;
import com.addispatcher.tv.core.HttpClient;
import com.addispatcher.tv.core.Logs;
import com.addispatcher.tv.core.SnGenerator;

import android.os.Handler;
import android.os.Looper;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 屏幕预览控制器：接收 MQTT preview_start / preview_stop / capture_now 指令，
 * 用单线程 ScheduledExecutorService 按固定间隔截图并上传。
 * 截图源与上传器均为接口注入，单元测试不触发任何网络与 Android 绘制；
 * 生产环境未注入 Uploader 时使用基于 HttpClient.uploadJpeg 的默认上传器。
 */
public class PreviewController {
    private static final String TAG = "PreviewController";

    private static final int DEFAULT_INTERVAL_MS = 1000;
    private static final int DEFAULT_MAX_WIDTH = 480;
    private static final int DEFAULT_QUALITY = 45;

    /** 单帧上传回调（Task 5 注入真实 HTTP 上传）。 */
    public interface Uploader {
        void upload(byte[] jpeg);
    }

    /** 截图源：Task 5 用 Activity 根 View 封装；测试注入假源。 */
    public interface CaptureSource {
        byte[] capture(int maxWidth, int quality);
    }

    private static volatile PreviewController instance;

    public static PreviewController getInstance() {
        if (instance == null) {
            synchronized (PreviewController.class) {
                if (instance == null) instance = new PreviewController();
            }
        }
        return instance;
    }

    private volatile boolean running = false;
    private volatile String sessionId = "";
    private volatile int intervalMs = DEFAULT_INTERVAL_MS;
    private volatile int maxWidth = DEFAULT_MAX_WIDTH;
    private volatile int quality = DEFAULT_QUALITY;
    private volatile Uploader uploader;
    private volatile CaptureSource captureSource;
    private volatile View rootView;
    private volatile Context appContext;
    private volatile ScheduledExecutorService executor;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final AtomicBoolean uiCaptureScheduled = new AtomicBoolean(false);
    // TextureView 的视频帧在下一次渲染回调才可用；避免立刻 fallback 到黑色 getBitmap。
    private final AtomicBoolean videoRetryScheduled = new AtomicBoolean(false);
    private final AtomicInteger videoRetryCount = new AtomicInteger(0);
    private final java.util.concurrent.ExecutorService uploadExecutor =
            java.util.concurrent.Executors.newSingleThreadExecutor();
    private final AtomicBoolean uploadInFlight = new AtomicBoolean(false);
    private volatile byte[] pendingFrame;
    private volatile String pendingSession;

    public void start(String sessionID, int interval, int width, int qualityVal) {
        stop();
        sessionId = sessionID == null ? "" : sessionID;
        intervalMs = clamp(interval, DEFAULT_INTERVAL_MS, 250, 5000);
        maxWidth = clamp(width, DEFAULT_MAX_WIDTH, 160, 1280);
        quality = clamp(qualityVal, DEFAULT_QUALITY, 20, 80);
        running = true;
        // 打开视频回调抓帧窗口（Player.onSurfaceTextureUpdated 1fps 缓存），
        // 预览结束在 stop() 里关闭，平时零开销。
        com.addispatcher.tv.player.Player.setPreviewFrameWanted(true);
        ScheduledExecutorService ex = Executors.newSingleThreadScheduledExecutor();
        executor = ex;
        ex.scheduleAtFixedRate(this::doCapture, 0, intervalMs, TimeUnit.MILLISECONDS);
        Logs.i("preview start session=" + sessionId + " interval=" + intervalMs
                + " width=" + maxWidth + " quality=" + quality);
    }

    /** 立即停止并清空会话；可重复调用，幂等。 */
    public void stop() {
        running = false;
        sessionId = "";
        pendingFrame = null;
        pendingSession = null;
        videoRetryCount.set(0);
        videoRetryScheduled.set(false);
        com.addispatcher.tv.player.Player.setPreviewFrameWanted(false);
        ScheduledExecutorService ex = executor;
        executor = null;
        if (ex != null) {
            ex.shutdownNow();
        }
    }

    /** 按会话 ID 停止：空 ID 兼容旧 stop；ID 不匹配时忽略，避免旧 stop 杀掉新会话。 */
    public void stopForSession(String id) {
        if (id == null || id.isEmpty()) {
            stop();
            return;
        }
        if (!id.equals(sessionId)) {
            Logs.w("preview stop ignored for stale session=" + id + " current=" + sessionId);
            return;
        }
        stop();
    }

    /** 手动抓一帧；未运行时忽略。 */
    public void captureNow() {
        if (!running) return;
        ScheduledExecutorService ex = executor;
        if (ex == null) return;
        ex.submit(this::doCapture);
    }

    public boolean isRunning() {
        return running;
    }

    public String getSessionId() {
        return sessionId;
    }

    public void setUploader(Uploader u) {
        uploader = u;
    }

    public void setCaptureSource(CaptureSource s) {
        captureSource = s;
    }

    /** Task 5 注入 Activity 根 View；未注入时截图源为 null，不产生帧。 */
    public void setRootView(View v) {
        rootView = v;
        if (v != null && v.getContext() != null) {
            appContext = v.getContext().getApplicationContext();
        }
    }

    /** 清空根 View 引用（Activity 进入后台/销毁时调用），避免截图已销毁的视图。 */
    public void clearRootView() {
        rootView = null;
    }

    /** Activity onResume：注册当前窗口根 View，保证设置页切换后自动持续抓新页面。 */
    public static void onActivityResumed(android.app.Activity activity) {
        if (activity == null) return;
        View root = activity.getWindow() != null ? activity.getWindow().getDecorView() : null;
        getInstance().setRootView(root);
    }

    /** Activity onPause：若本 Activity 是当前截图源则清除；Activity 切换不停止预览。 */
    public static void onActivityPaused(View root) {
        final PreviewController c = getInstance();
        View current = c.rootView;
        boolean sameWindow = root != null && current != null && current.getRootView() == root.getRootView();
        if (sameWindow) c.clearRootView();
        // 只清除截图源，不调用 stop()。MQTT preview_stop 或真正退后台才停止会话。
    }

    /** 实时取当前前台窗口根 View：屏幕显示哪个 Activity，就抓哪个 Activity。 */
    private View currentRootView() {
        android.app.Activity activity = com.addispatcher.tv.core.AppForegroundTracker.currentActivity();
        if (activity == null || activity.isFinishing()) return null;
        android.view.Window window = activity.getWindow();
        return window == null ? null : window.getDecorView();
    }

    private void doCapture() {
        if (!running) return;
        // 抓帧前先快照会话：捕获耗时可能跨越 stop()，上传前必须用同一快照重新校验。
        final String session = sessionId;
        if (session == null || session.isEmpty()) return;
        final View liveRoot = captureSource == null ? currentRootView() : null;
        if (captureSource == null && liveRoot != null && Looper.myLooper() != Looper.getMainLooper()) {
            // View.draw 必须在 UI 线程执行，否则 ScrollView 滚动后的内容可能仍是旧画面。
            if (uiCaptureScheduled.compareAndSet(false, true)) {
                mainHandler.post(() -> {
                    try {
                        doCapture();
                    } finally {
                        uiCaptureScheduled.set(false);
                    }
                });
            }
            return;
        }
        try {
            // 素材过渡动画进行中（约 350ms）跳过本帧：新画面 alpha 接近 0 时截出来接近全黑，
            // 会污染预览流；下一帧（1 秒后）动画已结束，画面稳定。
            if (com.addispatcher.tv.player.Player.isTransitionRunning()) return;
            byte[] jpeg;
            CaptureSource src = captureSource;
            if (src != null) {
                jpeg = src.capture(maxWidth, quality);
            } else {
                if (liveRoot == null) return;
                if (liveRoot == null) return;
                // 视频 TextureView 的可靠抓帧走 Player.onSurfaceTextureUpdated 回调。
                // 先等待真实渲染帧，不能在回调尚未发生时立刻调用 getBitmap：部分 ROM
                // 会返回全黑帧，而这个黑帧会被正常编码并上传，后台看起来像“上传成功但黑屏”。
                com.addispatcher.tv.player.Player.setPreviewFrameWanted(true);
                if (PreviewCapture.hasTextureView(liveRoot)
                        && !com.addispatcher.tv.player.Player.hasPreviewFrame()) {
                    if (scheduleVideoFrameRetry()) return;
                    // 不再把部分 ROM 的黑色 TextureView.getBitmap 当成有效视频帧上传。
                    // 保留上一张后台画面，等下一轮 onSurfaceTextureUpdated 提供真实帧。
                    videoRetryCount.set(0);
                    Logs.w("video preview frame callback timeout, skip black frame");
                    return;
                }
                if (PreviewCapture.hasTextureView(liveRoot)) {
                    videoRetryCount.set(0);
                }
                jpeg = PreviewCapture.capture(liveRoot, maxWidth, quality);
            }
            if (jpeg == null) return;
            if (PreviewCapture.hasTextureView(liveRoot)) {
                Bitmap encoded = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length);
                if (encoded != null) {
                    Logs.i("video preview jpeg luma=" + sampleLuma(encoded) + " bytes=" + jpeg.length);
                    encoded.recycle();
                }
            }
            // 最终长度硬校验：绝不把超过 60KB 的帧交给上传器。
            if (!HttpClient.isPreviewFrameAllowed(jpeg)) {
                Logs.w("preview frame dropped: " + jpeg.length + " bytes");
                return;
            }
            // 捕获期间若已 stop 或切换到新会话，丢弃这一帧，不上传陈旧/错配会话的帧。
            if (!running || !session.equals(sessionId)) return;

            // 关键：UI 线程只负责抓帧；HTTP 上传必须在后台单线程执行，
            // 否则慢网络会阻塞 UI 线程，导致设置页滚动/切换卡住，预览画面也只停留在首帧。
            pendingFrame = jpeg;
            pendingSession = session;
            scheduleUpload();
        } catch (Throwable t) {
            Logs.e("preview capture failed", t);
        }
    }

    private static int sampleLuma(Bitmap bitmap) {
        if (bitmap == null || bitmap.isRecycled() || bitmap.getWidth() <= 0 || bitmap.getHeight() <= 0) return 0;
        int[] xs = {bitmap.getWidth() / 4, bitmap.getWidth() / 2, bitmap.getWidth() * 3 / 4};
        int[] ys = {bitmap.getHeight() / 4, bitmap.getHeight() / 2, bitmap.getHeight() * 3 / 4};
        int total = 0;
        int count = 0;
        for (int x : xs) for (int y : ys) {
            int c = bitmap.getPixel(Math.max(0, Math.min(bitmap.getWidth() - 1, x)),
                    Math.max(0, Math.min(bitmap.getHeight() - 1, y)));
            total += (((c >> 16) & 0xff) * 3 + ((c >> 8) & 0xff) * 6 + (c & 0xff)) / 10;
            count++;
        }
        return count == 0 ? 0 : total / count;
    }

    /**
     * 在 UI 线程等待 TextureView 下一次 onSurfaceTextureUpdated。
     * 返回 true 表示本次 doCapture 已延期；超过约 800ms 后才允许走兼容 fallback。
     */
    private boolean scheduleVideoFrameRetry() {
        if (videoRetryCount.incrementAndGet() > 10) {
            videoRetryCount.set(0);
            return false;
        }
        if (!videoRetryScheduled.compareAndSet(false, true)) return true;
        mainHandler.postDelayed(() -> {
            videoRetryScheduled.set(false);
            if (running) doCapture();
        }, 80L);
        return true;
    }

    /** 后台串行上传：同一时刻最多一个 HTTP 请求；上一次没完成就丢弃旧帧，只保留最新画面。 */
    private void scheduleUpload() {
        if (!uploadInFlight.compareAndSet(false, true)) return;
        uploadExecutor.execute(() -> {
            try {
                while (true) {
                    byte[] frame = pendingFrame;
                    String session = pendingSession;
                    pendingFrame = null;
                    pendingSession = null;
                    if (frame == null || session == null) return;
                    if (!running || !session.equals(sessionId)) continue;
                    Uploader u = uploader;
                    if (u != null) {
                        u.upload(frame);
                    } else {
                        uploadDefault(session, frame);
                    }
                }
            } catch (Throwable t) {
                Logs.e("preview upload worker failed", t);
            } finally {
                uploadInFlight.set(false);
                // 上传线程退出前若又来了新帧，补一次调度，避免丢最后一帧。
                if (pendingFrame != null) scheduleUpload();
            }
        });
    }

    /** 生产默认上传器：走设备 HMAC 签名的 /api/device/preview/frame。 */
    private void uploadDefault(String session, byte[] jpeg) {
        Context ctx = appContext;
        if (ctx == null) return;
        String sn = SnGenerator.get(ctx);
        try {
            HttpClient.uploadJpeg(Config.baseUrl + "/api/device/preview/frame", sn, session, jpeg);
            Logs.i("preview upload ok bytes=" + jpeg.length + " session=" + session);
        } catch (Throwable e) {
            String msg = e.getMessage();
            Logs.w("preview upload failed: " + msg);
            // HTTP 409 = 后端已无此会话（后端重启 / 会话被替换）。
            // 继续上传只会刷 409；停掉本地会话，等后端下次打开预览重新下发 preview_start。
            if (msg != null && msg.contains("409")) {
                Logs.i("preview session stale (409), stopping local session");
                stop();
            }
        }
    }

    private static int clamp(int v, int def, int min, int max) {
        if (v <= 0) v = def;
        if (v < min) return min;
        if (v > max) return max;
        return v;
    }
}
