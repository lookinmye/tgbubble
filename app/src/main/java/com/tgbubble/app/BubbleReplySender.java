package com.tgbubble.app;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 10.5 回复假成功修复：
 * 发送前探目标进程（root pidof），没进程先拉起再发；
 * 微信以进程内钩子回执（MMAutoMessageReplyReceiver.onReceive 后广播）为确认，
 * 无确认不回调 onDone——展开页不记历史、不撤泡，并 Toast 明示；
 * 发送抛错/进程仍未起来时拉起后重试一次。回执超时不盲目重发，防重复发送。
 * 11.0：微信优先无主体直发（标题配对 username -> 微信进程内反射发送接口），
 * 成功以回执确认为准；直发明确失败才退现车载通道，未收到/超时不盲目回退防重复。
 */
public final class BubbleReplySender {
    public static final String ACTION = "com.tgbubble.app.REPLY";
    public static final String ACTION_ACK = "com.tgbubble.app.REPLY_ACK";
    public static final String EXTRA_PKG = "pkg";
    public static final String EXTRA_TEXT = "text";
    public static final String EXTRA_SEQ = "seq";
    public static final String EXTRA_USERNAME = "username";

    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private BubbleReplySender() {}

    /** 主动探测目标 App 进程内的直发通道是否在线 */
    public static void ping(Context ctx, String pkg) {
        if (TextUtils.isEmpty(pkg)) return;
        try {
            Intent b = new Intent(ChannelReadyReceiver.ACTION_PING);
            b.setPackage(pkg);
            b.putExtra(EXTRA_PKG, pkg);
            ctx.getApplicationContext().sendBroadcast(b);
        } catch (Throwable ignored) {}
    }

    public static void pingAll(Context ctx) {
        for (String[] r : Prefs.RECOMMENDED) ping(ctx, r[1]);
    }

    private static final java.util.Map<String, Object[]> REPLY_ACTIONS =
            new java.util.concurrent.ConcurrentHashMap<>();

    public static void registerReplyAction(String sessionKey, PendingIntent pi, String resultKey) {
        if (sessionKey != null && pi != null && resultKey != null)
            REPLY_ACTIONS.put(sessionKey, new Object[]{pi, resultKey});
    }

    public static void request(Context ctx, String pkg, PendingIntent contentIntent,
                               String text, Runnable onDone) {
        request(ctx, pkg, null, contentIntent, text, onDone);
    }

    public static void request(Context ctx, String pkg, String sessionKey,
                               PendingIntent contentIntent, String text, Runnable onDone) {
        Object[] ra = sessionKey == null ? null : REPLY_ACTIONS.get(sessionKey);
        String directUser = WeChatDirect.WECHAT.equals(pkg)
                ? WeChatDirect.usernameForSession(ctx, sessionKey) : null;
        if ((ra == null && directUser == null) || TextUtils.isEmpty(text)) {
            Prefs.appendDiag(ctx, "回复 无原地通道 session=" + sessionKey
                    + " 已抓通道数=" + REPLY_ACTIONS.size());
            Toast.makeText(ctx, "无原地回复通道，消息未发出", Toast.LENGTH_LONG).show();
            return;
        }
        Context app = ctx.getApplicationContext();
        new Thread(() -> sendWithConfirm(app, pkg, sessionKey, ra, directUser, text, onDone),
                "tgbubble-reply").start();
    }

