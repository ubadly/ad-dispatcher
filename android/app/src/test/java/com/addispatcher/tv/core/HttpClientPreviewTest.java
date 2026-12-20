package com.addispatcher.tv.core;

import org.junit.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertEquals;

/** HttpClient 预览上传相关纯逻辑测试：长度硬校验 + 字节 sha256 签名一致性。 */
public class HttpClientPreviewTest {

    @Test
    public void frameLengthGuardRejectsNullEmptyAndOversized() {
        assertFalse(HttpClient.isPreviewFrameAllowed(null));
        assertFalse(HttpClient.isPreviewFrameAllowed(new byte[0]));
        assertFalse(HttpClient.isPreviewFrameAllowed(new byte[HttpClient.MAX_PREVIEW_FRAME_BYTES + 1]));
    }

    @Test
    public void frameLengthGuardAcceptsUpToLimit() {
        assertTrue(HttpClient.isPreviewFrameAllowed(new byte[]{1}));
        assertTrue(HttpClient.isPreviewFrameAllowed(new byte[HttpClient.MAX_PREVIEW_FRAME_BYTES]));
    }

    @Test
    public void sha256HexMatchesKnownVector() {
        // SHA-256("abc") 标准向量。
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
                HttpClient.sha256Hex("abc"));
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
                HttpClient.sha256Hex("abc".getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    public void sha256HexBytesMatchesStringForAscii() {
        // JPEG 签名走 byte[] 路径，字符串路径走 UTF-8；对 ASCII 内容两者必须一致。
        String s = "POST\n/api/device/preview/frame\n1700000000\n";
        assertEquals(HttpClient.sha256Hex(s), HttpClient.sha256Hex(s.getBytes(StandardCharsets.UTF_8)));
    }
}
