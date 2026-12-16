package com.lyu323.skipad;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.Settings;

/**
 * 最低优先级的前台服务：让整个进程在国产 ROM 上不被冻结。
 * 不写心跳（心跳由无障碍服务自己写，才能真实反映服务是否在运行）。
 * 不联网、不采集数据，仅在本机检查状态并给出一条本地提醒。
 */
public class KeepAliveService extends Service {

    public static final String CHANNEL_ID = "skipad_keepalive";
    public static final String CHANNEL_WARN = "skipad_warn";
    private static final int ID_MAIN = 1;
    private static final int ID_WARN = 2;

    private Handler h;
    private RuleStore st;
    private boolean warned = false;

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            try {
                if (!st.keepAlive()) { stopSelf(); return; }
                boolean alive = st.serviceAlive();
                boolean sw = st.systemSwitchOn();
                if (!alive && sw && !warned) {
                    warned = true;
                    notifyWarn();
                } else if (alive && warned) {
                    warned = false;
                    ((NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE)).cancel(ID_WARN);
                }
            } catch (Exception ignored) {}
            h.postDelayed(this, 20000L);
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        st = RuleStore.get(this);
        h = new Handler(Looper.getMainLooper());
        makeChannels();
        startForeground(ID_MAIN, mainNotification());
        h.post(tick);
        st.diag("keepalive", "前台服务已启动");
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
        try {
            PendingIntent pi = PendingIntent.getActivity(this, 1,
                    new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS),
                    PendingIntent.FLAG_IMMUTABLE);
            Notification n = new Notification.Builder(this, CHANNEL_WARN)
                    .setSmallIcon(android.R.drawable.ic_dialog_alert)
                    .setContentTitle("本地跳过服务已断开")
                    .setContentText("系统开关仍开启但服务未连接，点此重新开启")
                    .setContentIntent(pi)
                    .setAutoCancel(true)
                    .build();
            ((NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE)).notify(ID_WARN, n);
            st.diag("keepalive", "检测到服务断开，已发提醒");
        } catch (Exception ignored) {}
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        if (h != null) h.removeCallbacks(tick);
        st.diag("keepalive", "前台服务已停止");
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent i) { return null; }
}