    private static void sendWithConfirm(Context app, String pkg, String sessionKey,
                                        Object[] ra, String directUser, String text,
                                        Runnable onDone) {
        boolean directTried = false;
        for (int attempt = 1; attempt <= 2; attempt++) {
            int alive = probeProcess(pkg);
            Prefs.appendDiag(app, "回复 发送前探进程 " + pkg + " 第" + attempt + "次 状态="
                    + (alive > 0 ? "在(pid=" + alive + ")" : alive == 0 ? "不在" : "探不到(root不可用)"));
            if (alive == 0) {
                wakeProcess(app, pkg);
                alive = waitProcess(pkg, 3000);
                Prefs.appendDiag(app, "回复 拉起后进程 " + pkg + " 状态="
                        + (alive > 0 ? "在(pid=" + alive + ")" : "仍不在"));
                if (alive == 0 && attempt == 1) continue; // 拉起失败，重试一次
                if (alive == 0) {
                    fail(app, "回复失败：" + pkg + " 进程拉不起来，消息未发出，未记历史");
                    return;
                }
            }
            // 11.0 直发优先（仅微信、已配对 username、只试一次）
            if (directUser != null && !directTried) {
                directTried = true;
                int direct = sendDirectOnce(app, directUser, text);
                if (direct == DIRECT_ACKED) {
                    Prefs.appendDiag(app, "回复 直发已确认送达 session=" + sessionKey
                            + " user=" + directUser);
                    if (onDone != null) MAIN.post(onDone);
                    return;
                }
                if (direct == DIRECT_TIMEOUT) {
                    // 已被微信进程接收但无回执：可能已发，不回退不重发防重复
                    Prefs.appendDiag(app, "回复 直发无确认 session=" + sessionKey
                            + " 不记历史不回退（防重复）");
                    fail(app, "回复未确认送达，未记历史。请确认微信已重启后再试");
                    return;
                }
                // DIRECT_FAILED：未被接收/明确抛错，退现通道（下方 sendOnce）
                Prefs.appendDiag(app, "回复 直发失败退现通道 session=" + sessionKey);
                if (ra == null) {
                    fail(app, "直发失败且无原地回复通道，消息未发出，未记历史");
                    return;
                }
            }
            try {
                boolean acked = sendOnce(app, pkg, ra, sessionKey, text);
                if (acked) {
                    Prefs.appendDiag(app, "回复 已确认送达 " + pkg + " session=" + sessionKey
                            + " 第" + attempt + "次");
                    if (onDone != null) MAIN.post(onDone);
                    return;
                }
                // 无回执：可能已发但确认链断（微信进程未重启加载新钩子等）。
                // 不重发防重复、不记历史、明示未确认。
                Prefs.appendDiag(app, "回复 无确认 session=" + sessionKey
                        + " 不记历史不重发（防重复）");
                fail(app, "回复未确认送达，未记历史。请确认微信已重启后再试");
                return;
            } catch (Throwable t) {
                Prefs.appendDiag(app, "回复 发送抛错 第" + attempt + "次 " + t);
                if (attempt == 1) {
                    wakeProcess(app, pkg);
                    waitProcess(pkg, 3000);
                    continue;
                }
                fail(app, "原地回复发送失败，消息未发出，未记历史");
                return;
            }
        }
    }

    /** 发一次并等确认。微信等回执广播；其他包以 PendingIntent 完成回调为确认。 */
    private static boolean sendOnce(Context app, String pkg, Object[] ra,
                                    String sessionKey, String text)
            throws Exception {
        android.app.RemoteInput[] inputs = {new android.app.RemoteInput.Builder((String) ra[1])
                .setAllowFreeFormInput(true).build()};
        android.os.Bundle results = new android.os.Bundle();
        results.putCharSequence((String) ra[1], text);
        Intent fill = new Intent();
        fill.addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES);
        fill.setPackage(pkg);
        android.app.RemoteInput.addResultsToIntent(inputs, fill, results);

