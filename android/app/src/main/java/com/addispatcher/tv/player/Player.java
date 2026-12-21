package com.addispatcher.tv.player;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.media.AudioManager;
import android.media.MediaMetadataRetriever;
import android.media.MediaPlayer;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.ImageView;

import com.addispatcher.tv.core.BitmapLoader;
import com.addispatcher.tv.core.Config;
import com.addispatcher.tv.core.Logs;
import com.addispatcher.tv.plan.Plan;

import java.io.File;
import java.util.HashMap;
import java.util.Map;

/**
 * 播放器封装：图片（BitmapLoader）、视频（MediaPlayer 句柄复用）、网页（WebView）。
 * - 同一策略内视频 MediaPlayer 按 asset_hash 缓存复用，不重复 open/close。
 * - 新策略切换时调用 releaseAll() 关闭全部句柄。
 */
public final class Player {
    public interface PlayListener {
        void onError(Plan.Item item, String error);
        /** 视频展示时长到达（用于上层切换下一个素材）。 */
        void onVideoDurationReached(Plan.Item item);
    }

    private final Context ctx;
    private final FrameLayout container;
    private final PlayListener listener;
    /** 素材切换过渡动画执行器（构造时初始化，lambda 引用 container 字段）。 */
    private final TransitionAnimator transition;

    // 视频句柄：仅记录当前正在播放的一个，用于 release。
    // 不再跨素材复用 MediaPlayer —— 复用会让新 Surface 绑定失效 Surface，导致视频一闪而过。
    private final Map<String, MediaPlayer> videoPlayers = new HashMap<>();
    // WebView 缓存：url -> WebView（同一策略内复用 + 预热）。
    private final Map<String, WebView> webViews = new HashMap<>();
    private MediaPlayer currentVideo;
    private WebView webView;
    private ImageView imageView;
    private boolean released = false;
    private boolean paused;
    private int playbackGeneration;

    // 保留当前播放描述，设置页返回/Surface 重建后可以无动画恢复画面，避免黑屏。
    private Plan.Item currentItem;
    private File currentCacheFile;
    private Plan.Slot currentSlot;
    private boolean currentForceLoop;
    // 当前视频显示的 TextureView（可被 View.draw 捕获；等比缩放时调整尺寸）。
    private android.view.TextureView currentSurface;
    // 当前 TextureView 的 SurfaceTexture 回调；切换素材时必须摘掉，避免旧 View 持有 MediaPlayer/Activity 引用。
    private android.view.TextureView.SurfaceTextureListener currentSurfaceListener;

    // 视频播放代号：每次播放自增，用于屏蔽旧 TextureView 的迟到回调。
    private int videoGeneration = 0;
    // 最近一次播放素材的显示配置，用于切换显示方式时立即生效。
    private com.addispatcher.tv.core.ScaleConfig currentScaleConfig = com.addispatcher.tv.core.ScaleConfig.fill();
    // 当前素材是否强制静音：远程音量指令也不能取消素材自身静音。
    private volatile boolean currentItemMuted = false;

    // ---- 预览帧缓存（视频时段截图兜底）----
    // onSurfaceTextureUpdated 回调路径抓帧，PreviewCapture 优先取这里，
    // 拿不到再走 TextureView.getBitmap 轮询（该 ROM 轮询路径花屏/黑帧）。
    private static final java.util.concurrent.atomic.AtomicReference<Bitmap> previewFrame =
            new java.util.concurrent.atomic.AtomicReference<>();
    private static volatile Player activePlayer;
    private File currentVideoFile;
    // 预览会话活跃时置位（1fps 抓帧窗口）；预览结束自动清掉，平时零开销。
    private static volatile boolean previewFrameWanted = false;

    /** 预览开始：打开 1fps 抓帧窗口。由 PreviewController 调用。 */
    public static void setPreviewFrameWanted(boolean wanted) {
        previewFrameWanted = wanted;
        if (!wanted) {
            Bitmap old = previewFrame.getAndSet(null);
            if (old != null && !old.isRecycled()) old.recycle();
        }
    }

    /** 判断视频回调是否已经准备好一帧，供 PreviewController 等待真实帧后再截图。 */
    public static boolean hasPreviewFrame() {
        Bitmap b = previewFrame.get();
        return b != null && !b.isRecycled();
    }

