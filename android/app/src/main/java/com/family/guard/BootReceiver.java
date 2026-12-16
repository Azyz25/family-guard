package com.family.guard;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** إعادة تشغيل الحماية بعد إقلاع الجهاز أو تحديث التطبيق أو من المراقب الدوري. */
public class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent i) {
        KeepAliveService.start(c);
    }
}
