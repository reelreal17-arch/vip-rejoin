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
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.PowerManager;
import android.os.SystemClock;

import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;

/** Keeps running in the background, watches the signal from Delta and rejoins when it stops. */
public class RejoinService extends Service implements SignalServer.Listener {
    static final String PREFS = "settings", LINK = "link", APP = "app", APPS = "apps", USER = "user:", ROOT = "root", RUNNING = "running";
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
    private volatile Fleet fleet;
    private final Map<Fleet.Clone, ScreenWatch> screens = new HashMap<>();
    private String deepLink, webLink;
    private boolean useRoot;

    static String logText() {
        synchronized (LOG) {
            StringBuilder out = new StringBuilder();
            for (String line : LOG) out.append(line).append('\n');
            return out.toString();
        }
    }

    /** The ticked Roblox apps, always in the same order. */
    static List<String> pickedApps(SharedPreferences prefs) {
        Set<String> picked = prefs.getStringSet(APPS, null);
        if (picked == null || picked.isEmpty()) return Collections.singletonList(prefs.getString(APP, "com.roblox.client"));
        return new ArrayList<>(new TreeSet<>(picked));
    }

    static void log(String text) {
        synchronized (LOG) {
            LOG.addFirst(new SimpleDateFormat("h:mm:ss a", Locale.US).format(new Date()) + "  " + text);
            while (LOG.size() > 150) LOG.removeLast();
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
        begin(link, pickedApps(prefs), prefs.getBoolean(ROOT, false), restarted);
        return START_STICKY;
    }

    private void begin(String link, List<String> apps, boolean root, boolean restarted) {
        deepLink = link;
        useRoot = root;
        SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        Fleet mine = new Fleet(apps);
        screens.clear();
        for (Fleet.Clone c : mine.clones) {
            screens.put(c, new ScreenWatch(this, c.app, mine.many()));
            if (restarted) c.user = prefs.getString(USER + c.app, "");
        }
        fleet = mine;
        active = true;
        wakeLock = ((PowerManager) getSystemService(Context.POWER_SERVICE))
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "viprejoin:watch");
        wakeLock.acquire();
        if (!listen()) log("Can't listen for Delta yet, will keep trying");
        thread = new HandlerThread("rejoin");
        thread.start();
        handler = new Handler(thread.getLooper());
        log(restarted ? "Carrying on after a restart" : mine.many() ? "Started with " + apps.size() + " Robloxes" : "Started");
        if (!ScreenWatch.allowed(this)) log("Tip: allow Usage access so it notices faster when Roblox closes");
        handler.post(() -> {
            if (restarted) {
                for (Fleet.Clone c : mine.clones) {
                    c.started = true;
                    c.brain.onRestart(SystemClock.elapsedRealtime());
                    setState(c, "Checking");
                }
            } else if (mine.many()) closeAll(mine);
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
        Fleet mine = fleet;
        Fleet.Step step = mine.next(SystemClock.elapsedRealtime(), c -> screens.get(c).offScreen());
        if (step != null) run(mine, step.clone, step.action);
        Handler next = handler;
        if (next != null) next.postDelayed(this::tick, 1000);
    }

    private void run(Fleet mine, Fleet.Clone c, RejoinBrain.Action action) {
        switch (action) {
            case JOIN:
                if (c.started) {
                    c.rejoins++;
                    log(c, c.brain.reason + ", rejoining (#" + c.rejoins + ")");
                }
                join(mine, c);
                break;
            case RESUME:
                log(c, "Roblox went quiet, bringing it back up");
                openRoblox(c);
                screens.get(c).reset();
                c.brain.onResume(SystemClock.elapsedRealtime());
                break;
            case NUDGE:
                log(c, "Not loading in yet, sending the link again");
                c.nudges++;
                sendLink(c, c.nudges % 2 == 0); // every other time as a normal web link
                c.brain.onNudge(SystemClock.elapsedRealtime());
                break;
            case WARN_NO_SCRIPT:
                log(c, "Never heard from Delta. Check that the script is in auto exec. Until then it only rejoins if Roblox closes"
                        + (ScreenWatch.allowed(this) ? "." : ", and that needs Usage access."));
                setState(c, "No signal from Delta");
                break;
            default:
        }
    }

    /** Closes Roblox, opens it fresh, waits for its home screen, then sends the VIP link. */
    private void join(Fleet mine, Fleet.Clone c) {
        setState(c, "Joining");
        if (!(useRoot && closeWithRoot(c.app))) {
            // Without root an app can only be closed once it's in the background, so go home first.
            // Not with several, because that would hide the ones that are playing.
            if (!mine.many()) {
                goHome();
                kill(c.app);
                SystemClock.sleep(1000);
            }
            kill(c.app);
        }
        SystemClock.sleep(1500);
        if (!active || fleet != mine) return; // Stop was pressed meanwhile
        // Roblox ignores a link that arrives while it's still starting up
        if (openRoblox(c)) {
            log(c, "Opened Roblox, waiting for it to start");
            SystemClock.sleep(START_WAIT);
            if (!active || fleet != mine) return;
        }
        c.nudges = 0;
        sendLink(c, false);
        screens.get(c).reset();
        mine.onJoin(c, SystemClock.elapsedRealtime());
    }

    /** Clean start, so signals from games that were already open don't get mixed up. */
    private void closeAll(Fleet mine) {
        boolean home = false;
        for (Fleet.Clone c : mine.clones) {
            if (useRoot && closeWithRoot(c.app)) continue;
            if (!home) goHome();
            home = true;
            kill(c.app);
        }
    }

    private void goHome() {
        startActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        SystemClock.sleep(2000);
    }

    private void kill(String app) {
        ((ActivityManager) getSystemService(ACTIVITY_SERVICE)).killBackgroundProcesses(app);
    }

    /** Opens Roblox, or brings it back to the front if it's still running. */
    private boolean openRoblox(Fleet.Clone c) {
        Intent home = getPackageManager().getLaunchIntentForPackage(c.app);
        if (home == null) return false;
        try {
            startActivity(home.setPackage(null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), spot(c));
            return true;
        } catch (RuntimeException e) {
            log(c, "Couldn't open Roblox: " + e.getMessage());
            return false;
        }
    }

    private void sendLink(Fleet.Clone c, boolean asWebLink) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(asWebLink ? webLink : deepLink)).setPackage(c.app)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), spot(c));
            log(c, asWebLink ? "Sent the VIP link (web version)" : "Sent the VIP link");
        } catch (RuntimeException e) {
            log(c, "Couldn't open Roblox (" + c.app + "): " + e.getMessage());
        }
    }

    private Bundle spot(Fleet.Clone c) {
        Fleet mine = fleet;
        return mine.many() ? Windows.spot(this, mine.clones.indexOf(c), mine.clones.size()) : null;
    }

    private boolean closeWithRoot(String app) {
        try {
            Process p = new ProcessBuilder("su", "-c", "am force-stop " + app).redirectErrorStream(true).start();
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

    @Override public void onSignal(String name, String session, String user) {
        Fleet mine = fleet;
        if (mine == null || !active) return;
        long now = SystemClock.elapsedRealtime();
        String before = mine.many() ? users(mine) : "";
        Fleet.Clone c = mine.route(session, user, now);
        if (c == null) return;
        if (mine.many() && !before.equals(users(mine))) {
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(USER + c.app, c.user).apply();
            log("This is " + c.user + "'s Roblox (" + c.app + ")");
        }
        if (name.equals("alive")) {
            if (c.brain.onAlive(now) || c.state.equals("Checking")) {
                log(c, "In game");
                setState(c, "In game" + (c.rejoins > 0 ? " (rejoined " + c.rejoins + "x)" : ""));
            }
        } else if (name.equals("loading")) {
            if (c.brain.onLoading(now)) {
                log(c, "Loading into the game");
                setState(c, "Loading in");
            }
        } else if (c.brain.onKicked(now, name.equals("frozen") ? "Game froze" : "Kicked or disconnected")) {
            log(c, name.equals("frozen") ? "The game stopped getting anything from the server" : "Delta says you got disconnected");
            setState(c, name.equals("frozen") ? "Frozen" : "Disconnected");
        }
    }

    private static String users(Fleet mine) {
        StringBuilder out = new StringBuilder();
        for (Fleet.Clone c : mine.clones) out.append(c.user).append(' ');
        return out.toString();
    }

    private static String name(Fleet.Clone c) {
        return c.user.isEmpty() ? c.app.replaceFirst("^com\\.", "") : c.user;
    }

    private void log(Fleet.Clone c, String text) {
        Fleet mine = fleet;
        log(mine != null && mine.many() ? name(c) + ": " + text : text);
    }

    private void setState(Fleet.Clone c, String text) {
        c.state = text;
        Fleet mine = fleet;
        if (!active || mine == null) return;
        String summary = text;
        if (mine.many()) {
            StringBuilder out = new StringBuilder(mine.inGame() + " of " + mine.clones.size() + " in game");
            for (Fleet.Clone each : mine.clones) out.append('\n').append(name(each)).append(": ").append(each.state);
            summary = out.toString();
        }
        status = summary;
        getSystemService(NotificationManager.class).notify(1, notification(summary));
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
                .setContentText(text.split("\n")[0])
                .setStyle(new Notification.BigTextStyle().bigText(text))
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
