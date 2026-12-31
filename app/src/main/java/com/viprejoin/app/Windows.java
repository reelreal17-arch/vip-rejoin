package com.viprejoin.app;

import android.app.ActivityOptions;
import android.content.Context;
import android.graphics.Point;
import android.graphics.Rect;
import android.os.Bundle;
import android.provider.Settings;
import android.view.WindowManager;

/** Floating windows, so several Robloxes can run at once. Android pauses apps that aren't on the screen. */
final class Windows {
    static final String ENABLE = "settings put global enable_freeform_support 1; settings put global force_resizable_activities 1";
    private static final int FREEFORM = 5;

    static boolean enabled(Context context) {
        return context.getPackageManager().hasSystemFeature("android.software.freeform_window_management")
                || Settings.Global.getInt(context.getContentResolver(), "enable_freeform_support", 0) != 0;
    }

    /** Opens the app in its own spot on the screen. */
    static Bundle spot(Context context, int index, int count) {
        Point size = new Point();
        ((WindowManager) context.getSystemService(Context.WINDOW_SERVICE)).getDefaultDisplay().getSize(size);
        int[] t = Fleet.tile(index, count, size.x, size.y);
        Bundle options = ActivityOptions.makeBasic().setLaunchBounds(new Rect(t[0], t[1], t[2], t[3])).toBundle();
        options.putInt("android.activity.windowingMode", FREEFORM);
        return options;
    }
}
