package com.tgbubble.app;

import android.graphics.Rect;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.service.notification.StatusBarNotification;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XSharedPreferences;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** HyperOS 3 原生气泡通道：只改布尔判定，不写系统分区；禁用模块即完全还原 */
public final class XposedEntry implements IXposedHookLoadPackage {
    private static final String TAG = "[TGBubble] ";
    private static final String SELF = "com.tgbubble.app";
    private static final Map<String, Long> sLogged = new HashMap<>();
    private static int sErrors = 0;


    private static final java.util.List<String> sDiagQueue =
            java.util.Collections.synchronizedList(new java.util.ArrayList<>());
    private static volatile boolean sDiagFlusherStarted = false;
    private static String sDiagPkg = "";

    private static void diag(String msg) {
        try {
            // 改判日志限流：同文 30 秒只记一次，防刷屏顶掉展开页日志
            if (msg.startsWith("改判")) {
                long now = System.currentTimeMillis();
                synchronized (sLogged) {
                    Long last = sLogged.get(msg);
                    if (last != null && now - last < 30000) return;
                    sLogged.put(msg, now);
                }
            }
            if (msg.contains("预览收起") || msg.contains("钩子已加载")) {
                try { android.util.Log.i(Prefs.LOG_TAG, "[" + sDiagPkg + "] " + msg); }
                catch (Throwable ignored) {}
            }
            sDiagQueue.add("[" + sDiagPkg + "] " + msg);
            if (!sDiagFlusherStarted) {
                sDiagFlusherStarted = true;
                new Thread(() -> {
                    for (int i = 0; i < 12; i++) {
                        try { Thread.sleep(5000); } catch (Throwable ignored) {}
                        if (flushDiag()) break;
                    }
                }).start();
            } else {
                flushDiag();
            }
        } catch (Throwable ignored) {}
    }

    private static boolean flushDiag() {
        try {
            android.content.Context ctx = (android.content.Context) Class
                    .forName("android.app.ActivityThread")
                    .getMethod("currentApplication").invoke(null);
            if (ctx == null) return false;
            java.util.List<String> copy;
            synchronized (sDiagQueue) {
                copy = new java.util.ArrayList<>(sDiagQueue);
                sDiagQueue.clear();
            }
            for (String m : copy) {
                android.content.Intent i = new android.content.Intent("com.tgbubble.app.HOOK_ALIVE");
                i.setPackage(SELF);
                i.putExtra("msg", m);
                ctx.sendBroadcast(i);
            }
            return true;
        } catch (Throwable t) { return false; }
    }

    @Override
    public void handleLoadPackage(final XC_LoadPackage.LoadPackageParam lp) throws Throwable {
        if (lp == null) return;
        // 10.0：先报到再钩。system_server 只在开机注入，钩子抛异常不能连累报到；
        // android/system/system_server 三名归一（legacy 包名 android，管理器显示 system）。
        String pkg = lp.packageName;
        boolean isServer = "android".equals(pkg) || "system".equals(pkg)
                || "system_server".equals(pkg) || "system".equals(lp.processName);
        sDiagPkg = isServer ? "android" : pkg;
        try { android.util.Log.i(Prefs.LOG_TAG, "钩子已加载 v12.2 " + sDiagPkg); }
        catch (Throwable ignored) {}
        diag("钩子已加载 v12.2 " + sDiagPkg);
        try {
            if ("com.android.systemui".equals(pkg)) {
                try { hookUiGates(lp.classLoader); } catch (Throwable t) { log("UiGates异常 " + t); }
                try { hookStatusBarIcons(lp.classLoader); } catch (Throwable t) { log("状态栏过滤异常 " + t); }
                try { hookFlyout(lp.classLoader); } catch (Throwable t) { log("预览收起异常 " + t); }
                try { hookSettings(); } catch (Throwable t) { log("Settings异常 " + t); }
            } else if ("miui.systemui.plugin".equals(pkg)) {
                // 11.8：Miui 气泡类可能经插件类加载器进 SystemUI 进程，
                // 插件作用域单独挂预览收起，日志带类加载器定准归属。
                try { hookFlyout(lp.classLoader); } catch (Throwable t) { log("预览收起插件异常 " + t); }
            } else if (isServer) {
                hookServerGates(lp.classLoader);
            } else if (isReplyTarget(pkg)) {
                if ("com.tencent.mm".equals(pkg)) {
                    try { hookWeChatCarGate(lp.classLoader); } catch (Throwable t) { log("车载门禁异常 " + t); }
                    try { hookWeChatReplyAck(lp.classLoader); } catch (Throwable t) { log("回复回执异常 " + t); }
                    try { WeChatDirect.install(lp.classLoader); } catch (Throwable t) { log("直发配对异常 " + t); }
                }
                AppReplyBridge.install(lp);
            }
        } catch (Throwable t) {
            log("安装异常 " + pkg + " " + t.getMessage());
            diag("钩子安装异常 v12.2 " + sDiagPkg + " " + t);
        }
    }

    private static void hookUiGates(ClassLoader loader) {
        Class<?> settings = find("com.android.wm.shell.multitasking.miuifreeform.miuibubbles.settings.MiuiBubbleSettings", loader);
        if (settings != null) {
            for (Method m : settings.getDeclaredMethods()) {
                if ("isAppEnableBubbleNotification".equals(m.getName())) {
                    hookBool(m, "白名单", true);
                }
            }
        }
        Class<?> provider = find("com.android.systemui.statusbar.notification.interruption.NotificationInterruptStateProviderImpl", loader);
        if (provider != null) {
            for (Method m : provider.getDeclaredMethods()) {
                String n = m.getName().toLowerCase();
                if ("shouldbubbleup".equals(n)) hookBool(m, "冒泡", true);
                else if (n.contains("headsup") || n.contains("alert")) hookBool(m, "横幅", false);
            }
        }
    }


