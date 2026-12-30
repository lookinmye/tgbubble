package com.tgbubble.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Person;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ShortcutInfo;
import android.content.pm.ShortcutManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Shader;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 10.0 干净重写：系统原生气泡发布。
 * 只保留 8.5 已证行为：shortcut 型气泡（校验不过回退 PI 型）、稳定身份
 * （action/requestCode 只由 sessionKey 决定，永不换代）、活跃上限 10、
 * 不继承带 RemoteInput 的动作、deleteIntent 守卫、回复撤泡不复活、
 * 展开页销毁后原地更新重发。预览开关默认开（suppress=false 出黄色预览框）。
 * 无巡检、无像素实测、无多层兜底。
 */
public final class SystemBubbleBridge {
    private static final String CHANNEL = "tg_bubble_system";
    private static final int MAX_ACTIVE = 10;

    private static final LinkedHashMap<String, Long> ACTIVE = new LinkedHashMap<>();
    private static final Map<String, Icon> AVATARS = new ConcurrentHashMap<>();
    private static final Map<String, Snapshot> LAST = new ConcurrentHashMap<>();
    private static final Map<String, Long> DELETED_AT = new ConcurrentHashMap<>();
    private static final Map<String, Long> SELF_CANCEL_AT = new ConcurrentHashMap<>();
    private static final Map<String, Long> REPLY_DISMISSED_AT = new ConcurrentHashMap<>();
    private static final Set<String> FOREGROUND =
            Collections.newSetFromMap(new ConcurrentHashMap<>());
    private static final Map<String, Long> LAST_SHORTCUT_PUSH = new ConcurrentHashMap<>();
    // 12.1：去掉 10.7 连发合并/同文跳过与 10.9 后续 suppress 节流——
    // 那套是为防黄色方框被反复顶住常驻；12.0 已在系统界面层 3 秒收
    // 预览+完全收回图标，不再需要发布层节流。真新消息每条立即发布、
    // 每条都预览（suppress=false，预览开关关时除外）。

    private static final class Snapshot {
        final BubbleItem item;
        final Notification.Action[] actions;
        Snapshot(BubbleItem item, Notification.Action[] actions) {
            this.item = item;
            this.actions = actions;
        }
    }

    private SystemBubbleBridge() {}

    public static boolean supported() {
        return Build.VERSION.SDK_INT >= 30;
    }

    public static void initChannel(Context ctx) {
        if (!supported()) return;
        try {
            NotificationManager nm = nm(ctx);
            if (nm == null) return;
            NotificationChannel ch = new NotificationChannel(CHANNEL, "悬浮头像气泡",
                    NotificationManager.IMPORTANCE_DEFAULT);
            ch.setDescription("系统原生头像气泡通知");
            ch.setAllowBubbles(true);
            nm.createNotificationChannel(ch);
        } catch (Throwable ignored) {}
    }

    // ---- 展开页生命周期打点（只记状态，不触发任何重发/换身份） ----
    public static void noteExpandStarted(String sessionKey) {
        if (!TextUtils.isEmpty(sessionKey)) FOREGROUND.add(sessionKey);
    }

    public static void noteExpandResumed(String sessionKey) {
        if (!TextUtils.isEmpty(sessionKey)) FOREGROUND.add(sessionKey);
    }

    public static void noteExpandPaused(Context ctx, String sessionKey) {
        if (!TextUtils.isEmpty(sessionKey)) FOREGROUND.remove(sessionKey);
    }

    /** 发布/更新一条气泡；成功返回 true（监听据此撤原通知）。 */
    public static boolean publish(Context ctx, BubbleItem item,
                                  Notification.Action[] nativeActions, boolean isUpdate) {
        return publish(ctx, item, nativeActions, isUpdate, false);
    }

