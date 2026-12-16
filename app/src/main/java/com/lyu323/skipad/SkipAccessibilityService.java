package com.lyu323.skipad;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.accessibilityservice.GestureDescription;
import android.content.Intent;
import android.graphics.Path;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * 纯本地跳广告引擎 v2。
 * 参考多个开源无障碍跳广告项目后的优化点：
 *  1. getWindows() 跨窗口取节点（开屏广告常在非活动窗口/悬浮窗口）
 *  2. 开屏窗口期内会话式轮询 + 看门狗，应对按钮晚于首个事件才渲染
 *  3. 按包名隔离节流，避免别的 App 事件吃掉开屏扫描配额
 *  4. 文字 trim 后匹配、全链路异常保护（国产 ROM 的 getChild 可能抛异常）
 *  5. 点击后回检，未生效自动换点击方式重试
 *  6. 服务心跳 + onUnbind 返回 true，区分「系统开关开着」与「服务真的在跑」
 * 全程无网络。
 */
public class SkipAccessibilityService extends AccessibilityService {

    private static final int MAX_NODES = 900;
    private static final int MAX_DEPTH = 36;
    private static final long SCAN_GAP_PER_PKG = 80L;
    private static final long VERIFY_DELAY = 700L;
    private static final int MAX_RETRY = 2;
    private static final Set<String> SKIP_WINDOW_PKGS = new HashSet<String>();
    static {
        SKIP_WINDOW_PKGS.add("com.lyu323.skipad");
        SKIP_WINDOW_PKGS.add("com.android.permissioncontroller");
        SKIP_WINDOW_PKGS.add("com.android.packageinstaller");
        SKIP_WINDOW_PKGS.add("com.miui.securitycenter");
    }

    private static final int M_NODE = 0, M_GESTURE = 1, M_ANCESTOR_GESTURE = 2, M_BACK = 3;

    private RuleStore store;
    private Handler h;
    private final Map<String, Long> lastScan = new HashMap<String, Long>();
    private Session session;
    private Pending pending;
    private long lastHeartbeat = 0L;
    private boolean running = false;

    private static class Session {
        String pkg = "";
        String cls = "";
        long start;
        int scans = 0;
        Set<String> fired = new HashSet<String>();
    }

    private static class Pending {
        Rule rule;
        String pkg, cls, text, id;
        Rect bounds = new Rect();
        long at;
        int attempt = 0;
        int lastMethod;
    }

