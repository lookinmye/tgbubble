package com.tgbubble.app;

import android.app.Notification;
import android.content.ComponentName;
import android.content.Context;
import android.provider.Settings;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

/** 监听微信/QQ 等白名单应用的通知，转成 TG 式头像气泡并撤掉原生横幅 */
public final class BubbleNotificationListener extends NotificationListenerService {
    private static BubbleNotificationListener sAlive;
    private static final java.util.Map<String, String> sLastDedup =
            new java.util.concurrent.ConcurrentHashMap<>();
    // 8.1：原通知动作/回复通道日志同会话 5 分钟一条，防刷屏
    private static final java.util.Map<String, Long> sLastActionLog =
            new java.util.concurrent.ConcurrentHashMap<>();
    // 8.4：撤原通知日志同会话限流；每包最近成功冒泡时刻（分组汇总撤除判据）
    private static final java.util.Map<String, Long> sLastCancelLog =
            new java.util.concurrent.ConcurrentHashMap<>();
    private static final java.util.Map<String, Long> sLastBubbleOkAt =
            new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * 限制进程常驻期间的诊断/去重缓存大小。
     * ConcurrentHashMap 的迭代器不支持 Iterator.remove()，因此必须通过 map.remove(key) 删除。
     */
    private static <K, V> void trimCache(java.util.Map<K, V> cache, int max) {
        if (cache == null || cache.size() <= max) return;
        synchronized (cache) {
            java.util.Iterator<K> it = cache.keySet().iterator();
            while (cache.size() > max && it.hasNext()) {
                cache.remove(it.next());
            }
        }
    }

    /** 通知监听服务是否真的已连上（区别于「设置里开了开关」） */
    public static boolean isConnected() {
        return sAlive != null;
    }

    public static boolean isGranted(Context ctx) {
        String flat = Settings.Secure.getString(ctx.getContentResolver(),
                "enabled_notification_listeners");
        if (flat == null) return false;
        ComponentName cn = new ComponentName(ctx, BubbleNotificationListener.class);
        String target = cn.flattenToString();
        String shortTarget = cn.getPackageName() + "/" + cn.getClassName();
        for (String item : flat.split(":")) {
            if (target.equals(item) || shortTarget.equals(item)) return true;
        }
        return false;
    }

