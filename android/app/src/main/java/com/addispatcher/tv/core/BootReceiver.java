package com.addispatcher.tv.core;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

import com.addispatcher.tv.MainActivity;
import com.addispatcher.tv.mqtt.MqttService;

/**
 * 开机自启：监听 BOOT_COMPLETED，拉起主界面 + 服务 + 定时保活。
 */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent.getAction();
        if (Intent.ACTION_BOOT_COMPLETED.equals(action)
                || "android.intent.action.QUICKBOOT_POWERON".equals(action)) {
            Logs.i("boot completed, launch main + services");
            // 拉起主界面。
            Intent i = new Intent(context, MainActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(i);
            // 拉起服务。
            context.startService(new Intent(context, MqttService.class));
            context.startService(new Intent(context, GuardService.class));
            // 定时保活。
            KeepAliveReceiver.schedule(context);
        }
    }
}