    /**
     * forceSuppress：展开页销毁后的重绑重发专用。只为把气泡绑回新任务，
     * 不是新消息，强制 suppress=true 不顶出黄色预览方框（10.6：销毁重发
     * 反复把预览顶出来常驻）；下一条真新消息发布时按预览开关恢复。
     */
    public static boolean publish(Context ctx, BubbleItem item,
                                  Notification.Action[] nativeActions, boolean isUpdate,
                                  boolean forceSuppress) {
        if (!supported() || item == null) return false;
        if (TextUtils.isEmpty(item.title) && TextUtils.isEmpty(item.text)) {
            Prefs.appendDiag(ctx, "跳过空会话发布 session=" + item.sessionKey);
            return false;
        }
        if (forceSuppress) {
            return publishNow(ctx, item, nativeActions, isUpdate, true);
        }
        // 12.1 每条都预览：真新消息立即发布、suppress=false（预览开关
        // 关时 publishNow 内仍 suppress），不再连发合并/同文跳过/后续
        // suppress。两个例外不是新消息、不顶预览：
        // 1) isUpdate=true 是监听层认定的同 postTime 重复推送（同一条
        //    通知被系统重发），只更新内容不重复预览；
        // 2) 该会话正展开在眼前（FOREGROUND），新消息已在展开页自动
        //    更新显示，不再顶一层预览盖住展开页。
        boolean suppressUpdate = isUpdate || FOREGROUND.contains(item.sessionKey);
        return publishNow(ctx, item, nativeActions, isUpdate, suppressUpdate);
    }

