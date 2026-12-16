package com.cui.gate;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.PixelFormat;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/**
 * 闸门核心：监听前台变化 → 未声明则拦下问一句 → 声明后放行并常驻计时。
 * 计时只有三种形态：球（默认）/ 胶囊 / 常驻通知，同一时刻只存在一种。
 * 到点只提醒，不锁屏、不黑屏、不强制退出（requirements §5.1 形态红线）。
 */
public class GateService extends AccessibilityService {

    static GateService instance;

    /** 常驻通知：channel id 固定，点开回主页 */
    private static final String CH_TIMER = "gate.timer";
    private static final int NOTIF_ID = 2001;
    /** 到点提醒（网页会话专用）：单独一条，可以被手动划掉，也不影响常驻那条 */
    private static final String CH_DEADLINE = "gate.deadline2";   // 换过 id：渠道属性创建后不可修改
    private static final int NOTIF_ID_DEADLINE = 2002;
    private static final int NOTIF_ID_DEBUG = 2003;   // 「测试到点提醒」专用
    /** 网页会话的 appPkg 前缀：「web:」+ host，永远不出现在 targets 里，所以不参与 targets 判断 */
    static final String WEB_PREFIX = "web:";
    /** 网页会话兜底上限：承诺时间再加 2 小时就自动结账，避免忘关后记成 10 小时 */
    private static final long WEB_MAX_MS = 2 * 60 * 60 * 1000L;
    /** 通知「结束」按钮的包内广播 action，EndActionReceiver 接 */
    static final String ACTION_END = "com.cui.gate.ACTION_END";
    /** 通知「＋5 分钟」按钮的包内广播 action，同样由 EndActionReceiver 接 */
    static final String ACTION_EXTEND = "com.cui.gate.ACTION_EXTEND";
    /** 展开态 6 秒无操作自动收回 */
    private static final long COLLAPSE_MS = 6_000L;
    /** 长按判定：给慢一点的点按留余量，免得一次慢点击把会话结束掉 */
    private static final long LONG_PRESS_MS = 1500L;
    /** 浮层贴边留白 */
    private static final int EDGE_DP = 20;

    /**
     * 撤门宽限期：闸门显示不到这么久，别的包名的窗口事件一律不撤门。
     * 横屏游戏（王者荣耀这类）在启动 / 登录 / 加载阶段会不停冒出辅助窗口——
     * 游戏助手、悬浮球、语音 SDK、应用宝 / 游戏中心 SDK、系统游戏加速服务，
     * 它们的窗口事件和游戏本体交替到达。按「包名不同就撤门」处理，就会
     * 撤掉 → 下一个游戏事件又满足三道闸 → 又弹 → 再被撤，形成「弹一两秒就消失」。
     * 15 秒足够覆盖启动 / 登录 / 加载这一段。
     */
    private static final long GATE_GRACE_MS = 15000L;
    /**
     * 自愈宽限期：同一个应用 1 分钟内已经被窗口事件撤掉 3 次，说明它周边窗口太杂，
     * 这次干脆锁 120 秒，让用户有机会把选择做完。
     */
    private static final long GATE_GRACE_LOOP_MS = 120000L;
    /** 循环判定的时间窗：超过这个时长不再算「反复被撤」 */
    private static final long GATE_LOOP_WINDOW_MS = 60000L;
    /** 诊断事件缓冲上限，防止长期运行无限长 */
    private static final int EVENT_LOG_MAX = 80;

    private WindowManager wm;
    private SessionStore store;
    private List<String> targets = new ArrayList<>();
    private List<SessionStore.Session> sessions = new ArrayList<>();
    private SessionStore.Session active;

    private String fg = "";
    private String gatePkg = "";
    /** 闸门真正上屏的单调时刻；宽限期从这一刻起算（addView 成功后才写） */
    private long gateShownAt;
    /** 本次闸门实际用的宽限期：默认 GATE_GRACE_MS，反复被撤的应用升级成 GATE_GRACE_LOOP_MS */
    private long graceForThisGate = GATE_GRACE_MS;
    /** 闸门最近一次消失的时刻，只给诊断日志判断「刚消失的 10 秒」用 */
    private long gateGoneAt;
    private String homePkgCache;
    /** 自愈计数：同一应用反复被窗口事件撤掉闸门，就把它锁久一点 */
    private String gateLoopPkg = "";
    private int gateLoopCount;
    private long gateLoopAt;
    /** 诊断事件环形缓冲：只在闸门相关时写，正常使用不占内存 */
    private final java.util.ArrayDeque<String> eventLog = new java.util.ArrayDeque<>();
    /** 上次弹闸门的单调时刻，用于 1.5 秒防抖（同一个 App 连开几次时不连弹） */
    private long lastGateAt;
    /** endSession("manual") 之后要静音的包：回到它也不再弹门，直到换成别的真应用 */
    private String mutePkg = "";
    /** 静音只在这个时刻之前有效：结束后 3 秒内防重弹，过后就该照常问 */
    private long muteUntil;

    private View gateRoot, stripRoot, cardRoot;
    private WindowManager.LayoutParams gateLp, barLp, stripLp, cardLp;

    /** 计时条（展开态） */
    private Overlays.Bar bar;
    /** 球 / 胶囊（收起态） */
    private Overlays.Indicator ind;
    private WindowManager.LayoutParams indLp;
    private int indX, indY;

    /** 当前形态：ball / pill / notify */
    private String shape = SessionStore.SHAPE_BALL;

    private final Handler h = new Handler(Looper.getMainLooper());
    private Runnable tickR, leaveR, stripTimeR, collapseR, longPressR;
    /** 宽限期到点复查一次闸门是否该撤（用户可能走了就再没窗口事件了） */
    private Runnable gateGraceR;
    private boolean warned, escalated, leaveAtScreenOff;
    /** 总开关，关闭时完全不介入 */
    private boolean enabled = true;

    /** 计时一律走单调时钟，系统时间被改动不影响已用时长（§10） */
    private long monoStart, monoPromise;

    /** 锁屏暂停：锁屏期间不计时、不判离开，解锁回到原 App 接着算 */
    private boolean paused;
    private long pausedAt;

    /** tick 主动核对前台用的连拍状态：同一个包名连续两次才判离开（防通知栏/悬浮窗误判） */
    private String probePkg = "";
    private int probeHits;

    private float downX, downY;          // 计时条拖动
    private int barX, barY;
    private float downRawX, downRawY;    // 球/胶囊拖动
    private int pressX, pressY;
    private boolean dragging, longPressed;
    /** 状态栏高度缓存；转屏时作废 */
    private int sbH = -1;
    /** gate.timer 的 channel 只建一次 */
    private boolean channelReady;
    /** gate.deadline 的 channel 只建一次 */
    private boolean deadlineChannelReady;

    private final Context ctx = this;

    /** 计时条宽度变化后重新夹进屏幕，不能半截出屏 */
    private final Runnable reClamp = new Runnable() {
        @Override public void run() { clampBar(); }
    };

    /** 展开放到事件派发之后做：避免在 dispatchTouchEvent 中途 removeView */
    private final Runnable expandR = new Runnable() {
        @Override public void run() { openBar(); }
    };

    public static boolean isRunning() {
        return instance != null;
    }

    public static void refreshTargets() {
        if (instance != null) instance.targets = instance.store.getTargets();
    }

    /**
     * 主页/试弹入口调用：无障碍服务在跑时直接开一个会话。
     * 返回 false 表示服务没起（无障碍未开启），调用方负责提示。
     */
    public static boolean startSession(String pkg, String purposeId, String label, String note, int budgetMin) {
        if (instance == null) return false;
        // 计时条还在跑时又点「试弹」，先把上一段结账，否则会留下一条永远 endAt=0 的孤儿会话。
        // 但跑过 1 分钟的算真实使用，记 left（进统计）；刚点错立刻重来的才记 forceEnd
        if (instance.active != null) {
            instance.endSession(instance.settleReason(instance.active));
        }
        instance.gatePkg = pkg;
        instance.fg = "";
        instance.onDeclared(SessionStore.KIND_APP, "", "", purposeId, label, note, budgetMin);
        return true;
    }

    /**
     * 主页「网页」栏调用：纯手动开一段网页计时（不打开浏览器、不读地址栏、不检测前台）。
     * appPkg 记成 "web:" + host，只作标识用，不参与 targets 判断。
     * 返回 false 表示服务没起（无障碍未开启），调用方负责提示。
     */
    public static boolean startWebSession(String host, String siteName, String purposeId,
                                          String label, String note, int budgetMin) {
        if (instance == null) return false;
        if (host == null) host = "";
        if (host.length() == 0) return false;
        if (instance.active != null) {
            instance.endSession(instance.settleReason(instance.active));
        }
        instance.gatePkg = WEB_PREFIX + host;
        instance.fg = "";
        instance.onDeclared(SessionStore.KIND_WEB, host, siteName, purposeId, label, note, budgetMin);
        return true;
    }

    /** 被新会话顶掉时怎么结账：跑够 1 分钟算真实使用，刚点错立刻重来才算 forceEnd */
    private String settleReason(final SessionStore.Session old) {
        try {
            long ran = SystemClock.elapsedRealtime() - monoStart;
            if (old != null && ran >= 60_000L) return "left";
        } catch (Exception ignored) {
        }
        return "forceEnd";
    }

