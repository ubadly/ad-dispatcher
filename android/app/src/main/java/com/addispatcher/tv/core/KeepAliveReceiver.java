package com.addispatcher.tv.core;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

import com.addispatcher.tv.mqtt.MqttService;

/**
 * 定时拉起接收器：AlarmManager 每 5 分钟触发一次，
 * 确保即使服务全部被杀死也能被定时拉起（4.4 上 AlarmManager 可靠）。
 */
public class KeepAliveReceiver extends BroadcastReceiver {
    private static final String ACTION_KEEP = "com.addispatcher.tv.action.KEEP_ALIVE";

    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent != null ? intent.getAction() : "";
        if (ACTION_KEEP.equals(action)
                || Intent.ACTION_BOOT_COMPLETED.equals(action)
                || "android.intent.action.QUICKBOOT_POWERON".equals(action)) {
            // 拉起 MqttService 和 GuardService（若未运行）。
            context.startService(new Intent(context, MqttService.class));
            context.startService(new Intent(context, GuardService.class));
            // 重新调度下一次。
            schedule(context);
        }
    }

    /** 启动定时保活（每 5 分钟）。 */
    public static void schedule(Context context) {
        try {
            AlarmManager am = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
            if (am == null) return;
            Intent i = new Intent(context, KeepAliveReceiver.class);
            i.setAction(ACTION_KEEP);
            PendingIntent pi = PendingIntent.getBroadcast(context, 0, i,
                    PendingIntent.FLAG_UPDATE_CURRENT);
            long triggerAt = System.currentTimeMillis() + 5 * 60 * 1000L;
            if (android.os.Build.VERSION.SDK_INT >= 19) {
                am.setExact(AlarmManager.RTC_WAKEUP, triggerAt, pi);
            } else {
                am.set(AlarmManager.RTC_WAKEUP, triggerAt, pi);
            }
        } catch (Exception e) {
            Logs.e("schedule keepalive failed", e);
        }
    }
}
