package com.addispatcher.tv.core;

/** Security rules for APK cache files exposed by the local content provider. */
public final class ApkPathPolicy {
    private ApkPathPolicy() {}

    public static boolean isAllowedApkFileName(String name) {
        if (name == null || name.isEmpty()) return false;
        if (name.indexOf('/') >= 0 || name.indexOf('\\') >= 0) return false;
        if (!name.endsWith(".apk")) return false;
        String base = new java.io.File(name).getName();
        return base.equals(name);
    }
}
