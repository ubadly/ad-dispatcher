package com.addispatcher.tv.core;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** 统一显示配置：mode=fill/fit/ratio/pixel。 */
public final class ScaleConfig {
    public String mode = "fill";
    public String preset = "";
    public int ratioWidth;
    public int ratioHeight;
    public int widthPx;
    public int heightPx;

    public static ScaleConfig fill() {
        ScaleConfig c = new ScaleConfig();
        c.mode = "fill";
        return c;
    }

    public static ScaleConfig fromJson(String json) {
        ScaleConfig c = fill();
        if (json == null || json.trim().isEmpty()) return c;
        try {
            JsonObject o = JsonParser.parseString(json).getAsJsonObject();
            c.mode = str(o, "mode", "fill");
            c.preset = str(o, "preset", "");
            c.ratioWidth = num(o, "ratio_width");
            c.ratioHeight = num(o, "ratio_height");
            c.widthPx = num(o, "width_px");
            c.heightPx = num(o, "height_px");
            if ("ratio".equals(c.mode) && !"custom".equals(c.preset)) {
                int[] r = ratioOf(c.preset);
                if (r[0] > 0) { c.ratioWidth = r[0]; c.ratioHeight = r[1]; }
            }
        } catch (Exception ignored) {}
        return c;
    }

    public static ScaleConfig from(JsonObject o) {
        return o == null ? null : fromJson(o.toString());
    }

    public static ScaleConfig resolve(ScaleConfig item, ScaleConfig device, ScaleConfig plan, ScaleConfig global) {
        if (item != null) return item;
        if (device != null) return device;
        if (plan != null) return plan;
        return global == null ? fill() : global;
    }

    /** 返回目标显示区域 x,y,w,h；fill 返回整屏，fit 返回 null 表示按素材比例。 */
    public int[] targetRect(int screenW, int screenH) {
        if ("ratio".equals(mode) && ratioWidth > 0 && ratioHeight > 0) {
            int w = screenW;
            int h = (int) ((long) w * ratioHeight / ratioWidth);
            if (h > screenH) { h = screenH; w = (int) ((long) h * ratioWidth / ratioHeight); }
            return centered(screenW, screenH, w, h);
        }
        if ("pixel".equals(mode) && widthPx > 0 && heightPx > 0) {
            float scale = Math.min((float) screenW / widthPx, (float) screenH / heightPx);
            if (scale > 1f) scale = 1f;
            int w = Math.max(1, (int) (widthPx * scale));
            int h = Math.max(1, (int) (heightPx * scale));
            return centered(screenW, screenH, w, h);
        }
        if ("fill".equals(mode)) return new int[]{0, 0, screenW, screenH};
        return null;
    }

    public String toJson() {
        JsonObject o = new JsonObject();
        o.addProperty("mode", mode);
        if (!preset.isEmpty()) o.addProperty("preset", preset);
        if (ratioWidth > 0) o.addProperty("ratio_width", ratioWidth);
        if (ratioHeight > 0) o.addProperty("ratio_height", ratioHeight);
        if (widthPx > 0) o.addProperty("width_px", widthPx);
        if (heightPx > 0) o.addProperty("height_px", heightPx);
        return o.toString();
    }

    private static int[] centered(int sw, int sh, int w, int h) {
        return new int[]{(sw - w) / 2, (sh - h) / 2, w, h};
    }

    private static int[] ratioOf(String preset) {
        if ("16:9".equals(preset)) return new int[]{16, 9};
        if ("4:3".equals(preset)) return new int[]{4, 3};
        if ("1:1".equals(preset)) return new int[]{1, 1};
        return new int[]{0, 0};
    }

    private static String str(JsonObject o, String key, String def) {
        return o.has(key) && !o.get(key).isJsonNull() ? o.get(key).getAsString() : def;
    }

    private static int num(JsonObject o, String key) {
        return o.has(key) && !o.get(key).isJsonNull() ? o.get(key).getAsInt() : 0;
    }
}
