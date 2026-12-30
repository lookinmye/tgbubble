package com.tgbubble.app;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * 10.0 干净重写：气泡展开页。
 * 8.5 已证行为：onCreate 建一次、同会话 onResume 不重建（容器动画中途换树会白）、
 * 切会话才重建、返回/关闭 finish 缩回气泡、原地回复、发送同步历史后撤泡。
 * 无定时诊断、无像素实测、无自愈重建。
 */
public final class BubbleLaunchActivity extends Activity {
    private String builtSession;
    private long lastBackAt;
    private android.window.OnBackInvokedCallback backCallback;
    private Runnable pendingDismiss;
    // 10.4：只在收到同会话新消息那一刻原地刷新；监听仅展开可见期间注册，
    // 收起/暂停即注销，不常驻、不钉住方框（恢复 10.2 自动收起）。
    private BubbleReplyView.Handle viewHandle;
    private boolean resumed;
    private String shownSig;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    // 10.6：多会话展开页可同时 resumed（真机日志 onResume 交替），只有
    // 最近展开的那一页算顶层、允许自动更新；其余页收到新消息只记待刷，
    // 不动视图，避免多页轮流改布局让容器一直当活跃、方框不收。
    private static volatile BubbleLaunchActivity sTop;
    private final Runnable pendingRefresh = () -> refreshMessagesInPlace("新消息");
    private final BubbleHistory.Listener historyListener = sessionKey -> {
        if (!BubbleHistory.sameSession(sessionKey, builtSession)) return;
        // 连发消息合并成一次刷新（600ms 内只刷最后一遍）
        mainHandler.removeCallbacks(pendingRefresh);
        mainHandler.postDelayed(pendingRefresh, 600);
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (Build.VERSION.SDK_INT >= 33) {
            backCallback = this::handleBack;
            try {
                getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                        android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, backCallback);
            } catch (Throwable ignored) {}
        }
        buildSafely();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        buildSafely();
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        sTop = this;
        BubbleHistory.addListener(historyListener);
        String cur = extra("sessionKey");
        SystemBubbleBridge.noteExpandResumed(cur != null ? cur : builtSession);
        // 同会话已建好不重建；只在切会话或内容为空时重建
        boolean empty = getWindow() == null || getWindow().getDecorView() == null
                || ((ViewGroup) getWindow().getDecorView()).getChildCount() == 0;
        if (empty || (cur != null && !cur.equals(builtSession))) {
            buildSafely();
        } else {
            // 10.4：同会话不重建整页；仅当暂停期间真有新消息（签名变了）
            // 才原地补刷一次，无新消息绝不刷视图，不干扰方框自动收起。
            refreshMessagesInPlace("onResume有新消息");
        }
        Prefs.appendDiag(this, "展开页 onResume session=" + cur + " 已建=" + builtSession);
    }

    @Override
    protected void onPause() {
        resumed = false;
        if (sTop == this) sTop = null;
        mainHandler.removeCallbacks(pendingRefresh);
        BubbleHistory.removeListener(historyListener);
        Prefs.appendDiag(this, "展开页 onPause session=" + builtSession);
        super.onPause();
        SystemBubbleBridge.noteExpandPaused(this, builtSession);
    }

    @Override
    protected void onDestroy() {
        BubbleHistory.removeListener(historyListener);
        if (Build.VERSION.SDK_INT >= 33 && backCallback != null) {
            try { getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(backCallback); }
            catch (Throwable ignored) {}
            backCallback = null;
        }
        if (pendingDismiss != null) {
            new Handler(Looper.getMainLooper()).removeCallbacks(pendingDismiss);
            pendingDismiss = null;
        }
        mainHandler.removeCallbacks(pendingRefresh);
        if (sTop == this) sTop = null;
        Prefs.appendDiag(this, "展开页 onDestroy session=" + builtSession
                + " finishing=" + isFinishing());
        if (isFinishing()) {
            BubbleItem fallback = itemFromIntent();
            if (fallback != null) {
                SystemBubbleBridge.resetAfterDestroy(getApplicationContext(), fallback);
            }
        }
        super.onDestroy();
    }

    private void buildSafely() {
        try {
            build();
        } catch (Throwable t) {
            Prefs.appendDiag(this, "展开页异常 " + t);
            TextView tv = new TextView(this);
            tv.setText("会话打开失败：" + t.getMessage());
            tv.setPadding(48, 48, 48, 48);
            setContentView(tv);
        }
    }

    private void build() {
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        BubbleItem item = itemFromIntent();
        if (item == null) throw new IllegalStateException("无会话参数");
        List<BubbleHistory.Msg> history = BubbleHistory.loadFuzzy(this, item.sessionKey, item.title);
        if (history.isEmpty() && !TextUtils.isEmpty(item.text)) {
            history = new ArrayList<>();
            history.add(new BubbleHistory.Msg(item.title,
                    BubbleHistory.cleanBody(item.title, item.text), System.currentTimeMillis()));
        }
        builtSession = item.sessionKey;
        shownSig = historySig(history);
        SystemBubbleBridge.noteExpandStarted(item.sessionKey);
        Prefs.appendDiag(this, "展开页启动 session=" + item.sessionKey
                + " 历史=" + history.size());
        final String pkg = item.pkg, sk = item.sessionKey;
        final PendingIntent orig = item.contentIntent;
        viewHandle = BubbleReplyView.buildHandle(this, item, history,
                s -> BubbleReplySender.request(this, pkg, sk, orig, s,
                        () -> onReplySent(sk, s)),
                () -> { openFullSession(pkg, orig); backToBubble("打开完整会话"); },
                () -> backToBubble("关闭按钮"));
        setContentView(viewHandle.root,
                new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT));
    }

    /** 已显示历史签名：条数+末条时间+末条正文哈希，无新消息则不变。 */
    private static String historySig(List<BubbleHistory.Msg> h) {
        if (h == null || h.isEmpty()) return "0";
        BubbleHistory.Msg last = h.get(h.size() - 1);
        return h.size() + "|" + last.when + "|" + last.body.hashCode();
    }

    /**
     * 10.4：原地刷新消息区。仅展开可见、同会话、视图已建、且历史签名
     * 真变了（确有新消息）时执行一次；只换消息区子视图，根布局/输入框/
     * 容器不动，无变化绝不刷，避免钉住方框。返回是否已刷新。
     */
    private boolean refreshMessagesInPlace(String from) {
        if (!resumed || viewHandle == null || builtSession == null || isFinishing()) {
            return false;
        }
        // 10.6：非顶层页（多页同 resumed 时被别的会话盖住）或窗口实际
        // 不可见（已收起但容器没 pause）时不刷视图、不更新签名，回到
        // 顶层 onResume 时签名比对补刷；返回 true 防发送同步误走整页重建。
        if (sTop != this || !viewHandle.root.isShown()) return true;
        try {
            BubbleItem item = itemFromIntent();
            List<BubbleHistory.Msg> history =
                    BubbleHistory.loadFuzzy(this, builtSession, item.title);
            String sig = historySig(history);
            if (sig.equals(shownSig)) return true; // 无新消息，不刷视图
            shownSig = sig;
            viewHandle.refreshMessages(history);
            Prefs.appendDiag(this, "展开页 自动更新 来源=" + from
                    + " session=" + builtSession + " 历史=" + history.size());
            return true;
        } catch (Throwable t) {
            Prefs.appendDiag(this, "展开页 自动更新异常 " + t);
            return false;
        }
    }

    /** intent 参数组装会话；缺失用最近一次会话兜底，标题永不为空。 */
    private BubbleItem itemFromIntent() {
        Intent in = getIntent();
        SharedPreferences sp = getSharedPreferences(Prefs.FILE, MODE_PRIVATE);
        String pkg = first(extra("pkg"), sp.getString("last_pkg", ""), "com.tencent.mm");
        String sessionKey = first(extra("sessionKey"),
                sp.getString("last_sessionKey", ""), pkg);
        String appLabel = first(extra("appLabel"), sp.getString("last_appLabel", ""), pkg);
        String title = extra("title");
        if (title == null) title = sp.getString("last_title", "");
        String text = extra("text");
        if (text == null) text = sp.getString("last_text", "");
        if (TextUtils.isEmpty(title) && sessionKey.contains("|")) {
            String part = sessionKey.substring(sessionKey.indexOf('|') + 1).trim();
            if (!part.isEmpty() && !part.equals(pkg)) title = part;
        }
        if (TextUtils.isEmpty(title)) title = appLabel;
        PendingIntent orig = null;
        if (in != null) {
            orig = Build.VERSION.SDK_INT >= 33
                    ? in.getParcelableExtra("orig", PendingIntent.class)
                    : in.getParcelableExtra("orig");
        }
        Drawable appIcon = null;
        try { appIcon = getPackageManager().getApplicationIcon(pkg); } catch (Throwable ignored) {}
        return new BubbleItem(pkg, sessionKey, appLabel, title, text,
                appIcon, null, orig, System.currentTimeMillis(), 1);
    }

    private String extra(String key) {
        return getIntent() == null ? null : getIntent().getStringExtra(key);
    }

    private static String first(String... values) {
        for (String v : values) if (!TextUtils.isEmpty(v)) return v;
        return "";
    }

    private void onReplySent(String sessionKey, String text) {
        BubbleHistory.append(this, sessionKey, "我", text);
        Prefs.appendDiag(this, "回复 已同步到历史 session=" + sessionKey);
        if (!refreshMessagesInPlace("发送同步")) buildSafely();
        Handler h = new Handler(Looper.getMainLooper());
        if (pendingDismiss != null) h.removeCallbacks(pendingDismiss);
        pendingDismiss = () -> {
            pendingDismiss = null;
            SystemBubbleBridge.dismissAfterReply(getApplicationContext(), sessionKey);
            if (sessionKey.equals(builtSession)) backToBubble("发送后撤气泡");
        };
        h.postDelayed(pendingDismiss, 900);
    }

    @Override
    public void onBackPressed() {
        handleBack();
    }

    /** 返回缩小：键盘开着先收键盘，否则 finish（moveTaskToBack 对容器无效，8.4 实证）。 */
    private void handleBack() {
        long now = System.currentTimeMillis();
        if (now - lastBackAt < 400) return;
        lastBackAt = now;
        if (isKeyboardVisible()) {
            hideKeyboard();
            return;
        }
        backToBubble("返回缩小");
    }

    private boolean isKeyboardVisible() {
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                android.view.WindowInsets insets = getWindow().getDecorView().getRootWindowInsets();
                return insets != null && insets.isVisible(android.view.WindowInsets.Type.ime());
            }
        } catch (Throwable ignored) {}
        return false;
    }

    private void hideKeyboard() {
        try {
            android.view.View focus = getCurrentFocus();
            android.view.inputmethod.InputMethodManager imm =
                    (android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            if (imm != null) {
                android.os.IBinder token = focus != null ? focus.getWindowToken()
                        : getWindow().getDecorView().getWindowToken();
                imm.hideSoftInputFromWindow(token, 0);
            }
        } catch (Throwable ignored) {}
    }

    private void backToBubble(String from) {
        Prefs.appendDiag(this, "展开页 退回气泡 finish 来源=" + from + " session=" + builtSession);
        finish();
    }

    private void openFullSession(String pkg, PendingIntent orig) {
        if (orig != null) {
            try { orig.send(); return; } catch (Throwable ignored) {}
        }
        try {
            Intent launch = getPackageManager().getLaunchIntentForPackage(pkg);
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(launch);
            }
        } catch (Throwable ignored) {}
    }
}
