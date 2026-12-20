package com.addispatcher.tv.core;

import android.content.Context;
import android.os.Build;
import android.provider.Settings;
import android.util.Log;

import java.io.File;
import java.security.MessageDigest;
import java.util.UUID;

/**
 * SN 生成：由设备硬件信息计算确定性哈希，卸载重装后仍是同一个 SN。
 *
 * 取料优先级（任一可用即参与计算）：
 *   1. android_id（Settings.Secure.ANDROID_ID，卸载重装不变，除非恢复出厂）
 *   2. 硬件序列号（Build.SERIAL，API 26+ 需权限，老设备可直接读）
 *   3. 品牌 + 型号 + 主板 + 设备指纹（同型号多台会重复，仅作兜底）
 *   4. 以上都拿不到时才生成随机 ID 并持久化（极少数异常设备）
 *
 * 结果取 SHA-256 前 32 位十六进制，与后端 devices.sn 字段长度一致。
 */
public final class SnGenerator {
    private static final String TAG = "SnGenerator";
    private static volatile String cachedSn;

    // 已知无效的 android_id（模拟器/部分 ROM 返回固定值）。
    private static final String[] INVALID_ANDROID_IDS = {
            "", "9774d56d682e549c", "unknown", "null"
    };

    private SnGenerator() {}

    public static synchronized String get(Context ctx) {
        if (cachedSn != null) return cachedSn;
        String sn = ctx.getSharedPreferences(Config.SN_PREF, Context.MODE_PRIVATE)
                .getString("sn", null);
        if (sn == null || sn.isEmpty()) {
            sn = generate(ctx);
            ctx.getSharedPreferences(Config.SN_PREF, Context.MODE_PRIVATE)
                    .edit().putString("sn", sn).apply();
        }
        cachedSn = sn;
        return sn;
    }

    /**
     * 计算设备指纹并派生 SN。
     * 优先用稳定硬件标识，使卸载重装后 SN 保持不变。
     */
    private static String generate(Context ctx) {
        String fingerprint = hardwareFingerprint(ctx);
        if (fingerprint.isEmpty()) {
            // 极端情况：所有硬件标识都取不到，退化为持久随机 ID（重装会变）。
            Log.w(TAG, "no hardware id available, fallback to random sn");
            fingerprint = "random:" + UUID.randomUUID();
        }
        return sha256("ad-dispatcher:" + fingerprint).substring(0, 32);
    }

    /** 采集可用于识别设备的硬件信息，返回空串表示全部不可用。 */
    private static String hardwareFingerprint(Context ctx) {
        String androidId = Settings.Secure.getString(ctx.getContentResolver(), Settings.Secure.ANDROID_ID);
        if (isValidAndroidId(androidId)) {
            return "android_id:" + androidId;
        }
        String serial = safeSerial();
        if (!serial.isEmpty()) {
            return "serial:" + serial;
        }
        // 最后兜底：型号组合（同型号多台会得到相同 SN，但至少重装稳定）。
        String combo = Build.BRAND + "|" + Build.MODEL + "|" + Build.BOARD + "|" + Build.DEVICE + "|" + Build.MANUFACTURER;
        if (!combo.replace("|", "").trim().isEmpty()) {
            return "model:" + combo;
        }
        return "";
    }

    private static boolean isValidAndroidId(String id) {
        if (id == null) return false;
        String v = id.trim().toLowerCase();
        for (String invalid : INVALID_ANDROID_IDS) {
            if (invalid.equals(v)) return false;
        }
        // android_id 正常为 16 位十六进制。
        return v.length() >= 8;
    }

    /** 硬件序列号：API 26+ 读取需要权限，失败时返回空串。 */
    @SuppressWarnings("deprecation")
    private static String safeSerial() {
        try {
            String s = Build.SERIAL;
            if (s == null) return "";
            s = s.trim();
            if (s.isEmpty() || "unknown".equalsIgnoreCase(s)) return "";
            return s;
        } catch (Exception e) {
            return "";
        }
    }

    public static String sha256(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(s.getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder();
            for (byte b : d) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            Log.e(TAG, "sha256 failed", e);
            return Integer.toHexString(s.hashCode());
        }
    }

    public static String appCacheDir(Context ctx) {
        File dir = new File(ctx.getFilesDir(), Config.CACHE_DIR);
        if (!dir.exists()) dir.mkdirs();
        return dir.getAbsolutePath();
    }
}
