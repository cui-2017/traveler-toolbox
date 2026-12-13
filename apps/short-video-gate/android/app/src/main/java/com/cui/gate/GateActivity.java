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
 * 表单本身复用 Overlays.gate，保证和自动弹出的那一张长得一样。
 */
public class GateActivity extends Activity {

    /** 目标包名，用字段而不是局部变量：匿名内回调要用 */
    private String pkg = "";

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

        String label = appLabel(pkg);
        View root = Overlays.gate(this, label, "", new Overlays.OnEnter() {
            @Override
            public void onEnter(String purposeId, String purposeLabel, String note, int budgetMin) {
                boolean ok = GateService.startSession(pkg, purposeId, purposeLabel, note, budgetMin);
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
