package com.addispatcher.tv.core;

import android.app.Activity;
import android.content.pm.ActivityInfo;

/** 统一屏幕方向适配：Activity 使用系统方向重布局，避免自行旋转 View 造成布局和滚动错位。 */
public final class UiRotation {
    private UiRotation() {}

    /** 按设备物理旋转配置设置 Activity 的系统方向。 */
    public static void applySystemOrientation(Activity activity, int rotation) {
        if (activity == null) return;
        int r = Config.normalizeRotation(rotation, 0);
        // 同步到 Config.currentUIRotation：预览截图合成视频帧时需要按当前 UI 旋转角度
        // 做反向校正，这个字段此前从未被写入，导致竖装设备视频预览错位/黑屏。
        Config.currentUIRotation = r;
        int requested;
        switch (r) {
            case 90:
                requested = ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT;
                break;
            case 180:
                requested = ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE;
                break;
            case 270:
                requested = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT;
                break;
            default:
                requested = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE;
                break;
        }
        if (activity.getRequestedOrientation() != requested) {
            activity.setRequestedOrientation(requested);
        }
    }
}
