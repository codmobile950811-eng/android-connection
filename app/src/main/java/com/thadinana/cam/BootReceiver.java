package com.thadinana.cam;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Opens the app (and so starts streaming) after the phone boots or the app is updated. */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent intent) {
        String a = intent.getAction();
        if (Intent.ACTION_BOOT_COMPLETED.equals(a)) {
            Watchdog.prefs(c).edit().putBoolean("want", true).apply();     // boot always starts streaming
        } else if (!Intent.ACTION_MY_PACKAGE_REPLACED.equals(a)
                || !Watchdog.prefs(c).getBoolean("want", false)) {
            return;
        }
        Watchdog.installCrashHandler(c);
        Watchdog.schedule(c, 20000);                  // second try, in case the first launch is dropped
        Watchdog.launch(c);
    }
}
