package com.viprejoin.app;

import android.app.ActivityManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.PowerManager;
import android.os.SystemClock;

import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/** Keeps running in the background, watches the signal from Delta and rejoins when it stops. */
public class RejoinService extends Service implements SignalServer.Listener {
    static final String PREFS = "settings", LINK = "link", APP = "app", ROOT = "root", RUNNING = "running";
    static final String ACTION_STOP = "stop", ACTION_RESUME = "resume";
    private static final String CHANNEL = "rejoin";
    private static final long START_WAIT = 12_000;

    static volatile boolean active;
    static volatile String status = "Stopped";
    private static final ArrayDeque<String> LOG = new ArrayDeque<>();

    private HandlerThread thread;
    private Handler handler;
    private SignalServer server;
    private PowerManager.WakeLock wakeLock;
    private RejoinBrain brain;
    private ScreenWatch screen;
    private String deepLink, webLink, robloxApp;
    private boolean useRoot;
    private int rejoins, nudges;

    static String logText() {
        synchronized (LOG) {
            StringBuilder out = new StringBuilder();
            for (String line : LOG) out.append(line).append('\n');
            return out.toString();
        }
    }

    static void log(String text) {
        synchronized (LOG) {
            LOG.addFirst(new SimpleDateFormat("h:mm:ss a", Locale.US).format(new Date()) + "  " + text);
            while (LOG.size() > 60) LOG.removeLast();
        }
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        showNotification("Starting...");
        // A null intent means Android restarted us after closing the app
        boolean restarted = intent == null || ACTION_RESUME.equals(intent.getAction());
        boolean stop = intent != null && ACTION_STOP.equals(intent.getAction());
        String link = VipLink.toDeepLink(prefs.getString(LINK, ""));
        if (stop || link == null || (restarted && !prefs.getBoolean(RUNNING, false))) {
            prefs.edit().putBoolean(RUNNING, false).apply();
            if (stop) log("Stopped");
            stopSelf();
            return START_NOT_STICKY;
        }
        prefs.edit().putBoolean(RUNNING, true).apply();
        shutDown();
        webLink = prefs.getString(LINK, "").trim();
        begin(link, prefs.getString(APP, "com.roblox.client"), prefs.getBoolean(ROOT, false), restarted);
        return START_STICKY;
    }

