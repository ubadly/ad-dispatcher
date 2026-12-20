package com.addispatcher.tv.core;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class ForegroundLaunchPolicyTest {
    @Test
    public void oldSdkAlwaysTriesDirectLaunch() {
        assertTrue(ForegroundLaunchPolicy.shouldTryDirectLaunch(19, false));
        assertTrue(ForegroundLaunchPolicy.shouldTryDirectLaunch(28, false));
    }

    @Test
    public void newSdkRequiresExplicitOptIn() {
        assertFalse(ForegroundLaunchPolicy.shouldTryDirectLaunch(29, false));
        assertFalse(ForegroundLaunchPolicy.shouldTryDirectLaunch(36, false));
        assertTrue(ForegroundLaunchPolicy.shouldTryDirectLaunch(29, true));
        assertTrue(ForegroundLaunchPolicy.shouldTryDirectLaunch(36, true));
    }
}
