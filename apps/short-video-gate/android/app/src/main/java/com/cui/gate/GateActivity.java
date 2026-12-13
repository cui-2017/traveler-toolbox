package com.cui.gate;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.drawable.ColorDrawable;
import android.os.Bundle;
import android.view.View;
import android.widget.Toast;

/**
 * 主页「已拦的应用」点一下就在这里弹一次真正的闸门（不用等无障碍事件）。
 * 网页栏点「倒计时」也走这里：同一张表单，只是标题改成「在电脑上看」、
 * 主按钮改成「开始倒计时」，提交后由 GateService.startWebSession 起一段网页会话。
 * 表单本身复用 Overlays.gate，保证和自动弹出的那一张长得一样。
 */
public class GateActivity extends Activity {

    /** 目标包名，用字段而不是局部变量：匿名内回调要用 */
    private String pkg = "";
    /** 网页会话：站点域名 + 显示名；为空表示这次是应用会话 */
    private String webHost = "";
    private String webName = "";

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        try {
            getWindow().setBackgroundDrawable(new ColorDrawable(0xFF121212));
            getWindow().setStatusBarColor(0xFF121212);
            getWindow().setNavigationBarColor(0xFF121212);
        } catch (Exception ignored) {
        }

        Intent in = getIntent();
        String p = in == null ? null : in.getStringExtra("pkg");
        if (p != null) pkg = p;
        String host = in == null ? null : in.getStringExtra("webHost");
        if (host != null) webHost = host;
        String name = in == null ? null : in.getStringExtra("webName");
        if (name != null) webName = name;

        final boolean web = webHost.length() > 0;
        String label = web ? (webName.length() > 0 ? webName : webHost) : appLabel(pkg);
        View root = Overlays.gate(this, label, "",
                web ? ("这次在电脑上看" + label + "，是干什么？") : null,
                web ? "开始倒计时" : null,
                new Overlays.OnEnter() {
            @Override
            public void onEnter(String purposeId, String purposeLabel, String note, int budgetMin) {
                boolean ok = web
                        ? GateService.startWebSession(webHost, webName, purposeId, purposeLabel, note, budgetMin)
                        : GateService.startSession(pkg, purposeId, purposeLabel, note, budgetMin);
                if (!ok) {
                    Toast.makeText(GateActivity.this, "先开启无障碍服务", Toast.LENGTH_SHORT).show();
                }
                finish();
            }
        }, new Overlays.OnAction() {
            @Override
            public void run() {
                finish();
            }
        });
        setContentView(root);
    }

    private String appLabel(String p) {
        try {
            if (p == null || p.length() == 0) return "应用";
            PackageManager pm = getPackageManager();
            ApplicationInfo ai = pm.getApplicationInfo(p, 0);
            return pm.getApplicationLabel(ai).toString();
        } catch (Exception e) {
            return p == null || p.length() == 0 ? "应用" : p;
        }
    }
}
