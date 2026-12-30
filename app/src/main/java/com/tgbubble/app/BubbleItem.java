package com.tgbubble.app;

import android.app.Notification;
import android.app.PendingIntent;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.Icon;
import android.os.Bundle;
import android.service.notification.StatusBarNotification;
import android.text.TextUtils;

/** 一条被接管的通知，按会话（tag）聚合 */
public final class BubbleItem {
    public final String pkg;
    public final String sessionKey;   // 同一会话的聚合键
    public final String appLabel;
    public final String title;
    public final String text;
    public final Drawable appIcon;
    public final Drawable largeIcon;
    public final PendingIntent contentIntent;
    public final long when;
    public int unreadCount;

    public BubbleItem(String pkg, String sessionKey, String appLabel, String title, String text,
                       Drawable appIcon, Drawable largeIcon, PendingIntent contentIntent,
                       long when, int unreadCount) {
        this.pkg = pkg;
        this.sessionKey = sessionKey;
        this.appLabel = appLabel;
        this.title = title;
        this.text = text;
        this.appIcon = appIcon;
        this.largeIcon = largeIcon;
        this.contentIntent = contentIntent;
        this.when = when;
        this.unreadCount = unreadCount;
    }

    public static BubbleItem from(Context ctx, StatusBarNotification sbn) {
        Notification n = sbn.getNotification();
        Bundle ex = n.extras == null ? new Bundle() : n.extras;

        String appLabel = loadAppLabel(ctx, sbn.getPackageName());
        Drawable appIcon = loadAppIcon(ctx, sbn.getPackageName());
        Drawable largeIcon = n.getLargeIcon() != null ? n.getLargeIcon().loadDrawable(ctx) : null;
        if (largeIcon == null) {
            Object li = ex.get(Notification.EXTRA_LARGE_ICON);
            if (li instanceof Bitmap) largeIcon = new BitmapDrawable(ctx.getResources(), (Bitmap) li);
            else if (li instanceof Drawable) largeIcon = (Drawable) li;
            else if (li instanceof Icon) largeIcon = ((Icon) li).loadDrawable(ctx);
        }

        // 头像获取：大图标 > MessagingStyle 发送者头像 > App 图标
        if (largeIcon == null) {
            try {
                android.os.Parcelable[] msgs = ex.getParcelableArray(Notification.EXTRA_MESSAGES);
                if (msgs != null) {
                    for (int i = msgs.length - 1; i >= 0 && largeIcon == null; i--) {
                        if (msgs[i] instanceof Bundle) {
                            Bundle mb = (Bundle) msgs[i];
                            Object sender = mb.get("sender_person");
                            if (sender instanceof android.app.Person) {
                                android.graphics.drawable.Icon ic =
                                        ((android.app.Person) sender).getIcon();
                                if (ic != null) largeIcon = ic.loadDrawable(ctx);
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {}
        }
        // 会话快捷方式图标（QQ/微信常把头像放这里）
        if (largeIcon == null) {
            try {
                String sid = n.getShortcutId();
                if (sid != null) {
                    android.content.pm.LauncherApps la = (android.content.pm.LauncherApps)
                            ctx.getSystemService(Context.LAUNCHER_APPS_SERVICE);
                    android.content.pm.LauncherApps.ShortcutQuery q =
                            new android.content.pm.LauncherApps.ShortcutQuery()
                                    .setPackage(sbn.getPackageName())
                                    .setShortcutIds(java.util.Collections.singletonList(sid))
                                    .setQueryFlags(android.content.pm.LauncherApps.ShortcutQuery
                                            .FLAG_MATCH_DYNAMIC
                                            | android.content.pm.LauncherApps.ShortcutQuery
                                            .FLAG_MATCH_MANIFEST
                                            | android.content.pm.LauncherApps.ShortcutQuery
                                            .FLAG_MATCH_PINNED);
                    java.util.List<android.content.pm.ShortcutInfo> list =
                            la.getShortcuts(q, android.os.Process.myUserHandle());
                    if (list != null && !list.isEmpty()) {
                        largeIcon = la.getShortcutIconDrawable(list.get(0),
                                ctx.getResources().getDisplayMetrics().densityDpi);
                    }
                }
            } catch (Throwable ignored) {}
        }
        CharSequence t = firstText(ex, Notification.EXTRA_TITLE_BIG, Notification.EXTRA_TITLE);
        CharSequence body = firstText(ex, Notification.EXTRA_BIG_TEXT, Notification.EXTRA_TEXT,
                Notification.EXTRA_SUMMARY_TEXT, Notification.EXTRA_SUB_TEXT);
        String title = t == null ? "" : t.toString().trim();
        String text = body == null ? "" : body.toString().trim();

        // 会话键必须稳定：微信/QQ 的 tag 常带消息 id，直接用会把同一群拆成一排气泡。
        // 优先标准会话标题 > 通知标题（会话名/群名）> tag > 包名。
        CharSequence conv = ex.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE);
        String session = !TextUtils.isEmpty(conv) ? conv.toString().trim() : "";
        if (TextUtils.isEmpty(session)) session = title;
        if (TextUtils.isEmpty(session)) session = sbn.getTag();
        if (TextUtils.isEmpty(session)) session = sbn.getPackageName();
        session = session.replaceAll("\\s*[(（][^)）]*条[^)）]*[)）]\\s*$", "")
                .replaceAll("^\\s*[(（]\\d+[)）]\\s*", "").trim();
        if (TextUtils.isEmpty(session)) session = sbn.getPackageName();
        String sessionKey = sbn.getPackageName() + "|" + session;

        // 7.5：女娲石生效后群通知标题变成「群名：发送者」，会话键靠
        // EXTRA_CONVERSATION_TITLE 已归一化为群名，回复通道存/查同为
        // sessionKey 本就对齐；但 item.title 仍带发送者，会污染展开页标题
        // 与历史记录。标题归一化为会话名，发送者挪进正文前缀保留。
        if (!TextUtils.isEmpty(conv) && title.startsWith(session)
                && title.length() > session.length()) {
            String rest = title.substring(session.length()).trim();
            if (rest.startsWith("：") || rest.startsWith(":")) {
                String sender = rest.substring(1).trim();
                if (!sender.isEmpty() && !sender.equals(session)
                        && !text.startsWith(sender)) {
                    text = sender + ": " + text;
                }
                title = session;
            }
        }

        long when = n.when > 0 ? n.when : System.currentTimeMillis();
        return new BubbleItem(sbn.getPackageName(), sessionKey, appLabel, title, text,
                appIcon, largeIcon, n.contentIntent, when, 1);
    }

    private static CharSequence firstText(Bundle ex, String... keys) {
        for (String k : keys) {
            CharSequence cs = ex.getCharSequence(k);
            if (cs != null && !TextUtils.isEmpty(cs.toString().trim())) return cs;
        }
        return null;
    }

    private static String loadAppLabel(Context ctx, String pkg) {
        try {
            PackageManager pm = ctx.getPackageManager();
            ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
            return pm.getApplicationLabel(ai).toString();
        } catch (Throwable ignored) {
            return pkg;
        }
    }

    private static Drawable loadAppIcon(Context ctx, String pkg) {
        try {
            return ctx.getPackageManager().getApplicationIcon(pkg);
        } catch (Throwable ignored) {
            return null;
        }
    }
}
