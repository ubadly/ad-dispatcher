package com.addispatcher.tv;

public final class ScaleConfigTest {
    public static void main(String[] args) {
        com.addispatcher.tv.core.ScaleConfig fill = com.addispatcher.tv.core.ScaleConfig.fromJson("{\"mode\":\"fill\"}");
        com.addispatcher.tv.core.ScaleConfig item = com.addispatcher.tv.core.ScaleConfig.fromJson("{\"mode\":\"fit\"}");
        com.addispatcher.tv.core.ScaleConfig device = com.addispatcher.tv.core.ScaleConfig.fromJson("{\"mode\":\"ratio\",\"preset\":\"16:9\"}");
        com.addispatcher.tv.core.ScaleConfig plan = com.addispatcher.tv.core.ScaleConfig.fromJson("{\"mode\":\"pixel\",\"width_px\":1280,\"height_px\":720}");

        check("item", item, com.addispatcher.tv.core.ScaleConfig.resolve(item, device, plan, fill));
        check("device", device, com.addispatcher.tv.core.ScaleConfig.resolve(null, device, plan, fill));
        check("plan", plan, com.addispatcher.tv.core.ScaleConfig.resolve(null, null, plan, fill));
        check("global", fill, com.addispatcher.tv.core.ScaleConfig.resolve(null, null, null, fill));

        com.addispatcher.tv.core.ScaleConfig ratio = com.addispatcher.tv.core.ScaleConfig.fromJson("{\"mode\":\"ratio\",\"preset\":\"16:9\"}");
        int[] r = ratio.targetRect(1920, 1080);
        checkRect(0, 0, 1920, 1080, r);
        int[] p = com.addispatcher.tv.core.ScaleConfig.fromJson("{\"mode\":\"pixel\",\"width_px\":800,\"height_px\":600}").targetRect(1920, 1080);
        checkRect(560, 240, 800, 600, p);
    }

    private static void check(String name, com.addispatcher.tv.core.ScaleConfig want, com.addispatcher.tv.core.ScaleConfig got) {
        if (!want.toJson().equals(got.toJson())) throw new AssertionError(name + ": want " + want.toJson() + ", got " + got.toJson());
    }

    private static void checkRect(int x, int y, int w, int h, int[] got) {
        if (got[0] != x || got[1] != y || got[2] != w || got[3] != h) {
            throw new AssertionError("rect want " + x + "," + y + "," + w + "," + h + ", got " + got[0] + "," + got[1] + "," + got[2] + "," + got[3]);
        }
    }
}
