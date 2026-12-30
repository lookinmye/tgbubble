package com.tgbubble.app;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.GridLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.LinkedHashSet;
import java.util.Set;

public final class MainActivity extends Activity {
    private TextView mPermText;
    private EditText mPkgEdit;
    private CheckBox[] mRecBoxes;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ScrollView scroll = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(20), dp(24), dp(20), dp(40));
        scroll.addView(root, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(scroll);

        title(root, "TG 式悬浮气泡", 22, true);
        note(root, "来消息由系统浮出对方头像气泡，同一会话自动合并；点头像展开原地回复，微信无主体后台直发、失败退原通道。无联网权限，全部本机处理。");

        title(root, "① 权限", 16, true);
        mPermText = new TextView(this);
        mPermText.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        mPermText.setLineSpacing(dp(4), 1f);
        root.addView(mPermText, lp(0, dp(12)));
        row(root, "开启通知使用权", v -> startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)));
        row(root, "Root 一键授权 + 打开系统气泡总开关", v -> dialog("授权结果",
                RootGrant.grantAll(this) + "\n" + RootGrant.openBubbleChannel(this)));
        row(root, "强制重绑通知监听服务", v -> {
            String res = RootGrant.forceRebind(this);
            BubbleNotificationListener.toggleComponent(this);
            BubbleNotificationListener.requestRebind(this);
            dialog("强制重绑结果", res);
        });
        row(root, "电池设为无限制（保活）", v -> requestBatteryUnrestricted());
        row(root, "自启动设置（保活）", v -> openAutoStartSettings());
        note(root, "保活两步：电池选「无限制」、自启动打开。HyperOS 没开这两项时，强杀/重启后拉不起来是系统限制。");
        row(root, "刷新权限状态", v -> refreshPerms());
        row(root, "查看日志", v -> {
            String log = Prefs.loadDiagLog(this);
            new android.app.AlertDialog.Builder(this).setTitle("诊断日志").setMessage(log)
                    .setPositiveButton("复制日志", (d, w) -> {
                        android.content.ClipboardManager cm = (android.content.ClipboardManager)
                                getSystemService(CLIPBOARD_SERVICE);
                        if (cm != null) cm.setPrimaryClip(
                                android.content.ClipData.newPlainText("tgbubble-log", log));
                        android.widget.Toast.makeText(this, "日志已复制",
                                android.widget.Toast.LENGTH_SHORT).show();
                    })
                    .setNeutralButton("清空", (d, w) -> Prefs.clearDiagLog(this))
                    .setNegativeButton("关闭", null).show();
        });
        row(root, "重启微信", v -> restartApp("com.tencent.mm", "微信"));
        row(root, "重启 QQ", v -> restartApp("com.tencent.mobileqq", "QQ"));
        row(root, "重启系统界面（UI）", v -> {
            android.widget.Toast.makeText(this, "正在重启系统界面，屏幕会闪一下…",
                    android.widget.Toast.LENGTH_SHORT).show();
            new Thread(() -> {
                try {
                    Process p = Runtime.getRuntime().exec(new String[]{"su", "-c",
                            "killall com.android.systemui"});
                    p.waitFor();
                } catch (Throwable ignored) {}
            }).start();
        });

        title(root, "② 行为设置", 16, true);
        toggle(root, "启用悬浮气泡", Prefs.enabled(this), (v, on) -> {
            Prefs.setEnabled(this, on);
            if (on) BubbleForegroundService.start(this);
            else BubbleForegroundService.stop(this);
        });
        toggle(root, "通知栏只留悬浮气泡（撤原通知）", true,
                (v, on) -> Prefs.setTakeOver(this, true));
        toggle(root, "开启系统气泡通道", Prefs.bubbleChannel(this),
                (v, on) -> Prefs.setBubbleChannel(this, on));
        toggle(root, "黄色预览框（关则下拉栏干净）", Prefs.bubblePreview(this),
                (v, on) -> Prefs.setBubblePreview(this, on));
        title(root, "富内容", 16, true);
        toggle(root, "语音转写提取（微信已转写才显示）", Prefs.richVoice(this),
                (v, on) -> Prefs.setRichVoice(this, on));
        toggle(root, "保留原 Emoji", Prefs.richEmoji(this),
                (v, on) -> Prefs.setRichEmoji(this, on));
        toggle(root, "Markdown 渲染", Prefs.richMarkdown(this),
                (v, on) -> Prefs.setRichMarkdown(this, on));
        row(root, "探测聊天 App 直发通道", v -> {
            BubbleReplySender.pingAll(this);
            new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(this::refreshPerms, 600);
            Toast.makeText(this, "已向微信/QQ 等发送探测", Toast.LENGTH_SHORT).show();
        });
        note(root, "LSPosed 启用本模块，作用域勾选「系统界面」「系统框架」及要回复的聊天 App；系统层重启手机生效，聊天 App 重启该 App 即可。");

        title(root, "③ 接管应用", 16, true);
        note(root, "推荐应用已默认打勾；也可自己填包名，多个用英文逗号分隔；填 * 表示接管全部应用。");
        GridLayout recGrid = new GridLayout(this);
        recGrid.setColumnCount(2);
        mRecBoxes = new CheckBox[Prefs.RECOMMENDED.length];
        for (int i = 0; i < Prefs.RECOMMENDED.length; i++) {
            final String pkg = Prefs.RECOMMENDED[i][1];
            CheckBox cb = new CheckBox(this);
            cb.setText(Prefs.RECOMMENDED[i][0]);
            cb.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
            cb.setChecked(isSelected(Prefs.packages(this), pkg));
            cb.setOnCheckedChangeListener((button, checked) -> {
                String cur = mPkgEdit.getText().toString().trim();
                Set<String> set = new LinkedHashSet<>();
                if ("*".equals(cur)) {
                    for (String[] r : Prefs.RECOMMENDED) set.add(r[1]);
                } else {
                    for (String p : cur.split("[,;\\s]+")) {
                        if (!TextUtils.isEmpty(p)) set.add(p);
                    }
                }
                if (checked) set.add(pkg);
                else set.remove(pkg);
                String next = TextUtils.join(",", set);
                mPkgEdit.setText(next);
                Prefs.setPackages(MainActivity.this, next);
                refreshPerms();
            });
            mRecBoxes[i] = cb;
            GridLayout.LayoutParams gp = new GridLayout.LayoutParams();
            gp.width = GridLayout.LayoutParams.WRAP_CONTENT;
            gp.height = GridLayout.LayoutParams.WRAP_CONTENT;
            recGrid.addView(cb, gp);
        }
        root.addView(recGrid, lp(0, dp(6)));
        mPkgEdit = new EditText(this);
        mPkgEdit.setText(Prefs.packages(this));
        mPkgEdit.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
        root.addView(mPkgEdit, lp(0, dp(6)));
        row(root, "保存接管名单", v -> {
            String s = mPkgEdit.getText().toString().trim();
            if (TextUtils.isEmpty(s)) s = Prefs.DEFAULT_PACKAGES;
            Prefs.setPackages(this, s);
            mPkgEdit.setText(s);
            syncRecBoxes(s);
            refreshPerms();
            Toast.makeText(this, "已保存：" + s, Toast.LENGTH_SHORT).show();
        });

        Prefs.ensureReadable(this);
        refreshPerms();
    }

    @Override
    protected void onResume() {
        super.onResume();
        Prefs.ensureReadable(this);
        refreshPerms();
    }

    private boolean isBatteryUnrestricted() {
        try {
            android.os.PowerManager pm = (android.os.PowerManager)
                    getSystemService(POWER_SERVICE);
            return pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
        } catch (Throwable t) {
            return false;
        }
    }

    /** 10.2 保活引导：系统弹窗申请电池无限制，失败退到电池优化列表 */
    private void requestBatteryUnrestricted() {
        if (isBatteryUnrestricted()) {
            Toast.makeText(this, "电池已是无限制", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            Intent i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:" + getPackageName()));
            startActivity(i);
            return;
        } catch (Throwable ignored) {}
        try {
            startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
            Toast.makeText(this, "在列表里找到本应用，选无限制", Toast.LENGTH_LONG).show();
        } catch (Throwable t) {
            Toast.makeText(this, "打不开电池设置，请到系统设置里手动设无限制",
                    Toast.LENGTH_LONG).show();
        }
    }

    /** 10.2 保活引导：HyperOS/MIUI 自启动管理页，失败退到应用详情 */
    private void openAutoStartSettings() {
        String[][] candidates = {
                {"com.miui.securitycenter",
                 "com.miui.permcenter.autostart.AutoStartManagementActivity"},
                {"com.miui.securitycenter",
                 "com.miui.permcenter.permissions.PermissionsEditorActivity"},
        };
        for (String[] c : candidates) {
            try {
                Intent i = new Intent();
                i.setComponent(new android.content.ComponentName(c[0], c[1]));
                i.putExtra("extra_pkgname", getPackageName());
                startActivity(i);
                Toast.makeText(this, "找到本应用，打开自启动", Toast.LENGTH_LONG).show();
                return;
            } catch (Throwable ignored) {}
        }
        try {
            Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + getPackageName()));
            startActivity(i);
            Toast.makeText(this, "在应用详情里打开自启动、电池选无限制",
                    Toast.LENGTH_LONG).show();
        } catch (Throwable t) {
            Toast.makeText(this, "打不开设置，请手动到应用管理里开自启动",
                    Toast.LENGTH_LONG).show();
        }
    }

    private void dialog(String title, String msg) {
        new android.app.AlertDialog.Builder(this)
                .setTitle(title).setMessage(msg).setPositiveButton("知道了", null).show();
    }

    private static boolean isSelected(String list, String pkg) {
        if (list == null) return false;
        String s = list.trim();
        if ("*".equals(s)) return true;
        for (String p : s.split("[,;\\s]+")) {
            if (p.equals(pkg)) return true;
        }
        return false;
    }

    private void syncRecBoxes(String list) {
        if (mRecBoxes == null) return;
        for (int i = 0; i < mRecBoxes.length; i++) {
            mRecBoxes[i].setChecked(isSelected(list, Prefs.RECOMMENDED[i][1]));
        }
    }

    private void refreshPerms() {
        boolean nl = BubbleNotificationListener.isGranted(this);
        boolean connected = BubbleNotificationListener.isConnected();
        String pkgs = Prefs.packages(this).trim();
        int count = "*".equals(pkgs) ? -1 : pkgs.split("[,;\\s]+").length;
        StringBuilder ready = new StringBuilder();
        for (String[] r : Prefs.RECOMMENDED) {
            if (ChannelReadyReceiver.readyAt(this, r[1]) > 0) {
                if (ready.length() > 0) ready.append("、");
                ready.append(r[0]);
            }
        }
        mPermText.setText(
                "通知使用权：" + (nl ? "已开启 ✓" : "未开启 ✗") + "\n" +
                "监听服务：" + (connected ? "已连接 ✓"
                        : (nl ? "已授权但未绑定 ✗（点「强制重绑」或把通知使用权关开一次）"
                              : "未连接 ✗")) + "\n" +
                "App 直发通道已就绪：" + (ready.length() == 0
                        ? "无（LSPosed 未勾选聊天 App 或未重启）" : ready) + "\n" +
                "保活前台服务：" + (BubbleForegroundService.isRunning() ? "运行中 ✓" : "未运行") + "\n" +
                "电池优化：" + (isBatteryUnrestricted() ? "无限制 ✓" : "受限（点「电池设为无限制」）") + "\n" +
                "接管名单：" + (count < 0 ? "全部应用" : count + " 个应用") + "\n" +
                Prefs.systemUiStatus(this));
        if (nl && Prefs.enabled(this)) {
            BubbleForegroundService.start(this);
            BubbleNotificationListener.requestRebind(this);
        }
    }

    private interface OnToggle { void on(View v, boolean checked); }

    private void toggle(LinearLayout root, String label, boolean init, OnToggle cb) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(8), 0, dp(8));
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
        tv.setTextColor(Color.parseColor("#222222"));
        row.addView(tv, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Switch sw = new Switch(this);
        sw.setChecked(init);
        row.addView(sw);
        root.addView(row, lp(0, 0));
        sw.setOnCheckedChangeListener((v, on) -> cb.on(v, on));
    }

    private void restartApp(String pkg, String label) {
        android.widget.Toast.makeText(this, "正在重启" + label + "…",
                android.widget.Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            try {
                Process p = Runtime.getRuntime().exec(new String[]{"su", "-c",
                        "am force-stop " + pkg + "; sleep 1; monkey -p " + pkg
                                + " -c android.intent.category.LAUNCHER 1"});
                p.waitFor();
            } catch (Throwable ignored) {}
        }).start();
    }

    private void row(LinearLayout root, String label, View.OnClickListener cb) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
        b.setAllCaps(false);
        b.setOnClickListener(cb);
        root.addView(b, lp(0, 0));
    }

    private void title(LinearLayout root, String s, int sp, boolean bold) {
        TextView tv = new TextView(this);
        tv.setText(s);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, sp);
        tv.setTextColor(Color.parseColor("#229ED9"));
        if (bold) tv.setTypeface(null, android.graphics.Typeface.BOLD);
        root.addView(tv, lp(0, dp(16)));
    }

    private void note(LinearLayout root, String s) {
        TextView tv = new TextView(this);
        tv.setText(s);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
        tv.setTextColor(Color.parseColor("#666666"));
        tv.setLineSpacing(dp(3), 1f);
        root.addView(tv, lp(0, dp(6)));
    }

    private LinearLayout.LayoutParams lp(int w, int topMargin) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                w == 0 ? ViewGroup.LayoutParams.MATCH_PARENT : w,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        p.topMargin = topMargin;
        return p;
    }

    private int dp(float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics());
    }
}
