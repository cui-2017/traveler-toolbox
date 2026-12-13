package com.cui.gate;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.text.InputType;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/** 所有浮层的构造：闸门表单、计时条、到点提示条、续时卡片。全部纯代码，零资源依赖。 */
public class Overlays {

    public static final String[][] PURPOSES = {
            {"relax", "放松一下"},
            {"learn", "查点东西"},
            {"contact", "找人 / 回消息"},
            {"other", "其他"}
    };
    public static final int[] BUDGETS = {5, 10, 20, 30};

    static final int BG = 0xF21C1C1C;
    static final int CARD = 0xFF262626;
    static final int TXT = 0xFFF2F2F2;
    static final int SUB = 0xFF9E9E9E;
    static final int ACCENT = 0xFF4C8DFF;
    static final int WARN = 0xFFFF5A5A;

    public interface OnEnter {
        void onEnter(String purposeId, String purposeLabel, String note, int budgetMin);
    }

    public interface OnAction {
        void run();
    }

    // ---------- 小工具 ----------

    static int dp(Context c, float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, c.getResources().getDisplayMetrics());
    }

    static GradientDrawable round(int color, int radiusDp, Context c) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(c, radiusDp));
        return d;
    }

    static TextView pill(Context c, String text) {
        TextView t = new TextView(c);
        t.setText(text);
        t.setTextColor(TXT);
        t.setTextSize(15);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(c, 16), dp(c, 12), dp(c, 16), dp(c, 12));
        t.setBackground(round(0xFF333333, 12, c));
        return t;
    }

    static void selected(TextView t, boolean on, Context c) {
        t.setBackground(round(on ? ACCENT : 0xFF333333, 12, c));
        t.setTextColor(on ? 0xFF0B0B0B : TXT);
    }

    /**
     * 自定义时长：只有 1–120 的纯数字才算数，其余（空、字母、0、121、000）一律返回 0。
     * 返回 0 即「没填 / 不合法」，调用方据此禁掉「进入」。
     */
    static int parseBudget(CharSequence s) {
        if (s == null) return 0;
        String t = s.toString().trim();
        if (t.length() == 0 || t.length() > 3) return 0;
        int v = 0;
        for (int i = 0; i < t.length(); i++) {
            char ch = t.charAt(i);
            if (ch < '0' || ch > '9') return 0;
            v = v * 10 + (ch - '0');
        }
        return (v >= 1 && v <= 120) ? v : 0;
    }

    // ---------- 闸门 ----------

    public static View gate(Context c, String appLabel, String lastText, final OnEnter onEnter, final OnAction onCancel) {
        return gate(c, appLabel, lastText, null, null, onEnter, onCancel);
    }

    /**
     * 同一张闸门，但标题和主按钮文案可以换。
     * 网页会话用它：标题说「在电脑上看」，按钮说「开始倒计时」——
     * 表单本身一个字都不改，视觉与 App 会话完全一致。
     */
    public static View gate(Context c, String appLabel, String lastText, String titleOverride,
                            String goOverride, final OnEnter onEnter, final OnAction onCancel) {
        final String[] chosen = {null, null};   // [0]=purposeId [1]=label
        final int[] budget = {0};
        final Runnable[] refreshGo = new Runnable[1];
        final ViewGroup[] chosenPanel = new ViewGroup[1];
        final EditText[] customRef = new EditText[1];

        FrameLayout root = new FrameLayout(c);
        root.setBackgroundColor(BG);
        root.setClickable(true);
        root.setFocusableInTouchMode(true);
        root.setOnKeyListener(new View.OnKeyListener() {
            @Override public boolean onKey(View v, int keyCode, android.view.KeyEvent e) {
                if (keyCode == android.view.KeyEvent.KEYCODE_BACK && e.getAction() == android.view.KeyEvent.ACTION_UP) {
                    onCancel.run();   // 返回键 = 退出闸门，绝不能把人锁在这里
                    return true;
                }
                return false;
            }
        });

        LinearLayout box = new LinearLayout(c);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(c, 22), dp(c, 26), dp(c, 22), dp(c, 20));
        box.setBackground(round(CARD, 20, c));

        // 键盘弹起 / 小屏 / 放大字号时卡片会高过一屏，必须能滚，否则「进入」被键盘挡住滚不回来
        LinearLayout center = new LinearLayout(c);
        center.setGravity(Gravity.CENTER);
        // 不用固定像素宽：横屏建的门转到竖屏会被左右裁掉。用 MATCH_PARENT + 边距，实时跟随容器
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.leftMargin = dp(c, 14);
        blp.rightMargin = dp(c, 14);
        center.addView(box, blp);
        android.widget.ScrollView sc = new android.widget.ScrollView(c);
        sc.setFillViewport(true);                  // 内容不满一屏时撑满 → 卡片仍然居中
        sc.setVerticalScrollBarEnabled(false);
        sc.addView(center, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(sc, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        TextView title = new TextView(c);
        title.setText(titleOverride != null && titleOverride.length() > 0
                ? titleOverride : ("这次打开" + appLabel + "，是干什么？"));
        title.setTextColor(TXT);
        title.setTextSize(19);
        title.getPaint().setFakeBoldText(true);
        box.addView(title);

        TextView hint = new TextView(c);
        hint.setText("选一个用途（或自己写一个），再选预计多久。时长可以点固定档位，也可以点「自定义」自己填 1–120 分钟。");
        hint.setTextColor(SUB);
        hint.setTextSize(13);
        hint.setPadding(0, dp(c, 6), 0, dp(c, 14));
        box.addView(hint);

        // 用途
        LinearLayout grid = new LinearLayout(c);
        grid.setOrientation(LinearLayout.VERTICAL);
        for (int i = 0; i < PURPOSES.length; i += 2) {
            LinearLayout row = new LinearLayout(c);
            row.setOrientation(LinearLayout.HORIZONTAL);
            for (int j = i; j < i + 2 && j < PURPOSES.length; j++) {
                final int idx = j;
                final TextView p = pill(c, PURPOSES[j][1]);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                lp.setMargins(dp(c, 0), dp(c, 4), dp(c, 8), dp(c, 4));
                if (j % 2 == 1) lp.rightMargin = 0;
                row.addView(p, lp);
                p.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        // 点固定选项 = 改用这个，把自定义输入清掉，别让两个"已选"同时存在
                        if (customRef[0] != null && customRef[0].getText() != null
                                && customRef[0].getText().length() > 0) {
                            customRef[0].setText("");
                        }
                        chosen[0] = PURPOSES[idx][0];
                        chosen[1] = PURPOSES[idx][1];
                        refreshSelection((ViewGroup) v.getParent().getParent(), chosen[0], c);
                        if (refreshGo[0] != null) refreshGo[0].run();   // 先选时长再选用途也要能亮
                    }
                });
            }
            grid.addView(row);
        }
        box.addView(grid);
        chosenPanel[0] = grid;

        // 自定义用途：不想用固定四个词，就自己写
        final EditText custom = new EditText(c);
        custom.setHint("或自己写一个用途（填了就用它）");
        custom.setHintTextColor(SUB);
        custom.setTextColor(TXT);
        custom.setTextSize(14);
        custom.setSingleLine(true);
        custom.setInputType(InputType.TYPE_CLASS_TEXT);
        custom.setBackground(round(0xFF1A1A1A, 10, c));
        custom.setPadding(dp(c, 12), dp(c, 10), dp(c, 12), dp(c, 10));
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.setMargins(0, dp(c, 10), 0, 0);
        box.addView(custom, clp);
        customRef[0] = custom;
        custom.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int d2) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int d2) { }
            @Override public void afterTextChanged(android.text.Editable e) {
                boolean typed = e != null && e.toString().trim().length() > 0;
                if (typed) {
                    chosen[0] = null;                       // 自定义优先，清掉固定选项的选中态
                    chosen[1] = null;
                    refreshSelectionAll(chosenPanel[0], c);
                }
                if (refreshGo[0] != null) refreshGo[0].run();
            }
        });

        // 备注
        EditText note = new EditText(c);
        note.setHint("一句备注（可留空）");
        note.setHintTextColor(SUB);
        note.setTextColor(TXT);
        note.setTextSize(14);
        note.setSingleLine(true);
        note.setInputType(InputType.TYPE_CLASS_TEXT);
        note.setBackground(round(0xFF1A1A1A, 10, c));
        note.setPadding(dp(c, 12), dp(c, 10), dp(c, 12), dp(c, 10));
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        nlp.setMargins(0, dp(c, 10), 0, dp(c, 16));
        box.addView(note, nlp);

        // 时长
        TextView bt = new TextView(c);
        bt.setText("预计看多久？");
        bt.setTextColor(TXT);
        bt.setTextSize(16);
        bt.getPaint().setFakeBoldText(true);
        box.addView(bt);

        // 自定义分钟：先建好对象，固定档的点击里要用它来清空（最后动谁算谁）
        final TextView customBtn = pill(c, "自定义");
        customBtn.setTextSize(13);
        customBtn.setPadding(dp(c, 12), dp(c, 9), dp(c, 12), dp(c, 9));

        final EditText customMin = new EditText(c);
        customMin.setHint("1–120 分钟");
        customMin.setHintTextColor(SUB);
        customMin.setTextColor(TXT);
        customMin.setTextSize(14);
        customMin.setSingleLine(true);
        customMin.setInputType(InputType.TYPE_CLASS_NUMBER);
        customMin.setBackground(round(0xFF1A1A1A, 10, c));
        customMin.setPadding(dp(c, 12), dp(c, 10), dp(c, 12), dp(c, 10));
        customMin.setVisibility(View.GONE);

        final TextView customTip = new TextView(c);
        customTip.setText("填 1–120 之间的整数，本次就按这个数计时。点上面的固定档位会清掉它。");
        customTip.setTextColor(SUB);
        customTip.setTextSize(12);
        customTip.setVisibility(View.GONE);

        LinearLayout brows = new LinearLayout(c);
        brows.setOrientation(LinearLayout.HORIZONTAL);
        brows.setPadding(0, dp(c, 8), 0, 0);
        for (int k = 0; k < BUDGETS.length; k++) {
            final int mins = BUDGETS[k];
            final TextView b = pill(c, mins + " 分钟");
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            lp.setMargins(0, 0, dp(c, 8), 0);
            if (k == BUDGETS.length - 1) lp.rightMargin = 0;
            brows.addView(b, lp);
            b.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    // 点了固定档：把自定义输入的分钟数清掉，两种「已选」不能同时存在
                    if (customMin.getText() != null && customMin.getText().length() > 0) {
                        customMin.setText("");
                    }
                    budget[0] = mins;
                    // 高亮与「能不能进入」都由 refreshGo 统一刷，避免两处各刷一套
                    if (refreshGo[0] != null) refreshGo[0].run();
                }
            });
        }
        box.addView(brows);

        // 第四个固定档后面接「自定义」，单独一行，避免五个胶囊挤一行放不下
        LinearLayout.LayoutParams cblp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cblp.setMargins(0, dp(c, 9), 0, 0);
        box.addView(customBtn, cblp);

        LinearLayout.LayoutParams cmlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cmlp.setMargins(0, dp(c, 9), 0, 0);
        box.addView(customMin, cmlp);

        LinearLayout.LayoutParams ctlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ctlp.setMargins(0, dp(c, 7), 0, 0);
        box.addView(customTip, ctlp);

        customBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                // 点开：在时长行下方展开输入框（不改变已选时长，输入合法值才算数）
                customMin.setVisibility(View.VISIBLE);
                customTip.setVisibility(View.VISIBLE);
                customMin.requestFocus();
                if (refreshGo[0] != null) refreshGo[0].run();
            }
        });

        customMin.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int d2) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int d2) { }
            @Override public void afterTextChanged(android.text.Editable e) {
                if (refreshGo[0] != null) refreshGo[0].run();
            }
        });

        if (lastText != null && lastText.length() > 0) {
            TextView last = new TextView(c);
            last.setText(lastText);
            last.setTextColor(SUB);
            last.setTextSize(12);
            last.setPadding(0, dp(c, 14), 0, 0);
            box.addView(last);
        }

        final TextView go = new TextView(c);
        go.setText(goOverride != null && goOverride.length() > 0 ? goOverride : ("进入" + appLabel));
        go.setTextSize(16);
        go.setGravity(Gravity.CENTER);
        go.setPadding(0, dp(c, 15), 0, dp(c, 15));
        go.getPaint().setFakeBoldText(true);
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        glp.setMargins(0, dp(c, 18), 0, 0);
        go.setBackground(round(0xFF2E2E2E, 14, c));
        go.setTextColor(0xFF6A6A6A);
        box.addView(go, glp);

        // 未选满时不可点：灰色 + 不响应。自定义分钟合法时优先用它（最后动谁算谁）
        refreshGo[0] = new Runnable() {
            @Override public void run() {
                String typed = custom.getText() == null ? "" : custom.getText().toString().trim();
                String typedMin = customMin.getText() == null ? "" : customMin.getText().toString().trim();
                boolean customOn = typedMin.length() > 0;
                int eff = customOn ? parseBudget(typedMin) : budget[0];

                boolean ok = (chosen[0] != null || typed.length() > 0) && eff >= 1 && eff <= 120;
                go.setEnabled(ok);
                go.setBackground(round(ok ? ACCENT : 0xFF2E2E2E, 14, c));
                go.setTextColor(ok ? 0xFF0B0B0B : 0xFF6A6A6A);

                // 写了自定义分钟 → 四个固定档的高亮全部取消；清空它则回到最后选的固定档
                for (int m = 0; m < brows.getChildCount(); m++) {
                    boolean on = !customOn && m < BUDGETS.length && BUDGETS[m] == budget[0];
                    selected((TextView) brows.getChildAt(m), on, c);
                }
                selected(customBtn, customOn && eff > 0, c);
                customTip.setTextColor(customOn && eff == 0 ? WARN : SUB);
            }
        };
        refreshGo[0].run();

        go.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                String typed = custom.getText() == null ? "" : custom.getText().toString().trim();
                String typedMin = customMin.getText() == null ? "" : customMin.getText().toString().trim();
                if (typed.length() == 0 && chosen[0] == null) {
                    // 明确告诉用户差什么，不要静默无响应
                    android.widget.Toast.makeText(c, "先选用途（或自己写一个），再选时长", android.widget.Toast.LENGTH_SHORT).show();
                    return;
                }
                int eff = typedMin.length() > 0 ? parseBudget(typedMin) : budget[0];
                if (eff < 1 || eff > 120) {
                    // 兜住 0 分钟 / 超 120 分钟：一个字都不能进会话
                    android.widget.Toast.makeText(c, "时长要选固定档位，或填 1–120 之间的整数",
                            android.widget.Toast.LENGTH_SHORT).show();
                    return;
                }
                String n = note.getText() == null ? "" : note.getText().toString().trim();
                if (n.length() > 20) n = n.substring(0, 20);
                if (typed.length() > 0) {
                    String label = typed.length() > 12 ? typed.substring(0, 12) : typed;
                    onEnter.onEnter("custom", label, n, eff);
                } else {
                    onEnter.onEnter(chosen[0], chosen[1], n, eff);
                }
            }
        });

        TextView cancel = new TextView(c);
        cancel.setText("算了，不看了");
        cancel.setTextColor(SUB);
        cancel.setTextSize(13);
        cancel.setGravity(Gravity.CENTER);
        cancel.setPadding(0, dp(c, 16), 0, dp(c, 6));
        box.addView(cancel);
        cancel.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { onCancel.run(); }
        });

        return root;
    }

    /** 用户自己写了用途：把固定选项的高亮全部清掉 */
    static void refreshSelectionAll(ViewGroup grid, Context c) {
        if (grid == null) return;
        for (int i = 0; i < grid.getChildCount(); i++) {
            View rowV = grid.getChildAt(i);
            if (!(rowV instanceof LinearLayout)) continue;
            LinearLayout row = (LinearLayout) rowV;
            for (int j = 0; j < row.getChildCount(); j++) {
                selected((TextView) row.getChildAt(j), false, c);
            }
        }
    }

    static void refreshSelection(ViewGroup grid, String purposeId, Context c) {
        for (int i = 0; i < grid.getChildCount(); i++) {
            View rowV = grid.getChildAt(i);
            if (!(rowV instanceof LinearLayout)) continue;
            LinearLayout row = (LinearLayout) rowV;
            for (int j = 0; j < row.getChildCount(); j++) {
                TextView p = (TextView) row.getChildAt(j);
                int idx = i * 2 + j;
                boolean on = idx < PURPOSES.length && PURPOSES[idx][0].equals(purposeId);
                selected(p, on, c);
            }
        }
    }

    // ---------- 计时指示器（球 / 胶囊） ----------

    /** 尺寸只有这里一份，Service 按它设窗口大小，两边永远一致 */
    public static final int BALL_DP = 48;
    public static final int PILL_W_DP = 96;
    public static final int PILL_H_DP = 32;

    static final int IND_BG = 0xE6262626;
    static final int IND_WARN_BG = 0xE64A1E1E;
    static final int IND_WARN_TXT = 0xFFFF8A8A;
    static final int DOT = 0xFF4C8DFF;
    static final int DOT_WARN = 0xFFFF5A5A;

    public static class Indicator {
        public View root;
        public TextView text;
        public View dot;      // 仅胶囊有
        public boolean pill;
    }

    static GradientDrawable shape(int color, boolean oval, int radiusDp, Context c) {
        GradientDrawable d = new GradientDrawable();
        if (oval) d.setShape(GradientDrawable.OVAL);
        else d.setCornerRadius(dp(c, radiusDp));
        d.setColor(color);
        return d;
    }

    /**
     * 球：48dp 圆心一个数字；胶囊：小圆点 + 一行字。
     * 只负责长相，文字与配色交给 indicatorState，点击/拖动由 Service 挂 OnTouchListener。
     */
    public static Indicator indicator(Context c, boolean pill) {
        Indicator it = new Indicator();
        it.pill = pill;
        if (pill) {
            LinearLayout row = new LinearLayout(c);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(c, 8), 0, dp(c, 6), 0);
            row.setBackground(shape(IND_BG, false, 16, c));

            it.dot = new View(c);
            it.dot.setBackground(shape(DOT, true, 0, c));
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dp(c, 6), dp(c, 6));
            dlp.rightMargin = dp(c, 5);
            row.addView(it.dot, dlp);

            it.text = new TextView(c);
            it.text.setTextColor(TXT);
            it.text.setTextSize(11);
            it.text.setSingleLine(true);
            it.text.setEllipsize(TextUtils.TruncateAt.END);
            it.text.setTextScaleX(0.92f);   // 96dp 里要装下「放松 · 12/10」，稍微压一点字宽
            row.addView(it.text, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            it.root = row;
        } else {
            FrameLayout f = new FrameLayout(c);
            f.setBackground(shape(IND_BG, true, 0, c));

            it.text = new TextView(c);
            it.text.setTextColor(TXT);
            it.text.setTextSize(13);
            it.text.setGravity(Gravity.CENTER);
            it.text.setSingleLine(true);
            it.text.setEllipsize(TextUtils.TruncateAt.END);
            it.text.getPaint().setFakeBoldText(true);
            f.addView(it.text, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER));
            it.root = f;
        }
        return it;
    }

    /** 常态 12′；过了承诺时间变 12/10 并整体转红（判断源是单调时钟，不在这里做） */
    public static void indicatorState(Context c, Indicator it, String purpose, int usedMin, int budgetMin, boolean warn) {
        if (it == null) return;
        String num = warn ? (usedMin + "/" + budgetMin) : (usedMin + "′");
        String name = (purpose == null || purpose.length() == 0) ? "本次" : purpose;
        if (it.pill) {
            it.text.setText(name + " · " + num);
            it.text.setTextSize(warn ? 10 : 11);   // 超时那串更长，缩 1sp 才不省略
            it.text.setTextColor(warn ? IND_WARN_TXT : TXT);
            it.root.setBackground(shape(warn ? IND_WARN_BG : IND_BG, false, 16, c));
            if (it.dot != null) it.dot.setBackground(shape(warn ? DOT_WARN : DOT, true, 0, c));
        } else {
            it.text.setText(num);
            it.text.setTextColor(warn ? IND_WARN_TXT : TXT);
            it.root.setBackground(shape(warn ? IND_WARN_BG : IND_BG, true, 0, c));
        }
    }

    // ---------- 计时条 ----------

    public static class Bar {
        public View root;
        public TextView label;
        public TextView plus;
        public TextView end;
    }

    public static Bar bar(Context c, String appLabel, OnAction onPlus, OnAction onEnd) {
        Bar b = new Bar();
        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(c, 14), dp(c, 8), dp(c, 8), dp(c, 8));
        row.setBackground(round(0xE61C1C1C, 16, c));

        b.label = new TextView(c);
        b.label.setTextColor(TXT);
        b.label.setTextSize(13);
        b.label.setSingleLine(true);
        b.label.setEllipsize(TextUtils.TruncateAt.END);
        row.addView(b.label, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        b.plus = pill(c, "＋5");
        b.plus.setTextSize(12);
        b.plus.setPadding(dp(c, 10), dp(c, 6), dp(c, 10), dp(c, 6));
        LinearLayout.LayoutParams p2 = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p2.setMargins(0, 0, dp(c, 6), 0);
        row.addView(b.plus, p2);
        b.plus.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { onPlus.run(); }
        });

        b.end = pill(c, "结束");
        b.end.setTextSize(12);
        b.end.setBackground(round(0xFF3A2A2A, 12, c));
        b.end.setPadding(dp(c, 10), dp(c, 6), dp(c, 10), dp(c, 6));
        row.addView(b.end);
        b.end.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { onEnd.run(); }
        });

        b.root = row;
        return b;
    }

    // ---------- 到点提示条（A） ----------

    public static View strip(Context c, String text, OnAction onPlus, OnAction onEnd, OnAction onDismiss) {
        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(c, 14), dp(c, 10), dp(c, 10), dp(c, 10));
        row.setBackground(round(0xF2322424, 14, c));

        TextView t = new TextView(c);
        t.setText(text);
        t.setTextColor(0xFFFFD8D8);
        t.setTextSize(13);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        row.addView(t, lp);

        TextView plus = pill(c, "＋5 分钟");
        plus.setTextSize(12);
        plus.setPadding(dp(c, 10), dp(c, 6), dp(c, 10), dp(c, 6));
        LinearLayout.LayoutParams p2 = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p2.setMargins(0, 0, dp(c, 6), 0);
        row.addView(plus, p2);
        plus.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { onPlus.run(); }
        });

        TextView end = pill(c, "结束");
        end.setTextSize(12);
        end.setPadding(dp(c, 10), dp(c, 6), dp(c, 10), dp(c, 6));
        row.addView(end);
        end.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { onEnd.run(); }
        });

        return row;
    }

    // ---------- 续时卡片（B） ----------

    public static View card(Context c, String title, String sub, boolean canExtend, OnAction onPlus, OnAction onEnd) {
        FrameLayout root = new FrameLayout(c);
        root.setBackgroundColor(Color.TRANSPARENT);
        root.setClickable(false);

        LinearLayout box = new LinearLayout(c);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(c, 22), dp(c, 22), dp(c, 22), dp(c, 18));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        box.setBackground(round(0xFF262626, 20, c));
        root.addView(box, lp);

        TextView t = new TextView(c);
        t.setText(title);
        t.setTextColor(TXT);
        t.setTextSize(18);
        t.getPaint().setFakeBoldText(true);
        box.addView(t);

        TextView s = new TextView(c);
        s.setText(sub);
        s.setTextColor(SUB);
        s.setTextSize(13);
        s.setPadding(0, dp(c, 8), 0, dp(c, 18));
        box.addView(s);

        if (canExtend) {
            TextView plus = pill(c, "再看 5 分钟");
            plus.setBackground(round(ACCENT, 14, c));
            plus.setTextColor(0xFF0B0B0B);
            plus.setPadding(0, dp(c, 14), 0, dp(c, 14));
            LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            plp.setMargins(0, 0, 0, dp(c, 10));
            box.addView(plus, plp);
            plus.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { onPlus.run(); }
            });
        }

        TextView end = pill(c, "结束");
        end.setBackground(round(0xFF3A3A3A, 14, c));
        end.setPadding(0, dp(c, 14), 0, dp(c, 14));
        box.addView(end, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        end.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { onEnd.run(); }
        });

        return root;
    }

    static List<String> labels() {
        List<String> l = new ArrayList<>();
        for (String[] p : PURPOSES) l.add(p[1]);
        return l;
    }
}
