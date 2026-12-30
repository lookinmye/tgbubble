package com.tgbubble.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.text.TextUtils;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** 本机缓存每个会话最近收到的通知，让气泡展开时合并显示成一段对话；不联网、不上传 */
public final class BubbleHistory {
    private static final String KEY = "session_history";
    private static final int MAX_PER_SESSION = 12;
    private static final int MAX_SESSIONS = 30;

    public static final class Msg {
        public final String title;
        public final String body;
        public final long when;

        public Msg(String title, String body, long when) {
            this.title = title == null ? "" : title;
            this.body = body == null ? "" : body;
            this.when = when;
        }
    }

    private BubbleHistory() {}

    /** 10.4：历史真新增那一刻通知；展开页仅可见期间注册监听，收起即注销不常驻。 */
    public interface Listener {
        void onHistoryChanged(String sessionKey);
    }

    private static final java.util.List<Listener> LISTENERS =
            new java.util.concurrent.CopyOnWriteArrayList<>();

    public static void addListener(Listener l) {
        if (l != null && !LISTENERS.contains(l)) LISTENERS.add(l);
    }

    public static void removeListener(Listener l) {
        LISTENERS.remove(l);
    }

    /** 会话键归一后是否同一会话（标题尾巴条数差异不算换会话）。 */
    public static boolean sameSession(String a, String b) {
        if (a == null || b == null) return false;
        return norm(a).equals(norm(b));
    }

    private static String norm(String key) {
        return key.replaceAll("\\s*[(（][^)）]*条[^)）]*[)）]\\s*$", "").trim();
    }

    /**
     * 7.4：清洗微信通知正文的重复前缀。
     * 正文形如「[3条]恭喜发财: uu」：去掉行首 [N条] 计数；
     * 紧跟的发送者与标题相同（私聊）时一并去掉，群聊发送者不同则保留。
     * 只匹配行首 ^\[\d+条\]，正文里正常的中括号内容不动。
     */
    public static String cleanBody(String title, String body) {
        if (body == null) return "";
        String b = body.trim();
        b = b.replaceFirst("^\\[\\d+条\\]\\s*", "");
        if (!TextUtils.isEmpty(title)) {
            String t = title.trim();
            if (b.startsWith(t)) {
                String rest = b.substring(t.length()).trim();
                if (rest.startsWith(":") || rest.startsWith("：")) {
                    b = rest.substring(1).trim();
                }
            }
        }
        return b;
    }

