package com.addispatcher.tv;

import com.addispatcher.tv.core.SettingsIdlePolicy;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class SettingsIdlePolicyTest {
    @Test
    public void defaultIsThreeMinutes() {
        assertEquals(180000L, SettingsIdlePolicy.timeoutMs(null));
    }

    @Test
    public void zeroDisablesAutoReturn() {
        assertEquals(0L, SettingsIdlePolicy.timeoutMs(0));
        assertEquals(0L, SettingsIdlePolicy.timeoutMs(-5));
    }

    @Test
    public void configuredSecondsConvertedToMillis() {
        assertEquals(45000L, SettingsIdlePolicy.timeoutMs(45));
        assertEquals(90000L, SettingsIdlePolicy.timeoutMs("90"));
    }

    @Test
    public void invalidValueFallsBackToDefault() {
        assertEquals(180000L, SettingsIdlePolicy.timeoutMs("abc"));
    }

    @Test
    public void hugeValueClampedTo24Hours() {
        assertEquals(24L * 60 * 60 * 1000, SettingsIdlePolicy.timeoutMs(99999999));
    }
}
