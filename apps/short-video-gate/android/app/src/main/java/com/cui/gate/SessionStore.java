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

    public static class Session {
        public String id;
        public String appPkg;
        public String purposeId;
        public String purposeLabel;
        public String note = "";
        public int budgetMin;
        public int extendCount;
        public long startAt;        // wall clock ms
        public long promisedEndAt;  // wall clock ms，含续时
        public long endAt;          // 0 = 未结束
        public String exitReason = "";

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
                o.put("purposeId", purposeId);
                o.put("purposeLabel", purposeLabel);
                o.put("note", note == null ? "" : note);
                o.put("budgetMin", budgetMin);
                o.put("extendCount", extendCount);
                o.put("startAt", startAt);
                o.put("promisedEndAt", promisedEndAt);
                o.put("endAt", endAt);
                o.put("exitReason", exitReason);
            } catch (Exception ignored) {
            }
            return o;
        }

        public static Session fromJson(JSONObject o) {
            Session s = new Session();
            s.id = o.optString("id");
            s.appPkg = o.optString("appPkg");
            s.purposeId = o.optString("purposeId");
            s.purposeLabel = o.optString("purposeLabel");
            s.note = o.optString("note");
            s.budgetMin = o.optInt("budgetMin");
            s.extendCount = o.optInt("extendCount");
            s.startAt = o.optLong("startAt");
            s.promisedEndAt = o.optLong("promisedEndAt");
            s.endAt = o.optLong("endAt");
            s.exitReason = o.optString("exitReason");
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