    private void begin(String link, String app, boolean root, boolean restarted) {
        deepLink = link;
        robloxApp = app;
        useRoot = root;
        rejoins = 0;
        brain = new RejoinBrain();
        screen = new ScreenWatch(this, app);
        active = true;
        wakeLock = ((PowerManager) getSystemService(Context.POWER_SERVICE))
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "viprejoin:watch");
        wakeLock.acquire();
        if (!listen()) log("Can't listen for Delta yet, will keep trying");
        thread = new HandlerThread("rejoin");
        thread.start();
        handler = new Handler(thread.getLooper());
        log(restarted ? "Carrying on after a restart" : "Started");
        if (!ScreenWatch.allowed(this)) log("Tip: allow Usage access so it notices faster when Roblox closes");
        handler.post(() -> {
            if (restarted) {
                brain.onRestart(SystemClock.elapsedRealtime());
                setStatus("Checking the game...");
            } else join();
            handler.postDelayed(this::tick, 1000);
        });
    }

    private boolean listen() {
        try {
            server = new SignalServer(this);
            server.start();
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    private void tick() {
        if (server == null && listen()) log("Listening for Delta");
        switch (brain.tick(SystemClock.elapsedRealtime(), screen.offScreen())) {
            case JOIN:
                rejoins++;
                log(brain.reason + ", rejoining (#" + rejoins + ")");
                join();
                break;
            case RESUME:
                log("Roblox went quiet, bringing it back up");
                openRoblox();
                screen.reset();
                brain.onResume(SystemClock.elapsedRealtime());
                break;
            case NUDGE:
                log("Not loading in yet, sending the link again");
                nudges++;
                sendLink(nudges % 2 == 0); // every other time as a normal web link
                brain.onNudge(SystemClock.elapsedRealtime());
                break;
            case WARN_NO_SCRIPT:
                log("Never heard from Delta. Check that the script is in auto exec. Until then it only rejoins if Roblox closes"
                        + (ScreenWatch.allowed(this) ? "." : ", and that needs Usage access."));
                setStatus("No signal from Delta");
                break;
            default:
        }
        handler.postDelayed(this::tick, 1000);
    }

    /** Closes Roblox, opens it fresh, waits for its home screen, then sends the VIP link. */
    private void join() {
        RejoinBrain mine = brain;
        setStatus("Joining...");
        if (!(useRoot && closeWithRoot())) {
            // Without root an app can only be closed once it's in the background, so go home first
            startActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            SystemClock.sleep(2000);
            ActivityManager manager = (ActivityManager) getSystemService(ACTIVITY_SERVICE);
            manager.killBackgroundProcesses(robloxApp);
            SystemClock.sleep(1000);
            manager.killBackgroundProcesses(robloxApp);
        }
        SystemClock.sleep(1500);
        if (!active || brain != mine) return; // Stop was pressed meanwhile
        // Roblox ignores a link that arrives while it's still starting up
        if (openRoblox()) {
            log("Opened Roblox, waiting for it to start");
            SystemClock.sleep(START_WAIT);
            if (!active || brain != mine) return;
        }
        nudges = 0;
        sendLink(false);
        screen.reset();
        mine.onJoin(SystemClock.elapsedRealtime());
    }

    /** Opens Roblox, or brings it back to the front if it's still running. */
    private boolean openRoblox() {
        Intent home = getPackageManager().getLaunchIntentForPackage(robloxApp);
        if (home == null) return false;
        try {
            startActivity(home.setPackage(null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            return true;
        } catch (RuntimeException e) {
            log("Couldn't open Roblox: " + e.getMessage());
            return false;
        }
    }

    private void sendLink(boolean asWebLink) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(asWebLink ? webLink : deepLink)).setPackage(robloxApp)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            log(asWebLink ? "Sent the VIP link (web version)" : "Sent the VIP link");
        } catch (RuntimeException e) {
            log("Couldn't open Roblox (" + robloxApp + "): " + e.getMessage());
        }
    }

    private boolean closeWithRoot() {
        try {
            Process p = new ProcessBuilder("su", "-c", "am force-stop " + robloxApp).redirectErrorStream(true).start();
            if (p.waitFor(10, TimeUnit.SECONDS) && p.exitValue() == 0) return true;
            p.destroy();
        } catch (IOException e) {
            // No su on this phone
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        log("Root didn't work, closing Roblox the normal way");
        return false;
    }

    @Override public void onSignal(String name) {
        RejoinBrain current = brain;
        if (current == null || !active) return;
        long now = SystemClock.elapsedRealtime();
        if (name.equals("alive")) {
            if (current.onAlive(now) || status.startsWith("Checking")) {
                log("In game");
                setStatus("In game" + (rejoins > 0 ? " (rejoined " + rejoins + "x)" : ""));
            }
        } else if (name.equals("loading")) {
            if (current.onLoading(now)) {
                log("Loading into the game");
                setStatus("Loading in...");
            }
        } else if (current.onKicked(now, name.equals("frozen") ? "Game froze" : "Kicked or disconnected")) {
            log(name.equals("frozen") ? "The game stopped getting anything from the server" : "Delta says you got disconnected");
            setStatus(name.equals("frozen") ? "Frozen" : "Disconnected");
        }
    }

    private void setStatus(String text) {
        status = text;
        if (active) getSystemService(NotificationManager.class).notify(1, notification(text));
    }

    private void showNotification(String text) {
        NotificationChannel channel = new NotificationChannel(CHANNEL, "Rejoin status", NotificationManager.IMPORTANCE_LOW);
        getSystemService(NotificationManager.class).createNotificationChannel(channel);
        startForeground(1, notification(text));
    }

    private Notification notification(String text) {
        int flags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), flags);
        PendingIntent stop = PendingIntent.getService(this, 1,
                new Intent(this, RejoinService.class).setAction(ACTION_STOP), flags);
        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_note)
                .setContentTitle("VIP Rejoin")
                .setContentText(text)
                .setContentIntent(open)
                .setOngoing(true)
                .addAction(new Notification.Action.Builder(null, "Stop", stop).build())
                .build();
    }

    private void shutDown() {
        active = false;
        if (handler != null) handler.removeCallbacksAndMessages(null);
        if (thread != null) thread.quit();
        if (server != null) server.quit();
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        handler = null;
        thread = null;
        server = null;
        wakeLock = null;
    }

    @Override public void onDestroy() {
        shutDown();
        status = "Stopped";
        super.onDestroy();
    }
}
