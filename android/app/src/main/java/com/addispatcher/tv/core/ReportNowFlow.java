package com.addispatcher.tv.core;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/** 纯 JVM 可测的指令执行记录：验证 report_now 顺序与 ack 成功/失败。 */
public final class ReportNowFlow {
    private ReportNowFlow() {}

    public interface StatusReporter {
        boolean report(String msgID);
    }

    public interface AckSender {
        void ack(String msgID, boolean ok, String error);
    }

    public static void execute(String msgID, StatusReporter reporter, AckSender acker) {
        boolean ok = false;
        String error = "";
        try {
            ok = reporter != null && reporter.report(msgID);
            if (!ok) error = "status upload failed";
        } catch (Exception e) {
            error = e.getMessage() == null ? "unknown error" : e.getMessage();
        }
        if (acker != null) acker.ack(msgID, ok, error);
    }

    /** 供单元测试收集调用记录。 */
    public static final class Recorder {
        public final List<String> reports = new ArrayList<>();
        public final List<String> acks = new ArrayList<>();
        public final AtomicBoolean reportResult = new AtomicBoolean(true);
    }
}