    /**
     * 会话中途在目标应用之间互切：只更新「现在这个应用是谁」（lastPkg），
     * 不结束会话、不重问、不重算 —— 一段会话覆盖整个目标应用集合，总时间固定。
     * 统计口径不变：这段只归 active.appPkg（发起会话的那个应用），见 ARCHITECTURE §6。
     */
    private void setCurrentApp(String pkg) {
        if (active == null || active.isWeb()) return;   // 网页会话没有「当前应用」这回事
        if (pkg == null || pkg.length() == 0) return;
        if (pkg.equals(active.lastPkg)) return;
        active.lastPkg = pkg;
        fg = pkg;                  // 别让离开判定还盯在旧应用上
        store.saveSessions(sessions);
        updateIndicator();         // 球/胶囊/计时条/通知上的应用名一起换
    }

    /**
     * 「现在人在哪个应用」的显示名：只有会话中途换过别的目标应用才返回非空。
     * 没换过（lastPkg 为空或就是 appPkg）返回 ""，调用方保持原有文案不变。
     */
    private String currentAppLabel() {
        if (active == null || active.isWeb()) return "";
        String p = active.lastPkg;
        if (p == null || p.length() == 0 || p.equals(active.appPkg)) return "";
        String l = appLabel(p);
        return l == null ? "" : l;
    }

    /** 主页「当前会话」卡用：互切后的当前应用名；没换过返回 ""（保持原样不加应用名） */
    public static String activeAppName() {
        if (instance == null || instance.active == null) return "";
        return instance.currentAppLabel();
    }

    /** 主页开关调用：立即生效，关掉时顺手收掉正在进行的会话与所有浮层 */
    public static void applyEnabled(boolean on) {
        if (instance == null) return;
        instance.enabled = on;
        instance.mutePkg = "";   // 开关一动就复位静音，避免「关过再开」之后同一 App 永远不弹门
        instance.store.setEnabled(on);
        if (!on) {
            // 这条路径不要走 "manual"，否则只是关个总开关也会把人拽回主页并弹小结卡
            if (instance.active != null) instance.endSession("forceEnd");
            instance.removeGate();
            instance.removeBar();
            instance.removeIndicator();
            instance.removeStrip();
            instance.removeCard();
            if (instance.tickR != null) instance.h.removeCallbacks(instance.tickR);
        }
    }

    /**
     * 主页「显示方式」切换后调用：重读设置，撤掉旧形态，有会话就按新形态重建。
     * 三种形态互斥，所以这里是先全撤再建，不做「叠加」。
     */
    public static void applyShape() {
        if (instance == null) return;
        instance.shape = SessionStore.normalizeShape(instance.store.getShape());
        if (SessionStore.SHAPE_NOTIFY.equals(instance.shape) && !instance.canNotify()) {
            instance.shape = SessionStore.SHAPE_BALL;      // 权限被拒后切到通知，直接回退球态
            instance.store.setShape(instance.shape);
            instance.toast("没有通知权限，先用小球");
        }
        instance.removeBar();
        instance.removeIndicator();     // 含 cancelCollapse + 撤浮层 + cancel 通知
        if (instance.active != null) instance.showIndicator();
    }

    /** 主页「立即测试」用：绕过静音与防抖，立刻对指定包名弹一次闸门 */
    public static boolean forceGate(String pkg) {
        if (instance == null) return false;
        if (instance.gateRoot != null) return true;   // 屏幕上已经有一张闸门，别再改 gatePkg
        // 上一段会话还开着就先结账，否则留下一条 endAt=0 的孤儿记录
        if (instance.active != null) instance.endSession("forceEnd");
        instance.mutePkg = "";
        instance.muteUntil = 0;
        instance.lastGateAt = 0L;
        instance.fg = "";        // 人现在在主页，进入后要真的把目标 App 拉起来
        instance.gatePkg = pkg;
        instance.showGate(pkg);
        return instance.gateRoot != null;
    }

    /** 从目标列表移除某个应用时调用：正在计时就立刻结掉，不留静默跑动的会话 */
    public static void dropSessionFor(String pkg) {
        if (instance == null || instance.active == null) return;
        // 一段会话可能覆盖多个应用：当前所在的 lastPkg 也要能结账
        if (!pkg.equals(instance.active.appPkg) && !pkg.equals(instance.active.lastPkg)) return;
        instance.endSession("removed");   // 不是 manual：不要把人拽回主页
    }

