package com.tgbubble.app;

import android.app.Activity;
import android.app.Application;
import android.app.Dialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Rect;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** 在微信/QQ 进程内开直发通道：只 Hook Android framework 的 Application / Activity / Dialog */
public final class AppReplyBridge {
    private static final String SELF = "com.tgbubble.app";
    // 11.4：静态 Handler 类初始化取主 Looper，早期为 null 会崩入口；
    // 改懒加载，Looper 未就绪时 post 直接执行、延时用守护线程兜底不丢。
    private static volatile Handler sMain;

    private static Handler mainHandler() {
        Handler h = sMain;
        if (h == null) {
            Looper looper = Looper.getMainLooper();
            if (looper == null) return null;
            synchronized (AppReplyBridge.class) {
                h = sMain;
                if (h == null) {
                    h = new Handler(looper);
                    sMain = h;
                }
            }
        }
        return h;
    }

    private static void postMain(Runnable r) {
        Handler h = mainHandler();
        if (h != null) h.post(r);
        else r.run();
    }

    private static void postMainDelayed(final Runnable r, final long delayMs) {
        Handler h = mainHandler();
        if (h != null) {
            h.postDelayed(r, delayMs);
            return;
        }
        Thread t = new Thread(() -> {
            try { Thread.sleep(Math.max(0, delayMs)); } catch (InterruptedException ignored) {}
            postMain(r);
        });
        t.setDaemon(true);
        t.start();
    }
    private static final Map<String, Long> sLogged = new HashMap<>();

    private static WeakReference<Activity> sActivity;
    private static final List<WeakReference<View>> sDialogs = new ArrayList<>();
    private static volatile long sLastSeq = -1;
    private static volatile boolean sRegistered = false;
    private static String sHostPkg = "";
    private static String sPendingText;
    private static long sPendingSeq = -1;
    private static int sPendingTries;

    private AppReplyBridge() {}

