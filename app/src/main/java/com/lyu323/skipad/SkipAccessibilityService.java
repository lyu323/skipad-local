package com.lyu323.skipad;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.accessibilityservice.GestureDescription;
import android.graphics.Path;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/** 纯本地跳广告引擎：读窗口节点 → 匹配本地规则 → 点击 / 返回。全程无网络。 */
public class SkipAccessibilityService extends AccessibilityService {

    private static final int MAX_NODES = 600;
    private static final int MAX_DEPTH = 32;
    private static final long MIN_SCAN_GAP = 140L;

    private RuleStore store;
    private Handler mainHandler;
    private long lastScan = 0L;
    private String lastFireKey = "";
    private long lastFireTime = 0L;

    @Override
    public void onCreate() {
        super.onCreate();
        store = RuleStore.get(this);
        mainHandler = new Handler(Looper.getMainLooper());
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        AccessibilityServiceInfo info = getServiceInfo();
        if (info == null) info = new AccessibilityServiceInfo();
        info.eventTypes = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                | AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED;
        info.feedbackType = AccessibilityServiceInfo.FEEDBACK_GENERIC;
        info.flags |= AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
                | AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
                | AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS;
        info.notificationTimeout = 120;
        info.packageNames = null; // 全应用，作用域由本地代码过滤
        setServiceInfo(info);
        store.log("无障碍服务已连接，规则 " + store.ruleCount() + " 条 / 启用 " + store.enabledCount() + " 条");
    }

    @Override
    public void onAccessibilityEvent(final AccessibilityEvent event) {
        if (event == null || store == null || !store.enabled()) return;
        int type = event.getEventType();
        if (type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                && type != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) return;

        final long now = SystemClock.elapsedRealtime();
        if (now - lastScan < MIN_SCAN_GAP) return;
        lastScan = now;
        store.refreshIfNeeded();

        CharSequence p = event.getPackageName();
        final String pkg = p == null ? "" : p.toString();
        if (pkg.length() == 0 || !store.scopeAllows(pkg)) return;

        CharSequence cls = event.getClassName();
        final String clsName = cls == null ? "" : cls.toString();

        // 1) 窗口 Activity 规则（返回键兜底，不需要节点）
        if (store.backFallback()) {
            List<Rule> rs = store.rules();
            for (int i = 0; i < rs.size(); i++) {
                Rule r = rs.get(i);
                if (!effectiveEnable(r) || !Rule.MATCH_ACTIVITY.equals(r.match)) continue;
                if (!r.matchApp(pkg)) continue;
                if (now - r.lastFired < Math.max(r.cooldown, store.cooldown())) continue;
                if (clsName.length() == 0 || !containsIgnoreCase(clsName, r.pattern)) continue;
                if (Rule.ACT_BACK.equals(r.action)) {
                    final String key = pkg + "|" + clsName + "|" + r.id;
                    if (key.equals(lastFireKey) && now - lastFireTime < 1500L) continue;
                    boolean ok = performGlobalAction(GLOBAL_ACTION_BACK);
                    if (ok) {
                        r.lastFired = now;
                        lastFireKey = key;
                        lastFireTime = now;
                        onFired(r, pkg, clsName, "返回键");
                    }
                    return;
                }
            }
        }

        // 2) 节点类规则
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return;
        final List<Node> nodes = new ArrayList<Node>();
        collect(root, nodes, 0);

        List<Rule> rules = store.rules();
        for (int ri = 0; ri < rules.size(); ri++) {
            final Rule r = rules.get(ri);
            if (!effectiveEnable(r)) continue;
            if (!Rule.MATCH_ACTIVITY.equals(r.match) && !r.matchApp(pkg)) continue;
            if (Rule.MATCH_ACTIVITY.equals(r.match)) continue;
            if (!store.idEnabled() && (Rule.MATCH_ID_CONTAINS.equals(r.match) || Rule.MATCH_ID_EQUALS.equals(r.match))) continue;
            if (now - r.lastFired < Math.max(r.cooldown, store.cooldown())) continue;

            for (int ni = 0; ni < nodes.size(); ni++) {
                Node n = nodes.get(ni);
                if (!nodeMatches(n, r)) continue;
                final String key = pkg + "|" + clsName + "|" + r.id;
                if (key.equals(lastFireKey) && now - lastFireTime < 1200L) continue;
                boolean ok;
                if (Rule.ACT_BACK.equals(r.action)) {
                    ok = performGlobalAction(GLOBAL_ACTION_BACK);
                } else if (Rule.ACT_XY.equals(r.action)) {
                    ok = clickXY(n);
                } else {
                    ok = clickNode(n.info);
                }
                if (ok) {
                    r.lastFired = now;
                    lastFireKey = key;
                    lastFireTime = now;
                    onFired(r, pkg, clsName, (n.text.length() > 0 ? n.text : n.id));
                }
                return;
            }
        }
    }

