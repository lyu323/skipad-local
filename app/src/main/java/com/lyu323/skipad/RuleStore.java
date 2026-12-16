package com.lyu323.skipad;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.TextUtils;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** 全部数据落在应用私有目录与 SharedPreferences，不联网、不申请外部存储权限。 */
public class RuleStore {
    private static final String SP = "cfg";
    private static final String USER_RULES = "user_rules.json";
    private static final String LOG_FILE = "skip_log.txt";
    private static RuleStore s;

    private final Context c;
    private final SharedPreferences sp;
    private final File userFile;
    private List<Rule> rules = new ArrayList<Rule>();
    private long lastMtime = -1L;
    private long lastCheck = 0L;

    private RuleStore(Context ctx) {
        c = ctx.getApplicationContext();
        sp = c.getSharedPreferences(SP, Context.MODE_PRIVATE);
        userFile = new File(c.getFilesDir(), USER_RULES);
        load();
    }

    public static synchronized RuleStore get(Context ctx) {
        if (s == null) s = new RuleStore(ctx);
        return s;
    }

    // ---------------- 规则 ----------------

    private String readAsset() {
        InputStream in = null;
        try {
            in = c.getAssets().open("default_rules.json");
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            return new String(bos.toByteArray(), "UTF-8");
        } catch (Exception e) {
            return "{\"version\":1,\"rules\":[]}";
        } finally {
            if (in != null) try { in.close(); } catch (Exception ignored) {}
        }
    }

    private String readFile(File f) {
        FileInputStream in = null;
        try {
            in = new FileInputStream(f);
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            return new String(bos.toByteArray(), "UTF-8");
        } catch (Exception e) {
            return null;
        } finally {
            if (in != null) try { in.close(); } catch (Exception ignored) {}
        }
    }

