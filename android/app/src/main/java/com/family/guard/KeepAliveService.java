package com.family.guard;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;

/** خدمة أمامية دائمة: تمنع تجميد العملية في الخلفية حتى يصل أمر القفل وينفذ دون فتح التطبيق. */
public class KeepAliveService extends Service {
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable heartbeat = new Runnable() {
        @Override public void run() {
            Store.get(KeepAliveService.this).edit()
                    .putLong("keepAliveAt", System.currentTimeMillis()).apply();
            GuardService.poke();
            handler.postDelayed(this, 30000);
        }
    };

    static void start(Context c) {
        try {
            Intent i = new Intent(c, KeepAliveService.class);
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
            else c.startService(i);
        } catch (Exception e) {
            Store.get(c).edit().putString("lastError", "keepAlive: " + e.getClass().getSimpleName()).apply();
        }
        scheduleWatchdog(c);
    }

    static void scheduleWatchdog(Context c) {
        try {
            AlarmManager a = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
            if (a == null) return;
            Intent i = new Intent(c, BootReceiver.class).setAction("com.family.guard.WATCHDOG");
            PendingIntent p = PendingIntent.getBroadcast(c, 7, i,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            a.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP,
                    SystemClock.elapsedRealtime() + 15 * 60000L, p);
        } catch (Exception ignored) { }
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26 && nm != null) {
            NotificationChannel ch = new NotificationChannel("guard", "حارس العائلة",
                    NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
        Intent open = new Intent(this, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, "guard") : new Notification.Builder(this);
        Notification n = b.setContentTitle("حارس العائلة يعمل 🛡️")
                .setContentText("الحماية شغالة في الخلفية")
                .setSmallIcon(android.R.drawable.ic_lock_lock)
                .setContentIntent(pi).setOngoing(true).build();
        try {
            if (Build.VERSION.SDK_INT >= 34)
                startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            else startForeground(1, n);
        } catch (Exception e) {
            Store.get(this).edit().putString("lastError", "foreground: " + e.getClass().getSimpleName()).apply();
        }
        handler.removeCallbacks(heartbeat);
        handler.post(heartbeat);
        scheduleWatchdog(this);
        return START_STICKY;
    }

    @Override public void onDestroy() {
        handler.removeCallbacks(heartbeat);
        scheduleWatchdog(this);
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