    /**
     * 从当前视频文件按 MediaPlayer 播放位置提取一帧。
     * 部分 Android ROM/硬解码器的 TextureView.getBitmap 只返回黑帧，
     * MediaMetadataRetriever 作为视频预览专用回退可以直接从 HEVC/H.264 文件取图。
     */
    public static Bitmap captureVideoFrameFallback(int maxWidth, int maxHeight) {
        Player p = activePlayer;
        if (p == null || p.currentVideoFile == null || !p.currentVideoFile.exists()) return null;
        MediaMetadataRetriever retriever = new MediaMetadataRetriever();
        Bitmap frame = null;
        try {
            long positionMs = 0L;
            if (p.currentVideo != null) {
                try { positionMs = Math.max(0, p.currentVideo.getCurrentPosition()); } catch (Exception ignored) {}
            }
            retriever.setDataSource(p.currentVideoFile.getAbsolutePath());
            frame = retriever.getFrameAtTime(positionMs * 1000L, MediaMetadataRetriever.OPTION_CLOSEST);
            if (frame == null) return null;
            int maxW = maxWidth > 0 ? maxWidth : frame.getWidth();
            int maxH = maxHeight > 0 ? maxHeight : frame.getHeight();
            float scale = Math.min(1f, Math.min((float) maxW / frame.getWidth(), (float) maxH / frame.getHeight()));
            if (scale < 1f) {
                Bitmap scaled = Bitmap.createScaledBitmap(frame,
                        Math.max(1, Math.round(frame.getWidth() * scale)),
                        Math.max(1, Math.round(frame.getHeight() * scale)), true);
                if (scaled != frame && !frame.isRecycled()) frame.recycle();
                frame = scaled;
            }
            return frame;
        } catch (Throwable t) {
            if (frame != null && !frame.isRecycled()) frame.recycle();
            Logs.w("video preview retriever failed: " + t.getMessage());
            return null;
        } finally {
            try { retriever.release(); } catch (Exception ignored) {}
        }
    }

    /**
     * 取出最近一次视频帧并转移所有权给截图调用方。
     *
     * 不能只 get 不清空：PreviewCapture 为了控制内存会回收它，若缓存仍持有同一
     * Bitmap，下一次 TextureView 回调/截图就可能访问已回收对象，表现为视频预览黑屏。
     */
    public static Bitmap takePreviewFrame() {
        Bitmap b = previewFrame.getAndSet(null);
        return (b != null && !b.isRecycled()) ? b : null;
    }

    public Player(Context ctx, FrameLayout container, PlayListener listener) {
        this.ctx = ctx;
        this.container = container;
        this.listener = listener;
        this.transition = new TransitionAnimator(() -> this.container);
        activePlayer = this;
    }

    /** 播放一个素材。 */
    public void play(Plan.Item item, File cacheFile, Plan.Slot slot) {
        playInternal(item, cacheFile, slot, true, false);
    }

    /**
     * 播放单素材时使用：素材本身持续循环，不把同一素材当作一次切换，
     * 因而不会重复触发切换动画或短暂露出黑底。
     */
    public void playSingleLoop(Plan.Item item, File cacheFile, Plan.Slot slot) {
        playInternal(item, cacheFile, slot, false, true);
    }

    /** 播放一个素材；allowTransition=false 用于恢复当前画面/重新布局，不播放切换动画。 */
    private void playInternal(Plan.Item item, File cacheFile, Plan.Slot slot,
                              boolean allowTransition, boolean forceLoop) {
        if (item == null) return;
        currentItem = item;
        currentCacheFile = cacheFile;
        currentSlot = slot;
        currentForceLoop = forceLoop;
        String mode = allowTransition ? resolveTransition(item, slot) : com.addispatcher.tv.core.Transition.NONE;
        // 先中断上一轮进行中的过渡（摘掉旧快照，当前画面仍在容器里），再截取旧画面快照，
        // 之后才释放句柄、清容器、加新视图，最后跑过渡动画。
        cancelTransition();
        final int generation = playbackGeneration;
        if (TransitionAnimator.enabled(mode)) transition.captureSnapshot();
        // 先释放上一个视频句柄，再移除视图，避免 Surface 销毁时 MediaPlayer 仍在播。
        if (currentVideo != null) {
            releaseQuietly(currentVideo);
            currentVideo = null;
        }
        clearContainer();
        currentScaleConfig = resolveScaleConfig(item, slot);
        currentItemMuted = item.muted;
        applyRotation(resolveRotation(item.rotation));
        switch (item.type) {
            case 1:
                playImage(item, cacheFile);
                break;
            case 2:
                playVideo(item, cacheFile, forceLoop);
                break;
            case 3:
                playWeb(item);
                break;
        }
        if (TransitionAnimator.enabled(mode)) {
            // 视频画面要等 TextureView 就绪才出现；过渡统一延迟到下一帧布局完成后再跑，
            // 保证新视图已完成测量（滑入距离、缩放中心计算依赖真实尺寸）。
            final int dur = effectiveTransitionDuration(item, slot);
            transitionRunning = true;
            // 移除上一次播放可能残留的重置回调，避免旧 postDelayed 把新动画的标志提前清掉。
            container.removeCallbacks(transitionResetRunnable);
            container.post(() -> {
                if (generation != playbackGeneration || paused) return;
                transition.apply(mode, dur);
                // 动画时长 + 布局余量后放开预览截图；用具名 Runnable，活动销毁导致的
                // 回调丢失也能在下次 play() 开头通过 removeCallbacks+赋值自愈。
                container.postDelayed(transitionResetRunnable, dur + 100);
            });
        }
    }

