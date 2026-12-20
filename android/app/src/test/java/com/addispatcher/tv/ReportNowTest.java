package com.addispatcher.tv;

public final class ReportNowTest {
    public static void main(String[] args) {
        final com.addispatcher.tv.core.ReportNowFlow.Recorder rec = new com.addispatcher.tv.core.ReportNowFlow.Recorder();
        com.addispatcher.tv.core.ReportNowFlow.execute("m1",
                msgID -> { rec.reports.add(msgID); return rec.reportResult.get(); },
                (id, ok, error) -> rec.acks.add(id + ":" + ok + ":" + error));
        if (!rec.acks.equals(java.util.Collections.singletonList("m1:true:"))) {
            throw new AssertionError("success ack mismatch: " + rec.acks);
        }

        rec.reportResult.set(false);
        com.addispatcher.tv.core.ReportNowFlow.execute("m2",
                msgID -> { rec.reports.add(msgID); return rec.reportResult.get(); },
                (id, ok, error) -> rec.acks.add(id + ":" + ok + ":" + error));
        if (!rec.acks.get(1).equals("m2:false:status upload failed")) {
            throw new AssertionError("failure ack mismatch: " + rec.acks);
        }
    }
}
