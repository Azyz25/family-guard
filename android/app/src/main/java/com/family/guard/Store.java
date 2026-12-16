package com.family.guard;

import android.content.Context;
import android.content.SharedPreferences;
import java.security.MessageDigest;

/** الإعدادات المحفوظة على الجهاز. */
final class Store {
    static final String DEFAULT_FIREBASE = "https://chatl-3f3e0-default-rtdb.firebaseio.com";
    static SharedPreferences get(Context c) { return c.getSharedPreferences("guard", Context.MODE_PRIVATE); }

    static String hash(String pin) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(("guard:" + pin).getBytes("UTF-8"));
            StringBuilder s = new StringBuilder();
            for (byte b : d) s.append(String.format("%02x", b));
            return s.toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    static boolean checkPin(Context c, String pin) { return hash(pin).equals(get(c).getString("pin", "")); }

    /** إيقاف مؤقت للقيود بعد إدخال رمز ولي الأمر. */
    static void pause(Context c, int minutes) {
        get(c).edit().putLong("pauseUntil", System.currentTimeMillis() + minutes * 60000L).apply();
    }

    static boolean paused(Context c) { return pauseRemainingMs(c) > 0; }

    static long pauseRemainingMs(Context c) {
        return Math.max(0, get(c).getLong("pauseUntil", 0) - System.currentTimeMillis());
    }

    /** النص المعروض جاهزاً: الرابط الثابت محفوظ، ولا يعيد ولي الأمر كتابته كل تحديث. */
    static String pairingText(Context c) {
        String base = get(c).getString("base", "");
        int i = base.indexOf("/families/");
        if (i > 0) return base.substring(0, i) + "|" + base.substring(i + 10);
        return DEFAULT_FIREBASE + "|";
    }

    /** رمز الربط: https://xxx.firebaseio.com|CODE أو الكود وحده مع الرابط الثابت. */
    static boolean savePairing(Context c, String text) {
        text = text.trim();
        if (text.matches("[A-Za-z0-9]{32,64}")) text = DEFAULT_FIREBASE + "|" + text;
        String[] p = text.split("\\|");
        if (p.length != 2) return false;
        String url = p[0].trim().replaceAll("/+$", "");
        String code = p[1].trim();
        if (!url.matches("https://[A-Za-z0-9.-]+\\.(firebaseio\\.com|firebasedatabase\\.app)")) return false;
        if (!code.matches("[A-Za-z0-9]{32,64}")) return false;
        String next = url + "/families/" + code;
        if (!next.equals(get(c).getString("base", "")))
            get(c).edit().putString("base", next).remove("config").apply();
        return true;
    }
}