    private final Runnable watchdog = new Runnable() {
        @Override public void run() {
            if (!running) return;
            try {
                long now = SystemClock.elapsedRealtime();
                if (now - lastHeartbeat > 20000L) { lastHeartbeat = now; store.heartbeat(); }
                if (pending != null && now - pending.at >= VERIFY_DELAY) verify();
                if (store.enabled() && session != null
                        && System.currentTimeMillis() - session.start < store.windowMs()
                        && store.scopeAllows(session.pkg)) {
                    scan(session.pkg, session.cls, null);
                }
            } catch (Throwable ignored) {
                store.diag("engine_error", "watchdog: " + ignored.getClass().getSimpleName());
            }
            h.postDelayed(this, Math.max(80L, store.pollMs()));
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        store = RuleStore.get(this);
        h = new Handler(Looper.getMainLooper());
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        try {
            AccessibilityServiceInfo info = getServiceInfo();
            if (info == null) info = new AccessibilityServiceInfo();
            info.eventTypes = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                    | AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED;
            info.feedbackType = AccessibilityServiceInfo.FEEDBACK_GENERIC;
            info.flags |= AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
                    | AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
                    | AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS;
            info.notificationTimeout = 100;
            info.packageNames = null; // 全应用，作用域由本地代码过滤
            setServiceInfo(info);
        } catch (Throwable t) {
            store.diag("engine_error", "setServiceInfo: " + t.getClass().getSimpleName());
        }
        store.onServiceConnected();
        store.markConnected();
        lastHeartbeat = SystemClock.elapsedRealtime();
        resumeEngine();
        maybeKeepAlive();
        store.log("无障碍服务已连接 v3（跨窗口/会话轮询/点击回检）");
        store.diag("connected", "v3 已连接");
        store.diag("bind", "onServiceConnected");
    }

    /** 连接或重连后统一恢复：进程内标志、心跳、看门狗、前台保活 */
    private void resumeEngine() {
        RuleStore.setRuntimeAlive(true);
        store.onServiceResumed();
        store.heartbeat();
        lastHeartbeat = SystemClock.elapsedRealtime();
        running = true;
        if (h != null) {
            h.removeCallbacks(watchdog);
            h.postDelayed(watchdog, store.pollMs());
        }
    }

    /**
     * 关键修复：onUnbind 返回 true 时系统保留绑定，
     * 配置变更/短暂解绑后走的是 onRebind 而不是 onServiceConnected。
     * v2 没重写它，导致服务明明在收事件却被判定为「未连接」。
     */
    @Override
    protected void onRebind(Intent intent) {
        super.onRebind(intent);
        resumeEngine();
        store.log("无障碍服务已重连（onRebind）");
        store.diag("bind", "onRebind 已恢复");
    }

    private void maybeKeepAlive() {
        try {
            if (store.keepAlive()) {
                startForegroundService(new Intent(this, KeepAliveService.class));
            }
        } catch (Throwable t) {
            store.diag("keepalive", "启动失败：" + t.getClass().getSimpleName());
        }
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null || store == null) return;
        try { handle(event); }
        catch (Throwable t) { store.diag("engine_error", "event: " + t.getClass().getSimpleName()); }
    }

    private void handle(AccessibilityEvent event) {
        int type = event.getEventType();
        if (type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                && type != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) return;
        // 只要服务还收得到系统回调，就是「服务真的在跑」的最强证据
        RuleStore.noteRuntimeEvent();

        CharSequence p = event.getPackageName();
        String pkg = p == null ? "" : p.toString();
        CharSequence c = event.getClassName();
        String cls = c == null ? "" : c.toString();

        store.diagLong("last_event", System.currentTimeMillis());
        store.diag("last_pkg", pkg.length() > 0 ? pkg : "（空）");
        if (!store.enabled() || pkg.length() == 0 || !store.scopeAllows(pkg)) return;

        // 包名/窗口变化 → 新开屏会话
        if (session == null || !session.pkg.equals(pkg)
                || System.currentTimeMillis() - session.start > store.windowMs() + 2000L) {
            session = new Session();
            session.pkg = pkg;
            session.cls = cls;
            session.start = System.currentTimeMillis();
            pending = null;
            store.diag("last_session", pkg + " / " + shortCls(cls));
        } else if (cls.length() > 0) {
            session.cls = cls;
        }

        long now = SystemClock.elapsedRealtime();
        Long last = lastScan.get(pkg);
        if (last != null && now - last < SCAN_GAP_PER_PKG) return;
        lastScan.put(pkg, now);
        if (lastScan.size() > 40) lastScan.clear();

        store.refreshIfNeeded();
        scan(pkg, cls, event.getSource());
    }

    // ---------------- 扫描 ----------------

