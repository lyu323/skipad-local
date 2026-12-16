package com.lyu323.skipad;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** 全中文控制台：规则 / 应用作用域 / 日志 / 设置 / 关于。纯代码构建 View，无布局资源、无网络。 */
public class MainActivity extends Activity {

    private static final int REQ_EXPORT = 11;
    private static final int REQ_IMPORT = 12;
    private static final String[] MATCH_KEYS = {
            Rule.MATCH_TEXT_REGEX, Rule.MATCH_TEXT_CONTAINS, Rule.MATCH_TEXT_EQUALS,
            Rule.MATCH_DESC_CONTAINS, Rule.MATCH_ID_CONTAINS, Rule.MATCH_ID_EQUALS,
            Rule.MATCH_ACTIVITY };
    private static final String[] ACTION_KEYS = { Rule.ACT_CLICK, Rule.ACT_XY, Rule.ACT_BACK };

    private RuleStore st;
    private LinearLayout content;
    private TextView statusBox;
    private final android.os.Handler uiHandler = new android.os.Handler(android.os.Looper.getMainLooper());
    private boolean resumed = false;
    private int tab = 0;
    private String ruleQuery = "";
    private String appQuery = "";
    private List<AppInfo> apps = null;

    private static final String C_BG = "#F4F6FA";
    private static final String C_CARD = "#FFFFFF";
    private static final String C_TITLE = "#1B2430";
    private static final String C_SUB = "#7A8492";
    private static final String C_BLUE = "#2C6BED";
    private static final String C_GREEN = "#2E7D5B";
    private static final String C_RED = "#C0392B";

    private static class AppInfo {
        String pkg, name;
        AppInfo(String p, String n) { pkg = p; name = n; }
    }

    private final Runnable statusRefresh = new Runnable() {
        @Override public void run() {
            if (!resumed) return;
            updateStatus();
            // 停留在诊断页时也跟着刷新，方便从系统设置回来立刻看到变化
            if (tab == 3) render();
            uiHandler.postDelayed(this, 2000L);
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        st = RuleStore.get(this);
        buildChrome();
        render();
        requestNotificationPermissionIfNeeded();
        try {
            if (st.keepAlive()) {
                startForegroundService(new Intent(this, KeepAliveService.class));
            }
        } catch (Throwable ignored) {}
    }

    /** Android 13+ 通知权限是运行时权限，不申请的话保活通知与断开提醒都显示不出来 */
    private void requestNotificationPermissionIfNeeded() {
        try {
            if (android.os.Build.VERSION.SDK_INT >= 33
                    && checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                    != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 1001);
            }
        } catch (Throwable ignored) {}
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        super.onRequestPermissionsResult(code, perms, results);
        if (code == 1001) render();
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        render();
        uiHandler.removeCallbacks(statusRefresh);
        uiHandler.postDelayed(statusRefresh, 2000L);
    }

    @Override
    protected void onPause() {
        resumed = false;
        uiHandler.removeCallbacks(statusRefresh);
        super.onPause();
    }

    // ---------------- 外壳 ----------------

