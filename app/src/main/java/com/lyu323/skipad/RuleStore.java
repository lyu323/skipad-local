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

    // ---------------- 无障碍状态 ----------------

    public boolean accessibilityEnabled() {
        try {
            String s = Settings.Secure.getString(c.getContentResolver(),
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            if (TextUtils.isEmpty(s)) return false;
            return s.contains("com.lyu323.skipad/com.lyu323.skipad.SkipAccessibilityService")
                    || s.contains("com.lyu323.skipad/.SkipAccessibilityService")
                    || s.contains("com.lyu323.skipad.SkipAccessibilityService");
        } catch (Exception e) { return false; }
    }
}
