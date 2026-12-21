package com.addispatcher.tv.player;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.drawable.BitmapDrawable;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.AlphaAnimation;
import android.view.animation.Animation;
import android.view.animation.AnimationSet;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.TranslateAnimation;
import android.widget.FrameLayout;
import android.widget.ImageView;

/**
 * 素材切换过渡动画执行器。
 *
 * 原理：play() 清空容器前把旧画面（含 TextureView 视频）draw 成快照 ImageView，
 * 然后对「快照(旧) + 新视图」同时跑 View 动画，结束后移除快照。
 * 用 View 动画（API 1 起就有）而非 ObjectAnimator/TransitionManager，保证 Android 4.4 兼容。
 *
 * 所有动画完成后快照必然被移除；若上层在动画中途再次 play()，
 * cancelSnapshot() 会立即摘掉快照，不残留脏视图。
 */
final class TransitionAnimator {

    interface Host {
        /** 动画容器（快照与新视图的父容器），即 player_container。 */
        FrameLayout container();
    }

    private final Host host;
    /** 旧画面快照；null 表示当前没有进行中的过渡。 */
    private ImageView snapshot;
    private ImageView activeSnapshot;
    private View enteringView;
    /** 进行中的动画轮次：每次 apply 自增，用于屏蔽旧动画的迟到结束回调。 */
    private int generation = 0;

    TransitionAnimator(Host host) {
        this.host = host;
    }

    /** 是否配置了非 none 的过渡。 */
    static boolean enabled(String mode) {
        return mode != null && !com.addispatcher.tv.core.Transition.NONE.equals(mode);
    }

    /**
     * 清空容器前调用：把旧画面截成快照。
     * TextureView 视频不参与软件 Canvas（同 PreviewCapture 的已知问题），
     * 需要先按屏幕位置把视频帧 getBitmap 补画进快照，否则视频切走时会闪黑。
     * 截图失败（ROM 差异 / 空容器 / 内存不足）静默降级为硬切。
     */
    void captureSnapshot() {
        FrameLayout container = host.container();
        if (container == null || container.getWidth() <= 0 || container.getHeight() <= 0) return;
        // 残留快照防御：容器里若还有未移除的旧快照（异常时序下动画结束回调丢失），
        // 直接清掉走硬切，绝不把「快照盖着黑屏」的画面截进新快照，避免黑屏在过渡间传染。
        cancelAll();
        try {
            // RGB_565：快照不透明（黑底），省一半内存（1080p 下约 4MB），老设备防 OOM。
            Bitmap bmp = Bitmap.createBitmap(
                    container.getWidth(), container.getHeight(), Bitmap.Config.RGB_565);
            Canvas c = new Canvas(bmp);
            // 先绘制普通 View 树；TextureView 不参与软件 Canvas，
            // 视频帧必须最后合成，否则 container.draw 会把它覆盖成黑块。
            container.draw(c);
            // 视频（TextureView）帧补画：按 View 在容器内的相对位置合成。
            java.util.List<android.view.TextureView> textures = new java.util.ArrayList<>();
            collectTextureViews(container, textures);
            int[] containerLoc = new int[2];
            container.getLocationOnScreen(containerLoc);
            for (android.view.TextureView tv : textures) {
                Bitmap frame = null;
                try {
                    if (tv.getVisibility() != View.VISIBLE || !tv.isAttachedToWindow()) continue;
                    frame = tv.getBitmap(Math.max(1, tv.getWidth()), Math.max(1, tv.getHeight()));
                    if (frame != null && !frame.isRecycled()) {
                        int[] loc = new int[2];
                        tv.getLocationOnScreen(loc);
                        c.drawBitmap(frame, loc[0] - containerLoc[0], loc[1] - containerLoc[1], null);
                    }
                } catch (Throwable ignored) {
                    // SurfaceTexture 未就绪时 getBitmap 可能失败，跳过本帧。
                } finally {
                    if (frame != null && !frame.isRecycled()) frame.recycle();
                }
            }
            // 其余控件已经由上面的 container.draw 绘制；此处不再重绘容器，
            // 避免把刚合成的视频帧覆盖回黑色 TextureView 区域。
            ImageView iv = new ImageView(container.getContext());
            iv.setLayoutParams(new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            iv.setScaleType(ImageView.ScaleType.FIT_XY);
            iv.setImageBitmap(bmp);
            // 黑底兜底：视频帧未就绪时截图可能带透明区域。
            iv.setBackgroundColor(Color.BLACK);
            snapshot = iv;
        } catch (Throwable t) {
            snapshot = null;
        }
    }

    private static void collectTextureViews(View view, java.util.List<android.view.TextureView> out) {
        if (view == null) return;
        if (view instanceof android.view.TextureView) {
            out.add((android.view.TextureView) view);
            return;
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                collectTextureViews(group.getChildAt(i), out);
            }
        }
    }

