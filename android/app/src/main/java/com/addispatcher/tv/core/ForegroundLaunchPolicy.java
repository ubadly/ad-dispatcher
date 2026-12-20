package com.addispatcher.tv.core;

public final class ForegroundLaunchPolicy {
    private ForegroundLaunchPolicy() {}

    /** SDK <= 28 always tries direct launch; SDK >= 29 only with COSU/device-owner opt-in. */
    public static boolean shouldTryDirectLaunch(int sdkInt, boolean canBackgroundLaunch) {
        if (sdkInt <= 28) return true;
        return canBackgroundLaunch;
    }
}