    private void cancelTransition() {
        playbackGeneration++;
        if (container != null) container.removeCallbacks(transitionResetRunnable);
        transitionRunning = false;
        transition.cancelAll();
    }

    /** 过渡结束标志复位（具名 Runnable：play() 开头 removeCallbacks 防串场）。 */
    private final Runnable transitionResetRunnable = () -> transitionRunning = false;

    /** 过渡时长：素材级 > 设备级 > 时段/策略级 > 全局默认。 */
    private int effectiveTransitionDuration(Plan.Item item, Plan.Slot slot) {
        if (item != null && item.transitionDuration > 0) {
            return com.addispatcher.tv.core.Transition.normalizeDuration(item.transitionDuration);
        }
        if (Config.transitionDuration > 0) {
            return com.addispatcher.tv.core.Transition.normalizeDuration(Config.transitionDuration);
        }
        if (slot != null && slot.defaultTransitionDuration > 0) {
            return com.addispatcher.tv.core.Transition.normalizeDuration(slot.defaultTransitionDuration);
        }
        return com.addispatcher.tv.core.Transition.normalizeDuration(Config.defaultTransitionDurationMs);
    }

    /** 预览截图用：过渡动画是否进行中（动画期间截图会拍到接近透明的黑帧）。 */
    public static boolean isTransitionRunning() {
        return transitionRunning;
    }

    private static volatile boolean transitionRunning = false;

    /**
     * 解析过渡动画，优先级与显示比例 scale_config 完全一致：
     * 1. 素材级（策略 item 的 transition 字段，可为 "none" 显式硬切）
     * 2. 设备级（MQTT transition 指令，持久化；transitionPersisted 才生效）
     * 3. 时段级（slot 的 default_transition）
     * 4. 全局默认（bootstrap default_transition）
     */
    private String resolveTransition(Plan.Item item, Plan.Slot slot) {
        String slotMode = slot == null ? null
                : com.addispatcher.tv.core.Transition.normalize(slot.defaultTransition, null);
        return com.addispatcher.tv.core.Transition.resolve(
                item == null ? null : item.transition,
                Config.transitionPersisted ? Config.transitionMode : null,
                slotMode,
                Config.defaultTransitionMode);
    }

    /**
     * 解析素材的显示比例，优先级：
     * 1. 设备级（后台单独对该设备下发的 scale_mode，已持久化）
     * 2. 策略素材级（策略里为单个素材设置的显示比例）
     * 3. 默认铺满拉伸
     */
    private com.addispatcher.tv.core.ScaleConfig resolveScaleConfig(Plan.Item item, Plan.Slot slot) {
        com.addispatcher.tv.core.ScaleConfig planCfg = slot == null ? null : slot.defaultScaleConfig;
        return com.addispatcher.tv.core.ScaleConfig.resolve(
                item == null ? null : item.scaleConfig,
                Config.scaleConfigSet ? Config.scaleConfig : null,
                planCfg,
                Config.defaultScaleConfig);
    }

    /** 旋转优先级：设备级远程覆盖 > 素材级配置 > 系统默认。 */
    public int effectiveRotation() {
        return resolveRotation(0);
    }

    private int resolveRotation(int itemRotation) {
        if (Config.deviceRotation >= 0) return Config.deviceRotation;
        int item = com.addispatcher.tv.core.Config.normalizeRotation(itemRotation, -1);
        if (item >= 0) return item;
        return Config.defaultRotation;
    }

