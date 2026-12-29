package com.viprejoin.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Carries on after the phone restarts or the app is updated, if Start was on. */
public class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        if (context.getSharedPreferences(RejoinService.PREFS, Context.MODE_PRIVATE).getBoolean(RejoinService.RUNNING, false))
            context.startForegroundService(new Intent(context, RejoinService.class).setAction(RejoinService.ACTION_RESUME));
    }
}
