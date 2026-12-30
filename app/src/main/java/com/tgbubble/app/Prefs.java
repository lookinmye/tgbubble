package com.tgbubble.app;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.File;

/** 全部配置保存在本机，不联网、不上传任何数据 */
public final class Prefs {
    public static final String LOG_TAG = "TGBubble";
    public static void appendDiag(android.content.Context c, String msg) {
        // 8.1：展开/渲染/回复诊断同步打 logcat，远程可直接抓
        try {
            if (msg != null && (msg.startsWith("展开页") || msg.startsWith("回复") || msg.startsWith("直发")
                    || msg.startsWith("气泡发布") || msg.startsWith("僵尸")
                    || msg.startsWith("撤原通知") || msg.startsWith("分组汇总")
                    || msg.startsWith("shortcut"))) {
                android.util.Log.i(LOG_TAG, msg);
            }
        } catch (Throwable ignored) {}
        try {
            android.content.SharedPreferences sp = c.getApplicationContext()
                    .getSharedPreferences(FILE, android.content.Context.MODE_PRIVATE);
            String old = sp.getString("diag_log", "");
            String time = new java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US)
                    .format(new java.util.Date());
            String next = (old.isEmpty() ? "" : old + "\n") + time + " " + msg;
            String[] lines = next.split("\n");
            if (lines.length > 400) {
                // 8.1：优先保留展开/渲染诊断，普通行先淘汰，防刷屏顶掉关键记录
                java.util.List<String> kept = new java.util.ArrayList<>();
                int drop = lines.length - 400;
                for (String ln : lines) {
                    boolean prio = ln.contains("展开页") || ln.contains("渲染诊断")
                            || ln.contains("回复 已") || ln.contains("僵尸");
                    if (drop > 0 && !prio) { drop--; continue; }
                    kept.add(ln);
                }
                while (kept.size() > 400) kept.remove(0);
                next = String.join("\n", kept);
            }
            sp.edit().putString("diag_log", next).apply();
        } catch (Throwable ignored) {}
    }
    public static String loadDiagLog(android.content.Context c) {
        try {
            String v = c.getApplicationContext()
                    .getSharedPreferences(FILE, android.content.Context.MODE_PRIVATE)
                    .getString("diag_log", "");
            return v == null || v.isEmpty() ? "暂无日志" : v;
        } catch (Throwable t) { return "暂无日志"; }
    }
    public static void clearDiagLog(android.content.Context c) {
        try { c.getApplicationContext()
                .getSharedPreferences(FILE, android.content.Context.MODE_PRIVATE)
                .edit().remove("diag_log").apply(); } catch (Throwable ignored) {}
    }
    public static void saveDiag(android.content.Context c, String msg) { appendDiag(c, msg); }

    // 11.3 系统界面状态栏：钩子报到/预览收起挂载/最近收起结果存 prefs，
    // 主界面直接看，不用翻日志；旧日志（11.2）也能解析兜底。
    public static void noteHookStatus(android.content.Context c, String msg) {
        if (msg == null) return;
        try {
            android.content.SharedPreferences sp = c.getApplicationContext()
                    .getSharedPreferences(FILE, android.content.Context.MODE_PRIVATE);
            android.content.SharedPreferences.Editor e = sp.edit();
            boolean dirty = false;
            if (msg.contains("[com.android.systemui]") && msg.contains("钩子已加载")) {
                e.putLong("sysui_hook_at", System.currentTimeMillis()); dirty = true;
            }
            if (msg.contains("预览收起 已挂方法数=")) {
                e.putString("flyout_hooked", msg.substring(msg.indexOf("预览收起")));
                e.putLong("sysui_hook_at", System.currentTimeMillis()); dirty = true;
            }
            if (msg.contains("预览收起 3秒主动收") || msg.contains("预览收起 展开中顺延")
                    || msg.contains("预览收起 异常")) {
                e.putString("flyout_last", msg.substring(msg.indexOf("预览收起")));
                e.putLong("flyout_last_at", System.currentTimeMillis()); dirty = true;
            }
            if (dirty) e.apply();
        } catch (Throwable ignored) {}
    }

    /** 状态栏文案：系统界面钩子/预览收起挂载/最近收起；没挂明示勾选重启。 */
    public static String systemUiStatus(android.content.Context c) {
        try {
            android.content.SharedPreferences sp = c.getApplicationContext()
                    .getSharedPreferences(FILE, android.content.Context.MODE_PRIVATE);
            long hookAt = sp.getLong("sysui_hook_at", 0);
            String hooked = sp.getString("flyout_hooked", "");
            String last = sp.getString("flyout_last", "");
            long lastAt = sp.getLong("flyout_last_at", 0);
            // 兜底解析已有诊断日志（装 11.3 前 11.2 的报到行也能认）
            if (hookAt == 0 || hooked.isEmpty() || last.isEmpty()) {
                String[] lines = loadDiagLog(c).split("\n");
                for (int i = lines.length - 1; i >= 0; i--) {
                    String ln = lines[i];
                    if (hookAt == 0 && ln.contains("[com.android.systemui]")
                            && ln.contains("钩子已加载")) hookAt = 1;
                    if (hooked.isEmpty() && ln.contains("预览收起 已挂方法数="))
                        hooked = ln.substring(ln.indexOf("预览收起"));
                    if (last.isEmpty() && (ln.contains("预览收起 3秒主动收")
                            || ln.contains("预览收起 展开中顺延")
                            || ln.contains("预览收起 异常")))
                        last = ln.substring(ln.indexOf("预览收起"));
                }
            }
            java.text.SimpleDateFormat fmt =
                    new java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.US);
            StringBuilder sb = new StringBuilder();
            if (hookAt == 0) {
                sb.append("系统界面钩子：未挂上 ✗（去 LSPosed 勾「系统界面」，再点下面「重启系统界面」或重启手机）\n");
            } else {
                sb.append("系统界面钩子：已挂上 ✓");
                if (hookAt > 1) sb.append("（").append(fmt.format(new java.util.Date(hookAt))).append(" 报到）");
                sb.append("\n");
            }
            sb.append("预览收起：").append(hooked.isEmpty()
                    ? "未报到（系统界面没挂上或还没重启系统界面）" : hooked).append("\n");
            sb.append("最近收起：").append(last.isEmpty() ? "暂无" : last);
            if (lastAt > 0) sb.append("（").append(fmt.format(new java.util.Date(lastAt))).append("）");
            return sb.toString();
        } catch (Throwable t) {
            return "系统界面钩子：状态读取失败";
        }
    }

    public static final String FILE = "tg_bubble_prefs";

    public static final String KEY_ENABLED = "enabled";
    public static final String KEY_PACKAGES = "packages";
    public static final String KEY_TAKE_OVER = "take_over";
    public static final String KEY_BUBBLE_CHANNEL = "bubble_channel";
    public static final String KEY_PREVIEW = "bubble_preview";
    public static final String KEY_RICH_VOICE = "rich_voice";
    public static final String KEY_RICH_EMOJI = "rich_emoji";
    public static final String KEY_RICH_MARKDOWN = "rich_markdown";

    /** 推荐接管的聊天应用：均未提供 Android 原生聊天气泡，适合用悬浮头像气泡补齐 */
    public static final String[][] RECOMMENDED = {
            {"微信", "com.tencent.mm"},
            {"QQ", "com.tencent.mobileqq"},
            {"企业微信", "com.tencent.wework"},
            {"钉钉", "com.alibaba.android.dingtalk"},
            {"飞书", "com.ss.android.lark"}
    };

    public static final String DEFAULT_PACKAGES = "com.tencent.mm,com.tencent.mobileqq,"
            + "com.tencent.wework,com.alibaba.android.dingtalk,com.ss.android.lark";

    private static SharedPreferences sp(Context c) {
        return c.getApplicationContext().getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    /** 让 SystemUI / system_server 中的 LSPosed Hook 能读到本模块配置（仅包名与开关） */
    public static void ensureReadable(Context c) {
        try {
            File home = c.getApplicationContext().getFilesDir().getParentFile();
            if (home != null) home.setReadable(true, false);
            File dir = new File(home, "shared_prefs");
            dir.setReadable(true, false);
            File f = new File(dir, FILE + ".xml");
            if (f.exists()) f.setReadable(true, false);
        } catch (Throwable ignored) {}
    }

    private static void save(Context c, SharedPreferences.Editor e) {
        e.apply();
        ensureReadable(c);
    }

    public static boolean enabled(Context c) {
        return sp(c).getBoolean(KEY_ENABLED, true);
    }

    public static void setEnabled(Context c, boolean v) {
        save(c, sp(c).edit().putBoolean(KEY_ENABLED, v));
    }

    public static String packages(Context c) {
        String s = sp(c).getString(KEY_PACKAGES, DEFAULT_PACKAGES);
        if (s == null || s.trim().isEmpty()) return DEFAULT_PACKAGES;
        return s;
    }

    public static void setPackages(Context c, String v) {
        save(c, sp(c).edit().putString(KEY_PACKAGES, v));
    }

    public static boolean isWatched(Context c, String pkg) {
        if (pkg == null) return false;
        if (pkg.equals(c.getPackageName())) return false;
        String list = packages(c);
        if (list.trim().equals("*")) return true;
        for (String p : list.split("[,;\\s]+")) {
            if (p.equals(pkg)) return true;
        }
        return false;
    }

    /** 接管气泡后撤掉系统原通知，避免双弹 */
    public static boolean takeOver(Context c) {
        return sp(c).getBoolean(KEY_TAKE_OVER, true);
    }

    public static void setTakeOver(Context c, boolean v) {
        save(c, sp(c).edit().putBoolean(KEY_TAKE_OVER, v));
    }

    /** LSPosed 双进程通道默认开启，负责放开 HyperOS 原生气泡的白名单与 mAllowBubble */
    public static boolean bubbleChannel(Context c) {
        return sp(c).getBoolean(KEY_BUBBLE_CHANNEL, true);
    }

    public static void setBubbleChannel(Context c, boolean v) {
        save(c, sp(c).edit().putBoolean(KEY_BUBBLE_CHANNEL, v));
    }

    /** 黄色预览框：默认开（suppress=false）；关则下拉栏干净无预览 */
    public static boolean bubblePreview(Context c) { return sp(c).getBoolean(KEY_PREVIEW, true); }
    public static void setBubblePreview(Context c, boolean v) {
        save(c, sp(c).edit().putBoolean(KEY_PREVIEW, v));
    }
    public static boolean richVoice(Context c) { return sp(c).getBoolean(KEY_RICH_VOICE, true); }
    public static void setRichVoice(Context c, boolean v) {
        save(c, sp(c).edit().putBoolean(KEY_RICH_VOICE, v));
    }
    public static boolean richEmoji(Context c) { return sp(c).getBoolean(KEY_RICH_EMOJI, true); }
    public static void setRichEmoji(Context c, boolean v) {
        save(c, sp(c).edit().putBoolean(KEY_RICH_EMOJI, v));
    }
    public static boolean richMarkdown(Context c) { return sp(c).getBoolean(KEY_RICH_MARKDOWN, true); }
    public static void setRichMarkdown(Context c, boolean v) {
        save(c, sp(c).edit().putBoolean(KEY_RICH_MARKDOWN, v));
    }
}