    private void scan(String pkg, String cls, AccessibilityNodeInfo eventSource) {
        List<Node> nodes = new ArrayList<Node>();
        int winCount = collectRoots(nodes, eventSource);
        if (session != null) session.scans++;
        store.diag("last_windows", String.valueOf(winCount));
        store.diag("last_nodes", String.valueOf(nodes.size()));
        if (nodes.isEmpty()) return;

        long now = SystemClock.elapsedRealtime();
        List<Rule> rules = store.rules();

        // 1) 窗口 Activity 类规则：不需要节点，先看（返回键兜底）
        if (store.backFallback()) {
            for (int i = 0; i < rules.size(); i++) {
                Rule r = rules.get(i);
                if (!effectiveEnable(r) || !Rule.MATCH_ACTIVITY.equals(r.match)) continue;
                if (!r.matchApp(pkg)) continue;
                if (now - r.lastFired < cool(r)) continue;
                if (cls.length() == 0 || !containsIgnoreCase(cls, r.pattern)) continue;
                String key = pkg + "|" + cls + "|" + r.id;
                if (session.fired.contains(key)) continue;
                if (fire(r, pkg, cls, null, M_BACK, key, "窗口 " + shortCls(cls))) return;
            }
        }

        // 2) 节点类规则：优先可点击节点命中，避免扫到无所谓的用户不可操作节点
        for (int ri = 0; ri < rules.size(); ri++) {
            Rule r = rules.get(ri);
            if (!effectiveEnable(r)) continue;
            if (Rule.MATCH_ACTIVITY.equals(r.match)) continue;
            if (!r.matchApp(pkg)) continue;
            if (!store.idEnabled() && (Rule.MATCH_ID_CONTAINS.equals(r.match)
                    || Rule.MATCH_ID_EQUALS.equals(r.match))) continue;
            if (now - r.lastFired < cool(r)) continue;
            for (int pass = 0; pass < 2; pass++) {
                for (int ni = 0; ni < nodes.size(); ni++) {
                    Node n = nodes.get(ni);
                    if (pass == 0 && !n.clickable) continue; // 先只考虑可点击节点
                    if (!nodeMatches(n, r)) continue;
                    String key = pkg + "|" + shortCls(cls) + "|" + r.id + "|" + n.id + "|" + n.text;
                    if (session.fired.contains(key)) continue;
                    int method = Rule.ACT_BACK.equals(r.action) ? M_BACK
                            : (Rule.ACT_XY.equals(r.action) ? M_GESTURE : M_NODE);
                    if (fire(r, pkg, cls, n, method, key,
                            n.text.length() > 0 ? n.text : (n.id.length() > 0 ? n.id : n.desc))) return;
                }
            }
        }
    }

    /** 返回使用的窗口数 */
    private int collectRoots(List<Node> out, AccessibilityNodeInfo eventSource) {
        int winCount = 0;
        Set<AccessibilityNodeInfo> roots = new HashSet<AccessibilityNodeInfo>();
        try {
            List<AccessibilityWindowInfo> wins = getWindows();
            if (wins != null) {
                for (int i = 0; i < wins.size(); i++) {
                    AccessibilityWindowInfo w = wins.get(i);
                    if (w == null) continue;
                    AccessibilityNodeInfo root = null;
                    try { root = w.getRoot(); } catch (Throwable ignored) {}
                    if (root == null) continue;
                    CharSequence rp = root.getPackageName();
                    String rps = rp == null ? "" : rp.toString();
                    if (SKIP_WINDOW_PKGS.contains(rps)) continue;
                    roots.add(root);
                    winCount++;
                }
            }
        } catch (Throwable t) {
            store.diag("engine_error", "getWindows: " + t.getClass().getSimpleName());
        }
        if (roots.isEmpty()) {
            try {
                AccessibilityNodeInfo root = getRootInActiveWindow();
                if (root != null) { roots.add(root); winCount = 1; }
            } catch (Throwable ignored) {}
        }
        if (eventSource != null) {
            try {
                CharSequence rp = eventSource.getPackageName();
                String rps = rp == null ? "" : rp.toString();
                if (!SKIP_WINDOW_PKGS.contains(rps)) roots.add(eventSource);
            } catch (Throwable ignored) {}
        }
        for (AccessibilityNodeInfo root : roots) collect(root, out, 0);
        return winCount;
    }

    private static class Node {
        AccessibilityNodeInfo info;
        String text = "", desc = "", id = "";
        boolean clickable;
        Rect bounds = new Rect();
    }

