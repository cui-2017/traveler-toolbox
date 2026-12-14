package com.cui.gate;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** 会话 + 极简持久化（SharedPreferences 存 JSON 数组，够用且零依赖） */
public class SessionStore {

    /** 会话类型：手机应用 / 网页（在电脑上看） */
    public static final String KIND_APP = "app";
    public static final String KIND_WEB = "web";

    public static class Session {
        public String id;
        public String appPkg;       // 应用会话 = 包名；网页会话 = "web:" + host
        /**
         * 「现在人在哪个目标应用里」。一段会话覆盖整个目标应用集合：在 A 声明后切到 B 不结束、
         * 不重问，只把这里改成 B（显示用）。统计仍只归 appPkg，避免一次使用被算两遍。
         * 旧记录没有这个字段，fromJson 回落到 appPkg。
         */
        public String lastPkg;
        public String purposeId;
        public String purposeLabel;
        public String note = "";
        public int budgetMin;
        public int extendCount;
        public long startAt;        // wall clock ms
        public long promisedEndAt;  // wall clock ms，含续时
        public long endAt;          // 0 = 未结束
        public String exitReason = "";
        /**
         * "app" / "web"。旧版本存下的记录没有这个字段，fromJson 会把缺失 / 脏值
         * 一律当成 "app"，保证升级后历史数据不会变成「网页会话」。
         */
        public String kind = KIND_APP;
        /** 仅网页会话：站点域名，如 douyin.com */
        public String siteHost = "";
        /** 仅网页会话：站点显示名，如 抖音网页 */
        public String siteName = "";

        public boolean isWeb() {
            return KIND_WEB.equals(kind);
        }

        public float actualMin() {
            if (endAt <= 0) return 0f;
            return (endAt - startAt) / 60000f;
        }

        public float overPromisedMin() {
            float d = actualMin() - budgetMin;
            return d > 0 ? d : 0f;
        }

        public boolean isHonest() {
            return actualMin() <= budgetMin * 1.2f;
        }

