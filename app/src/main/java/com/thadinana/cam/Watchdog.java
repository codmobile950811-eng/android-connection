package com.thadinana.cam;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.SystemClock;
import android.util.Log;

import java.io.File;
import java.io.FileWriter;
import java.io.PrintWriter;
import java.util.Date;

/** Restarts the app after a crash or a process kill. An alarm lives outside our process, so it survives both. */
final class Watchdog {
    static final long HEARTBEAT_MS = 60000;
    private static final String TAG = "ThadiWatchdog";
    private static boolean crashHandlerSet = false;

    private Watchdog() {}

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("cam", Context.MODE_PRIVATE);
    }

    private static PendingIntent alarmIntent(Context c) {
        return PendingIntent.getBroadcast(c, 78, new Intent(c, WatchdogReceiver.class),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    /** (Re)sets the single watchdog alarm; a newer call replaces the older one. */
    static void schedule(Context c, long delayMs) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        long at = SystemClock.elapsedRealtime() + delayMs;
        PendingIntent pi = alarmIntent(c);
        try {
            if (Build.VERSION.SDK_INT >= 31 && !am.canScheduleExactAlarms()) {
                am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, pi);
            } else {
                am.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, pi);
            }
        } catch (SecurityException e) {
            am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, pi);
        }
    }

    static void cancel(Context c) {
        ((AlarmManager) c.getSystemService(Context.ALARM_SERVICE)).cancel(alarmIntent(c));
    }

    /** Opens MainActivity, which starts the camera service while visible (required for camera on Android 14+). */
    static void launch(Context c) {
        try {
            Intent i = new Intent(c, MainActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            c.startActivity(i);
        } catch (Exception e) {
            Log.e(TAG, "launch failed", e);
        }
    }

    static synchronized void installCrashHandler(Context ctx) {
        if (crashHandlerSet) return;
        crashHandlerSet = true;
        final Context app = ctx.getApplicationContext();
        final Thread.UncaughtExceptionHandler old = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((t, e) -> {
            boolean handled = false;
            try {
                Log.e(TAG, "crash in " + t.getName(), e);
                log(app, "crash in " + t.getName(), e);
                if (prefs(app).getBoolean("want", false)) {
                    schedule(app, restartDelay(app));
                    handled = true;
                }
            } catch (Throwable ignored) {}
            if (!handled && old != null) old.uncaughtException(t, e);
            else {                                   // die quietly: no "app keeps stopping" dialog over the camera
                android.os.Process.killProcess(android.os.Process.myPid());
                System.exit(10);
            }
        });
    }

    /** 3 s normally; 60 s when there were more than 3 crashes within 5 minutes (avoids a hot crash loop). */
    private static long restartDelay(Context c) {
        SharedPreferences p = prefs(c);
        long now = System.currentTimeMillis();
        long first = p.getLong("crashFirst", 0);
        int n = p.getInt("crashCount", 0);
        if (now - first > 5 * 60000L) { first = now; n = 0; }
        n++;
        p.edit().putLong("crashFirst", first).putInt("crashCount", n).commit();
        return n > 3 ? 60000 : 3000;
    }

    static void log(Context c, String what, Throwable e) {
        try {
            File f = new File(c.getExternalFilesDir(null), "crash.txt");
            if (f.length() > 200000) f.delete();
            try (PrintWriter w = new PrintWriter(new FileWriter(f, true))) {
                w.println(new Date() + "  " + what);
                if (e != null) e.printStackTrace(w);
            }
        } catch (Exception ignored) {}
    }
}
