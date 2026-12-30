package com.tgbubble.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** SystemUI 钩子加载后发来的存活信号，只写诊断行 */
public class HookAliveReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        // 11.0 直发配对：微信进程内标题->username 存表
        if (WeChatDirect.ACTION_MAP.equals(intent.getAction())) {
            WeChatDirect.storeUsername(context,
                    intent.getStringExtra(WeChatDirect.EXTRA_TITLE),
                    intent.getStringExtra(WeChatDirect.EXTRA_USERNAME));
            return;
        }
        String where = intent.getStringExtra("where");
        String msg = intent.getStringExtra("msg");
        if (msg != null) { Prefs.appendDiag(context, msg); Prefs.noteHookStatus(context, msg); }
        else Prefs.saveDiag(context, (where == null ? "SystemUI" : where) + " 钩子已加载");
    }
}
