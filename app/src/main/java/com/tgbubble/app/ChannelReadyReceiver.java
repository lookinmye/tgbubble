package com.tgbubble.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.text.TextUtils;

/** 接收微信/QQ 进程内直发通道的就绪信标 */
public final class ChannelReadyReceiver extends BroadcastReceiver {
    public static final String ACTION = "com.tgbubble.app.CHANNEL_READY";
    public static final String ACTION_PING = "com.tgbubble.app.BRIDGE_PING";

    @Override
    public void onReceive(Context ctx, Intent intent) {
        if (intent == null || !ACTION.equals(intent.getAction())) return;
        String pkg = intent.getStringExtra(BubbleReplySender.EXTRA_PKG);
        if (TextUtils.isEmpty(pkg) || !Prefs.isWatched(ctx, pkg)) return;
        try {
            SharedPreferences sp = ctx.getApplicationContext()
                    .getSharedPreferences(Prefs.FILE, Context.MODE_PRIVATE);
            sp.edit().putLong("bridge_" + pkg, System.currentTimeMillis()).apply();
        } catch (Throwable ignored) {}
    }

    public static long readyAt(Context ctx, String pkg) {
        try {
            SharedPreferences sp = ctx.getApplicationContext()
                    .getSharedPreferences(Prefs.FILE, Context.MODE_PRIVATE);
            return sp.getLong("bridge_" + pkg, 0);
        } catch (Throwable ignored) {
            return 0;
        }
    }
}
