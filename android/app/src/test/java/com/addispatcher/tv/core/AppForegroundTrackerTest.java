package com.addispatcher.tv.core;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class AppForegroundTrackerTest {
    @Test
    public void tracksNestedActivityResumePause() {
        assertFalse(AppForegroundTracker.isForeground());
        AppForegroundTracker.onActivityResumed(null);
        assertTrue(AppForegroundTracker.isForeground());
        AppForegroundTracker.onActivityResumed(null);
        AppForegroundTracker.onActivityPaused(null);
        assertTrue(AppForegroundTracker.isForeground());
        AppForegroundTracker.onActivityPaused(null);
        assertFalse(AppForegroundTracker.isForeground());
    }

    @Test
    public void pauseWhenNotResumedDoesNotGoNegative() {
        AppForegroundTracker.onActivityPaused(null);
        assertFalse(AppForegroundTracker.isForeground());
    }
}
