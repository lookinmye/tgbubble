package com.tgbubble.app;

import android.app.Notification;
import android.app.NotificationManager;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.text.TextUtils;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * 11.0 无主体直发（微信 8.0.79 / versionCode 3183 实证接口，见
 * ~/workspace/wechat-8079/接口结论.md）：
 * 微信进程内钩 Intent.putExtra("key_username",…) 捕获 username，
 * 与紧随其后的 NotificationManager.notify 通知标题就近配对，广播回
 * 本模块存表（标题 -> username）；回复时本模块广播到微信进程内
 * 动态接收器（AppReplyBridge 注册），反射调
 * kp3.w1.a() -> pu5.i5.Jj(username, 文字, l51.e2.C(username), 0)
 * 后台直发，不拉对话页、不预加载。成功后广播既有回执
 * （BubbleReplySender.ACTION_ACK）为确认；明确抛错广播失败结果，
 * 发送侧才退现车载通道。接口类名对不上只记日志、走回退，不崩微信。
 */
public final class WeChatDirect {
    public static final String WECHAT = "com.tencent.mm";
    public static final String ACTION_MAP = "com.tgbubble.app.WECHAT_USERNAME_MAP";
    public static final String ACTION_DIRECT = "com.tgbubble.app.WECHAT_DIRECT_SEND";
    public static final String ACTION_RESULT = "com.tgbubble.app.WECHAT_DIRECT_RESULT";
    public static final String EXTRA_TITLE = "title";
    public static final String EXTRA_USERNAME = "username";
    public static final String EXTRA_TEXT = "text";
    public static final String EXTRA_SEQ = "seq";
    public static final String EXTRA_EXPIRES = "expires";
    public static final String EXTRA_STAGE = "stage"; // received / ok / fail
    public static final String EXTRA_ERROR = "error";

    private static final String SELF = "com.tgbubble.app";
    private static final String PREF_PREFIX = "wx_user_";
    /** putExtra 与 notify 就近配对窗口 */
    private static final long PAIR_WINDOW_MS = 10000;

    private WeChatDirect() {}

    // ---------- 本模块侧：标题 -> username 存表 ----------

    public static void storeUsername(Context ctx, String title, String username) {
        if (ctx == null || TextUtils.isEmpty(title) || TextUtils.isEmpty(username)) return;
        try {
            String key = PREF_PREFIX + title.trim();
            android.content.SharedPreferences sp = ctx.getApplicationContext()
                    .getSharedPreferences(Prefs.FILE, Context.MODE_PRIVATE);
            if (!username.equals(sp.getString(key, null))) {
                sp.edit().putString(key, username).apply();
                Prefs.appendDiag(ctx, "直发 已配对标题=" + title.trim() + " user=" + username);
            }
        } catch (Throwable ignored) {}
    }

    /** sessionKey 形如 包名|标题，按标题查 username；无表返回 null（走现通道）。 */
    public static String usernameForSession(Context ctx, String sessionKey) {
        if (ctx == null || TextUtils.isEmpty(sessionKey)) return null;
        String title = sessionKey;
        int i = sessionKey.indexOf('|');
        if (i >= 0) title = sessionKey.substring(i + 1);
        title = title.trim();
        if (title.isEmpty()) return null;
        try {
            String u = ctx.getApplicationContext()
                    .getSharedPreferences(Prefs.FILE, Context.MODE_PRIVATE)
                    .getString(PREF_PREFIX + title, null);
            return TextUtils.isEmpty(u) ? null : u;
        } catch (Throwable t) {
            return null;
        }
    }

    public static String titleOfSession(String sessionKey) {
        if (sessionKey == null) return null;
        int i = sessionKey.indexOf('|');
        return (i >= 0 ? sessionKey.substring(i + 1) : sessionKey).trim();
    }

    // ---------- 微信进程侧：配对钩子 ----------

    private static volatile String sRecentUsername;
    private static volatile long sRecentAt;
    private static final Map<String, Long> sPairLogged = new LinkedHashMap<>();
    private static ClassLoader sLoader;

