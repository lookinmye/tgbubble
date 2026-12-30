package com.tgbubble.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * 10.2 保活恢复：开机 / 覆盖安装后把监听与前台保活拉回来。
 * 只做恢复，不碰气泡发布与展开。
 */
public final class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent == null ? null : intent.getAction();
        boolean boot = Intent.ACTION_BOOT_COMPLETED.equals(action)
                || "android.intent.action.QUICKBOOT_POWERON".equals(action)
                || "com.htc.intent.action.QUICKBOOT_POWERON".equals(action);
        boolean replaced = Intent.ACTION_MY_PACKAGE_REPLACED.equals(action);
        if (!boot && !replaced) return;
        Prefs.ensureReadable(context);
        if (!Prefs.enabled(context)) {
            Prefs.appendDiag(context, "保活恢复跳过(未启用) " + action);
            return;
        }
        // 通知监听由系统绑定；断开/未绑时主动请求重绑
        if (BubbleNotificationListener.isGranted(context)) {
            BubbleNotificationListener.requestRebind(context);
        }
        boolean fgs = BubbleForegroundService.start(context);
        Prefs.appendDiag(context, "保活恢复 " + (boot ? "开机" : "覆盖安装")
                + " 监听授权=" + BubbleNotificationListener.isGranted(context)
                + " 前台服务启动=" + fgs);
    }
}
