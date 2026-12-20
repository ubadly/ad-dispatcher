package com.addispatcher.tv.core;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class TransitionTest {

    @Test
    public void validModesAccepted() {
        assertTrue(Transition.isValid("none"));
        assertTrue(Transition.isValid("fade"));
        assertTrue(Transition.isValid("slide_left"));
        assertTrue(Transition.isValid("slide_right"));
        assertTrue(Transition.isValid("slide_up"));
        assertTrue(Transition.isValid("slide_down"));
        assertTrue(Transition.isValid("zoom"));
    }

    @Test
    public void invalidModesRejected() {
        assertFalse(Transition.isValid(null));
        assertFalse(Transition.isValid(""));
        assertFalse(Transition.isValid("flip"));
        assertFalse(Transition.isValid("FADE"));
    }

    @Test
    public void resolvePriorityItemOverDeviceOverSlotOverGlobal() {
        // 素材级优先。
        assertEquals("fade", Transition.resolve("fade", "zoom", "slide_left", "slide_up"));
        // 素材级显式 none：覆盖所有下层，硬切。
        assertEquals("none", Transition.resolve("none", "zoom", "fade", "slide_left"));
        // 素材级未配置（空串）→ 设备级。
        assertEquals("zoom", Transition.resolve("", "zoom", "slide_left", "slide_up"));
        // 设备级也未配置 → 时段级。
        assertEquals("slide_left", Transition.resolve("", "", "slide_left", "slide_up"));
        // 时段级也未配置 → 全局默认。
        assertEquals("slide_up", Transition.resolve("", "", "", "slide_up"));
        // 全部未配置 → 硬切。
        assertEquals("none", Transition.resolve("", "", "", ""));
        assertEquals("none", Transition.resolve(null, null, null, null));
        // 非法值视为未配置。
        assertEquals("fade", Transition.resolve("flip", "fade", "none", "zoom"));
        // normalize：非法值回落 fallback，null 安全。
        assertEquals("fade", Transition.normalize("fade", "none"));
        assertEquals("none", Transition.normalize("flip", "none"));
        assertEquals("none", Transition.normalize(null, "none"));
    }

    @Test
    public void durationClamped() {
        assertEquals(Transition.MIN_DURATION_MS, Transition.normalizeDuration(50));
        assertEquals(Transition.DEFAULT_DURATION_MS, Transition.normalizeDuration(350));
        assertEquals(Transition.MAX_DURATION_MS, Transition.normalizeDuration(5000));
        assertEquals(400, Transition.normalizeDuration(400));
    }
}
