package com.addispatcher.tv.core;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class RemoteDirectionPolicyTest {
    @Test
    public void settingsUsesNativeScrollNavigation() {
        assertTrue(RemoteDirectionPolicy.useNativeScrollNavigation(true));
        assertFalse(RemoteDirectionPolicy.useNativeScrollNavigation(false));
    }
}