    /**
     * 新视图加入容器后调用：启动旧→新过渡动画。
     *
     * 模型：fade/zoom 使用静止旧画面 + 新画面覆盖；slide 使用双层 Push，
     * 旧画面向外推出，新画面从相反方向同步进入，形成真正的推屏效果。
     * 任何时刻画面都有内容，不露黑底。
     *
     * @param mode       Transition 预设名
     * @param durationMs 动画时长（毫秒）
     */
    void apply(final String mode, int durationMs) {
        final FrameLayout container = host.container();
        if (container == null || mode == null) return;
        durationMs = com.addispatcher.tv.core.Transition.normalizeDuration(durationMs);
        final int gen = ++generation;
        final ImageView old = snapshot;
        snapshot = null;
        if (com.addispatcher.tv.core.Transition.NONE.equals(mode) || !enabled(mode)) return;

        // 先取新视图再加快照：避免「跳过 snapshot 字段」的比较被 null 化绕过，
        // 导致入场动画错加到快照上并覆盖掉离场动画（快照永不移除 → 黑屏锁死）。
        final View newView = newestChildExcluding(container, old);
        // 无快照（截图失败/首次播放）或无新视图：硬切，绝不做「从黑淡入」。
        if (old == null || newView == null) {
            removeSnapshot(old);
            return;
        }
        activeSnapshot = old;
        enteringView = newView;

        // 快照铺底（不透明、静止）；新视图在上层做覆盖动画。
        // 注意 addView(old) 会把快照放到最上层 —— 需要它在新视图之下，用索引 0 沉底。
        container.addView(old, 0);
        boolean push = isSlide(mode);
        if (push) {
            old.startAnimation(buildPush(mode, durationMs, container, true));
        }
        Animation enter = push ? buildPush(mode, durationMs, container, false)
                : buildEnter(mode, durationMs, container);
        if (enter == null) {
            // 该模式没有入场动画（理论上不会发生）：立即摘快照硬切。
            cancelAll();
            return;
        }
        final int configuredMs = durationMs;
        enter.setAnimationListener(new Animation.AnimationListener() {
            private long startedMs;
            @Override public void onAnimationStart(Animation a) {
                startedMs = android.os.SystemClock.uptimeMillis();
            }
            @Override public void onAnimationRepeat(Animation a) {}
            @Override public void onAnimationEnd(Animation a) {
                if (gen != generation) return;
                long elapsedMs = android.os.SystemClock.uptimeMillis() - startedMs;
                com.addispatcher.tv.core.Logs.d("transition complete mode=" + mode
                        + " configuredMs=" + configuredMs + " elapsedMs=" + elapsedMs);
                container.post(() -> {
                    if (gen != generation) return;
                    cancelAll();
                });
            }
        });
        newView.startAnimation(enter);
    }

    /** 容器内除 skip 外的最后一个子视图（即本次新加的播放视图）。 */
    private View newestChildExcluding(FrameLayout container, View skip) {
        for (int i = container.getChildCount() - 1; i >= 0; i--) {
            View child = container.getChildAt(i);
            if (child != null && child != skip) return child;
        }
        return null;
    }

    private static boolean isSlide(String mode) {
        return com.addispatcher.tv.core.Transition.SLIDE_LEFT.equals(mode)
                || com.addispatcher.tv.core.Transition.SLIDE_RIGHT.equals(mode)
                || com.addispatcher.tv.core.Transition.SLIDE_UP.equals(mode)
                || com.addispatcher.tv.core.Transition.SLIDE_DOWN.equals(mode);
    }