    /** 8.4：按 key 撤原通知（比 pkg/tag/id 更准），失败回退旧三参。返回是否已发出撤除 */
    private boolean cancelByKey(StatusBarNotification sbn) {
        if (sbn == null) return false;
        try {
            cancelNotification(sbn.getKey());
            return true;
        } catch (Throwable ignored) {}
        try {
            cancelNotification(sbn.getPackageName(), sbn.getTag(), sbn.getId());
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private void logCancelThrottled(String sessionKey, String msg) {
        long now = System.currentTimeMillis();
        Long last = sLastCancelLog.get(sessionKey);
        if (last == null || now - last > 300000) {
            sLastCancelLog.put(sessionKey, now);
            trimCache(sLastCancelLog, 256);
            Prefs.appendDiag(this, msg);
        }
    }

    /**
     * 8.4：撤同包残留的分组汇总通知（如微信「微信·现在」汇总卡）。
     * 子通知撤掉后 app 自建汇总不会自动消失，须一并撤，下拉栏才干净。
     * 只在该包刚成功冒泡过时调用，冒泡失败时汇总留作兜底。
     */
    private void cancelGroupSummaries(String pkg) {
        try {
            StatusBarNotification[] actives = getActiveNotifications();
            if (actives == null) return;
            for (StatusBarNotification a : actives) {
                if (!pkg.equals(a.getPackageName())) continue;
                Notification an = a.getNotification();
                if (an != null && (an.flags & Notification.FLAG_GROUP_SUMMARY) != 0) {
                    if (cancelByKey(a)) {
                        logCancelThrottled(pkg + "|summary",
                                "撤原通知(分组汇总) " + pkg + " key=" + a.getKey());
                    }
                }
            }
        } catch (Throwable ignored) {}
    }

    @Override
    public void onListenerConnected() {
        super.onListenerConnected();
        sAlive = this;
        SystemBubbleBridge.initChannel(this);
        // 10.2 保活：监听连上顺手拉前台保活（被系统拦只记日志）
        BubbleForegroundService.start(this);
    }

    @Override
    public void onListenerDisconnected() {
        sAlive = null;
        super.onListenerDisconnected();
        // 10.2 保活：监听断开延迟请求重绑，只重绑监听，不重发气泡
        Prefs.appendDiag(this, "监听断开 请求重绑");
        final Context app = getApplicationContext();
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> {
            if (Prefs.enabled(app) && isGranted(app)) requestRebind(app);
        }, 2000);
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        if (sbn == null) return;
        String pkg = sbn.getPackageName();
        Notification n = sbn.getNotification();
        if (n == null) return;

        // 只记录接管名单内的通知，避免系统常驻通知刷掉诊断记录
        if (!Prefs.isWatched(this, pkg)) return;
        // 对方发通知时进程必然存活，顺手探测一次直发通道，自动补回丢失的就绪信标
        if (ChannelReadyReceiver.readyAt(this, pkg) == 0) BubbleReplySender.ping(this, pkg);
        if (!Prefs.enabled(this)) {
            return;
        }
        // Bubble Notice：跳过全屏/通话通知，避免污染 SystemUI 气泡管线
        if (n.fullScreenIntent != null
                || Notification.CATEGORY_CALL.equals(n.category)
                || Notification.CATEGORY_MISSED_CALL.equals(n.category)) {
            Prefs.appendDiag(this, "跳过通话/全屏通知 " + pkg);
            return;
        }
        // 8.4：分组汇总卡不是会话，不建气泡/不记历史。该包近期成功冒泡过
        // （子通知已撤、气泡在）就撤汇总，下拉栏只留悬浮气泡；没冒泡过留兜底。
        // 汇总先到子通知后到的情况，由子通知冒泡成功后的 cancelGroupSummaries 扫尾。
        if ((n.flags & Notification.FLAG_GROUP_SUMMARY) != 0) {
            Long okAt = sLastBubbleOkAt.get(pkg);
            if (okAt != null && System.currentTimeMillis() - okAt < 900000) {
                if (cancelByKey(sbn)) {
                    logCancelThrottled(pkg + "|summary",
                            "撤原通知(分组汇总) " + pkg + " key=" + sbn.getKey());
                }
            } else {
                Prefs.appendDiag(this, "分组汇总保留(近期未成功冒泡) " + pkg);
            }
            return;
        }
        BubbleItem item = BubbleItem.from(this, sbn);
        // 女娲语音转写：通知带微信原生转写才提取展示，没带记日志不假装
        if (Prefs.richVoice(this) && RichContent.looksLikeVoice(item.text)) {
            String transcript = RichContent.extractVoiceTranscript(n, item.text);
            if (!transcript.isEmpty()) {
                item = new BubbleItem(item.pkg, item.sessionKey, item.appLabel, item.title,
                        "🎤 " + transcript, item.appIcon, item.largeIcon,
                        item.contentIntent, item.when, item.unreadCount);
            } else {
                Prefs.appendDiag(this, "语音转写通知未提供 session=" + item.sessionKey);
            }
        }
        // Bubble Notice 式去重：同一会话同标题同正文同 postTime 视为重复推送，不重复记历史
        String dedupKey = item.sessionKey + "|" + item.title + "|" + item.text + "|" + sbn.getPostTime();
        boolean isDuplicate = dedupKey.equals(sLastDedup.get(item.sessionKey));
        sLastDedup.put(item.sessionKey, dedupKey);
        trimCache(sLastDedup, 512);
        // 8.1 日志降噪：删通知字段 extras 长列表（每条一长行刷掉展开诊断）
        // 7.2：空标题且空文本的通知（微信常驻/汇总空壳，日志 title= text=）不建会话、
        // 不记历史、不冒泡。旧代码只在 publish 前靠 hasContent 拦（带 largeIcon 时还拦不住），
        // 且 BubbleHistory.append 在拦截之前，空会话 com.tencent.mm|com.tencent.mm 被写进历史，
        // 气泡栈里多出一个展开整片空白的会话。
        if (item.title.isEmpty() && item.text.isEmpty()) {
            Prefs.appendDiag(this, "跳过空通知 " + pkg + " session=" + item.sessionKey);
            return;
        }
        try {
            // 诊断：区分「通知上根本没回复动作」(女娲石未启用/未重启微信) vs「有但没抓到」
            StringBuilder act = new StringBuilder();
            int actN = n.actions == null ? 0 : n.actions.length;
            if (n.actions != null) for (Notification.Action a : n.actions) {
                act.append("[").append(a.title).append(" remoteInput=")
                   .append(a.getRemoteInputs() == null ? 0 : a.getRemoteInputs().length)
                   .append("] ");
            }
            Notification.CarExtender.UnreadConversation carDiag =
                    new Notification.CarExtender(n).getUnreadConversation();
            long nowMs = System.currentTimeMillis();
            Long lastLog = sLastActionLog.get(item.sessionKey);
            boolean logAction = lastLog == null || nowMs - lastLog > 300000;
            if (logAction) {
                sLastActionLog.put(item.sessionKey, nowMs);
                trimCache(sLastActionLog, 256);
                Prefs.appendDiag(this, "原通知动作 " + pkg + " actions=" + actN + " " + act
                        + "carExtender=" + (carDiag != null)
                        + " carReplyPI=" + (carDiag != null && carDiag.getReplyPendingIntent() != null)
                        + " carRemoteInput=" + (carDiag != null && carDiag.getRemoteInput() != null));
            }
            if (n.actions != null) for (Notification.Action a : n.actions) {
                if (a.getRemoteInputs() != null && a.getRemoteInputs().length > 0) {
                    BubbleReplySender.registerReplyAction(item.sessionKey, a.actionIntent,
                            a.getRemoteInputs()[0].getResultKey());
                    if (logAction) Prefs.appendDiag(this, "回复通道已抓 " + pkg + " session=" + item.sessionKey + " title=" + item.title);
                    break;
                }
            }
            Notification.CarExtender.UnreadConversation car =
                    new Notification.CarExtender(n).getUnreadConversation();
            if (car != null && car.getReplyPendingIntent() != null
                    && car.getRemoteInput() != null) {
                BubbleReplySender.registerReplyAction(item.sessionKey,
                        car.getReplyPendingIntent(), car.getRemoteInput().getResultKey());
                if (logAction) Prefs.appendDiag(this, "回复通道已抓(车载) " + pkg + " session=" + item.sessionKey + " title=" + item.title);
            }
        } catch (Throwable t) {
            Prefs.appendDiag(this, "回复通道抓取异常 " + pkg + " " + t);
        }
        if (!isDuplicate) BubbleHistory.append(this, item.sessionKey, item.title, item.text);
        // 唯一引擎：交给系统原生 Bubbles 渲染对方头像气泡（白名单由 LSPosed 通道放开）
        // 8.4 用户定「通知栏两个都不要，只留悬浮气泡」：回复通道已在上方抓存、
        // 气泡发布成功后才撤原通知（key 撤）；发布失败/空会话不撤，留兜底。
        // 撤原通知不影响已保存的回复 PI 引用，展开页原地回复照常。
        // 不再受旧 takeOver 开关控制（真机原通知残留即因开关/旧三参撤法），
        // 开关同步置 true 保持界面一致。
        if (SystemBubbleBridge.publish(this, item, n.actions, isDuplicate)) {
            sLastBubbleOkAt.put(pkg, System.currentTimeMillis());
            trimCache(sLastBubbleOkAt, 128);
            if (!Prefs.takeOver(this)) Prefs.setTakeOver(this, true);
            if (cancelByKey(sbn)) {
                logCancelThrottled(item.sessionKey,
                        "撤原通知 " + pkg + " session=" + item.sessionKey
                                + " key=" + sbn.getKey());
            } else {
                Prefs.appendDiag(this, "撤原通知失败 " + pkg
                        + " session=" + item.sessionKey);
            }
            cancelGroupSummaries(pkg);
        } else {
            Prefs.appendDiag(this, "气泡发布失败 原通知保留 " + pkg
                    + " session=" + item.sessionKey);
        }
    }

    /**
     * requestRebind 是静态方法，不需要等 onListenerConnected；
     * 之前误写成只有 sAlive != null 才调用，导致服务没绑上时「重新绑定」变成空操作。
     */
    public static void requestRebind(Context ctx) {
        try {
            NotificationListenerService.requestRebind(
                    new ComponentName(ctx, BubbleNotificationListener.class));
        } catch (Throwable ignored) {}
    }

    /** 禁用再启用组件，强制系统重新走一遍 listener 绑定流程 */
    public static boolean toggleComponent(Context ctx) {
        try {
            ComponentName cn = new ComponentName(ctx, BubbleNotificationListener.class);
            android.content.pm.PackageManager pm = ctx.getPackageManager();
            pm.setComponentEnabledSetting(cn,
                    android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                    android.content.pm.PackageManager.DONT_KILL_APP);
            pm.setComponentEnabledSetting(cn,
                    android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                    android.content.pm.PackageManager.DONT_KILL_APP);
            requestRebind(ctx);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }
}
