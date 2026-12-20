package com.addispatcher.tv.core;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class DeviceNameHelperTest {
    @Test
    public void appendsFirstSixSnCharactersExactlyOnce() {
        assertEquals("REDMI Turbo 5 Max-6f6585", DeviceNameHelper.withSnSuffix("REDMI Turbo 5 Max", "6f6585abcdef"));
        assertEquals("REDMI Turbo 5 Max-6f6585", DeviceNameHelper.withSnSuffix("REDMI Turbo 5 Max-6f6585", "6f6585abcdef"));
    }

    @Test
    public void shortSnUsesAllAvailableCharacters() {
        assertEquals("POCO F2 Pro-abc12", DeviceNameHelper.withSnSuffix("POCO F2 Pro", "abc12"));
    }

    @Test
    public void emptySnKeepsOriginalName() {
        assertEquals("Xiaomi 15", DeviceNameHelper.withSnSuffix("Xiaomi 15", ""));
    }
}
