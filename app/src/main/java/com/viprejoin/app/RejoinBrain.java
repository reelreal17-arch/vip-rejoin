package com.viprejoin.app;

/** Decides when to join again. No Android code in here, so it can be tested by itself. */
final class RejoinBrain {
    static final long LOAD_TIMEOUT = 150_000; // no signal this long after joining = stuck loading
    static final long NUDGE_AFTER = 40_000;   // game hasn't even started loading: send the link again
    static final int MAX_NUDGES = 2;
    static final long OFF_SCREEN = 10_000;     // Roblox gone from the screen this long = closed
    static final long RESUME_AFTER = 20_000;   // signal stopped: first just bring Roblox back to the front
    static final long LOST_TIMEOUT = 40_000;  // signal stopped this long = closed, frozen or crashed
    static final long KICK_DELAY = 5_000;     // wait after a kick before rejoining
    static final int MAX_BLIND_TRIES = 3;     // stop retrying if the Delta script has never answered

    enum Action { NONE, JOIN, NUDGE, RESUME, WARN_NO_SCRIPT }

    private long joinedAt, lastSignal, kickedAt = -1;
    private boolean inGame, loading, everHeard, warned, resumed;
    private int blindTries, nudges;
    private long linkAt;
    String reason = "", kickReason = "";

    /** The app itself was restarted. Roblox may still be fine, so listen before rejoining. */
    synchronized void onRestart(long now) {
        joinedAt = now - 4_000;
        linkAt = now;
        lastSignal = now;
        inGame = true;
    }

    synchronized void onJoin(long now) {
        joinedAt = now;
        linkAt = now;
        nudges = 0;
        resumed = false;
        loading = false;
        inGame = false;
        kickedAt = -1;
        if (!everHeard) blindTries++;
    }

    /** The link was sent again without closing Roblox. */
    synchronized void onNudge(long now) {
        linkAt = now;
        nudges++;
    }

    /** Roblox was brought back to the front. If it had been closed, it needs the link again soon. */
    synchronized void onResume(long now) {
        resumed = true;
        loading = false;
        linkAt = now - NUDGE_AFTER / 2;
    }

    /** The game started loading. True the first time. */
    synchronized boolean onLoading(long now) {
        if (now - joinedAt < 4_000 || loading) return false;
        loading = true;
        everHeard = true;
        return true;
    }

    /** True the first time it hears from the game after a join. */
    synchronized boolean onAlive(long now) {
        // A signal right after joining can still be from the old session closing
        if (now - joinedAt < 4_000) return false;
        lastSignal = now;
        everHeard = true;
        warned = false;
        resumed = false;
        boolean first = !inGame;
        inGame = true;
        if (first) kickedAt = -1;
        return first;
    }

    /** True if this is news. */
    synchronized boolean onKicked(long now, String why) {
        if (now - joinedAt < 4_000 || kickedAt >= 0) return false;
        everHeard = true;
        kickedAt = now;
        kickReason = why;
        return true;
    }

    synchronized Action tick(long now) { return tick(now, 0); }

    /** offScreen: how long Roblox hasn't been showing, 0 if it is showing or unknown. */
    synchronized Action tick(long now, long offScreen) {
        boolean closed = offScreen >= OFF_SCREEN;
        if (kickedAt >= 0) {
            if (now - kickedAt < KICK_DELAY) return Action.NONE;
            reason = kickReason;
            return Action.JOIN;
        }
        if (inGame) {
            long quiet = now - lastSignal;
            if (quiet < LOST_TIMEOUT) {
                return !resumed && quiet >= (closed ? OFF_SCREEN : RESUME_AFTER) ? Action.RESUME : Action.NONE;
            }
            reason = closed ? "Roblox was closed" : "Roblox closed, froze or crashed";
            return Action.JOIN;
        }
        if (closed && now - linkAt >= OFF_SCREEN) {
            // Without the script there's no other sign that it closed, so start over
            if (warned) { reason = "Roblox was closed"; return Action.JOIN; }
            if (!resumed) return Action.RESUME;
        }
        if (now - joinedAt < LOAD_TIMEOUT) {
            boolean stuckOutside = !warned && !loading && nudges < MAX_NUDGES && now - linkAt >= NUDGE_AFTER;
            return stuckOutside ? Action.NUDGE : Action.NONE;
        }
        if (!everHeard && blindTries >= MAX_BLIND_TRIES) {
            if (warned) return Action.NONE;
            warned = true;
            return Action.WARN_NO_SCRIPT;
        }
        reason = "Didn't load in";
        return Action.JOIN;
    }

    synchronized boolean isInGame() { return inGame && kickedAt < 0; }
}
