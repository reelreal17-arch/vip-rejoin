package com.viprejoin.app;

/** Decides when to join again. No Android code in here, so it can be tested by itself. */
final class RejoinBrain {
    static final long LOAD_TIMEOUT = 150_000; // no signal this long after joining = stuck loading
    static final long NUDGE_AFTER = 40_000;   // game hasn't even started loading: send the link again
    static final int MAX_NUDGES = 2;
    static final long LOST_TIMEOUT = 40_000;  // signal stopped this long = disconnected or crashed
    static final long KICK_DELAY = 5_000;     // wait after a kick before rejoining
    static final int MAX_BLIND_TRIES = 3;     // stop retrying if the Delta script has never answered

    enum Action { NONE, JOIN, NUDGE, WARN_NO_SCRIPT }

    private long joinedAt, lastSignal, kickedAt = -1;
    private boolean inGame, loading, everHeard, warned;
    private int blindTries, nudges;
    private long linkAt;
    String reason = "";

    synchronized void onJoin(long now) {
        joinedAt = now;
        linkAt = now;
        nudges = 0;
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
        boolean first = !inGame;
        inGame = true;
        if (first) kickedAt = -1;
        return first;
    }

    /** True if this is news. */
    synchronized boolean onKicked(long now) {
        if (now - joinedAt < 4_000 || kickedAt >= 0) return false;
        everHeard = true;
        kickedAt = now;
        return true;
    }

    synchronized Action tick(long now) {
        if (kickedAt >= 0) {
            if (now - kickedAt < KICK_DELAY) return Action.NONE;
            reason = "Kicked or disconnected";
            return Action.JOIN;
        }
        if (inGame) {
            if (now - lastSignal < LOST_TIMEOUT) return Action.NONE;
            reason = "Lost connection or crashed";
            return Action.JOIN;
        }
        if (now - joinedAt < LOAD_TIMEOUT) {
            boolean stuckOutside = !loading && nudges < MAX_NUDGES && now - linkAt >= NUDGE_AFTER;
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
