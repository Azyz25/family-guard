package com.family.guard;

import android.accessibilityservice.AccessibilityService;
import android.app.admin.DevicePolicyManager;
import android.content.ComponentName;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.telecom.TelecomManager;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.widget.Button;
import android.widget.GridLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class GuardService extends AccessibilityService {
    private static GuardService instance;
    static void poke() { GuardService g = instance; if (g != null) g.handler.post(() -> { g.sync(); g.enforce(); }); }
    private final Handler handler = new Handler(Looper.getMainLooper());
    private ExecutorService net;
    private volatile boolean syncing;
    private String current = "";
    private View overlay;
    private TextView reasonView;
    private long lastTick, lastSync, lastStatus, lastApps;
    private boolean wasLocked;
    private String appsBase = "";
    private long lastLockAttempt, lastBlockAttempt, lastBlockToast;

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            try {
                countUsage();
                refreshCurrent();
                long now = SystemClock.elapsedRealtime();
                if (now - lastSync > 4000 && !syncing) {
                    lastSync = now;
                    sync();
                }
                enforce();
            } catch (Exception e) {
                recordError("tick", e);
            } finally {
                handler.removeCallbacks(this);
                handler.postDelayed(this, 1000);
            }
        }
    };

    @Override protected void onServiceConnected() {
        instance = this;
        KeepAliveService.start(this);
        if (net == null || net.isShutdown()) net = Executors.newSingleThreadExecutor();
        lastTick = SystemClock.elapsedRealtime();
        handler.removeCallbacks(tick);
        handler.post(tick);
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent e) {
        try {
            if (e.getEventType() != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return;
            if (e.getPackageName() == null) return;
            String pkg = e.getPackageName().toString();
            String cls = e.getClassName() == null ? "" : e.getClassName().toString();
            // شريط النظام والنوافذ المنبثقة الصغيرة ما تغيّر التطبيق الحالي
            if (pkg.equals("com.android.systemui")) return;
            if (pkg.equals(getPackageName()) && !cls.endsWith("MainActivity")) return;
            current = pkg;
            enforce();
        } catch (Exception ex) {
            recordError("event", ex);
        }
    }

    /** قراءة دورية للنافذة النشطة، حتى لو فاتنا حدث فتح التطبيق. */
    private void refreshCurrent() {
        try {
            android.view.accessibility.AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root == null || root.getPackageName() == null) return;
            String pkg = root.getPackageName().toString();
            root.recycle();
            if (pkg.equals("com.android.systemui")) return;
            // طبقة القفل تابعة لنا؛ لا نعتبرها تطبيقاً حالياً ولا نمسح ما تحتها
            if (pkg.equals(getPackageName()) && overlay != null) return;
            current = pkg;
        } catch (Exception e) {
            recordError("window", e);
        }
    }

    private void recordError(String where, Exception e) {
        try {
            String msg = where + ": " + e.getClass().getSimpleName()
                    + (e.getMessage() == null ? "" : " " + e.getMessage());
            if (msg.length() > 160) msg = msg.substring(0, 160);
            Store.get(this).edit().putString("lastError", msg)
                    .putLong("lastErrorAt", System.currentTimeMillis()).apply();
        } catch (Exception ignored) { }
    }

    @Override public void onInterrupt() { }

    @Override public boolean onUnbind(Intent intent) {
        if (instance == this) instance = null;
        handler.removeCallbacks(tick);
        hideOverlay();
        if (net != null) net.shutdown();
        return false;
    }

    // ---------- القرار ----------

    private JSONObject config() {
        try {
            return new JSONObject(Store.get(this).getString("config", "{}"));
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    /** سبب قفل الجهاز بالكامل، أو null إذا مفتوح. */
    private String lockReason(JSONObject c) {
        if (c.optBoolean("locked")) return "ولي الأمر قفل الجهاز";
        int limit = c.optInt("limitMin", 0);
        if (limit > 0 && usedSeconds() >= limit * 60L) return "انتهى وقت الاستخدام اليومي";
        int from = minutes(c.optString("bedStart")), to = minutes(c.optString("bedEnd"));
        if (from >= 0 && to >= 0 && from != to) {
            Calendar n = Calendar.getInstance();
            int m = n.get(Calendar.HOUR_OF_DAY) * 60 + n.get(Calendar.MINUTE);
            boolean inside = from < to ? (m >= from && m < to) : (m >= from || m < to);
            if (inside) return "وقت النوم";
        }
        return null;
    }

    private static int minutes(String hhmm) {
        if (hhmm == null || !hhmm.matches("\\d{1,2}:\\d{2}")) return -1;
        String[] p = hhmm.split(":");
        return Integer.parseInt(p[0]) * 60 + Integer.parseInt(p[1]);
    }

    private boolean isPhone(String pkg) {
        TelecomManager t = (TelecomManager) getSystemService(TELECOM_SERVICE);
        String dialer = t == null ? null : t.getDefaultDialerPackage();
        return pkg.equals(dialer) || pkg.equals("com.android.phone") || pkg.equals("com.android.server.telecom")
                || pkg.equals("com.android.incallui") || pkg.equals("com.samsung.android.incallui")
                || pkg.equals("com.android.emergency");
    }

    private boolean isBlocked(JSONObject c, String pkg) {
        if (pkg.equals(getPackageName()) || isPhone(pkg)) return false;
        if (c.optBoolean("blockSettings") && (pkg.equals("com.android.settings")
                || pkg.endsWith("packageinstaller"))) return true;
        JSONArray a = c.optJSONArray("blocked");
        if (a == null) return false;
        for (int i = 0; i < a.length(); i++) if (pkg.equals(a.optString(i))) return true;
        return false;
    }

    private void enforce() {
        if (Store.paused(this)) {
            hideOverlay();
            wasLocked = false;
            return;
        }
        JSONObject c = config();
        String reason = lockReason(c);
        if (reason != null) {
            long now = SystemClock.elapsedRealtime();
            // إعادة محاولة دورية: لو فشل أول قفل أو فُعّل مدير الجهاز بعده
            if (!wasLocked || now - lastLockAttempt > 30000) {
                lastLockAttempt = now;
                turnScreenOff();
            }
            wasLocked = true;
            if (isPhone(current)) hideOverlay();
            else showOverlay(reason);
            return;
        }
        wasLocked = false;
        hideOverlay();
        if (!current.isEmpty() && isBlocked(c, current)) {
            long now = SystemClock.elapsedRealtime();
            if (now - lastBlockAttempt < 1000) return;
            lastBlockAttempt = now;
            // لا نمسح current قبل التأكد من مغادرة التطبيق؛ tick يعيد المحاولة
            boolean went = performGlobalAction(GLOBAL_ACTION_HOME);
            if (!went) performGlobalAction(GLOBAL_ACTION_BACK);
            if (now - lastBlockToast > 5000) {
                lastBlockToast = now;
                Toast.makeText(this, "هذا التطبيق مقفل من ولي الأمر", Toast.LENGTH_SHORT).show();
            }
        }
    }

    private void turnScreenOff() {
        try {
            DevicePolicyManager d = (DevicePolicyManager) getSystemService(DEVICE_POLICY_SERVICE);
            if (d != null && d.isAdminActive(new ComponentName(this, AdminReceiver.class))) d.lockNow();
        } catch (Exception e) {
            recordError("lockNow", e);
        }
    }

    // ---------- شاشة القفل ----------

    private void showOverlay(String reason) {
        if (overlay != null) {
            reasonView.setText(reason);
            return;
        }
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER);
        root.setBackgroundColor(Color.rgb(15, 23, 42));
        root.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);

        root.addView(label("🔒", 56));
        root.addView(label("الجهاز مقفل", 28));
        reasonView = label(reason, 18);
        root.addView(reasonView);

        final StringBuilder pin = new StringBuilder();
        final TextView dots = label("رمز ولي الأمر", 16);
        root.addView(dots);

        GridLayout pad = new GridLayout(this);
        pad.setColumnCount(3);
        pad.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        for (String k : new String[]{"1", "2", "3", "4", "5", "6", "7", "8", "9", "⌫", "0", "✓"}) {
            Button b = new Button(this);
            b.setText(k);
            b.setTextSize(20);
            b.setOnClickListener(v -> {
                if (k.equals("⌫")) {
                    if (pin.length() > 0) pin.deleteCharAt(pin.length() - 1);
                } else if (k.equals("✓")) {
                    if (tryPin(pin.toString())) return;
                    pin.setLength(0);
                    reasonView.setText("رمز خاطئ");
                } else if (pin.length() < 8) {
                    pin.append(k);
                }
                dots.setText(pin.length() == 0 ? "رمز ولي الأمر" : "••••••••".substring(0, pin.length()));
            });
            pad.addView(b);
        }
        LinearLayout.LayoutParams wrap = new LinearLayout.LayoutParams(-2, -2);
        root.addView(pad, wrap);

        Button call = new Button(this);
        call.setText("اتصال طوارئ 911");
        call.setOnClickListener(v -> {
            Intent i = new Intent(Intent.ACTION_DIAL, Uri.parse("tel:911")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            try {
                startActivity(i);
                TelecomManager t = (TelecomManager) getSystemService(TELECOM_SERVICE);
                String dialer = t.getDefaultDialerPackage();
                if (dialer != null) current = dialer;
                hideOverlay();
            } catch (Exception ignored) { }
        });
        root.addView(call, new LinearLayout.LayoutParams(-2, -2));

        WindowManager.LayoutParams p = new WindowManager.LayoutParams(-1, -1,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN, PixelFormat.OPAQUE);
        if (Build.VERSION.SDK_INT >= 28) p.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        try {
            ((WindowManager) getSystemService(WINDOW_SERVICE)).addView(root, p);
            overlay = root;
        } catch (Exception e) {
            overlay = null;
            recordError("overlay", e);
        }
    }

    private long failUntil;
    private int fails;

    private boolean tryPin(String pin) {
        if (SystemClock.elapsedRealtime() < failUntil) return false;
        if (Store.checkPin(this, pin)) {
            fails = 0;
            Store.pause(this, 15);
            hideOverlay();
            return true;
        }
        if (++fails >= 5) {
            fails = 0;
            failUntil = SystemClock.elapsedRealtime() + 60000;
        }
        return false;
    }

    private TextView label(String text, int size) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(size);
        t.setTextColor(Color.WHITE);
        t.setGravity(Gravity.CENTER);
        t.setPadding(24, 8, 24, 8);
        return t;
    }

    private void hideOverlay() {
        if (overlay == null) return;
        View v = overlay;
        overlay = null;
        try {
            ((WindowManager) getSystemService(WINDOW_SERVICE)).removeView(v);
        } catch (Exception e) {
            recordError("overlayHide", e);
        }
    }

    // ---------- وقت الاستخدام ----------

    private static String today() { return new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date()); }

    private long usedSeconds() {
        SharedPreferences s = Store.get(this);
        return today().equals(s.getString("day", "")) ? s.getLong("used", 0) : 0;
    }

    private void countUsage() {
        long now = SystemClock.elapsedRealtime();
        long sec = (now - lastTick) / 1000;
        if (sec < 1) return;
        lastTick += sec * 1000;
        PowerManager p = (PowerManager) getSystemService(POWER_SERVICE);
        if (!p.isInteractive() || overlay != null || sec > 10) return;
        Store.get(this).edit().putLong("used", usedSeconds() + sec).putString("day", today()).apply();
    }

    // ---------- المزامنة ----------

    private void sync() {
        final String base = Store.get(this).getString("base", "");
        if (base.isEmpty() || syncing) return;
        if (net == null || net.isShutdown()) net = Executors.newSingleThreadExecutor();
        syncing = true;
        final long now = SystemClock.elapsedRealtime();
        final boolean sendStatus = lastStatus == 0 || now - lastStatus > 20000;
        final boolean sendApps = lastApps == 0 || !base.equals(appsBase) || now - lastApps > 3600000;
        final long used = usedSeconds() / 60;
        final boolean locked = overlay != null;
        try {
        net.execute(() -> {
            Exception failure = null;
            try {
                String body = http("GET", base + "/config.json", null);
                String value = body.trim().equals("null") ? "{}" : new JSONObject(body).toString();
                // لو تغيّر الربط أثناء الطلب نتجاهل النتيجة
                if (base.equals(Store.get(this).getString("base", "")))
                    Store.get(this).edit().putString("config", value).apply();
                Store.get(this).edit().putLong("lastOk", System.currentTimeMillis())
                        .remove("lastError").apply();
                handler.post(this::enforce);
            } catch (Exception e) {
                // بدون إنترنت: تبقى آخر إعدادات محفوظة شغالة، لكن نسجل السبب للتشخيص
                failure = e;
                recordError("sync", e);
            }
            try {
                if (sendStatus) {
                    DevicePolicyManager d = (DevicePolicyManager) getSystemService(DEVICE_POLICY_SERVICE);
                    PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
                    JSONObject s = new JSONObject();
                    s.put("device", Build.MANUFACTURER + " " + Build.MODEL);
                    s.put("usedMin", used);
                    s.put("locked", locked);
                    s.put("service", true);
                    s.put("keepAlive", System.currentTimeMillis() - Store.get(this).getLong("keepAliveAt", 0) < 90000);
                    s.put("version", "1.2");
                    s.put("admin", d != null && d.isAdminActive(new ComponentName(this, AdminReceiver.class)));
                    s.put("paused", Store.paused(this));
                    s.put("pauseRemainingSec", Store.pauseRemainingMs(this) / 1000);
                    s.put("batteryExempt", pm != null && pm.isIgnoringBatteryOptimizations(getPackageName()));
                    s.put("currentApp", current);
                    String err = Store.get(this).getString("lastError", "");
                    if (!err.isEmpty()) s.put("lastError", err);
                    s.put("lastSeen", new JSONObject().put(".sv", "timestamp"));
                    http("PUT", base + "/status.json", s.toString());
                    lastStatus = now;
                }
                if (failure == null && sendApps) {
                    http("PUT", base + "/apps.json", installedApps().toString());
                    lastApps = now;
                    appsBase = base;
                }
            } catch (Exception e) {
                recordError("status", e);
            } finally {
                syncing = false;
            }
        });
        } catch (Exception e) {
            syncing = false;
            recordError("syncStart", e);
        }
    }

    private JSONArray installedApps() throws Exception {
        PackageManager pm = getPackageManager();
        List<ResolveInfo> list = pm.queryIntentActivities(
                new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0);
        Set<String> seen = new HashSet<>();
        JSONArray out = new JSONArray();
        for (ResolveInfo r : list) {
            String pkg = r.activityInfo.packageName;
            if (pkg.equals(getPackageName()) || isPhone(pkg) || !seen.add(pkg)) continue;
            out.put(new JSONObject().put("p", pkg).put("n", r.loadLabel(pm).toString()));
        }
        return out;
    }

    private static String http(String method, String url, String body) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(5000);
        c.setReadTimeout(5000);
        c.setRequestMethod(method);
        try {
            if (body != null) {
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                try (OutputStream o = c.getOutputStream()) {
                    o.write(body.getBytes("UTF-8"));
                }
            }
            if (c.getResponseCode() != 200) throw new IllegalStateException("HTTP " + c.getResponseCode());
            try (InputStream in = c.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
                return out.toString("UTF-8");
            }
        } finally {
            c.disconnect();
        }
    }
}