    /**
     * forceSuppress：本次发布 suppress=true 不顶预览
     * （重复推送/展开中/销毁重发）；真新消息传 false 每条都预览。
     */
    private static boolean publishNow(Context ctx, BubbleItem item,
                                      Notification.Action[] nativeActions, boolean isUpdate,
                                      boolean forceSuppress) {
        try {
            initChannel(ctx);
            REPLY_DISMISSED_AT.remove(item.sessionKey);

            Icon avatar;
            if (item.largeIcon != null) {
                avatar = circularIcon(ctx, item.largeIcon);
                AVATARS.put(item.sessionKey, avatar);
            } else if (AVATARS.containsKey(item.sessionKey)) {
                avatar = AVATARS.get(item.sessionKey);
            } else {
                avatar = initialIcon(item.title);
            }

            String name = TextUtils.isEmpty(item.title) ? item.appLabel : item.title;
            String body = item.text == null ? "" : item.text.replace('\n', ' ').trim();
            if (Prefs.richEmoji(ctx)) body = RichContent.restoreEmoji(body);
            String shortcutId = shortcutIdFor(item.sessionKey);
            Person person = new Person.Builder()
                    .setName(name).setIcon(avatar).setImportant(true)
                    .setKey(item.sessionKey).build();

            // 稳定身份：action/requestCode 只由 sessionKey 决定
            Intent target = new Intent(ctx, BubbleLaunchActivity.class);
            target.setAction("com.tgbubble.app.OPEN." + Math.abs(item.sessionKey.hashCode()));
            target.setPackage(ctx.getPackageName());
            if (item.contentIntent != null) target.putExtra("orig", item.contentIntent);
            target.putExtra("pkg", item.pkg);
            target.putExtra("sessionKey", item.sessionKey);
            target.putExtra("appLabel", item.appLabel);
            target.putExtra("title", name);
            target.putExtra("text", body);
            saveLastSession(ctx, item, name, body);

            boolean shortcutOk = pushShortcut(ctx, shortcutId, name, avatar, person, target);
            int reqCode = item.sessionKey.hashCode();
            PendingIntent bubbleIntent = PendingIntent.getActivity(ctx, reqCode, target,
                    PendingIntent.FLAG_MUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            Intent del = new Intent(ctx, BubbleDeleteReceiver.class);
            del.setAction(BubbleDeleteReceiver.ACTION);
            del.setPackage(ctx.getPackageName());
            del.putExtra("sessionKey", item.sessionKey);
            PendingIntent deleteIntent = PendingIntent.getBroadcast(ctx, reqCode ^ 0x5eed, del,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

            boolean suppress = forceSuppress || !Prefs.bubblePreview(ctx);
            Notification.BubbleMetadata meta = shortcutOk
                    ? new Notification.BubbleMetadata.Builder(shortcutId)
                            .setAutoExpandBubble(false)
                            .setSuppressNotification(suppress)
                            .setDesiredHeight(dp(ctx, 640)).build()
                    : new Notification.BubbleMetadata.Builder(bubbleIntent, avatar)
                            .setAutoExpandBubble(false)
                            .setSuppressNotification(suppress)
                            .setDesiredHeight(dp(ctx, 640)).build();

            Notification.MessagingStyle style = new Notification.MessagingStyle(person)
                    .setConversationTitle(name);
            List<BubbleHistory.Msg> hist = BubbleHistory.load(ctx, item.sessionKey);
            for (int i = Math.max(0, hist.size() - 5); i < hist.size(); i++) {
                BubbleHistory.Msg m = hist.get(i);
                if (!TextUtils.isEmpty(m.body)) {
                    String b = Prefs.richEmoji(ctx) ? RichContent.restoreEmoji(m.body) : m.body;
                    style.addMessage(b, m.when, person);
                }
            }
            if (hist.isEmpty() && !TextUtils.isEmpty(body)) {
                style.addMessage(body, System.currentTimeMillis(), person);
            }

            Notification.Builder b = new Notification.Builder(ctx, CHANNEL)
                    .setContentTitle(name)
                    .setContentText(body)
                    .setContentIntent(bubbleIntent)
                    .setDeleteIntent(deleteIntent)
                    .setStyle(style)
                    .setWhen(item.when > 0 ? item.when : System.currentTimeMillis())
                    .setShowWhen(true)
                    .setOnlyAlertOnce(isUpdate)
                    .addPerson(person)
                    .setCategory(Notification.CATEGORY_MESSAGE)
                    .setPriority(Notification.PRIORITY_DEFAULT)
                    .setSound(null).setVibrate(null)
                    .setSmallIcon(R.drawable.ic_launcher_foreground)
                    .setBubbleMetadata(meta);
            if (shortcutOk) {
                b.setShortcutId(shortcutId).setLocusId(new android.content.LocusId(shortcutId));
            }

            // 只继承普通动作；带 RemoteInput 的回复动作不进气泡通知（7.6 实证会白屏），
            // 回复通道由监听抓存，展开页原地回复不依赖通知动作。
            int actionCount = 0, riSkipped = 0;
            if (nativeActions != null) {
                for (Notification.Action a : nativeActions) {
                    if (a == null || a.actionIntent == null) continue;
                    if (a.getRemoteInputs() != null && a.getRemoteInputs().length > 0) {
                        riSkipped++;
                        continue;
                    }
                    if (actionCount >= 3) break;
                    try {
                        b.addAction(new Notification.Action.Builder(
                                a.getIcon(), a.title, a.actionIntent).build());
                        actionCount++;
                    } catch (Throwable ignored) {}
                }
            }
            if (actionCount < 3 && item.contentIntent != null) {
                try {
                    b.addAction(new Notification.Action.Builder(null, "打开会话",
                            item.contentIntent).build());
                } catch (Throwable ignored) {}
            }

            NotificationManager nm = nm(ctx);
            if (nm == null) return false;
            evictOverflow(ctx, nm, item.sessionKey);
            nm.notify(tag(item.sessionKey), 0, b.build());
            LAST.put(item.sessionKey, new Snapshot(item,
                    nativeActions == null ? null : nativeActions.clone()));
            Prefs.appendDiag(ctx, "气泡发布 session=" + item.sessionKey
                    + " update=" + isUpdate + " suppress=" + suppress
                    + " bubbleType=" + (shortcutOk ? "shortcut" : "pi")
                    + " actions=" + actionCount + " riSkipped=" + riSkipped
                    + " 活跃=" + ACTIVE.size());
            return true;
        } catch (Throwable t) {
            Prefs.appendDiag(ctx, "气泡发布异常 session=" + item.sessionKey + " " + t);
            return false;
        }
    }

    /** 回复成功后撤气泡；守卫保证展开页随后 finish 不复活。 */
    public static void dismissAfterReply(Context ctx, String sessionKey) {
        if (TextUtils.isEmpty(sessionKey)) return;
        long now = System.currentTimeMillis();
        REPLY_DISMISSED_AT.put(sessionKey, now);
        SELF_CANCEL_AT.put(sessionKey, now);
        synchronized (ACTIVE) { ACTIVE.remove(sessionKey); }
        LAST.remove(sessionKey);
        NotificationManager nm = nm(ctx);
        if (nm != null) nm.cancel(tag(sessionKey), 0);
        removeShortcut(ctx, sessionKey);
        Prefs.appendDiag(ctx, "回复 已撤气泡 session=" + sessionKey);
    }

    /** deleteIntent：用户拖走/划掉。程序化 cancel 触发的靠 SELF_CANCEL_AT 忽略。 */
    public static void onBubbleNotificationDeleted(Context ctx, String sessionKey) {
        if (TextUtils.isEmpty(sessionKey)) return;
        long now = System.currentTimeMillis();
        Long self = SELF_CANCEL_AT.get(sessionKey);
        if (self != null && now - self < 3000) return;
        DELETED_AT.put(sessionKey, now);
        synchronized (ACTIVE) { ACTIVE.remove(sessionKey); }
        removeShortcut(ctx, sessionKey);
        Prefs.appendDiag(ctx, "气泡通知被删除 session=" + sessionKey);
    }

    /**
     * 展开页被容器 finish 后原地更新重发（稳定身份、不 cancel、不换代）。
     * 用户拖走或回复已撤泡则不复活。不靠查活跃通知判活
     * （suppress 时查不到，9.4 实证误判）。
     */
    public static void resetAfterDestroy(Context ctx, BubbleItem fallback) {
        if (fallback == null || TextUtils.isEmpty(fallback.sessionKey)) return;
        final Context app = ctx.getApplicationContext();
        final String sessionKey = fallback.sessionKey;
        final long destroyAt = System.currentTimeMillis();
        new Handler(Looper.getMainLooper()).postDelayed(() -> {
            Long deleted = DELETED_AT.get(sessionKey);
            Long dismissed = REPLY_DISMISSED_AT.get(sessionKey);
            if ((deleted != null && deleted >= destroyAt - 2000)
                    || (dismissed != null && dismissed >= destroyAt - 15000)) {
                synchronized (ACTIVE) { ACTIVE.remove(sessionKey); }
                Prefs.appendDiag(app, "展开页销毁 不复活(拖走/回复撤泡) session=" + sessionKey);
                return;
            }
            if (FOREGROUND.contains(sessionKey)) return;
            Snapshot snap = LAST.get(sessionKey);
            BubbleItem item = snap != null ? snap.item : fallback;
            boolean ok = publish(app, item, snap != null ? snap.actions : null, true, true);
            Prefs.appendDiag(app, "展开页销毁 更新重发(强制suppress不顶预览) session=" + sessionKey + " ok=" + ok);
        }, 700);
    }

    // ---- shortcut ----
    private static String shortcutIdFor(String sessionKey) {
        return "tg_bubble_" + Math.abs(sessionKey.hashCode());
    }

    private static String tag(String sessionKey) {
        return "tg_bubble_" + sessionKey;
    }

    private static void evictOverflow(Context ctx, NotificationManager nm, String current) {
        synchronized (ACTIVE) {
            ACTIVE.remove(current);
            ACTIVE.put(current, System.currentTimeMillis());
            while (ACTIVE.size() > MAX_ACTIVE) {
                String evict = ACTIVE.keySet().iterator().next();
                ACTIVE.remove(evict);
                SELF_CANCEL_AT.put(evict, System.currentTimeMillis());
                nm.cancel(tag(evict), 0);
                removeShortcut(ctx, evict);
                Prefs.appendDiag(ctx, "气泡超限淘汰(上限=" + MAX_ACTIVE + ") " + evict);
            }
        }
    }

    private static void removeShortcut(Context ctx, String sessionKey) {
        try {
            ShortcutManager sm = (ShortcutManager) ctx.getSystemService(Context.SHORTCUT_SERVICE);
            if (sm == null) return;
            List<String> ids = Collections.singletonList(shortcutIdFor(sessionKey));
            try { sm.removeDynamicShortcuts(ids); } catch (Throwable ignored) {}
            try { sm.removeLongLivedShortcuts(ids); } catch (Throwable ignored) {}
        } catch (Throwable ignored) {}
    }

    /** 推送 conversation shortcut 并校验真实存在且直达展开页；不过回退 PI 型。 */
    private static boolean pushShortcut(Context ctx, String id, String label, Icon icon,
                                        Person person, Intent target) {
        try {
            ShortcutManager sm = (ShortcutManager) ctx.getSystemService(Context.SHORTCUT_SERVICE);
            if (sm == null) return false;
            Intent intent = new Intent(target);
            intent.removeExtra("orig"); // PI 存不进 shortcut，展开页无 orig 走兜底

            // 清非活跃存量，只留当前+最近活跃合计 ≤10，防名额积满
            java.util.Set<String> keep = new java.util.HashSet<>();
            keep.add(id);
            synchronized (ACTIVE) {
                List<String> keys = new ArrayList<>(ACTIVE.keySet());
                for (int i = keys.size() - 1; i >= 0 && keep.size() < MAX_ACTIVE; i--) {
                    keep.add(shortcutIdFor(keys.get(i)));
                }
            }
            List<String> stale = new ArrayList<>();
            boolean existsOk = false;
            for (ShortcutInfo si : sm.getShortcuts(
                    ShortcutManager.FLAG_MATCH_DYNAMIC | ShortcutManager.FLAG_MATCH_CACHED)) {
                if (id.equals(si.getId()) && targetOk(si.getIntent(), intent)) existsOk = true;
                if (!keep.contains(si.getId()) && !stale.contains(si.getId())) stale.add(si.getId());
            }
            if (!stale.isEmpty()) {
                try { sm.removeDynamicShortcuts(stale); } catch (Throwable ignored) {}
                try { sm.removeLongLivedShortcuts(stale); } catch (Throwable ignored) {}
            }
            long now = System.currentTimeMillis();
            Long lastPush = LAST_SHORTCUT_PUSH.get(id);
            if (existsOk && lastPush != null && now - lastPush < 60000) return true;
            try {
                sm.pushDynamicShortcut(new ShortcutInfo.Builder(ctx, id)
                        .setShortLabel(label).setLongLabel(label).setLongLived(true)
                        .setCategories(Collections.singleton("android.shortcut.conversation"))
                        .setLocusId(new android.content.LocusId(id))
                        .setIcon(icon).setPerson(person).setIntent(intent).build());
                LAST_SHORTCUT_PUSH.put(id, now);
            } catch (Throwable t) {
                Prefs.appendDiag(ctx, "shortcut推不进(推送抛异常,可能名额满/限流) id=" + id
                        + " 上限=" + MAX_ACTIVE + " keep=" + keep.size()
                        + " 系统名额=" + maxShortcutCount(sm)
                        + " 限流中=" + rateLimiting(sm) + " " + t);
            }
            for (ShortcutInfo si : sm.getShortcuts(
                    ShortcutManager.FLAG_MATCH_DYNAMIC | ShortcutManager.FLAG_MATCH_CACHED)) {
                if (id.equals(si.getId()) && targetOk(si.getIntent(), intent)) return true;
            }
            Prefs.appendDiag(ctx, "shortcut推不进(校验不过,可能名额满/限流)回退PI id=" + id
                    + " 上限=" + MAX_ACTIVE + " keep=" + keep.size()
                    + " 系统名额=" + maxShortcutCount(sm)
                    + " 限流中=" + rateLimiting(sm));
            return false;
        } catch (Throwable t) {
            Prefs.appendDiag(ctx, "shortcut异常 id=" + id + " " + t);
            return false;
        }
    }

    private static int maxShortcutCount(ShortcutManager sm) {
        try { return sm.getMaxShortcutCountPerActivity(); } catch (Throwable t) { return -1; }
    }

    private static boolean rateLimiting(ShortcutManager sm) {
        try { return sm.isRateLimitingActive(); } catch (Throwable t) { return false; }
    }

    private static boolean targetOk(Intent actual, Intent expected) {
        try {
            if (actual == null || actual.getComponent() == null) return false;
            if (!BubbleLaunchActivity.class.getName().equals(
                    actual.getComponent().getClassName())) return false;
            String a = actual.getStringExtra("sessionKey");
            return a != null && a.equals(expected.getStringExtra("sessionKey"));
        } catch (Throwable t) {
            return false;
        }
    }

    // ---- 图标 ----
    private static Icon initialIcon(String name) {
        int size = 144;
        Bitmap bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        int[] colors = {0xFF5B8DEF, 0xFF34A853, 0xFFF29900, 0xFF9334E6,
                0xFFE8710A, 0xFF12A5AF, 0xFFD93025, 0xFF7B1FA2};
        String n = name == null ? "" : name.trim();
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setColor(colors[Math.abs(n.hashCode()) % colors.length]);
        c.drawCircle(size / 2f, size / 2f, size / 2f, paint);
        paint.setColor(0xFFFFFFFF);
        paint.setTextSize(size * 0.44f);
        paint.setTextAlign(Paint.Align.CENTER);
        paint.setFakeBoldText(true);
        String ch = n.isEmpty() ? "?" : n.substring(0, 1);
        android.graphics.Rect bounds = new android.graphics.Rect();
        paint.getTextBounds(ch, 0, ch.length(), bounds);
        c.drawText(ch, size / 2f, size / 2f - bounds.exactCenterY(), paint);
        return Icon.createWithBitmap(bmp);
    }

    private static Icon circularIcon(Context ctx, Drawable src) {
        try {
            int size = 144;
            Bitmap raw;
            if (src instanceof BitmapDrawable && ((BitmapDrawable) src).getBitmap() != null) {
                raw = ((BitmapDrawable) src).getBitmap();
            } else {
                raw = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
                Canvas c = new Canvas(raw);
                if (src != null) {
                    src.mutate().setBounds(0, 0, size, size);
                    src.draw(c);
                }
            }
            int edge = Math.max(1, Math.min(raw.getWidth(), raw.getHeight()));
            Bitmap square = Bitmap.createBitmap(raw,
                    (raw.getWidth() - edge) / 2, (raw.getHeight() - edge) / 2, edge, edge);
            Bitmap scaled = Bitmap.createScaledBitmap(square, size, size, true);
            Bitmap out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
            Canvas oc = new Canvas(out);
            Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            android.graphics.BitmapShader shader = new android.graphics.BitmapShader(scaled,
                    Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            float inset = size * 0.06f;
            android.graphics.Matrix m = new android.graphics.Matrix();
            m.setScale((size - inset * 2) / size, (size - inset * 2) / size);
            m.postTranslate(inset, inset);
            shader.setLocalMatrix(m);
            paint.setShader(shader);
            oc.drawCircle(size / 2f, size / 2f, size / 2f - inset, paint);
            return Icon.createWithBitmap(out);
        } catch (Throwable ignored) {
            return Icon.createWithResource(ctx, R.drawable.ic_launcher_foreground);
        }
    }

    private static NotificationManager nm(Context ctx) {
        return (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
    }

    private static int dp(Context ctx, float v) {
        return (int) (v * ctx.getResources().getDisplayMetrics().density + 0.5f);
    }

    private static void saveLastSession(Context ctx, BubbleItem item, String name, String body) {
        try {
            ctx.getApplicationContext().getSharedPreferences(Prefs.FILE, Context.MODE_PRIVATE)
                    .edit().putString("last_pkg", item.pkg)
                    .putString("last_sessionKey", item.sessionKey)
                    .putString("last_appLabel", item.appLabel)
                    .putString("last_title", name)
                    .putString("last_text", body).apply();
        } catch (Throwable ignored) {}
    }
}
