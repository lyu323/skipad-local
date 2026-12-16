package com.lyu323.skipad;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** 一条本地规则。全部字段离线可读可写，无远程配置。 */
public class Rule {
    public static final String MATCH_TEXT_REGEX = "text_regex";
    public static final String MATCH_TEXT_CONTAINS = "text_contains";
    public static final String MATCH_TEXT_EQUALS = "text_equals";
    public static final String MATCH_DESC_CONTAINS = "desc_contains";
    public static final String MATCH_ID_CONTAINS = "id_contains";
    public static final String MATCH_ID_EQUALS = "id_equals";
    public static final String MATCH_ACTIVITY = "activity_contains";

    public static final String ACT_CLICK = "click_node";
    public static final String ACT_XY = "click_xy";
    public static final String ACT_BACK = "back";

    public String id = "";
    public String name = "";
    public boolean enable = true;
    public boolean builtin = false;
    public String match = MATCH_TEXT_CONTAINS;
    public String pattern = "";
    public String action = ACT_CLICK;
    public List<String> apps = new ArrayList<String>();
    public int cooldown = 700;
    public String note = "";

    /** 运行时字段，不序列化 */
    public transient long lastFired = 0L;

    public boolean matchApp(String pkg) {
        if (apps == null || apps.isEmpty()) return true;
        for (int i = 0; i < apps.size(); i++) {
            String a = apps.get(i);
            if (a != null && a.equals(pkg)) return true;
        }
        return false;
    }

    public String scopeText() {
        if (apps == null || apps.isEmpty()) return "全部应用";
        return apps.size() + " 个应用";
    }

    public static Rule fromJson(JSONObject o) {
        Rule r = new Rule();
        r.id = o.optString("id", "");
        r.name = o.optString("name", "未命名规则");
        r.enable = o.optBoolean("enable", true);
        r.builtin = o.optBoolean("builtin", false);
        r.match = o.optString("match", MATCH_TEXT_CONTAINS);
        r.pattern = o.optString("pattern", "");
        r.action = o.optString("action", ACT_CLICK);
        r.cooldown = o.optInt("cooldown", 700);
        r.note = o.optString("note", "");
        JSONArray a = o.optJSONArray("apps");
        if (a != null) {
            for (int i = 0; i < a.length(); i++) {
                String s = a.optString(i, "");
                if (s.length() > 0) r.apps.add(s);
            }
        }
        return r;
    }

    public JSONObject toJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("id", id);
            o.put("name", name);
            o.put("enable", enable);
            o.put("builtin", builtin);
            o.put("match", match);
            o.put("pattern", pattern);
            o.put("action", action);
            o.put("cooldown", cooldown);
            o.put("note", note);
            JSONArray a = new JSONArray();
            for (int i = 0; i < apps.size(); i++) a.put(apps.get(i));
            o.put("apps", a);
        } catch (Exception e) { /* org.json 的 put 对基本类型不抛受检异常 */ }
        return o;
    }

    public static String matchLabel(String m) {
        if (MATCH_TEXT_REGEX.equals(m)) return "文字·正则";
        if (MATCH_TEXT_CONTAINS.equals(m)) return "文字·包含";
        if (MATCH_TEXT_EQUALS.equals(m)) return "文字·完全相等";
        if (MATCH_DESC_CONTAINS.equals(m)) return "内容描述·包含";
        if (MATCH_ID_CONTAINS.equals(m)) return "控件ID·包含";
        if (MATCH_ID_EQUALS.equals(m)) return "控件ID·相等";
        if (MATCH_ACTIVITY.equals(m)) return "窗口Activity·包含";
        return m;
    }

    public static String actionLabel(String a) {
        if (ACT_XY.equals(a)) return "坐标点击";
        if (ACT_BACK.equals(a)) return "返回键";
        return "点击节点";
    }
}
