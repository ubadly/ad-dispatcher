package com.addispatcher.tv.preview;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class PreviewControllerTest {
    @Test
    public void stopCancelsPendingCaptures() {
        PreviewController c = new PreviewController();
        c.start("s1", 1000, 480, 45);
        c.stop();
        assertFalse(c.isRunning());
    }

    @Test
    public void stopIsIdempotent() {
        PreviewController c = new PreviewController();
        c.stop();
        c.stop();
        assertFalse(c.isRunning());
    }

    @Test
    public void captureNowIgnoredWhenStopped() {
        PreviewController c = new PreviewController();
        final List<byte[]> uploaded = new ArrayList<>();
        c.setUploader(uploaded::add);
        c.captureNow();
        assertEquals(0, uploaded.size());
    }

    @Test
    public void startSchedulesPeriodicCaptureAndUploads() throws Exception {
        PreviewController c = new PreviewController();
        final CountDownLatch latch = new CountDownLatch(1);
        c.setCaptureSource((w, q) -> new byte[]{1, 2, 3});
        c.setUploader(jpeg -> {
            if (jpeg != null && jpeg.length > 0) {
                latch.countDown();
            }
        });
        c.start("s1", 250, 480, 45);
        assertTrue(latch.await(2, TimeUnit.SECONDS));
        c.stop();
        assertFalse(c.isRunning());
    }

    @Test
    public void startReplacesPreviousSession() {
        PreviewController c = new PreviewController();
        c.start("s1", 1000, 480, 45);
        assertTrue(c.isRunning());
        c.start("s2", 1000, 480, 45);
        assertTrue(c.isRunning());
        c.stop();
        assertFalse(c.isRunning());
    }

    @Test
    public void oversizedFrameIsDroppedBeforeUpload() {
        PreviewController c = new PreviewController();
        final List<byte[]> uploaded = new ArrayList<>();
        c.setCaptureSource((w, q) -> new byte[61 * 1024]);
        c.setUploader(uploaded::add);
        c.captureNow();
        // 未运行时不抓帧，先 start 再抓。
        c.start("s1", 1000, 480, 45);
        // start 已调度周期任务；额外手动抓一次确保帧经长度硬校验后被丢弃。
        c.captureNow();
        // 给执行器一点时间执行。
        sleepQuietly(200);
        c.stop();
        assertEquals(0, uploaded.size());
    }

    @Test
    public void frameCapturedAfterStopIsDropped() throws Exception {
        final PreviewController c = new PreviewController();
        final List<byte[]> uploaded = new ArrayList<>();
        final CountDownLatch captureStarted = new CountDownLatch(1);
        final CountDownLatch releaseCapture = new CountDownLatch(1);

        // 捕获源在 capture 内部阻塞，模拟「抓帧耗时长、期间收到 preview_stop」。
        c.setCaptureSource((w, q) -> {
            captureStarted.countDown();
            try {
                releaseCapture.await(2, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return new byte[]{1, 2, 3};
        });
        c.setUploader(uploaded::add);
        c.start("s1", 1000, 480, 45);
        // 等周期任务进入 capture 并阻塞。
        assertTrue(captureStarted.await(2, TimeUnit.SECONDS));
        // 捕获期间收到 stop：running=false，帧应在上传前被丢弃。
        c.stop();
        releaseCapture.countDown();
        sleepQuietly(200);
        assertEquals(0, uploaded.size());
    }

    @Test
    public void sessionChangedDuringCaptureDropsStaleFrame() throws Exception {
        final PreviewController c = new PreviewController();
        final List<byte[]> uploaded = new ArrayList<>();
        final CountDownLatch captureStarted = new CountDownLatch(1);
        final CountDownLatch releaseCapture = new CountDownLatch(1);

        c.setCaptureSource((w, q) -> {
            captureStarted.countDown();
            try {
                releaseCapture.await(2, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return new byte[]{4, 5, 6};
        });
        c.setUploader(uploaded::add);
        c.start("s1", 1000, 480, 45);
        assertTrue(captureStarted.await(2, TimeUnit.SECONDS));
        // 切换到新会话：旧会话的迟到帧应被丢弃。
        c.start("s2", 1000, 480, 45);
        releaseCapture.countDown();
        sleepQuietly(200);
        c.stop();
        // 新会话 s2 的周期任务可能已上传（每次 start 立即抓一帧），
        // 这里只断言没有为「旧会话 s1 的迟到帧」额外上传：总数不超过新会话自身产生的帧。
        assertTrue(uploaded.size() <= 1);
    }

    private static void sleepQuietly(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