    /** 双层推屏动画：new=true 时新画面从外向内，old=true 时旧画面向外推出。 */
    private Animation buildPush(String mode, int d, FrameLayout container, boolean old) {
        AnimationSet set = new AnimationSet(true);
        set.setDuration(d);
        set.setInterpolator(new DecelerateInterpolator());
        int dx = 0, dy = 0;
        if (com.addispatcher.tv.core.Transition.SLIDE_LEFT.equals(mode)) dx = 1;
        else if (com.addispatcher.tv.core.Transition.SLIDE_RIGHT.equals(mode)) dx = -1;
        else if (com.addispatcher.tv.core.Transition.SLIDE_UP.equals(mode)) dy = 1;
        else if (com.addispatcher.tv.core.Transition.SLIDE_DOWN.equals(mode)) dy = -1;
        int w = container.getWidth(), h = container.getHeight();
        if (w <= 0) w = 1920;
        if (h <= 0) h = 1080;
        // 新画面：dx*w -> 0；旧画面：0 -> -dx*w。
        TranslateAnimation t = old
                ? new TranslateAnimation(Animation.ABSOLUTE, 0, Animation.ABSOLUTE, -dx * w,
                        Animation.ABSOLUTE, 0, Animation.ABSOLUTE, -dy * h)
                : new TranslateAnimation(Animation.ABSOLUTE, dx * w, Animation.ABSOLUTE, 0,
                        Animation.ABSOLUTE, dy * h, Animation.ABSOLUTE, 0);
        // AnimationSet 的时长在部分 Android 4.4 ROM 上不会可靠地下传给子动画，
        // 显式设置子动画时长，确保后台配置的 150–1000ms 真正作用于推屏过程。
        t.setDuration(d);
        set.addAnimation(t);
        return set;
    }

    /** 新画面入场动画；slide 模式由 buildPush 提供双层推屏。 */
    private Animation buildEnter(String mode, int d, FrameLayout container) {
        AnimationSet set = new AnimationSet(true);
        set.setDuration(d);
        // 两层推屏使用同一缓动曲线，避免新画面和旧画面分离。
        set.setInterpolator(new DecelerateInterpolator());
        if (com.addispatcher.tv.core.Transition.FADE.equals(mode)) {
            AlphaAnimation a = new AlphaAnimation(0f, 1f);
            a.setDuration(d);
            a.setInterpolator(new com.addispatcher.tv.core.EaseOutInterpolator());
            set.addAnimation(a);
            return set;
        }
        if (com.addispatcher.tv.core.Transition.ZOOM.equals(mode)) {
            AlphaAnimation a = new AlphaAnimation(0f, 1f);
            a.setDuration(d);
            set.addAnimation(a);
            android.view.animation.ScaleAnimation scale = new android.view.animation.ScaleAnimation(
                    0.7f, 1f, 0.7f, 1f,
                    Animation.RELATIVE_TO_SELF, 0.5f,
                    Animation.RELATIVE_TO_SELF, 0.5f);
            scale.setDuration(d);
            set.addAnimation(scale);
            return set;
        }
        int dx = 0, dy = 0;
        if (com.addispatcher.tv.core.Transition.SLIDE_LEFT.equals(mode)) dx = 1;
        else if (com.addispatcher.tv.core.Transition.SLIDE_RIGHT.equals(mode)) dx = -1;
        else if (com.addispatcher.tv.core.Transition.SLIDE_UP.equals(mode)) dy = 1;
        else if (com.addispatcher.tv.core.Transition.SLIDE_DOWN.equals(mode)) dy = -1;
        if (dx == 0 && dy == 0) return null;
        int w = container.getWidth(), h = container.getHeight();
        if (w <= 0) w = 1920;
        if (h <= 0) h = 1080;
        TranslateAnimation t = new TranslateAnimation(
                Animation.ABSOLUTE, dx * w,
                Animation.ABSOLUTE, 0,
                Animation.ABSOLUTE, dy * h,
                Animation.ABSOLUTE, 0);
        t.setDuration(d);
        set.addAnimation(t);
        return set;
    }

    /** 立即摘掉快照并释放截图内存（中断动画）。幂等、可传 null。 */
    private void removeSnapshot(ImageView old) {
        if (old == null) return;
        try {
            old.clearAnimation();
            if (old.getParent() instanceof ViewGroup) {
                ((ViewGroup) old.getParent()).removeView(old);
            }
            android.graphics.drawable.Drawable d = old.getDrawable();
            if (d instanceof BitmapDrawable) {
                Bitmap b = ((BitmapDrawable) d).getBitmap();
                if (b != null && !b.isRecycled()) b.recycle();
            }
        } catch (Exception ignored) {}
    }

    /** 中断当前过渡（新的一次 play 开始时调用）。 */
    void cancelAll() {
        generation++;
        if (enteringView != null) enteringView.clearAnimation();
        enteringView = null;
        removeSnapshot(activeSnapshot);
        activeSnapshot = null;
        ImageView old = snapshot;
        snapshot = null;
        removeSnapshot(old);
    }
}
