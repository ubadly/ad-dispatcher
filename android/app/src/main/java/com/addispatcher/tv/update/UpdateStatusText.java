package com.addispatcher.tv.update;

/** 更新入口状态文案映射（纯逻辑，可 JVM 单测）。 */
public final class UpdateStatusText {
    public enum State { IDLE, CHECKING, HAS_NEW, UP_TO_DATE }

    private UpdateStatusText() {}

    public static String label(State state) {
        switch (state) {
            case CHECKING: return "正在检查更新…";
            case HAS_NEW: return "发现新版本，点击查看";
            case UP_TO_DATE: return "已是最新版本";
            default: return "检查更新";
        }
    }
}