    public static void install(XC_LoadPackage.LoadPackageParam lp) {
        sHostPkg = lp.packageName;
        probe("handleLoadPackage 进入 " + lp.packageName);
        try {
            XposedBridge.hookMethod(Application.class.getDeclaredMethod("onCreate"), new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try { ensureReceiver((Application) param.thisObject); }
                    catch (Throwable t) { probe("Application.onCreate 失败 " + t.getMessage()); }
                }
            });
            XposedBridge.hookMethod(Activity.class.getDeclaredMethod("onResume"), new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        Activity a = (Activity) param.thisObject;
                        sActivity = new WeakReference<>(a);
                        ensureReceiver(a.getApplication());
                    } catch (Throwable ignored) {}
                }
            });
            XposedBridge.hookMethod(Dialog.class.getDeclaredMethod("show"), new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try { trackDialog((Dialog) param.thisObject, true); } catch (Throwable ignored) {}
                }
            });
            XposedBridge.hookMethod(Dialog.class.getDeclaredMethod("dismiss"), new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try { trackDialog((Dialog) param.thisObject, false); } catch (Throwable ignored) {}
                }
            });
            probe("framework 钩子安装完成 " + lp.packageName);
        } catch (Throwable t) {
            probe("通道安装失败 " + t.getMessage());
        }
    }

    /** Application.onCreate 与 Activity.onResume 双入口幂等注册，防止任一处漏钩 */
    private static void ensureReceiver(Context ctx) {
        if (sRegistered || ctx == null) return;
        synchronized (AppReplyBridge.class) {
            if (sRegistered) return;
            try {
                IntentFilter filter = new IntentFilter(BubbleReplySender.ACTION);
                filter.addAction(ChannelReadyReceiver.ACTION_PING);
                // 11.0 无主体直发：微信进程内接收直发广播（其他宿主不处理）
                if (WeChatDirect.WECHAT.equals(sHostPkg)) {
                    filter.addAction(WeChatDirect.ACTION_DIRECT);
                }
                BroadcastReceiver receiver = new BroadcastReceiver() {
                    @Override
                    public void onReceive(Context c, Intent intent) {
                        try {
                            if (WeChatDirect.ACTION_DIRECT.equals(intent.getAction())) {
                                WeChatDirect.handleDirect(c, intent);
                                return;
                            }
                            if (ChannelReadyReceiver.ACTION_PING.equals(intent.getAction())) {
                                probe("收到探测 PING，通道在线 " + sHostPkg);
                                notifyReady(c);
                                return;
                            }
                            deliver(c, intent);
                        } catch (Throwable t) {
                            probe("onReceive 异常 " + t.getMessage());
                        }
                    }
                };
                // Android 13+（宿主 targetSdk>=33）动态注册必须显式声明导出标志；
                // 本通道接收来自 com.tgbubble.app 的定向广播，必须 RECEIVER_EXPORTED
                if (Build.VERSION.SDK_INT >= 33) {
                    ctx.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED);
                } else {
                    ctx.registerReceiver(receiver, filter);
                }
                sRegistered = true;
                probe("直发通道已注册 " + sHostPkg);
                notifyReady(ctx);
            } catch (Throwable t) {
                probe("注册失败 " + t.getMessage());
            }
        }
    }

    private static void notifyReady(Context ctx) {
        try {
            Intent ready = new Intent(ChannelReadyReceiver.ACTION);
            ready.setPackage(SELF);
            ready.putExtra(BubbleReplySender.EXTRA_PKG, sHostPkg);
            ctx.sendBroadcast(ready);
        } catch (Throwable t) {
            probe("就绪广播发送失败 " + t.getMessage());
        }
    }

    private static void trackDialog(Dialog d, boolean show) {
        View decor = d.getWindow() == null ? null : d.getWindow().getDecorView();
        if (decor == null) return;
        if (show) {
            sDialogs.add(new WeakReference<>(decor));
            if (sDialogs.size() > 8) sDialogs.remove(0);
        } else {
            for (int i = sDialogs.size() - 1; i >= 0; i--) {
                View v = sDialogs.get(i).get();
                if (v == null || v == decor) sDialogs.remove(i);
            }
        }
    }

    private static void deliver(Context ctx, Intent intent) {
        String pkg = intent.getStringExtra(BubbleReplySender.EXTRA_PKG);
        String text = intent.getStringExtra(BubbleReplySender.EXTRA_TEXT);
        long seq = intent.getLongExtra(BubbleReplySender.EXTRA_SEQ, -1);
        if (pkg == null || !pkg.equals(ctx.getPackageName())
                || TextUtils.isEmpty(text) || seq == sLastSeq) return;
        probe("收到直发广播 " + pkg + " seq=" + seq + " 字数=" + text.length());
        // 会话页面可能还在启动中：保存待发内容，轮询等输入框出现（最多 5.6 秒）
        if (seq == sPendingSeq && text.equals(sPendingText)) return;
        sPendingText = text;
        sPendingSeq = seq;
        sPendingTries = 0;
        postMain(() -> tryDeliver(ctx));
    }

    private static void tryDeliver(Context ctx) {
        if (sPendingText == null || sPendingSeq == sLastSeq) return;
        List<View> roots = roots();
        List<EditText> inputs = new ArrayList<>();
        for (View r : roots) collectInputs(r, inputs);
        EditText input = pickInput(inputs);
        if (input == null) {
            if (++sPendingTries <= 40) {
                postMainDelayed(() -> tryDeliver(ctx), 350);
            } else {
                probe("等待聊天页超时 " + sHostPkg + " 页面="
                        + (sActivity == null || sActivity.get() == null
                        ? "无" : sActivity.get().getClass().getSimpleName()));
                sPendingText = null;
            }
            return;
        }
        sPendingTries = 0;
        try {
            input.setText(sPendingText);
            input.setSelection(sPendingText.length());
        } catch (Throwable t) {
            probe("填入文字失败 " + t.getMessage());
            sPendingText = null;
            return;
        }
        probe("已填入文字 " + describe(input) + " 候选发送按钮=" + findSend(roots()).size());
        clickSend(input, 0);
    }

    private static void clickSend(EditText input, int attempt) {
        postMainDelayed(() -> {
            if (sPendingText == null) return;
            if (input.getText() == null || input.getText().length() == 0) {
                sLastSeq = sPendingSeq;
                sPendingText = null;
                probe("直发成功 输入框已清空 " + sHostPkg);
                Activity a = sActivity == null ? null : sActivity.get();
                if (a != null) postMainDelayed(() -> {
                    try { a.moveTaskToBack(true); } catch (Throwable ignored) {}
                }, 400);
                return;
            }
            List<View> sends = findSend(roots());
            if (!sends.isEmpty()) {
                try { sends.get(0).performClick(); } catch (Throwable ignored) {}
            }
            if (attempt < 10) clickSend(input, attempt + 1);
            else probe("发送多次未生效 " + sHostPkg + " 按钮数=" + sends.size());
        }, attempt == 0 ? 250 : 350);
    }

    private static List<View> roots() {
        List<View> out = new ArrayList<>();
        Activity a = sActivity == null ? null : sActivity.get();
        if (a == null || a.isFinishing()) {
            try {
                Object at = Class.forName("android.app.ActivityThread")
                        .getMethod("currentActivity").invoke(null);
                if (at instanceof Activity) a = (Activity) at;
            } catch (Throwable ignored) {}
        }
        if (a != null && a.getWindow() != null) {
            View v = a.getWindow().getDecorView();
            if (v != null && v.isShown()) out.add(v);
        }
        for (int i = sDialogs.size() - 1; i >= 0; i--) {
            View v = sDialogs.get(i).get();
            if (v == null) sDialogs.remove(i);
            else if (v.isShown()) out.add(v);
        }
        return out;
    }

    private static EditText pickInput(List<EditText> all) {
        EditText best = null;
        int bestScore = Integer.MIN_VALUE;
        for (EditText e : all) {
            String id = viewId(e).toLowerCase();
            Rect rect = new Rect();
            e.getGlobalVisibleRect(rect);
            int score = 0;
            if (id.contains("input") || id.contains("chat")) score += 100;
            else if (id.contains("edit")) score += 60;
            if (id.contains("search") || id.contains("find")) score -= 150;
            if (rect.width() > 160 * e.getResources().getDisplayMetrics().density) score += 30;
            score += rect.bottom / 100;
            if (score > bestScore) {
                bestScore = score;
                best = e;
            }
        }
        return best;
    }

    private static void collectInputs(View v, List<EditText> out) {
        if (v == null || v.getVisibility() != View.VISIBLE) return;
        if (v instanceof EditText && v.isShown() && v.isEnabled()) {
            out.add((EditText) v);
            return;
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) collectInputs(g.getChildAt(i), out);
        }
    }

    /** 优先「父容器不含输入框」的发送按钮（微信转发确认弹窗），兼顾 QQ 自定义发送按钮 */
    private static List<View> findSend(List<View> roots) {
        List<View> confirm = new ArrayList<>();
        List<View> inline = new ArrayList<>();
        for (View r : roots) {
            List<View> hits = new ArrayList<>();
            collectSends(r, hits);
            for (View v : hits) {
                if (hasInputChild(v.getParent())) inline.add(v);
                else confirm.add(v);
            }
        }
        return confirm.isEmpty() ? inline : confirm;
    }

    private static void collectSends(View v, List<View> out) {
        if (v == null || v.getVisibility() != View.VISIBLE || !v.isShown() || !v.isEnabled()) return;
        String text = "";
        String desc = v.getContentDescription() == null ? "" : v.getContentDescription().toString().trim();
        if (v instanceof android.widget.TextView) {
            CharSequence cs = ((android.widget.TextView) v).getText();
            if (cs != null) text = cs.toString().trim();
        }
        String id = viewId(v).toLowerCase();
        if ("发送".equals(text) || "Send".equalsIgnoreCase(text)
                || "发送".equals(desc) || "Send".equalsIgnoreCase(desc)
                || id.contains("send")) {
            View clickable = clickableParent(v);
            if (clickable != null) out.add(clickable);
            return;
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) collectSends(g.getChildAt(i), out);
        }
    }

    private static View clickableParent(View v) {
        if (v.isClickable() && v.isEnabled() && v.isShown()) return v;
        android.view.ViewParent p = v.getParent();
        while (p instanceof View) {
            View cur = (View) p;
            if (cur.isClickable() && cur.isEnabled() && cur.isShown()) return cur;
            p = cur.getParent();
        }
        return null;
    }

    private static boolean hasInputChild(Object parent) {
        if (!(parent instanceof ViewGroup)) return false;
        ViewGroup g = (ViewGroup) parent;
        for (int i = 0; i < g.getChildCount(); i++) {
            View c = g.getChildAt(i);
            if (c instanceof EditText || (c instanceof ViewGroup && hasInputChild(c))) return true;
        }
        return false;
    }

    private static String describe(View v) {
        return v.getClass().getSimpleName() + "#" + viewId(v);
    }

    private static String viewId(View v) {
        try {
            int id = v.getId();
            return id != View.NO_ID ? v.getResources().getResourceEntryName(id) : "";
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static void probe(String msg) {
        long now = System.currentTimeMillis();
        synchronized (sLogged) {
            Long last = sLogged.get(msg);
            if (last != null && now - last < 30000) return;
            sLogged.put(msg, now);
            if (sLogged.size() > 120) sLogged.clear();
        }
        try { XposedBridge.log("[TGBubble] " + msg); } catch (Throwable ignored) {}
        try {
            Object app = Class.forName("android.app.ActivityThread")
                    .getMethod("currentApplication").invoke(null);
            if (app instanceof Context) {
                Intent i = new Intent("com.tgbubble.app.HOOK_ALIVE");
                i.setPackage(SELF);
                i.putExtra("msg", "[回复] " + msg);
                ((Context) app).sendBroadcast(i);
            }
        } catch (Throwable ignored) {}
    }
}