    private void collect(AccessibilityNodeInfo info, List<Node> out, int depth) {
        if (info == null || out.size() >= MAX_NODES || depth > MAX_DEPTH) return;
        try {
            Node n = new Node();
            n.info = info;
            CharSequence t = info.getText();
            if (t != null) n.text = t.toString().trim();
            CharSequence d = info.getContentDescription();
            if (d != null) n.desc = d.toString().trim();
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
                AccessibilityNodeInfo child = null;
                try { child = info.getChild(i); } catch (Throwable ignored) {}
                if (child != null) collect(child, out, depth + 1);
            }
        } catch (Throwable ignored) { /* 单个节点异常不影响整轮 */ }
    }

    // ---------------- 匹配 ----------------

    private boolean effectiveEnable(Rule r) {
        if (r.enable) return true;
        if (store.looseMode() && r.builtin && r.id.startsWith("w")) return true;
        return false;
    }

    private long cool(Rule r) { return Math.max(r.cooldown, store.cooldown()); }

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
            if (Rule.MATCH_TEXT_EQUALS.equals(m)) return n.text.equals(p);
            try { return Pattern.compile(p).matcher(n.text).find(); }
            catch (PatternSyntaxException e) { return false; }
        }
        if (Rule.MATCH_DESC_CONTAINS.equals(m)) return n.desc.length() > 0 && n.desc.contains(p);
        if (Rule.MATCH_ID_CONTAINS.equals(m)) return n.id.length() > 0 && containsIgnoreCase(n.id, p);
        if (Rule.MATCH_ID_EQUALS.equals(m)) return n.id.equalsIgnoreCase(p);
        return false;
    }

    // ---------------- 执行与回检 ----------------

    private boolean fire(Rule r, String pkg, String cls, Node n, int method, String key, String target) {
        boolean ok = perform(method, n);
        if (!ok) return false;
        r.lastFired = SystemClock.elapsedRealtime();
        if (session != null) session.fired.add(key);
        store.addTotal();
        String mn = methodName(method);
        store.log("命中 " + r.name + " → " + mn + " | " + pkg + " | " + shortCls(cls) + " | " + target);
        store.diag("last_hit", r.name + " / " + target);
        store.diag("last_method", mn);
        if (store.verifyClick() && n != null && method != M_BACK) {
            Pending pd = new Pending();
            pd.rule = r; pd.pkg = pkg; pd.cls = cls;
            pd.text = n.text; pd.id = n.id; pd.bounds = new Rect(n.bounds);
            pd.at = SystemClock.elapsedRealtime(); pd.lastMethod = method;
            pending = pd;
        }
        return true;
    }

    private boolean perform(int method, Node n) {
        try {
            if (method == M_BACK) return performGlobalAction(GLOBAL_ACTION_BACK);
            if (n == null) return false;
            if (method == M_GESTURE || method == M_ANCESTOR_GESTURE) {
                Rect r = method == M_ANCESTOR_GESTURE ? ancestorBounds(n) : n.bounds;
                if (r == null || r.width() <= 0 || r.height() <= 0) return false;
                return gestureClick(r);
            }
            // M_NODE：先自己点，再向上找可点击祖先
            if (n.info != null && n.info.isClickable()
                    && n.info.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true;
            AccessibilityNodeInfo cur = n.info;
            for (int i = 0; i < 6 && cur != null; i++) {
                AccessibilityNodeInfo parent = null;
                try { parent = cur.getParent(); } catch (Throwable ignored) {}
                if (parent == null) break;
                try {
                    if (parent.isClickable()
                            && parent.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true;
                } catch (Throwable ignored) {}
                cur = parent;
            }
            if (!store.xyFallback()) return false;
            return gestureClick(n.bounds);
        } catch (Throwable ignored) { return false; }
    }

    private Rect ancestorBounds(Node n) {
        try {
            AccessibilityNodeInfo cur = n.info;
            for (int i = 0; i < 6 && cur != null; i++) {
                AccessibilityNodeInfo parent = cur.getParent();
                if (parent == null) break;
                if (parent.isClickable()) {
                    Rect r = new Rect(); parent.getBoundsInScreen(r);
                    if (r.width() > 0 && r.height() > 0) return r;
                }
                cur = parent;
            }
        } catch (Throwable ignored) {}
        return n.bounds;
    }

    private boolean gestureClick(final Rect r) {
        if (r == null || r.width() <= 0 || r.height() <= 0) return false;
        final int x = r.centerX(), y = r.centerY();
        try {
            Path path = new Path();
            path.moveTo(x, y);
            GestureDescription.StrokeDescription stroke =
                    new GestureDescription.StrokeDescription(path, 0L, 60L);
            GestureDescription.Builder b = new GestureDescription.Builder();
            b.addStroke(stroke);
            dispatchGesture(b.build(), null, null);
            store.diag("last_tap", x + "," + y);
            return true;
        } catch (Throwable t) {
            store.diag("engine_error", "dispatchGesture: " + t.getClass().getSimpleName());
            return false;
        }
    }

    /** 点击 700ms 后回检：目标还在 → 换一种点击方式重试，最多 2 次 */
    private void verify() {
        Pending pd = pending;
        pending = null;
        if (pd == null || session == null || !session.pkg.equals(pd.pkg)) return;
        if (!store.enabled() || !store.scopeAllows(pd.pkg)) return;
        List<Node> nodes = new ArrayList<Node>();
        collectRoots(nodes, null);
        boolean stillThere = false;
        Node target = null;
        for (int i = 0; i < nodes.size(); i++) {
            Node n = nodes.get(i);
            // 用「同一段文字 / 同一个控件 ID」回检，比重新跑规则更稳
            boolean same = (pd.text.length() > 0 && pd.text.equals(n.text))
                    || (pd.id.length() > 0 && pd.id.equalsIgnoreCase(n.id));
            if (same) { stillThere = true; target = n; break; }
        }
        if (!stillThere) { store.diag("last_verify", "已生效"); return; }
        if (pd.attempt >= MAX_RETRY) { store.diag("last_verify", "重试 " + MAX_RETRY + " 次仍存在"); return; }
        int next = pd.lastMethod == M_NODE ? M_GESTURE : M_ANCESTOR_GESTURE;
        if (!store.xyFallback() && next != M_NODE) return;
        boolean ok = perform(next, target);
        pd.attempt++;
        pd.lastMethod = next;
        pd.at = SystemClock.elapsedRealtime();
        pending = ok ? pd : null;
        store.diag("last_verify", "未生效 → 改用 " + methodName(next) + " 第 " + pd.attempt + " 次重试");
        store.log("回检未生效 → " + methodName(next) + " 重试 " + pd.attempt);
    }

    private static String methodName(int m) {
        if (m == M_GESTURE) return "坐标手势";
        if (m == M_ANCESTOR_GESTURE) return "祖先坐标手势";
        if (m == M_BACK) return "返回键";
        return "节点点击";
    }

    private static String shortCls(String s) {
        if (s == null) return "";
        int i = s.lastIndexOf('.');
        return i >= 0 ? s.substring(i + 1) : s;
    }

    @Override
    public void onInterrupt() { if (store != null) store.log("无障碍服务被中断"); }

    @Override
    public boolean onUnbind(Intent intent) {
        // 返回 true：配置变更时保持绑定，系统会在环境恢复后走 onRebind。
        // 这里绝不能清 acc_connected / setRuntimeAlive(false)，
        // 否则服务仍在收事件却被状态卡显示「没有」——正是 v3 要修的问题。
        running = false;
        if (h != null) h.removeCallbacks(watchdog);
        if (store != null) {
            store.log("无障碍服务暂时解绑（保留绑定，等待 onRebind）");
            store.diag("bind", "onUnbind（保留绑定）");
        }
        return true;
    }

    @Override
    public void onDestroy() {
        running = false;
        if (h != null) h.removeCallbacks(watchdog);
        if (store != null) {
            store.log("无障碍服务已销毁");
            store.onServiceDisconnected();
            store.diag("bind", "onDestroy");
        }
        super.onDestroy();
    }
}
