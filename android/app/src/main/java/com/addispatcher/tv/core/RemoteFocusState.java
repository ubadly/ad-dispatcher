package com.addispatcher.tv.core;

import android.view.View;

import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;

/** Distinguishes programmatic remote focus from touch focus on touchscreen devices. */
public final class RemoteFocusState {
    private RemoteFocusState() {}

    private static final Set<View> REMOTE_FOCUSED_VIEWS =
            Collections.newSetFromMap(new WeakHashMap<View, Boolean>());
    private static volatile boolean active = false;

    public static void begin() {
        active = true;
    }

    public static void end() {
        clearRemoteFocus();
    }

    /** 遥控动作完成后保持“遥控焦点态”，直到触摸屏幕或明确结束才清除。 */
    public static void endAfter(long ignoredDelayMs) {
        active = true;
    }

    public static boolean isActive() {
        return active;
    }

    /** Marks a view as a remote target without permanently forcing the window into touch-focus mode. */
    public static void prepare(View view) {
        if (view == null) return;
        REMOTE_FOCUSED_VIEWS.add(view);
        view.setFocusable(true);
    }

    /** Touch input cancels remote focus state so orange selection never appears for hand taps. */
    public static void clearTouchFocus(View root) {
        clearRemoteFocus();
        if (root != null) {
            View focused = root.findFocus();
            if (focused != null) focused.clearFocus();
        }
        for (View view : REMOTE_FOCUSED_VIEWS) {
            view.setFocusableInTouchMode(false);
        }
    }

    private static void clearRemoteFocus() {
        active = false;
    }
}
