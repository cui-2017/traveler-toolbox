package com.cui.gate;

import android.app.Activity;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** 从系统已安装应用里勾选；已选中的排在最上面 */
public class AppPickerActivity extends Activity {

    private ListView list;
    private final List<String> pkgs = new ArrayList<>();
    private final Set<String> picked = new HashSet<>();
    private List<String> prevOrder = new ArrayList<>();   // 进入前的顺序，保存时保持手序
    private TextView header;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFF121212);

        TextView tip = new TextView(this);
        tip.setText("勾选要纳入闸口的应用。只有这些应用被打开时才会先问你一句。");
        tip.setTextColor(0xFF9E9E9E);
        tip.setTextSize(12);
        tip.setPadding(dp(20), dp(18), dp(20), dp(6));
        root.addView(tip);

        header = new TextView(this);
        header.setTextColor(0xFF4C8DFF);
        header.setTextSize(13);
        header.setPadding(dp(20), dp(4), dp(20), dp(10));
        root.addView(header);

        list = new ListView(this);
        list.setChoiceMode(ListView.CHOICE_MODE_MULTIPLE);
        list.setBackgroundColor(0xFF121212);
        list.setDivider(null);
        root.addView(list, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        Button save = new Button(this);
        save.setText("保存");
        save.setAllCaps(false);
        save.setTextColor(0xFF0B0B0B);
        save.setTextSize(16);
        GradientDrawable g = new GradientDrawable();
        g.setColor(0xFF4C8DFF);
        g.setCornerRadius(dp(14));
        save.setBackground(g);

        LinearLayout holder = new LinearLayout(this);
        holder.setPadding(dp(20), dp(12), dp(20), dp(18));
        holder.addView(save, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52)));
        root.addView(holder);

        setContentView(root);

        SessionStore store = new SessionStore(this);
        prevOrder = store.getTargets();
        picked.addAll(prevOrder);

        load();
        updateHeader();

        list.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override public void onItemClick(AdapterView<?> p, View v, int pos, long id) {
                updateHeader();
            }
        });

        save.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                Set<String> checked = new HashSet<>();
                for (int i = 0; i < list.getCount(); i++) {
                    if (list.isItemChecked(i)) checked.add(pkgs.get(i));
                }
                // 先按进入前的顺序保留，再把新勾的追加到末尾——手拖的顺序不能被这里冲掉
                List<String> out = new ArrayList<>();
                for (String p : prevOrder) {
                    if (checked.contains(p)) out.add(p);
                }
                for (int i = 0; i < list.getCount(); i++) {
                    String p = pkgs.get(i);
                    if (checked.contains(p) && !out.contains(p)) out.add(p);
                }
                if (out.isEmpty()) {
                    android.widget.Toast.makeText(AppPickerActivity.this, "至少选 1 个；想全部停用请用「设置」里的总开关",
                            android.widget.Toast.LENGTH_SHORT).show();
                    return;
                }
                if (out.size() > 20) out = new ArrayList<>(out.subList(0, 20));
                new SessionStore(AppPickerActivity.this).setTargets(out);
                GateService.refreshTargets();
                finish();
            }
        });
    }

    private void updateHeader() {
        int n = list == null ? 0 : list.getCheckedItemCount();
        if (n == 0) {
            header.setText("还没选，下面按应用名排列");
        } else {
            header.setText("已选 " + n + " 个（最多 20 个）");
        }
    }

    private void load() {
        PackageManager pm = getPackageManager();
        final List<String[]> rows = new ArrayList<>();
        for (ApplicationInfo ai : pm.getInstalledApplications(PackageManager.GET_META_DATA)) {
            if (pm.getLaunchIntentForPackage(ai.packageName) == null) continue;
            if (ai.packageName.equals(getPackageName())) continue;
            String label;
            try {
                label = pm.getApplicationLabel(ai).toString();
            } catch (Exception e) {
                label = ai.packageName;
            }
            rows.add(new String[]{ai.packageName, label});
        }

        Collections.sort(rows, new Comparator<String[]>() {
            @Override public int compare(String[] a, String[] b) {
                boolean pa = picked.contains(a[0]);
                boolean pb = picked.contains(b[0]);
                if (pa != pb) return pa ? -1 : 1;          // 已选置顶
                if (pa) {
                    // 已选之间保持用户拖出来的手序，不要按名字重排
                    int ia = prevOrder.indexOf(a[0]);
                    int ib = prevOrder.indexOf(b[0]);
                    if (ia >= 0 && ib >= 0 && ia != ib) return ia - ib;
                }
                return a[1].compareToIgnoreCase(b[1]);
            }
        });

        List<String> display = new ArrayList<>();
        pkgs.clear();
        for (String[] r : rows) {
            pkgs.add(r[0]);
            display.add(r[1] + "\n" + r[0]);
        }

        final List<String> finalPkgs = new ArrayList<>(pkgs);
        ArrayAdapter<String> ad = new ArrayAdapter<String>(this, android.R.layout.simple_list_item_multiple_choice, display) {
            @Override public View getView(int position, View convertView, ViewGroup parent) {
                TextView tv = (TextView) super.getView(position, convertView, parent);
                tv.setTextColor(0xFFDDDDDD);
                tv.setTextSize(14);
                tv.setPadding(dp(20), dp(10), dp(20), dp(10));
                return tv;
            }
        };
        list.setAdapter(ad);

        for (int i = 0; i < finalPkgs.size(); i++) {
            if (picked.contains(finalPkgs.get(i))) list.setItemChecked(i, true);
        }
    }

    private int dp(float v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }
}