    // ---------- 11.2 预览方框主动收回 ----------
    // 真机实证：停桌面时 HyperOS 预览(flyout)收回计时不走，切抖音类应用
    // 才收；11.1 suppress 更新日志 ok 方框仍常驻。手机 SystemUI 包
    // (/system_ext/priv-app/MiuiSystemUI/MiuiSystemUI.apk)字符串实证类：
    // miuibubbles/MiuiBubbleController、views/MiuiBubbleStackView 等，
    // 方法名实证：showFlyout/hideFlyout/animateFlyoutCollapsed/
    // setFlyoutMessage/updateFlyoutMessage。归属类逐候选反射，只钩真实
    // 存在的方法并记日志，不编签名。预览亮起 3 秒、无展开时调系统自己
    // 的 hideFlyout（无则 animateFlyoutCollapsed），展开中顺延 1 秒复查。
    // 11.4：静态 Handler 在类初始化时取主 Looper，入口进程早期主 Looper
    // 尚为 null 会崩掉整个入口类；改懒加载，首次真正用时才建，
    // Looper 仍为 null 时返回 null，调用处跳过本次定时不崩。
    // 11.7 多方案：11.6 沿对象链找 60 个对象调动画版 animateFlyoutCollapsed，
    // 真机文字收、黄色方框留且疑似重启 SystemUI，已删对象链。改立即收起：
    // 只钩 animateInFlyoutForBubble(Stack 本体)/updateFlyoutMessage
    // (Message/Flyout 本体)，thisObject 即准确对象；主线程 Handler 排 3 秒
    // (不依赖 View attach/帧)，到点只调 hideFlyoutImmediate/hideFlyout
    // 立即隐藏，永不调动画版；全局只排一个定时，防重复调用。
    // 11.8 诊断版：收起逻辑与 11.7 完全不变，只加 TGB_TREE View 树打印
    // (见下方 dumpBubbleWindows)，定准白色方框归属后再改收起方式。
    // 11.9：11.8 View 树定准白色方框=AOSP 图标层 BadgedImageView 没贴边，
    // 预览层已 GONE；dex 实证 BubbleStackView.mAnimateStashedState
    // (Runnable,lambda classId=5)自带守卫(预览可见/拖拽/展开动画/已展开/
    // 教育页则返回)并对 mBubbleContainer 做半藏 translationX 动画，但全
    // dex 从未被调度。按 GPT 方案：flyout 收起确认 GONE 后 500ms，在
    // SystemUI 主线程执行当前 BubbleStackView 实例的该 Runnable，不调
    // fling/spring/setStackPosition、不手动算 translationX；TGB_STASH
    // 日志记执行前后 container translationX，展开恢复待真机验。
    // 12.0 完全收回：11.9 真机贴边半藏生效(containerTx=-71.1、展开恢复通)，
    // 用户明确要完全消失、不是贴边。改法：不再执行半藏 Runnable，flyout
    // GONE 后把 mBubbleContainer 整体移出屏外(左右按 isStackOnLeftSide，
    // |tx|=320 > 图标158+两侧padding)并 alpha=0，视觉与触摸区完全消失；
    // 不设 GONE，容器保持 VISIBLE 不扰动系统气泡状态机，新消息的
    // animateInFlyoutForBubble/updateFlyoutMessage 钩子照常触发，触发时
    // 先恢复 alpha=1/tx=0 再排 3 秒收起，实现新消息再冒。展开/拖拽/
    // 展开动画中不藏；setExpanded(true) 兜底恢复、setExpanded(false)
    // 后同样排完全收回。发布/suppress/历史/回复等其余逻辑一字不动。
    private static volatile android.os.Handler sFlyoutMain;

    private static android.os.Handler flyoutMain() {
        android.os.Handler h = sFlyoutMain;
        if (h == null) {
            android.os.Looper looper = android.os.Looper.getMainLooper();
            if (looper == null) return null;
            synchronized (XposedEntry.class) {
                h = sFlyoutMain;
                if (h == null) {
                    h = new android.os.Handler(looper);
                    sFlyoutMain = h;
                }
            }
        }
        return h;
    }
    private static Runnable sFlyoutPending;
    private static Runnable sIconHidePending;
    private static volatile boolean sIconHiddenByUs = false;
    private static volatile long sFlyoutGen = 0;
    private static final java.util.Set<String> FLYOUT_HOOKED =
            java.util.Collections.synchronizedSet(new java.util.HashSet<>());

