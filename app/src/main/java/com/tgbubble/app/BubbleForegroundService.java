package com.tgbubble.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

/**
 * 10.2 前台保活服务：START_STICKY，被系统回收后自动重建；
 * 只保进程与监听存活，不巡检、不重发气泡、不碰展开页。
 */
public final class BubbleForegroundService extends Service {
    private static final String CHANNEL = "tg_bubble_keepalive";
    private static final int ID = 2026;
    private static volatile boolean sRunning;
    private static volatile long sLastFailLogAt;

    public static boolean isRunning() {
        return sRunning;
    }

    /** 返回是否已发出启动；后台启动被系统拦时记日志，不假装成功 */
    public static boolean start(Context ctx) {
        if (!Prefs.enabled(ctx)) return false;
        if (sRunning) return true;
        try {
            Intent i = new Intent(ctx, BubbleForegroundService.class);
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i);
            else ctx.startService(i);
            return true;
        } catch (Throwable t) {
            long now = System.currentTimeMillis();
            if (now - sLastFailLogAt > 300000) {
                sLastFailLogAt = now;
                Prefs.appendDiag(ctx, "保活前台服务启动被拦 " + t);
            }
            return false;
        }
    }

    public static void stop(Context ctx) {
        try {
            ctx.stopService(new Intent(ctx, BubbleForegroundService.class));
        } catch (Throwable ignored) {}
    }

    private void goForeground() {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null && Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "悬浮气泡保活",
                    NotificationManager.IMPORTANCE_MIN);
            ch.setDescription("保持悬浮通知监听服务运行");
            nm.createNotificationChannel(ch);
        }
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL)
                : new Notification.Builder(this);
        b.setSmallIcon(R.drawable.ic_launcher_foreground)
                .setContentTitle("TG 悬浮气泡已就绪")
                .setContentText("本地监听通知，不联网")
                .setOngoing(true);
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(ID, b.build(),
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            } else {
                startForeground(ID, b.build());
            }
            sRunning = true;
        } catch (Throwable t) {
            sRunning = false;
            Prefs.appendDiag(this, "保活前台服务上前台失败 " + t);
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        goForeground();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        // START_STICKY 重建时 intent 可能为 null；确保每次都真正上前台
        if (!sRunning) goForeground();
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        sRunning = false;
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
