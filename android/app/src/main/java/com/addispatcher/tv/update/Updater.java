package com.addispatcher.tv.update;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;

import com.addispatcher.tv.core.Config;
import com.addispatcher.tv.core.HttpClient;
import com.addispatcher.tv.core.Logs;
import com.addispatcher.tv.report.Reporter;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.MessageDigest;

import okhttp3.Response;

/**
 * APK 自动更新：
 * 1. 检查最新版本，与本机 versionCode 比较。
 * 2. 本地已缓存目标版本 APK 且哈希一致 → 直接安装，不重复下载。
 * 3. 未缓存 → 下载到本地缓存，校验哈希后安装。
 */
public final class Updater {
    public interface Callback {
        /** 检测到新版本（不自动下载，等待用户确认）。 */
        void onNewVersion(String versionName, String changelog);
        /** 下载进度；percent<0 表示不确定。 */
        default void onProgress(int percent) {}
        void onDownloaded(File apk);
        void onError(String error);
    }

    private Updater() {}

    /** 本地 APK 缓存目录。 */
    private static File cacheDir(Context ctx) {
        File dir = new File(ctx.getFilesDir(), "apk_cache");
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    /** 目标版本 APK 的缓存文件路径：apk_cache/{versionCode}.apk */
    private static File cachedApk(Context ctx, int versionCode) {
        return new File(cacheDir(ctx), versionCode + ".apk");
    }

    private static final int CHECK_TIMEOUT_MS = 12000;

    /** 仅检测最新版本，不下载。检测到新版通过 onNewVersion 回调告知，由调用方决定是否下载。 */
    public static void check(Context ctx, String sn, Callback cb) {
        new Thread(() -> {
            try {
                String resp = HttpClient.get(Config.baseUrl + "/api/device/app/latest", sn, CHECK_TIMEOUT_MS);
                JsonObject obj = JsonParser.parseString(resp).getAsJsonObject();
                if (!obj.has("code") || obj.get("code").getAsInt() != 200) {
                    new Handler(Looper.getMainLooper()).post(() -> cb.onNewVersion("", ""));
                    return;
                }
                JsonObject data = obj.getAsJsonObject("data");
                if (data == null || data.get("version") == null || data.get("version").isJsonNull()) {
                    // 没有发布版本也要回调，否则设置页会一直停在「正在检查更新…」。
                    new Handler(Looper.getMainLooper()).post(() -> cb.onNewVersion("", ""));
                    return;
                }
                JsonObject v = data.getAsJsonObject("version");

                int latestCode = v.get("version_code").getAsInt();
                int currentCode = getCurrentVersionCode(ctx);
                // 已是最新版本，无需更新。
                if (latestCode <= currentCode) {
                    Logs.i("already latest version " + latestCode);
                    new Handler(Looper.getMainLooper()).post(() -> cb.onNewVersion("", ""));
                    return;
                }

                final String name = v.has("version_name") ? v.get("version_name").getAsString() : "";
                final String changelog = v.has("changelog") ? v.get("changelog").getAsString() : "";
                // 保存最新版本信息，供后续下载使用。
                latestVersion = v;
                latestCodeCache = latestCode;
                // 通知调用方有新版本（不下载）。
                new Handler(Looper.getMainLooper()).post(() -> cb.onNewVersion(name, changelog));
            } catch (Exception e) {
                Logs.e("version check failed", e);
                new Handler(Looper.getMainLooper()).post(() -> cb.onError(e.getMessage()));
            }
        }).start();
    }

    private static volatile JsonObject latestVersion;
    private static volatile int latestCodeCache;

    /** 下载最新版本 APK（用户点击「更新」后调用）。 */
    public static void downloadLatest(Context ctx, String sn, Callback cb) {
        if (latestVersion == null) {
            cb.onError("未检测到新版本，请先点击检测更新");
            return;
        }
        new Thread(() -> {
            try {
                File cached = cachedApk(ctx, latestCodeCache);
                if (cached.exists() && cached.length() > 0) {
                    String fileHash = latestVersion.has("file_hash") ? latestVersion.get("file_hash").getAsString() : "";
                    if (fileHash.isEmpty() || fileHash.equals(sha256(cached))) {
                        new Handler(Looper.getMainLooper()).post(() -> cb.onDownloaded(cached));
                        return;
                    }
                    cached.delete();
                }
                download(ctx, sn, latestVersion, latestCodeCache, cb);
            } catch (Exception e) {
                new Handler(Looper.getMainLooper()).post(() -> cb.onError(e.getMessage()));
            }
        }).start();
    }

    private static void download(Context ctx, String sn, JsonObject v, int latestCode, Callback cb) {
        try {
            String url = UpdaterLogic.downloadURL(Config.baseUrl, v.get("file_url").getAsString());
            File apk = cachedApk(ctx, latestCode);
            File tmp = new File(cacheDir(ctx), latestCode + ".apk.tmp");
            Logs.i("download apk " + url);
            Response resp = HttpClient.download(url, 0);
            if (!UpdaterLogic.isSuccess(resp.code())) {
                resp.close();
                new Handler(Looper.getMainLooper()).post(() -> cb.onError("下载失败（HTTP " + resp.code() + "）"));
                return;
            }
            try (InputStream in = resp.body().byteStream();
                 OutputStream out = new FileOutputStream(tmp)) {
                byte[] buf = new byte[8192];
                long total = resp.body().contentLength();
                long written = 0;
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    written += n;
                    final int pct = UpdaterLogic.progress(written, total);
                    new Handler(Looper.getMainLooper()).post(() -> cb.onProgress(pct));
                }
            }
            // 校验哈希（后端提供 file_hash 时），不一致则丢弃。
            String fileHash = v.has("file_hash") ? v.get("file_hash").getAsString() : "";
            if (!fileHash.isEmpty() && !fileHash.equals(sha256(tmp))) {
                tmp.delete();
                new Handler(Looper.getMainLooper()).post(() -> cb.onError("APK 校验失败"));
                return;
            }
            tmp.renameTo(apk);
            Reporter.event(sn, "version_download", "APK 下载完成: " + latestCode, true, null);
            new Handler(Looper.getMainLooper()).post(() -> cb.onDownloaded(apk));
        } catch (Exception e) {
            Logs.e("apk download failed", e);
            new Handler(Looper.getMainLooper()).post(() -> cb.onError(e.getMessage()));
        }
    }

