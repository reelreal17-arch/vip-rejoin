package com.viprejoin.app;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Looks after one or more Roblox apps. Joins them one at a time and works out which app each signal
 * came from: the account that shows up right after a link was sent belongs to the app it was sent to.
 * No Android code in here, so it can be tested by itself.
 */
final class Fleet {
    static final long SETTLE = 45_000; // a slow loader holds up the others this long at most

    static final class Clone {
        final String app;
        final RejoinBrain brain = new RejoinBrain();
        volatile String user = "", state = "Waiting";
        boolean started;
        int rejoins, nudges;

        Clone(String app) { this.app = app; }
    }

    static final class Step {
        final Clone clone;
        final RejoinBrain.Action action;

        Step(Clone clone, RejoinBrain.Action action) { this.clone = clone; this.action = action; }
    }

    interface OffScreen { long of(Clone clone); }

    final List<Clone> clones = new ArrayList<>();
    private final Set<String> oldSessions = new HashSet<>();
    private Clone pending; // the one joining right now
    private long boundAt = -1;
    private int turn;

    Fleet(List<String> apps) {
        for (String app : apps) clones.add(new Clone(app));
    }

    boolean many() { return clones.size() > 1; }

    /** The next thing to do, or null. Only one app joins at a time, and everyone gets a turn. */
    synchronized Step next(long now, OffScreen screen) {
        for (int i = 0; i < clones.size(); i++) {
            Clone c = clones.get((turn + i) % clones.size());
            RejoinBrain.Action action = c.started ? c.brain.tick(now, screen.of(c)) : RejoinBrain.Action.JOIN;
            switch (action) {
                case NONE:
                    break;
                case WARN_NO_SCRIPT:
                    if (c == pending) pending = null;
                    return new Step(c, action);
                case NUDGE:
                    return new Step(c, action);
                case JOIN:
                    if (c == pending) { // didn't work out, so let the others go first
                        pending = null;
                        if (many()) break;
                    }
                    if (!busy(now)) return new Step(c, action);
                    break;
                default:
                    if (c == pending || !busy(now)) return new Step(c, action);
            }
        }
        return null;
    }

    private boolean busy(long now) {
        return pending != null && !pending.brain.isInGame() && (boundAt < 0 || now - boundAt < SETTLE);
    }

    /** The VIP link was just sent to this one. */
    synchronized void onJoin(Clone c, long now) {
        c.started = true;
        c.brain.onJoin(now);
        pending = c;
        boundAt = -1;
        turn = (clones.indexOf(c) + 1) % clones.size();
    }

    /** Which app a signal came from, or null if it's not one of ours. */
    synchronized Clone route(String session, String user, long now) {
        if (!many()) {
            if (!user.isEmpty()) clones.get(0).user = user;
            return clones.get(0);
        }
        if (user.isEmpty() || oldSessions.contains(session + user)) return null;
        for (Clone c : clones) {
            if (!user.equals(c.user)) continue;
            if (c == pending && boundAt < 0) boundAt = now;
            return c;
        }
        if (pending != null && boundAt < 0) {
            pending.user = user;
            boundAt = now;
            return pending;
        }
        oldSessions.add(session + user); // was already open before we started
        return null;
    }

    int inGame() {
        int count = 0;
        for (Clone c : clones) if (c.brain.isInGame()) count++;
        return count;
    }

    /** Window spot {left, top, right, bottom} for one app, so they all stay visible. */
    static int[] tile(int index, int count, int width, int height) {
        int columns = 1;
        // Roblox is wide, so aim for windows about 1.6 times as wide as they are tall
        double best = Double.MAX_VALUE;
        for (int c = 1; c <= count; c++) {
            int rows = (count + c - 1) / c;
            double shape = Math.abs(Math.log((double) width / c / ((double) height / rows) / 1.6));
            if (shape < best) { best = shape; columns = c; }
        }
        int rows = (count + columns - 1) / columns, w = width / columns, h = height / rows;
        int left = index % columns * w, top = index / columns * h;
        return new int[]{left, top, left + w, top + h};
    }
}
