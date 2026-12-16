package com.cui.gate;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 主页：底部四栏（应用 / 网页 / 统计 / 设置）。
 * 纯 framework View 拼装，无 AndroidX / 无布局文件；每栏各带一个 ScrollView，切换只换内容区。
 * 统计口径与 SessionStore.Session 的 isHonest / overPromisedMin / actualMin 保持一致，
 * exitReason == "forceEnd" 的记录（关总开关、试弹结算产生的）不计入。
 * 网页会话（kind=web）与应用会话合并统计，不分类显示。
 */
public class MainActivity extends Activity {

    private static final int TAB_APPS = 0;
    private static final int TAB_WEB = 1;
    private static final int TAB_STATS = 2;
    private static final int TAB_SETTINGS = 3;
    private static final String[] TAB_TITLES = {"应用", "网页", "统计", "设置"};

    private static final int BLUE = 0xFF4C8DFF;
    private static final int FG = 0xFFF2F2F2;
    private static final int BODY = 0xFFBDBDBD;
    private static final int DIM = 0xFF8A8A8A;
    private static final int FAINT = 0xFF757575;
    private static final int BG = 0xFF121212;
    private static final int CARD = 0xFF1E1E1E;
    private static final int HAIR = 0xFF222222;
    private static final int INNER_HAIR = 0xFF222222;
    private static final int WARN = 0xFFFF5A5A;

    /** 当前栏；切换时只重建内容区 */
    private int tab = TAB_APPS;

    /** 「应用」栏的排序模式：临时 UI 状态，不进 SharedPreferences，切栏即退出 */
    private boolean sorting;

    private TextView titleView;
    /** 无障碍未开启时的红色提示条 */
    private View accBanner;
    private LinearLayout summaryHost;
    /** 当前会话卡（仅在有会话时显示），位置在小结卡之上 */
    private LinearLayout activeHost;
    private FrameLayout host;
    /** 当前栏的 ScrollView，用于「切回来就滚到顶部」 */
    private ScrollView currentScroll;

    private final TextView[] navText = new TextView[TAB_TITLES.length];
    private final View[] navMark = new View[TAB_TITLES.length];

