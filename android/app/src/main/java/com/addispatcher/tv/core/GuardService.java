package com.addispatcher.tv.core;

import android.app.Service;
import android.content.Intent;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

import com.addispatcher.tv.mqtt.MqttService;

/**
 * 守护服务：与 MqttService 互相监视，发现对方不在则拉起。
 * 安卓 4.4 权限宽松，双服务互相拉活是有效的保活手段。
 */
public class GuardService extends Service {
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable checkRunnable = new Runnable() {
        @Override public void run() {
            if (!isServiceRunning(MqttService.class)) {
                Logs.w("MqttService dead, restart");
                startService(new Intent(GuardService.this, MqttService.class));
            }
            // 播放界面被系统回收时，心跳 / 配置轮询 / 播放都会停。
            // 这里把它重新拉起来，避免必须人工到现场重开 App。
            ensureMainActivity();
            handler.postDelayed(this, 30 * 1000);
        }
    };

    /**
     * 主界面被系统回收时尝试拉起。
     *
     * 用 MainActivity 自己维护的存活标记判断，比 getRunningTasks 可靠：
     * - 用户在设置页时 MainActivity 仍在运行（只是不在前台），不会被打扰；
     * - MainActivity 被系统销毁后下次检查会重新拉起，恢复播放 / 心跳 / 配置轮询。
     */
    private void ensureMainActivity() {
        if (com.addispatcher.tv.MainActivity.isAlive()) return;
        try {
            Logs.w("MainActivity destroyed, relaunch");
            Intent i = new Intent(GuardService.this, com.addispatcher.tv.MainActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            startActivity(i);
        } catch (Exception e) {
            Logs.w("relaunch MainActivity failed: " + e.getMessage());
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        handler.postDelayed(checkRunnable, 10 * 1000);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        return START_STICKY;
    }

    private boolean isServiceRunning(Class<?> cls) {
        android.app.ActivityManager am = (android.app.ActivityManager) getSystemService(ACTIVITY_SERVICE);
        if (am == null) return false;
        for (android.app.ActivityManager.RunningServiceInfo info : am.getRunningServices(100)) {
            if (cls.getName().equals(info.service.getClassName())) {
                return true;
            }
        }
        return false;
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        super.onTaskRemoved(rootIntent);
        Intent restart = new Intent(getApplicationContext(), GuardService.class);
        restart.setPackage(getPackageName());
        startService(restart);
    }

    @Override
    public void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