        public JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("id", id);
                o.put("appPkg", appPkg);
                o.put("lastPkg", lastPkg == null || lastPkg.length() == 0 ? appPkg : lastPkg);
                o.put("purposeId", purposeId);
                o.put("purposeLabel", purposeLabel);
                o.put("note", note == null ? "" : note);
                o.put("budgetMin", budgetMin);
                o.put("extendCount", extendCount);
                o.put("startAt", startAt);
                o.put("promisedEndAt", promisedEndAt);
                o.put("endAt", endAt);
                o.put("exitReason", exitReason);
                o.put("kind", isWeb() ? KIND_WEB : KIND_APP);
                o.put("siteHost", siteHost == null ? "" : siteHost);
                o.put("siteName", siteName == null ? "" : siteName);
            } catch (Exception ignored) {
            }
            return o;
        }

        public static Session fromJson(JSONObject o) {
            Session s = new Session();
            s.id = o.optString("id");
            s.appPkg = o.optString("appPkg");
            // 向后兼容：0.10.3 及更早的记录没有 lastPkg，视为「一直在发起这次会话的应用里」
            s.lastPkg = o.optString("lastPkg");
            if (s.lastPkg == null || s.lastPkg.length() == 0) s.lastPkg = s.appPkg;
            s.purposeId = o.optString("purposeId");
            s.purposeLabel = o.optString("purposeLabel");
            s.note = o.optString("note");
            s.budgetMin = o.optInt("budgetMin");
            s.extendCount = o.optInt("extendCount");
            s.startAt = o.optLong("startAt");
            s.promisedEndAt = o.optLong("promisedEndAt");
            s.endAt = o.optLong("endAt");
            s.exitReason = o.optString("exitReason");
            // 向后兼容：没有 kind 字段（0.9.x 及更早）→ app；任何未知值也回落到 app
            s.kind = KIND_WEB.equals(o.optString("kind")) ? KIND_WEB : KIND_APP;
            s.siteHost = o.optString("siteHost");
            s.siteName = o.optString("siteName");
            return s;
        }
    }

    private static final String PREF = "gate";
    private static final String K_SESSIONS = "sessions";
    private static final String K_TARGETS = "targets";
    private static final String K_ENABLED = "enabled";
    private static final String K_SHAPE = "overlay_shape";
    private static final String K_IND_X = "ind_x";
    private static final String K_IND_Y = "ind_y";
    private static final String K_IND_SW = "ind_sw";
    private static final String K_IND_SH = "ind_sh";
    private static final String K_WEB_SITES = "web_sites";

    /**
     * 网页站点清单：结构固定（id / name / host / enabled），存在 prefs 里。
     * 下一版接远程配置时整串替换即可，这一版不做网络。
     */
    public static final String DEFAULT_WEB_SITES =
            "[{\"id\":\"douyin\",\"name\":\"抖音网页\",\"host\":\"douyin.com\",\"enabled\":true},"
                    + "{\"id\":\"bilibili\",\"name\":\"哔哩哔哩\",\"host\":\"bilibili.com\",\"enabled\":true},"
                    + "{\"id\":\"xiaohongshu\",\"name\":\"小红书网页\",\"host\":\"xiaohongshu.com\",\"enabled\":true}]";

    /** 网页站点条目：只给界面用，不参与任何判定 */
    public static class WebSite {
        public String id = "";
        public String name = "";
        public String host = "";
        public boolean enabled = true;
    }

    /** 计时形态：球 / 胶囊 / 常驻通知 */
    public static final String SHAPE_BALL = "ball";
    public static final String SHAPE_PILL = "pill";
    public static final String SHAPE_NOTIFY = "notify";

    /** 默认纳入闸门的应用（包名待实测确认，可自行增删） */
    public static final String[] DEFAULT_TARGETS = {
            "com.ss.android.ugc.aweme",   // 抖音
            "com.xingin.xhs",             // 小红书
            "tv.danmaku.bili",            // B站
            "com.phoenix.read"            // 红果（待确认）
    };

    private final SharedPreferences sp;

    public SessionStore(Context ctx) {
        sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
    }

    public List<String> getTargets() {        String raw = sp.getString(K_TARGETS, null);
        List<String> out = new ArrayList<>();
        if (raw == null) {
            out.addAll(Arrays.asList(DEFAULT_TARGETS));
            return out;
        }
        try {
            JSONArray a = new JSONArray(raw);
            for (int i = 0; i < a.length(); i++) out.add(a.getString(i));
        } catch (Exception ignored) {
        }
        return out;
    }

    /** 总开关：关掉后闸口完全不介入 */
    public boolean isEnabled() {
        return sp.getBoolean(K_ENABLED, true);
    }

    public void setEnabled(boolean on) {
        sp.edit().putBoolean(K_ENABLED, on).apply();
    }

    public void setTargets(List<String> targets) {
        JSONArray a = new JSONArray();
        for (String t : targets) a.put(t);
        sp.edit().putString(K_TARGETS, a.toString()).apply();
    }

    // ---------- 计时形态 ----------

    /** 只会返回 ball / pill / notify；脏数据一律回落到 ball */
    /** 通知权限只问一次，避免每次冷启动都弹 */
    public boolean notifyAsked() {
        return sp.getBoolean("notify_asked", false);
    }

    public void setNotifyAsked(boolean v) {
        sp.edit().putBoolean("notify_asked", v).apply();
    }

    public String getShape() {
        return normalizeShape(sp.getString(K_SHAPE, SHAPE_BALL));
    }

    public void setShape(String shapeId) {
        sp.edit().putString(K_SHAPE, normalizeShape(shapeId)).apply();
    }

    public static String normalizeShape(String s) {
        if (SHAPE_PILL.equals(s) || SHAPE_NOTIFY.equals(s)) return s;
        return SHAPE_BALL;
    }

    // ---------- 浮层位置（像素；同时记住当时的屏幕尺寸，转屏后按比例换算） ----------

    /** 返回 {x, y, screenW, screenH}；x < 0 表示还没存过 */
    public int[] indicatorPos() {
        return new int[]{
                sp.getInt(K_IND_X, -1),
                sp.getInt(K_IND_Y, -1),
                sp.getInt(K_IND_SW, 0),
                sp.getInt(K_IND_SH, 0)
        };
    }

    public void setIndicatorPos(int x, int y, int screenW, int screenH) {
        sp.edit()
                .putInt(K_IND_X, x)
                .putInt(K_IND_Y, y)
                .putInt(K_IND_SW, screenW)
                .putInt(K_IND_SH, screenH)
                .apply();
    }

    // ---------- 网页站点（这一版只落 prefs，导出/导入留给下一版） ----------

    /** 当前站点清单 JSON 串；没存过就先落库内置三个，存坏了回落到内置三个 */
    public String getWebSites() {
        String raw = sp.getString(K_WEB_SITES, null);
        if (raw == null) {
            // 首次读到就把默认结构写进 prefs：下一版远程配置 / 导入导出直接改这份数据
            sp.edit().putString(K_WEB_SITES, DEFAULT_WEB_SITES).apply();
            return DEFAULT_WEB_SITES;
        }
        try {
            new JSONArray(raw);   // 能解析就直接用（含空数组：用户把站点全关掉是合法状态）
            return raw;
        } catch (Exception ignored) {
            // 存坏了：修回默认，别让界面每次渲染都读一份垃圾
            sp.edit().putString(K_WEB_SITES, DEFAULT_WEB_SITES).apply();
            return DEFAULT_WEB_SITES;
        }
    }

    /** 写入站点清单；不是合法 JSON 数组就整条忽略，不破坏已有配置 */
    public void setWebSites(String json) {
        if (json == null) return;
        try {
            JSONArray a = new JSONArray(json);
            sp.edit().putString(K_WEB_SITES, a.toString()).apply();
        } catch (Exception ignored) {
        }
    }

    /** 解析成条目列表：缺 name 用 host 顶，缺 host 的条目直接丢掉（没有域名没法记） */
    public static List<WebSite> parseWebSites(String json) {
        List<WebSite> out = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(json == null ? DEFAULT_WEB_SITES : json);
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.optJSONObject(i);
                if (o == null) continue;
                WebSite w = new WebSite();
                w.id = o.optString("id");
                w.name = o.optString("name");
                w.host = o.optString("host");
                w.enabled = o.optBoolean("enabled", true);
                if (w.host.length() == 0) continue;
                if (w.name.length() == 0) w.name = w.host;
                out.add(w);
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    public List<WebSite> getWebSiteList() {
        return parseWebSites(getWebSites());
    }

    public List<Session> loadSessions() {
        List<Session> out = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(sp.getString(K_SESSIONS, "[]"));
            for (int i = 0; i < a.length(); i++) out.add(Session.fromJson(a.getJSONObject(i)));
        } catch (Exception ignored) {
        }
        return out;
    }

    public void saveSessions(List<Session> list) {
        // 只保留最近 500 条，避免每次全量序列化越滚越大
        while (list.size() > 500) list.remove(0);
        JSONArray a = new JSONArray();
        for (Session s : list) a.put(s.toJson());
        sp.edit().putString(K_SESSIONS, a.toString()).apply();
    }

    /** 进程被杀后收尾：把未结束的会话补上 endAt，避免负时长/跨天串号 */
    public void closeOrphans() {
        List<Session> list = loadSessions();
        boolean changed = false;
        for (Session s : list) {
            if (s.endAt == 0) {
                long cap = s.promisedEndAt + 30 * 60000L;
                s.endAt = Math.min(System.currentTimeMillis(), cap);
                if (s.endAt < s.startAt) s.endAt = s.startAt;
                s.exitReason = "crash";
                changed = true;
            }
        }
        if (changed) saveSessions(list);
    }
}
