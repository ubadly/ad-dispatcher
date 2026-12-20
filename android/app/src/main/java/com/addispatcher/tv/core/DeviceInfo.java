package com.addispatcher.tv.core;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.os.Build;
import android.util.DisplayMetrics;

import com.google.gson.JsonObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.util.Enumeration;
import java.util.Locale;

/**
 * 设备信息采集：名称、网络、硬件配置等。集中在此，供 bootstrap 上报。
 */
public final class DeviceInfo {
    private DeviceInfo() {}

    private static volatile String resolvedMarketName = "";

    /** 本地兜底设备名：marketname prop 优先，失败用 Build.MODEL，并附加 SN 前六位。 */
    public static String displayName(Context ctx) {
        return DeviceNameHelper.withSnSuffix(cachedOrReflectedMarketName(), currentSn(ctx));
    }

    /** bootstrap 在后台线程调用：允许走 shell getprop，并附加 SN 前六位。 */
    public static String fullDeviceName(Context ctx) {
        return DeviceNameHelper.withSnSuffix(marketName(), currentSn(ctx));
    }

    private static String currentSn(Context ctx) {
        if (ctx == null) return "";
        try {
            String sn = com.addispatcher.tv.core.SnGenerator.get(ctx);
            return sn == null ? "" : sn;
        } catch (Exception e) {
            return "";
        }
    }

    private static String cachedOrReflectedMarketName() {
        if (!resolvedMarketName.isEmpty()) return resolvedMarketName;
        for (String prop : MARKET_PROPS) {
            String value = readPropViaReflection(prop);
            if (!value.isEmpty()) {
                resolvedMarketName = value;
                return value;
            }
        }
        return clean(safe(Build.MODEL));
    }

    /** 后台线程调用：反射优先，反射失败再走 shell getprop，结果缓存。 */
    public static String marketName() {
        String value = cachedOrReflectedMarketName();
        if (!value.isEmpty() && !clean(safe(Build.MODEL)).equals(value)) return value;
        for (String prop : MARKET_PROPS) {
            value = readPropViaShell(prop);
            if (!value.isEmpty()) {
                resolvedMarketName = value;
                return value;
            }
        }
        resolvedMarketName = clean(safe(Build.MODEL));
        return resolvedMarketName;
    }

    private static final String[] MARKET_PROPS = new String[]{
            "ro.product.marketname",
            "ro.vendor.oplus.market.name",
            "ro.system.product.marketname",
            "ro.vendor.product.marketname",
            "ro.product.vendor.marketname",
            "ro.display.series",
            "ro.product.model"
    };

    private static String readPropViaReflection(String key) {
        try {
            Class<?> cls = Class.forName("android.os.SystemProperties");
            java.lang.reflect.Method get = cls.getMethod("get", String.class);
            Object value = get.invoke(null, key);
            return clean(value == null ? "" : value.toString());
        } catch (Exception e) {
            return "";
        }
    }