    /** 上次结束的小结只展示一次，避免 onResume 反复出现 */
    private boolean summaryShown;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);

        // ---------- 顶部：标题 + 无障碍提示条 + 一次性小结 ----------
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.VERTICAL);
        header.setPadding(dp(20), dp(22), dp(20), dp(10));

        titleView = new TextView(this);
        titleView.setTextColor(FG);
        titleView.setTextSize(25);
        titleView.getPaint().setFakeBoldText(true);
        header.addView(titleView);

        accBanner = banner();
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.topMargin = dp(12);
        header.addView(accBanner, blp);

        // 当前会话卡：通知形态下浮层不在屏幕上，这里是唯一的入口
        activeHost = new LinearLayout(this);
        activeHost.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams actlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        actlp.topMargin = dp(10);
        header.addView(activeHost, actlp);

        summaryHost = new LinearLayout(this);
        summaryHost.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = dp(10);
        header.addView(summaryHost, slp);

        root.addView(header, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // ---------- 中间：内容区（三栏共用这一个容器） ----------
        host = new FrameLayout(this);
        root.addView(host, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // ---------- 底部：三栏导航 ----------
        root.addView(navBar(), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        setContentView(root);

        // 进程被杀可能留下 endAt=0 的记录，先收尾，避免列表出现假的「进行中」
        new SessionStore(this).closeOrphans();
        installCrashLogger();

        // 通知权限等视图挂上之后再要：个别 ROM 在 setContentView 之前弹会被丢掉
        root.post(new Runnable() {
            @Override public void run() { askNotifyOnce(); }
        });
    }

    /** 通知权限是网页计时的命门：网页会话只用通知，没权限就看不到。安装后要一次 */
    private void askNotifyOnce() {
        try {
            if (android.os.Build.VERSION.SDK_INT < 33) return;
            if (checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                    == PackageManager.PERMISSION_GRANTED) return;
            SessionStore st = new SessionStore(this);
            if (st.notifyAsked()) return;      // 只问一次，别每次冷启动都弹
            st.setNotifyAsked(true);
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 1002);
        } catch (Exception ignored) {
        }
    }

    /** 永久拒绝后，系统不再弹框；只能把人送到通知设置页 */
    private void openNotifySettings() {
        try {
            Intent i = new Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, getPackageName())
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Exception e) {
            toast("去系统设置 → 应用 → 闸口 → 通知，手动打开");
        }
    }

    private boolean canPostNotify() {
        try {
            android.app.NotificationManager nm =
                    (android.app.NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm == null || !nm.areNotificationsEnabled()) return false;
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                return checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                        == PackageManager.PERMISSION_GRANTED;
            }
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private void installCrashLogger() {
        final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
            @Override public void uncaughtException(Thread t, Throwable e) {
                try {
                    java.io.File f = new java.io.File(getExternalFilesDir(null), "last_crash.txt");
                    java.io.PrintWriter pw = new java.io.PrintWriter(f);
                    pw.println(new java.util.Date().toString());
                    pw.println("thread=" + t.getName());
                    e.printStackTrace(pw);
                    pw.close();
                } catch (Throwable ignored) {
                }
                if (prev != null) prev.uncaughtException(t, e);
                else {
                    android.os.Process.killProcess(android.os.Process.myPid());
                    System.exit(10);
                }
            }
        });
    }

    /** 读上次崩溃；没有就返回空串 */
    private String lastCrash() {
        try {
            java.io.File f = new java.io.File(getExternalFilesDir(null), "last_crash.txt");
            if (!f.exists()) return "";
            java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader(f));
            StringBuilder sb = new StringBuilder();
            String line;
            int n = 0;
            while ((line = r.readLine()) != null && n++ < 30) sb.append(line).append('\n');
            r.close();
            return sb.toString();
        } catch (Throwable e) {
            return "";
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        render();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        // 通知权限刚授予：补发一次常驻通知，不用等下一次 tick
        if (requestCode == 1002) {
            GateService.applyShape();   // web 会话本该用通知，拿到权限立刻切过去
            render();
            return;
        }
        if (requestCode == 1001) {
            boolean granted = grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED;
            // 授权结果决定落哪个形态：给了就真用通知，拒了就退回小球
            new SessionStore(this).setShape(granted ? SessionStore.SHAPE_NOTIFY : SessionStore.SHAPE_BALL);
            GateService.applyShape();
            render();
        }
    }

    // ---------- 渲染 ----------

    private void render() {
        SessionStore store = new SessionStore(this);
        // 排序模式只属于「应用」栏，离开就退出，免得回来时行是对齐的却点不动
        if (tab != TAB_APPS) sorting = false;

        titleView.setText(TAB_TITLES[tab]);
        accBanner.setVisibility(GateService.isRunning() ? View.GONE : View.VISIBLE);
        renderActive();
        renderSummary();
        updateNav();

        // 每次切换都清空容器再放新内容：旧栏的 View 全部断开，不会堆在内存里
        host.removeAllViews();
        currentScroll = null;

        LinearLayout col;
        if (tab == TAB_APPS) col = buildApps(store);
        else if (tab == TAB_WEB) col = buildWeb(store);
        else if (tab == TAB_STATS) col = buildStats(store);
        else col = buildSettings(store);

        currentScroll = wrapScroll(col);
        host.addView(currentScroll, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private void switchTab(int index) {
        if (index == tab) {
            // 再点当前栏：只回到顶部，不重建
            if (currentScroll != null) currentScroll.scrollTo(0, 0);
            return;
        }
        tab = index;
        if (index != TAB_APPS) sorting = false;   // 换栏即退出排序模式
        render();   // 新建的 ScrollView 自然在顶部
    }

    private void updateNav() {
        for (int i = 0; i < TAB_TITLES.length; i++) {
            boolean on = i == tab;
            navText[i].setTextColor(on ? BLUE : DIM);
            navText[i].getPaint().setFakeBoldText(on);
            navText[i].invalidate();
            navMark[i].setBackgroundColor(on ? BLUE : 0x00000000);
        }
    }

    // ---------- 顶部骨架 ----------

    private View banner() {
        TextView t = new TextView(this);
        t.setText("无障碍服务没开启 · 点这里去开启");
        t.setTextColor(0xFFFFD8D8);
        t.setTextSize(13);
        t.setPadding(dp(14), dp(11), dp(14), dp(11));
        t.setClickable(true);
        GradientDrawable g = new GradientDrawable();
        g.setColor(0xFF3A1C1C);
        g.setCornerRadius(dp(10));
        g.setStroke(dp(1), WARN);
        t.setBackground(g);
        t.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { openAccessibilitySettings(); }
        });
        return t;
    }

    /** 底部四栏等宽可点项：上方 2dp 高亮短线 + 文字变色加粗 */
    private View navBar() {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setBackgroundColor(0xFF151515);

        View topHair = new View(this);
        topHair.setBackgroundColor(HAIR);
        wrap.addView(topHair, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1));

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < TAB_TITLES.length; i++) {
            final int index = i;

            LinearLayout item = new LinearLayout(this);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setGravity(Gravity.CENTER);
            item.setPadding(0, dp(7), 0, dp(7));
            item.setMinimumHeight(dp(52));
            item.setClickable(true);

            View mark = new View(this);
            LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(dp(22), dp(2));
            mlp.bottomMargin = dp(6);
            item.addView(mark, mlp);
            navMark[i] = mark;

            TextView label = new TextView(this);
            label.setText(TAB_TITLES[i]);
            label.setTextSize(13);
            label.setGravity(Gravity.CENTER);
            item.addView(label, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            navText[i] = label;

            item.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { switchTab(index); }
            });

            bar.addView(item, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        wrap.addView(bar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return wrap;
    }

    private boolean summaryRendered;   // 决定过一次就不再动 header，否则切栏会把卡清掉

    private void renderSummary() {
        if (summaryRendered) return;
        summaryRendered = true;
        Intent in = getIntent();
        final String summary = in == null ? null : in.getStringExtra("summary");
        if (summary == null || summary.length() == 0) return;
        summaryHost.addView(summaryBox(summary));
        try {
            setIntent(new Intent());   // 消费掉 extra，onResume 重绘时不再重复
        } catch (Exception ignored) {
        }
    }

    // ---------- 栏一：应用 ----------

    private LinearLayout buildApps(final SessionStore store) {
        LinearLayout col = column();
        final List<String> targets = store.getTargets();
        final List<SessionStore.Session> all = store.loadSessions();
        final long dayStart = todayStart();

        // 标题行：左边标题，右边「排序 / 完成」
        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView title = heading("已拦的 " + targets.size() + " 个应用");
        titleRow.addView(title, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        if (targets.isEmpty()) {
            sorting = false;   // 没东西可排，别留个进不去的状态
        } else {
            TextView sortBtn = new TextView(this);
            sortBtn.setText(sorting ? "完成" : "排序");
            sortBtn.setTextColor(sorting ? BLUE : 0xFF6F9EE8);
            sortBtn.setTextSize(13);
            sortBtn.setPadding(dp(10), dp(6), dp(2), dp(6));
            sortBtn.setClickable(true);
            sortBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    sorting = !sorting;   // 只是 UI 状态，不写库
                    rerenderKeepScroll();
                }
            });
            titleRow.addView(sortBtn, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        col.addView(titleRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        if (sorting) {
            col.addView(note("拖动右侧「≡」调整顺序"));
        } else {
            col.addView(note("打开这些应用前，会先问你一句「干什么、看多久」。点一下马上试弹，长按可以从列表移除。"));
        }

        if (targets.isEmpty()) {
            col.addView(emptyBox("还没有选任何应用",
                    "先加一个你最常刷的。闸口只在你打开它的时候问一句，不拦、不锁屏。"));
        } else {
            for (int i = 0; i < targets.size(); i++) {
                final String pkg = targets.get(i);
                col.addView(appRow(pkg, todaySubtitle(all, pkg, dayStart), i, targets, store));
                if (i < targets.size() - 1) col.addView(hairline());
            }
        }

        Button add = btn("＋ 添加应用");
        add.setEnabled(!sorting);              // 排序时禁掉，不只是看起来灰
        add.setAlpha(sorting ? 0.4f : 1f);
        add.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                startActivity(new Intent(MainActivity.this, AppPickerActivity.class));
            }
        });
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(50));
        alp.topMargin = dp(18);
        col.addView(add, alp);
        return col;
    }

    /** 副标题：今天 N 次 · 共 M 分钟；今天没用过则「今天还没用」（同一天多次累加） */
    private String todaySubtitle(List<SessionStore.Session> all, String pkg, long dayStart) {
        int cnt = 0;
        float sum = 0f;
        for (SessionStore.Session s : all) {
            if (!pkg.equals(s.appPkg)) continue;
            if (s.endAt <= 0 || s.startAt < dayStart) continue;
            if ("forceEnd".equals(s.exitReason)) continue;
            cnt++;
            sum += s.actualMin();
        }
        if (cnt <= 0) return "今天还没用";
        return "今天 " + cnt + " 次 · 共 " + Math.round(sum) + " 分钟";
    }

    /**
     * 行：图标 34dp + 应用名 + 副标题；点 = 试弹，长按 = 移除。
     * 排序模式下右侧换成「≡」把手，且整行点击/长按都不挂监听器（真正失效，不是藏起来）。
     */
    private View appRow(final String pkg, String subtitle, final int index,
                        final List<String> targets, final SessionStore store) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(2), dp(12), dp(2), dp(12));
        row.setTag(Integer.valueOf(index));   // 行与 targets 下标的对应关系

        ImageView icon = new ImageView(this);
        try {
            Drawable d = getPackageManager().getApplicationIcon(pkg);
            icon.setImageDrawable(d);
        } catch (Exception ignored) {
        }
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(dp(34), dp(34));
        ilp.rightMargin = dp(12);
        row.addView(icon, ilp);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);

        TextView name = new TextView(this);
        name.setTextSize(15);
        String label = labelOf(pkg);
        if (label != null) {
            name.setText(label);
            name.setTextColor(0xFFE8E8E8);
        } else {
            name.setText("（未安装或已隐藏）");
            name.setTextColor(DIM);
        }
        name.setSingleLine(true);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        col.addView(name);

        TextView sub = new TextView(this);
        sub.setSingleLine(true);
        sub.setEllipsize(android.text.TextUtils.TruncateAt.END);
        sub.setText(subtitle);
        sub.setTextColor(DIM);
        sub.setTextSize(12);
        sub.setPadding(0, dp(3), 0, 0);
        col.addView(sub);

        row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        if (sorting) {
            // 拖动手势由把手独占：行本身既不可点也不可长按，避免拖到一半被 click 抢走
            row.setClickable(false);
            row.setLongClickable(false);
            row.addView(dragHandle(row, index, targets, store));
        } else {
            row.setClickable(true);
            row.setLongClickable(true);

            TextView go = new TextView(this);
            go.setText("试弹 ›");
            go.setTextColor(0xFF6F9EE8);
            go.setTextSize(12);
            go.setPadding(dp(8), 0, 0, 0);
            row.addView(go);

            row.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { tryGate(pkg); }
            });
            row.setOnLongClickListener(new View.OnLongClickListener() {
                @Override public boolean onLongClick(View v) {
                    confirmRemove(pkg);
                    return true;
                }
            });
        }
        // 宽度必须撑满：列表列是 weight=1，父容器 WRAP 时它会被量成 0
        row.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return row;
    }

    /**
     * 「≡」把手：自己处理触摸，不引 ItemTouchHelper。
     * 行间基准取「被拖行自己的 height + 1px 分隔线」——行高可能不同（有没有副标题）。
     * 拖动过程中只改 translation，不重建列表（重建会丢 touch target），松手才重建一次。
     */
    private View dragHandle(final LinearLayout row, final int index,
                            final List<String> targets, final SessionStore store) {
        TextView h = new TextView(this);
        h.setText("≡");
        h.setTextColor(0xFF9E9E9E);
        h.setTextSize(20);
        h.setGravity(Gravity.CENTER);
        h.setPadding(dp(12), dp(6), dp(2), dp(6));
        h.setClickable(true);

        h.setOnTouchListener(new View.OnTouchListener() {
            /** 按下时的屏幕 Y，以及这一行的行距（height + 1px 分隔线） */
            private float downRawY;
            private int pitch;

            @Override public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        if (row.getHeight() <= 0) return true;   // 还没测量出高度：pitch 会退化成 1，别让它算
                        downRawY = e.getRawY();
                        pitch = row.getHeight() + 1;   // +1 是 hairline 的 1px
                        if (row.getParent() != null) {
                            // 别让外层 ScrollView 把竖向拖动当成滚动截走
                            row.getParent().requestDisallowInterceptTouchEvent(true);
                        }
                        return true;

                    case MotionEvent.ACTION_MOVE: {
                        if (pitch <= 0) return true;
                        row.setTranslationY(e.getRawY() - downRawY);   // 越界先照走，松手再夹
                        row.setAlpha(0.9f);
                        row.setElevation(dp(8));
                        return true;
                    }

                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL: {
                        float dy = e.getRawY() - downRawY;
                        // 先复位，否则重建后新行会带着旧位移
                        row.setTranslationY(0f);
                        row.setAlpha(1f);
                        row.setElevation(0f);
                        if (row.getParent() != null) {
                            row.getParent().requestDisallowInterceptTouchEvent(false);
                        }
                        if (pitch <= 0) {
                            toast("没拿到行高，再拖一次试试");
                            return true;
                        }
                        if (targets.size() <= 1) return true;   // 只有 1 个：不许动
                        int delta = Math.round(dy / pitch);
                        int to = index + delta;
                        if (to < 0) to = 0;
                        if (to > targets.size() - 1) to = targets.size() - 1;
                        if (to == index) return true;   // 没跨行：不写库、不重建

                        try {
                            List<String> list = new ArrayList<>(targets);
                            String moved = list.remove(index);
                            list.add(to, moved);
                            store.setTargets(list);
                            GateService.refreshTargets();
                            // 不能在触摸分发过程中重建视图树，推迟到下一轮消息
                            v.post(new Runnable() {
                                @Override public void run() { rerenderKeepScroll(); }
                            });
                        } catch (Exception ex) {
                            toast("排序没保存上：" + ex.getClass().getSimpleName());
                        }
                        return true;
                    }

                    default:
                        return false;
                }
            }
        });
        return h;
    }

    /** 重建当前栏并尽量保住滚动位置（拖动松手、切换排序模式后都靠它） */
    private void rerenderKeepScroll() {
        final int y = currentScroll == null ? 0 : currentScroll.getScrollY();
        render();
        final ScrollView sv = currentScroll;
        if (y > 0 && sv != null) {
            // 新视图还没布局，直接 scrollTo 会被夹回 0，等一帧
            sv.post(new Runnable() {
                @Override public void run() { sv.scrollTo(0, y); }
            });
        }
    }

    private void tryGate(final String pkg) {
        final SessionStore store = new SessionStore(this);
        if (!GateService.isRunning()) {
            toast("无障碍服务没在运行，先到「设置」栏开启它");
            return;
        }
        if (!store.isEnabled()) {
            toast("闸口总开关关着，先到「设置」栏打开");
            return;
        }
        startActivity(new Intent(this, GateActivity.class).putExtra("pkg", pkg));
    }

    private void confirmRemove(final String pkg) {
        final SessionStore store = new SessionStore(this);
        List<String> targets = store.getTargets();
        if (!targets.contains(pkg)) return;
        if (targets.size() <= 1) {
            // 至少留一个：全停用应该走总开关，而不是把列表清空
            toast("至少保留 1 个应用；想全部停掉，用「设置」里的总开关");
            return;
        }
        String label = labelOf(pkg);
        if (label == null) label = pkg;

        new AlertDialog.Builder(this)
                .setTitle("从列表移除「" + label + "」？")
                .setMessage("移除后打开它不会再被问一句。随时可以点「＋ 添加应用」加回来。")
                .setNegativeButton("取消", null)
                .setPositiveButton("移除", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        List<String> list = new ArrayList<>(store.getTargets());
                        list.remove(pkg);
                        store.setTargets(list);
                        GateService.refreshTargets();
                        GateService.dropSessionFor(pkg);   // 正在计时就结掉，别让它静默跑下去
                        toast("已移除，打开它不会再弹门");
                        rerenderKeepScroll();
                    }
                })
                .show();
    }

    // ---------- 栏二：网页 ----------

    /**
     * 网页栏：纯手动。列出站点，右侧「倒计时」→ 弹同一张闸门（用途 + 时长）→ 开始计时。
     * 不打开浏览器、不读地址栏、不检测前台，所以这里一个权限都不用要。
     */
    private LinearLayout buildWeb(final SessionStore store) {
        LinearLayout col = column();
        final List<SessionStore.Session> all = store.loadSessions();
        final long dayStart = todayStart();

        col.addView(note("在电脑上看的时候，这里点一下开始记"));

        if (!canPostNotify()) {
            TextView warn = new TextView(this);
            warn.setText("通知没开：网页计时只在通知里显示，锁屏就看不到了。点这里开启");
            warn.setTextColor(0xFFFF9E9E);
            warn.setTextSize(12.5f);
            warn.setPadding(dp(2), dp(2), dp(2), dp(10));
            warn.setClickable(true);
            warn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (new SessionStore(MainActivity.this).notifyAsked()) {
                        openNotifySettings();   // 已经问过还没开：只能去系统设置
                    }
                    else askNotifyOnce();
                }
            });
            col.addView(warn);
        }

        List<SessionStore.WebSite> sites = store.getWebSiteList();
        if (sites.isEmpty()) {
            col.addView(emptyBox("还没有网页站点",
                    "这一版内置了三个站点；站点清单会在下一版支持远程配置。"));
            return col;
        }

        LinearLayout list = card();
        int shown = 0;
        for (int i = 0; i < sites.size(); i++) {
            SessionStore.WebSite w = sites.get(i);
            if (!w.enabled) continue;            // 站点可被远程配置关掉，关掉的不渲染
            if (shown > 0) {
                View hair = new View(this);
                hair.setBackgroundColor(INNER_HAIR);
                list.addView(hair, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1));
            }
            list.addView(webRow(w, todaySiteSubtitle(all, w.host, dayStart)));
            shown++;
        }
        col.addView(list, cardLp());
        return col;
    }

    /** 副标题：域名 + 今天 N 次 · 共 M 分钟；没有记录就说「今天还没用」 */
    private String todaySiteSubtitle(List<SessionStore.Session> all, String host, long dayStart) {
        int cnt = 0;
        float sum = 0f;
        for (SessionStore.Session s : all) {
            if (!s.isWeb()) continue;
            if (host == null || !host.equals(s.siteHost)) continue;
            if (s.endAt <= 0 || s.startAt < dayStart) continue;
            if ("forceEnd".equals(s.exitReason)) continue;
            cnt++;
            sum += s.actualMin();
        }
        String stat = cnt <= 0 ? "今天还没用" : ("今天 " + cnt + " 次 · 共 " + Math.round(sum) + " 分钟");
        return host + "　" + stat;
    }

    /** 一行站点：名称 + 域名/今日统计，右侧「倒计时」按钮 */
    private View webRow(final SessionStore.WebSite site, String subtitle) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(2), dp(12), dp(2), dp(12));

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);

        TextView name = new TextView(this);
        name.setText(site.name);
        name.setTextColor(0xFFE8E8E8);
        name.setTextSize(15);
        name.setSingleLine(true);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        col.addView(name);

        TextView sub = new TextView(this);
        sub.setText(subtitle);
        sub.setTextColor(DIM);
        sub.setTextSize(12);
        sub.setSingleLine(true);
        sub.setEllipsize(android.text.TextUtils.TruncateAt.END);
        sub.setPadding(0, dp(3), 0, 0);
        col.addView(sub);

        row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView go = new TextView(this);
        go.setText("倒计时");
        go.setTextColor(0xFFCFE0FF);
        go.setTextSize(13);
        go.setGravity(Gravity.CENTER);
        go.setSingleLine(true);
        go.setPadding(dp(14), dp(8), dp(14), dp(8));
        GradientDrawable g = new GradientDrawable();
        g.setColor(0xFF1F2A3A);
        g.setCornerRadius(dp(12));
        g.setStroke(dp(1), 0xFF2E4A6E);
        go.setBackground(g);
        go.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { tryWebGate(site.host, site.name); }
        });
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        glp.leftMargin = dp(10);
        row.addView(go, glp);

        row.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return row;
    }

    /** 网页栏「倒计时」：检查总开关 / 服务，再弹与 App 相同的那张闸门 */
    private void tryWebGate(final String host, final String name) {
        final SessionStore store = new SessionStore(this);
        if (!GateService.isRunning()) {
            toast("无障碍服务没在运行，先到「设置」栏开启它");
            return;
        }
        if (!store.isEnabled()) {
            toast("闸口总开关关着，先到「设置」栏打开");
            return;
        }
        startActivity(new Intent(this, GateActivity.class)
                .putExtra("webHost", host)
                .putExtra("webName", name));
    }

    // ---------- 栏三：统计 ----------

    private LinearLayout buildStats(SessionStore store) {
        LinearLayout col = column();
        List<SessionStore.Session> all = store.loadSessions();

        col.addView(heading("今天"));
        col.addView(statCard(all, todayStart(), Long.MAX_VALUE));

        TextView weekH = heading("本周");
        weekH.setPadding(0, dp(20), 0, dp(8));
        col.addView(weekH);
        col.addView(statCard(all, weekStart(), Long.MAX_VALUE));

        TextView purposeH = heading("按用途");
        purposeH.setPadding(0, dp(20), 0, dp(8));
        col.addView(purposeH);
        col.addView(note("今天的次数与实际分钟均值，最多列 6 个用途。"));
        col.addView(purposeCard(all, todayStart(), Long.MAX_VALUE));

        TextView recentH = heading("最近记录");
        recentH.setPadding(0, dp(20), 0, dp(8));
        col.addView(recentH);
        col.addView(recentCard(all));

        TextView tip = new TextView(this);
        tip.setText("关总开关、试弹被结算产生的记录（forceEnd）不计入统计；「本周」从周一 00:00 起算。");
        tip.setTextColor(FAINT);
        tip.setTextSize(12);
        tip.setLineSpacing(dp(3), 1f);
        tip.setPadding(0, dp(20), 0, 0);
        col.addView(tip);
        return col;
    }

    /** 一块四项统计 */
    private View statCard(List<SessionStore.Session> all, long from, long to) {
        int count = 0, honest = 0, extendCnt = 0;
        float over = 0f;
        for (SessionStore.Session s : all) {
            if (!counted(s, from, to)) continue;
            count++;
            if (s.isHonest()) honest++;
            over += s.overPromisedMin();
            extendCnt += s.extendCount;
        }

        LinearLayout card = card();
        if (count == 0) {
            card.addView(emptyLine("暂无记录"));
            return card;
        }
        addStatRow(card, "打开次数", count + " 次");
        addStatRow(card, "按时结束比例", Math.round(honest * 100f / count) + "%（" + honest + "/" + count + "）");
        addStatRow(card, "平均超额分钟", trim(over / count) + " 分钟");
        addStatRow(card, "续时总次数", extendCnt + " 次");
        return card;
    }

    private View purposeCard(List<SessionStore.Session> all, long from, long to) {
        LinkedHashMap<String, float[]> map = new LinkedHashMap<>();
        for (SessionStore.Session s : all) {
            if (!counted(s, from, to)) continue;
            String key = s.purposeLabel == null ? "" : s.purposeLabel.trim();
            if (key.length() == 0) key = "未填用途";
            float[] v = map.get(key);
            if (v == null) {
                v = new float[]{0f, 0f};
                map.put(key, v);
            }
            v[0] += 1f;              // 次数
            v[1] += s.actualMin();   // 实际分钟合计
        }

        LinearLayout card = card();
        if (map.isEmpty()) {
            card.addView(emptyLine("暂无记录"));
            return card;
        }

        List<Map.Entry<String, float[]>> list = new ArrayList<>(map.entrySet());
        Collections.sort(list, new Comparator<Map.Entry<String, float[]>>() {
            @Override public int compare(Map.Entry<String, float[]> a, Map.Entry<String, float[]> b) {
                float ca = a.getValue()[0], cb = b.getValue()[0];
                if (ca != cb) return cb > ca ? 1 : -1;
                return a.getKey().compareTo(b.getKey());
            }
        });

        int shown = Math.min(6, list.size());
        for (int i = 0; i < shown; i++) {
            Map.Entry<String, float[]> e = list.get(i);
            int cnt = (int) e.getValue()[0];
            float avg = cnt > 0 ? e.getValue()[1] / cnt : 0f;
            addStatRow(card, e.getKey() + " · " + cnt + " 次", "平均 " + trim(avg) + " 分钟");
        }
        return card;
    }

    private View recentCard(List<SessionStore.Session> all) {
        LinearLayout card = card();
        int shown = 0;
        for (int i = all.size() - 1; i >= 0 && shown < 10; i--) {
            SessionStore.Session s = all.get(i);
            if (s.endAt <= 0) continue;
            if ("forceEnd".equals(s.exitReason)) continue;
            shown++;

            if (shown > 1) {
                View hair = new View(this);
                hair.setBackgroundColor(INNER_HAIR);
                card.addView(hair, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1));
            }

            String purpose = s.purposeLabel == null || s.purposeLabel.length() == 0
                    ? "未填用途" : s.purposeLabel;
            TextView row = new TextView(this);
            row.setText(hhmm(s.startAt) + "　" + purpose + "　承诺 " + s.budgetMin + " 分 · 实际 "
                    + Math.round(s.actualMin()) + " 分 · 续 " + s.extendCount);
            row.setTextColor(s.isHonest() ? BODY : 0xFFFF9E9E);
            row.setTextSize(13);
            row.setLineSpacing(dp(2), 1f);
            row.setPadding(0, dp(10), 0, dp(10));
            card.addView(row);
        }
        if (shown == 0) card.addView(emptyLine("暂无记录"));
        return card;
    }

    /** 统计口径：已结束、起点落在区间内、且不是 forceEnd（关开关/试弹结算） */
    private static boolean counted(SessionStore.Session s, long from, long to) {
        if (s == null || s.endAt <= 0) return false;
        if (s.startAt < from || s.startAt >= to) return false;
        return !"forceEnd".equals(s.exitReason);
    }

    private void addStatRow(LinearLayout card, String label, String value) {
        if (card.getChildCount() > 0) {
            View hair = new View(this);
            hair.setBackgroundColor(INNER_HAIR);
            card.addView(hair, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1));
        }

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(11), 0, dp(11));

        TextView l = new TextView(this);
        l.setText(label);
        l.setTextColor(DIM);
        l.setTextSize(13);
        row.addView(l, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView v = new TextView(this);
        v.setText(value);
        v.setTextColor(FG);
        v.setTextSize(14);
        v.getPaint().setFakeBoldText(true);
        row.addView(v, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        card.addView(row, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    // ---------- 栏四：设置 ----------

    private LinearLayout buildSettings(final SessionStore store) {
        LinearLayout col = column();
        col.addView(heading("闸口"));

        // 总开关
        LinearLayout swCard = card();
        swCard.setPadding(dp(16), dp(4), dp(10), dp(4));
        LinearLayout swRow = new LinearLayout(this);
        swRow.setOrientation(LinearLayout.HORIZONTAL);
        swRow.setGravity(Gravity.CENTER_VERTICAL);
        swRow.setPadding(0, dp(8), 0, dp(8));

        LinearLayout swCol = new LinearLayout(this);
        swCol.setOrientation(LinearLayout.VERTICAL);

        TextView swTitle = new TextView(this);
        swTitle.setTextSize(15);
        swTitle.getPaint().setFakeBoldText(true);
        swCol.addView(swTitle);

        final TextView swSub = new TextView(this);
        swSub.setTextSize(12);
        swSub.setPadding(0, dp(3), 0, 0);
        swCol.addView(swSub);

        final TextView swTitleRef = swTitle;
        paintSwitchLabel(swTitleRef, swSub, store.isEnabled());

        final Switch sw = new Switch(this);
        sw.setChecked(store.isEnabled());
        swRow.addView(swCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        swRow.addView(sw, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        swCard.addView(swRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        col.addView(swCard, cardLp());

        sw.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(CompoundButton b, boolean checked) {
                store.setEnabled(checked);
                GateService.applyEnabled(checked);
                paintSwitchLabel(swTitleRef, swSub, checked);
                accBanner.setVisibility(GateService.isRunning() ? View.GONE : View.VISIBLE);
            }
        });

        // 显示方式
        TextView sh = heading("显示方式");
        sh.setPadding(0, dp(22), 0, dp(6));
        col.addView(sh);
        col.addView(note("计时挂在屏幕上用哪种样子。点一下立刻生效，正在计时的那次也会跟着换。"));

        final String cur = store.getShape();
        col.addView(shapeRow(SessionStore.SHAPE_BALL, "小球", "屏幕边上一个小圆球，中间就是分钟数", cur));
        col.addView(shapeRow(SessionStore.SHAPE_PILL, "胶囊", "一个小圆点 + 放松 · 12′", cur));
        col.addView(shapeRow(SessionStore.SHAPE_NOTIFY, "常驻通知", "屏幕上不盖东西，只留一条通知", cur));

        // 测试到点提醒：验证通知权限与震动，不用等真实到点
        Button deadlineTest = btn("测试到点提醒（会震一下）");
        deadlineTest.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (!GateService.isRunning()) {
                    toast("无障碍服务没在运行，先开启它");
                    return;
                }
                if (!GateService.debugDeadline()) {
                    toast("发不出来：通知权限被关了，去系统设置里打开");
                }
            }
        });
        col.addView(deadlineTest);

        // 立即测试：诊断入口只放在这里
        final List<String> targets = store.getTargets();
        TextView test = new TextView(this);
        test.setTextSize(12);
        test.setPadding(0, dp(20), 0, 0);
        if (targets.isEmpty()) {
            test.setText("立即测试（先去「应用」栏添加一个应用）");
            test.setTextColor(FAINT);
        } else {
            final String testPkg = targets.get(0);
            String label = labelOf(testPkg);
            test.setText("立即测试 · 对「" + (label == null ? testPkg : label) + "」弹一次");
            test.setTextColor(0xFF6F9EE8);
            test.setClickable(true);
            test.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (!GateService.isRunning()) {
                        toast("无障碍服务没在运行，先开启它");
                        return;
                    }
                    if (!store.isEnabled()) {
                        toast("总开关关着，先打开它");
                        return;
                    }
                    if (!GateService.forceGate(testPkg)) {
                        toast("没弹出来；确认无障碍服务还开着");
                    }
                }
            });
        }
        col.addView(test);

        // 无障碍服务状态
        boolean acc = GateService.isRunning();
        LinearLayout accCard = card();
        accCard.setClickable(true);
        accCard.setPadding(dp(16), dp(13), dp(16), dp(13));

        TextView accMain = new TextView(this);
        accMain.setText(acc ? "无障碍服务 · 已开启" : "无障碍服务 · 未开启");
        accMain.setTextColor(acc ? 0xFF4CAF50 : WARN);
        accMain.setTextSize(15);
        accMain.getPaint().setFakeBoldText(true);
        accCard.addView(accMain);

        TextView accSub = new TextView(this);
        accSub.setText(acc ? "已能识别前台应用 · 点这一行去系统设置"
                : "不开启这个，闸口不会工作 · 点这一行去开启");
        accSub.setTextColor(DIM);
        accSub.setTextSize(12);
        accSub.setPadding(0, dp(4), 0, 0);
        accCard.addView(accSub);

        accCard.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { openAccessibilitySettings(); }
        });
        LinearLayout.LayoutParams aclp = cardLp();
        aclp.topMargin = dp(20);
        col.addView(accCard, aclp);

        // 底部说明
        TextView tip = new TextView(this);
        tip.setText("小米 / HyperOS：设置 → 应用 → 闸口 → 右上角 ⋮ → 允许受限设置，否则无障碍开关是灰的。\n"
                + "再把省电策略设为「无限制」，最近任务里加锁。");
        tip.setTextColor(FAINT);
        tip.setTextSize(12);
        tip.setLineSpacing(dp(3), 1f);
        tip.setPadding(0, dp(22), 0, 0);
        col.addView(tip);

        TextView ver = new TextView(this);
        final String crash = lastCrash();
        if (crash.length() > 0) {
            TextView crashRow = new TextView(this);
            crashRow.setText("上次崩溃：点这里查看原因");
            crashRow.setTextColor(0xFFFF8A8A);
            crashRow.setTextSize(13);
            crashRow.setPadding(0, dp(14), 0, 0);
            crashRow.setClickable(true);
            crashRow.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    new AlertDialog.Builder(MainActivity.this)
                            .setTitle("上次崩溃")
                            .setMessage(crash)
                            .setPositiveButton("知道了", null)
                            .show();
                }
            });
            col.addView(crashRow);
        }

        // 诊断入口：闸门反复弹出/消失时，用它看最近的前台窗口事件
        TextView evRow = new TextView(this);
        evRow.setText("最近事件（诊断用）");
        evRow.setTextColor(0xFF6F9EE8);
        evRow.setTextSize(13);
        evRow.setPadding(0, dp(20), 0, 0);
        evRow.setClickable(true);
        evRow.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                String all = GateService.eventLogText();
                String msg = tailLines(all, 30);
                new AlertDialog.Builder(MainActivity.this)
                        .setTitle("最近事件（诊断用）")
                        .setMessage(msg.length() == 0 ? "没有记录" : msg)
                        .setPositiveButton("知道了", null)
                        .show();
            }
        });
        col.addView(evRow);

        ver.setText("版本 0.10.5");
        ver.setTextColor(FAINT);
        ver.setTextSize(12);
        ver.setPadding(0, dp(18), 0, dp(6));
        col.addView(ver);

        TextView slogan = new TextView(this);
        slogan.setText("承诺型：不阻止使用，只记下你说了什么");
        slogan.setTextColor(FAINT);
        slogan.setTextSize(12);
        col.addView(slogan);
        return col;
    }

    private void paintSwitchLabel(TextView title, TextView sub, boolean on) {
        title.setText(on ? "已打开 · 会先问一句再放行" : "已关闭 · 完全不介入");
        title.setTextColor(on ? FG : DIM);
        sub.setText(on ? "打开目标应用前，先记下你打算干什么、看多久。" : "关掉后不弹门、不计时，等于没有这个应用。");
        sub.setTextColor(DIM);
    }

    /** 三选一的一行：左侧名称 + 说明，右侧 ✓；点击切换 */
    private View shapeRow(final String id, String name, String desc, String cur) {
        final boolean on = id.equals(cur);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(14), dp(11), dp(14), dp(11));
        row.setClickable(true);

        GradientDrawable g = new GradientDrawable();
        g.setColor(on ? 0xFF1F2A3A : 0xFF1A1A1A);
        g.setCornerRadius(dp(12));
        if (on) g.setStroke(dp(1), BLUE);
        row.setBackground(g);

        TextView label = new TextView(this);
        label.setText(name + "\n" + desc);
        label.setTextColor(on ? 0xFFCFE0FF : BODY);
        label.setTextSize(14);
        label.setLineSpacing(dp(3), 1f);
        row.addView(label, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView tick = new TextView(this);
        tick.setText(on ? "✓" : "");
        tick.setTextColor(BLUE);
        tick.setTextSize(17);
        tick.setPadding(dp(8), 0, 0, 0);
        row.addView(tick, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        row.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                final SessionStore store = new SessionStore(MainActivity.this);
                // 先要权限再落库：否则 applyShape 会立刻看到 notify 却拿不到权限，把设置回退成球
                if (SessionStore.SHAPE_NOTIFY.equals(id)
                        && android.os.Build.VERSION.SDK_INT >= 33
                        && checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                        != PackageManager.PERMISSION_GRANTED) {
                    requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 1001);
                    return;
                }
                store.setShape(id);
                GateService.applyShape();
                render();
            }
        });

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(8);
        row.setLayoutParams(lp);
        return row;
    }

    // ---------- 当前会话卡 ----------

    /**
     * 有会话就画一张「正在计时」卡，没有就整块收起来。
     * 只在 onResume / 操作后重画，不起定时器——主页不是仪表盘，别为它烧电。
     * 卡按会话类型分栏：应用栏只显示应用会话，网页栏只显示网页会话（各自栏的顶部）。
     */
    private void renderActive() {
        if (activeHost == null) return;
        activeHost.removeAllViews();   // 反复 render 不能把卡片叠起来
        String info = GateService.hasActive() ? GateService.activeInfo() : "";
        boolean web = GateService.activeIsWeb();
        // 不是本栏该显示的那种会话：整块收起来，别在两栏里各挂一张
        if (info.length() == 0 || (tab == TAB_APPS && web) || (tab == TAB_WEB && !web)
                || (tab != TAB_APPS && tab != TAB_WEB && web)) {
            activeHost.setVisibility(View.GONE);
            return;
        }
        // 用途是自由文本，可能自带「|」：从右往左取最后两段，剩下的整体当用途
        String[] p = info.split("\\|");
        String used = p.length >= 2 ? p[p.length - 2] : "0";
        String budget = p.length >= 3 ? p[p.length - 1] : "0";
        int last = info.lastIndexOf('|');
        int prev = last > 0 ? info.lastIndexOf('|', last - 1) : -1;
        String purpose = prev > 0 ? info.substring(0, prev) : "";
        if (purpose.length() == 0) purpose = "这次";

        // 显示口径与 App 完全一致：已 X / 承诺 Y 分钟（不写「剩余」）
        String body = purpose + " · 已 " + used + " / 承诺 " + budget + " 分钟";
        String head = "";
        if (web) {
            String site = GateService.activeSiteName();
            if (site.length() == 0) site = "网页";
            head = site + " · 正在计时";
        } else {
            String who = GateService.activeAppName();
            if (who.length() > 0) {
                // 会话中途换到另一个目标应用：同一段计时，只是标题说清现在在哪个应用
                head = who + " · 正在计时";
            } else {
                body = "正在计时：" + body;
            }
        }

        activeHost.setVisibility(View.VISIBLE);
        activeHost.addView(activeBox(head, body));
    }

    /** 蓝框卡：可有可无的一行标题 + 一行状态 + 两颗按钮（＋5 分钟 / 结束） */
    private View activeBox(String head, String text) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(14), dp(16), dp(12));
        GradientDrawable g = new GradientDrawable();
        g.setColor(0xFF1B2431);
        g.setCornerRadius(dp(12));
        g.setStroke(dp(1), 0xFF2E4A6E);
        box.setBackground(g);

        if (head != null && head.length() > 0) {
            TextView h = new TextView(this);
            h.setText(head);
            h.setTextColor(0xFFCFE0FF);
            h.setTextSize(14);
            h.getPaint().setFakeBoldText(true);
            box.addView(h);
        }

        TextView m = new TextView(this);
        m.setText(text);
        m.setTextColor(head != null && head.length() > 0 ? BODY : 0xFFCFE0FF);
        m.setTextSize(14);
        m.getPaint().setFakeBoldText(head == null || head.length() == 0);
        m.setPadding(0, head != null && head.length() > 0 ? dp(4) : 0, 0, 0);
        box.addView(m);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(12), 0, 0);

        Button plus = btn("＋5 分钟");
        plus.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                GateService.extendFromUi(5);
                render();   // 承诺分钟数变了，立刻重画
            }
        });
        row.addView(plus, new LinearLayout.LayoutParams(0, dp(42), 1f));

        Button end = btn("结束");
        end.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                GateService.endFromUi();
                render();
            }
        });
        LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(0, dp(42), 1f);
        elp.leftMargin = dp(10);
        row.addView(end, elp);

        box.addView(row, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        // 卡片要撑满宽度：里面有 weight=1 的按钮行，父容器 WRAP 会把它量成 0
        box.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return box;
    }

    // ---------- 小结卡 ----------

    private View summaryBox(String summary) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(14), dp(16), dp(14));
        GradientDrawable g = new GradientDrawable();
        g.setColor(0xFF1B2A1E);
        g.setCornerRadius(dp(12));
        g.setStroke(dp(1), 0xFF3E6B3E);
        box.setBackground(g);

        TextView m = new TextView(this);
        m.setText("上一次：" + summary);
        m.setTextColor(0xFFB9F6CA);
        m.setTextSize(14);
        m.getPaint().setFakeBoldText(true);
        box.addView(m);

        TextView s = new TextView(this);
        s.setText("刚才关掉了。下次进去之前，先说清楚要做什么。");
        s.setTextColor(DIM);
        s.setTextSize(12);
        s.setPadding(0, dp(5), 0, 0);
        box.addView(s);
        box.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return box;
    }

    // ---------- UI 小工具 ----------

    private LinearLayout column() {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(20), dp(6), dp(20), dp(28));
        return col;
    }

    private ScrollView wrapScroll(View content) {
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(BG);
        sv.setFillViewport(true);
        sv.setVerticalScrollBarEnabled(false);
        sv.addView(content, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        sv.scrollTo(0, 0);
        return sv;
    }

    private TextView heading(String text) {
        TextView h = new TextView(this);
        h.setText(text);
        h.setTextColor(FG);
        h.setTextSize(17);
        h.getPaint().setFakeBoldText(true);
        h.setPadding(0, 0, 0, dp(8));   // 和下面的卡片留一点空，别贴在一起
        return h;
    }

    private TextView note(String text) {
        TextView n = new TextView(this);
        n.setText(text);
        n.setTextColor(DIM);
        n.setTextSize(12);
        n.setLineSpacing(dp(3), 1f);
        n.setPadding(0, dp(6), 0, dp(14));
        return n;
    }

    private LinearLayout card() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(16), dp(4), dp(16), dp(4));
        GradientDrawable g = new GradientDrawable();
        g.setColor(CARD);
        g.setCornerRadius(dp(12));
        c.setBackground(g);
        // 卡片默认撑满宽度：里面有 weight=1 的行，父容器 WRAP 会把它量成 0
        c.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return c;
    }

    private LinearLayout.LayoutParams cardLp() {
        return new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    /** 空态卡：一行标题 + 一行说明，不整页空白 */
    private View emptyBox(String title, String sub) {
        LinearLayout box = card();
        box.setPadding(dp(16), dp(16), dp(16), dp(16));

        TextView t = new TextView(this);
        t.setText(title);
        t.setTextColor(0xFFE0E0E0);
        t.setTextSize(14);
        t.getPaint().setFakeBoldText(true);
        box.addView(t);

        TextView s = new TextView(this);
        s.setText(sub);
        s.setTextColor(DIM);
        s.setTextSize(12);
        s.setLineSpacing(dp(3), 1f);
        s.setPadding(0, dp(6), 0, 0);
        box.addView(s);
        return box;
    }

    private View emptyLine(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextColor(DIM);
        t.setTextSize(13);
        t.setPadding(0, dp(14), 0, dp(14));
        return t;
    }

    private View hairline() {
        View v = new View(this);
        v.setBackgroundColor(HAIR);
        v.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1));
        return v;
    }

    private Button btn(String text) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextColor(0xFFE8E8E8);
        b.setTextSize(15);
        b.setGravity(Gravity.CENTER);
        GradientDrawable g = new GradientDrawable();
        g.setColor(0xFF2A2A2A);
        g.setCornerRadius(dp(14));
        b.setBackground(g);
        return b;
    }

    private void openAccessibilitySettings() {
        try {
            startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
        } catch (Exception e) {
            toast("打不开系统设置，请手动到 设置 → 无障碍");
        }
    }

    private void toast(String s) {
        try {
            Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
        } catch (Exception ignored) {
        }
    }

    /** 取文本最后 n 行；诊断日志只给人看最近几条，不整屏铺开 */
    private static String tailLines(String s, int n) {
        if (s == null || s.length() == 0) return "";
        String[] lines = s.split("\n");
        if (lines.length <= n) return s;
        StringBuilder sb = new StringBuilder();
        for (int i = lines.length - n; i < lines.length; i++) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(lines[i]);
        }
        return sb.toString();
    }

    /** 取不到（没装/被隐藏）返回 null，由调用方决定兜底文案 */
    private String labelOf(String pkg) {
        try {
            PackageManager pm = getPackageManager();
            ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
            return pm.getApplicationLabel(ai).toString();
        } catch (Exception e) {
            return null;
        }
    }

    private int dp(float v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    /** 今天 00:00（本地时区） */
    private long todayStart() {
        Calendar c = Calendar.getInstance();
        c.set(Calendar.HOUR_OF_DAY, 0);
        c.set(Calendar.MINUTE, 0);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        return c.getTimeInMillis();
    }

    /** 本周一 00:00（本地时区；周日算一周的最后一天） */
    private long weekStart() {
        Calendar c = Calendar.getInstance();
        c.set(Calendar.HOUR_OF_DAY, 0);
        c.set(Calendar.MINUTE, 0);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        // DAY_OF_WEEK: 周日=1 … 周六=7；换算成「距周一几天」
        int back = (c.get(Calendar.DAY_OF_WEEK) + 5) % 7;
        c.add(Calendar.DAY_OF_MONTH, -back);
        return c.getTimeInMillis();
    }

    private String hhmm(long ts) {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(ts);
        return String.format(Locale.CHINA, "%02d:%02d", c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE));
    }

    private String trim(float f) {
        return String.valueOf(Math.round(f * 10) / 10f);
    }
}
