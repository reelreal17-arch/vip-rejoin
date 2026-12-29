package com.viprejoin.app;

import android.app.AppOpsManager;
import android.app.usage.UsageEvents;
import android.app.usage.UsageStatsManager;
import android.content.Context;
import android.os.Process;
import android.os.SystemClock;

/** Tells how long Roblox has been off the screen (closed, crashed or behind another app). Needs Usage access. */
final class ScreenWatch {
    private static final long OWN_APP_GRACE = 50_000; // extra time while you're looking at VIP Rejoin itself

    private final Context context;
    private final String app;
    private long readUntil = System.currentTimeMillis() - 600_000, offSince = -1;
    private String front;

    ScreenWatch(Context context, String app) {
        this.context = context;
        this.app = app;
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
                if (event.getEventType() == UsageEvents.Event.MOVE_TO_FOREGROUND) front = event.getPackageName();
            }
        }
        if (front == null || front.equals(app)) { offSince = -1; return 0; }
        long now = SystemClock.elapsedRealtime();
        if (offSince < 0) offSince = now;
        long off = now - offSince;
        return front.equals(context.getPackageName()) ? Math.max(0, off - OWN_APP_GRACE) : off;
    }
}
