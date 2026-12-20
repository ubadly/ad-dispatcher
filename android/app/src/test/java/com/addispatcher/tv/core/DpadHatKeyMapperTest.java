package com.addispatcher.tv.core;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class DpadHatKeyMapperTest {
    @Test
    public void mapsHatAxisToDpadKeys() {
        DpadHatKeyMapper mapper = new DpadHatKeyMapper();
        assertEquals(android.view.KeyEvent.KEYCODE_DPAD_UP, mapper.onAxis(0f, -1f));
        assertEquals(0, mapper.onAxis(0f, -1f)); // repeated hold is ignored
        assertEquals(0, mapper.onAxis(0f, 0f));
        assertEquals(android.view.KeyEvent.KEYCODE_DPAD_RIGHT, mapper.onAxis(1f, 0f));
        assertEquals(0, mapper.onAxis(1f, 0f));
        assertEquals(0, mapper.onAxis(0f, 0f));
        assertEquals(android.view.KeyEvent.KEYCODE_DPAD_DOWN, mapper.onAxis(0f, 1f));
        assertEquals(android.view.KeyEvent.KEYCODE_DPAD_LEFT, mapper.onAxis(-1f, 0f));
    }

    @Test
    public void resetAllowsSameDirectionAgain() {
        DpadHatKeyMapper mapper = new DpadHatKeyMapper();
        assertEquals(android.view.KeyEvent.KEYCODE_DPAD_UP, mapper.onAxis(0f, -1f));
        assertEquals(0, mapper.onAxis(0f, -1f));
        mapper.reset();
        assertEquals(android.view.KeyEvent.KEYCODE_DPAD_UP, mapper.onAxis(0f, -1f));
    }
}
