package com.addispatcher.tv;

public final class HeartbeatRescheduleTest {
    public static void main(String[] args) {
        check(10000L, com.addispatcher.tv.core.HeartbeatPolicy.normalizeMs(5000L), "below floor");
        check(10000L, com.addispatcher.tv.core.HeartbeatPolicy.normalizeMs(0L), "missing");
        check(25000L, com.addispatcher.tv.core.HeartbeatPolicy.normalizeMs(25000L), "configured");
        check(false, com.addispatcher.tv.core.HeartbeatPolicy.canAck(""), "blank msg id");
        check(true, com.addispatcher.tv.core.HeartbeatPolicy.canAck("m1"), "msg id");
    }

    private static void check(long want, long got, String name) {
        if (want != got) throw new AssertionError(name + ": want " + want + ", got " + got);
    }

    private static void check(boolean want, boolean got, String name) {
        if (want != got) throw new AssertionError(name + ": want " + want + ", got " + got);
    }
}
