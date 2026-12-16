package com.lyu323.skipad;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.Settings;
import android.view.accessibility.AccessibilityManager;

/**
 * 最低优先级的前台服务 + 连接守护（纯本地、不联网）。
 * v3 增强：
 *  - 监听系统无障碍状态变化、亮屏/解锁，状态一变立即复查，不等 20 秒轮询
 *  - 用 RuleStore 的多证据判定，不再出现「服务明明在跑却提示断开」
 *  - 未授予通知权限时改为写诊断项，避免提醒发不出去还以为没检查
 *  - 检测到「开关开着但服务没连」时发一条本地提醒，点直达无障碍设置
 */
public class KeepAliveService extends Service {

    public static final String CHANNEL_ID = "skipad_keepalive";
    public static final String CHANNEL_WARN = "skipad_warn";
    private static final int ID_MAIN = 1;
    private static final int ID_WARN = 2;

    private Handler h;
    private RuleStore st;
    private boolean warned = false;
    private boolean registered = false;

    private final AccessibilityManager.AccessibilityStateChangeListener a11yListener =
            new AccessibilityManager.AccessibilityStateChangeListener() {
                @Override public void onAccessibilityStateChanged(boolean enabled) {
                    checkNow("系统无障碍状态变化");
                }
            };

    private final BroadcastReceiver screenReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            checkNow("亮屏/解锁");
        }
    };

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            try {
                if (!st.keepAlive()) { stopSelf(); return; }
                checkNow("定时检查");
            } catch (Throwable ignored) {}
            h.postDelayed(this, 20000L);
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        st = RuleStore.get(this);
        h = new Handler(Looper.getMainLooper());
        makeChannels();
        try { startForeground(ID_MAIN, mainNotification()); }
        catch (Throwable t) { st.diag("keepalive", "前台通知启动失败：" + t.getClass().getSimpleName()); }
        registerListeners();
        h.post(tick);
        checkNow("守护启动");
        st.diag("keepalive", "前台服务与连接守护已启动");
    }

    private void registerListeners() {
        try {
            AccessibilityManager am = (AccessibilityManager) getSystemService(Context.ACCESSIBILITY_SERVICE);
            if (am != null) {
                if (Build.VERSION.SDK_INT >= 33) {
                    am.addAccessibilityServicesStateChangeListener(
                            java.util.concurrent.Executors.newSingleThreadExecutor(),
                            new AccessibilityManager.AccessibilityServicesStateChangeListener() {
                                @Override
                                public void onAccessibilityServicesStateChanged(AccessibilityManager m) {
                                    h.post(new Runnable() {
                                        @Override public void run() { checkNow("系统服务列表变化"); }
                                    });
                                }
                            });
                } else {
                    am.addAccessibilityStateChangeListener(a11yListener);
                }
            }
            IntentFilter f = new IntentFilter();
            f.addAction(Intent.ACTION_SCREEN_ON);
            f.addAction(Intent.ACTION_USER_PRESENT);
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(screenReceiver, f, Context.RECEIVER_NOT_EXPORTED);
            } else {
                registerReceiver(screenReceiver, f);
            }
            registered = true;
        } catch (Throwable t) {
            st.diag("keepalive", "监听注册部分失败：" + t.getClass().getSimpleName());
        }
    }

    private void checkNow(String why) {
        try {
            boolean alive = st.serviceAlive();
            boolean sw = st.systemSwitchOn();
            st.diag("guard", why + " → " + (alive ? "服务运行中" : "服务未运行")
                    + " / 开关" + (sw ? "开" : "关"));
            if (!alive && sw && !warned) {
                warned = true;
                notifyWarn();
            } else if (alive && warned) {
                warned = false;
                cancelWarn();
            }
        } catch (Throwable t) {
            st.diag("guard", "检查异常：" + t.getClass().getSimpleName());
        }
    }

    private void makeChannels() {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        NotificationChannel c = new NotificationChannel(CHANNEL_ID, "本地跳过 · 后台保活",
                NotificationManager.IMPORTANCE_MIN);
        c.setDescription("保持本地跳过服务的进程不被系统冻结，不会联网");
        c.setShowBadge(false);
        nm.createNotificationChannel(c);
        NotificationChannel w = new NotificationChannel(CHANNEL_WARN, "服务断开提醒",
                NotificationManager.IMPORTANCE_LOW);
        w.setDescription("无障碍服务被系统回收时提醒一次");
        nm.createNotificationChannel(w);
    }

    private boolean notificationsAllowed() {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return false;
            if (!nm.areNotificationsEnabled()) return false;
            if (Build.VERSION.SDK_INT >= 33) {
                return checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                        == android.content.pm.PackageManager.PERMISSION_GRANTED;
            }
            return true;
        } catch (Throwable ignored) { return false; }
    }

    private Notification mainNotification() {
        PendingIntent pi = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_menu_view)
                .setContentTitle("本地跳过正在后台运行")
                .setContentText("纯本地规则，无联网权限 · 点击打开设置")
                .setContentIntent(pi)
                .setOngoing(true)
                .setCategory(Notification.CATEGORY_SERVICE)
                .build();
    }

    private void notifyWarn() {
        if (!notificationsAllowed()) {
            st.diag("keepalive", "服务断开但通知权限未授予，无法提醒（可在应用信息里开启通知）");
            return;
        }
        try {
            PendingIntent pi = PendingIntent.getActivity(this, 1,
                    new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS),
                    PendingIntent.FLAG_IMMUTABLE);
            Notification n = new Notification.Builder(this, CHANNEL_WARN)
                    .setSmallIcon(android.R.drawable.ic_dialog_alert)
                    .setContentTitle("本地跳过服务已断开")
                    .setContentText("系统开关仍开启但服务没连上，点此把开关关掉再打开一次")
                    .setContentIntent(pi)
                    .setAutoCancel(true)
                    .build();
            ((NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE)).notify(ID_WARN, n);
            st.diag("keepalive", "检测到服务断开，已发提醒");
        } catch (Throwable t) {
            st.diag("keepalive", "提醒发送失败：" + t.getClass().getSimpleName());
        }
    }

    private void cancelWarn() {
        try {
            ((NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE)).cancel(ID_WARN);
            st.diag("keepalive", "服务已恢复，撤销提醒");
        } catch (Throwable ignored) {}
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (st == null) st = RuleStore.get(this);
        checkNow("前台服务启动");
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        if (h != null) h.removeCallbacks(tick);
        if (registered) {
            try { unregisterReceiver(screenReceiver); } catch (Throwable ignored) {}
        }
        if (st != null) st.diag("keepalive", "前台服务与守护已停止");
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent i) { return null; }
}
