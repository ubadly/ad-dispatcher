package com.addispatcher.tv;

import com.addispatcher.tv.update.UpdateStatusText;

public final class UpdateStatusTextTest {
    public static void main(String[] args) {
        eq("检查更新", UpdateStatusText.label(UpdateStatusText.State.IDLE));
        eq("正在检查更新…", UpdateStatusText.label(UpdateStatusText.State.CHECKING));
        eq("发现新版本，点击查看", UpdateStatusText.label(UpdateStatusText.State.HAS_NEW));
        eq("已是最新版本", UpdateStatusText.label(UpdateStatusText.State.UP_TO_DATE));
    }

    private static void eq(String want, String got) {
        if (!want.equals(got)) throw new AssertionError("want " + want + ", got " + got);
    }
}
