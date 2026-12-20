package com.addispatcher.tv.core;

import android.view.animation.Interpolator;

/**
 * 缓出曲线（近似 cubic ease-out）：起步快、收尾极缓，TV 端过渡观感柔顺。
 * 纯数学实现，不依赖 View/NineOldAndroids，API 19 直接可用。
 * f(t) = 1 - (1-t)^3
 */
public final class EaseOutInterpolator implements Interpolator {
    @Override
    public float getInterpolation(float t) {
        t = Math.max(0f, Math.min(1f, t));
        float inv = 1f - t;
        return 1f - inv * inv * inv;
    }
}