    private void playImage(Plan.Item item, File f) {
        imageView = new ImageView(ctx);
        imageView.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        // 铺满拉伸(FIT_XY) 或 等比缩放(FIT_CENTER)，由设备级/策略级设置决定。
        applyImageLayout();
        imageView.setBackgroundColor(Color.BLACK);
        container.addView(imageView);
        int reqW = ctx.getResources().getDisplayMetrics().widthPixels;
        int reqH = ctx.getResources().getDisplayMetrics().heightPixels;
        android.graphics.Bitmap bmp = BitmapLoader.load(f, reqW, reqH);
        if (bmp != null) {
            imageView.setImageBitmap(bmp);
        } else if (listener != null) {
            listener.onError(item, "图片解码失败");
        }
    }

    /** 切换显示配置（后台下发 scale_mode 命令），立即作用于当前画面。 */
    public void setFillScreen(boolean fill) {
        setScaleConfig(fill ? com.addispatcher.tv.core.ScaleConfig.fill() : null);
    }

    /** 兼容旧调用；开发阶段已统一使用 scale_config。 */
    public void setScaleMode(String mode) {
        setScaleConfig("fit".equals(mode) ? null : com.addispatcher.tv.core.ScaleConfig.fill());
    }

    /** 切换显示配置，null 表示恢复默认全屏。 */
    public void setScaleConfig(com.addispatcher.tv.core.ScaleConfig cfg) {
        currentScaleConfig = cfg == null ? com.addispatcher.tv.core.ScaleConfig.fill() : cfg;
        applyImageLayout();
        if (currentSurface != null) applyVideoLayout(currentVideo);
    }

