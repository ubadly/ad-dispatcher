package com.addispatcher.tv.cache;

import android.content.Context;

import com.addispatcher.tv.core.Api;
import com.addispatcher.tv.core.Config;
import com.addispatcher.tv.core.HttpClient;
import com.addispatcher.tv.core.Logs;
import com.addispatcher.tv.core.SnGenerator;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import okhttp3.Response;

/**
 * 本地素材缓存：以 asset_hash 命名，写入校验哈希；定时扫描淘汰（保护集优先）。
 */
public final class CacheManager {
    private final File cacheDir;

    public CacheManager(Context ctx) {
        cacheDir = new File(SnGenerator.appCacheDir(ctx));
        if (!cacheDir.exists()) cacheDir.mkdirs();
    }

    public File cacheDir() {
        return cacheDir;
    }

    public File fileFor(String hash) {
        return new File(cacheDir, hash);
    }

    public boolean has(String hash) {
        File f = fileFor(hash);
        return f.exists() && f.length() > 0;
    }

    /** 下载进度回调（0-100），用于上报后台展示。 */
    public interface ProgressListener {
        void onProgress(int percent);
    }

    /**
     * 下载素材到本地，校验哈希；成功返回 true。
     * 支持断点续传：已存在 .tmp 时从断点处用 Range 继续，服务器不支持则从头重下。
     */
    public boolean download(String sn, String baseUrl, String hash) throws Exception {
        return download(sn, baseUrl, hash, null);
    }