    private List<Rule> parse(String json) {
        List<Rule> out = new ArrayList<Rule>();
        try {
            JSONObject root = new JSONObject(json);
            JSONArray arr = root.optJSONArray("rules");
            if (arr == null) return out;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o != null) out.add(Rule.fromJson(o));
            }
        } catch (Exception ignored) {}
        return out;
    }

    private synchronized void load() {
        String txt = readFile(userFile);
        if (txt == null) {
            txt = readAsset();
            writeFile(userFile, txt);
        }
        rules = parse(txt);
        if (rules.isEmpty()) {
            txt = readAsset();
            rules = parse(txt);
            writeFile(userFile, txt);
        }
        lastMtime = userFile.lastModified();
    }

    private boolean writeFile(File f, String txt) {
        FileOutputStream out = null;
        try {
            out = new FileOutputStream(f, false);
            out.write(txt.getBytes("UTF-8"));
            out.flush();
            return true;
        } catch (Exception e) {
            return false;
        } finally {
            if (out != null) try { out.close(); } catch (Exception ignored) {}
        }
    }

    /** 服务里调用：设置变更后不必每次事件都解析 JSON */
    public synchronized void refreshIfNeeded() {
        long now = SystemClock.elapsedRealtime();
        if (now - lastCheck < 1200L) return;
        lastCheck = now;
        long m = userFile.lastModified();
        if (m != lastMtime) {
            List<Rule> got = parse(readFile(userFile));
            if (got != null && !got.isEmpty()) {
                // 保留运行时冷却状态
                for (int i = 0; i < got.size(); i++) {
                    for (int j = 0; j < rules.size(); j++) {
                        if (got.get(i).id.equals(rules.get(j).id)) {
                            got.get(i).lastFired = rules.get(j).lastFired;
                            break;
                        }
                    }
                }
                rules = got;
            }
            lastMtime = m;
        }
    }

    public synchronized List<Rule> rules() {
        refreshIfNeeded();
        return rules;
    }

    public synchronized void save() {
        JSONArray arr = new JSONArray();
        for (int i = 0; i < rules.size(); i++) arr.put(rules.get(i).toJson());
        JSONObject root = new JSONObject();
        try {
            root.put("version", 1);
            root.put("name", "本地跳过 规则库");
            root.put("note", "纯本地规则，无网络端点、无远程更新");
            root.put("rules", arr);
        } catch (Exception ignored) {}
        if (writeFile(userFile, root.toString())) lastMtime = userFile.lastModified();
        lastCheck = 0L;
    }

    public synchronized void addRule(Rule r) { rules.add(0, r); save(); }
    public synchronized void updateRule(Rule r) {
        for (int i = 0; i < rules.size(); i++) {
            if (rules.get(i).id.equals(r.id)) { rules.set(i, r); break; }
        }
        save();
    }
    public synchronized void deleteRule(String id) {
        for (int i = rules.size() - 1; i >= 0; i--) if (rules.get(i).id.equals(id)) rules.remove(i);
        save();
    }
    public synchronized void resetDefault() {
        if (writeFile(userFile, readAsset())) {
            lastMtime = userFile.lastModified();
            lastCheck = 0L;
            rules = parse(readFile(userFile));
        }
    }
    public synchronized int ruleCount() { return rules.size(); }
    public synchronized int enabledCount() {
        int n = 0;
        for (int i = 0; i < rules.size(); i++) if (rules.get(i).enable) n++;
        return n;
    }

    // ---------------- 导入 / 导出（SAF，不需要任何存储权限）----------------

    public synchronized String exportJson() {
        JSONArray arr = new JSONArray();
        for (int i = 0; i < rules.size(); i++) arr.put(rules.get(i).toJson());
        JSONObject root = new JSONObject();
        try {
            root.put("version", 1);
            root.put("name", "本地跳过 规则库导出");
            root.put("rules", arr);
        } catch (Exception ignored) {}
        return root.toString();
    }

    /** @return 导入的规则数，-1 表示格式不合法 */
    public synchronized int importJson(String txt) {
        List<Rule> got = parse(txt);
        if (got.isEmpty()) return -1;
        for (int i = 0; i < got.size(); i++) {
            Rule r = got.get(i);
            if (r.id == null || r.id.length() == 0) r.id = "u" + System.currentTimeMillis() + "_" + i;
            r.builtin = false;
        }
        rules = got;
        save();
        return got.size();
    }

    // ---------------- 设置 ----------------

    public boolean enabled() { return sp.getBoolean("enabled", true); }
    public void setEnabled(boolean v) { sp.edit().putBoolean("enabled", v).apply(); }
    public int cooldown() { return sp.getInt("cooldown", 700); }
    public void setCooldown(int v) { sp.edit().putInt("cooldown", v).apply(); }
    public boolean xyFallback() { return sp.getBoolean("xy", true); }
    public void setXyFallback(boolean v) { sp.edit().putBoolean("xy", v).apply(); }
    public boolean backFallback() { return sp.getBoolean("back", true); }
    public void setBackFallback(boolean v) { sp.edit().putBoolean("back", v).apply(); }
    public boolean logEnabled() { return sp.getBoolean("log", true); }
    public void setLogEnabled(boolean v) { sp.edit().putBoolean("log", v).apply(); }
    public boolean looseMode() { return sp.getBoolean("loose", false); }
    public void setLooseMode(boolean v) { sp.edit().putBoolean("loose", v).apply(); }
    public boolean idEnabled() { return sp.getBoolean("idmatch", true); }
    public void setIdEnabled(boolean v) { sp.edit().putBoolean("idmatch", v).apply(); }
    /** 0=全部应用 1=仅选中（白名单） 2=排除选中（黑名单） */
    public int scopeMode() { return sp.getInt("scope", 0); }
    public void setScopeMode(int v) { sp.edit().putInt("scope", v).apply(); }

    public Set<String> scopePkgs() {
        String s = sp.getString("scope_pkgs", "");
        Set<String> out = new HashSet<String>();
        if (s.length() == 0) return out;
        String[] p = s.split("\\|");
        for (int i = 0; i < p.length; i++) if (p[i].length() > 0) out.add(p[i]);
        return out;
    }
    public void setScopePkgs(Set<String> set) {
        StringBuilder b = new StringBuilder();
        for (String s : set) { if (b.length() > 0) b.append("|"); b.append(s); }
        sp.edit().putString("scope_pkgs", b.toString()).apply();
    }
    public boolean scopeAllows(String pkg) {
        int m = scopeMode();
        if (m == 0) return true;
        boolean in = scopePkgs().contains(pkg);
        if (m == 1) return in;
        return !in;
    }

    // ---------------- 统计与日志 ----------------

    public long total() { return sp.getLong("total", 0L); }
    public void addTotal() { sp.edit().putLong("total", total() + 1L).apply(); }
    public void clearTotal() { sp.edit().putLong("total", 0L).apply(); }

    public synchronized void log(String line) {
        if (!logEnabled()) return;
        File f = new File(c.getFilesDir(), LOG_FILE);
        String old = readFile(f);
        if (old != null && old.length() > 96000) old = old.substring(old.length() - 64000);
        java.text.SimpleDateFormat sdf = new java.text.SimpleDateFormat("MM-dd HH:mm:ss", java.util.Locale.CHINA);
        String prefix = "[" + sdf.format(new java.util.Date()) + "] ";
        writeFile(f, (old == null ? "" : old) + prefix + line + "\n");
    }

    public synchronized List<String> logs() {
        File f = new File(c.getFilesDir(), LOG_FILE);
        String txt = readFile(f);
        List<String> out = new ArrayList<String>();
        if (txt == null || txt.length() == 0) return out;
        String[] ls = txt.split("\n");
        int from = Math.max(0, ls.length - 200);
        for (int i = ls.length - 1; i >= from; i--) if (ls[i].length() > 0) out.add(ls[i]);
        return out;
    }
    public synchronized void clearLogs() { writeFile(new File(c.getFilesDir(), LOG_FILE), ""); }

    // ---------------- 无障碍状态：多证据判定，不再单凭系统开关 / 单凭心跳 ----------------

    private static final long HEARTBEAT_FRESH_MS = 90000L;
    private static final long RUNTIME_FRESH_MS = 120000L;
    private static final String COMPONENT = "com.lyu323.skipad/com.lyu323.skipad.SkipAccessibilityService";

    /**
     * 进程内权威标志：无障碍服务与 MainActivity 默认同进程，直接共享静态值。
     * v2 的误报根源是 onUnbind 返回 true 时把 acc_connected 置 false，
     * 但系统保留绑定后走的是 onRebind 而非 onServiceConnected，心跳再也不写。
     * v3 用进程内标志 + 最近事件时间戳作为第一证据，SP 心跳只作跨进程兜底。
     */
    private static volatile boolean RUNTIME_ALIVE = false;
    private static volatile long RUNTIME_LAST_EVENT = 0L;

    public static void setRuntimeAlive(boolean v) {
        RUNTIME_ALIVE = v;
        if (v) RUNTIME_LAST_EVENT = System.currentTimeMillis();
    }
    public static boolean isRuntimeAlive() { return RUNTIME_ALIVE; }
    public static void noteRuntimeEvent() {
        if (RUNTIME_ALIVE) RUNTIME_LAST_EVENT = System.currentTimeMillis();
    }
    public static long runtimeLastEvent() { return RUNTIME_LAST_EVENT; }

    /** 系统设置里的开关（可能开了但服务并未绑定 / 已被 ROM 冻结） */
    public boolean systemSwitchOn() {
        try {
            String s = Settings.Secure.getString(c.getContentResolver(),
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            if (TextUtils.isEmpty(s)) return false;
            return s.contains(COMPONENT)
                    || s.contains("com.lyu323.skipad/.SkipAccessibilityService")
                    || s.contains("com.lyu323.skipad.SkipAccessibilityService");
        } catch (Exception e) { return false; }
    }

    /** 系统 AccessibilityManager 的已启用服务列表交叉验证 */
    public boolean managerEnabled() {
        try {
            android.view.accessibility.AccessibilityManager am =
                    (android.view.accessibility.AccessibilityManager)
                            c.getSystemService(Context.ACCESSIBILITY_SERVICE);
            if (am == null) return false;
            int mask = android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_ALL_MASK;
            java.util.List<android.accessibilityservice.AccessibilityServiceInfo> ls =
                    am.getEnabledAccessibilityServiceList(mask);
            if (ls == null || ls.isEmpty()) {
                ls = am.getEnabledAccessibilityServiceList(
                        android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_GENERIC);
            }
            if (ls == null) return false;
            for (int i = 0; i < ls.size(); i++) {
                String id = ls.get(i).getId();
                if (id != null && (id.contains("com.lyu323.skipad") || id.equals(COMPONENT))) return true;
            }
        } catch (Exception ignored) {}
        return false;
    }

    /** 跨进程兜底证据：服务自己写的心跳 */
    public boolean heartbeatFresh() {
        if (!sp.getBoolean("acc_connected", false)) return false;
        long hb = sp.getLong("heartbeat", 0L);
        return hb > 0L && System.currentTimeMillis() - hb < HEARTBEAT_FRESH_MS;
    }

    /** 进程内证据：服务还在且最近两分钟内确实收过无障碍事件 */
    public boolean runtimeFresh() {
        return RUNTIME_ALIVE
                && (RUNTIME_LAST_EVENT == 0L || System.currentTimeMillis() - RUNTIME_LAST_EVENT < RUNTIME_FRESH_MS);
    }

    /** 真正在跑：任一可靠证据成立即可，避免系统开关已开但状态显示「没有」 */
    public boolean serviceAlive() {
        return runtimeFresh() || heartbeatFresh();
    }

    /** 判定依据，给用户看，避免「凭什么说没连上」 */
    public String stateEvidence() {
        StringBuilder b = new StringBuilder();
        if (runtimeFresh()) b.append("进程内服务标志✓ / 最近事件 ").append(ago(RUNTIME_LAST_EVENT));
        else if (RUNTIME_ALIVE) b.append("进程内服务标志✓ 但久未收事件");
        else b.append("进程内服务标志✗");
        if (heartbeatFresh()) b.append("、心跳✓");
        if (managerEnabled()) b.append("、系统服务列表✓");
        return b.toString();
    }

    /** 仅用于状态卡文案：开关已开但还没绑定上，可能是系统尚在连接 */
    public boolean waitingForBind() {
        return !serviceAlive() && systemSwitchOn() && sp.getLong("connected_at", 0L) == 0L;
    }

    private static String ago(long t) {
        if (t <= 0L) return "未知";
        return ((System.currentTimeMillis() - t) / 1000L) + " 秒前";
    }

    public void onServiceConnected() {
        // 同步 commit：用户从系统设置返回时立刻能读到，不受 apply 异步落盘影响
        sp.edit().putBoolean("acc_connected", true)
                .putLong("heartbeat", System.currentTimeMillis())
                .putLong("connected_at", System.currentTimeMillis()).commit();
        setRuntimeAlive(true);
    }
    /** onRebind（系统保留绑定后恢复）也要走这里 */
    public void onServiceResumed() {
        sp.edit().putBoolean("acc_connected", true)
                .putLong("heartbeat", System.currentTimeMillis()).commit();
        setRuntimeAlive(true);
        diag("bind", "已恢复绑定（onRebind）");
    }
    /** 只有服务真正销毁才调用；onUnbind 返回 true 时不能调 */
    public void onServiceDisconnected() {
        sp.edit().putBoolean("acc_connected", false).commit();
        setRuntimeAlive(false);
    }
    public void heartbeat() {
        sp.edit().putLong("heartbeat", System.currentTimeMillis()).commit();
        if (!RUNTIME_ALIVE) setRuntimeAlive(true); // 看门狗还活着就说明服务活着
    }
    public long heartbeatAt() { return sp.getLong("heartbeat", 0L); }
    public long connectedAt() { return sp.getLong("connected_at", 0L); }
    public void markConnected() {
        sp.edit().putLong("connected_at", System.currentTimeMillis()).commit();
    }

    /** 兼容旧调用：真正在跑才算开启 */
    public boolean accessibilityEnabled() { return serviceAlive(); }

    // ---------------- 诊断（全本地，可复现「没效果」到底卡在哪）----------------

    public void diag(String key, String value) {
        sp.edit().putString("diag_" + key, value).apply();
    }
    public String diag(String key) { return sp.getString("diag_" + key, "—"); }
    public long diagLong(String key) { return sp.getLong("diag_" + key, 0L); }
    public void diagLong(String key, long v) { sp.edit().putLong("diag_" + key, v).apply(); }

    public java.util.List<String> diagnostics() {
        java.util.List<String> out = new ArrayList<String>();
        java.text.SimpleDateFormat sdf = new java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.CHINA);
        String t = sdf.format(new java.util.Date());
        out.add("取样时间 " + t);
        out.add("系统开关：" + (systemSwitchOn() ? "已开启" : "未开启"));
        out.add("系统服务列表：" + (managerEnabled() ? "已启用" : "未启用/读不到"));
        long hb = heartbeatAt();
        out.add("服务心跳：" + (hb == 0 ? "从未连接" :
                (sdf.format(new java.util.Date(hb)) + "（" +
                        ((System.currentTimeMillis() - hb) / 1000L) + " 秒前）")));
        out.add("服务连接：" + (serviceAlive() ? "运行中 ✓" : "未运行 ✗"));
        out.add("判定依据：" + stateEvidence());
        out.add("绑定轨迹：" + diag("bind"));
        out.add("进程内最近事件：" + (runtimeLastEvent() == 0 ? "无" : ago(runtimeLastEvent())));
        long ev = diagLong("last_event");
        out.add("最近无障碍事件：" + (ev == 0 ? "从未收到" : sdf.format(new java.util.Date(ev))));
        out.add("最近事件包名：" + diag("last_pkg"));
        out.add("最近扫描节点数：" + diag("last_nodes"));
        out.add("最近扫描窗口数：" + diag("last_windows"));
        out.add("最近命中：" + diag("last_hit"));
        out.add("最近点击方式：" + diag("last_method"));
        out.add("累计跳过：" + total() + " 次");
        out.add("规则：" + ruleCount() + " 条 / 启用 " + enabledCount() + " 条");
        out.add("总开关：" + (enabled() ? "开" : "关"));
        out.add("作用域模式：" + (scopeMode() == 0 ? "全部应用" : (scopeMode() == 1 ? "仅选中 " + scopePkgs().size() : "排除 " + scopePkgs().size())));
        try {
            android.os.PowerManager pm = (android.os.PowerManager) c.getSystemService(Context.POWER_SERVICE);
            out.add("电池优化白名单：" + (pm != null && pm.isIgnoringBatteryOptimizations(c.getPackageName()) ? "已加入" : "未加入"));
        } catch (Exception e) { out.add("电池优化白名单：读取失败"); }
        try {
            boolean granted;
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                granted = c.checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                        == android.content.pm.PackageManager.PERMISSION_GRANTED;
            } else {
                android.app.NotificationManager nm = (android.app.NotificationManager)
                        c.getSystemService(Context.NOTIFICATION_SERVICE);
                granted = nm != null && nm.areNotificationsEnabled();
            }
            out.add("通知权限：" + (granted ? "已授予（保活通知可显示）" : "未授予（保活与断开提醒显示不出来）"));
        } catch (Exception e) { out.add("通知权限：读取失败"); }
        return out;
    }

    // ---------------- 新增设置 ----------------

    /** 开屏窗口期（毫秒）：切前台后这段时间内持续轮询，应对广告按钮晚渲染 */
    public int windowMs() { return sp.getInt("window_ms", 8000); }
    public void setWindowMs(int v) { sp.edit().putInt("window_ms", v).apply(); }
    /** 看门狗轮询间隔（毫秒） */
    public int pollMs() { return sp.getInt("poll_ms", 150); }
    public void setPollMs(int v) { sp.edit().putInt("poll_ms", v).apply(); }
    public boolean keepAlive() { return sp.getBoolean("keepalive", true); }
    public void setKeepAlive(boolean v) { sp.edit().putBoolean("keepalive", v).apply(); }
    public boolean verifyClick() { return sp.getBoolean("verify", true); }
    public void setVerifyClick(boolean v) { sp.edit().putBoolean("verify", v).apply(); }
}
