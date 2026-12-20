package com.addispatcher.tv.core;

import com.addispatcher.tv.BuildConfig;

import java.io.IOException;
import java.security.MessageDigest;
import java.util.concurrent.TimeUnit;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/**
 * HTTP 客户端：OkHttp 3.12（API 19 兼容）+ HMAC 签名。
 */
public final class HttpClient {
    private static final OkHttpClient client = new OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build();

    private HttpClient() {}

    /** 预览帧上传硬性上限：60KB（与后端 preview.maxPreviewFrameBytes 一致）。 */
    public static final int MAX_PREVIEW_FRAME_BYTES = 60 * 1024;

    public static OkHttpClient client() {
        return client;
    }

    public static String get(String url, String sn) throws IOException {
        return get(url, sn, 0);
    }

    /** 带明确超时的 GET：timeoutMs<=0 时使用全局默认超时。 */
    public static String get(String url, String sn, int timeoutMs) throws IOException {
        ensureUrlAllowed(url);
        OkHttpClient callClient = client;
        if (timeoutMs > 0) {
            callClient = client.newBuilder()
                    .connectTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                    .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                    .writeTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                    .callTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                    .build();
        }
        Request.Builder b = new Request.Builder().url(url).get();
        if (sn != null && !sn.isEmpty()) sign(b, "GET", url, "", sn);
        try (Response resp = callClient.newCall(b.build()).execute()) {
            if (!resp.isSuccessful()) throw new IOException("HTTP " + resp.code());
            return resp.body() != null ? resp.body().string() : "";
        }
    }

    public static String post(String url, String sn, String jsonBody) throws IOException {
        ensureUrlAllowed(url);
        RequestBody body = RequestBody.create(okhttp3.MediaType.parse("application/json; charset=utf-8"), jsonBody);
        Request.Builder b = new Request.Builder().url(url).post(body);
        if (sn != null && !sn.isEmpty()) sign(b, "POST", url, jsonBody, sn);
        try (Response resp = client.newCall(b.build()).execute()) {
            if (!resp.isSuccessful()) throw new IOException("HTTP " + resp.code());
            return resp.body() != null ? resp.body().string() : "";
        }
    }

    /** 上传原始字节：签名覆盖同一份字节体，适配日志压缩包等二进制上传。 */
    public static String postBytes(String url, String sn, String contentType, byte[] data) throws IOException {
        ensureUrlAllowed(url);
        RequestBody body = RequestBody.create(okhttp3.MediaType.parse(contentType), data);
        Request.Builder b = new Request.Builder().url(url).post(body);
        if (sn != null && !sn.isEmpty()) sign(b, "POST", url, data, sn);
        try (Response resp = client.newCall(b.build()).execute()) {
            if (!resp.isSuccessful()) throw new IOException("HTTP " + resp.code());
            return resp.body() != null ? resp.body().string() : "";
        }
    }

    /** 下载文件（支持 Range，返回响应体）。 */
    public static Response download(String url, long offset) throws IOException {
        ensureUrlAllowed(url);
        Request.Builder b = new Request.Builder().url(url).get();
        if (offset > 0) b.header("Range", "bytes=" + offset + "-");
        return client.newCall(b.build()).execute();
    }

    /** 上传预览帧：raw JPEG body，设备 HMAC 签名 + 会话头。超过 60KB 直接拒绝。 */
    public static String uploadJpeg(String url, String sn, String sessionID, byte[] jpeg) throws IOException {
        ensureUrlAllowed(url);
        if (!isPreviewFrameAllowed(jpeg)) {
            throw new IOException("preview frame exceeds " + MAX_PREVIEW_FRAME_BYTES + " bytes");
        }
        RequestBody body = RequestBody.create(okhttp3.MediaType.parse("image/jpeg"), jpeg);
        Request.Builder b = new Request.Builder().url(url).post(body);
        b.header("X-Preview-Session", sessionID == null ? "" : sessionID);
        if (sn != null && !sn.isEmpty()) sign(b, "POST", url, jpeg, sn);
        try (Response resp = client.newCall(b.build()).execute()) {
            if (!resp.isSuccessful()) throw new IOException("HTTP " + resp.code());
            return resp.body() != null ? resp.body().string() : "";
        }
    }

    /** 是否为合法的预览帧（非空且不超过 60KB）。 */
    public static boolean isPreviewFrameAllowed(byte[] jpeg) {
        return jpeg != null && jpeg.length > 0 && jpeg.length <= MAX_PREVIEW_FRAME_BYTES;
    }

    private static void ensureUrlAllowed(String url) throws IOException {
        if (url == null || url.trim().isEmpty()) {
            throw new IOException("backend URL is empty");
        }
        if (BuildConfig.REQUIRE_HTTPS && !url.regionMatches(true, 0, "https://", 0, 8)) {
            throw new IOException("HTTPS is required for this build");
        }
    }

    /** HMAC-SHA256 签名。 */
    private static void sign(Request.Builder b, String method, String url, String body, String sn) {
        try {
            sign(b, method, url, body == null ? new byte[0] : body.getBytes("UTF-8"), sn);
        } catch (Exception e) {
            Logs.e("sign failed", e);
        }
    }

    /** HMAC-SHA256 签名（原始字节）。 */
    private static void sign(Request.Builder b, String method, String url, byte[] body, String sn) {
        try {
            long ts = System.currentTimeMillis() / 1000;
            String path = url.substring(url.indexOf("/api/"));
            String payload = method + "\n" + path + "\n" + ts + "\n" + sha256Hex(body);
            String sign = hmacSha256(Config.deviceSecret, payload);
            b.header("X-Device-Sn", sn);
            b.header("X-Device-Timestamp", String.valueOf(ts));
            b.header("X-Device-Sign", sign);
        } catch (Exception e) {
            Logs.e("sign failed", e);
        }
    }

    /** SHA-256 十六进制：字符串与原始字节两种入口。 */
    public static String sha256Hex(String s) {
        try {
            return sha256Hex(s.getBytes("UTF-8"));
        } catch (Exception e) {
            return "";
        }
    }

    public static String sha256Hex(byte[] bytes) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return hex(md.digest(bytes));
        } catch (Exception e) {
            return "";
        }
    }

    public static String hmacSha256(String key, String data) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key.getBytes("UTF-8"), "HmacSHA256"));
        return hex(mac.doFinal(data.getBytes("UTF-8")));
    }

    private static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder();
        for (byte x : b) sb.append(String.format("%02x", x));
        return sb.toString();
    }
}