    private void applyImageLayout() {
        if (imageView == null) return;
        int sw = ctx.getResources().getDisplayMetrics().widthPixels;
        int sh = ctx.getResources().getDisplayMetrics().heightPixels;
        int[] rect = currentScaleConfig.targetRect(sw, sh);
        if (rect == null) {
            imageView.setLayoutParams(new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            imageView.setScaleType(ImageView.ScaleType.FIT_CENTER);
            return;
        }
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(rect[2], rect[3]);
        lp.gravity = android.view.Gravity.CENTER;
        imageView.setLayoutParams(lp);
        imageView.setScaleType(ImageView.ScaleType.FIT_CENTER);
    }

    private void playVideo(final Plan.Item item, File f, final boolean forceLoop) {
        if (f == null || !f.exists()) {
            if (listener != null) listener.onError(item, "视频文件不存在");
            return;
        }
        currentVideoFile = f;
        // 关键：每次都新建 MediaPlayer，不复用。
        // 复用时旧句柄绑定的 Surface 已被 removeAllViews 销毁，新 Surface 尚未创建就
        // setSurface + start，Android 4.4 会立即回调 onError，表现为视频"一闪而过"。
        final FrameLayout holder = new FrameLayout(ctx);
        holder.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        holder.setBackgroundColor(Color.BLACK);
        container.addView(holder);

        // 用 TextureView 替代 SurfaceView：TextureView 参与 View 绘制层级，
        // 根 View 截图（预览上传）能捕获到真实视频帧，而 SurfaceView 只会截到黑块。
        final android.view.TextureView tv = new android.view.TextureView(ctx);
        tv.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        holder.addView(tv);
        currentSurface = tv;

        final MediaPlayer mp = new MediaPlayer();
        currentVideo = mp;

        // SurfaceTexture 回调只服务「本次播放」：用递增代号屏蔽旧视图的迟到回调，
        // 否则切策略后旧 TextureView 的回调可能去 prepareAsync 一个已释放的 MediaPlayer。
        final int gen = ++videoGeneration;
        final boolean[] prepared = {false};
        final boolean[] preparing = {false};
        final boolean[] bound = {false};
        // setDataSource 完成标记：bind 里的 prepareAsync 必须在此之后才允许调用，
        // 否则 TextureView 首绘早于主流程时会对 Idle 状态的 MediaPlayer 提前 prepare（IllegalStateException/-38）。
        final boolean[] dataSourceSet = {false};
        final android.graphics.SurfaceTexture[] boundTexture = {null};

        final android.view.TextureView.SurfaceTextureListener l = new android.view.TextureView.SurfaceTextureListener() {
            @Override public void onSurfaceTextureAvailable(android.graphics.SurfaceTexture st, int width, int height) {
                bind(st, width, height);
            }
            // 尺寸变化也重绑一次：部分 4.4 ROM 只在 changed 时才给出有效 SurfaceTexture。
            @Override public void onSurfaceTextureSizeChanged(android.graphics.SurfaceTexture st, int width, int height) {
                bind(st, width, height);
            }
            @Override public boolean onSurfaceTextureDestroyed(android.graphics.SurfaceTexture st) {
                // Surface 销毁必须解绑，否则 MediaPlayer 持有失效 Surface 会立刻回调 onError。
                bound[0] = false;
                boundTexture[0] = null;
                if (gen != videoGeneration) return true;
                try { mp.setSurface(null); } catch (Exception ignored) {}
                return true;
            }
            @Override public void onSurfaceTextureUpdated(android.graphics.SurfaceTexture st) {
                // 每帧渲染回调（UI 线程）：预览帧缓存窗口打开时抓一帧给截图链路。
                // 在回调路径上 getBitmap 比 PreviewCapture 的外部轮询更可靠（部分 ROM
                // 外部轮询拿花屏/黑帧，回调路径正常）；帧率 1fps，省电且够预览用。
                if (!previewFrameWanted) return;
                previewFrameWanted = false;
                try {
                    Bitmap b = tv == null ? null : tv.getBitmap();
                    if (b != null && !b.isRecycled()) {
                        Bitmap old = previewFrame.getAndSet(b);
                        if (old != null && !old.isRecycled()) old.recycle();
                    }
                } catch (Throwable ignored) {}
            }

            /** 绑定 Surface 并按当前阶段决定「异步准备」还是「恢复播放」。 */
            private void bind(android.graphics.SurfaceTexture st, int width, int height) {
                if (gen != videoGeneration || released || currentVideo != mp) return;
                if (st == null) return;
                try {
                    if (bound[0] && boundTexture[0] == st) {
                        if (prepared[0] && !paused && !mp.isPlaying()) mp.start();
                        else prepareIfNeeded();
                        return;
                    }
                    // 注意：不要调用 setDefaultBufferSize —— 该 ROM 上改变缓冲区尺寸
                    // 会破坏解码器→SurfaceTexture 的输出路径（实测引入 -38 与全黑帧），
                    // 保持 TextureView 默认缓冲行为。
                    android.view.Surface surface = new android.view.Surface(st);
                    try { mp.setSurface(surface); } finally { surface.release(); }
                    bound[0] = true;
                    boundTexture[0] = st;
                    if (prepared[0] && !paused && !mp.isPlaying()) {
                        // Surface 重建（息屏/尺寸变化）后重新出画面，音频不断。
                        mp.start();
                    } else {
                        prepareIfNeeded();
                    }
                } catch (Exception e) {
                    preparing[0] = false;
                    Logs.e("video bind surface failed", e);
                    if (listener != null) listener.onError(item, e.getMessage());
                }
            }

            /** 防止 TextureView available/sizeChanged 多次回调重复 prepareAsync，触发 API -38。 */
            private void prepareIfNeeded() throws IllegalStateException {
                if (prepared[0] || preparing[0] || !dataSourceSet[0]) return;
                preparing[0] = true;
                mp.prepareAsync();
            }
        };
        tv.setSurfaceTextureListener(l);
        currentSurfaceListener = l;

        try {
            // setDataSource 可以在 Surface 就绪前调用。
            mp.setDataSource(f.getAbsolutePath());
            dataSourceSet[0] = true;
            mp.setAudioStreamType(AudioManager.STREAM_MUSIC);
            mp.setLooping(item.loop || forceLoop);
            mp.setOnPreparedListener(p -> {
                if (gen != videoGeneration || released || currentVideo != p) return;
                preparing[0] = false;
                prepared[0] = true;
                applyVolume(p, item);
                // 视频尺寸已知后再按显示比例布局（等比缩放时留黑边）。
                applyVideoLayout(p);
                if (!paused && bound[0]) {
                    try {
                        p.start();
                    } catch (Exception e) {
                        Logs.e("video start failed", e);
                        if (listener != null) listener.onError(item, e.getMessage());
                    }
                }
            });
            mp.setOnErrorListener((p, what, extra) -> {
                if (gen != videoGeneration || released || currentVideo != p) return true;
                preparing[0] = false;
                String err = "video error " + what + "/" + extra;
                Logs.e(err + " hash=" + item.assetHash, null);
                releaseQuietly(p);
                if (currentVideo == p) currentVideo = null;
                if (listener != null) listener.onError(item, err);
                return true;
            });
            // 非循环播放结束后立即切下一个；单素材由 forceLoop 强制循环，不重新触发切换动画。
            mp.setOnCompletionListener(p -> {
                if (gen != videoGeneration || released || currentVideo != p) return;
                if (!item.loop && !forceLoop && listener != null) listener.onVideoDurationReached(item);
            });
        } catch (Exception e) {
            Logs.e("video prepare failed", e);
            try { tv.setSurfaceTextureListener(null); } catch (Exception ignored) {}
            releaseQuietly(mp);
            currentVideo = null;
            if (listener != null) listener.onError(item, e.getMessage());
            return;
        }

        // SurfaceTexture 可能已经就绪（视图复用到新容器、或回调早于 setListener 触发）：
        // 主动走一遍同样的绑定流程，否则会一直黑屏等一个不会到来的 onSurfaceTextureAvailable。
        if (tv.isAvailable()) {
            l.onSurfaceTextureAvailable(tv.getSurfaceTexture(), tv.getWidth(), tv.getHeight());
        }
    }

    private void applyVolume(MediaPlayer mp, Plan.Item item) {
        // 素材自身标记静音时，无论设备级远程音量如何设置，都必须静音。
        if (item != null && item.muted) {
            mp.setVolume(0f, 0f);
            return;
        }
        // 设备级音量（后台单独下发并持久化）优先于策略里素材的音量。
        if (Config.deviceVolume >= 0) {
            float v = Config.deviceMuted ? 0f : Config.deviceVolume / 100f;
            mp.setVolume(v, v);
            return;
        }
        float v = item == null ? 80f / 100f : item.volume / 100f;
        mp.setVolume(v, v);
    }

    /**
     * 调节设备音量（后台 volume 指令）：
     * - 同时调整系统媒体音量（电视/盒子更可靠）与播放器内部音量（手机 ROM 兼容）。
     * - 完成后持久化，重启 App 依然生效。
     */
    public void setDeviceVolume(int volume, boolean muted) {
        Config.saveDeviceVolume(ctx, volume, muted);
        int vol = Math.max(0, Math.min(100, volume));
        // 系统媒体音量：电视端通常映射到功放/面板音量。
        try {
            AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
            if (am != null) {
                int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
                int target = muted ? 0 : Math.round(max * vol / 100f);
                am.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0);
            }
        } catch (Exception e) {
            Logs.w("setStreamVolume failed: " + e.getMessage());
        }
        // 播放器内部音量：部分手机 ROM 只认播放器音量，二者同时设置覆盖更多机型。
        if (currentVideo != null) {
            float v = (muted || currentItemMuted) ? 0f : vol / 100f;
            try { currentVideo.setVolume(v, v); } catch (Exception ignored) {}
        }
    }

