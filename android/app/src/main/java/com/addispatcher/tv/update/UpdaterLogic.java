package com.addispatcher.tv.update;

/** Updater 的纯逻辑（可 JVM 单测），避免直接依赖 Android/OkHttp。 */
public final class UpdaterLogic {
    private UpdaterLogic() {}

    /** 下载地址：后端 file_url 已含 .apk 扩展名，直接拼 baseUrl。 */
    public static String downloadURL(String baseUrl, String fileUrl) {
        String base = baseUrl == null ? "" : baseUrl;
        if (base.endsWith("/")) base = base.substring(0, base.length() - 1);
        String f = fileUrl == null ? "" : fileUrl;
        if (f.startsWith("http://") || f.startsWith("https://")) return f;
        if (!f.startsWith("/")) f = "/" + f;
        return base + f;
    }

    /** HTTP 成功与否：非 2xx 一律视为失败，避免把错误页当 APK。 */
    public static boolean isSuccess(int httpCode) {
        return httpCode >= 200 && httpCode < 300;
    }

    /** 下载进度百分比；总长为 0（无 Content-Length）时返回 -1 表示不确定。 */
    public static int progress(long written, long total) {
        if (total <= 0) return -1;
        long p = written * 100 / total;
        return (int) Math.max(0, Math.min(100, p));
    }
}
