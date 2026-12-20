package com.addispatcher.tv.core;

import android.media.MediaCodecList;
import android.media.MediaCodecInfo;
import android.os.Build;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/**
 * 设备能力探测：支持的视频编解码器、图片格式等。
 */
public final class DeviceCapability {
    private DeviceCapability() {}

    /** 探测支持的视频编解码器（H.264/H.265/MPEG-4 等）。 */
    public static JsonObject detect() {
        JsonObject cap = new JsonObject();
        JsonArray videoCodecs = new JsonArray();
        JsonArray imageFormats = new JsonArray();

        // 视频编解码器。
        try {
            if (Build.VERSION.SDK_INT >= 16) {
                MediaCodecList list = new MediaCodecList(MediaCodecList.REGULAR_CODECS);
                for (MediaCodecInfo info : list.getCodecInfos()) {
                    if (info.isEncoder()) continue; // 只关心解码器
                    String[] types = info.getSupportedTypes();
                    for (String type : types) {
                        if (type.startsWith("video/")) {
                            // 归一化为简短格式名。
                            String name = type.replace("video/", "");
                            if (!contains(videoCodecs, name)) {
                                videoCodecs.add(name);
                            }
                        }
                    }
                }
            }
        } catch (Exception e) {
            Logs.e("detect codec failed", e);
        }

        // 图片格式（静态已知 Android 支持的）。
        String[] formats = {"jpeg", "png", "gif", "bmp", "webp"};
        for (String f : formats) {
            imageFormats.add(f);
        }

        cap.add("video_codecs", videoCodecs);
        cap.add("image_formats", imageFormats);
        return cap;
    }

    private static boolean contains(JsonArray arr, String name) {
        for (int i = 0; i < arr.size(); i++) {
            if (arr.get(i).getAsString().equals(name)) return true;
        }
        return false;
    }
}