    /** 带进度回调的下载。 */
    public boolean download(String sn, String baseUrl, String hash, ProgressListener progress) throws Exception {
        File target = fileFor(hash);
        if (target.exists() && target.length() > 0) {
            // 校验已存在文件哈希，一致则跳过。
            if (hash.equals(sha256(target))) {
                touch(target);
                return true;
            }
            target.delete();
        }
        File tmp = new File(cacheDir, hash + ".tmp");
        long offset = tmp.exists() ? tmp.length() : 0;
        // 素材与后台同域：直接用访问后端的 baseUrl 拼接下载地址。
        String url = baseUrl + "/api/asset/" + hash;
        Logs.i("download asset " + hash + (offset > 0 ? " resume from " + offset : ""));
        try (Response resp = HttpClient.download(url, offset)) {
            // 416：本地分片已不小于服务端文件（上次其实已下完），直接进入哈希校验。
            if (resp.code() == 416 && offset > 0) {
                Logs.i("partial file already complete, verify hash " + hash);
            } else if (!resp.isSuccessful() || resp.body() == null) {
                throw new Exception("download failed " + resp.code());
            } else {
                // 请求了续传但服务器返回 200（不支持 Range）：丢弃旧分片从头写。
                if (offset > 0 && resp.code() != 206) {
                    Logs.w("server ignored Range, restart download " + hash);
                    offset = 0;
                    if (tmp.exists() && !tmp.delete()) {
                        throw new Exception("cannot reset partial file");
                    }
                }
                try (InputStream in = resp.body().byteStream();
                     java.io.RandomAccessFile out = new java.io.RandomAccessFile(tmp, "rw")) {
                    out.seek(offset);
                    // 总大小：优先 Content-Length + 已有偏移（续传时是剩余长度）。
                    long total = resp.body().contentLength() > 0 ? resp.body().contentLength() + offset : 0;
                    long written = offset;
                    int lastPct = -1;
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        out.write(buf, 0, n);
                        written += n;
                        if (progress != null && total > 0) {
                            int pct = (int) Math.min(99, written * 100 / total);
                            if (pct != lastPct) {
                                lastPct = pct;
                                progress.onProgress(pct);
                            }
                        }
                    }
                }
            }
        }
        // 校验哈希，不一致删除重下（仅一次）。
        if (!hash.equals(sha256(tmp))) {
            tmp.delete();
            throw new Exception("hash mismatch for " + hash);
        }
        if (!tmp.renameTo(target)) {
            // 目标已存在（并发下载完成）时 rename 可能失败，直接采用已有文件。
            if (!target.exists()) throw new Exception("rename failed");
            tmp.delete();
        }
        touch(target);
        return true;
    }

    /**
     * 申请下载名额（严格串行）：未获准时按后端建议的间隔退避重试，直到拿到名额。
     * 队列是**全局**的：同一时刻只有 N 台设备在下载（默认 1），不区分策略。
     * 用完必须调用 {@link #releaseSlot(String, String)}，否则会卡住下一台设备。
     */
    public void acquireSlot(String sn) throws Exception {
        acquireSlot(sn, null, false);
    }

    /** 申请下载名额；cancelled 返回 true 时放弃等待（策略已切换等）。 */
    public void acquireSlot(String sn, CancelCheck cancelled) throws Exception {
        acquireSlot(sn, cancelled, false);
    }

    /**
     * 申请/续期下载名额。
     * quiet=true 用于下载过程中续期（已持有名额时不重复打日志）。
     * 连续失败超过 MAX_ACQUIRE_FAILURES 次后放弃，避免后端异常时设备永久卡在下载线程。
     */
    public void acquireSlot(String sn, CancelCheck cancelled, boolean quiet) throws Exception {
        boolean first = true;
        int failures = 0;
        while (true) {
            if (cancelled != null && cancelled.isCancelled()) {
                throw new Exception("download cancelled");
            }
            Api.SlotResult r = Api.acquireDownloadSlot(sn);
            if (r.allowed) {
                if (!quiet || first) Logs.i("download slot acquired, sn=" + sn);
                return;
            }
            // 设备被禁用/未审核：停止排队，由心跳兜底逻辑处理停止播放。
            if (r.forbidden) {
                throw new Exception("device not allowed: " + r.error);
            }
            if (r.error != null && !r.error.isEmpty()) {
                // 接口异常（非排队）：记录并累计失败次数。
                Logs.w("acquire slot error: " + r.error);
                if (++failures >= MAX_ACQUIRE_FAILURES) {
                    throw new Exception("acquire slot failed too many times: " + r.error);
                }
            } else {
                Logs.i("download queued, position=" + r.position + ", wait=" + r.waitSeconds + "s");
                failures = 0;
            }
            first = false;
            int wait = r.waitSeconds > 0 ? r.waitSeconds : 10;
            // 分片睡眠，便于及时响应取消。
            for (int i = 0; i < wait; i++) {
                if (cancelled != null && cancelled.isCancelled()) {
                    throw new Exception("download cancelled");
                }
                try {
                    Thread.sleep(1000L);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new Exception("download cancelled");
                }
            }
        }
    }

    // 申请名额连续失败上限（约 5 分钟），超过则放弃本次下载。
    private static final int MAX_ACQUIRE_FAILURES = 30;

    /** 取消检查回调。 */
    public interface CancelCheck {
        boolean isCancelled();
    }

    /** 释放下载名额，放行下一台排队设备。 */
    public void releaseSlot(String sn) {
        Api.releaseDownloadSlot(sn);
    }

    /** 单素材当前下载进度（0-100），state=1 时使用；下载完成/失败后移除。 */
    private final Map<String, Integer> progressMap = new java.util.concurrent.ConcurrentHashMap<>();

    /** 当前正在下载的素材进度快照。 */
    public Map<String, Integer> downloadingProgress() {
        return new HashMap<>(progressMap);
    }

    /** 记录/更新某素材的下载进度（供后台展示）。 */
    public void setProgress(String hash, int percent) {
        progressMap.put(hash, Math.max(0, Math.min(99, percent)));
    }

    /** 移除某素材的进度记录（下载完成或失败）。 */
    public void clearProgress(String hash) {
        progressMap.remove(hash);
    }

    /** 已缓存素材的文件大小：asset_hash -> 字节数（随缓存上报，后台直接展示）。 */
    public Map<String, Long> cachedSizes() {
        Map<String, Long> map = new HashMap<>();
        File[] files = cacheDir.listFiles();
        if (files == null) return map;
        for (File f : files) {
            if (f.isDirectory()) continue;
            String name = f.getName();
            if (name.endsWith(".tmp") || name.equals("plan.json") || name.equals("plan.hash")) continue;
            if (f.length() > 0) map.put(name, f.length());
        }
        return map;
    }

    /** 列出当前已缓存的全部 asset_hash（不含 .tmp 临时文件）。 */
    public List<String> cachedHashes() {
        List<String> list = new ArrayList<>();
        File[] files = cacheDir.listFiles();
        if (files == null) return list;
        for (File f : files) {
            if (f.isDirectory()) continue;
            String name = f.getName();
            if (name.endsWith(".tmp") || name.equals("plan.json") || name.equals("plan.hash")) continue;
            if (f.length() > 0) list.add(name);
        }
        return list;
    }

    /** 更新最后访问时间。 */
    public void touch(File f) {
        f.setLastModified(System.currentTimeMillis());
    }

    /** 清理非保护缓存：先过期，再按容量淘汰。返回统计。 */
    public CleanResult clean(Set<String> protectedHashes) {
        CleanResult result = new CleanResult();
        File[] files = cacheDir.listFiles();
        if (files == null) return result;

        long now = System.currentTimeMillis();
        long expireMs = Config.assetExpireDays * 24L * 3600 * 1000L;

        List<File> nonProtected = new ArrayList<>();
        long totalSize = 0;
        for (File f : files) {
            if (f.isDirectory() || !isAssetCacheFile(f)) continue;
            String hash = f.getName();
            if (protectedHashes.contains(hash)) continue; // 保护集不删
            nonProtected.add(f);
            totalSize += f.length();
        }

        // 第一步：删除过期、不在保护集。
        List<File> remaining = new ArrayList<>();
        for (File f : nonProtected) {
            if (now - f.lastModified() > expireMs) {
                long len = f.length();
                if (f.delete()) {
                    result.freed += len;
                    result.count++;
                } else {
                    result.failed.add(f.getName());
                }
            } else {
                remaining.add(f);
            }
        }

        // 第二步：容量超限按最后访问时间从旧到新删。
        remaining.sort((a, b) -> Long.compare(a.lastModified(), b.lastModified()));
        long current = remaining.stream().mapToLong(File::length).sum();
        for (File f : remaining) {
            if (current <= Config.maxCacheSize) break;
            long len = f.length();
            if (f.delete()) {
                current -= len;
                result.freed += len;
                result.count++;
            } else {
                result.failed.add(f.getName());
            }
        }
        if (result.count > 0) {
            Logs.i("cache cleaned: " + result.count + " files, " + result.freed + " bytes freed");
        }
        return result;
    }

    /** 清除全部非保护缓存（远程指令）。 */
    public CleanResult clearAll(Set<String> protectedHashes) {
        CleanResult result = new CleanResult();
        File[] files = cacheDir.listFiles();
        if (files == null) return result;
        for (File f : files) {
            if (f.isDirectory() || !isAssetCacheFile(f)) continue;
            if (protectedHashes.contains(f.getName())) continue;
            long len = f.length();
            if (f.delete()) {
                result.freed += len;
                result.count++;
            } else {
                result.failed.add(f.getName());
            }
        }
        return result;
    }

    /** Only hash-named completed asset files participate in eviction; plan metadata and partial files are preserved. */
    private static boolean isAssetCacheFile(File f) {
        String name = f.getName();
        if (name.endsWith(".tmp") || "plan.json".equals(name) || "plan.hash".equals(name)) return false;
        return name.matches("[0-9a-fA-F]{64}");
    }

    public static class CleanResult {
        public int count;
        public long freed;
        public List<String> failed = new ArrayList<>();
    }

    private static String sha256(File f) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        try (InputStream in = new java.io.FileInputStream(f)) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
        }
        byte[] d = md.digest();
        StringBuilder sb = new StringBuilder();
        for (byte b : d) sb.append(String.format("%02x", b));
        return sb.toString();
    }
}
