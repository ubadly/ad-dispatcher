package com.addispatcher.tv.core;

/** 设备名称显示辅助：统一附加 SN 前六位，避免不同机型路径不一致。 */
public final class DeviceNameHelper {
    private DeviceNameHelper() {}

    public static String withSnSuffix(String name, String sn) {
        String base = name == null ? "" : name.trim();
        String prefix = sn == null ? "" : sn.trim();
        if (prefix.length() > 6) prefix = prefix.substring(0, 6);
        if (prefix.isEmpty()) return base;
        String suffix = "-" + prefix;
        if (!base.isEmpty() && base.endsWith(suffix)) return base;
        return base + suffix;
    }
}
