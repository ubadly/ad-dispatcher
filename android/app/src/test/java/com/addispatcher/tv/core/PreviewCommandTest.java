package com.addispatcher.tv.core;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class PreviewCommandTest {
    @Test
    public void parsesStartOptionsWithDefaults() {
        PreviewCommand.StartOptions o = PreviewCommand.parseStart(
                "{\"session_id\":\"s1\",\"interval_ms\":1000,\"max_width\":480,\"quality\":45}");
        assertEquals("s1", o.sessionId);
        assertEquals(1000, o.intervalMs);
        assertEquals(480, o.maxWidth);
        assertEquals(45, o.quality);
    }

    @Test
    public void parsesStartMissingFieldsToDefaults() {
        PreviewCommand.StartOptions o = PreviewCommand.parseStart("{\"session_id\":\"s2\"}");
        assertEquals("s2", o.sessionId);
        assertEquals(1000, o.intervalMs);
        assertEquals(480, o.maxWidth);
        assertEquals(45, o.quality);
    }

    @Test
    public void parsesStartClampsOutOfRangeValues() {
        PreviewCommand.StartOptions o = PreviewCommand.parseStart(
                "{\"session_id\":\"s3\",\"interval_ms\":100,\"max_width\":5000,\"quality\":1}");
        assertEquals(250, o.intervalMs);
        assertEquals(1280, o.maxWidth);
        assertEquals(20, o.quality);
    }

    @Test
    public void parsesStartInvalidJsonToDefaults() {
        PreviewCommand.StartOptions o = PreviewCommand.parseStart("not json");
        assertEquals("", o.sessionId);
        assertEquals(1000, o.intervalMs);
        assertEquals(480, o.maxWidth);
        assertEquals(45, o.quality);
    }

    @Test
    public void parsesStartNonStringSessionIdToDefault() {
        // session_id 为对象/数组/数字时，回退默认空串而不是让 getAsString 抛异常丢掉整条消息。
        assertEquals("", PreviewCommand.parseStart("{\"session_id\":{\"a\":1}}").sessionId);
        assertEquals("", PreviewCommand.parseStart("{\"session_id\":[1,2]}").sessionId);
        assertEquals("", PreviewCommand.parseStart("{\"session_id\":123}").sessionId);
        // 其余字段仍正常解析，消息不因 session_id 类型异常而整体丢弃。
        PreviewCommand.StartOptions o = PreviewCommand.parseStart(
                "{\"session_id\":{\"a\":1},\"interval_ms\":500,\"max_width\":300,\"quality\":50}");
        assertEquals("", o.sessionId);
        assertEquals(500, o.intervalMs);
        assertEquals(300, o.maxWidth);
        assertEquals(50, o.quality);
    }

    @Test
    public void parseStopAndNowNonStringSessionIdToEmpty() {
        assertEquals("", PreviewCommand.parseStop("{\"session_id\":{\"a\":1}}"));
        assertEquals("", PreviewCommand.parseNow("{\"session_id\":[1]}"));
    }

    @Test
    public void parseStopReturnsSessionId() {
        assertEquals("s1", PreviewCommand.parseStop("{\"session_id\":\"s1\"}"));
        assertEquals("", PreviewCommand.parseStop("{}"));
        assertEquals("", PreviewCommand.parseStop(null));
    }

    @Test
    public void parseNowReturnsSessionId() {
        assertEquals("s9", PreviewCommand.parseNow("{\"session_id\":\"s9\"}"));
        assertEquals("", PreviewCommand.parseNow("{}"));
    }

    @Test
    public void exposesCommandTypeConstants() {
        assertEquals("preview_start", PreviewCommand.TYPE_START);
        assertEquals("preview_stop", PreviewCommand.TYPE_STOP);
        assertEquals("capture_now", PreviewCommand.TYPE_NOW);
    }
}
