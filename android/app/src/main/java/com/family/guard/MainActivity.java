package com.family.guard;

import android.app.Activity;
import android.app.admin.DevicePolicyManager;
import android.content.ComponentName;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.InputType;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.text.DateFormat;
import java.util.Date;

public class MainActivity extends Activity {
    private LinearLayout box;
    private boolean unlocked;
    private boolean leavingForSetup;
    private TextView pauseView;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable pauseTick = new Runnable() {
        @Override public void run() {
            if (pauseView != null) {
                long sec = Store.pauseRemainingMs(MainActivity.this) / 1000;
                pauseView.setText(sec > 0
                        ? "⏸️ القيود متوقفة مؤقتاً، ترجع بعد " + (sec / 60) + ":" + String.format("%02d", sec % 60)
                        : "✅ القيود شغالة الآن");
            }
            handler.postDelayed(this, 1000);
        }
    };

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        KeepAliveService.start(this);
        if (android.os.Build.VERSION.SDK_INT >= 33)
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 1);
        box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(48, 48, 48, 48);
        box.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        ScrollView s = new ScrollView(this);
        s.setFitsSystemWindows(true);
        s.addView(box);
        setContentView(s);
    }

    @Override protected void onResume() {
        super.onResume();
        // الرجوع من شاشات الإعداد يلغي الإيقاف المؤقت فوراً
        if (leavingForSetup) Store.pause(this, 0);
        leavingForSetup = false;
        render();
        handler.removeCallbacks(pauseTick);
        handler.post(pauseTick);
    }

    @Override protected void onPause() {
        handler.removeCallbacks(pauseTick);
        super.onPause();
    }

    @Override protected void onStop() {
        super.onStop();
        // لما نطلع من التطبيق نطلب الرمز مرة ثانية
        if (!leavingForSetup) unlocked = false;
    }

    private void render() {
        box.removeAllViews();
        boolean hasPin = !Store.get(this).getString("pin", "").isEmpty();
        if (!hasPin) createPin();
        else if (!unlocked) askPin();
        else dashboard();
    }

    private void createPin() {
        text("إعداد ولي الأمر", 24);
        text("اختر رمزاً من 4 إلى 8 أرقام. لا تعطيه لطفلك.", 16);
        EditText a = pinField("الرمز"), b = pinField("أعد كتابة الرمز");
        button("حفظ", () -> {
            String p = a.getText().toString();
            if (p.length() < 4 || !p.equals(b.getText().toString())) {
                toast("الرمز قصير أو غير متطابق");
                return;
            }
            Store.get(this).edit().putString("pin", Store.hash(p)).apply();
            unlocked = true;
            render();
        });
    }

    private void askPin() {
        text("هذا الجهاز تحت الرقابة الأبوية 🛡️", 20);
        text("الإعدادات لولي الأمر فقط.", 16);
        EditText a = pinField("رمز ولي الأمر");
        button("دخول", () -> {
            if (Store.checkPin(this, a.getText().toString())) {
                unlocked = true;
                render();
            } else {
                a.setText("");
                a.setEnabled(false);
                a.postDelayed(() -> a.setEnabled(true), 3000);
                toast("رمز خاطئ");
            }
        });
    }

    private void dashboard() {
        DevicePolicyManager dpm = (DevicePolicyManager) getSystemService(DEVICE_POLICY_SERVICE);
        ComponentName admin = new ComponentName(this, AdminReceiver.class);
        String enabled = Settings.Secure.getString(getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        boolean service = enabled != null && enabled.contains(getPackageName() + "/");
        boolean paired = !Store.get(this).getString("base", "").isEmpty();
        long ok = Store.get(this).getLong("lastOk", 0);
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        boolean battery = pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
        String lastError = Store.get(this).getString("lastError", "");

        text("حارس العائلة", 24);
        text((paired ? "✅" : "❌") + " الربط مع ولي الأمر", 16);
        text((service ? "✅" : "❌") + " خدمة الحماية (إمكانية الوصول)", 16);
        text((dpm.isAdminActive(admin) ? "✅" : "❌") + " مدير الجهاز (قفل الشاشة ومنع الحذف)", 16);
        text((battery ? "✅" : "❌") + " استثناء توفير البطارية", 16);
        text(ok == 0 ? "لم تتم أي مزامنة بعد" : "آخر مزامنة: " + DateFormat.getDateTimeInstance().format(new Date(ok)), 14);
        if (!lastError.isEmpty()) text("آخر خطأ: " + lastError, 13);
        pauseView = new TextView(this);
        pauseView.setTextSize(16);
        pauseView.setPadding(0, 12, 0, 12);
        box.addView(pauseView);

        text("1) رابط Firebase ثابت جاهز ومحفوظ، لا تعيد كتابته مع التحديث:", 16);
        EditText code = new EditText(this);
        code.setHint("رابط Firebase جاهز، الصق الكود بعده");
        code.setText(Store.pairingText(this));
        code.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        code.setTextDirection(View.TEXT_DIRECTION_LTR);
        box.addView(code);
        button("ربط الجهاز", () -> {
            if (Store.savePairing(this, code.getText().toString())) {
                KeepAliveService.start(this);
                toast("تم الحفظ، والبيانات محفوظة عبر التحديثات");
                render();
            } else toast("رمز الربط غير صحيح");
        });

        button("2) تفعيل خدمة الحماية", () -> {
            Store.pause(this, 5);
            leavingForSetup = true;
            startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
        });
        button("3) تفعيل مدير الجهاز", () -> {
            Store.pause(this, 5);
            leavingForSetup = true;
            startActivity(new Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN)
                    .putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, admin)
                    .putExtra(DevicePolicyManager.EXTRA_ADD_EXPLANATION, "لقفل الشاشة من ولي الأمر ومنع حذف التطبيق"));
        });
        button("4) استثناء التطبيق من توفير البطارية", () -> {
            if (battery) { toast("مستثنى أصلاً"); return; }
            Store.pause(this, 5);
            leavingForSetup = true;
            try {
                startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        android.net.Uri.parse("package:" + getPackageName())));
            } catch (Exception e) {
                startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
            }
        });
        text("إذا كان التفعيل رمادياً (أندرويد 13+): معلومات التطبيق ← ⋮ ← السماح بالإعدادات المحظورة، ثم ارجع هنا وفعّل خدمة الحماية.", 13);
        button("معلومات التطبيق", () -> {
            Store.pause(this, 5);
            leavingForSetup = true;
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    android.net.Uri.parse("package:" + getPackageName())));
        });

        button("إيقاف القيود 15 دقيقة", () -> {
            Store.pause(this, 15);
            toast("القيود متوقفة 15 دقيقة");
            render();
        });
        button("إرجاع القيود الآن", () -> {
            Store.pause(this, 0);
            toast("رجعت القيود");
            render();
        });
        button("السماح بحذف التطبيق (إلغاء مدير الجهاز)", () -> {
            if (dpm.isAdminActive(admin)) dpm.removeActiveAdmin(admin);
            Store.pause(this, 15);
            toast("تقدر تحذف التطبيق الآن");
            box.postDelayed(this::render, 500);
        });
    }

    private void text(String s, int size) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(size);
        t.setPadding(0, 12, 0, 12);
        box.addView(t);
    }

    private EditText pinField(String hint) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        e.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(8)});
        box.addView(e);
        return e;
    }

    private void button(String s, Runnable r) {
        Button b = new Button(this);
        b.setText(s);
        b.setOnClickListener(v -> r.run());
        box.addView(b);
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }
}
