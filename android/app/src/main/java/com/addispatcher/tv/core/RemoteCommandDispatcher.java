package com.addispatcher.tv.core;

import android.app.Activity;
import android.content.Context;
import android.view.KeyEvent;
import android.view.View;

/** Dispatches MQTT remote commands as real in-app focus/click/back actions on the UI thread. */
public final class RemoteCommandDispatcher {
    private RemoteCommandDispatcher() {}

    public static void dispatch(Context ctx, String cmd) {
        dispatch(ctx, cmd, "");
    }

    /** Dispatch a remote command and acknowledge it after the UI action is applied. */
    public static void dispatch(Context ctx, String cmd, String msgID) {
        dispatchInternal(ctx, cmd, msgID, 0);
    }

    private static void dispatchInternal(Context ctx, String cmd, String msgID, int attempt) {
        if (ctx == null) return;
        try {
            final String action = RemoteCommandAction.fromCommand(cmd);
            if (RemoteCommandAction.INVALID.equals(action)) {
                Logs.w("drop invalid remote_cmd: " + cmd);
                return;
            }
            final Activity activity = currentActivity();
            if (activity == null) {
                // 后台收到遥控时先拉起播放页；Activity 恢复需要几百毫秒，短暂重试而不是丢命令。
                AppForegroundLauncher.bringToFront(ctx);
                if (attempt < 12) {
                    new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(
                            () -> dispatchInternal(ctx, cmd, msgID, attempt + 1), 250L);
                } else if (msgID != null && !msgID.isEmpty()) {
                    com.addispatcher.tv.mqtt.MqttService svc =
                            com.addispatcher.tv.mqtt.MqttService.instanceForAck();
                    if (svc != null) svc.ack(msgID, RemoteCommand.TYPE, false, "播放页未能回到前台");
                }
                return;
            }
            // 设置页收到任何 MQTT 遥控指令都算一次操作：重置「无操作自动返回播放页」计时。
            if (activity instanceof com.addispatcher.tv.SettingsActivity) {
                ((com.addispatcher.tv.SettingsActivity) activity).noteInteraction();
            }
            Runnable task = () -> {
                boolean ok = false;
                try {
                    RemoteFocusState.begin();
                    ok = dispatchAction(activity, action);
                } finally {
                    RemoteFocusState.endAfter(120L);
                    if (msgID != null && !msgID.isEmpty()) {
                        MqttServiceAck.ack(activity, msgID, cmd, ok, ok ? "" : "remote action not handled");
                    }
                }
            };
            if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
                task.run();
            } else {
                activity.runOnUiThread(task);
            }
        } catch (Exception e) {
            Logs.e("remote_cmd failed", e);
        }
    }

    private static Activity currentActivity() {
        Activity a = com.addispatcher.tv.SettingsActivity.instanceForRemote();
        if (a != null) return a;
        return com.addispatcher.tv.MainActivity.instanceForRemote();
    }

    private static boolean dispatchAction(Activity activity, String action) {
        try {
            com.addispatcher.tv.SettingsActivity settings = com.addispatcher.tv.SettingsActivity.instanceForRemote();
            if (RemoteCommandAction.BACK.equals(action)
                    && settings != null
                    && settings.dismissCurrentDialog()) return true;
            if (settings != null && settings.dispatchRemoteKeyToDialog(action)) return true;
            if (RemoteCommandAction.BACK.equals(action)) {
                if (activity instanceof com.addispatcher.tv.SettingsActivity) {
                    ((com.addispatcher.tv.SettingsActivity) activity).handleRemoteBack();
                    return true;
                }
                if (activity instanceof com.addispatcher.tv.MainActivity) {
                    ((com.addispatcher.tv.MainActivity) activity).handleRemoteBack();
                    return true;
                }
                boolean handled = activity.dispatchKeyEvent(keyEvent(KeyEvent.KEYCODE_BACK));
                if (!handled) activity.onBackPressed();
                return true;
            }
            if (RemoteCommandAction.CLICK.equals(action)) {
                if (activity instanceof com.addispatcher.tv.MainActivity
                        && ((com.addispatcher.tv.MainActivity) activity).onRemoteOk()) return true;
                View focus = activity.getCurrentFocus();
                if (focus != null && focus instanceof android.widget.EditText) {
                    android.view.inputmethod.InputMethodManager imm =
                            (android.view.inputmethod.InputMethodManager) activity.getSystemService(Context.INPUT_METHOD_SERVICE);
                    if (imm != null) imm.showSoftInput(focus, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT);
                    focus.performClick();
                } else if (focus != null) {
                    focus.performClick();
                } else {
                    activity.dispatchKeyEvent(keyEvent(KeyEvent.KEYCODE_DPAD_CENTER));
                }
                return true;
            }
            int direction = direction(action);
            boolean settingsActivity = activity instanceof com.addispatcher.tv.SettingsActivity;
            // 设置页：与物理遥控同一入口（SettingsActivity.dispatchKeyEvent → handleRemoteDirection）。
            // 旧实现走「合成按键→系统原生」分支绕过了焦点顺序表，touch mode 下系统
            // focusSearch 找不到目标，方向键完全无反应、焦点框永不出现（反复复发的根因）。
            if (settingsActivity) {
                return ((com.addispatcher.tv.SettingsActivity) activity).handleRemoteDirection(direction);
            }
            // 主播放页使用 View 旋转，需要把视觉方向映射回未旋转的 View 坐标系。
            direction = com.addispatcher.tv.core.RemoteDirectionPolicy.mapDirection(
                    direction, com.addispatcher.tv.core.Config.currentUIRotation);
            if (activity instanceof com.addispatcher.tv.MainActivity
                    && ((com.addispatcher.tv.MainActivity) activity).onRemoteDirection(direction)) return true;
            View focus = activity.getCurrentFocus();
            if (focus != null) {
                View next = focus.focusSearch(direction);
                if (next != null && requestFocusCompat(next)) return true;
            }
            // 没有可用焦点时不要把 android.R.id.content 根容器设成焦点，
            // 否则 Android 会在整个素材区域画出矩形系统焦点框。
            activity.dispatchKeyEvent(keyEvent(directionToKeyCode(direction)));
            return true;
        } catch (Exception e) {
            Logs.e("remote_cmd action failed", e);
        }
        return false;
    }

    private static final class MqttServiceAck {
        static void ack(Activity activity, String msgID, String cmd, boolean ok, String error) {
            com.addispatcher.tv.mqtt.MqttService svc =
                    com.addispatcher.tv.mqtt.MqttService.instanceForAck();
            if (svc != null) svc.ack(msgID, RemoteCommand.TYPE, ok, error);
        }
    }

    private static boolean requestFocusCompat(View view) {
        RemoteFocusState.prepare(view);
        boolean ok = view.requestFocus();
        if (!ok) ok = view.requestFocusFromTouch();
        return ok || view.isFocused();
    }

    private static int direction(String action) {
        if (RemoteCommandAction.FOCUS_UP.equals(action)) return View.FOCUS_UP;
        if (RemoteCommandAction.FOCUS_DOWN.equals(action)) return View.FOCUS_DOWN;
        if (RemoteCommandAction.FOCUS_LEFT.equals(action)) return View.FOCUS_LEFT;
        return View.FOCUS_RIGHT;
    }

    private static int directionToKeyCode(int direction) {
        if (direction == View.FOCUS_UP) return KeyEvent.KEYCODE_DPAD_UP;
        if (direction == View.FOCUS_DOWN) return KeyEvent.KEYCODE_DPAD_DOWN;
        if (direction == View.FOCUS_LEFT) return KeyEvent.KEYCODE_DPAD_LEFT;
        return KeyEvent.KEYCODE_DPAD_RIGHT;
    }

    private static KeyEvent keyEvent(int keyCode) {
        long now = android.os.SystemClock.uptimeMillis();
        return new KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0);
    }
}