    public static void append(Context c, String sessionKey, String title, String body) {
        if (TextUtils.isEmpty(sessionKey)) return;
        // 7.2：空标题空正文不进历史，免得空会话占位、展开查到一堆空消息
        if (TextUtils.isEmpty(title) && TextUtils.isEmpty(body)) return;
        try {
            SharedPreferences sp = c.getApplicationContext()
                    .getSharedPreferences(Prefs.FILE, Context.MODE_PRIVATE);
            JSONObject all = new JSONObject(sp.getString(KEY, "{}"));
            JSONArray arr = all.optJSONArray(sessionKey);
            if (arr == null) arr = new JSONArray();
            String cleaned = cleanBody(title, body);
            long now = System.currentTimeMillis();
            // 7.8：同 session 同文 10 秒内只记一次。自己刚发的已同步进历史，
            // 微信通知若回流同一条（标题/「我:」前缀可能不同）不重复记；
            // 超过 10 秒的正常连发同文照常记。
            String normNew = normBody(cleaned);
            if (!normNew.isEmpty()) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject old = arr.getJSONObject(i);
                    if (now - old.optLong("w") < 10000
                            && normNew.equals(normBody(old.optString("b")))) {
                        Prefs.appendDiag(c, "历史去重 session=" + sessionKey
                                + " 同文10秒内只记一次");
                        return;
                    }
                }
            }
            JSONObject m = new JSONObject();
            m.put("t", title == null ? "" : title);
            m.put("b", cleaned);
            m.put("w", now);
            arr.put(m);
            while (arr.length() > MAX_PER_SESSION) arr.remove(0);
            all.put(sessionKey, arr);
            while (all.length() > MAX_SESSIONS) all.remove(all.keys().next());
            sp.edit().putString(KEY, all.toString()).apply();
            // 10.4：真新增才通知（去重早退不通知），只在收到新消息那一刻触发一次
            for (Listener l : LISTENERS) {
                try { l.onHistoryChanged(sessionKey); } catch (Throwable ignored) {}
            }
        } catch (Throwable ignored) {}
    }

    public static List<Msg> load(Context c, String sessionKey) {
        List<Msg> out = new ArrayList<>();
        if (TextUtils.isEmpty(sessionKey)) return out;
        try {
            SharedPreferences sp = c.getApplicationContext()
                    .getSharedPreferences(Prefs.FILE, Context.MODE_PRIVATE);
            JSONObject all = new JSONObject(sp.getString(KEY, "{}"));
            java.util.Iterator<String> keys = all.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                if (!norm(k).equals(norm(sessionKey))) continue;
                JSONArray arr = all.optJSONArray(k);
                if (arr == null) continue;
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject m = arr.getJSONObject(i);
                    String t = m.optString("t"), b = m.optString("b");
                    if (TextUtils.isEmpty(t) && TextUtils.isEmpty(b)) continue;
                    out.add(new Msg(t, cleanBody(t, b), m.optLong("w")));
                }
            }
            out.sort((a, b) -> Long.compare(a.when, b.when));
        } catch (Throwable ignored) {}
        return out;
    }

    /**
     * 7.2：session 键归一化不一致时按标题模糊兜底。
     * 先走 load（norm 精确匹配）；为空时按「会话名部分」与标题互含、
     * 或历史消息标题与标题归一化相等来匹配（同包名优先）。
     */
    public static List<Msg> loadFuzzy(Context c, String sessionKey, String title) {
        List<Msg> exact = load(c, sessionKey);
        if (!exact.isEmpty()) return exact;
        List<Msg> out = new ArrayList<>();
        String want = normTitle(title);
        String sessionPart = "";
        if (!TextUtils.isEmpty(sessionKey)) {
            int bar = sessionKey.indexOf('|');
            sessionPart = normTitle(bar >= 0 ? sessionKey.substring(bar + 1) : sessionKey);
        }
        if (want.isEmpty() && sessionPart.isEmpty()) return out;
        String pkg = "";
        if (!TextUtils.isEmpty(sessionKey) && sessionKey.contains("|")) {
            pkg = sessionKey.substring(0, sessionKey.indexOf('|'));
        }
        try {
            SharedPreferences sp = c.getApplicationContext()
                    .getSharedPreferences(Prefs.FILE, Context.MODE_PRIVATE);
            JSONObject all = new JSONObject(sp.getString(KEY, "{}"));
            java.util.Iterator<String> keys = all.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                if (!pkg.isEmpty() && !k.startsWith(pkg + "|")) continue;
                String part = normTitle(k.contains("|") ? k.substring(k.indexOf('|') + 1) : k);
                boolean hit = (!want.isEmpty() && !part.isEmpty()
                        && (part.contains(want) || want.contains(part)))
                        || (!sessionPart.isEmpty() && !part.isEmpty()
                        && (part.contains(sessionPart) || sessionPart.contains(part)));
                JSONArray arr = all.optJSONArray(k);
                if (arr == null) continue;
                if (!hit && !want.isEmpty()) {
                    for (int i = 0; i < arr.length() && !hit; i++) {
                        if (want.equals(normTitle(arr.getJSONObject(i).optString("t")))) hit = true;
                    }
                }
                if (!hit) continue;
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject m = arr.getJSONObject(i);
                    String t = m.optString("t"), b = m.optString("b");
                    if (TextUtils.isEmpty(t) && TextUtils.isEmpty(b)) continue;
                    out.add(new Msg(t, cleanBody(t, b), m.optLong("w")));
                }
            }
            out.sort((a, b) -> Long.compare(a.when, b.when));
        } catch (Throwable ignored) {}
        return out;
    }

    /** 去重比对用：去空白与行首「我:」自发前缀 */
    private static String normBody(String s) {
        if (s == null) return "";
        return s.trim().replaceFirst("^我\\s*[:：]\\s*", "").replaceAll("\\s+", "");
    }

    private static String normTitle(String s) {
        if (s == null) return "";
        return s.replaceAll("\\s*[(（][^)）]*条[^)）]*[)）]\\s*$", "")
                .replaceAll("^\\s*[(（]\\d+[)）]\\s*", "")
                .replaceAll("\\s+", "").trim();
    }
}
