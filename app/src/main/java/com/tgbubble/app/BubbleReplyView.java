package com.tgbubble.app;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Shader;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.List;
import java.util.function.Consumer;

/** 系统原生气泡展开后的回复视图，发送走目标 App 进程内直发通道 */
public final class BubbleReplyView {
    private BubbleReplyView() {}

    /**
     * 10.4：展开页句柄。新消息只刷新消息区子视图，
     * 根布局/标题/输入框不动（输入中文字与焦点不丢），不重建整页、不碰容器。
     */
    public static final class Handle {
        public final View root;
        private final Context ctx;
        private final TextView emptyView;
        private final TextView[] slots;

        private Handle(Context ctx, View root, TextView emptyView, TextView[] slots) {
            this.ctx = ctx;
            this.root = root;
            this.emptyView = emptyView;
            this.slots = slots;
        }

        /**
         * 10.6：原地改字刷新。5 个消息槽建页时一次建好，刷新只改已有
         * TextView 的文字/显隐，绝不 removeAllViews+重新 addView 拆装
         * 视图树（10.3/10.4 每条新消息拆装一次，容器把布局变动当活跃，
         * 方框不自动收回）。
         */
        public void refreshMessages(List<BubbleHistory.Msg> history) {
            renderInto(ctx, emptyView, slots, history);
        }
    }

