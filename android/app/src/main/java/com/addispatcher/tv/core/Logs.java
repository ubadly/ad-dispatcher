package com.addispatcher.tv.core;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** 终端本地运行日志：轮转、清理、打包。日志与素材缓存完全独立。 */
public final class Logs {
    private static final String TAG = "AdAgent";
    private static final String ACTIVE = "agent.log";
    private static final int MAX_ACTIVE_BYTES = 2 * 1024 * 1024;
    private static final int MAX_ARCHIVES = 3;
    private static final long RETAIN_MS = 7L * 24 * 60 * 60 * 1000;

    private static volatile File logDir;

    private Logs() {}

    public static synchronized void init(File dir) {
        logDir = dir;
        if (dir != null && !dir.exists()) dir.mkdirs();
    }

    public static void d(String msg) { write("D", msg); }
    public static void i(String msg) { write("I", msg); }
    public static void w(String msg) { write("W", msg); }
    public static void e(String msg, Throwable t) {
        java.io.StringWriter sw = new java.io.StringWriter();
        if (t != null) t.printStackTrace(new java.io.PrintWriter(sw));
        write("E", msg + (t != null ? "\n" + sw.toString() : ""));
    }

    private static synchronized void write(String level, String msg) {
        String line = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(new Date())
                + " [" + level + "] " + msg;
        android.util.Log.println(levelToInt(level), TAG, line);
        File dir = logDir;
        if (dir == null) return;
        try {
            rotateIfNeededLocked(dir);
            try (FileOutputStream fos = new FileOutputStream(new File(dir, ACTIVE), true)) {
                fos.write((line + "\n").getBytes("UTF-8"));
            }
        } catch (IOException ignored) {
        }
    }

    private static void rotateIfNeededLocked(File dir) throws IOException {
        File active = new File(dir, ACTIVE);
        if (!active.exists() || active.length() < MAX_ACTIVE_BYTES) return;
        String ts = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date());
        File archive = new File(dir, "agent-" + ts + ".log");
        if (!active.renameTo(archive)) return;
        pruneLocked(dir);
    }

    /** 按保留周期清理旧日志；清理缓存命令不得调用这里。 */
    public static synchronized int cleanupOldLogs() {
        File dir = logDir;
        if (dir == null) return 0;
        long now = System.currentTimeMillis();
        int removed = 0;
        File[] files = dir.listFiles();
        if (files == null) return 0;
        for (File f : files) {
            if (!f.isFile() || !f.getName().startsWith("agent")) continue;
            if (ACTIVE.equals(f.getName())) continue;
            if (now - f.lastModified() > RETAIN_MS && f.delete()) removed++;
        }
        return removed;
    }

    /** 清除全部本地运行日志；与素材缓存无关。 */
    public static synchronized boolean clearLogs() {
        File dir = logDir;
        if (dir == null) return false;
        File[] files = dir.listFiles();
        if (files != null) {
            for (File f : files) {
                if (f.isFile() && f.getName().startsWith("agent")) {
                    if (!f.delete()) return false;
                }
            }
        }
        return true;
    }

    /** 打包全部本地日志为 zip。 */
    public static synchronized File zipLogs(File cacheDir, String sn) {
        File dir = logDir;
        if (dir == null) return null;
        File[] files = dir.listFiles();
        if (files == null) return null;
        List<File> logs = new ArrayList<>();
        for (File f : files) {
            if (f.isFile() && f.getName().startsWith("agent")) logs.add(f);
        }
        if (logs.isEmpty()) return null;
        logs.sort(Comparator.comparingLong(File::lastModified).reversed());
        File outDir = new File(cacheDir, "log_upload");
        if (!outDir.exists()) outDir.mkdirs();
        String name = "logs-" + sanitize(sn) + "-" + System.currentTimeMillis() + ".zip";
        File zip = new File(outDir, name);
        try (java.util.zip.ZipOutputStream zos = new java.util.zip.ZipOutputStream(new FileOutputStream(zip))) {
            for (File f : logs) {
                java.util.zip.ZipEntry entry = new java.util.zip.ZipEntry(f.getName());
                entry.setTime(f.lastModified());
                zos.putNextEntry(entry);
                java.io.FileInputStream in = new java.io.FileInputStream(f);
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) zos.write(buf, 0, n);
                in.close();
                zos.closeEntry();
            }
            return zip;
        } catch (IOException e) {
            return null;
        }
    }

    private static void pruneLocked(File dir) {
        File[] files = dir.listFiles();
        if (files == null) return;
        List<File> archives = new ArrayList<>();
        for (File f : files) {
            if (f.isFile() && !ACTIVE.equals(f.getName()) && f.getName().startsWith("agent-")) archives.add(f);
        }
        archives.sort(Comparator.comparingLong(File::lastModified).reversed());
        for (int i = MAX_ARCHIVES; i < archives.size(); i++) {
            if (!archives.get(i).delete()) android.util.Log.w(TAG, "delete old log failed");
        }
    }

    private static String sanitize(String s) {
        if (s == null) return "unknown";
        return s.replaceAll("[^a-zA-Z0-9_-]", "_");
    }

    private static int levelToInt(String l) {
        switch (l) {
            case "D": return android.util.Log.DEBUG;
            case "W": return android.util.Log.WARN;
            case "E": return android.util.Log.ERROR;
            default: return android.util.Log.INFO;
        }
    }
}