    private static void hookFlyout(ClassLoader loader) {
        String base = "com.android.wm.shell.multitasking.miuifreeform.miuibubbles.";
        // 只钩 thisObject 本身就是预览容器/预览视图的类，不再钩 Bubble/
        // Controller 等拿不到收预览方法的对象，也不沿对象链乱找。
        String[] classes = {
                base + "views.MiuiBubbleStackView",
                base + "views.MiuiBubbleMessageView",
                "com.android.wm.shell.bubbles.BubbleStackView",
                "com.android.wm.shell.bubbles.BubbleFlyoutView",
        };
        int hooked = 0;
        StringBuilder found = new StringBuilder();
        for (String cn : classes) {
            Class<?> c = find(cn, loader);
            if (c == null) continue;
            for (final Method m : c.getDeclaredMethods()) {
                String n = m.getName();
                boolean show = "animateInFlyoutForBubble".equals(n)
                        || "updateFlyoutMessage".equals(n);
                boolean hide = "hideFlyout".equals(n) || "animateFlyoutCollapsed".equals(n)
                        || "hideFlyoutImmediate".equals(n);
                boolean expand = "com.android.wm.shell.bubbles.BubbleStackView".equals(cn)
                        && "setExpanded".equals(n) && m.getParameterCount() == 1
                        && (m.getParameterTypes()[0] == boolean.class
                        || m.getParameterTypes()[0] == Boolean.class);
                if (!show && !hide && !expand) continue;
                // 同进程同类加载器重复进入(systemui+插件)只挂一次
                String key = System.identityHashCode(loader) + "|" + cn + "." + n + sigOf(m);
                if (!FLYOUT_HOOKED.add(key)) continue;
                try {
                    final boolean isShow = show;
                    final boolean isExpand = expand;
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                if (!isChannelOpen() || !isExpand) return;
                                // 12.0：展开前兜底恢复图标，防展开页受隐藏影响。
                                if (Boolean.TRUE.equals(param.args[0])) {
                                    restoreIcon(param.thisObject, cn + "." + n + "(true)");
                                }
                            } catch (Throwable t) { sErrors++; }
                        }
                        @Override protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                if (!isChannelOpen()) return;
                                if (isExpand) {
                                    // 12.0：关展开后同样排完全收回(与预览收去重)。
                                    if (Boolean.FALSE.equals(param.args[0])) {
                                        scheduleIconHide(param.thisObject, cn + "." + n + "(false)");
                                    }
                                } else if (isShow) scheduleHideFlyout(param.thisObject, cn + "." + n);
                                else {
                                    cancelHideFlyout();
                                    // 系统自己收预览后同样排完全收回(与主动收去重)。
                                    scheduleIconHide(param.thisObject, cn + "." + n);
                                    // 11.8 诊断：系统自己收预览后 500ms 也打一份
                                    // View 树(与咱们主动收的去重，不重复刷)。
                                    scheduleTreeDump("系统收起后500ms", cn + "." + n, 500, false);
                                }
                            } catch (Throwable t) { sErrors++; }
                        }
                    });
                    hooked++;
                    found.append(cn.substring(cn.lastIndexOf('.') + 1)).append('.').append(n).append(' ');
                } catch (Throwable t) {
                    FLYOUT_HOOKED.remove(key);
                    diag("预览收起 挂失败 " + cn + "." + n + " " + t.getMessage());
                }
            }
        }
        diag("预览收起 已挂方法数=" + hooked + " 命中=" + (found.length() == 0 ? "无" : found.toString().trim())
                + " loader=" + loader);
    }

    private static void cancelHideFlyout() {
        Runnable r = sFlyoutPending;
        sFlyoutPending = null;
        android.os.Handler h = flyoutMain();
        if (r != null && h != null) h.removeCallbacks(r);
    }

    private static void scheduleHideFlyout(final Object target, final String via) {
        if (target == null) return;
        // 新预览/新消息出现：先恢复完全收回的图标(新消息再冒)，并作废
        // 上一轮收回定时，防把新预览的图标藏走。
        restoreIcon(target, via);
        sFlyoutGen++;
        cancelIconHide();
        cancelHideFlyout();
        Runnable run = new Runnable() {
            @Override public void run() {
                try {
                    if (isBubbleExpanded(target)) {
                        diag("预览收起 展开中顺延 via=" + via);
                        android.os.Handler h = flyoutMain();
                        if (h != null) { sFlyoutPending = this; h.postDelayed(this, 1000); }
                        else sFlyoutPending = null;
                        return;
                    }
                    sFlyoutPending = null;
                    String how = invokeHideFlyout(target);
                    diag("预览收起 3秒主动收 via=" + via + " 结果=" + how);
                    // flyout 收起后 500ms 确认 GONE 再完全收回图标
                    // (hook 的 hide 分支也会排，scheduleIconHide 去重)。
                    scheduleIconHide(target, via);
                    // 11.8 诊断：主动收后 500ms 打 View 树，看方框还剩哪层。
                    scheduleTreeDump("主动收后500ms", via, 500, false);
                } catch (Throwable t) {
                    diag("预览收起 异常 via=" + via + " " + t);
                }
            }
        };
        android.os.Handler h = flyoutMain();
        if (h == null) {
            diag("预览收起 主Looper未就绪跳过 via=" + via);
            return;
        }
        sFlyoutPending = run;
        h.postDelayed(run, 3000);
        // 11.8 诊断：预览出现后 300ms(等布局)打一份 View 树，与收起后对照。
        scheduleTreeDump("预览出现", via, 300, true);
    }

    /** 展开判定：准确对象自身，或其直接父视图(Stack)；查不到算未展开。 */
    private static boolean isBubbleExpanded(Object target) {
        if (expandedOf(target)) return true;
        if (target instanceof View) {
            android.view.ViewParent parent = ((View) target).getParent();
            if (parent != null && expandedOf(parent)) return true;
        }
        return false;
    }

    private static boolean expandedOf(Object o) {
        if (o == null) return false;
        for (String mn : new String[]{"isExpanded", "getExpanded"}) {
            try {
                Object r = o.getClass().getMethod(mn).invoke(o);
                if (r instanceof Boolean) return (Boolean) r;
            } catch (Throwable ignored) {}
        }
        for (String fn : new String[]{"mExpanded", "mIsExpanded", "expanded", "isExpanded"}) {
            Field f = field(o.getClass(), fn);
            if (f == null) continue;
            try {
                Object v = f.get(o);
                if (v instanceof Boolean) return (Boolean) v;
            } catch (Throwable ignored) {}
        }
        return false;
    }

    /** 立即收起，不走动画：准确对象上先 hideFlyoutImmediate(Stack)，
     * 再 hideFlyout(Message/Flyout)；都不行时只看一层已知字段
     * mFlyout/mMessageView 调其 hideFlyout，最后可见预览视图 GONE 兜底。
     * 永不调 animateFlyoutCollapsed(11.6 真机文字收框不收)。 */
    private static String invokeHideFlyout(Object target) {
        String visBefore = visibilityOf(target);
        String lastFail = null;
        for (String name : new String[]{"hideFlyoutImmediate", "hideFlyout"}) {
            String r = tryImmediateHide(target, name);
            if (r != null && !r.contains("失败")) return r + " vis=" + visBefore + "->" + visibilityOf(target);
            if (r != null) lastFail = r;
        }
        Object flyout = fieldVal(target, "mFlyout", "mMessageView", "messageView");
        if (flyout != null && flyout != target) {
            String fVis = visibilityOf(flyout);
            for (String name : new String[]{"hideFlyout", "hideFlyoutImmediate"}) {
                String r = tryImmediateHide(flyout, name);
                if (r != null && !r.contains("失败"))
                    return r + " vis=" + fVis + "->" + visibilityOf(flyout);
                if (r != null) lastFail = r;
            }
            if (flyout instanceof View && ((View) flyout).getVisibility() == View.VISIBLE) {
                try {
                    ((View) flyout).setVisibility(View.GONE);
                    return flyout.getClass().getSimpleName() + ".setVisibility(GONE兜底) vis="
                            + fVis + "->" + visibilityOf(flyout);
                } catch (Throwable t) { lastFail = "GONE失败:" + t; }
            }
        }
        if (target instanceof View && ((View) target).getVisibility() == View.VISIBLE
                && (target.getClass().getSimpleName().contains("Flyout")
                || target.getClass().getSimpleName().contains("MessageView"))) {
            try {
                ((View) target).setVisibility(View.GONE);
                return target.getClass().getSimpleName() + ".setVisibility(GONE兜底) vis="
                        + visBefore + "->" + visibilityOf(target);
            } catch (Throwable t) { lastFail = "GONE失败:" + t; }
        }
        return lastFail != null ? lastFail : "无立即收预览方法 vis=" + visBefore;
    }

    /** 只调无参立即收起方法；不存在返回 null，失败返回带"失败"的结果。 */
    private static String tryImmediateHide(Object o, String name) {
        for (Class<?> cur = o.getClass(); cur != null; cur = cur.getSuperclass()) {
            for (Method m : cur.getDeclaredMethods()) {
                if (!name.equals(m.getName()) || m.getParameterCount() != 0) continue;
                try {
                    m.setAccessible(true);
                    m.invoke(o);
                    return cur.getSimpleName() + "." + name + "()";
                } catch (Throwable t) {
                    Throwable cause = t instanceof java.lang.reflect.InvocationTargetException
                            && ((java.lang.reflect.InvocationTargetException) t).getTargetException() != null
                            ? ((java.lang.reflect.InvocationTargetException) t).getTargetException() : t;
                    return cur.getSimpleName() + "." + name + "失败:" + cause;
                }
            }
        }
        return null;
    }

    private static String visibilityOf(Object o) {
        if (!(o instanceof View)) return "非View";
        int v = ((View) o).getVisibility();
        return v == View.VISIBLE ? "VISIBLE" : v == View.INVISIBLE ? "INVISIBLE" : "GONE";
    }

    // ---------- 12.0 图标完全收回：容器移出屏外+alpha=0，新消息恢复 ----------
    private static void iconLog(String msg) {
        try { android.util.Log.e("TGB_STASH", msg); } catch (Throwable ignored) {}
        diag("预览收起 完全收回 " + msg);
    }

    private static void cancelIconHide() {
        Runnable r = sIconHidePending;
        sIconHidePending = null;
        android.os.Handler h = flyoutMain();
        if (r != null && h != null) h.removeCallbacks(r);
    }

    /** 新消息/展开时恢复被咱们完全收回的图标；没藏过则什么都不做，
     *  不扰动系统自己对容器可见性的管理。 */
    private static void restoreIcon(Object target, String via) {
        if (!sIconHiddenByUs || target == null) return;
        try {
            Object stack = resolveBubbleStack(target);
            Object container = stack == null ? null : fieldVal(stack, "mBubbleContainer");
            if (!(container instanceof View)) {
                iconLog("restore失败 找不到容器 via=" + via);
                return;
            }
            View c = (View) container;
            c.animate().cancel();
            c.setAlpha(1f);
            c.setTranslationX(0f);
            if (c.getVisibility() != View.VISIBLE) c.setVisibility(View.VISIBLE);
            sIconHiddenByUs = false;
            iconLog("restore via=" + via + " containerAlpha=1 containerTx=0 vis="
                    + visibilityOf(c));
        } catch (Throwable t) {
            iconLog("restore异常 via=" + via + " " + t);
        }
    }

    /** flyout 收起/关展开后 500ms 排完全收回；重复排只留最后一个，
     *  新预览出现(sFlyoutGen 变)作废，展开/拖拽中不执行。 */
    private static void scheduleIconHide(final Object target, final String via) {
        if (target == null) return;
        cancelIconHide();
        final long gen = sFlyoutGen;
        Runnable run = new Runnable() {
            int tries = 0;
            @Override public void run() {
                try {
                    if (gen != sFlyoutGen) {
                        iconLog("skip 新预览已出现 via=" + via);
                        sIconHidePending = null;
                        return;
                    }
                    String r = tryIconHide(target, via);
                    if ("retry".equals(r) && tries < 4) {
                        tries++;
                        android.os.Handler h = flyoutMain();
                        if (h != null) { sIconHidePending = this; h.postDelayed(this, 500); return; }
                    }
                    sIconHidePending = null;
                } catch (Throwable t) {
                    sIconHidePending = null;
                    iconLog("failed via=" + via + " " + t);
                }
            }
        };
        android.os.Handler h = flyoutMain();
        if (h == null) { iconLog("skip 主Looper未就绪 via=" + via); return; }
        sIconHidePending = run;
        h.postDelayed(run, 500);
    }

    private static boolean boolField(Object o, String name) {
        Field f = field(o.getClass(), name);
        if (f == null) return false;
        try {
            Object v = f.get(o);
            return v instanceof Boolean && (Boolean) v;
        } catch (Throwable t) { return false; }
    }

    private static Boolean stackOnLeft(Object stack) {
        Object ctrl = fieldVal(stack, "mStackAnimationController");
        if (ctrl != null) {
            try {
                Object r = ctrl.getClass().getMethod("isStackOnLeftSide").invoke(ctrl);
                if (r instanceof Boolean) return (Boolean) r;
            } catch (Throwable ignored) {}
        }
        Field f = field(stack.getClass(), "mStackOnLeftOrWillBe");
        if (f != null) {
            try {
                Object v = f.get(stack);
                if (v instanceof Boolean) return (Boolean) v;
            } catch (Throwable ignored) {}
        }
        return null;
    }

    /** 返回 "retry" 表示 flyout 还没 GONE/拖拽中，稍后再试。 */
    private static String tryIconHide(Object target, String via) {
        Object stack = resolveBubbleStack(target);
        if (stack == null) {
            iconLog("skip 找不到BubbleStackView target=" + target.getClass().getName()
                    + " via=" + via);
            return "skip";
        }
        Object flyout = fieldVal(stack, "mFlyout");
        if (flyout == null && target instanceof View
                && target.getClass().getSimpleName().contains("Flyout")) flyout = target;
        String flyoutVis = visibilityOf(flyout);
        Object container = fieldVal(stack, "mBubbleContainer");
        float txBefore = container instanceof View ? ((View) container).getTranslationX() : Float.NaN;
        float alphaBefore = container instanceof View ? ((View) container).getAlpha() : Float.NaN;
        boolean expanded = isBubbleExpanded(stack) || isBubbleExpanded(target);
        boolean dragging = boolField(stack, "mIsDraggingStack");
        boolean animating = boolField(stack, "mIsExpansionAnimating");
        Boolean left = stackOnLeft(stack);
        iconLog("check via=" + via
                + " stack=" + stack.getClass().getName() + "@"
                + Integer.toHexString(System.identityHashCode(stack))
                + " flyout=" + (flyout == null ? "null" : flyout.getClass().getSimpleName())
                + " flyoutVis=" + flyoutVis
                + " expanded=" + expanded + " dragging=" + dragging
                + " expansionAnimating=" + animating
                + " containerTxBefore=" + txBefore + " containerAlphaBefore=" + alphaBefore
                + " " + stackStateDesc(stack));
        if (expanded) { iconLog("skip 已展开 via=" + via); return "skip"; }
        if (flyout instanceof View && ((View) flyout).getVisibility() != View.GONE) {
            iconLog("retry flyout未GONE vis=" + flyoutVis + " via=" + via);
            return "retry";
        }
        if (dragging || animating) {
            iconLog("retry 拖拽/展开动画中 via=" + via);
            return "retry";
        }
        if (!(container instanceof View)) {
            iconLog("skip mBubbleContainer非View via=" + via);
            return "skip";
        }
        View c = (View) container;
        // 完全收回：整体移出屏外(|tx|=320 > 图标158+两侧padding)且
        // alpha=0，视觉与触摸区都消失；不设 GONE，容器保持 VISIBLE，
        // 系统气泡状态机与新消息钩子触发不受影响，恢复时 tx/alpha 复位。
        float targetTx = Boolean.FALSE.equals(left) ? 320f : -320f;
        c.animate().cancel();
        c.setTranslationX(targetTx);
        c.setAlpha(0f);
        sIconHiddenByUs = true;
        iconLog("executed via=" + via + " containerTx " + txBefore + "->" + c.getTranslationX()
                + " containerAlpha " + alphaBefore + "->" + c.getAlpha()
                + " vis=" + visibilityOf(c) + " stackOnLeft=" + left);
        android.os.Handler h = flyoutMain();
        if (h != null) {
            h.postDelayed(() -> iconLog("after800ms containerTx=" + c.getTranslationX()
                    + " containerAlpha=" + c.getAlpha() + " hiddenByUs=" + sIconHiddenByUs
                    + " flyoutVis=" + visibilityOf(fieldVal(stack, "mFlyout"))
                    + " via=" + via), 800);
        }
        return "done";
    }

    /** 当前真实 BubbleStackView 实例：target 本身/父链带
     *  mAnimateStashedState 字段者优先；找不到再扫窗口根视图。 */
    private static Object resolveBubbleStack(Object target) {
        Object cur = target;
        for (int i = 0; cur != null && i < 12; i++) {
            if (field(cur.getClass(), "mAnimateStashedState") != null) return cur;
            cur = cur instanceof View ? ((View) cur).getParent() : null;
        }
        Object viaField = fieldVal(target, "mStackView", "mBubbleStackView", "mStack");
        if (viaField != null && field(viaField.getClass(), "mAnimateStashedState") != null) {
            return viaField;
        }
        try {
            Class<?> clazz = Class.forName("android.view.WindowManagerGlobal");
            Method getInstance = clazz.getDeclaredMethod("getInstance");
            getInstance.setAccessible(true);
            Object global = getInstance.invoke(null);
            Field viewsField = clazz.getDeclaredField("mViews");
            viewsField.setAccessible(true);
            List<?> views = new java.util.ArrayList<>((List<?>) viewsField.get(global));
            for (Object v : views) {
                if (v != null && field(v.getClass(), "mAnimateStashedState") != null) return v;
            }
        } catch (Throwable t) {
            iconLog("扫窗口找Stack失败 " + t);
        }
        return null;
    }

    /** 守卫相关状态快照：boolean 字段名含 drag/expand/stash 者 +
     *  控制器 isStackOnLeftSide(查不到标 ?，不编)。 */
    private static String stackStateDesc(Object stack) {
        StringBuilder sb = new StringBuilder();
        try {
            for (Class<?> cur = stack.getClass(); cur != null; cur = cur.getSuperclass()) {
                for (Field f : cur.getDeclaredFields()) {
                    String n = f.getName().toLowerCase();
                    if (f.getType() != boolean.class) continue;
                    if (!n.contains("drag") && !n.contains("expand") && !n.contains("stash")) continue;
                    try {
                        f.setAccessible(true);
                        sb.append(f.getName()).append('=').append(f.get(stack)).append(' ');
                    } catch (Throwable ignored) {}
                }
            }
        } catch (Throwable ignored) {}
        Object ctrl = fieldVal(stack, "mStackAnimationController");
        String left = "?";
        if (ctrl != null) {
            try {
                Object r = ctrl.getClass().getMethod("isStackOnLeftSide").invoke(ctrl);
                left = String.valueOf(r);
            } catch (Throwable ignored) {}
        }
        return "state[" + sb.toString().trim() + "] stackOnLeft=" + left;
    }

    // ---------- 11.8 诊断：SystemUI 内打印气泡 View 树(TGB_TREE) ----------
    // 11.7 真机：hideFlyoutImmediate 成功、预览文字收、白色方框(222x222
    // 触摸区)仍常驻。方框归属未定(AOSP 图标栈 vs Miui 消息视图残留)，
    // 本版只加诊断不改收起逻辑：预览出现、收起后 500ms 各打一份
    // WindowManagerGlobal 窗口的 View 树到 logcat tag=TGB_TREE，
    // 两份对照定准白色方底由哪个类绘制。只展开气泡相关窗口(标题/根/
    // 子孙类名含 bubble)，其余窗口只打一行摘要，防状态栏/下拉树刷爆
    // logcat。同类打印 2 秒内去重(updateFlyoutMessage 连发不重复打)。
    // 全部主线程执行、逐 View 容错，打印失败不影响任何功能。
    private static volatile long sTreeDumpShowAt = 0;
    private static volatile long sTreeDumpHideAt = 0;

    private static void scheduleTreeDump(final String label, final String via,
                                         long delayMs, final boolean isShow) {
        try {
            long now = System.currentTimeMillis();
            if (isShow) {
                if (now - sTreeDumpShowAt < 2000) return;
                sTreeDumpShowAt = now;
            } else {
                if (now - sTreeDumpHideAt < 2000) return;
                sTreeDumpHideAt = now;
            }
            android.os.Handler h = flyoutMain();
            if (h == null) return;
            h.postDelayed(() -> dumpBubbleWindows(label, via), delayMs);
        } catch (Throwable ignored) {}
    }

    private static void dumpBubbleWindows(String label, String via) {
        int windows = 0, dumped = 0, nodes = 0;
        try {
            Class<?> clazz = Class.forName("android.view.WindowManagerGlobal");
            Method getInstance = clazz.getDeclaredMethod("getInstance");
            getInstance.setAccessible(true);
            Object global = getInstance.invoke(null);
            Field viewsField = clazz.getDeclaredField("mViews");
            Field paramsField = clazz.getDeclaredField("mParams");
            viewsField.setAccessible(true);
            paramsField.setAccessible(true);
            List<?> views = new java.util.ArrayList<>((List<?>) viewsField.get(global));
            List<?> params = new java.util.ArrayList<>((List<?>) paramsField.get(global));
            windows = views.size();
            android.util.Log.e("TGB_TREE", "==== BEGIN " + label + " via=" + via
                    + " pkg=" + sDiagPkg + " windows=" + windows
                    + " t=" + System.currentTimeMillis() + " ====");
            for (int i = 0; i < views.size(); i++) {
                if (!(views.get(i) instanceof View)) continue;
                View root = (View) views.get(i);
                WindowManager.LayoutParams lp = i < params.size()
                        && params.get(i) instanceof WindowManager.LayoutParams
                        ? (WindowManager.LayoutParams) params.get(i) : null;
                String title = lp == null ? "unknown" : String.valueOf(lp.getTitle());
                int type = lp == null ? -1 : lp.type;
                boolean bubbleWin = title.toLowerCase().contains("bubble")
                        || root.getClass().getName().toLowerCase().contains("bubble")
                        || hasBubbleDescendant(root, 0);
                android.util.Log.e("TGB_TREE", "WINDOW[" + i + "] title=" + title
                        + " type=" + type + " root=" + root.getClass().getName()
                        + " vis=" + visibilityOf(root)
                        + " size=" + root.getWidth() + "x" + root.getHeight()
                        + (bubbleWin ? " <<气泡窗展开" : ""));
                if (bubbleWin) {
                    dumped++;
                    nodes += dumpViewTree(root, 0, new int[]{0});
                }
            }
            android.util.Log.e("TGB_TREE", "==== END " + label + " 气泡窗=" + dumped
                    + " 节点=" + nodes + " ====");
            diag("预览收起 View树已打印 " + label + " 气泡窗=" + dumped + " 节点=" + nodes
                    + " (logcat tag=TGB_TREE)");
        } catch (Throwable t) {
            try { android.util.Log.e("TGB_TREE", "dump failed " + label, t); }
            catch (Throwable ignored) {}
            diag("预览收起 View树打印失败 " + label + " " + t);
        }
    }

    private static boolean hasBubbleDescendant(View view, int depth) {
        if (view == null || depth > 25) return false;
        if (view.getClass().getName().toLowerCase().contains("bubble")) return true;
        if (view instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) view;
            for (int i = 0; i < g.getChildCount(); i++) {
                if (hasBubbleDescendant(g.getChildAt(i), depth + 1)) return true;
            }
        }
        return false;
    }

    /** 递归打印一棵树，返回节点数；单窗上限 400 节点防刷爆。 */
    private static int dumpViewTree(View view, int depth, int[] count) {
        if (view == null || depth > 25 || count[0] >= 400) return 0;
        count[0]++;
        int total = 1;
        try {
            StringBuilder indent = new StringBuilder();
            for (int i = 0; i < depth; i++) indent.append("  ");
            int[] location = new int[2];
            view.getLocationOnScreen(location);
            Rect rect = new Rect();
            boolean visibleRect = view.getGlobalVisibleRect(rect);
            String idName = "";
            try {
                if (view.getId() != View.NO_ID) {
                    idName = " id=" + view.getResources().getResourceEntryName(view.getId());
                }
            } catch (Throwable ignored) {}
            android.util.Log.e("TGB_TREE",
                    indent + view.getClass().getName() + idName
                    + " vis=" + visibilityOf(view)
                    + " shown=" + view.isShown()
                    + " alpha=" + view.getAlpha()
                    + " size=" + view.getWidth() + "x" + view.getHeight()
                    + " measured=" + view.getMeasuredWidth() + "x" + view.getMeasuredHeight()
                    + " pos=" + location[0] + "," + location[1]
                    + " bounds=" + rect + " visibleRect=" + visibleRect
                    + " translation=" + view.getTranslationX() + "," + view.getTranslationY()
                    + " scale=" + view.getScaleX() + "," + view.getScaleY()
                    + " bg=" + drawableDesc(view.getBackground())
                    + " fg=" + drawableDesc(view.getForeground()));
        } catch (Throwable t) {
            try { android.util.Log.e("TGB_TREE", "view error depth=" + depth, t); }
            catch (Throwable ignored) {}
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                total += dumpViewTree(group.getChildAt(i), depth + 1, count);
                if (count[0] >= 400) {
                    android.util.Log.e("TGB_TREE", "  ...(节点超400截断)");
                    break;
                }
            }
        }
        return total;
    }

    private static String drawableDesc(Drawable d) {
        if (d == null) return "null";
        String s = d.getClass().getName();
        if (d instanceof ColorDrawable) {
            s += "#" + Integer.toHexString(((ColorDrawable) d).getColor());
        }
        return s;
    }

    // ---------- 8.2 状态栏图标过滤：微信原图标与气泡图标不进状态栏 ----------
    // 只过滤状态栏图标区，通知本身/气泡/横幅改判/shelf/AOD 不动。
    private static final String[] STATUS_ICON_PKGS = {"com.tencent.mm", SELF};

    private static boolean isStatusIconPkg(String pkg) {
        if (pkg == null) return false;
        for (String p : STATUS_ICON_PKGS) if (p.equals(pkg)) return true;
        return false;
    }

    /** 条目包名：NotificationEntry/GroupEntry/ListEntry 多路反射容错 */
    private static String entryPkg(Object entry) {
        if (entry == null) return null;
        String pkg = pkgOf(entry);
        if (pkg != null && pkg.contains(".")) return pkg;
        for (String mn : new String[]{"getRepresentativeEntry", "getEntry"}) {
            try {
                Object r = entry.getClass().getMethod(mn).invoke(entry);
                if (r != null && r != entry) {
                    pkg = entryPkg(r);
                    if (pkg != null) return pkg;
                }
            } catch (Throwable ignored) {}
        }
        for (String fn : new String[]{"mRepresentativeEntry", "representativeEntry", "mEntry", "entry"}) {
            Field f = field(entry.getClass(), fn);
            if (f == null) continue;
            try {
                Object v = f.get(entry);
                if (v != null && v != entry) {
                    pkg = entryPkg(v);
                    if (pkg != null) return pkg;
                }
            } catch (Throwable ignored) {}
        }
        // GroupEntry 子条目全是目标包才算目标（混合组不误杀）
        try {
            Object kids = entry.getClass().getMethod("getChildren").invoke(entry);
            if (kids instanceof java.util.List) {
                java.util.List<?> list = (java.util.List<?>) kids;
                if (!list.isEmpty()) {
                    String first = null;
                    for (Object k : list) {
                        String kp = entryPkg(k);
                        if (kp == null) return null;
                        if (first == null) first = kp;
                        else if (!first.equals(kp)) return null;
                    }
                    return first;
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static java.util.List<Object> filterStatusEntries(java.util.List<?> in, String via) {
        java.util.List<Object> out = new java.util.ArrayList<>(in.size());
        for (Object e : in) {
            String pkg = entryPkg(e);
            if (isStatusIconPkg(pkg)) {
                diag("改判 状态栏图标 " + pkg + " " + via + " -> 隐藏");
            } else {
                out.add(e);
            }
        }
        return out;
    }

    private static Object fieldVal(Object obj, String... names) {
        for (String n : names) {
            Field f = field(obj.getClass(), n);
            if (f == null) continue;
            try {
                Object v = f.get(obj);
                if (v != null) return v;
            } catch (Throwable ignored) {}
        }
        return null;
    }

    private static void hookStatusBarIcons(ClassLoader loader) {
        String[] controllers = {
                "com.android.systemui.statusbar.phone.NotificationIconAreaController",
                "com.android.systemui.statusbar.phone.MiuiNotificationIconAreaController",
                "com.miui.systemui.statusbar.phone.NotificationIconAreaController",
                "com.android.systemui.statusbar.phone.StatusBarIconController",
                "com.android.systemui.statusbar.policy.StatusBarIconController",
        };
        int hooked = 0;
        StringBuilder found = new StringBuilder();
        for (String cn : controllers) {
            Class<?> c = find(cn, loader);
            if (c == null) continue;
            found.append(cn.substring(cn.lastIndexOf('.') + 1)).append(' ');
            boolean hasLayout = false, hasStatus = false;
            for (Method m : c.getDeclaredMethods()) {
                if ("updateIconsForLayout".equals(m.getName())) hasLayout = true;
                if ("updateStatusBarIcons".equals(m.getName()) && m.getParameterCount() == 0) hasStatus = true;
            }
            for (final Method m : c.getDeclaredMethods()) {
                String n = m.getName();
                try {
                    if ("updateIconsForLayout".equals(n)) {
                        // 主路：仅状态栏 hostLayout 时临时把条目表换成过滤版，shelf/AOD 不受影响
                        XposedBridge.hookMethod(m, new XC_MethodHook() {
                            private Object saved;
                            private Field savedField;
                            @Override protected void beforeHookedMethod(MethodHookParam param) {
                                try {
                                    if (!isChannelOpen()) return;
                                    Object host = null;
                                    for (Object a : param.args) if (a instanceof ViewGroup) { host = a; break; }
                                    Object statusHost = fieldVal(param.thisObject,
                                            "mNotificationIcons", "mStatusBarIcons", "notificationIcons");
                                    if (host == null || statusHost == null || host != statusHost) return;
                                    for (String fn : new String[]{"mNotificationEntries", "mEntries", "notificationEntries"}) {
                                        Field f = field(param.thisObject.getClass(), fn);
                                        if (f == null) continue;
                                        Object v = f.get(param.thisObject);
                                        if (v instanceof java.util.List) {
                                            saved = v; savedField = f;
                                            f.set(param.thisObject, filterStatusEntries(
                                                    (java.util.List<?>) v, "updateIconsForLayout"));
                                            return;
                                        }
                                    }
                                } catch (Throwable t) { sErrors++; }
                            }
                            @Override protected void afterHookedMethod(MethodHookParam param) {
                                try {
                                    if (savedField != null) savedField.set(param.thisObject, saved);
                                } catch (Throwable ignored) {}
                                saved = null; savedField = null;
                            }
                        });
                        hooked++;
                    } else if ("updateStatusBarIcons".equals(n) && m.getParameterCount() == 0 && !hasLayout) {
                        // 次路：无 layout 方法时，更新后把状态栏容器里目标图标 GONE
                        XposedBridge.hookMethod(m, new XC_MethodHook() {
                            @Override protected void afterHookedMethod(MethodHookParam param) {
                                try {
                                    if (!isChannelOpen()) return;
                                    Object host = fieldVal(param.thisObject,
                                            "mNotificationIcons", "mStatusBarIcons", "notificationIcons");
                                    if (host instanceof ViewGroup) hideStatusIconChildren((ViewGroup) host, n);
                                } catch (Throwable t) { sErrors++; }
                            }
                        });
                        hooked++;
                    } else if ("updateNotificationIcons".equals(n) && !hasLayout && !hasStatus
                            && m.getParameterCount() == 1
                            && java.util.List.class.isAssignableFrom(m.getParameterTypes()[0])) {
                        // 末路：只有总入口时过滤入参（shelf/AOD 图标会一并少，日志标明）
                        XposedBridge.hookMethod(m, new XC_MethodHook() {
                            @Override protected void beforeHookedMethod(MethodHookParam param) {
                                try {
                                    if (!isChannelOpen()) return;
                                    if (param.args[0] instanceof java.util.List) {
                                        param.args[0] = filterStatusEntries(
                                                (java.util.List<?>) param.args[0], "updateNotificationIcons(总入口)");
                                    }
                                } catch (Throwable t) { sErrors++; }
                            }
                        });
                        hooked++;
                    }
                } catch (Throwable t) {
                    diag("状态栏图标过滤 挂失败 " + cn + "." + n + " " + t.getMessage());
                }
            }
        }
        // 容器兜底：图标被加进状态栏容器时按 id 名严格判定后隐藏（shelf/AOD 容器不碰）
        for (String cn : new String[]{
                "com.android.systemui.statusbar.phone.NotificationIconContainer",
                "com.android.systemui.statusbar.phone.IconMerger"}) {
            Class<?> c = find(cn, loader);
            if (c == null) continue;
            found.append(cn.substring(cn.lastIndexOf('.') + 1)).append(' ');
            for (final Method m : c.getDeclaredMethods()) {
                if (!"onViewAdded".equals(m.getName()) && !"addView".equals(m.getName())) continue;
                if (m.getParameterCount() == 0
                        || !View.class.isAssignableFrom(m.getParameterTypes()[0])) continue;
                try {
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                if (!isChannelOpen()) return;
                                if (!(param.thisObject instanceof ViewGroup)) return;
                                if (!isStatusBarIconContainer((ViewGroup) param.thisObject)) return;
                                if (param.args[0] instanceof View) {
                                    hideIfStatusIcon((View) param.args[0], "container");
                                }
                            } catch (Throwable t) { sErrors++; }
                        }
                    });
                    hooked++;
                } catch (Throwable ignored) {}
            }
        }
        diag("状态栏图标过滤 已挂方法数=" + hooked + " 命中类=" + (found.length() == 0 ? "无" : found.toString().trim()));
    }

    private static boolean isStatusBarIconContainer(ViewGroup vg) {
        try {
            int id = vg.getId();
            if (id == View.NO_ID) return false;
            String name = vg.getResources().getResourceEntryName(id).toLowerCase();
            if (name.contains("shelf") || name.contains("aod") || name.contains("center")
                    || name.contains("keyguard") || name.contains("lock")) return false;
            return name.contains("notificationicon") || name.contains("notification_icon")
                    || name.equals("notificationicons");
        } catch (Throwable t) { return false; }
    }

    private static void hideStatusIconChildren(ViewGroup host, String via) {
        for (int i = 0; i < host.getChildCount(); i++) hideIfStatusIcon(host.getChildAt(i), via);
    }

    private static void hideIfStatusIcon(View child, String via) {
        if (child == null) return;
        String pkg = null;
        // StatusBarIconView: getNotification() 或 mNotification 字段
        try {
            Object r = child.getClass().getMethod("getNotification").invoke(child);
            if (r instanceof StatusBarNotification) pkg = ((StatusBarNotification) r).getPackageName();
        } catch (Throwable ignored) {}
        if (pkg == null) {
            Object v = fieldVal(child, "mNotification", "mSbn", "sbn");
            if (v instanceof StatusBarNotification) pkg = ((StatusBarNotification) v).getPackageName();
        }
        if (isStatusIconPkg(pkg)) {
            child.setVisibility(View.GONE);
            diag("改判 状态栏图标 " + pkg + " " + via + " -> 隐藏");
        }
    }

    /**
     * 自家车载门禁绕过（不再依赖女娲石）：微信 8.0.79 各 build 门禁类
     * lt1.a(3182/3183) / os1.a(3200)，方法 c/d/b 返回 true 后微信自己生成
     * 带 key_username 的车载回复 PendingIntent，通知带 RemoteInput 回复动作，
     * 咱们监听侧照常抓。build 号未知，多候选逐个试，找不到记日志不崩。
     * RemoteInput helper z2.s1 只探活记日志，不钩（语义未实证，不乱改）。
     */
    private static final java.util.concurrent.atomic.AtomicBoolean sCarGateHitLogged =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    private static void hookWeChatCarGate(ClassLoader loader) {
        int hooked = 0;
        for (String cn : new String[]{"lt1.a", "os1.a"}) {
            Class<?> gate = find(cn, loader);
            if (gate == null) {
                diag("车载门禁 候选类未找到 " + cn);
                continue;
            }
            for (final Method m : gate.getDeclaredMethods()) {
                String n = m.getName();
                if (!"c".equals(n) && !"d".equals(n) && !"b".equals(n)) continue;
                if (m.getReturnType() != boolean.class && m.getReturnType() != Boolean.class) continue;
                try {
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            param.setResult(true);
                            if (sCarGateHitLogged.compareAndSet(false, true)) {
                                diag("车载门禁 命中 " + cn + "." + n + " -> true（自家钩子生效）");
                            }
                        }
                    });
                    hooked++;
                    diag("车载门禁 已挂 " + cn + "." + n + sigOf(m));
                } catch (Throwable t) {
                    diag("车载门禁 挂失败 " + cn + "." + n + " " + t.getMessage());
                }
            }
        }
        Class<?> helper = find("z2.s1", loader);
        diag("车载门禁 RemoteInput helper z2.s1 " + (helper != null ? "存在" : "未找到")
                + " 已挂方法数=" + hooked);
        if (hooked == 0) {
            diag("车载门禁 未挂上任何方法，微信 build 可能不匹配（候选 lt1.a/os1.a）");
        }
    }


    /**
     * 10.5 回复回执：车载回复接收器处理完后广播回本模块，发送侧以此为
     * 送达确认；无回执不记历史。只读 intent 内容，不改微信逻辑。
     */
    private static void hookWeChatReplyAck(ClassLoader loader) {
        Class<?> recv = find("com.tencent.mm.plugin.auto.service.MMAutoMessageReplyReceiver", loader);
        if (recv == null) {
            diag("回复回执 接收器类未找到，确认链不可用");
            return;
        }
        int hooked = 0;
        for (Method m : recv.getDeclaredMethods()) {
            if (!"onReceive".equals(m.getName()) || m.getParameterTypes().length != 2) continue;
            try {
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            android.content.Context ctx =
                                    (android.content.Context) param.args[0];
                            android.content.Intent in =
                                    (android.content.Intent) param.args[1];
                            String text = null;
                            android.os.Bundle results =
                                    android.app.RemoteInput.getResultsFromIntent(in);
                            if (results != null) {
                                for (String k : results.keySet()) {
                                    CharSequence v = results.getCharSequence(k);
                                    if (v != null) { text = v.toString(); break; }
                                }
                            }
                            android.content.Intent ack =
                                    new android.content.Intent(BubbleReplySender.ACTION_ACK);
                            ack.setPackage(SELF);
                            ack.putExtra(BubbleReplySender.EXTRA_TEXT, text);
                            ack.putExtra(BubbleReplySender.EXTRA_USERNAME,
                                    in.getStringExtra("key_username"));
                            ctx.sendBroadcast(ack);
                            diag("回复回执 已广播 user=" + in.getStringExtra("key_username"));
                        } catch (Throwable t) {
                            diag("回复回执 广播异常 " + t);
                        }
                    }
                });
                hooked++;
            } catch (Throwable t) {
                diag("回复回执 挂失败 " + t.getMessage());
            }
        }
        diag("回复回执 已挂 onReceive 方法数=" + hooked);
    }

    private static String sigOf(Method m) {
        StringBuilder sb = new StringBuilder("(");
        Class<?>[] ps = m.getParameterTypes();
        for (int i = 0; i < ps.length; i++) {
            if (i > 0) sb.append(',');
            sb.append(ps[i].getSimpleName());
        }
        return sb.append(")").append(m.getReturnType().getSimpleName()).toString();
    }

    private static void hookServerGates(ClassLoader loader) {
        Class<?> record = find("com.android.server.notification.NotificationRecord", loader);
        if (record != null) {
            for (Method m : record.getDeclaredMethods()) {
                String n = m.getName();
                if ("isBubble".equals(n)) hookBool(m, "isBubble", true);
                else if ("updateAllowBubble".equals(n) || "calculateAllowBubble".equals(n)) hookField(m);
            }
        }
        Class<?> mgr = find("com.android.server.wm.BubbleManagerService", loader);
        if (mgr != null) {
            for (Method m : mgr.getDeclaredMethods()) {
                if (m.getName().toLowerCase().startsWith("canbubble")) hookBool(m, "canBubble", true);
            }
        }
    }

    private static void hookSettings() {
        for (String cn : new String[]{"android.provider.Settings$Secure", "android.provider.Settings$Global"}) {
            try {
                Class<?> c = Class.forName(cn);
                for (final Method m : c.getDeclaredMethods()) {
                    if (!"getInt".equals(m.getName()) && !"getBoolean".equals(m.getName())) continue;
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                if (!isChannelOpen() || sErrors > 5) return;
                                if (param.args.length < 2 || !(param.args[1] instanceof String)) return;
                                if (!((String) param.args[1]).toLowerCase().contains("bubble")) return;
                                param.setResult("getBoolean".equals(m.getName()) ? true : 1);
                            } catch (Throwable t) { sErrors++; }
                        }
                    });
                }
            } catch (Throwable t) { sErrors++; }
        }
    }

    private static void hookBool(final Method m, final String tag, final boolean allowOpen) {
        if (m.getReturnType() != boolean.class && m.getReturnType() != Boolean.class) return;
        try {
            XposedBridge.hookMethod(m, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        if (!isChannelOpen() || sErrors > 5) return;
                        if (!(param.result instanceof Boolean)) return;
                                if (Boolean.valueOf(allowOpen).equals(param.result)) return;
                        String pkg = pkgOf(param.args);
                        if (pkg == null) pkg = pkgOf(param.thisObject);
                        if (pkg == null) return;
                        boolean hit = allowOpen ? isBubbleAllowed(pkg) : isWatched(pkg);
                        if (hit) {
                            param.setResult(allowOpen);
                            diag("改判 " + tag + " " + pkg + " " + m.getName() + " -> " + allowOpen);
                        }
                    } catch (Throwable t) { sErrors++; }
                }
            });
        } catch (Throwable t) {
            sErrors++;
            log("挂闸失败 " + tag + "." + m.getName() + " " + t.getMessage());
        }
    }

    private static void hookField(final Method m) {
        try {
            XposedBridge.hookMethod(m, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        if (!isChannelOpen() || sErrors > 5) return;
                        String pkg = pkgOf(param.thisObject);
                        if (pkg == null || !isBubbleAllowed(pkg)) return;
                        Field f = field(param.thisObject.getClass(), "mAllowBubble");
                        if (f != null) f.setBoolean(param.thisObject, true);
                    } catch (Throwable t) { sErrors++; }
                }
            });
        } catch (Throwable t) {
            sErrors++;
            log("挂闸失败 " + m.getName() + " " + t.getMessage());
        }
    }

    private static String pkgOf(Object obj) {
        if (obj == null) return null;
        if (obj instanceof String) return (String) obj;
        if (obj instanceof StatusBarNotification) return ((StatusBarNotification) obj).getPackageName();
        try {
            Object r = obj.getClass().getMethod("getPackageName").invoke(obj);
            if (r instanceof String) return (String) r;
        } catch (Throwable ignored) {}
        try {
            Object sbn = obj.getClass().getMethod("getSbn").invoke(obj);
            if (sbn instanceof StatusBarNotification) return ((StatusBarNotification) sbn).getPackageName();
        } catch (Throwable ignored) {}
        Field f = field(obj.getClass(), "pkg");
        if (f != null) {
            try {
                Object v = f.get(obj);
                if (v instanceof String) return (String) v;
            } catch (Throwable ignored) {}
        }
        for (String fn : new String[]{"sbn", "mSbn", "mStatusBarNotification"}) {
            Field sf = field(obj.getClass(), fn);
            if (sf == null) continue;
            try {
                Object v = sf.get(obj);
                if (v instanceof StatusBarNotification) return ((StatusBarNotification) v).getPackageName();
            } catch (Throwable ignored) {}
        }
        return null;
    }

    private static String pkgOf(Object[] args) {
        if (args == null) return null;
        for (Object a : args) {
            String p = pkgOf(a);
            if (p != null && p.contains(".")) return p;
        }
        return null;
    }

    private static Field field(Class<?> c, String name) {
        for (Class<?> cur = c; cur != null; cur = cur.getSuperclass()) {
            try {
                Field f = cur.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (Throwable ignored) {}
        }
        return null;
    }

    private static Class<?> find(String cn, ClassLoader loader) {
        try { return Class.forName(cn, false, loader); }
        catch (Throwable ignored) { return null; }
    }

    private static XSharedPreferences prefs() {
        try { return new XSharedPreferences(SELF, "tg_bubble_prefs"); }
        catch (Throwable ignored) { return null; }
    }

    private static boolean isChannelOpen() {
        XSharedPreferences sp = prefs();
        return sp != null && sp.getBoolean("enabled", true) && sp.getBoolean("bubble_channel", true);
    }

    private static boolean isReplyTarget(String pkg) {
        if (pkg == null || pkg.equals(SELF)) return false;
        XSharedPreferences sp = prefs();
        if (sp != null && !sp.getBoolean("enabled", true)) return false;
        String list = sp == null ? Prefs.DEFAULT_PACKAGES
                : sp.getString("packages", Prefs.DEFAULT_PACKAGES);
        if ("*".equals(list.trim())) {
            for (String[] r : Prefs.RECOMMENDED) if (r[1].equals(pkg)) return true;
            return false;
        }
        boolean hit = inList(list, pkg);
        if (!hit && sp == null) {
            for (String[] r : Prefs.RECOMMENDED) if (r[1].equals(pkg)) return true;
        }
        return hit;
    }

    private static boolean isBubbleAllowed(String pkg) {
        if (!isChannelOpen() || pkg == null) return false;
        if (SELF.equals(pkg)) return true;
        XSharedPreferences sp = prefs();
        return sp != null && inList(sp.getString("packages", Prefs.DEFAULT_PACKAGES), pkg);
    }

    private static boolean isWatched(String pkg) {
        XSharedPreferences sp = prefs();
        return sp != null && sp.getBoolean("enabled", true)
                && (SELF.equals(pkg) || inList(sp.getString("packages", Prefs.DEFAULT_PACKAGES), pkg));
    }

    private static boolean inList(String list, String pkg) {
        if (list == null || pkg == null) return false;
        if ("*".equals(list.trim())) return true;
        for (String p : list.split("[,;\\s]+")) if (p.equals(pkg)) return true;
        return false;
    }

    /** 同一关键词 30 秒内只记一次，避免 shouldBubbleUp 刷屏 */
    private static void log(String msg) {
        long now = System.currentTimeMillis();
        synchronized (sLogged) {
            Long last = sLogged.get(msg);
            if (last != null && now - last < 30000) return;
            sLogged.put(msg, now);
            if (sLogged.size() > 120) sLogged.clear();
        }
        try { XposedBridge.log(TAG + msg); } catch (Throwable ignored) {}
    }
}
