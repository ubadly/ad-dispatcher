package com.addispatcher.tv.core;

import android.view.KeyEvent;

public final class RemoteCommand {
    private RemoteCommand() {}

    public static final String TYPE = "remote_cmd";
    public static final String FIELD = "cmd";

    public static final String UP = "up";
    public static final String DOWN = "down";
    public static final String LEFT = "left";
    public static final String RIGHT = "right";
    public static final String OK = "ok";
    public static final String BACK = "back";

    public static int keyCode(String command) {
        if (command == null) return 0;
        switch (command) {
            case UP: return KeyEvent.KEYCODE_DPAD_UP;
            case DOWN: return KeyEvent.KEYCODE_DPAD_DOWN;
            case LEFT: return KeyEvent.KEYCODE_DPAD_LEFT;
            case RIGHT: return KeyEvent.KEYCODE_DPAD_RIGHT;
            case OK: return KeyEvent.KEYCODE_DPAD_CENTER;
            case BACK: return KeyEvent.KEYCODE_BACK;
            default: return 0;
        }
    }

    public static boolean isValid(String command) {
        return keyCode(command) != 0;
    }
}