        CountDownLatch latch = new CountDownLatch(1);
        AtomicBoolean acked = new AtomicBoolean(false);
        BroadcastReceiver ackReceiver = null;
        if ("com.tencent.mm".equals(pkg)) {
            ackReceiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context c, Intent i) {
                    if (text.equals(i.getStringExtra(EXTRA_TEXT))) {
                        // 回执带真 username，顺手补标题配对表供下次直发
                        WeChatDirect.storeUsername(c,
                                WeChatDirect.titleOfSession(sessionKey),
                                i.getStringExtra(EXTRA_USERNAME));
                        acked.set(true);
                        latch.countDown();
                    }
                }
            };
            IntentFilter f = new IntentFilter(ACTION_ACK);
            if (Build.VERSION.SDK_INT >= 33) {
                app.registerReceiver(ackReceiver, f, Context.RECEIVER_EXPORTED);
            } else {
                app.registerReceiver(ackReceiver, f);
            }
        }
        try {
            PendingIntent.OnFinished finished = (pi, intent, resultCode, resultData, resultExtras) -> {
                if (!"com.tencent.mm".equals(pkg)) {
                    acked.set(true);
                    latch.countDown();
                }
            };
            ((PendingIntent) ra[0]).send(app, 0, fill, finished, MAIN);
            boolean inTime = latch.await(4, TimeUnit.SECONDS);
            return inTime && acked.get();
        } finally {
            if (ackReceiver != null) {
                try { app.unregisterReceiver(ackReceiver); } catch (Throwable ignored) {}
            }
        }
    }

    private static final int DIRECT_ACKED = 1;
    private static final int DIRECT_FAILED = 0;
    private static final int DIRECT_TIMEOUT = -1;

    /**
     * 11.0 无主体直发一次：广播到微信进程内动态接收器。
     * 两阶段确认防重复：先等 received（1.5 秒，广播带过期时间，
     * 未被接收则过期不执行，可安全退现通道）；收到后等回执/明确失败
     * （4 秒），超时视为可能已发，不回退。
     */
    private static int sendDirectOnce(Context app, String username, String text) {
        long seq = System.nanoTime();
        CountDownLatch receivedLatch = new CountDownLatch(1);
        CountDownLatch finalLatch = new CountDownLatch(1);
        AtomicBoolean acked = new AtomicBoolean(false);
        AtomicBoolean failed = new AtomicBoolean(false);
        BroadcastReceiver receiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context c, Intent i) {
                if (WeChatDirect.ACTION_RESULT.equals(i.getAction())) {
                    if (i.getLongExtra(WeChatDirect.EXTRA_SEQ, -1) != seq) return;
                    String stage = i.getStringExtra(WeChatDirect.EXTRA_STAGE);
                    if ("received".equals(stage)) {
                        receivedLatch.countDown();
                    } else if ("ok".equals(stage)) {
                        acked.set(true);
                        receivedLatch.countDown();
                        finalLatch.countDown();
                    } else if ("fail".equals(stage)) {
                        failed.set(true);
                        receivedLatch.countDown();
                        finalLatch.countDown();
                        Prefs.appendDiag(app, "回复 直发明确失败 user=" + username
                                + " " + i.getStringExtra(WeChatDirect.EXTRA_ERROR));
                    }
                } else if (ACTION_ACK.equals(i.getAction())
                        && text.equals(i.getStringExtra(EXTRA_TEXT))) {
                    acked.set(true);
                    receivedLatch.countDown();
                    finalLatch.countDown();
                }
            }
        };
        IntentFilter f = new IntentFilter(WeChatDirect.ACTION_RESULT);
        f.addAction(ACTION_ACK);
        if (Build.VERSION.SDK_INT >= 33) {
            app.registerReceiver(receiver, f, Context.RECEIVER_EXPORTED);
        } else {
            app.registerReceiver(receiver, f);
        }
        try {
            Intent direct = new Intent(WeChatDirect.ACTION_DIRECT);
            direct.setPackage(WeChatDirect.WECHAT);
            direct.addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES);
            direct.putExtra(WeChatDirect.EXTRA_USERNAME, username);
            direct.putExtra(WeChatDirect.EXTRA_TEXT, text);
            direct.putExtra(WeChatDirect.EXTRA_SEQ, seq);
            direct.putExtra(WeChatDirect.EXTRA_EXPIRES,
                    System.currentTimeMillis() + 1200);
            app.sendBroadcast(direct);
            Prefs.appendDiag(app, "回复 直发已广播 user=" + username
                    + " 字数=" + text.length());
            boolean received = receivedLatch.await(1500, TimeUnit.MILLISECONDS);
            if (!received) {
                Prefs.appendDiag(app, "回复 直发未被接收(过期不执行) user=" + username);
                return DIRECT_FAILED;
            }
            boolean inTime = finalLatch.await(4, TimeUnit.SECONDS);
            if (acked.get()) return DIRECT_ACKED;
            if (failed.get()) return DIRECT_FAILED;
            return inTime ? DIRECT_FAILED : DIRECT_TIMEOUT;
        } catch (Throwable t) {
            Prefs.appendDiag(app, "回复 直发广播异常 " + t);
            return DIRECT_FAILED;
        } finally {
            try { app.unregisterReceiver(receiver); } catch (Throwable ignored) {}
        }
    }

    /** root pidof 探进程：>0 在，0 不在，-1 探不到（无 root/超时）。 */
    static int probeProcess(String pkg) {
        if (TextUtils.isEmpty(pkg)) return -1;
        String out = runRoot("pidof " + pkg, 2000);
        if (out == null) return -1;
        out = out.trim();
        if (out.isEmpty()) return 0;
        try { return Integer.parseInt(out.split("\\s+")[0]); }
        catch (Throwable t) { return -1; }
    }

    static int waitProcess(String pkg, long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        int alive = probeProcess(pkg);
        while (alive == 0 && System.currentTimeMillis() < deadline) {
            try { Thread.sleep(400); } catch (Throwable ignored) {}
            alive = probeProcess(pkg);
        }
        return alive;
    }

    /** 拉起目标进程：先 ping 广播，再 root 拉主界面（仅进程已死时走到这里）。 */
    private static void wakeProcess(Context app, String pkg) {
        ping(app, pkg);
        String out = runRoot("am start -a android.intent.action.MAIN"
                + " -c android.intent.category.LAUNCHER -p " + pkg
                + " --activity-exclude-from-recents", 3000);
        Prefs.appendDiag(app, "回复 拉起进程 " + pkg + " root结果="
                + (out == null ? "root不可用" : out.trim().replace('\n', ' ')));
        if (out == null) {
            try {
                Intent launch = app.getPackageManager().getLaunchIntentForPackage(pkg);
                if (launch != null) {
                    launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                            | Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS);
                    app.startActivity(launch);
                }
            } catch (Throwable t) {
                Prefs.appendDiag(app, "回复 拉起进程失败 " + pkg + " " + t);
            }
        }
    }

    static String runRoot(String script, long timeoutMs) {
        Process p = null;
        try {
            p = new ProcessBuilder("su", "-c", script).redirectErrorStream(true).start();
            StringBuilder sb = new StringBuilder();
            Process proc = p;
            Thread reader = new Thread(() -> {
                try (BufferedReader br = new BufferedReader(
                        new InputStreamReader(proc.getInputStream()))) {
                    String line;
                    while ((line = br.readLine()) != null && sb.length() < 500) {
                        sb.append(line).append('\n');
                    }
                } catch (Throwable ignored) {}
            });
            reader.setDaemon(true);
            reader.start();
            if (!p.waitFor(timeoutMs, TimeUnit.MILLISECONDS)) {
                p.destroyForcibly();
                return null;
            }
            reader.join(500);
            return sb.toString();
        } catch (Throwable t) {
            return null;
        } finally {
            if (p != null) try { p.destroy(); } catch (Throwable ignored) {}
        }
    }

    private static void fail(Context app, String msg) {
        Prefs.appendDiag(app, "回复 失败明示 " + msg);
        MAIN.post(() -> Toast.makeText(app, msg, Toast.LENGTH_LONG).show());
    }
}
