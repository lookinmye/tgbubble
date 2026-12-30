package com.tgbubble.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * 气泡通知 deleteIntent 接收器（7.1 新增）。
 *
 * deleteIntent 只在通知被用户/系统删除时触发（拖走气泡、划掉通知），
 * 气泡收起时通知仍在、不会触发，所以它不能当「容器收起」的重置触发点，
 * 只能当守卫：用户已拖走的气泡不要被 onDestroy 重置逻辑复活。
 * 真正的重置触发点是 BubbleLaunchActivity.onDestroy(finishing=true)。
 */
public final class BubbleDeleteReceiver extends BroadcastReceiver {
    public static final String ACTION = "com.tgbubble.app.BUBBLE_DELETED";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        String sessionKey = intent.getStringExtra("sessionKey");
        SystemBubbleBridge.onBubbleNotificationDeleted(context, sessionKey);
    }
}
