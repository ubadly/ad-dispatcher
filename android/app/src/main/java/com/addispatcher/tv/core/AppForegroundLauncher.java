package com.addispatcher.tv.core;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

/** 应用内拉前台与通知兜底；只使用公开 API。 */
public final class AppForegroundLauncher {
    private AppForegroundLauncher() {}

    private static final String CHANNEL_ID = "ad_agent_channel";
    private static final int NOTIFICATION_ID = 2001;

    public static void bringToFront(Context ctx) {
        if (ctx == null) return;
        try {
            if (AppForegroundTracker.isForeground()) return;
            boolean direct = ForegroundLaunchPolicy.shouldTryDirectLaunch(
                    Build.VERSION.SDK_INT, com.addispatcher.tv.BuildConfig.CAN_BACKGROUND_LAUNCH);
            if (!direct || !startActivity(ctx)) notify(ctx);
        } catch (Exception e) {
            Logs.e("bringToFront failed", e);
        }
    }

    /**
     * Best-effort foreground recovery for MQTT events. Android may reject a background
     * activity launch transiently, so retry for a short bounded window without blocking
     * the MQTT callback thread. Failure is non-fatal and falls back to one notification.
     */
    public static void bringToFrontEventually(Context ctx) {
        if (ctx == null) return;
        retryBringToFront(ctx, 0);
    }

    private static void retryBringToFront(Context ctx, int attempt) {
        if (AppForegroundTracker.isForeground()) return;
        if (!ForegroundLaunchPolicy.shouldTryDirectLaunch(
                Build.VERSION.SDK_INT, com.addispatcher.tv.BuildConfig.CAN_BACKGROUND_LAUNCH)) {
            notify(ctx);
            return;
        }
        try {
            startActivity(ctx);
        } catch (Exception e) {
            Logs.w("foreground retry failed: " + e.getMessage());
        }
        if (AppForegroundTracker.isForeground()) return;
        if (attempt < 8) {
            new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(
                    () -> retryBringToFront(ctx, attempt + 1), 300L);
        } else {
            notify(ctx);
        }
    }

    private static boolean startActivity(Context ctx) {
        try {
            Intent i = new Intent(ctx, com.addispatcher.tv.MainActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            ctx.startActivity(i);
            return true;
        } catch (Exception e) {
            Logs.w("direct launch failed, fallback to notification: " + e.getMessage());
            return false;
        }
    }

    private static void notify(Context ctx) {
        try {
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            ensureChannel(nm);

            Intent i = new Intent(ctx, com.addispatcher.tv.MainActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= 31) flags |= PendingIntent.FLAG_IMMUTABLE;
            PendingIntent pi = PendingIntent.getActivity(ctx, 2001, i, flags);

            Notification.Builder builder;
            if (Build.VERSION.SDK_INT >= 26) {
                builder = new Notification.Builder(ctx, CHANNEL_ID);
            } else {
                builder = new Notification.Builder(ctx);
            }
            builder.setContentTitle("广告播控终端")
                    .setContentText("收到新的播放策略，点击返回播放页")
                    .setSmallIcon(android.R.drawable.ic_media_play)
                    .setContentIntent(pi)
                    .setAutoCancel(true)
                    .setPriority(Notification.PRIORITY_HIGH);
            nm.notify(NOTIFICATION_ID, builder.build());
        } catch (Exception e) {
            Logs.e("bringToFront notification failed", e);
        }
    }

    private static void ensureChannel(NotificationManager nm) {
        if (Build.VERSION.SDK_INT < 26) return;
        try {
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                NotificationChannel channel = new NotificationChannel(
                        CHANNEL_ID, "广告播控终端", NotificationManager.IMPORTANCE_HIGH);
                channel.setDescription("策略更新与终端提示");
                nm.createNotificationChannel(channel);
            }
        } catch (Exception e) {
            Logs.e("create notification channel failed", e);
        }
    }
}
