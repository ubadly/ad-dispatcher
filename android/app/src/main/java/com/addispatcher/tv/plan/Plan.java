package com.addispatcher.tv.plan;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * 播放策略：解析（多时段 slots）、本地持久化 plan_hash。
 */
public final class Plan {
    public String planHash = "";
    public String name = "";
    public List<Slot> slots = new ArrayList<>();

    public static class Item {
        public int type;           // 1 图片 2 视频 3 网页
        public String assetHash = "";
        public String url = "";
        public int duration = 8;   // 图片停留
        public int volume = 80;
        public boolean muted;
        public boolean loop = true;
        public boolean autoRefresh;
        public int refreshInterval = 60;
        public int rotation = 0; // 0/90/180/270，顺时针旋转播放画面
        public com.addispatcher.tv.core.ScaleConfig scaleConfig;
        // 素材切换过渡动画预设：none/fade/slide_left/slide_right/slide_up/slide_down/zoom。
        // 空串 = 未配置（跟随设备级/全局默认）；"none" = 显式硬切。
        public String transition = "";
        // 素材级过渡时长（毫秒），0 = 未配置，跟随设备级/全局默认。
        public int transitionDuration = 0;
    }

    public static class Slot {
        public int dateType;        // 0=每周循环 1=具体日期
        public List<Integer> weekdays = new ArrayList<>();
        public String date = "";    // "YYYY-MM-DD"
        public String startTime = "00:00";
        public String endTime = "23:59";
        public boolean preload = true;
        public boolean enabled = true;
        public com.addispatcher.tv.core.ScaleConfig defaultScaleConfig;
        // 时段级默认过渡动画：仅在该时段内未配置的素材生效，可被素材级覆盖。
        public String defaultTransition = "";
        public int defaultTransitionDuration = 0;
        public List<Item> items = new ArrayList<>();
    }

    public static Plan parse(JsonObject obj) {
        Plan p = new Plan();
        if (obj == null) return p;
        if (obj.has("plan_hash")) p.planHash = obj.get("plan_hash").getAsString();
        if (obj.has("name")) p.name = obj.get("name").getAsString();
        JsonArray slots = obj.getAsJsonArray("slots");
        if (slots != null) {
            for (JsonElement e : slots) {
                p.slots.add(parseSlot(e.getAsJsonObject()));
            }
        }
        return p;
    }

    private static Slot parseSlot(JsonObject o) {
        Slot s = new Slot();
        if (o.has("default_scale_config") && o.get("default_scale_config").isJsonObject()) {
            s.defaultScaleConfig = com.addispatcher.tv.core.ScaleConfig.from(o.getAsJsonObject("default_scale_config"));
        }
        // 时段级默认过渡：后端下发 JSON 对象 {"mode":"fade","duration":350}；兼容旧字符串形式。
        if (o.has("default_transition") && o.get("default_transition").isJsonObject()) {
            JsonObject tr = o.getAsJsonObject("default_transition");
            if (tr.has("mode") && !tr.get("mode").isJsonNull()) {
                s.defaultTransition = tr.get("mode").getAsString();
            }
            if (tr.has("duration") && !tr.get("duration").isJsonNull()) {
                s.defaultTransitionDuration = tr.get("duration").getAsInt();
            }
        } else if (o.has("default_transition") && o.get("default_transition").isJsonPrimitive()) {
            s.defaultTransition = o.get("default_transition").getAsString();
        }
        s.dateType = o.has("date_type") ? o.get("date_type").getAsInt() : 0;
        s.date = o.has("date") ? o.get("date").getAsString() : "";
        s.startTime = o.has("start_time") ? o.get("start_time").getAsString() : "00:00";
        s.endTime = o.has("end_time") ? o.get("end_time").getAsString() : "23:59";
        s.preload = !o.has("preload") || o.get("preload").getAsBoolean();
        s.enabled = !o.has("enabled") || o.get("enabled").getAsBoolean();
        JsonArray wd = o.getAsJsonArray("weekdays");
        if (wd != null) {
            for (JsonElement w : wd) s.weekdays.add(w.getAsInt());
        }
        JsonArray arr = o.getAsJsonArray("items");
        if (arr != null) {
            for (JsonElement e : arr) s.items.add(parseItem(e.getAsJsonObject()));
        }
        return s;
    }

