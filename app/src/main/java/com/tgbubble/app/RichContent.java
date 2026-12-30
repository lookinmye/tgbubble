package com.tgbubble.app;

import android.app.Notification;
import android.graphics.Typeface;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.BackgroundColorSpan;
import android.text.style.StrikethroughSpan;
import android.text.style.StyleSpan;
import android.text.style.TypefaceSpan;

import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 9.0 女娲石后段功能（自家实现，只借机制不抄代码）：
 * Emoji 还原、Markdown 渲染、语音转写提取。
 * 9.2：图片只保留 [图片] 原文，不扫图/不回传/不落缓存；语音不发第三方。
 */
public final class RichContent {
    private RichContent() {}

    // ---------- Emoji 还原 ----------
    private static final Map<String, String> EMOJI = new HashMap<>();
    static {
        String[][] pairs = {
            {"微笑","🙂"},{"撇嘴","😕"},{"色","😍"},{"发呆","😳"},{"得意","😏"},
            {"流泪","😢"},{"害羞","😊"},{"闭嘴","🤐"},{"睡","😴"},{"大哭","😭"},
            {"尴尬","😅"},{"发怒","😡"},{"调皮","😜"},{"呲牙","😁"},{"惊讶","😮"},
            {"难过","😢"},{"囧","😖"},{"抓狂","😫"},{"吐","🤮"},{"偷笑","🤭"},
            {"愉快","😄"},{"白眼","🙄"},{"傲慢","😤"},{"饥饿","😩"},{"困","😪"},
            {"惊恐","😱"},{"流汗","😓"},{"憨笑","😄"},{"悠闲","😌"},{"奋斗","💪"},
            {"咒骂","🤬"},{"疑问","❓"},{"嘘","🤫"},{"晕","😵"},{"疯了","🤪"},
            {"衰","😩"},{"骷髅","💀"},{"敲打","🔨"},{"再见","👋"},{"擦汗","😅"},
            {"抠鼻","👃"},{"鼓掌","👏"},{"坏笑","😏"},{"左哼哼","😤"},{"右哼哼","😤"},
            {"哈欠","🥱"},{"鄙视","🙄"},{"委屈","🥺"},{"快哭了","🥹"},{"阴险","😈"},
            {"亲亲","😘"},{"吓","😱"},{"可怜","🥺"},{"菜刀","🔪"},{"西瓜","🍉"},
            {"啤酒","🍺"},{"篮球","🏀"},{"乒乓","🏓"},{"咖啡","☕"},{"饭","🍚"},
            {"猪头","🐷"},{"玫瑰","🌹"},{"凋谢","🥀"},{"示爱","😘"},{"爱心","❤️"},
            {"心碎","💔"},{"蛋糕","🍰"},{"闪电","⚡"},{"炸弹","💣"},{"刀","🔪"},
            {"足球","⚽"},{"瓢虫","🐞"},{"便便","💩"},{"月亮","🌙"},{"太阳","☀️"},
            {"礼物","🎁"},{"拥抱","🤗"},{"强","👍"},{"弱","👎"},{"握手","🤝"},
            {"胜利","✌️"},{"抱拳","🙏"},{"勾引","☝️"},{"拳头","👊"},{"差劲","👎"},
            {"爱你","🤟"},{"NO","🙅"},{"OK","👌"},{"爱情","❤️"},{"飞吻","😘"},
            {"跳跳","💃"},{"发抖","🥶"},{"怄火","😡"},{"转圈","🌀"},{"磕头","🙇"},
            {"回头","↩️"},{"跳绳","🤸"},{"挥手","👋"},{"激动","🤩"},{"街舞","🕺"},
            {"献吻","😘"},{"左太极","☯️"},{"右太极","☯️"},{"嘿哈","😄"},{"捂脸","🤦"},
            {"奸笑","😏"},{"机智","🤓"},{"皱眉","😟"},{"耶","✌️"},{"吃瓜","🍉"},
            {"加油","💪"},{"汗","😓"},{"天啊","😱"},{"Emm","🤔"},{"旺柴","🐶"},
            {"好的","👌"},{"哇","😮"},{"翻白眼","🙄"},{"让我看看","👀"},{"叹气","😮‍💨"},
            {"苦涩","😖"},{"裂开","💔"},{"嘴唇","👄"},{"幽灵","👻"},{"合十","🙏"},
            {"福","🧧"},{"红包","🧧"},{"烟花","🎆"},{"爆竹","🧨"},{"灯笼","🏮"},
        };
        for (String[] p : pairs) EMOJI.put(p[0], p[1]);
    }
    private static final Pattern BRACKET = Pattern.compile("\\[([^\\[\\]]{1,8})\\]");