    private void buildChrome() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor(C_BG));

        TextView h = text("本地跳过", 23, C_TITLE, true);
        h.setPadding(28, 34, 28, 4);
        root.addView(h);
        TextView sub = text("开屏广告跳过 · 无联网权限 · 规则全在本地", 12, C_SUB, false);
        sub.setPadding(28, 0, 28, 16);
        root.addView(sub);

        statusBox = text("", 13, C_TITLE, false);
        statusBox.setPadding(26, 20, 26, 20);
        statusBox.setBackgroundDrawable(cardDrawable("#FFFFFF", 22));
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(-1, -2);
        sp.setMargins(20, 0, 20, 14);
        root.addView(statusBox, sp);

        LinearLayout quick = new LinearLayout(this);
        quick.setOrientation(LinearLayout.HORIZONTAL);
        quick.setPadding(20, 0, 20, 12);
        quick.addView(button("开启无障碍", new View.OnClickListener() {
            @Override public void onClick(View v) { openAccessibility(); }
        }), lp(0, 1f));
        quick.addView(button("导入", new View.OnClickListener() {
            @Override public void onClick(View v) { doImport(); }
        }), lp(0, 1f));
        quick.addView(button("导出", new View.OnClickListener() {
            @Override public void onClick(View v) { doExport(); }
        }), lp(0, 1f));
        root.addView(quick);

        LinearLayout tabs = new LinearLayout(this);
        tabs.setOrientation(LinearLayout.HORIZONTAL);
        tabs.setPadding(16, 0, 16, 8);
        tabs.setTag("tabbar");
        final String[] names = { "规则", "应用", "日志", "诊断", "设置", "关于" };
        for (int i = 0; i < names.length; i++) {
            final int idx = i;
            final TextView t = text(names[i], 14, C_SUB, true);
            t.setGravity(Gravity.CENTER);
            t.setPadding(8, 15, 8, 15);
            t.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { tab = idx; render(); }
            });
            t.setTag(Integer.valueOf(i));
            tabs.addView(t, lp(0, 1f));
        }
        root.addView(tabs);

        ScrollView sv = new ScrollView(this);
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(18, 4, 18, 46);
        sv.addView(content);
        root.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1f));
        setContentView(root);
    }

    private void render() {
        updateStatus();
        // tab 高亮
        View tb = getWindow().getDecorView().findViewWithTag("tabbar");
        if (tb instanceof LinearLayout) {
            LinearLayout bar = (LinearLayout) tb;
            for (int i = 0; i < bar.getChildCount(); i++) {
                View v = bar.getChildAt(i);
                if (v instanceof TextView) {
                    TextView t = (TextView) v;
                    t.setTextColor(Color.parseColor(i == tab ? C_BLUE : C_SUB));
                    t.setTypeface(Typeface.DEFAULT_BOLD, i == tab ? Typeface.BOLD : Typeface.NORMAL);
                }
            }
        }
        content.removeAllViews();
        switch (tab) {
            case 0: renderRules(); break;
            case 1: renderApps(); break;
            case 2: renderLogs(); break;
            case 3: renderDiagnostics(); break;
            case 4: renderSettings(); break;
            default: renderAbout(); break;
        }
        content.addView(footNote());
    }

    private void updateStatus() {
        boolean sw = st.systemSwitchOn();
        boolean alive = st.serviceAlive();
        boolean on = st.enabled();
        int mode = st.scopeMode();
        String scope = mode == 0 ? "全部应用" : (mode == 1 ? "仅选中 " + st.scopePkgs().size() + " 个" : "排除 " + st.scopePkgs().size() + " 个");
        String serviceText;
        if (alive) serviceText = "运行中 ✓";
        else if (sw && st.waitingForBind()) serviceText = "正在等待系统绑定…";
        else if (sw) serviceText = "未连接 ✗（开关开着但服务没连上）";
        else serviceText = "未开启 ✗";
        String s = "系统开关：" + (sw ? "已开启" : "未开启")
                + "   ·   服务：" + serviceText
                + "\n总开关：" + (on ? "开" : "关")
                + "   ·   累计跳过 " + st.total() + " 次"
                + "   ·   规则 " + st.ruleCount() + " 条（启用 " + st.enabledCount() + "）"
                + "\n作用域：" + scope + "   ·   最近事件 " + st.diag("last_pkg")
                + "\n判定依据：" + st.stateEvidence();
        statusBox.setText(s);
        statusBox.setTextColor(Color.parseColor(alive ? C_TITLE : (sw ? "#B26A00" : C_RED)));
    }

    private TextView footNote() {
        TextView t = text("各规则与配置只存在本机私有目录；本应用未声明 INTERNET 权限，无法联网。", 11, C_SUB, false);
        t.setPadding(12, 26, 12, 10);
        return t;
    }

    // ---------------- 规则页 ----------------

    private void renderRules() {
        content.addView(sectionTitle("规则库"));
        TextView info = text("内置规则覆盖常见「跳过 / 关闭广告」文案、控件 ID 与开屏页返回兜底；可任意增删改。", 12, C_SUB, false);
        info.setPadding(6, 0, 6, 12);
        content.addView(info);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.addView(button("＋ 新增", new View.OnClickListener() {
            @Override public void onClick(View v) { editRule(null); }
        }), lp(0, 1f));
        row.addView(button("恢复默认", new View.OnClickListener() {
            @Override public void onClick(View v) { confirmReset(); }
        }), lp(0, 1f));
        content.addView(row);

        final EditText q = new EditText(this);
        q.setHint("搜索规则名称 / 关键字");
        q.setTextSize(13);
        q.setSingleLine(true);
        q.setPadding(20, 16, 20, 16);
        q.setBackgroundDrawable(cardDrawable(C_CARD, 18));
        q.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(Editable e) { ruleQuery = e.toString(); renderRulesOnly(); }
        });
        LinearLayout.LayoutParams qp = new LinearLayout.LayoutParams(-1, -2);
        qp.setMargins(0, 10, 0, 12);
        content.addView(q, qp);

        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setTag("rulelist");
        content.addView(list);
        fillRules(list);
    }

    private void renderRulesOnly() {
        if (content == null) return;
        View v = content.findViewWithTag("rulelist");
        if (v instanceof LinearLayout) fillRules((LinearLayout) v);
    }

    private void fillRules(LinearLayout list) {
        list.removeAllViews();
        List<Rule> rs = st.rules();
        List<Rule> show = new ArrayList<Rule>();
        for (int i = 0; i < rs.size(); i++) {
            Rule r = rs.get(i);
            if (ruleQuery.length() > 0) {
                String s = r.name + " " + r.pattern + " " + r.id;
                if (!s.toLowerCase().contains(ruleQuery.toLowerCase())) continue;
            }
            show.add(r);
        }
        if (show.isEmpty()) { list.addView(small("没有匹配的规则")); return; }
        for (int i = 0; i < show.size(); i++) {
            final Rule r = show.get(i);
            LinearLayout c = new LinearLayout(this);
            c.setOrientation(LinearLayout.VERTICAL);
            c.setBackgroundDrawable(cardDrawable(C_CARD, 20));
            c.setPadding(22, 18, 22, 16);

            TextView n = text((r.enable ? "● " : "○ ") + r.name, 15, C_TITLE, true);
            c.addView(n);
            String meta = Rule.matchLabel(r.match) + " · " + Rule.actionLabel(r.action)
                    + " · " + r.scopeText() + " · 冷却 " + r.cooldown + "ms"
                    + (r.builtin ? " · 内置" : " · 自定义");
            TextView m = text(meta, 11, C_SUB, false);
            m.setPadding(0, 5, 0, 4);
            c.addView(m);
            TextView p = text("匹配内容：" + (r.pattern.length() > 0 ? r.pattern : "（空）"), 12, "#44506A", false);
            p.setPadding(0, 2, 0, 4);
            c.addView(p);
            if (r.note.length() > 0) {
                TextView no = text(r.note, 11, C_SUB, false);
                no.setPadding(0, 2, 0, 8);
                c.addView(no);
            } else {
                View pad = new View(this);
                c.addView(pad, new LinearLayout.LayoutParams(-1, 8));
            }

            LinearLayout ops = new LinearLayout(this);
            ops.setOrientation(LinearLayout.HORIZONTAL);
            Switch sw = new Switch(this);
            sw.setChecked(r.enable);
            sw.setText(r.enable ? " 启用" : " 停用");
            sw.setTextSize(12);
            sw.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
                @Override public void onCheckedChanged(CompoundButton b, boolean checked) {
                    r.enable = checked;
                    st.updateRule(r);
                    updateStatus();
                    renderRulesOnly();
                }
            });
            ops.addView(sw, new LinearLayout.LayoutParams(0, -2, 1f));
            ops.addView(button("编辑", new View.OnClickListener() {
                @Override public void onClick(View v) { editRule(r); }
            }), lp(0, 1f));
            ops.addView(button("删除", new View.OnClickListener() {
                @Override public void onClick(View v) { confirmDelete(r); }
            }), lp(0, 1f));
            c.addView(ops);
            LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(-1, -2);
            cp.setMargins(0, 0, 0, 14);
            list.addView(c, cp);
        }
    }

    private void confirmDelete(final Rule r) {
        new AlertDialog.Builder(this).setTitle("删除规则")
                .setMessage("确定删除「" + r.name + "」？内置规则可通过「恢复默认」找回。")
                .setPositiveButton("删除", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        st.deleteRule(r.id); toast("已删除"); render();
                    }
                }).setNegativeButton("取消", null).show();
    }

    private void confirmReset() {
        new AlertDialog.Builder(this).setTitle("恢复默认规则")
                .setMessage("会清空全部自定义规则与开关状态，恢复到内置 36 条。")
                .setPositiveButton("恢复", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        st.resetDefault(); toast("已恢复默认"); render();
                    }
                }).setNegativeButton("取消", null).show();
    }

    private void editRule(final Rule src) {
        final boolean isNew = (src == null);
        final Rule r = isNew ? new Rule() : src;
        if (isNew) {
            r.id = "u" + System.currentTimeMillis();
            r.builtin = false;
            r.enable = true;
            r.match = Rule.MATCH_TEXT_CONTAINS;
            r.action = Rule.ACT_CLICK;
        }
        ScrollView sv = new ScrollView(this);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(28, 20, 28, 12);
        sv.addView(box);

        final EditText name = edit(r.name, "规则名称");
        final EditText pattern = edit(r.pattern, "匹配内容（关键字 / 正则 / 控件 ID / Activity 名）");
        final EditText cool = edit(String.valueOf(r.cooldown), "冷却毫秒（100–5000）");
        cool.setInputType(InputType.TYPE_CLASS_NUMBER);
        final EditText scope = edit(join(r.apps), "作用包名（逗号分隔，留空=全部应用）");
        final EditText note = edit(r.note, "备注（可选）");

        final Spinner msp = spinner(MATCH_KEYS, new String[]{
                "文字·正则", "文字·包含", "文字·完全相等", "内容描述·包含",
                "控件ID·包含", "控件ID·相等", "窗口Activity·包含"}, r.match);
        final Spinner asp = spinner(ACTION_KEYS, new String[]{"点击节点", "坐标点击", "返回键"}, r.action);

        box.addView(text("规则名称", 12, C_SUB, true)); box.addView(name);
        box.addView(text("匹配方式", 12, C_SUB, true)); box.addView(msp);
        box.addView(text("匹配内容", 12, C_SUB, true)); box.addView(pattern);
        box.addView(text("执行动作", 12, C_SUB, true)); box.addView(asp);
        box.addView(text("冷却", 12, C_SUB, true)); box.addView(cool);
        box.addView(text("作用范围", 12, C_SUB, true)); box.addView(scope);
        box.addView(text("备注", 12, C_SUB, true)); box.addView(note);

        new AlertDialog.Builder(this).setTitle(isNew ? "新增规则" : "编辑规则")
                .setView(sv)
                .setPositiveButton("保存", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        r.name = name.getText().toString().trim().length() > 0 ? name.getText().toString().trim() : "未命名规则";
                        r.pattern = pattern.getText().toString();
                        r.match = MATCH_KEYS[msp.getSelectedItemPosition()];
                        r.action = ACTION_KEYS[asp.getSelectedItemPosition()];
                        try { r.cooldown = Math.max(100, Math.min(5000, Integer.parseInt(cool.getText().toString().trim()))); }
                        catch (Exception e) { r.cooldown = 700; }
                        r.note = note.getText().toString();
                        r.apps.clear();
                        String s = scope.getText().toString().trim();
                        if (s.length() > 0) {
                            String[] ps = s.split("[,，\\s]+");
                            for (int i = 0; i < ps.length; i++) if (ps[i].length() > 0) r.apps.add(ps[i]);
                        }
                        if (r.pattern.length() == 0 && !Rule.MATCH_ACTIVITY.equals(r.match)) {
                            toast("匹配内容不能为空"); return;
                        }
                        if (isNew) st.addRule(r); else st.updateRule(r);
                        toast("已保存"); render();
                    }
                }).setNegativeButton("取消", null).show();
    }

    // ---------------- 应用页 ----------------

    private void renderApps() {
        content.addView(sectionTitle("应用作用域"));
        TextView info = text("决定规则对哪些应用生效。此页需要读取本机已安装应用列表，不涉及网络。", 12, C_SUB, false);
        info.setPadding(6, 0, 6, 12);
        content.addView(info);

        LinearLayout modes = new LinearLayout(this);
        modes.setOrientation(LinearLayout.HORIZONTAL);
        final String[] mn = { "全部应用", "仅选中", "排除选中" };
        for (int i = 0; i < 3; i++) {
            final int mi = i;
            TextView t = button(mn[i], new View.OnClickListener() {
                @Override public void onClick(View v) { st.setScopeMode(mi); render(); }
            });
            t.setBackgroundColor(Color.parseColor(st.scopeMode() == mi ? C_BLUE : "#FFFFFF"));
            t.setTextColor(Color.parseColor(st.scopeMode() == mi ? "#FFFFFF" : C_TITLE));
            modes.addView(t, lp(0, 1f));
        }
        content.addView(modes);

        final EditText q = new EditText(this);
        q.setHint("搜索应用名 / 包名");
        q.setTextSize(13);
        q.setSingleLine(true);
        q.setPadding(20, 16, 20, 16);
        q.setBackgroundDrawable(cardDrawable(C_CARD, 18));
        q.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(Editable e) { appQuery = e.toString(); renderAppsOnly(); }
        });
        LinearLayout.LayoutParams qp = new LinearLayout.LayoutParams(-1, -2);
        qp.setMargins(0, 12, 0, 12);
        content.addView(q, qp);

        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setTag("applist");
        content.addView(list);
        fillApps(list);
    }

    private void renderAppsOnly() {
        if (content == null) return;
        View v = content.findViewWithTag("applist");
        if (v instanceof LinearLayout) fillApps((LinearLayout) v);
    }

    private void loadApps() {
        if (apps != null) return;
        apps = new ArrayList<AppInfo>();
        try {
            PackageManager pm = getPackageManager();
            List<ApplicationInfo> list = pm.getInstalledApplications(0);
            for (int i = 0; i < list.size(); i++) {
                ApplicationInfo a = list.get(i);
                if (a.packageName.equals(getPackageName())) continue;
                String n;
                try { n = a.loadLabel(pm).toString(); } catch (Exception e) { n = a.packageName; }
                apps.add(new AppInfo(a.packageName, n));
            }
            Collections.sort(apps, new Comparator<AppInfo>() {
                @Override public int compare(AppInfo a, AppInfo b) { return a.name.compareToIgnoreCase(b.name); }
            });
        } catch (Exception ignored) {}
    }

    private void fillApps(LinearLayout list) {
        list.removeAllViews();
        loadApps();
        Set<String> sel = st.scopePkgs();
        List<AppInfo> show = new ArrayList<AppInfo>();
        for (int i = 0; i < apps.size(); i++) {
            AppInfo a = apps.get(i);
            if (appQuery.length() > 0 && !(a.name + " " + a.pkg).toLowerCase().contains(appQuery.toLowerCase())) continue;
            show.add(a);
        }
        if (show.isEmpty()) { list.addView(small("没有匹配的应用")); return; }
        int limit = Math.min(show.size(), 150);
        for (int i = 0; i < limit; i++) {
            final AppInfo a = show.get(i);
            LinearLayout c = new LinearLayout(this);
            c.setOrientation(LinearLayout.HORIZONTAL);
            c.setBackgroundDrawable(cardDrawable(C_CARD, 16));
            c.setPadding(18, 14, 18, 14);
            LinearLayout txts = new LinearLayout(this);
            txts.setOrientation(LinearLayout.VERTICAL);
            TextView n = text(a.name, 14, C_TITLE, true); txts.addView(n);
            TextView p = text(a.pkg, 10, C_SUB, false); txts.addView(p);
            final Switch sw = new Switch(this);
            sw.setChecked(sel.contains(a.pkg));
            sw.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
                @Override public void onCheckedChanged(CompoundButton b, boolean checked) {
                    Set<String> s = st.scopePkgs();
                    if (checked) s.add(a.pkg); else s.remove(a.pkg);
                    st.setScopePkgs(s);
                    updateStatus();
                }
            });
            c.addView(txts, new LinearLayout.LayoutParams(0, -2, 1f));
            c.addView(sw);
            LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(-1, -2);
            cp.setMargins(0, 0, 0, 8);
            list.addView(c, cp);
        }
        if (show.size() > limit) list.addView(small("匹配 " + show.size() + " 个，仅显示前 " + limit + " 个，可搜索缩小范围"));
    }

    // ---------------- 日志页 ----------------

    private void renderLogs() {
        content.addView(sectionTitle("运行日志"));
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.addView(button("刷新", new View.OnClickListener() {
            @Override public void onClick(View v) { render(); }
        }), lp(0, 1f));
        row.addView(button("清空", new View.OnClickListener() {
            @Override public void onClick(View v) { st.clearLogs(); toast("已清空"); render(); }
        }), lp(0, 1f));
        content.addView(row);
        List<String> ls = st.logs();
        if (ls.isEmpty()) { content.addView(small("暂无日志。开启无障碍并打开一个带开屏广告的应用后，命中会记录在这里。")); return; }
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundDrawable(cardDrawable(C_CARD, 18));
        box.setPadding(18, 14, 18, 14);
        for (int i = 0; i < ls.size(); i++) {
            TextView t = text(ls.get(i), 11, "#44506A", false);
            t.setPadding(0, 4, 0, 4);
            box.addView(t);
        }
        content.addView(box);
    }

    // ---------------- 诊断页 ----------------

    private void renderDiagnostics() {
        content.addView(sectionTitle("诊断 · 到底卡在哪一步"));
        TextView info = text("v3 用「进程内服务标志 + 最近事件 + 心跳 + 系统服务列表」多证据判定，" +
                "不再因为一次解绑/配置变更就误报「没有」。此页每 2 秒自动刷新，" +
                "从系统设置回来应立即变绿；下面还列出判定依据与绑定轨迹。", 12, C_SUB, false);
        info.setPadding(6, 0, 6, 12);
        content.addView(info);

        List<String> ds = st.diagnostics();
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundDrawable(cardDrawable(C_CARD, 18));
        box.setPadding(20, 14, 20, 14);
        for (int i = 0; i < ds.size(); i++) {
            TextView t = text(ds.get(i), 12, i == 4 ? C_GREEN : "#44506A", i == 4);
            t.setPadding(0, 3, 0, 3);
            box.addView(t);
        }
        content.addView(box);

        String hint;
        if (!st.systemSwitchOn()) {
            hint = "① 系统开关没开 → 点下面「无障碍设置」，找到「本地跳过 · 开屏广告跳过」启用。" +
                    "若开关是灰的并提示「受限制的设置」：应用信息 → 右上角 ⋮ → 允许受限制的设置。";
        } else if (st.waitingForBind()) {
            hint = "② 开关刚给、系统还没完成绑定 → 本页每 2 秒自动刷新，等 5～10 秒。" +
                    "若一直不变绿，点「重新绑定」把开关关掉再打开一次。";
        } else if (!st.serviceAlive()) {
            hint = "② 开关开着但服务没连上（系统列表显示「已关闭」就是这个，HyperOS/MIUI 常见）→ " +
                    "点「重新绑定」把无障碍开关关掉再打开一次；仍不行就重启手机，并检查省电策略是否「无限制」。" +
                    "小米/红米：应用信息 → 省电策略 → 无限制，再在最近任务里给本应用加锁。";
        } else if ("—".equals(st.diag("last_pkg")) || st.diagLong("last_event") == 0) {
            hint = "③ 服务在跑但还没收到任何无障碍事件 → 切到别的应用再切回来，或打开一个带开屏广告的 App 触发一次。";
        } else if ("0".equals(st.diag("last_nodes"))) {
            hint = "④ 收得到事件但节点数为 0 → 检查无障碍服务是否被系统降级，确认没有别的自动化工具抢占；" +
                    "部分 App 用自绘界面，无障碍读不到，可尝试开屏返回键规则。";
        } else if ("—".equals(st.diag("last_hit"))) {
            hint = "⑤ 节点读到了但规则没命中 → 在「规则」页开启宽松模式，或按目标 App 补一条控件 ID / 文字规则；" +
                    "同时确认「设置」里的总开关与「应用」页作用域没把它排除。";
        } else {
            hint = "✓ 已在正常命中。若某个 App 仍跳不掉，看「日志」页最近记录与诊断里的点击方式，" +
                    "必要时开启坐标点击兜底与点击回检。";
        }
        LinearLayout hb = new LinearLayout(this);
        hb.setOrientation(LinearLayout.VERTICAL);
        hb.setBackgroundDrawable(cardDrawable("#FFF6E5", 18));
        hb.setPadding(20, 16, 20, 16);
        TextView ht = text(hint, 13, "#8A5A00", false);
        hb.addView(ht);
        LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(-1, -2);
        hp.setMargins(0, 12, 0, 12);
        content.addView(hb, hp);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.addView(button("无障碍设置", new View.OnClickListener() {
            @Override public void onClick(View v) { openAccessibility(); }
        }), lp(0, 1f));
        row.addView(button("应用信息", new View.OnClickListener() {
            @Override public void onClick(View v) { openAppDetails(); }
        }), lp(0, 1f));
        row.addView(button("刷新", new View.OnClickListener() {
            @Override public void onClick(View v) { render(); }
        }), lp(0, 1f));
        content.addView(row);
        content.addView(button("重新绑定（关掉无障碍开关再打开一次）", new View.OnClickListener() {
            @Override public void onClick(View v) {
                st.diag("bind", "用户发起重新绑定");
                openAccessibility();
                toast("进系统设置把「本地跳过 · 开屏广告跳过」关掉再打开一次，然后返回本应用");
            }
        }));
        content.addView(button("忽略电池优化", new View.OnClickListener() {
            @Override public void onClick(View v) { openBattery(); }
        }));
        content.addView(small("小米/红米必做：应用信息 → 省电策略 → 无限制；最近任务里下拉本应用卡片加锁。仅加电池优化白名单不足以豁免冻结。"));
        content.addView(small("判定依据说明：进程内服务标志由无障碍服务在本进程内维护，收到系统回调即刷新时间戳；心跳每 20 秒由服务写入本机私有配置；两者任一新鲜即视为服务在跑，系统服务列表只作辅助证据。"));
    }

    private void openAppDetails() {
        try {
            Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
            i.setData(Uri.parse("package:" + getPackageName()));
            startActivity(i);
        } catch (Exception e) { toast("无法打开应用信息"); }
    }

    // ---------------- 设置页 ----------------

    private void renderSettings() {
        content.addView(sectionTitle("设置"));
        content.addView(switchRow("总开关", "关闭后停止一切自动点击", st.enabled(),
                new CompoundButton.OnCheckedChangeListener() {
                    @Override public void onCheckedChanged(CompoundButton b, boolean v) { st.setEnabled(v); updateStatus(); }
                }));
        content.addView(switchRow("坐标点击兜底", "按钮不可点击时，用坐标手势点它", st.xyFallback(),
                new CompoundButton.OnCheckedChangeListener() {
                    @Override public void onCheckedChanged(CompoundButton b, boolean v) { st.setXyFallback(v); }
                }));
        content.addView(switchRow("返回键兜底", "启用「窗口 Activity」类规则的返回动作", st.backFallback(),
                new CompoundButton.OnCheckedChangeListener() {
                    @Override public void onCheckedChanged(CompoundButton b, boolean v) { st.setBackFallback(v); }
                }));
        content.addView(switchRow("启用控件 ID 规则", "按 tv_skip / btn_skip 等控件名匹配，误触最低", st.idEnabled(),
                new CompoundButton.OnCheckedChangeListener() {
                    @Override public void onCheckedChanged(CompoundButton b, boolean v) { st.setIdEnabled(v); }
                }));
        content.addView(switchRow("宽松模式", "自动启用内置的宽松文字规则，覆盖率更高但可能误触", st.looseMode(),
                new CompoundButton.OnCheckedChangeListener() {
                    @Override public void onCheckedChanged(CompoundButton b, boolean v) { st.setLooseMode(v); }
                }));
        content.addView(switchRow("记录日志", "在本机私有目录写入命中记录", st.logEnabled(),
                new CompoundButton.OnCheckedChangeListener() {
                    @Override public void onCheckedChanged(CompoundButton b, boolean v) { st.setLogEnabled(v); }
                }));
        content.addView(switchRow("点击回检与重试", "点击 700ms 后复查目标是否还在，未生效自动换方式重试 2 次", st.verifyClick(),
                new CompoundButton.OnCheckedChangeListener() {
                    @Override public void onCheckedChanged(CompoundButton b, boolean v) { st.setVerifyClick(v); }
                }));
        content.addView(switchRow("前台保活", "最低优先级常驻通知，防止国产 ROM 冻结进程", st.keepAlive(),
                new CompoundButton.OnCheckedChangeListener() {
                    @Override public void onCheckedChanged(CompoundButton b, boolean v) {
                        st.setKeepAlive(v);
                        try {
                            if (v) startForegroundService(new Intent(MainActivity.this, KeepAliveService.class));
                            else stopService(new Intent(MainActivity.this, KeepAliveService.class));
                        } catch (Exception ignored) {}
                    }
                }));

        final EditText wm = edit(String.valueOf(st.windowMs()), "开屏窗口期（毫秒，2000–20000）");
        wm.setInputType(InputType.TYPE_CLASS_NUMBER);
        final EditText pm = edit(String.valueOf(st.pollMs()), "轮询间隔（毫秒，80–1000）");
        pm.setInputType(InputType.TYPE_CLASS_NUMBER);
        content.addView(text("开屏窗口期（切前台后持续找跳过按钮的时长）", 13, C_TITLE, true));
        content.addView(wm);
        content.addView(text("看门狗轮询间隔", 13, C_TITLE, true));
        content.addView(pm);
        content.addView(button("保存轮询参数", new View.OnClickListener() {
            @Override public void onClick(View v) {
                try {
                    int w = Math.max(2000, Math.min(20000, Integer.parseInt(wm.getText().toString().trim())));
                    int p = Math.max(80, Math.min(1000, Integer.parseInt(pm.getText().toString().trim())));
                    st.setWindowMs(w); st.setPollMs(p);
                    toast("已保存：窗口期 " + w + "ms / 轮询 " + p + "ms");
                } catch (Exception e) { toast("请输入数字"); }
            }
        }));

        final EditText cd = edit(String.valueOf(st.cooldown()), "全局最小冷却（毫秒，100–5000）");
        cd.setInputType(InputType.TYPE_CLASS_NUMBER);
        content.addView(text("全局冷却", 13, C_TITLE, true));
        content.addView(cd);
        content.addView(button("保存冷却", new View.OnClickListener() {
            @Override public void onClick(View v) {
                try {
                    int x = Math.max(100, Math.min(5000, Integer.parseInt(cd.getText().toString().trim())));
                    st.setCooldown(x); toast("已保存 " + x + "ms");
                } catch (Exception e) { toast("请输入数字"); }
            }
        }));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.addView(button("忽略电池优化", new View.OnClickListener() {
            @Override public void onClick(View v) { openBattery(); }
        }), lp(0, 1f));
        row.addView(button("清除统计", new View.OnClickListener() {
            @Override public void onClick(View v) { st.clearTotal(); toast("已清零"); render(); }
        }), lp(0, 1f));
        row.addView(button("应用信息", new View.OnClickListener() {
            @Override public void onClick(View v) { openAppDetails(); }
        }), lp(0, 1f));
        content.addView(row);
        content.addView(button("恢复默认规则", new View.OnClickListener() {
            @Override public void onClick(View v) { confirmReset(); }
        }));

        TextView badge = text("✓ 本应用未声明 INTERNET 权限，无法建立任何网络连接", 13, C_GREEN, true);
        badge.setPadding(18, 18, 18, 18);
        badge.setBackgroundDrawable(cardDrawable("#E9F6EF", 18));
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(-1, -2);
        bp.setMargins(0, 14, 0, 0);
        content.addView(badge, bp);
    }

    // ---------------- 关于页 ----------------

    private void renderAbout() {
        content.addView(sectionTitle("关于与原理"));
        String[] blocks = {
                "版本 3.0.0 · 包名 com.lyu323.skipad · 全中文界面",
                "v3 修复「给了权限还是显示没有」：根因是 onUnbind 返回 true 时系统保留绑定、后续走 onRebind 而非 onServiceConnected，v2 却把状态清成了未连接，心跳也停了；v3 重写 onRebind 恢复引擎，改用进程内服务标志 + 最近事件 + 心跳 + 系统服务列表多证据判定，状态卡每 2 秒自动刷新并显示判定依据，等待系统绑定时不再误报。另补 Android 13+ 通知权限运行时申请、系统无障碍状态与亮屏/解锁即时复查、诊断页「重新绑定」入口。",
                "工作原理：通过 Android 无障碍服务读取当前窗口的控件树，用本地规则匹配「跳过 / 关闭广告」等文字、contentDescription、控件 ID 或开屏 Activity 名，命中后执行节点点击、坐标手势或返回键。",
                "v2 优化（参考多个开源跳广告项目）：getWindows() 跨窗口取节点（不再只看活动窗口）、开屏窗口期内会话式轮询与看门狗、按包名隔离节流、文字 trim、全链路异常保护、点击 700ms 回检并换方式重试、服务心跳三态检测、前台服务保活、补上 canPerformGestures 让坐标点击真正可用。",
                "不联网：清单里没有 INTERNET 权限，也没有任何更新检查、规则下发、统计上报或第三方 SDK。规则、日志、计数全部存在应用私有目录，导入导出走系统文件选择器（SAF），不申请外部存储权限。",
                "隐私边界：只读取窗口控件用于匹配点击，不读取账号、聊天内容、短信或通讯录；不会修改其他应用安装包。",
                "功能：36 条内置通用规则（可在规则页增删改）、宽松模式、应用白名单/黑名单、坐标与返回键兜底、防重复冷却、命中日志、累计统计、规则 JSON 导入导出、恢复默认。",
                "使用建议：先「开启无障碍」→ 打开系统无障碍设置 → 找到「本地跳过 · 开屏广告跳过」并启用 → 回到本应用看状态卡「服务：运行中 ✓」。没效果就打开「诊断」页，它会明确告诉你卡在系统开关、服务连接、事件、节点还是规则命中；小米/红米还需在应用信息里把省电策略改为「无限制」并在最近任务加锁。",
                "已知限制：Canvas / SurfaceView 上自绘的跳过按钮无障碍读不到；广告晚于扫描窗口出现可能漏掉；部分 ROM 会限制后台无障碍服务。这类情况可在规则页针对具体 App 补一条控件 ID 或 Activity 返回规则。",
                "合规：仅用于跳过本机开屏广告的通用工具，不针对特定服务做破解、不提供任何订阅、节点或远程配置。"
        };
        for (int i = 0; i < blocks.length; i++) {
            LinearLayout c = new LinearLayout(this);
            c.setOrientation(LinearLayout.VERTICAL);
            c.setBackgroundDrawable(cardDrawable(C_CARD, 18));
            c.setPadding(20, 16, 20, 16);
            TextView t = text(blocks[i], 13, i == 2 ? C_GREEN : "#44506A", i == 2);
            c.addView(t);
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
            p.setMargins(0, 0, 0, 12);
            content.addView(c, p);
        }
        content.addView(button("打开无障碍设置", new View.OnClickListener() {
            @Override public void onClick(View v) { openAccessibility(); }
        }));
    }

    // ---------------- 导入导出与系统设置 ----------------

    private void openAccessibility() {
        try { startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)); }
        catch (Exception e) { toast("无法打开无障碍设置"); }
    }

    private void openBattery() {
        try {
            Intent i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
            i.setData(Uri.parse("package:" + getPackageName()));
            startActivity(i);
        } catch (Exception e) { toast("当前系统不支持该入口，请到系统设置里手动关闭电池优化"); }
    }

    private void doExport() {
        try {
            Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("application/json");
            i.putExtra(Intent.EXTRA_TITLE, "本地跳过-规则.json");
            startActivityForResult(i, REQ_EXPORT);
        } catch (Exception e) { toast("无法打开文件选择器"); }
    }

    private void doImport() {
        try {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("application/json");
            startActivityForResult(i, REQ_IMPORT);
        } catch (Exception e) { toast("无法打开文件选择器"); }
    }

    @Override
    protected void onActivityResult(int req, int res, android.content.Intent data) {
        super.onActivityResult(req, res, data);
        if (res != RESULT_OK || data == null || data.getData() == null) return;
        Uri u = data.getData();
        try {
            if (req == REQ_EXPORT) {
                OutputStream os = getContentResolver().openOutputStream(u);
                if (os != null) {
                    os.write(st.exportJson().getBytes("UTF-8"));
                    os.flush(); os.close();
                    toast("规则已导出");
                }
            } else if (req == REQ_IMPORT) {
                InputStream is = getContentResolver().openInputStream(u);
                if (is != null) {
                    java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
                    byte[] buf = new byte[4096]; int n;
                    while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
                    is.close();
                    int cnt = st.importJson(new String(bos.toByteArray(), "UTF-8"));
                    if (cnt < 0) toast("文件格式不合法，未改动现有规则");
                    else toast("已导入 " + cnt + " 条规则");
                    render();
                }
            }
        } catch (Exception e) { toast("文件读写失败：" + e.getMessage()); }
    }

    // ---------------- View 工厂 ----------------

    private TextView text(String s, int size, String color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(size);
        t.setTextColor(Color.parseColor(color));
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private TextView small(String s) {
        TextView t = text(s, 12, C_SUB, false);
        t.setPadding(10, 14, 10, 14);
        return t;
    }

    private TextView sectionTitle(String s) {
        TextView t = text(s, 17, C_TITLE, true);
        t.setPadding(6, 6, 6, 10);
        return t;
    }

    private TextView button(String s, View.OnClickListener l) {
        final TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(13);
        t.setGravity(Gravity.CENTER);
        t.setPadding(10, 14, 10, 14);
        t.setBackgroundDrawable(cardDrawable("#FFFFFF", 18));
        t.setTextColor(Color.parseColor(C_BLUE));
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setOnClickListener(l);
        return t;
    }

    private LinearLayout.LayoutParams lp(int w, float weight) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, -2, weight);
        p.setMargins(4, 0, 4, 0);
        return p;
    }

    private GradientDrawable cardDrawable(String color, int radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(Color.parseColor(color));
        d.setCornerRadius(radius);
        return d;
    }

    private EditText edit(String value, String hint) {
        EditText e = new EditText(this);
        e.setText(value);
        e.setHint(hint);
        e.setTextSize(13);
        e.setSingleLine(true);
        e.setPadding(16, 12, 16, 12);
        e.setBackgroundDrawable(cardDrawable("#FFFFFF", 14));
        return e;
    }

    private Spinner spinner(String[] keys, String[] labels, String cur) {
        // keys 与 labels 顺序严格一致，getSelectedItemPosition() 直接映射回 keys
        Spinner s = new Spinner(this);
        ArrayAdapter<String> ad = new ArrayAdapter<String>(this, android.R.layout.simple_spinner_item, labels);
        ad.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        s.setAdapter(ad);
        for (int i = 0; i < keys.length; i++) {
            if (keys[i].equals(cur)) { s.setSelection(i); break; }
        }
        return s;
    }

    private String join(List<String> list) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < list.size(); i++) { if (b.length() > 0) b.append(","); b.append(list.get(i)); }
        return b.toString();
    }

    private View switchRow(String title, String sub, boolean checked, CompoundButton.OnCheckedChangeListener l) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.HORIZONTAL);
        c.setBackgroundDrawable(cardDrawable(C_CARD, 18));
        c.setPadding(20, 16, 20, 16);
        LinearLayout t = new LinearLayout(this);
        t.setOrientation(LinearLayout.VERTICAL);
        t.addView(text(title, 14, C_TITLE, true));
        TextView s = text(sub, 11, C_SUB, false);
        s.setPadding(0, 4, 0, 0);
        t.addView(s);
        Switch sw = new Switch(this);
        sw.setChecked(checked);
        sw.setOnCheckedChangeListener(l);
        c.addView(t, new LinearLayout.LayoutParams(0, -2, 1f));
        c.addView(sw);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.setMargins(0, 0, 0, 10);
        c.setLayoutParams(p);
        return c;
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }
}