    public static void install(ClassLoader loader) {
        sLoader = loader;
        int hooked = 0;
        // 1) Intent.putExtra("key_username", username)：微信构造车载回复
        //    PendingIntent 时写入，捕获 username 与时间。
        try {
            Method put = Intent.class.getDeclaredMethod("putExtra", String.class, String.class);
            XposedBridge.hookMethod(put, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        if ("key_username".equals(param.args[0])
                                && param.args[1] instanceof String
                                && !((String) param.args[1]).isEmpty()) {
                            sRecentUsername = (String) param.args[1];
                            sRecentAt = System.currentTimeMillis();
                        }
                    } catch (Throwable ignored) {}
                }
            });
            hooked++;
        } catch (Throwable t) {
            diag("直发 putExtra 钩失败 " + t);
        }
        // 2) NotificationManager.notify：取通知标题，与最近 username 配对存表。
        try {
            for (Method m : NotificationManager.class.getDeclaredMethods()) {
                if (!"notify".equals(m.getName())) continue;
                boolean hasNotif = false;
                for (Class<?> p : m.getParameterTypes()) {
                    if (p == Notification.class) hasNotif = true;
                }
                if (!hasNotif) continue;
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        try {
                            String user = sRecentUsername;
                            if (user == null
                                    || System.currentTimeMillis() - sRecentAt > PAIR_WINDOW_MS) {
                                return;
                            }
                            for (Object a : param.args) {
                                if (a instanceof Notification) {
                                    pairTitle((Notification) a, user);
                                }
                            }
                        } catch (Throwable ignored) {}
                    }
                });
                hooked++;
            }
        } catch (Throwable t) {
            diag("直发 notify 钩失败 " + t);
        }
        diag("直发 配对钩子已挂方法数=" + hooked);
    }

    private static void pairTitle(Notification n, String username) {
        Bundle ex = n.extras;
        if (ex == null) return;
        CharSequence t = ex.getCharSequence(Notification.EXTRA_TITLE);
        if (t == null) t = ex.getCharSequence(Notification.EXTRA_TITLE_BIG);
        if (t == null || t.toString().trim().isEmpty()) return;
        String title = t.toString().trim();
        String pairKey = title + "|" + username;
        long now = System.currentTimeMillis();
        synchronized (sPairLogged) {
            Long last = sPairLogged.get(pairKey);
            if (last != null && now - last < 30000) return;
            sPairLogged.put(pairKey, now);
            // 只淘汰最旧记录，不整表清空，避免短时间内重复广播重新通过去重。
            while (sPairLogged.size() > 120) {
                String oldest = sPairLogged.keySet().iterator().next();
                sPairLogged.remove(oldest);
            }
        }
        try {
            Object app = Class.forName("android.app.ActivityThread")
                    .getMethod("currentApplication").invoke(null);
            if (!(app instanceof Context)) return;
            Intent i = new Intent(ACTION_MAP);
            i.setPackage(SELF);
            i.putExtra(EXTRA_TITLE, title);
            i.putExtra(EXTRA_USERNAME, username);
            ((Context) app).sendBroadcast(i);
            diag("直发 配对广播 标题=" + title + " user=" + username);
        } catch (Throwable e) {
            diag("直发 配对广播异常 " + e);
        }
    }

    // ---------- 微信进程侧：直发执行（AppReplyBridge 动态接收器转交） ----------

    private static final Set<Long> sDoneSeq = new LinkedHashSet<>();

    public static void handleDirect(Context ctx, Intent intent) {
        String username = intent.getStringExtra(EXTRA_USERNAME);
        String text = intent.getStringExtra(EXTRA_TEXT);
        long seq = intent.getLongExtra(EXTRA_SEQ, -1);
        long expires = intent.getLongExtra(EXTRA_EXPIRES, 0);
        if (TextUtils.isEmpty(username) || TextUtils.isEmpty(text)) {
            sendResult(ctx, seq, "fail", "username/文字为空");
            return;
        }
        if (expires > 0 && System.currentTimeMillis() > expires) {
            // 发送侧已超时退现通道，过期直发绝不执行，防重复发送
            diag("直发 已过期不执行 seq=" + seq);
            return;
        }
        synchronized (sDoneSeq) {
            if (sDoneSeq.contains(seq)) {
                diag("直发 重复 seq 不执行 seq=" + seq);
                return;
            }
            sDoneSeq.add(seq);
            // 保留最近 64 个序号；不整表清空，减少旧请求重复执行的窗口。
            while (sDoneSeq.size() > 64) {
                Long oldest = sDoneSeq.iterator().next();
                sDoneSeq.remove(oldest);
            }
        }
        sendResult(ctx, seq, "received", null);
        try {
            sendDirect(username, text);
            // 成功回执：复用既有确认链（发送侧等 ACTION_ACK 才记历史撤泡）
            Intent ack = new Intent(BubbleReplySender.ACTION_ACK);
            ack.setPackage(SELF);
            ack.putExtra(BubbleReplySender.EXTRA_TEXT, text);
            ack.putExtra(BubbleReplySender.EXTRA_USERNAME, username);
            ctx.sendBroadcast(ack);
            sendResult(ctx, seq, "ok", null);
            diag("直发 已发送并回执 user=" + username + " 字数=" + text.length());
        } catch (Throwable t) {
            Throwable cause = t instanceof java.lang.reflect.InvocationTargetException
                    && ((java.lang.reflect.InvocationTargetException) t).getTargetException() != null
                    ? ((java.lang.reflect.InvocationTargetException) t).getTargetException() : t;
            sendResult(ctx, seq, "fail", String.valueOf(cause));
            diag("直发 失败 user=" + username + " " + cause);
        }
    }

    private static void sendResult(Context ctx, long seq, String stage, String error) {
        try {
            Intent i = new Intent(ACTION_RESULT);
            i.setPackage(SELF);
            i.putExtra(EXTRA_SEQ, seq);
            i.putExtra(EXTRA_STAGE, stage);
            if (error != null) i.putExtra(EXTRA_ERROR, error);
            ctx.sendBroadcast(i);
        } catch (Throwable ignored) {}
    }

    /**
     * 实证调用链（8.0.79/3183，MMAutoMessageReplyReceiver.onReceive 反汇编）：
     * kp3.w1.a() 返回 kp3.c1，cast pu5.i5，
     * pu5.i5.Jj(username, text, l51.e2.C(username), 0)。
     * 全反射、逐项校验；类名对不上抛错由发送侧退现通道。
     */
    private static void sendDirect(String username, String text) throws Exception {
        ClassLoader loader = sLoader != null ? sLoader
                : WeChatDirect.class.getClassLoader();
        Class<?> w1 = Class.forName("kp3.w1", false, loader);
        Method a = findMethod(w1, "a", 0);
        Object sender = invokeMaybeStatic(a, null);
        if (sender == null) throw new IllegalStateException("kp3.w1.a() 返回空");
        Class<?> i5 = Class.forName("pu5.i5", false, loader);
        if (!i5.isInstance(sender)) {
            throw new IllegalStateException("kp3.w1.a() 返回非 pu5.i5: "
                    + sender.getClass().getName());
        }
        Class<?> e2 = Class.forName("l51.e2", false, loader);
        Method c = findMethod(e2, "C", 1);
        Object type = invokeMaybeStatic(c, null, username);
        int typeInt = type instanceof Number ? ((Number) type).intValue() : 0;
        Method jj = null;
        for (Method m : i5.getDeclaredMethods()) {
            if (!"Jj".equals(m.getName()) || m.getParameterCount() != 4) continue;
            Class<?>[] ps = m.getParameterTypes();
            if (ps[0] == String.class && ps[1] == String.class
                    && ps[2] == int.class && ps[3] == int.class) {
                jj = m;
                break;
            }
        }
        if (jj == null) throw new NoSuchMethodException("pu5.i5.Jj(String,String,int,int)");
        jj.setAccessible(true);
        jj.invoke(sender, username, text, typeInt, 0);
    }

    private static Method findMethod(Class<?> cls, String name, int paramCount)
            throws NoSuchMethodException {
        for (Class<?> cur = cls; cur != null; cur = cur.getSuperclass()) {
            for (Method m : cur.getDeclaredMethods()) {
                if (name.equals(m.getName()) && m.getParameterCount() == paramCount) {
                    m.setAccessible(true);
                    return m;
                }
            }
        }
        throw new NoSuchMethodException(cls.getName() + "." + name + "/" + paramCount);
    }

    private static Object invokeMaybeStatic(Method m, Object target, Object... args)
            throws Exception {
        if (Modifier.isStatic(m.getModifiers())) return m.invoke(null, args);
        if (target == null) {
            throw new IllegalStateException(m.getDeclaringClass().getName()
                    + "." + m.getName() + " 非静态且无实例");
        }
        return m.invoke(target, args);
    }

    private static void diag(String msg) {
        try {
            XposedBridge.log("[TGBubble] " + msg);
        } catch (Throwable ignored) {}
        try {
            Object app = Class.forName("android.app.ActivityThread")
                    .getMethod("currentApplication").invoke(null);
            if (app instanceof Context) {
                Intent i = new Intent("com.tgbubble.app.HOOK_ALIVE");
                i.setPackage(SELF);
                i.putExtra("msg", "[com.tencent.mm] " + msg);
                ((Context) app).sendBroadcast(i);
            }
        } catch (Throwable ignored) {}
    }
}