    private static Item parseItem(JsonObject o) {
        Item it = new Item();
        it.type = o.has("type") ? o.get("type").getAsInt() : 1;
        it.assetHash = o.has("asset_hash") ? o.get("asset_hash").getAsString() : "";
        it.url = o.has("url") ? o.get("url").getAsString() : "";
        it.duration = o.has("duration") ? o.get("duration").getAsInt() : 8;
        it.volume = o.has("volume") ? o.get("volume").getAsInt() : 80;
        it.muted = o.has("muted") && o.get("muted").getAsBoolean();
        it.loop = !o.has("loop") || o.get("loop").getAsBoolean();
        it.autoRefresh = o.has("auto_refresh") && o.get("auto_refresh").getAsBoolean();
        it.refreshInterval = o.has("refresh_interval") ? o.get("refresh_interval").getAsInt() : 60;
        if (o.has("rotation") && o.get("rotation").isJsonPrimitive()) {
            int r = o.get("rotation").getAsInt();
            it.rotation = (r == 90 || r == 180 || r == 270) ? r : 0;
        }
        if (o.has("scale_config") && o.get("scale_config").isJsonObject()) {
            it.scaleConfig = com.addispatcher.tv.core.ScaleConfig.from(o.getAsJsonObject("scale_config"));
        }
        if (o.has("transition") && o.get("transition").isJsonPrimitive()) {
            // 保留原始值：空串=未配置，none=显式硬切，非法值由 Transition.resolve 兜底。
            it.transition = o.get("transition").getAsString();
        }
        if (o.has("transition_duration") && !o.get("transition_duration").isJsonNull()) {
            it.transitionDuration = o.get("transition_duration").getAsInt();
        }
        return it;
    }

    /** 提取策略内全部 asset_hash（保护集，跨所有 slot）。 */
    public List<String> assetHashes() {
        List<String> list = new ArrayList<>();
        for (Slot s : slots) {
            for (Item it : s.items) {
                if (it.assetHash != null && !it.assetHash.isEmpty()) list.add(it.assetHash);
            }
        }
        return list;
    }

    public static String loadLocalHash(File dir) {
        File f = new File(dir, "plan.hash");
        if (!f.exists()) return "";
        try {
            byte[] b = new byte[(int) f.length()];
            java.io.FileInputStream in = new java.io.FileInputStream(f);
            in.read(b);
            in.close();
            return new String(b, StandardCharsets.UTF_8).trim();
        } catch (IOException e) {
            return "";
        }
    }

    public static void saveLocalHash(File dir, String hash) {
        try {
            File f = new File(dir, "plan.hash");
            FileOutputStream out = new FileOutputStream(f);
            out.write(hash.getBytes(StandardCharsets.UTF_8));
            out.close();
        } catch (IOException ignored) {
        }
    }

    public static String canonicalJson(JsonObject obj) {
        // 简化：直接序列化（后端 plan_hash 由后端计算，终端只透传）。
        return obj != null ? obj.toString() : "";
    }

    /** 保存完整策略 JSON（离线兜底用，含 slots/items）。 */
    public static void saveLocalPlan(File dir, JsonObject planObj) {
        try {
            File f = new File(dir, "plan.json");
            FileOutputStream out = new FileOutputStream(f);
            out.write(planObj.toString().getBytes(StandardCharsets.UTF_8));
            out.close();
        } catch (IOException ignored) {
        }
    }

    /** 加载本地完整策略 JSON；不存在或损坏返回 null。 */
    public static JsonObject loadLocalPlan(File dir) {
        File f = new File(dir, "plan.json");
        if (!f.exists()) return null;
        try {
            byte[] b = new byte[(int) f.length()];
            java.io.FileInputStream in = new java.io.FileInputStream(f);
            int n = in.read(b);
            in.close();
            if (n <= 0) return null;
            String json = new String(b, 0, n, StandardCharsets.UTF_8);
            return JsonParser.parseString(json).getAsJsonObject();
        } catch (Exception e) {
            return null;
        }
    }

    /** 清空本地策略缓存（设备被禁用时调用，避免继续展示旧素材）。 */
    public static void clearLocal(File dir) {
        try { new File(dir, "plan.json").delete(); } catch (Exception ignored) {}
        try { new File(dir, "plan.hash").delete(); } catch (Exception ignored) {}
    }
}