    /** 宽松模式下自动启用内置的 w* 宽松规则 */
    private boolean effectiveEnable(Rule r) {
        if (r.enable) return true;
        if (store.looseMode() && r.builtin && r.id.startsWith("w")) return true;
        return false;
    }

    private void onFired(Rule r, String pkg, String cls, String target) {
        store.addTotal();
        store.log("命中 " + r.name + " → " + Rule.actionLabel(r.action)
                + " | " + pkg + " | " + shortCls(cls) + " | " + target);
    }

    private static String shortCls(String s) {
        if (s == null) return "";
        int i = s.lastIndexOf('.');
        return i >= 0 ? s.substring(i + 1) : s;
    }

    // ---------------- 节点收集 ----------------

    private static class Node {
        AccessibilityNodeInfo info;
        String text = "";
        String desc = "";
        String id = "";
        boolean clickable;
        Rect bounds = new Rect();
    }

    private void collect(AccessibilityNodeInfo info, List<Node> out, int depth) {
        if (info == null || out.size() >= MAX_NODES || depth > MAX_DEPTH) return;
        Node n = new Node();
        n.info = info;
        CharSequence t = info.getText();
        if (t != null) n.text = t.toString();
        CharSequence d = info.getContentDescription();
        if (d != null) n.desc = d.toString();
        CharSequence v = info.getViewIdResourceName();
        if (v != null) {
            n.id = v.toString();
            int k = n.id.indexOf(":id/");
            if (k >= 0) n.id = n.id.substring(k + 4);
        }
        n.clickable = info.isClickable();
        info.getBoundsInScreen(n.bounds);
        out.add(n);
        int cnt = info.getChildCount();
        for (int i = 0; i < cnt; i++) {
            if (out.size() >= MAX_NODES) break;
            AccessibilityNodeInfo child = info.getChild(i);
            if (child != null) collect(child, out, depth + 1);
        }
    }

    // ---------------- 匹配 ----------------

    private static boolean containsIgnoreCase(String src, String pat) {
        if (src == null || pat == null) return false;
        return src.toLowerCase(Locale.ROOT).contains(pat.toLowerCase(Locale.ROOT));
    }

    private boolean nodeMatches(Node n, Rule r) {
        String p = r.pattern;
        if (p == null || p.length() == 0) return false;
        String m = r.match;
        if (Rule.MATCH_TEXT_REGEX.equals(m) || Rule.MATCH_TEXT_CONTAINS.equals(m)
                || Rule.MATCH_TEXT_EQUALS.equals(m)) {
            if (n.text.length() == 0) return false;
            if (Rule.MATCH_TEXT_CONTAINS.equals(m)) return n.text.contains(p);
            if (Rule.MATCH_TEXT_EQUALS.equals(m)) return n.text.trim().equals(p);
            try { return Pattern.compile(p).matcher(n.text).find(); }
            catch (PatternSyntaxException e) { return false; }
        }
        if (Rule.MATCH_DESC_CONTAINS.equals(m)) return n.desc.length() > 0 && n.desc.contains(p);
        if (Rule.MATCH_ID_CONTAINS.equals(m)) return n.id.length() > 0 && containsIgnoreCase(n.id, p);
        if (Rule.MATCH_ID_EQUALS.equals(m)) return n.id.equalsIgnoreCase(p);
        return false;
    }

    // ---------------- 执行 ----------------

    private boolean clickNode(AccessibilityNodeInfo n) {
        if (n == null) return false;
        if (n.isClickable() && n.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true;
        // 向上找可点击父节点
        AccessibilityNodeInfo cur = n;
        for (int i = 0; i < 6; i++) {
            AccessibilityNodeInfo parent = cur.getParent();
            if (parent == null) break;
            if (parent.isClickable() && parent.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true;
            cur = parent;
        }
        if (!store.xyFallback()) return false;
        Rect r = new Rect();
        n.getBoundsInScreen(r);
        return gestureClick(r);
    }

    private boolean clickXY(Node n) { return gestureClick(n.bounds); }

    private boolean gestureClick(final Rect r) {
        if (r == null || r.width() <= 0 || r.height() <= 0) return false;
        final int x = r.centerX();
        final int y = r.centerY();
        mainHandler.post(new Runnable() {
            @Override public void run() {
                try {
                    Path path = new Path();
                    path.moveTo(x, y);
                    GestureDescription.StrokeDescription stroke =
                            new GestureDescription.StrokeDescription(path, 0L, 60L);
                    GestureDescription.Builder b = new GestureDescription.Builder();
                    b.addStroke(stroke);
                    dispatchGesture(b.build(), new GestureResultCallback() {
                        @Override public void onCompleted(GestureDescription g) {}
                        @Override public void onCancelled(GestureDescription g) {}
                    }, null);
                } catch (Exception ignored) {}
            }
        });
        return true;
    }

    @Override public void onInterrupt() { if (store != null) store.log("无障碍服务被中断"); }
    @Override public boolean onUnbind(android.content.Intent intent) {
        if (store != null) store.log("无障碍服务已断开");
        return super.onUnbind(intent);
    }
}