    /** [微笑] 等占位还原为 Unicode；认不出的（含 [表情]/[图片]/[语音]）保留原文 */
    public static String restoreEmoji(String s) {
        if (s == null || s.indexOf('[') < 0) return s == null ? "" : s;
        Matcher m = BRACKET.matcher(s);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String rep = EMOJI.get(m.group(1).trim());
            m.appendReplacement(sb, Matcher.quoteReplacement(rep != null ? rep : m.group(0)));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    // ---------- Markdown 渲染 ----------
    /** **加粗** *斜体* ~~删除线~~ `代码`；无标记时返回原文。原始文本由调用方保留可复制 */
    public static CharSequence renderMarkdown(String s) {
        if (s == null) return "";
        if (!s.contains("*") && !s.contains("~~") && !s.contains("`")) return s;
        SpannableStringBuilder out = new SpannableStringBuilder();
        int i = 0, n = s.length();
        while (i < n) {
            if (s.startsWith("**", i)) {
                int end = s.indexOf("**", i + 2);
                if (end > i + 2) {
                    int st = out.length();
                    out.append(s, i + 2, end);
                    out.setSpan(new StyleSpan(Typeface.BOLD), st, out.length(),
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    i = end + 2; continue;
                }
            }
            if (s.startsWith("~~", i)) {
                int end = s.indexOf("~~", i + 2);
                if (end > i + 2) {
                    int st = out.length();
                    out.append(s, i + 2, end);
                    out.setSpan(new StrikethroughSpan(), st, out.length(),
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    i = end + 2; continue;
                }
            }
            char ch = s.charAt(i);
            if (ch == '*') {
                int end = s.indexOf('*', i + 1);
                if (end > i + 1) {
                    int st = out.length();
                    out.append(s, i + 1, end);
                    out.setSpan(new StyleSpan(Typeface.ITALIC), st, out.length(),
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    i = end + 1; continue;
                }
            }
            if (ch == '`') {
                int end = s.indexOf('`', i + 1);
                if (end > i + 1) {
                    int st = out.length();
                    out.append(s, i + 1, end);
                    out.setSpan(new TypefaceSpan("monospace"), st, out.length(),
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    out.setSpan(new BackgroundColorSpan(0xFFE8EAED), st, out.length(),
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    i = end + 1; continue;
                }
            }
            out.append(ch);
            i++;
        }
        return out;
    }

    // ---------- 语音转写提取 ----------
    /**
     * 通知里已有微信原生转写文本时提取。微信通知正文常见形态：
     * 「[语音] 转写内容」或 extras 带 transcript 类键。提取不到返回空，
     * 调用方记日志明说，不假装已转写、不发第三方。
     */
    public static String extractVoiceTranscript(Notification n, String text) {
        try {
            if (n != null && n.extras != null) {
                for (String k : n.extras.keySet()) {
                    String lk = k.toLowerCase();
                    if (lk.contains("transcript") || lk.contains("voice_text")
                            || lk.contains("asr")) {
                        CharSequence cs = n.extras.getCharSequence(k);
                        if (cs != null && cs.toString().trim().length() > 1) {
                            return cs.toString().trim();
                        }
                    }
                }
            }
            if (text != null) {
                String t = text.trim();
                // [语音] 后跟非占位文本，视为已转写
                Matcher m = Pattern.compile("\\[语音[^\\]]*\\]\\s*[:：]?\\s*(.+)").matcher(t);
                if (m.find()) {
                    String rest = m.group(1).trim();
                    if (rest.length() > 1 && !rest.startsWith("[")) return rest;
                }
            }
        } catch (Throwable ignored) {}
        return "";
    }

    public static boolean looksLikeVoice(String text) {
        return text != null && (text.contains("[语音") || text.contains("语音消息"));
    }
}