    /** 清理缓存的 APK 安装包（供缓存清理调用）。 */
    public static void clearCache(Context ctx) {
        try {
            File dir = cacheDir(ctx);
            File[] files = dir.listFiles();
            if (files != null) {
                for (File f : files) {
                    //noinspection ResultOfMethodCallIgnored
                    f.delete();
                }
            }
            Logs.i("apk cache cleared");
        } catch (Exception e) {
            Logs.e("apk cache clear failed", e);
        }
    }

    public static void install(Context ctx, File apk) {
        try {
            Intent i = new Intent(Intent.ACTION_VIEW);
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.N) {
                // targetSdk >= 24 后禁止把 file:// URI 暴露给外部应用，改用 FileProvider 授权读取。
                Uri uri = com.addispatcher.tv.core.ApkFileProvider.uriFor(ctx, apk);
                i.setDataAndType(uri, "application/vnd.android.package-archive");
                i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } else {
                i.setDataAndType(Uri.fromFile(apk), "application/vnd.android.package-archive");
            }
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
            Reporter.event("", "version_download", "拉起安装: " + apk.getName(), true, null);
        } catch (Exception e) {
            Logs.e("install failed", e);
            Reporter.event("", "version_download", "安装失败，请手动安装: " + apk.getAbsolutePath(), false, null);
        }
    }

    /** 当前 App 的 versionCode（从 PackageManager 读取）。 */
    private static int getCurrentVersionCode(Context ctx) {
        try {
            return ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0).versionCode;
        } catch (Exception e) {
            return 1;
        }
    }

    private static String sha256(File f) {
        try (InputStream in = new FileInputStream(f)) {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
            byte[] d = md.digest();
            StringBuilder sb = new StringBuilder();
            for (byte b : d) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }
}