    /** 子线程 shell getprop，主线程调用不会阻塞。 */
    public static void loadMarketNameAsync(final MarketNameCallback cb) {
        new Thread(() -> {
            String found = clean(safe(Build.MODEL));
            for (String prop : MARKET_PROPS) {
                String value = readPropViaShell(prop);
                if (!value.isEmpty()) {
                    found = value;
                    break;
                }
            }
            final String result = found;
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                if (cb != null) cb.onMarketName(result);
            });
        }, "market-name").start();
    }

    public interface MarketNameCallback {
        void onMarketName(String name);
    }

    private static String readPropViaShell(String key) {
        Process process = null;
        try {
            process = Runtime.getRuntime().exec(new String[]{"getprop", key});
            BufferedReader reader = new BufferedReader(new java.io.InputStreamReader(process.getInputStream()));
            String line = reader.readLine();
            try { process.waitFor(); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
            return clean(line == null ? "" : line);
        } catch (Exception e) {
            return "";
        } finally {
            if (process != null) process.destroy();
        }
    }

    public static String manufacturer() { return safe(Build.MANUFACTURER); }
    public static String brand() { return safe(Build.BRAND); }
    public static String model() { return safe(Build.MODEL); }

    /** 网络类型：wifi / ethernet / cellular / unknown。 */
    public static String networkType(Context ctx) {
        try {
            ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            NetworkInfo ni = cm != null ? cm.getActiveNetworkInfo() : null;
            if (ni == null) return "unknown";
            int type = ni.getType();
            if (type == ConnectivityManager.TYPE_WIFI) return "wifi";
            if (type == ConnectivityManager.TYPE_ETHERNET) return "ethernet";
            if (type == ConnectivityManager.TYPE_MOBILE) return "cellular";
            return "unknown";
        } catch (Exception e) {
            return "unknown";
        }
    }

    /** 局域网 IP：WiFi 优先，回退遍历网卡（兼容以太网）。 */
    public static String localIp(Context ctx) {
        try {
            android.net.wifi.WifiManager wm = (android.net.wifi.WifiManager) ctx.getSystemService(Context.WIFI_SERVICE);
            if (wm != null && wm.getConnectionInfo() != null) {
                int ipInt = wm.getConnectionInfo().getIpAddress();
                if (ipInt != 0) {
                    return String.format(Locale.US, "%d.%d.%d.%d",
                            (ipInt & 0xff), (ipInt >> 8 & 0xff), (ipInt >> 16 & 0xff), (ipInt >> 24 & 0xff));
                }
            }
        } catch (Exception ignored) {}
        try {
            Enumeration<java.net.NetworkInterface> nis = java.net.NetworkInterface.getNetworkInterfaces();
            while (nis.hasMoreElements()) {
                java.net.NetworkInterface ni = nis.nextElement();
                if (ni.isLoopback() || !ni.isUp()) continue;
                Enumeration<java.net.InetAddress> addrs = ni.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    java.net.InetAddress addr = addrs.nextElement();
                    if (addr.isLoopbackAddress()) continue;
                    if (addr instanceof java.net.Inet4Address) {
                        String ip = addr.getHostAddress();
                        if (ip != null && !ip.startsWith("169.254")) return ip;
                    }
                }
            }
        } catch (Exception ignored) {}
        return "";
    }

    /** WiFi SSID。 */
    public static String wifiInfo(Context ctx) {
        try {
            android.net.wifi.WifiManager wm = (android.net.wifi.WifiManager) ctx.getSystemService(Context.WIFI_SERVICE);
            if (wm != null && wm.getConnectionInfo() != null) {
                String ssid = wm.getConnectionInfo().getSSID();
                return ssid == null ? "" : ssid;
            }
        } catch (Exception ignored) {}
        return "";
    }

    /** CPU 型号（/proc/cpuinfo）。 */
    public static String cpuModel() {
        BufferedReader br = null;
        try {
            br = new BufferedReader(new FileReader("/proc/cpuinfo"));
            String line;
            while ((line = br.readLine()) != null) {
                if (line.startsWith("Hardware") || line.startsWith("Processor")) {
                    int idx = line.indexOf(':');
                    if (idx > 0) return line.substring(idx + 1).trim();
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (br != null) try { br.close(); } catch (Exception ignored) {}
        }
        return "";
    }

    /** CPU 核心数。 */
    public static int cpuCores() {
        try {
            return Runtime.getRuntime().availableProcessors();
        } catch (Exception e) {
            return 0;
        }
    }

    /** 总内存（字节），/proc/meminfo MemTotal。 */
    public static long totalRAM() {
        BufferedReader br = null;
        try {
            br = new BufferedReader(new FileReader("/proc/meminfo"));
            String line;
            while ((line = br.readLine()) != null) {
                if (line.startsWith("MemTotal:")) {
                    String[] parts = line.split("\\s+");
                    if (parts.length >= 2) return Long.parseLong(parts[1]) * 1024L;
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (br != null) try { br.close(); } catch (Exception ignored) {}
        }
        return 0;
    }

    public static long totalStorage() {
        try {
            android.os.StatFs sf = new android.os.StatFs(android.os.Environment.getDataDirectory().getAbsolutePath());
            return sf.getTotalBytes();
        } catch (Exception e) {
            return 0;
        }
    }

    public static long availableStorage() {
        try {
            android.os.StatFs sf = new android.os.StatFs(android.os.Environment.getDataDirectory().getAbsolutePath());
            return sf.getAvailableBytes();
        } catch (Exception e) {
            return 0;
        }
    }

    /** 屏幕信息（width/height/density），用于 bootstrap。 */
    public static void addScreenInfo(JsonObject body, Context ctx) {
        try {
            DisplayMetrics dm = ctx.getResources().getDisplayMetrics();
            body.addProperty("screen_width", dm.widthPixels);
            body.addProperty("screen_height", dm.heightPixels);
            body.addProperty("screen_density", dm.density);
        } catch (Exception ignored) {}
    }

    private static String safe(String s) { return s == null ? "" : s.trim(); }

    private static String clean(String s) {
        if (s == null || s.isEmpty()) return "device";
        String c = s.replaceAll("[^a-zA-Z0-9_\\- ]", "");
        if (c.trim().isEmpty()) return "device";
        if (c.length() > 30) c = c.substring(0, 30);
        return c;
    }
}
