package com.viprejoin.app;

import android.app.AppOpsManager;
import android.app.usage.UsageEvents;
import android.app.usage.UsageStatsManager;
import android.content.Context;
import android.os.Process;
import android.os.SystemClock;

import java.util.HashSet;
import java.util.Set;

/** Tells how long a Roblox app has been off the screen (closed, crashed or hidden). Needs Usage access. */
final class ScreenWatch {
    private static final long OWN_APP_GRACE = 50_000; // extra time while you're looking at VIP Rejoin itself
    private static final int STOPPED = 23, DESTROYED = 24; // UsageEvents.Event, Android 10 and up

    private final Context context;
    private final String app;
    private final boolean windows;
    private final Set<String> showing = new HashSet<>();
    private long readUntil = System.currentTimeMillis() - 600_000, offSince = -1;
    private String front;
    private boolean seen;

    /** windows: several apps share the screen, so another app being in front doesn't mean this one is gone. */
    ScreenWatch(Context context, String app, boolean windows) {
        this.context = context;
        this.app = app;
        this.windows = windows;
    }

    static boolean allowed(Context context) {
        AppOpsManager ops = (AppOpsManager) context.getSystemService(Context.APP_OPS_SERVICE);
        return ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.getPackageName())
                == AppOpsManager.MODE_ALLOWED;
    }

    void reset() { offSince = -1; }

    /** Milliseconds off the screen, 0 if it's showing or can't be known. */
    long offScreen() {
        if (!allowed(context)) { offSince = -1; return 0; }
        long until = System.currentTimeMillis();
        UsageStatsManager stats = (UsageStatsManager) context.getSystemService(Context.USAGE_STATS_SERVICE);
        UsageEvents events = stats.queryEvents(readUntil, until);
        readUntil = until;
        if (events != null) {
            UsageEvents.Event event = new UsageEvents.Event();
            while (events.getNextEvent(event)) {
                int type = event.getEventType();
                boolean ours = app.equals(event.getPackageName());
                if (type == UsageEvents.Event.MOVE_TO_FOREGROUND) {
                    front = event.getPackageName();
                    if (ours) { seen = true; showing.add(String.valueOf(event.getClassName())); }
                } else if (ours && (type == STOPPED || type == DESTROYED)) {
                    showing.remove(String.valueOf(event.getClassName()));
                }
            }
        }
        boolean on = windows ? !seen || !showing.isEmpty() : front == null || front.equals(app);
        if (on) { offSince = -1; return 0; }
        long now = SystemClock.elapsedRealtime();
        if (offSince < 0) offSince = now;
        long off = now - offSince;
        return !windows && context.getPackageName().equals(front) ? Math.max(0, off - OWN_APP_GRACE) : off;
    }
}
