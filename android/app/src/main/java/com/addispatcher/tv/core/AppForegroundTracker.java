package com.addispatcher.tv.core;

import android.app.Activity;

import java.lang.ref.WeakReference;

/** Tracks the currently resumed app activity and whether one of the app activities is in foreground. */
public final class AppForegroundTracker {
    private AppForegroundTracker() {}

    private static volatile int resumedCount = 0;
    private static volatile WeakReference<Activity> resumedActivity = new WeakReference<Activity>(null);

    public static void onActivityResumed(Activity activity) {
        resumedCount++;
        if (resumedCount < 0) resumedCount = 0;
        if (activity != null) resumedActivity = new WeakReference<Activity>(activity);
    }

    public static void onActivityPaused(Activity activity) {
        resumedCount--;
        if (resumedCount < 0) resumedCount = 0;
        Activity current = resumedActivity.get();
        if (activity != null && current == activity) {
            resumedActivity = new WeakReference<Activity>(null);
        }
    }

    public static boolean isForeground() {
        return resumedCount > 0;
    }

    /** 当前前台 Activity（弱引用）；用于屏幕预览实时抓取当前页面。 */
    public static Activity currentActivity() {
        return resumedActivity.get();
    }
}
