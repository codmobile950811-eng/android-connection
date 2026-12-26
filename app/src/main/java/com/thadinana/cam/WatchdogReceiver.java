package com.thadinana.cam;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Fires about once a minute while streaming is wanted; re-opens the app if the service is gone. */
public class WatchdogReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent intent) {
        if (!Watchdog.prefs(c).getBoolean("want", false)) return;
        Watchdog.installCrashHandler(c);
        Watchdog.schedule(c, Watchdog.HEARTBEAT_MS);
        if (!StreamService.running) Watchdog.launch(c);
    }
}