    /** 设置里的「测试到点提醒」：不等真实到点，立刻发一条，用于验证权限与震动是否生效 */
    public static boolean debugDeadline() {
        if (instance == null) return false;
        NotificationManager nm = (NotificationManager) instance.getSystemService(NOTIFICATION_SERVICE);
        if (nm == null || !instance.canNotify()) return false;
        instance.ensureDeadlineChannel(nm);
        try {
            PendingIntent pi = PendingIntent.getActivity(instance, 7,
                    new Intent(instance, MainActivity.class)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP),
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            Notification.Builder b = new Notification.Builder(instance, CH_DEADLINE);
            b.setSmallIcon(android.R.drawable.ic_menu_recent_history);
            b.setContentTitle("测试 · 时间到了");
            b.setContentText("这条是测试通知。如果它震了，说明到点提醒正常。");
            b.setAutoCancel(true);
            b.setCategory(Notification.CATEGORY_REMINDER);
            b.setVibrate(new long[]{0, 400, 180, 400});
            b.setDefaults(Notification.DEFAULT_VIBRATE);
            b.setContentIntent(pi);
            nm.notify(NOTIF_ID_DEBUG, b.build());   // 独立 id：不能顶掉真实到点那条（它带两个按钮）
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** 通知 action 用：服务被杀时也要能把常驻通知和到点提醒都撤掉 */
    public static void cancelNotification(Context ctx) {
        try {
            NotificationManager nm = (NotificationManager) ctx.getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.cancel(NOTIF_ID);
                nm.cancel(NOTIF_ID_DEADLINE);   // 服务已死时 2002 也要跟 2001 一起走
            }
        } catch (Exception ignored) {
        }
    }

    /** 通知 action 调用：结束当前会话。走 manual，让用户回到闸口看到小结 */
    public static void endFromUi() {
        if (instance == null || instance.active == null) return;
        instance.endSession("manual");
    }

    /** 主页/通知用：当前是否有一段正在跑的会话 */
    public static boolean hasActive() {
        return instance != null && instance.active != null;
    }

    /** 主页用：当前这段是网页会话吗（应用栏和网页栏各自只显示自己那一种） */
    public static boolean activeIsWeb() {
        return instance != null && instance.active != null && instance.active.isWeb();
    }

    /** 主页网页栏用：当前网页会话的站点显示名；不是网页会话返回 "" */
    public static String activeSiteName() {
        if (instance == null || instance.active == null || !instance.active.isWeb()) return "";
        String n = instance.active.siteName;
        return n == null ? "" : n;
    }

    /**
     * 主页「当前会话」卡用：「用途|已用分钟|承诺分钟」；没有会话返回 ""。
     * 口径与浮层/通知完全一致，都读同一份单调时钟。
     */
    public static String activeInfo() {
        GateService s = instance;
        if (s == null || s.active == null) return "";
        long now = SystemClock.elapsedRealtime();
        int used = (int) (Math.max(0, now - s.monoStart) / 60_000L);
        int budget = (int) Math.max(1, (s.monoPromise - s.monoStart) / 60_000L);
        String label = s.active.purposeLabel == null ? "" : s.active.purposeLabel;
        return label + "|" + used + "|" + budget;
    }

    /** 主页「＋5 分钟」用：会话不存在就什么都不做，不弹 toast 骚扰 */
    public static void extendFromUi(int min) {
        if (instance != null && instance.active != null) instance.extend(min);
    }

    /** 通知能不能真的发出来：没权限时 notify 会被静默丢弃，必须自己判 */
    private boolean canNotify() {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm == null || !nm.areNotificationsEnabled()) return false;
            NotificationChannel ch = nm.getNotificationChannel(CH_TIMER);
            if (ch != null && ch.getImportance() == NotificationManager.IMPORTANCE_NONE) return false;
            return Build.VERSION.SDK_INT < 33
                    || checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                    == PackageManager.PERMISSION_GRANTED;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * 锁屏 = 暂停，不是离开。
     * 老做法（锁屏 60 秒后 endSession）会在睡前锁屏、次日解锁后留一条 8 小时会话，
     * 或者半夜解锁回抖音又弹一次全屏门。改成暂停：时长暂停、会话保留。
     */
    private final BroadcastReceiver screenOffRx = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            // 网页会话是手动开的：人这会儿在看电脑，锁手机不该停表，继续计时
            if (active != null && active.isWeb()) return;
            if (active == null || paused) return;
            paused = true;
            pausedAt = SystemClock.elapsedRealtime();
            cancelLeave();                       // 别让锁屏期间的 leave 判定把会话结掉
            cancelCollapse();
            if (tickR != null) {
                h.removeCallbacks(tickR);
                tickR = null;                    // 解除引用，startTick 恢复时再新建
            }
        }
    };

    /** 解锁：5 分钟内回来算接着用（时长顺延），超过 5 分钟算离开 */
    private final BroadcastReceiver screenOnRx = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            resumeFromPause();
        }
    };

    /**
     * 真正解锁（划掉锁屏）才会来。只靠 SCREEN_ON 不够：通知/抬手亮屏也会发 SCREEN_ON，
     * 那时屏幕还锁着，若被当成就「回来了」会把 5 分钟阈值反复清零，锁屏再久也不结束。
     */
    private final BroadcastReceiver userPresentRx = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            resumeFromPause();
        }
    };

    /** 还在锁屏界面（哪怕屏亮了）？很多机器一条通知就会亮屏发 SCREEN_ON，不能当成用户回来了 */
    private boolean keyguardLocked() {
        try {
            android.app.KeyguardManager km =
                    (android.app.KeyguardManager) getSystemService(KEYGUARD_SERVICE);
            return km != null && km.isKeyguardLocked();
        } catch (Exception e) {
            return false;
        }
    }

    /** 暂停 → 恢复。SCREEN_ON / USER_PRESENT / 窗口事件 三条路都走这里；仍在锁屏则不动 */
    private void resumeFromPause() {
        if (!paused) return;
        if (keyguardLocked()) return;   // 通知亮屏不算「人回来了」，暂停继续累计
        long d = Math.max(0, SystemClock.elapsedRealtime() - pausedAt);
        paused = false;
        if (active == null) return;
        if (d < 5 * 60_000L) {
            // 三个时钟一起顺延：显示（mono）不多算，落库（wall）也不多算
            monoStart += d;
            monoPromise += d;
            active.startAt += d;
            active.promisedEndAt += d;
            store.saveSessions(sessions);
            // 锁屏期间浮层可能被系统收回，这里补回来；展开态的计时条还在就只刷文字，
            // 免得 resume 时球和计时条同时出现在屏幕上
            if (bar != null) updateBarText();
            else showIndicator();
            startTick();
            updateIndicator();
        } else {
            active.startAt += d;   // 睡一夜不能被记成「实际 500 分钟」
            endSession("left");
        }
    }

    /** 屏幕是否亮着；取不到就当亮着（宁可恢复也不要把计时卡死） */
    private boolean screenInteractive() {
        try {
            android.os.PowerManager pm = (android.os.PowerManager) getSystemService(POWER_SERVICE);
            return pm == null || pm.isInteractive();
        } catch (Exception e) {
            return true;
        }
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        store = new SessionStore(this);
        store.closeOrphans();
        cancelTimerNotification();   // 清掉上次进程被杀留下的常驻通知
        mutePkg = "";                // 服务重启后不该带着旧的静音状态
        paused = false;              // 同理：重连后不能停在「暂停」上把 tick 卡死
        pausedAt = 0L;
        sessions = store.loadSessions();
        targets = store.getTargets();
        enabled = store.isEnabled();
        shape = store.getShape();

        AccessibilityServiceInfo info = getServiceInfo();
        if (info != null) {
            info.eventTypes = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED;
            info.feedbackType = AccessibilityServiceInfo.FEEDBACK_GENERIC;
            info.notificationTimeout = 100;
            setServiceInfo(info);
        }

        try {
            registerReceiver(screenOffRx, new IntentFilter(Intent.ACTION_SCREEN_OFF));
        } catch (Exception ignored) {
        }
        try {
            registerReceiver(screenOnRx, new IntentFilter(Intent.ACTION_SCREEN_ON));
        } catch (Exception ignored) {
        }
        try {
            registerReceiver(userPresentRx, new IntentFilter(Intent.ACTION_USER_PRESENT));
        } catch (Exception ignored) {
        }
    }

    @Override
    public void onInterrupt() {
    }

    /** 转屏：状态栏高度可能变；浮层按记录的比例重算并重新 clamp */
    @Override
    public void onConfigurationChanged(Configuration cfg) {
        super.onConfigurationChanged(cfg);
        sbH = -1;
        if (ind != null && indLp != null) {
            int[] pos = restoredPos(indLp.width, indLp.height);
            indX = pos[0];
            indY = pos[1];
            // 原来贴边的球，转屏后要重新贴边，否则会被按比例甩到屏幕中间
            int swNow = getResources().getDisplayMetrics().widthPixels;
            if (indX + indLp.width / 2 > swNow * 3 / 4) {
                indX = Math.max(0, swNow - indLp.width - dp(EDGE_DP));
            } else if (indX + indLp.width / 2 < swNow / 4) {
                indX = dp(EDGE_DP);
            }
            indLp.x = indX;
            indLp.y = indY;
            try {
                wm.updateViewLayout(ind.root, indLp);
            } catch (Exception ignored) {
            }
            store.setIndicatorPos(indX, indY, swNow,
                    getResources().getDisplayMetrics().heightPixels);   // 落库，收回再展开不会跳回中间
        }
        if (bar != null && barLp != null) {
            h.post(reClamp);
        }
    }

    @Override
    public void onDestroy() {
        removeAll();
        try {
            unregisterReceiver(screenOffRx);
        } catch (Exception ignored) {
        }
        try {
            unregisterReceiver(screenOnRx);
        } catch (Exception ignored) {
        }
        try {
            unregisterReceiver(userPresentRx);
        } catch (Exception ignored) {
        }
        instance = null;
        super.onDestroy();
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null || event.getEventType() != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return;
        CharSequence cs = event.getPackageName();
        if (cs == null) return;
        String pkg = cs.toString();
        if (pkg.equals(getPackageName())) return;
        handleForeground(pkg);
    }

    private void handleForeground(String pkg) {
        // 网页会话（在电脑上看）：手机前台是谁跟它毫无关系，一律直接 return —
        // 既不排 60 秒的离开判定，也不碰浮层。它只靠手动结束 / 到点 / 2 小时兜底收尾。
        if (active != null && active.isWeb()) return;

        // 锁屏暂停期间一律不处理：锁屏界面 / SystemUI 的窗口事件不是「离开」，
        // 否则睡前锁个屏，60 秒后又被判成 left，解锁回来照样弹门
        if (paused) {
            // 兜底：个别 ROM 不派发 SCREEN_ON / USER_PRESENT，窗口事件+屏幕亮且已解锁才算回来
            if (!screenInteractive() || keyguardLocked()) return;
            resumeFromPause();
            // 会话恢复了：这条多半是锁屏 / SystemUI 事件，忽略，15 秒内 tick 会自校正
            if (active != null) return;
            // 会话已因锁屏太久被结算：继续按正常流程处理，这条可能就是「回到目标 App」
            
        }

        // 注意：这里刻意不再用「fg 没变就直接 return」做去重。
        // 从桌面再次打开同一个目标 App 时，很多 ROM 不会派发「离开该 App」的事件，
        // fg 仍等于该包名，于是永远不再弹闸门。改由 active / gateRoot / 防抖三道闸判定。

        // 诊断日志只在闸门存在、或刚消失 10 秒内写，平时一条都不记
        long evNow = SystemClock.elapsedRealtime();
        boolean logIt = gateRoot != null || (gateGoneAt > 0 && evNow - gateGoneAt < 10000);
        if (logIt) {
            logEvent("pkg=" + pkg + " gate=" + (gateRoot != null ? "有" : "无")
                    + " active=" + (active != null ? "有" : "无"));
        }

        // 闸门只属于它正在拦的那个 App；用户真的走了才撤掉，否则会盖住桌面/别的应用
        // （removeGate 会把 fg 置空，所以 fg 必须在它之后赋值）
        // v0.9.0：这里不能「包名不同就撤」——横屏游戏会不停冒出辅助窗口（游戏助手、
        // 悬浮球、语音 SDK、应用宝 SDK），撤一次又弹一次，用户根本选不完。
        boolean keptForeign = false;
        if (gateRoot != null && !pkg.equals(gatePkg)) {
            boolean real = isRealApp(pkg) && !isIme(pkg) && !pkg.equals(getPackageName());
            long shownFor = SystemClock.elapsedRealtime() - gateShownAt;
            // 回桌面 = 「我今天不选了」，不受宽限期保护，否则会全屏盖住桌面
            boolean home = real && pkg.equals(homePkg());
            if (home || (real && shownFor > graceForThisGate)) {
                if (!home) noteGateLoop();   // 只有「被别的应用挤走」才算反复，回桌面不算
                if (logIt) logEvent("removed: pkg=" + pkg + " shownFor=" + shownFor + "ms" + (home ? " home" : ""));
                removeGate();
            } else {
                if (logIt) logEvent("kept: pkg=" + pkg + " shownFor=" + shownFor + "ms");
                keptForeign = real;          // 辅助窗口不能覆盖 fg，否则声明时会以为「人不在目标 App」而重拉一次
            }
        }
        if (!keptForeign) fg = pkg;

        // 刚点过「结束」的那个 App：回到它不再弹门，直到用户真的换到别的应用。
        // 输入法 / systemui 的窗口事件不算离开，否则在抖音里点搜索框就会把静音解除掉。
        // 静音只在「刚结束的那一小段时间 + 同一个 App」内生效。
        // v0.4.x 的坑：无条件 mpkg 相同就 return，配上本机 launcher 不派发窗口事件 = 永久禁弹。
        // 反过来也不能「任何事件都清」——输入法/通知栏一弹就把静音清掉，等于没静音。
        if (mutePkg.length() > 0) {
            if (pkg.equals(mutePkg)) {
                if (SystemClock.elapsedRealtime() < muteUntil) return;
                mutePkg = "";                                  // 时间窗过了，照常问
            } else if (isRealApp(pkg) && !isIme(pkg)) {
                mutePkg = "";                                  // 真的换到别的应用才解除
            }
        }

        if (!enabled) {
            if (active != null && !active.appPkg.equals(pkg)) endSession("forceEnd");
            return;
        }

        if (targets.contains(pkg)) {
            cancelLeave();
            if (active != null) {
                // 闸一：已有会话。同一个 App 的重复事件直接放行。
                if (active.appPkg.equals(pkg)) {
                    // A→B→A：切回发起这次会话的那个应用，显示名也跟着回来
                    if (active.lastPkg != null && !active.lastPkg.equals(pkg)) setCurrentApp(pkg);
                    // 卡片可能被通知栏/输入法挤掉，回到这个 App 时补回来
                    if (escalated && cardRoot == null) showCard();
                    return;
                }
                // v0.10.4：目标应用之间互切是**同一段连续使用**——总时间固定，
                // 不结束旧会话、不弹新闸门、不重算，只把「现在在哪」换成新包名。
                // 网页会话与手机前台无关（本函数开头已早退），这里只兜底不顶掉它。
                if (active.isWeb()) return;
                setCurrentApp(pkg);
                return;
            }
            if (gateRoot != null) return;            // 闸二：闸门已经在显示
            long now = SystemClock.elapsedRealtime();
            if (now - lastGateAt < 1500) return;     // 闸三：防抖，连点/连开不连弹
            lastGateAt = now;
            showGate(pkg);
        } else {
            // 离开目标 App：撤掉提醒类浮层，60 秒后判结束
            if (active != null) {
                removeStrip();
                removeCard();
                // 去掉了「fg 没变就 return」这层去重，非目标包名的重复事件会一直进来，
                // 所以倒计时已经在跑就不再重置，否则拉一下通知栏就能把结束时间无限往后推
                if (leaveR == null) scheduleLeave();
            }
        }
    }

    // ---------- 离开判定（B2：超 60 秒算结束） ----------

    private void scheduleLeave() {
        cancelLeave();
        leaveR = new Runnable() {
            @Override public void run() {
                // 判「离开」看的是集合：只要前台还是任一目标应用，这段使用就没断
                boolean stillInScope = fg != null && targets.contains(fg);
                if (active != null && (leaveAtScreenOff || !stillInScope)) endSession("left");
            }
        };
        h.postDelayed(leaveR, 60_000L);
    }

    private void cancelLeave() {
        leaveAtScreenOff = false;
        if (leaveR != null) {
            h.removeCallbacks(leaveR);
            leaveR = null;
        }
    }

    /**
     * 主动查当前前台包名；拿不到返回 ""（部分 ROM 限制时不强求）。
     * 本机 launcher 不派发窗口事件，所以「用户划掉抖音」这件事不会通过
     * TYPE_WINDOW_STATE_CHANGED 告诉我们，必须靠 tick 每轮自己核对一次。
     */
    private String foregroundByWindows() {
        try {
            java.util.List<android.view.accessibility.AccessibilityWindowInfo> ws = getWindows();
            if (ws == null) return "";
            for (android.view.accessibility.AccessibilityWindowInfo w : ws) {
                if (w == null) continue;
                // 只要应用窗口：状态栏 / 输入法 / 壁纸也在列表里，直接取第一个会把它们当成前台
                if (w.getType() != android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION) continue;
                android.view.accessibility.AccessibilityNodeInfo root = w.getRoot();
                if (root == null) continue;
                CharSequence p = root.getPackageName();
                String s = p == null ? "" : p.toString();
                root.recycle();
                if (s.length() == 0 || s.equals(getPackageName())) continue;
                if (!isRealApp(s) || isIme(s)) continue;
                return s;
            }
        } catch (Exception ignored) {
        }
        return "";
    }

    // ---------- 闸门 ----------

    private void showGate(String pkg) {
        if (gateRoot != null) return;
        gatePkg = pkg;
        long nowGate = SystemClock.elapsedRealtime();
        // 自愈：这个应用 1 分钟内已经被别的包名事件撤掉 3 次 → 它周边辅助窗口太多，
        // 这次把宽限期提到 120 秒，先把选择做完再说
        if (gateLoopPkg.equals(pkg) && gateLoopCount >= 3
                && nowGate - gateLoopAt < GATE_LOOP_WINDOW_MS) {
            graceForThisGate = GATE_GRACE_LOOP_MS;
            toast("这个应用窗口太多，闸门这次会停留久一点");
        } else {
            graceForThisGate = GATE_GRACE_MS;
        }
        String label = appLabel(pkg);
        gateRoot = Overlays.gate(this, label, lastSessionText(pkg),
                new Overlays.OnEnter() {
                    @Override public void onEnter(String purposeId, String purposeLabel, String note, int budgetMin) {
                        onDeclared(SessionStore.KIND_APP, "", "", purposeId, purposeLabel, note, budgetMin);
                    }
                },
                new Overlays.OnAction() {
                    @Override public void run() { cancelGate(); }
                });

        // 闸门刻意铺满整屏：它是「必须做一个选择」的界面，唯一的出口是界面里的
        // 「算了，不看了」按钮。这样全面屏手势在闸门期间不可用是有意为之，
        // 详见 README「交互约定」——不要为了「能划走」再让出底部手势区。
        gateLp = baseParams(WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT);
        gateLp.flags = WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN;
        gateLp.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN;
        try {
            wm.addView(gateRoot, gateLp);
            // 只有真的上屏才开始算宽限期；addView 抛异常时不能给它「已经显示很久」的错觉
            gateShownAt = SystemClock.elapsedRealtime();
            gateGoneAt = 0;
            logEvent("show: pkg=" + pkg + " grace=" + graceForThisGate + "ms");
            scheduleGateGraceCheck();
        } catch (Exception e) {
            gateRoot = null;
            logEvent("show-failed: " + e.getClass().getSimpleName());
        }
    }

    /**
     * 宽限期到点复查一次：用户可能真的走了，而走了之后一个窗口事件都没有，
     * 只靠事件驱动就会把闸门永远留在屏幕上。这里主动看一眼当前应用窗口，
     * 只有拿到明确的「别的真应用」才撤，拿不到就继续留着。
     */
    private void scheduleGateGraceCheck() {
        cancelGateGraceCheck();
        gateGraceR = new Runnable() {
            @Override public void run() {
                gateGraceR = null;
                if (gateRoot == null) return;
                if (paused) return;                       // 锁屏期间不判，交给解锁后的窗口事件
                String cur = foregroundByWindows();
                if (cur.length() == 0 || cur.equals(gatePkg)) return;
                // 关键：getWindows() 里最上面的常常是游戏助手/悬浮球，光看「第一个应用窗口」
                // 会在 15 秒到点时被它们骗走。只要目标应用的窗口还在，就必须留着闸门。
                if (hasAppWindow(gatePkg)) return;
                noteGateLoop();                           // 复查撤门也是「反复被撤」，否则 120 秒自愈永远升不上去
                logEvent("removed(grace): pkg=" + cur + " shownFor="
                        + (SystemClock.elapsedRealtime() - gateShownAt) + "ms");
                removeGate();
            }
        };
        h.postDelayed(gateGraceR, graceForThisGate + 300L);
    }

    private void cancelGateGraceCheck() {
        if (gateGraceR != null) {
            h.removeCallbacks(gateGraceR);
            gateGraceR = null;
        }
    }

    /** 只在「因别的包名窗口事件撤门」这条路径上计数；onDeclared / cancelGate 不走这里 */
    private void noteGateLoop() {
        if (gateRoot == null || gatePkg.length() == 0) return;
        long now = SystemClock.elapsedRealtime();
        if (gateLoopPkg.equals(gatePkg) && now - gateLoopAt < GATE_LOOP_WINDOW_MS) {
            gateLoopCount++;
        } else {
            gateLoopPkg = gatePkg;
            gateLoopCount = 1;
            gateLoopAt = now;
        }
    }

    private void removeGate() {
        cancelGateGraceCheck();   // 闸门要撤了，到点复查就没意义
        if (gateRoot == null) {
            fg = "";   // 闸门撤掉后清掉前台记录，保证下次窗口事件能重新触发
            return;
        }
        try {
            wm.removeView(gateRoot);
        } catch (Exception ignored) {
        }
        gateRoot = null;
        gateGoneAt = SystemClock.elapsedRealtime();   // 日志窗口：刚消失这 10 秒还要记事件
        fg = "";       // 同上：不清空的话，从桌面再进同一个 App 时会被旧的 fg 卡住
    }

    private void onDeclared(String kind, String siteHost, String siteName,
                            String purposeId, String purposeLabel, String note, int budgetMin) {
        boolean web = SessionStore.KIND_WEB.equals(kind);
        // 应用会话 = 闸门拦下的那个包名；网页会话 = "web:" + host（只是标识，不进 targets）
        String targetPkg = web ? WEB_PREFIX + (siteHost == null ? "" : siteHost) : gatePkg;
        mutePkg = "";    // 已经重新声明过，静音解除
        gateGoneAt = 0;  // 声明后不要再记 10 秒旧日志，免得把有用记录挤掉
        gateLoopPkg = "";   // 用户已经选完了：循环计数归零，否则下次进来会被误判成循环
        gateLoopCount = 0;
        // 网页会话不在任何应用里，不能拿「人是否已经在目标 App」来判断要不要拉起
        boolean alreadyForeground = !web && targetPkg.equals(fg);
        try {
            removeGate();
            // removeGate 会把 fg 清空；人其实就在目标 App 里的话要还原，
            // 否则 3 分钟后的「还继续吗」卡片会因为 fg 对不上而不弹
            if (alreadyForeground) fg = targetPkg;

            if (web) {
                // 上一段留下的提醒类浮层 / 到点通知 / 离开倒计时，全部作废
                cancelLeave();
                removeStrip();
                removeCard();
                cancelDeadlineNotification();
            }

            long nowWall = System.currentTimeMillis();
            paused = false;        // 新会话绝不继承上一段的暂停状态
            monoStart = SystemClock.elapsedRealtime();
            monoPromise = monoStart + budgetMin * 60_000L;

            SessionStore.Session s = new SessionStore.Session();
            s.id = nowWall + "-" + (int) (Math.random() * 900 + 100);
            s.appPkg = targetPkg;
            s.lastPkg = targetPkg;   // 刚声明时人就发起这段会话的应用里
            s.purposeId = purposeId;
            s.purposeLabel = purposeLabel;
            s.note = note;
            s.budgetMin = budgetMin;
            s.extendCount = 0;
            s.startAt = nowWall;
            s.promisedEndAt = nowWall + budgetMin * 60_000L;
            s.endAt = 0;
            s.exitReason = "";
            s.kind = web ? SessionStore.KIND_WEB : SessionStore.KIND_APP;
            s.siteHost = web ? (siteHost == null ? "" : siteHost) : "";
            s.siteName = web ? (siteName == null ? "" : siteName) : "";

            active = s;
            sessions.add(s);
            store.saveSessions(sessions);

            warned = false;
            escalated = false;

            showIndicator();
            // 仅在还没到目标 App 前台时才拉起，否则等于在它自己的 task 上重放 LAUNCHER，容易白屏或被 ROM 拒绝
            // 网页会话绝不拉起任何东西：它只是在记账
            if (!web && !alreadyForeground) launch(targetPkg);
            startTick();
        } catch (Exception e) {
            // 任何异常都不能把闸门留在屏幕上
            removeGate();
            active = null;
            removeIndicator();
            toast("没启动成功：" + e.getClass().getSimpleName());
        }
    }

    /** 用户改主意了：撤掉闸门并回到桌面，不留任何浮层 */
    private void cancelGate() {
        removeGate();
        fg = "";   // 回桌面后前台未知，清空以便下次进入目标 App 时重新触发
        lastGateAt = 0L;   // 复位防抖，否则取消后 1.5 秒内重进会被防抖静默放行
        gateLoopPkg = "";  // 用户主动取消：循环计数归零，别把下次正常进入当成循环
        gateLoopCount = 0;
        if (active == null) {
            removeBar();
            removeIndicator();
            removeStrip();
            removeCard();
        }
        try {
            Intent home = new Intent(Intent.ACTION_MAIN);
            home.addCategory(Intent.CATEGORY_HOME);
            home.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(home);
        } catch (Exception ignored) {
        }
    }

    private void launch(String pkg) {
        try {
            Intent i = getPackageManager().getLaunchIntentForPackage(pkg);
            if (i == null) {
                endSession("launchFailed");
                toast("打不开这个应用");
                return;
            }
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Exception e) {
            endSession("launchFailed");
        }
    }

    // ---------- 计时指示器：统一入口 ----------

    /** 按 shape 建当前形态；notify 只发常驻通知，不往屏幕上盖东西 */
    private void showIndicator() {
        cancelCollapse();
        if (active == null) return;
        // 网页会话必须走通知：你在电脑前看，手机上盖一个胶囊没有意义，还挡屏幕
        boolean web = active.isWeb();
        if (web || SessionStore.SHAPE_NOTIFY.equals(shape)) {
            removeFloat();
            if (canNotify()) {
                notifyTimer();
                return;
            }
            if (!web) {
                // 通知权限没了就降级，绝不能让计时在屏幕上彻底消失。
                // 只改内存不写库：用户的「常驻通知」偏好不该被这次降级永久改掉
                shape = SessionStore.SHAPE_BALL;
                toast("没有通知权限，先用小球");
            } else {
                // 网页会话没权限时退回球，同时明确告诉他去哪儿开
                toast("打开通知权限，锁屏才能看到网页计时");
            }
        }
        if (ind != null) {
            updateIndicator();
            return;
        }
        boolean pill = !web && SessionStore.SHAPE_PILL.equals(shape);   // 网页会话不适用胶囊
        ind = Overlays.indicator(this, pill);
        int w = dp(Overlays.BALL_DP);
        int hgt = dp(Overlays.BALL_DP);
        if (pill) {
            w = dp(Overlays.PILL_W_DP);
            hgt = dp(Overlays.PILL_H_DP);
        }

        indLp = baseParams(w, hgt);
        indLp.gravity = Gravity.TOP | Gravity.START;
        indLp.flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN;

        int[] pos = restoredPos(w, hgt);
        indX = pos[0];
        indY = pos[1];
        indLp.x = indX;
        indLp.y = indY;

        attachIndicatorTouch();

        try {
            wm.addView(ind.root, indLp);
        } catch (Exception e) {
            ind = null;
            indLp = null;
        }
        updateIndicator();
    }

    /** 三种形态都要撤干净：浮层 + 通知 + 待触发的 6 秒收回 */
    private void removeIndicator() {
        cancelCollapse();
        cancelLongPress();
        removeFloat();
        cancelTimerNotification();
    }

    /** 文字与配色刷新；球/胶囊/计时条/通知都在这里对齐同一份单调时钟 */
    private void updateIndicator() {
        if (active == null) return;
        long now = SystemClock.elapsedRealtime();
        int used = (int) (Math.max(0, now - monoStart) / 60_000L);
        int budget = (int) Math.max(1, (monoPromise - monoStart) / 60_000L);
        boolean warn = now >= monoPromise;
        // 中途换过应用就显示「现在这个」，没换过仍用用途——浮层上只出现一个名字
        String who = currentAppLabel();
        if (who.length() > 4) who = who.substring(0, 4);   // 96dp 胶囊放不下长应用名，截断免得吃掉分钟数
        String name = who.length() > 0 ? who : active.purposeLabel;
        if (ind != null) Overlays.indicatorState(this, ind, name, used, budget, warn);
        if (bar != null) updateBarText();
        if (SessionStore.SHAPE_NOTIFY.equals(shape) || active.isWeb()) notifyTimer();
    }

    /** 单击球/胶囊 → 展开成那条计时条；6 秒无操作自己收回 */
    private void openBar() {
        if (active == null) return;
        cancelLongPress();
        if (SessionStore.SHAPE_NOTIFY.equals(shape)) {
            notifyTimer();
            return;
        }
        if (bar != null) {
            armCollapse();
            return;
        }
        removeFloat();     // 球/胶囊让位给计时条，绝不同时显示两个
        showBar();
        if (bar == null) {
            showIndicator();   // 计时条没加上就退回球/胶囊，不能什么都不剩
            return;
        }
        armCollapse();
    }

    /** 收回成球/胶囊 */
    private void collapse() {
        if (active == null) return;
        if (bar == null) return;
        removeBar();
        showIndicator();
    }

    private void armCollapse() {
        if (active == null || bar == null) return;
        cancelCollapse();
        collapseR = new Runnable() {
            @Override public void run() {
                collapseR = null;
                collapse();
            }
        };
        h.postDelayed(collapseR, COLLAPSE_MS);
    }

    private void cancelCollapse() {
        if (collapseR != null) {
            h.removeCallbacks(collapseR);
            collapseR = null;
        }
    }

    // ---------- 球 / 胶囊：点击、长按、拖动 ----------

    private void attachIndicatorTouch() {
        if (ind == null) return;
        ind.root.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View v, MotionEvent e) {
                if (active == null) return true;
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downRawX = e.getRawX();
                        downRawY = e.getRawY();
                        pressX = indX;
                        pressY = indY;
                        dragging = false;
                        longPressed = false;
                        armLongPress();
                        return true;
                    case MotionEvent.ACTION_MOVE: {
                        int dx = (int) (e.getRawX() - downRawX);
                        int dy = (int) (e.getRawY() - downRawY);
                        if (!dragging && Math.abs(dx) + Math.abs(dy) > dp(6)) {
                            dragging = true;
                            cancelLongPress();
                        }
                        if (dragging) moveIndicator(pressX + dx, pressY + dy);
                        return true;
                    }
                    case MotionEvent.ACTION_UP: {
                        cancelLongPress();
                        boolean wasDrag = dragging;
                        dragging = false;
                        if (active == null) return true;
                        if (wasDrag) {
                            snapIndicator();       // 松手吸附到最近的左右边缘并持久化
                        } else if (!longPressed) {
                            h.post(expandR);       // 单击展开（放到本轮事件之后，见 expandR 注释）
                        }
                        return true;
                    }
                    case MotionEvent.ACTION_CANCEL: {
                        cancelLongPress();
                        boolean wasDrag = dragging;
                        dragging = false;
                        if (wasDrag) snapIndicator();
                        return true;
                    }
                }
                return true;
            }
        });
    }

    /** 长按直接结束会话 */
    private void armLongPress() {
        cancelLongPress();
        longPressR = new Runnable() {
            @Override public void run() {
                longPressR = null;
                if (active == null || dragging) return;   // 已经在拖就别结束
                longPressed = true;
                if (ind != null) {
                    ind.root.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
                }
                endSession("manual");
            }
        };
        h.postDelayed(longPressR, LONG_PRESS_MS);
    }

    private void cancelLongPress() {
        if (longPressR != null) {
            h.removeCallbacks(longPressR);
            longPressR = null;
        }
    }

    private void moveIndicator(int x, int y) {
        if (ind == null || indLp == null) return;
        int sw = screenW();
        int w = indLp.width;
        int hgt = indLp.height;
        indX = Math.max(0, Math.min(x, Math.max(0, sw - w)));
        indY = clampY(y, hgt);
        indLp.x = indX;
        indLp.y = indY;
        try {
            wm.updateViewLayout(ind.root, indLp);
        } catch (Exception ignored) {
        }
    }

    /** 松手吸附最近的左右边缘，并记住位置（存像素 + 当时的屏幕尺寸） */
    private void snapIndicator() {
        if (ind == null || indLp == null) return;
        int sw = screenW();
        int w = indLp.width;
        int edge = dp(EDGE_DP);
        int mid = indX + w / 2;
        indX = mid < sw / 2 ? edge : Math.max(edge, sw - w - edge);
        indY = clampY(indY, indLp.height);
        indLp.x = indX;
        indLp.y = indY;
        try {
            wm.updateViewLayout(ind.root, indLp);
        } catch (Exception ignored) {
        }
        store.setIndicatorPos(indX, indY, sw, screenH());
    }

    private void removeFloat() {
        if (ind == null) return;
        try {
            wm.removeView(ind.root);
        } catch (Exception ignored) {
        }
        ind = null;
        indLp = null;
    }

    /**
     * 取上次的位置：没存过 → 右侧居中；存过但屏幕尺寸变了 → 按比例换算；
     * 最后统一 clamp（上不压状态栏，下不出屏，左右不出屏）。
     */
    private int[] restoredPos(int w, int hgt) {
        int sw = screenW();
        int sh = screenH();
        int[] raw = store.indicatorPos();
        int x, y;
        if (raw[0] < 0) {
            x = sw - w - dp(EDGE_DP);
            y = (sh - hgt) / 2;
        } else {
            x = raw[0];
            y = raw[1];
            if (raw[2] > 0 && raw[3] > 0 && (raw[2] != sw || raw[3] != sh)) {
                x = (int) ((long) raw[0] * sw / raw[2]);
                y = (int) ((long) raw[1] * sh / raw[3]);
            }
        }
        x = Math.max(0, Math.min(x, Math.max(0, sw - w)));
        y = clampY(y, hgt);
        return new int[]{x, y};
    }

    // ---------- 计时条（展开态） ----------

    private void showBar() {
        if (bar != null) return;
        bar = Overlays.bar(this, "", new Overlays.OnAction() {
            @Override public void run() { extend(5); }
        }, new Overlays.OnAction() {
            @Override public void run() { endSession("manual"); }
        });
        // 标签自身限宽：文字再长也只在自己这里省略，窗口宽度永远不超过一屏
        bar.label.setMaxWidth(Math.max(dp(80), screenW() - dp(160)));

        barLp = baseParams(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT);
        barLp.gravity = Gravity.TOP | Gravity.START;
        barLp.flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN;
        // 从球/胶囊的位置展开，视线不用跳
        barX = indX > 0 ? indX : dp(12);
        barY = indY > 0 ? indY : statusBarH() + dp(EDGE_DP);
        barLp.x = barX;
        barLp.y = barY;

        bar.root.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        armCollapse();     // 任何点击都重置 6 秒
                        downX = e.getRawX();
                        downY = e.getRawY();
                        return true;
                    case MotionEvent.ACTION_MOVE: {
                        int dx = (int) (e.getRawX() - downX);
                        int dy = (int) (e.getRawY() - downY);
                        if (Math.abs(dx) + Math.abs(dy) < dp(6)) return true;
                        downX = e.getRawX();
                        downY = e.getRawY();
                        armCollapse();     // 拖动也算操作
                        clampMove(dx, dy);
                        return true;
                    }
                }
                return true;
            }
        });

        try {
            wm.addView(bar.root, barLp);
        } catch (Exception e) {
            bar = null;
        }
        if (bar != null) {
            updateBarText();
            bar.root.post(reClamp);    // 布局完成后按真实宽度再夹一次
        }
    }

    /** 拖出屏幕会让「一键结束」永久消失，必须夹住（上不压状态栏） */
    private void clampMove(int dx, int dy) {
        if (bar == null || barLp == null) return;
        int sw = screenW();
        int w = bar.root.getWidth() > 0 ? bar.root.getWidth() : dp(200);
        int hgt = bar.root.getHeight() > 0 ? bar.root.getHeight() : dp(44);
        barX = Math.max(dp(EDGE_DP), Math.min(barX + dx, Math.max(dp(EDGE_DP), sw - w - dp(EDGE_DP))));
        barY = clampY(barY + dy, hgt);
        barLp.x = barX;
        barLp.y = barY;
        try {
            wm.updateViewLayout(bar.root, barLp);
        } catch (Exception ignored) {
        }
    }

    /** 计时条宽度变了 / 转屏了，都靠这里重新夹进可见区域 */
    private void clampBar() {
        if (bar == null || barLp == null) return;
        int sw = screenW();
        bar.label.setMaxWidth(Math.max(dp(80), sw - dp(160)));
        int w = bar.root.getWidth() > 0 ? bar.root.getWidth() : dp(200);
        int hgt = bar.root.getHeight() > 0 ? bar.root.getHeight() : dp(44);
        barX = Math.max(dp(EDGE_DP), Math.min(barX, Math.max(dp(EDGE_DP), sw - w - dp(EDGE_DP))));
        barY = clampY(barY, hgt);
        barLp.x = barX;
        barLp.y = barY;
        try {
            wm.updateViewLayout(bar.root, barLp);
        } catch (Exception ignored) {
        }
    }

    private void removeBar() {
        cancelCollapse();
        if (bar == null) return;
        try {
            wm.removeView(bar.root);
        } catch (Exception ignored) {
        }
        bar = null;
    }

    private void updateBarText() {
        if (bar == null || active == null) return;
        long used = Math.max(0, (SystemClock.elapsedRealtime() - monoStart) / 60_000L);
        int budget = (int) ((monoPromise - monoStart) / 60_000L);
        // 互切后先说清「现在在哪个应用」，再是用途与时长；没换过就保持原样
        String who = currentAppLabel();
        String prefix = who.length() > 0 ? who + " · " : "";
        if (used > budget) {
            bar.label.setText(prefix + active.purposeLabel + " · 已 " + used + " / 承诺 " + budget + " · 超 " + (used - budget) + " 分");
            bar.label.setTextColor(0xFFFF8A8A);
        } else {
            bar.label.setText(prefix + active.purposeLabel + " · 已 " + used + " / 承诺 " + budget + " 分钟");
            bar.label.setTextColor(0xFFF2F2F2);
        }
        // 已达续时上限就撤掉「＋5」，不让一个写着加时的按钮去做结束的事
        bar.plus.setVisibility(active.extendCount >= 3 ? View.GONE : View.VISIBLE);
        if (bar.root != null) bar.root.post(reClamp);
    }

    // ---------- 常驻通知（notify 形态） ----------

    private void notifyTimer() {
        if (active == null) return;
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm == null) return;
        ensureChannel(nm);
        long now = SystemClock.elapsedRealtime();
        int used = (int) (Math.max(0, now - monoStart) / 60_000L);
        int budget = (int) Math.max(1, (monoPromise - monoStart) / 60_000L);
        boolean warn = now >= monoPromise;
        try {
            Intent open = new Intent(this, MainActivity.class);
            open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            PendingIntent pi = PendingIntent.getActivity(this, 1, open,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

            // 通知上的「结束」：包内广播，不用把人拉进 App
            PendingIntent endPi = PendingIntent.getBroadcast(this, 2,
                    new Intent(ACTION_END).setPackage(getPackageName()),
                    PendingIntent.FLAG_IMMUTABLE);
            // 通知上的「＋5 分钟」：同样走包内广播，不把人从当前应用拽走
            PendingIntent plusPi = PendingIntent.getBroadcast(this, 3,
                    new Intent(ACTION_EXTEND).setPackage(getPackageName()),
                    PendingIntent.FLAG_IMMUTABLE);

            Notification.Builder b = new Notification.Builder(this, CH_TIMER);
            b.setSmallIcon(android.R.drawable.ic_menu_recent_history);
            // 互切后标题说清现在在哪个应用；没换过就保持原样（一个名字都不多）
            String who = currentAppLabel();
            String title = who.length() > 0 ? who + " · " + active.purposeLabel : active.purposeLabel;
            // 超时只在文案上体现（LOW channel 不能染红，也不能自己每秒改）
            b.setContentTitle(warn ? title + " · " + used + "/" + budget + " 分"
                    : title + " · " + used + " / " + budget + " 分");
            b.setContentText(warn ? "已经超过承诺的 " + budget + " 分钟，点这里结束"
                    : "承诺 " + budget + " 分钟，点开可以结束或续时");
            b.setOngoing(true);
            b.setOnlyAlertOnce(true);
            b.setShowWhen(true);
            // 与浮层用同一个单调基准，否则改系统时间后切形态分钟数会跳
            b.setWhen(System.currentTimeMillis() - (SystemClock.elapsedRealtime() - monoStart));
            b.setUsesChronometer(true);   // 秒数交给系统自己走，Service 不用每秒刷
            b.setContentIntent(pi);
            b.setCategory(Notification.CATEGORY_STOPWATCH);
            b.setVisibility(Notification.VISIBILITY_PUBLIC);
            android.graphics.Bitmap icBmp = android.graphics.BitmapFactory.decodeResource(
                    getResources(), android.R.drawable.ic_menu_close_clear_cancel);
            Icon endIcon = icBmp != null
                    ? Icon.createWithBitmap(icBmp)
                    : Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel);
            Icon plusIcon = Icon.createWithResource(this, android.R.drawable.ic_menu_add);
            // 顺序：延时在前、结束在后（结束是负向操作，放最右边，别挨着误触）
            b.addAction(new Notification.Action.Builder(plusIcon, "＋5 分钟", plusPi).build());
            b.addAction(new Notification.Action.Builder(endIcon, "结束", endPi).build());
            nm.notify(NOTIF_ID, b.build());
        } catch (Exception ignored) {
            // 通知权限被拒时 notify 可能无效，但不能因此打断计时
        }
    }

    /** 低优先级常驻 channel，只建一次 */
    private void ensureChannel(NotificationManager nm) {
        if (channelReady) return;
        try {
            NotificationChannel ch = new NotificationChannel(CH_TIMER, "计时", NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("常驻显示这次已用多久");
            ch.setShowBadge(false);
            ch.setSound(null, null);
            nm.createNotificationChannel(ch);
            channelReady = true;
        } catch (Exception ignored) {
        }
    }

    private void cancelTimerNotification() {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) nm.cancel(NOTIF_ID);
        } catch (Exception ignored) {
        }
    }

    // ---------- 到点提醒（网页会话） ----------

    /**
     * 网页会话到点：发一条能看见的提醒（HIGH channel，默认不响铃但会震动）。
     * 为什么必须单独一条：网页会话的显示形态可能是球/胶囊，用户锁着屏看电脑时
     * 浮层根本看不见；常驻那条是 LOW 的静音通知，不该拿它当提醒。
     */
    private boolean notifyDeadline() {
        if (active == null || !active.isWeb()) return false;
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm == null || !canNotify()) return false;
        ensureDeadlineChannel(nm);
        int budget = (int) Math.max(1, (monoPromise - monoStart) / 60_000L);
        String site = active.siteName == null || active.siteName.length() == 0
                ? "网页" : active.siteName;
        try {
            Intent open = new Intent(this, MainActivity.class);
            open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            PendingIntent pi = PendingIntent.getActivity(this, 4, open,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            // 与常驻通知共用同一组包内广播 action：EndActionReceiver 里已经分流好了
            PendingIntent endPi = PendingIntent.getBroadcast(this, 5,
                    new Intent(ACTION_END).setPackage(getPackageName()),
                    PendingIntent.FLAG_IMMUTABLE);
            PendingIntent plusPi = PendingIntent.getBroadcast(this, 6,
                    new Intent(ACTION_EXTEND).setPackage(getPackageName()),
                    PendingIntent.FLAG_IMMUTABLE);

            Notification.Builder b = new Notification.Builder(this, CH_DEADLINE);
            b.setSmallIcon(android.R.drawable.ic_menu_recent_history);
            b.setContentTitle(site + " · 已经 " + budget + " 分钟");
            b.setContentText("承诺的时间到了。还看的话，给自己加 5 分钟。");
            b.setAutoCancel(true);          // 点一下 / 划掉都该走人，别让它变成第二条常驻
            b.setOnlyAlertOnce(true);
            b.setShowWhen(true);
            b.setWhen(System.currentTimeMillis());
            b.setContentIntent(pi);
            b.setCategory(Notification.CATEGORY_REMINDER);
            b.setVisibility(Notification.VISIBILITY_PUBLIC);
            // 渠道已 enableVibration(true)，这里再显式写一遍：部分 ROM 只认通知自带的 pattern
            b.setVibrate(new long[]{0, 400, 180, 400});
            b.setDefaults(Notification.DEFAULT_VIBRATE);
            Icon endIcon = Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel);
            Icon plusIcon = Icon.createWithResource(this, android.R.drawable.ic_menu_add);
            b.addAction(new Notification.Action.Builder(endIcon, "停止", endPi).build());
            b.addAction(new Notification.Action.Builder(plusIcon, "＋5 分钟", plusPi).build());
            // 渠道被单独关掉时 notify 也会静默失败，先看一下 importance
            NotificationChannel ch = nm.getNotificationChannel(CH_DEADLINE);
            if (ch != null && ch.getImportance() == NotificationManager.IMPORTANCE_NONE) return false;
            nm.notify(NOTIF_ID_DEADLINE, b.build());
            return true;
        } catch (Exception ignored) {
            return false;   // 没有通知权限时 notify 会被静默丢弃，但计时不受影响
        }
    }

    /** 到点提醒 channel：HIGH + 默认静音（不响铃）+ 震动，只建一次 */
    private void ensureDeadlineChannel(NotificationManager nm) {
        try {
            nm.deleteNotificationChannel("gate.deadline");   // 清掉 0.10.1 建过的孤儿渠道
        } catch (Exception ignored) {
        }
        if (deadlineChannelReady) return;
        try {
            NotificationChannel ch = new NotificationChannel(CH_DEADLINE, "到点提醒",
                    NotificationManager.IMPORTANCE_HIGH);   // HIGH 才有横幅；声音在下面关掉
            ch.setDescription("到点提醒");
            ch.setSound(null, null);       // 默认不响铃：凌晨到点也别把全家吵醒
            ch.enableVibration(true);
            ch.setVibrationPattern(new long[]{0, 400, 180, 400});   // 26+ 只认渠道层的 pattern
            ch.setShowBadge(true);
            nm.createNotificationChannel(ch);
            deadlineChannelReady = true;
        } catch (Exception ignored) {
        }
    }

    /** 撤掉到点提醒（结束 / 续时 / 新会话开始都要撤，否则会挂着一条过期的） */
    private void cancelDeadlineNotification() {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) { nm.cancel(NOTIF_ID_DEADLINE); nm.cancel(NOTIF_ID_DEBUG); }
        } catch (Exception ignored) {
        }
    }

    // ---------- 到点：A 提示条 → B 卡片 ----------

    private void startTick() {
        if (paused) return;              // 暂停期间绝不能让 tick 偷偷跑，否则恢复前就会判到点
        if (tickR != null) h.removeCallbacks(tickR);
        tickR = new Runnable() {
            @Override public void run() {
                if (active == null) return;
                if (paused) return;
                updateIndicator();

                boolean web = active.isWeb();

                // 主动核对前台：launcher 不派发窗口事件，关掉/划掉目标 App 后
                // 一个事件都不会来，只靠 handleForeground 的话会话永远不结束。
                // 网页会话跟手机前台无关，整段跳过（省一次 getWindows 遍历）。
                if (!web) {
                    String realFg = foregroundByWindows();
                    if (realFg.length() == 0 || !isRealApp(realFg) || isIme(realFg)) {
                        // 拿不到明确的前台应用（探针被限制 / 只有输入法窗口）：不判离开，等下一轮
                        probePkg = "";
                        probeHits = 0;
                    } else if (targets.contains(realFg)) {
                        // 仍在目标应用集合内（可能就是刚切过去的另一个目标 App）：
                        // 同一段连续使用，撤掉离开倒计时，只把「现在在哪」换一下
                        probePkg = "";
                        probeHits = 0;
                        fg = realFg;
                        setCurrentApp(realFg);
                        cancelLeave();
                    } else if (realFg.equals(probePkg)) {
                        probeHits++;
                        // 连拍两次才动手：通知栏下拉、悬浮窗这类一闪而过的窗口不该被判成离开
                        if (probeHits >= 2) {
                            // fg 可能还停在旧值上（没有离开事件），先纠正，
                            // 否则 leaveR 里那句「fg 还在集合里」永远为真、白等一场
                            fg = realFg;
                            removeStrip();
                            removeCard();
                            // leaveR == null 才排：每轮都 scheduleLeave 会把 60 秒无限往后推
                            if (leaveR == null) scheduleLeave();
                        }
                    } else {
                        probePkg = realFg;
                        probeHits = 1;
                    }
                }

                long now = SystemClock.elapsedRealtime();

                // 网页会话兜底：忘了关也不能把一整晚记成一段会话
                if (web && now > monoPromise + WEB_MAX_MS) {
                    endSession("overdue");
                    return;   // 会话已结，tick 由 endSession 撤掉，不再往下排
                }

                if (!warned && now >= monoPromise) {
                    warned = true;
                    // 网页会话：浮层可能被锁屏挡住 / 形态是通知，到点必须单独发一条提醒。
                    // 但通知权限被拒时 notifyDeadline 会直接返回，那时必须退回提示条，不能完全无声
                    if (web) {
                        if (!notifyDeadline()) showStrip();   // 发不出去就退回提示条，绝不无声
                    } else {
                        showStrip();
                    }
                }
                // 3 分钟后的「还继续吗」卡片只对应用会话有意义（网页会话没有前台可判断）
                if (!web && !escalated && now >= monoPromise + 3 * 60_000L) {
                    escalated = true;
                    removeStrip();
                    showCard();
                }
                h.postDelayed(this, 15_000L);
            }
        };
        h.postDelayed(tickR, 5_000L);
    }

    private void showStrip() {
        if (stripRoot != null || active == null) return;
        long over = Math.max(0, (SystemClock.elapsedRealtime() - monoPromise) / 60_000L);
        String text = "承诺的 " + active.budgetMin + " 分钟到了" + (over > 0 ? " · 已超 " + over + " 分钟" : "");
        stripRoot = Overlays.strip(this, text, new Overlays.OnAction() {
            @Override public void run() { extend(5); }
        }, new Overlays.OnAction() {
            @Override public void run() { endSession("manual"); }
        }, new Overlays.OnAction() {
            @Override public void run() { removeStrip(); }
        });

        stripLp = baseParams(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT);
        stripLp.gravity = Gravity.TOP | Gravity.START;
        stripLp.flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN;
        stripLp.x = dp(10);
        stripLp.y = dp(28);
        stripLp.width = getResources().getDisplayMetrics().widthPixels - dp(20);
        try {
            wm.addView(stripRoot, stripLp);
        } catch (Exception e) {
            stripRoot = null;
        }

        if (stripTimeR != null) h.removeCallbacks(stripTimeR);
        stripTimeR = new Runnable() {
            @Override public void run() { removeStrip(); }
        };
        h.postDelayed(stripTimeR, 20_000L);
    }

    private void removeStrip() {
        if (stripTimeR != null) {
            h.removeCallbacks(stripTimeR);
            stripTimeR = null;
        }
        if (stripRoot == null) return;
        try {
            wm.removeView(stripRoot);
        } catch (Exception ignored) {
        }
        stripRoot = null;
    }

    private void showCard() {
        if (cardRoot != null || active == null) return;
        // 已经不在任何目标应用里就别弹，否则会在微信/桌面上扣一个黑框。
        // 判集合：目标应用之间互切仍算「人还在里面」
        if (!targets.contains(fg)) return;
        removeStrip();

        long used = Math.max(0, (SystemClock.elapsedRealtime() - monoStart) / 60_000L);
        boolean canExtend = active.extendCount < 3;
        String sub = "你说过只看 " + active.budgetMin + " 分钟，已用 " + used + " 分钟"
                + (canExtend ? "" : "。已经续过 3 次了，这次先这样吧。");
        cardRoot = Overlays.card(this, "还继续吗？", sub, canExtend, new Overlays.OnAction() {
            @Override public void run() { extend(5); }
        }, new Overlays.OnAction() {
            @Override public void run() { endSession("manual"); }
        });

        // 只占屏宽 80% 的一张小卡片，窗口本身透明，背景仍然看得见
        int cw = (int) (getResources().getDisplayMetrics().widthPixels * 0.8f);
        cardLp = baseParams(cw, WindowManager.LayoutParams.WRAP_CONTENT);
        cardLp.gravity = Gravity.CENTER;
        cardLp.flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN;
        try {
            wm.addView(cardRoot, cardLp);
        } catch (Exception e) {
            cardRoot = null;
        }
    }

    private void removeCard() {
        if (cardRoot == null) return;
        try {
            wm.removeView(cardRoot);
        } catch (Exception ignored) {
        }
        cardRoot = null;
    }

    private void extend(int min) {
        if (active == null) return;
        if (active.extendCount >= 3) {
            toast("已到续时上限，只能点结束");
            return;
        }
        active.extendCount++;
        // 在原定到期时间上叠加，且只增不减：
        // 老写法 monoPromise = now + min 会把刚开 10 分钟连点 3 次 +5 变成只剩 5 分钟
        long nowMono = SystemClock.elapsedRealtime();
        long base = Math.max(monoPromise, nowMono);
        monoPromise = base + min * 60_000L;
        long nowWall = System.currentTimeMillis();
        active.promisedEndAt = Math.max(active.promisedEndAt, nowWall) + min * 60_000L;
        warned = false;
        escalated = false;
        removeStrip();
        removeCard();
        // 到点提醒已经没用（刚续了 5 分钟），必须撤掉，否则会挂着一条过期通知
        cancelDeadlineNotification();
        store.saveSessions(sessions);
        updateIndicator();
        if (bar != null) armCollapse();
    }

    // ---------- 结束 ----------

    private void endSession(String reason) {
        if (active == null) return;
        paused = false;
        active.endAt = System.currentTimeMillis();
        if (active.endAt < active.startAt) active.endAt = active.startAt;
        active.exitReason = reason;
        store.saveSessions(sessions);

        long used = Math.round(active.actualMin());
        // 例：放松一下 · 承诺 10 分 · 实际 13 分 · 续 1 次
        String summary = active.purposeLabel + " · 承诺 " + active.budgetMin
                + " 分 · 实际 " + used + " 分" + (active.extendCount > 0 ? " · 续 " + active.extendCount + " 次" : "");
        String msg = "本次 " + summary;
        String endedPkg = active.appPkg;
        // 中途换过应用：静音要压住「最后停留的那个」，否则回到 B 立刻重弹门
        String endedLast = active.lastPkg;
        active = null;
        probePkg = "";
        probeHits = 0;

        cancelLeave();
        cancelLongPress();
        dragging = false;
        if (tickR != null) h.removeCallbacks(tickR);
        removeBar();
        removeIndicator();     // 浮层 + 常驻通知 + 6 秒收回，全部撤干净
        removeStrip();
        removeCard();
        cancelDeadlineNotification();   // 到点提醒也一起撤：会话没了，这条就是垃圾
        warned = false;
        escalated = false;
        toast(msg);

        // 用户自己点了「结束」：把人送回闸口，并在主页顶部留一句「上一次用了多久」。
        // 网页会话例外：人可能正在别的界面/电脑前，拉回主页很突兀，只弹提示
        boolean webEnded = endedPkg != null && endedPkg.startsWith(WEB_PREFIX);
        if ("manual".equals(reason) && !webEnded) {
            // 不再静音：用户点完结束看小结，按返回回抖音时应重新弹门问用途/时长
            try {
                Intent i = new Intent(this, MainActivity.class);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                i.putExtra("summary", summary);
                startActivity(i);
            } catch (Exception ignored) {
            }
        }
    }

    private void removeAll() {
        cancelLeave();
        cancelLongPress();
        if (tickR != null) h.removeCallbacks(tickR);
        removeGate();
        removeBar();
        removeIndicator();
        removeStrip();
        removeCard();
        cancelDeadlineNotification();
    }

    // ---------- 小工具 ----------

    private WindowManager.LayoutParams baseParams(int w, int hgt) {
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams();
        lp.type = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY;
        lp.format = PixelFormat.TRANSLUCENT;
        lp.width = w;
        lp.height = hgt;
        return lp;
    }

    private int dp(float v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    private int screenW() {
        return getResources().getDisplayMetrics().widthPixels;
    }

    private int screenH() {
        return getResources().getDisplayMetrics().heightPixels;
    }

    /** 状态栏高度；取不到用 24dp 兜底，保证浮层永远不压状态栏 */
    private int statusBarH() {
        if (sbH > 0) return sbH;
        int v = 0;
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                WindowManager wmgr = (WindowManager) getSystemService(WINDOW_SERVICE);
                v = wmgr.getCurrentWindowMetrics().getWindowInsets()
                        .getInsetsIgnoringVisibility(WindowInsets.Type.statusBars()).top;
            } catch (Exception ignored) {
            }
            if (v > 0) { sbH = v; return v; }
        }
        try {
            int id = getResources().getIdentifier("status_bar_height", "dimen", "android");
            if (id > 0) v = getResources().getDimensionPixelSize(id);
        } catch (Exception ignored) {
        }
        if (v <= 0) v = dp(24);
        sbH = v;
        return v;
    }

    /** y 的下限是状态栏高度，上限是屏幕高减自身高 */
    private int clampY(int y, int selfH) {
        int sh = screenH();
        int top = statusBarH();
        int maxY = sh - selfH;
        if (maxY < top) return top;
        return Math.max(top, Math.min(y, maxY));
    }

    // ---------- 诊断事件日志 ----------

    /** 记一条诊断事件；只在闸门相关时调用，平时完全不写内存 */
    private void logEvent(String s) {
        if (eventLog.size() >= EVENT_LOG_MAX) eventLog.removeFirst();
        eventLog.addLast(hms() + " " + s);
    }

    /** HH:mm:ss，只给日志看，不参与任何判定 */
    private static String hms() {
        return new java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault())
                .format(new java.util.Date());
    }

    /** 主页诊断入口调用：最近事件拼成多行文本；没有记录返回 ""（服务没起也返回 ""） */
    public static String eventLogText() {
        if (instance == null) return "";
        java.util.ArrayDeque<String> q = instance.eventLog;
        if (q.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        java.util.Iterator<String> it = q.iterator();
        while (it.hasNext()) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(it.next());
        }
        return sb.toString();
    }

    private void toast(String s) {
        try {
            Toast.makeText(ctx, s, Toast.LENGTH_SHORT).show();
        } catch (Exception ignored) {
        }
    }

    /** 排除输入法 / systemui：它们弹窗不代表用户离开了原来的 App */
    private boolean isRealApp(String pkg) {
        try {
            return getPackageManager().getLaunchIntentForPackage(pkg) != null;
        } catch (Exception e) {
            return false;
        }
    }

    /** 输入法窗口事件不代表用户换了应用；部分输入法也有 launcher 入口，单靠 isRealApp 拦不住 */
    private boolean isIme(String pkg) {
        try {
            android.view.inputmethod.InputMethodManager imm =
                    (android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            if (imm == null) return false;
            for (android.view.inputmethod.InputMethodInfo m : imm.getEnabledInputMethodList()) {
                if (m.getPackageName().equals(pkg)) return true;
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    /** 桌面包名：回桌面要立刻撤门，不能等宽限期 */
    private String homePkg() {
        if (homePkgCache != null) return homePkgCache;
        String p = "";
        try {
            Intent i = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
            android.content.pm.ResolveInfo ri =
                    getPackageManager().resolveActivity(i, PackageManager.MATCH_DEFAULT_ONLY);
            if (ri != null && ri.activityInfo != null) p = ri.activityInfo.packageName;
        } catch (Exception ignored) {
        }
        homePkgCache = p;
        return p;
    }

    /** 目标应用的窗口是否还在（只是被辅助窗口盖住时，不能撤门） */
    private boolean hasAppWindow(String pkg) {
        try {
            java.util.List<android.view.accessibility.AccessibilityWindowInfo> ws = getWindows();
            if (ws == null) return false;
            for (android.view.accessibility.AccessibilityWindowInfo w : ws) {
                if (w == null || w.getType()
                        != android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION) continue;
                android.view.accessibility.AccessibilityNodeInfo r = w.getRoot();
                if (r == null) continue;
                CharSequence p = r.getPackageName();
                r.recycle();
                if (p != null && pkg.contentEquals(p)) return true;
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    private String appLabel(String pkg) {
        try {
            PackageManager pm = getPackageManager();
            ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
            return pm.getApplicationLabel(ai).toString();
        } catch (Exception e) {
            return pkg;
        }
    }

    private String lastSessionText(String pkg) {
        SessionStore.Session last = null;
        for (int i = sessions.size() - 1; i >= 0; i--) {
            SessionStore.Session s = sessions.get(i);
            if (pkg.equals(s.appPkg) && s.endAt > 0) {
                last = s;
                break;
            }
        }
        if (last == null) return "";
        long used = Math.round(last.actualMin());
        return "上次：" + last.purposeLabel + " · 承诺 " + last.budgetMin + " 分 · 实际 " + used + " 分"
                + (last.extendCount > 0 ? " · 续 " + last.extendCount + " 次" : "");
    }
}
