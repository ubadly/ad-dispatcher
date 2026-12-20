package com.addispatcher.tv.core;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.LruCache;

import java.io.File;

/**
 * 轻量图片加载器：BitmapFactory 降采样 + LruCache，纯 Java 零依赖，防 OOM。
 * 替代 Glide（Glide 4.x 会强制引入 AndroidX，与纯 Java 架构冲突）。
 */
public final class BitmapLoader {
    private static final int MAX_CACHE = 8 * 1024 * 1024; // 8MB 内存缓存
    private static final LruCache<String, Bitmap> cache = new LruCache<String, Bitmap>(MAX_CACHE) {
        @Override
        protected int sizeOf(String key, Bitmap value) {
            return value.getByteCount();
        }
    };

    private BitmapLoader() {}

    /** 按目标宽高降采样加载，避免加载全尺寸大图。 */
    public static Bitmap load(File file, int reqW, int reqH) {
        if (file == null || !file.exists()) return null;
        String key = file.getAbsolutePath() + ":" + reqW + "x" + reqH;
        Bitmap cached = cache.get(key);
        if (cached != null) return cached;

        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(file.getAbsolutePath(), opts);
        opts.inSampleSize = calcSampleSize(opts, reqW, reqH);
        opts.inJustDecodeBounds = false;
        opts.inPreferredConfig = Bitmap.Config.RGB_565; // 老设备省内存
        Bitmap bmp = BitmapFactory.decodeFile(file.getAbsolutePath(), opts);
        if (bmp != null) cache.put(key, bmp);
        return bmp;
    }

    private static int calcSampleSize(BitmapFactory.Options opts, int reqW, int reqH) {
        int sample = 1;
        int w = opts.outWidth;
        int h = opts.outHeight;
        while (w / 2 >= reqW && h / 2 >= reqH) {
            w /= 2;
            h /= 2;
            sample *= 2;
        }
        return sample;
    }

    public static void evict(String path) {
        cache.remove(path);
    }
}