    private static int dp(Context ctx, float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                ctx.getResources().getDisplayMetrics());
    }

    public static View build(Context ctx, BubbleItem item, List<BubbleHistory.Msg> history,
                             Consumer<String> onSend, Runnable onOpen, Runnable onClose) {
        return buildHandle(ctx, item, history, onSend, onOpen, onClose).root;
    }

    public static Handle buildHandle(Context ctx, BubbleItem item,
                                     List<BubbleHistory.Msg> history,
                                     Consumer<String> onSend, Runnable onOpen,
                                     Runnable onClose) {
        LinearLayout root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.RECTANGLE);
        bg.setColor(Color.parseColor("#F8F9FB"));
        bg.setCornerRadius(dp(ctx, 16));
        root.setBackground(bg);
        root.setPadding(dp(ctx, 14), dp(ctx, 14), dp(ctx, 14), dp(ctx, 14));

        // 7.2：标题兜底链 title → appLabel → 包名 →「会话」，展开页永不无标题
        String whoName = !TextUtils.isEmpty(item.title) ? item.title
                : !TextUtils.isEmpty(item.appLabel) ? item.appLabel
                : !TextUtils.isEmpty(item.pkg) ? item.pkg : "会话";
        String fromLabel = !TextUtils.isEmpty(item.appLabel) ? item.appLabel
                : !TextUtils.isEmpty(item.pkg) ? item.pkg : "会话";

        LinearLayout head = new LinearLayout(ctx);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);

        ImageView avatar = new ImageView(ctx);
        avatar.setLayoutParams(new LinearLayout.LayoutParams(dp(ctx, 36), dp(ctx, 36)));
        avatar.setScaleType(ImageView.ScaleType.FIT_CENTER);
        Drawable src = item.largeIcon != null ? item.largeIcon : item.appIcon;
        if (src != null) avatar.setImageDrawable(circular(ctx, src, dp(ctx, 36)));
        head.addView(avatar);

        LinearLayout names = new LinearLayout(ctx);
        names.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams nl = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        nl.setMarginStart(dp(ctx, 8));
        names.setLayoutParams(nl);

        TextView who = new TextView(ctx);
        who.setText(whoName);
        who.setTextColor(Color.parseColor("#1F2329"));
        who.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
        who.setSingleLine(true);
        who.setEllipsize(TextUtils.TruncateAt.END);
        names.addView(who);

        TextView from = new TextView(ctx);
        from.setText(fromLabel + " · 原地回复");
        from.setTextColor(Color.parseColor("#8A9099"));
        from.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11);
        names.addView(from);
        head.addView(names);

        TextView close = new TextView(ctx);
        close.setText("✕");
        close.setTextColor(Color.parseColor("#8A9099"));
        close.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 18);
        close.setPadding(dp(ctx, 8), dp(ctx, 2), dp(ctx, 4), dp(ctx, 2));
        close.setOnClickListener(v -> onClose.run());
        head.addView(close);
        root.addView(head, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        // 10.6：消息区槽位一次建好（空占位+5 条），刷新只改字不拆装
        LinearLayout msgBox = new LinearLayout(ctx);
        msgBox.setOrientation(LinearLayout.VERTICAL);
        root.addView(msgBox, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        TextView emptyView = makeEmptyView(ctx);
        msgBox.addView(emptyView);
        TextView[] slots = new TextView[5];
        for (int i = 0; i < slots.length; i++) {
            slots[i] = makeMsgView(ctx);
            msgBox.addView(slots[i]);
        }
        renderInto(ctx, emptyView, slots, history);

        LinearLayout bar = new LinearLayout(ctx);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams bal = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        bal.topMargin = dp(ctx, 10);
        bar.setLayoutParams(bal);

        EditText edit = new EditText(ctx);
        edit.setLayoutParams(new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        edit.setHint("回复 " + whoName + "…");
        edit.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
        edit.setTextColor(Color.parseColor("#1F2329"));
        edit.setSingleLine(true);
        GradientDrawable editBg = new GradientDrawable();
        editBg.setShape(GradientDrawable.RECTANGLE);
        editBg.setColor(Color.WHITE);
        editBg.setCornerRadius(dp(ctx, 10));
        editBg.setStroke(1, Color.parseColor("#DDE1E6"));
        edit.setBackground(editBg);
        edit.setPadding(dp(ctx, 10), dp(ctx, 8), dp(ctx, 10), dp(ctx, 8));
        bar.addView(edit);

        TextView send = new TextView(ctx);
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(dp(ctx, 60), dp(ctx, 38));
        sl.setMarginStart(dp(ctx, 8));
        send.setLayoutParams(sl);
        send.setText("发送");
        send.setGravity(Gravity.CENTER);
        send.setTextColor(Color.WHITE);
        send.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
        GradientDrawable sendBg = new GradientDrawable();
        sendBg.setShape(GradientDrawable.RECTANGLE);
        sendBg.setColor(Color.parseColor("#07C160"));
        sendBg.setCornerRadius(dp(ctx, 10));
        send.setBackground(sendBg);
        send.setOnClickListener(v -> {
            String s = edit.getText().toString().trim();
            if (!s.isEmpty()) onSend.accept(s);
        });
        bar.addView(send);
        root.addView(bar);

        TextView open = new TextView(ctx);
        LinearLayout.LayoutParams ol = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        ol.topMargin = dp(ctx, 8);
        open.setLayoutParams(ol);
        open.setText("打开完整会话 →");
        open.setGravity(Gravity.CENTER);
        open.setTextColor(Color.parseColor("#576B95"));
        open.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
        open.setPadding(0, dp(ctx, 6), 0, dp(ctx, 2));
        open.setOnClickListener(v -> onOpen.run());
        root.addView(open);

        return new Handle(ctx, root, emptyView, slots);
    }


    private static TextView makeEmptyView(Context ctx) {
        TextView empty = new TextView(ctx);
        LinearLayout.LayoutParams el = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        el.topMargin = dp(ctx, 12);
        empty.setLayoutParams(el);
        empty.setText("暂无消息记录");
        empty.setGravity(Gravity.CENTER);
        empty.setTextColor(Color.parseColor("#8A9099"));
        empty.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        empty.setPadding(0, dp(ctx, 12), 0, dp(ctx, 12));
        return empty;
    }

    private static TextView makeMsgView(Context ctx) {
        TextView msg = new TextView(ctx);
        LinearLayout.LayoutParams ml = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        ml.topMargin = dp(ctx, 8);
        msg.setLayoutParams(ml);
        msg.setTextIsSelectable(true);
        msg.setTextColor(Color.parseColor("#4B515B"));
        msg.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        msg.setMaxLines(3);
        msg.setEllipsize(TextUtils.TruncateAt.END);
        GradientDrawable msgBg = new GradientDrawable();
        msgBg.setShape(GradientDrawable.RECTANGLE);
        msgBg.setColor(Color.WHITE);
        msgBg.setCornerRadius(dp(ctx, 10));
        msgBg.setStroke(1, Color.parseColor("#ECEEF1"));
        msg.setBackground(msgBg);
        msg.setPadding(dp(ctx, 10), dp(ctx, 8), dp(ctx, 10), dp(ctx, 8));
        return msg;
    }

    /** 最近 5 条写进已有槽位；空历史显占位（7.2）。只改字/显隐，不拆装视图。 */
    private static void renderInto(Context ctx, TextView emptyView, TextView[] slots,
                                   List<BubbleHistory.Msg> history) {
        java.util.List<BubbleHistory.Msg> shown = new java.util.ArrayList<>();
        if (history != null) {
            int start = Math.max(0, history.size() - 5);
            for (int i = start; i < history.size(); i++) {
                BubbleHistory.Msg m = history.get(i);
                String body = BubbleHistory.cleanBody(m.title, m.body).replace('\n', ' ').trim();
                if (!TextUtils.isEmpty(m.title) && !body.startsWith(m.title)) {
                    body = m.title + "：" + body;
                }
                if (!TextUtils.isEmpty(body)) shown.add(new BubbleHistory.Msg(m.title, body, m.when));
            }
        }
        emptyView.setVisibility(shown.isEmpty() ? View.VISIBLE : View.GONE);
        for (int i = 0; i < slots.length; i++) {
            if (i >= shown.size()) {
                slots[i].setVisibility(View.GONE);
                continue;
            }
            BubbleHistory.Msg m = shown.get(i);
            String time = new java.text.SimpleDateFormat("HH:mm", java.util.Locale.CHINA)
                    .format(new java.util.Date(m.when));
            String text = Prefs.richEmoji(ctx) ? RichContent.restoreEmoji(m.body) : m.body;
            CharSequence next = Prefs.richMarkdown(ctx)
                    ? android.text.TextUtils.concat(time + "  ", RichContent.renderMarkdown(text))
                    : time + "  " + text;
            if (!next.toString().equals(slots[i].getText().toString())) {
                slots[i].setText(next);
            }
            slots[i].setVisibility(View.VISIBLE);
        }
    }

    private static Drawable circular(Context ctx, Drawable src, int size) {
        try {
            Bitmap bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(bmp);
            src.mutate().setBounds(0, 0, size, size);
            src.draw(c);
            Bitmap out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
            Canvas oc = new Canvas(out);
            Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            paint.setShader(new BitmapShader(bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP));
            oc.drawCircle(size / 2f, size / 2f, size / 2f, paint);
            return new BitmapDrawable(ctx.getResources(), out);
        } catch (Throwable ignored) {
            return src;
        }
    }
}
