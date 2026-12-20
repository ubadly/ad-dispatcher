package com.addispatcher.tv.core;

import android.view.KeyEvent;

/** Maps game-controller D-pad hat axis values to discrete DPAD key codes, with edge de-bounce. */
public final class DpadHatKeyMapper {
    private int lastDirection = 0;

    /** Returns a KeyEvent DPAD key code on a new hat direction, otherwise 0. */
    public int onAxis(float x, float y) {
        int direction = 0;
        if (Math.abs(x) > Math.abs(y)) {
            if (x > 0.5f) direction = KeyEvent.KEYCODE_DPAD_RIGHT;
            else if (x < -0.5f) direction = KeyEvent.KEYCODE_DPAD_LEFT;
        } else {
            if (y > 0.5f) direction = KeyEvent.KEYCODE_DPAD_DOWN;
            else if (y < -0.5f) direction = KeyEvent.KEYCODE_DPAD_UP;
        }
        if (direction == 0) {
            lastDirection = 0;
            return 0;
        }
        if (direction == lastDirection) return 0;
        lastDirection = direction;
        return direction;
    }

    public void reset() {
        lastDirection = 0;
    }
}
