package com.tgbubble.app;

import android.content.Context;
import android.content.ComponentName;

import java.io.BufferedReader;
import java.io.InputStreamReader;

/**
 * Root 一键授权、强制重绑与诊断：
 * 解决 Android 13+ 侧载「受限设置」导致 enabled_notification_listeners 已写入、
 * 但系统始终不 bind NotificationListenerService 的问题。
 * 所有命令仅作用于本 App 自身包名及接管名单内的应用。
 */
public final class RootGrant {
    private RootGrant() {}

    private static String listenerCn(Context ctx) {
        return new ComponentName(ctx, BubbleNotificationListener.class).flattenToString();
    }

    public static String grantAll(Context ctx) {
        String pkg = ctx.getPackageName();
        String cn = listenerCn(ctx);
        String[] cmds = {
                // 先撤销再授予，强制触发 NMS 的 rebindServices，而不只是改 setting 字符串
                // 注意：绝不能 am force-stop 本包名，会直接杀掉当前 App 进程，表现为闪退
                "cmd notification disallow_listener " + cn,
                "cmd notification allow_listener " + cn,
                "pm grant " + pkg + " android.permission.POST_NOTIFICATIONS",
                "cmd appops set " + pkg + " RUN_IN_BACKGROUND allow",
                "cmd appops set " + pkg + " AUTO_START allow",
                "cmd appops set " + pkg + " 10020 allow",
                "cmd appops set " + pkg + " 10021 allow",
                "dumpsys deviceidle whitelist +" + pkg
        };
        StringBuilder script = new StringBuilder();
        for (String c : cmds) script.append(c).append("; ");
        script.append("echo DONE");
        return run(script.toString());
    }

    /** 强制重绑通知监听服务：撤销 → 强停 → 重新授权 → 打印绑定状态 */
    public static String forceRebind(Context ctx) {
        String pkg = ctx.getPackageName();
        String cn = listenerCn(ctx);
        String script = "cmd notification disallow_listener " + cn + "; "
                + "cmd notification allow_listener " + cn + "; "
                + "echo ---ENABLED---; "
                + "settings get secure enabled_notification_listeners; "
                + "echo ---BOUND---; "
                + "dumpsys notification | grep -i -E 'bound|listener|tgbubble' | head -25";
        return run(script);
    }

    /** Root 打开 Android / HyperOS 原生气泡总开关，并给本模块气泡通知放行 */
    public static String openBubbleChannel(Context ctx) {
        String self = ctx.getPackageName();
        StringBuilder script = new StringBuilder();
        script.append("settings put secure notification_bubbles 1; ");
        script.append("settings put global notification_bubbles 1; ");
        script.append("settings put secure bubbles_enabled 1; ");
        script.append("cmd notification set_bubbles ").append(self).append(" 1; ");
        String list = Prefs.packages(ctx).trim();
        if (!"*".equals(list)) {
            for (String pkg : list.split("[,;\\s]+")) {
                if (!pkg.isEmpty()) script.append("cmd notification set_bubbles ").append(pkg).append(" 1; ");
            }
        }
        script.append("echo ---当前开关---; ");
        script.append("settings get secure notification_bubbles; ");
        script.append("settings get global notification_bubbles; echo DONE");
        return run(script.toString());
    }

    public static String run(String script) {
        Process p = null;
        try {
            p = new ProcessBuilder("su", "-c", script)
                    .redirectErrorStream(true).start();
            BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream()));
            StringBuilder out = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null && out.length() < 2500) {
                out.append(line).append('\n');
            }
            int code = p.waitFor();
            return code == 0
                    ? "Root 命令完成（退出码 0）\n" + out
                    : "Root 命令退出码 " + code + "\n" + out;
        } catch (Throwable t) {
            return "Root 不可用或授权被拒绝：" + t.getMessage();
        } finally {
            if (p != null) try { p.destroy(); } catch (Throwable ignored) {}
        }
    }
}
