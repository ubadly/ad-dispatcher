package com.addispatcher.tv.core;

/** Result of translating an app remote command into an in-app action. */
public final class RemoteCommandAction {
    public static final String FOCUS_UP = "focus_up";
    public static final String FOCUS_DOWN = "focus_down";
    public static final String FOCUS_LEFT = "focus_left";
    public static final String FOCUS_RIGHT = "focus_right";
    public static final String CLICK = "click";
    public static final String BACK = "back";
    public static final String INVALID = "invalid";

    private RemoteCommandAction() {}

    public static String fromCommand(String command) {
        if (command == null) return INVALID;
        switch (command) {
            case RemoteCommand.UP: return FOCUS_UP;
            case RemoteCommand.DOWN: return FOCUS_DOWN;
            case RemoteCommand.LEFT: return FOCUS_LEFT;
            case RemoteCommand.RIGHT: return FOCUS_RIGHT;
            case RemoteCommand.OK: return CLICK;
            case RemoteCommand.BACK: return BACK;
            default: return INVALID;
        }
    }
}
