package com.addispatcher.tv.core;

public final class RemoteDirectionPolicy {
    private RemoteDirectionPolicy() {}

    /** 设置页是长 ScrollView，方向键交给系统原生滚动/翻页语义。 */
    public static boolean useNativeScrollNavigation(boolean settingsActivity) {
        return settingsActivity;
    }

    /** UI 整体旋转后，把用户视觉方向映射回未旋转 View 树的物理方向。 */
    public static int mapDirection(int direction, int rotation) {
        switch (Config.normalizeRotation(rotation, 0)) {
            case 90:
                if (direction == android.view.View.FOCUS_UP) return android.view.View.FOCUS_LEFT;
                if (direction == android.view.View.FOCUS_DOWN) return android.view.View.FOCUS_RIGHT;
                if (direction == android.view.View.FOCUS_LEFT) return android.view.View.FOCUS_DOWN;
                if (direction == android.view.View.FOCUS_RIGHT) return android.view.View.FOCUS_UP;
                break;
            case 180:
                if (direction == android.view.View.FOCUS_UP) return android.view.View.FOCUS_DOWN;
                if (direction == android.view.View.FOCUS_DOWN) return android.view.View.FOCUS_UP;
                if (direction == android.view.View.FOCUS_LEFT) return android.view.View.FOCUS_RIGHT;
                if (direction == android.view.View.FOCUS_RIGHT) return android.view.View.FOCUS_LEFT;
                break;
            case 270:
                if (direction == android.view.View.FOCUS_UP) return android.view.View.FOCUS_RIGHT;
                if (direction == android.view.View.FOCUS_DOWN) return android.view.View.FOCUS_LEFT;
                if (direction == android.view.View.FOCUS_LEFT) return android.view.View.FOCUS_UP;
                if (direction == android.view.View.FOCUS_RIGHT) return android.view.View.FOCUS_DOWN;
                break;
            default:
                break;
        }
        return direction;
    }

    /** 把物理方向键码映射为旋转后的视觉方向。 */
    public static int mapKeyCode(int keyCode, int rotation) {
        switch (Config.normalizeRotation(rotation, 0)) {
            case 90:
                if (keyCode == android.view.KeyEvent.KEYCODE_DPAD_UP) return android.view.KeyEvent.KEYCODE_DPAD_LEFT;
                if (keyCode == android.view.KeyEvent.KEYCODE_DPAD_DOWN) return android.view.KeyEvent.KEYCODE_DPAD_RIGHT;
                if (keyCode == android.view.KeyEvent.KEYCODE_DPAD_LEFT) return android.view.KeyEvent.KEYCODE_DPAD_DOWN;
                if (keyCode == android.view.KeyEvent.KEYCODE_DPAD_RIGHT) return android.view.KeyEvent.KEYCODE_DPAD_UP;
                break;
            case 180:
                if (keyCode == android.view.KeyEvent.KEYCODE_DPAD_UP) return android.view.KeyEvent.KEYCODE_DPAD_DOWN;
                if (keyCode == android.view.KeyEvent.KEYCODE_DPAD_DOWN) return android.view.KeyEvent.KEYCODE_DPAD_UP;
                if (keyCode == android.view.KeyEvent.KEYCODE_DPAD_LEFT) return android.view.KeyEvent.KEYCODE_DPAD_RIGHT;
                if (keyCode == android.view.KeyEvent.KEYCODE_DPAD_RIGHT) return android.view.KeyEvent.KEYCODE_DPAD_LEFT;
                break;
            case 270:
                if (keyCode == android.view.KeyEvent.KEYCODE_DPAD_UP) return android.view.KeyEvent.KEYCODE_DPAD_RIGHT;
                if (keyCode == android.view.KeyEvent.KEYCODE_DPAD_DOWN) return android.view.KeyEvent.KEYCODE_DPAD_LEFT;
                if (keyCode == android.view.KeyEvent.KEYCODE_DPAD_LEFT) return android.view.KeyEvent.KEYCODE_DPAD_UP;
                if (keyCode == android.view.KeyEvent.KEYCODE_DPAD_RIGHT) return android.view.KeyEvent.KEYCODE_DPAD_DOWN;
                break;
            default:
                break;
        }
        return keyCode;
    }
}