    /** 视频显示比例：fill 铺满拉伸，fit 等比缩放居中（留黑边）。 */
    private void applyVideoLayout(MediaPlayer mp) {
        if (mp == null || currentSurface == null) return;
        int vw = 0, vh = 0;
        try {
            vw = mp.getVideoWidth();
            vh = mp.getVideoHeight();
        } catch (Exception ignored) {}
        int screenW = ctx.getResources().getDisplayMetrics().widthPixels;
        int screenH = ctx.getResources().getDisplayMetrics().heightPixels;
        int[] target = currentScaleConfig.targetRect(screenW, screenH);
        if ("fill".equals(currentScaleConfig.mode)) {
            currentSurface.setLayoutParams(new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            return;
        }
        int regionX = 0, regionY = 0, regionW = screenW, regionH = screenH;
        if (target != null) {
            regionX = target[0]; regionY = target[1]; regionW = target[2]; regionH = target[3];
        }
        if (vw <= 0 || vh <= 0) {
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(regionW, regionH);
            lp.gravity = android.view.Gravity.CENTER;
            currentSurface.setLayoutParams(lp);
            return;
        }
        float scale = Math.min((float) regionW / vw, (float) regionH / vh);
        int w = Math.round(vw * scale);
        int h = Math.round(vh * scale);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(w, h);
        lp.gravity = android.view.Gravity.CENTER;
        currentSurface.setLayoutParams(lp);
    }

    private void playWeb(final Plan.Item item) {
        // 复用已缓存的 WebView（含预热过的）。
        WebView cached = webViews.get(item.url);
        if (cached != null) {
            webView = cached;
        } else {
            webView = createWebView(item);
            webViews.put(item.url, webView);
            webView.loadUrl(item.url);
        }
        // 确保已加入容器（预热时可能未加入）。
        if (webView.getParent() == null) {
            container.addView(webView);
        }
        webView.setVisibility(View.VISIBLE);
        webView.onResume();
        // 检测点击（tap），不拦截滑动：让 root 的 onClick 也能在网页上生效。
        webView.setOnTouchListener((v, event) -> {
            if (event.getAction() == android.view.MotionEvent.ACTION_UP && webTapListener != null) {
                webTapListener.onWebTap();
            }
            return false; // 返回 false，让 WebView 继续处理滑动/滚动。
        });
    }

    /** 播放方向：主页面也使用系统方向重布局，保证控制栏、WebView 和预览坐标一致。 */
    private void applyRotation(int rotation) {
        if (ctx instanceof android.app.Activity) {
            com.addispatcher.tv.core.UiRotation.applySystemOrientation((android.app.Activity) ctx, rotation);
        }
    }

    /** 返回键优先由网页处理：有历史则回退，返回 true。 */
    public boolean handleBack() {
        if (webView != null && webView.getVisibility() == View.VISIBLE && webView.canGoBack()) {
            webView.goBack();
            return true;
        }
        return false;
    }

    /**
     * 向当前网页的输入框写入文字并提交（后台遥控文字输入）。
     * 同时查找 input/textarea/contenteditable，填入后触发 input/change 事件与回车提交。
     */
    public void injectWebText(final String text) {
        if (webView == null || webView.getVisibility() != View.VISIBLE || text == null) return;
        final String script = "(function(){"
                + "var t=" + new com.google.gson.Gson().toJson(text) + ";"
                + "var e=document.activeElement;"
                + "if(!e||!/^(INPUT|TEXTAREA)$/.test(e.tagName)&&!e.isContentEditable){"
                + "e=document.querySelector('input:not([type=hidden]),textarea,[contenteditable=true]');}"
                + "if(!e)return false;"
                + "if(e.isContentEditable){e.textContent=t;}else{e.value=t;}"
                + "e.dispatchEvent(new Event('input',{bubbles:true}));"
                + "e.dispatchEvent(new Event('change',{bubbles:true}));"
                + "if(e.form&&typeof e.form.requestSubmit==='function'){e.form.requestSubmit();}"
                + "else{e.dispatchEvent(new KeyboardEvent('keydown',{key:'Enter',keyCode:13,bubbles:true}));"
                + "e.dispatchEvent(new KeyboardEvent('keyup',{key:'Enter',keyCode:13,bubbles:true}));}"
                + "return true;})()";
        webView.post(() -> {
            try { webView.evaluateJavascript(script, null); } catch (Exception ignored) {}
        });
    }

    /** 网页点击回调（用于呼出设置栏）。 */
    public interface WebTapListener {
        void onWebTap();
    }
    private WebTapListener webTapListener;
    public void setWebTapListener(WebTapListener l) { this.webTapListener = l; }

    /** 预热网页：提前创建并加载渲染，切换时直接展示。 */
    public void prewarmWeb(final Plan.Item item) {
        if (item == null || item.url == null || item.url.isEmpty()) return;
        if (webViews.containsKey(item.url)) return; // 已预热
        final WebView wv = createWebView(item);
        webViews.put(item.url, wv);
        // 隐藏预热（不加入容器，仅后台渲染）。
        wv.setVisibility(View.GONE);
        wv.loadUrl(item.url);
    }

    private WebView createWebView(final Plan.Item item) {
        final WebView wv = new WebView(ctx);
        wv.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        wv.setBackgroundColor(Color.BLACK);
        wv.getSettings().setJavaScriptEnabled(true);
        wv.getSettings().setDomStorageEnabled(true);
        wv.setWebViewClient(new WebViewClient() {
            @Override
            public void onReceivedError(WebView view, int errorCode, String description, String failingUrl) {
                Logs.e("webview error " + errorCode + " " + description, null);
                retryWeb(item, 1);
            }
            @Override
            public void onPageFinished(WebView view, String url) {
                Logs.i("webview page finished " + url);
            }
        });
        return wv;
    }

    /** WebView 加载失败重试（最多 2 次）。 */
    private void retryWeb(final Plan.Item item, final int attempt) {
        if (released || webView == null) return;
        if (attempt > 2) {
            Logs.e("webview retry exhausted", null);
            if (listener != null) listener.onError(item, "网页加载失败");
            return;
        }
        // 延迟重试。
        webView.postDelayed(() -> {
            if (released || webView == null) return;
            Logs.i("webview retry " + attempt);
            webView.loadUrl(item.url);
        }, 2000 * attempt);
    }

    /** 清空容器（视频句柄由 releaseAll/stopCurrent 负责释放）。 */
    private void clearContainer() {
        // 先摘掉 TextureView 回调，切断旧 View → MediaPlayer → Activity 的引用链。
        if (currentSurface instanceof android.view.TextureView && currentSurfaceListener != null) {
            try { ((android.view.TextureView) currentSurface).setSurfaceTextureListener(null); } catch (Exception ignored) {}
        }
        currentSurfaceListener = null;
        if (webView != null) {
            try { webView.stopLoading(); } catch (Exception ignored) {}
            try { webView.onPause(); } catch (Exception ignored) {}
            webView = null;
        }
        if (container != null) {
            container.removeAllViews();
        }
        imageView = null;
        currentSurface = null;
        currentVideoFile = null;
        // 素材切换：旧视频的预览缓存帧已失效，立即丢弃，防止截图链路拿到旧素材画面。
        Bitmap stale = previewFrame.getAndSet(null);
        if (stale != null && !stale.isRecycled()) stale.recycle();
    }

    /** 释放当前显示资源（容器 + 当前视频停止）。 */
    public void stopCurrent() {
        // 先停当前视频再清容器，避免 Surface 销毁后 MediaPlayer 仍处于 playing。
        cancelTransition();
        if (currentVideo != null) {
            try { currentVideo.pause(); } catch (Exception ignored) {}
            releaseQuietly(currentVideo);
            currentVideo = null;
        }
        clearContainer();
        currentItem = null;
        currentCacheFile = null;
        currentSlot = null;
        currentForceLoop = false;
    }

    /** 释放全部资源（新策略切换时调用）：关闭所有视频句柄 + WebView。 */
    public void releaseAll() {
        released = true;
        // 递增代号：让所有旧 Surface 回调立刻失效，避免它们操作已释放的 MediaPlayer。
        videoGeneration++;
        // 中断进行中的过渡动画，摘掉旧画面快照。
        cancelTransition();
        // 先停/释放当前视频，再移除视图。
        if (currentVideo != null) {
            releaseQuietly(currentVideo);
            currentVideo = null;
        }
        clearContainer();
        for (MediaPlayer mp : videoPlayers.values()) {
            releaseQuietly(mp);
        }
        videoPlayers.clear();
        for (WebView wv : webViews.values()) {
            try { wv.stopLoading(); } catch (Exception ignored) {}
            try { wv.onPause(); } catch (Exception ignored) {}
            try { wv.removeAllViews(); } catch (Exception ignored) {}
            try { wv.destroy(); } catch (Exception ignored) {}
        }
        webViews.clear();
        currentItem = null;
        currentCacheFile = null;
        currentSlot = null;
        currentForceLoop = false;
        // 释放完成后再放开：后续新播放会新建 Surface 回调，使用新的代号。
        released = false;
    }

    private void releaseQuietly(MediaPlayer mp) {
        try { mp.stop(); } catch (Exception ignored) {}
        try { mp.release(); } catch (Exception ignored) {}
    }

    /**
     * Activity 从设置页/后台回到前台时恢复当前画面。
     * TextureView 在部分 ROM 上会在 Activity 切换期间销毁并重建；若容器已经空了，
     * 仅调用 MediaPlayer.start() 不会重新创建视图，必须用当前素材无动画重播一次。
     */
    public void restoreAfterResume() {
        paused = false;
        if (released || currentItem == null) return;
        boolean missingView = container == null || container.getChildCount() == 0;
        boolean missingVideo = currentItem.type == 2 && currentVideo == null;
        if (missingView || missingVideo) {
            Logs.i("restore playback after resume, missingView=" + missingView
                    + ", missingVideo=" + missingVideo);
            playInternal(currentItem, currentCacheFile, currentSlot, false, currentForceLoop);
            return;
        }
        if (currentVideo != null && currentSurface != null && currentSurfaceListener != null
                && currentSurface.isAvailable()) {
            // 不直接 start()：Surface 可能重建，prepareAsync 也可能仍未结束。
            currentSurfaceListener.onSurfaceTextureAvailable(currentSurface.getSurfaceTexture(),
                    currentSurface.getWidth(), currentSurface.getHeight());
        }
        if (webView != null) webView.onResume();
    }

    public void pause() {
        paused = true;
        cancelTransition();
        if (currentVideo != null) {
            try { currentVideo.pause(); } catch (Exception ignored) {}
        }
        if (webView != null) webView.onPause();
    }

    public void resume() {
        restoreAfterResume();
    }

    public boolean isPlayingVideo() {
        return currentVideo != null && currentVideo.isPlaying();
    }

    public int currentPosition() {
        return currentVideo != null ? currentVideo.getCurrentPosition() : 0;
    }

    public int duration() {
        return currentVideo != null ? currentVideo.getDuration() : 0;
    }

    public void setVolume(int volume, boolean muted) {
        setDeviceVolume(volume, muted);
    }
}
