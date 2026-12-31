package com.viprejoin.app;

import static com.viprejoin.app.RejoinBrain.Action.*;
import static org.junit.Assert.*;

import java.io.File;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class RejoinTest {
    @Test public void links() {
        assertEquals("roblox://navigation/share_links?code=abc123&type=Server", VipLink.toDeepLink("https://www.roblox.com/share?code=abc123&type=Server"));
        assertEquals("roblox://navigation/share_links?code=abc123&type=Server", VipLink.toDeepLink(" https://www.roblox.com/share?type=Server&code=abc123 "));
        assertEquals("roblox://placeId=1537690962&linkCode=777", VipLink.toDeepLink("https://www.roblox.com/games/1537690962/Bee-Swarm-Simulator?privateServerLinkCode=777"));
        for (String bad : new String[]{null, "", "hello", "https://evil.com/share?code=abc", "https://www.roblox.com/games/1537690962/Bee", "https://www.roblox.com/share?code=abc&type=ExperienceInvite"})
            assertNull(bad, VipLink.toDeepLink(bad));
    }

    /** Runs the clock one second at a time and returns when it first acts. */
    private static long next(RejoinBrain b, long from, long until, RejoinBrain.Action want) {
        for (long t = from; t <= until; t += 1000) {
            RejoinBrain.Action a = b.tick(t);
            if (a == NUDGE && want != NUDGE) { b.onNudge(t); continue; }
            if (a == RESUME && want != RESUME) { b.onResume(t); continue; }
            if (a != NONE) { assertEquals(want, a); return t; }
        }
        return -1;
    }

    @Test public void staysPutWhileInGame() {
        RejoinBrain b = new RejoinBrain();
        b.onJoin(0);
        for (long t = 30_000; t < 3_600_000; t += 5_000) { b.onAlive(t); assertEquals(NONE, b.tick(t + 1000)); }
        assertTrue(b.isInGame());
    }

    @Test public void rejoinsWhenSignalStops() {
        RejoinBrain b = new RejoinBrain();
        b.onJoin(0);
        assertTrue(b.onAlive(30_000));
        assertEquals(70_000, next(b, 31_000, 200_000, JOIN));
    }

    @Test public void rejoinsAfterKickAndOnlyOnce() {
        RejoinBrain b = new RejoinBrain();
        b.onJoin(0);
        b.onAlive(30_000);
        assertTrue(b.onKicked(40_000, "Kicked"));
        assertFalse(b.onKicked(42_000, "Kicked"));
        assertEquals(45_000, next(b, 40_000, 200_000, JOIN));
        b.onJoin(50_000);
        assertFalse("late message from the old session", b.onKicked(51_000, "Kicked"));
        assertFalse(b.onAlive(52_000));
        assertEquals(200_000, next(b, 51_000, 400_000, JOIN)); // got stuck loading
        b.onJoin(201_000);
        assertTrue(b.onAlive(230_000));
        assertEquals(NONE, b.tick(231_000));
    }

    @Test public void keepsTryingOnceTheScriptIsKnownToWork() {
        RejoinBrain b = new RejoinBrain();
        b.onJoin(0);
        b.onAlive(10_000);
        long t = next(b, 10_000, 100_000, JOIN);
        for (int i = 0; i < 20; i++) { b.onJoin(t); t = next(b, t, t + 200_000, JOIN); assertTrue(t > 0); }
    }

    @Test public void givesUpIfTheScriptNeverAnswers() {
        RejoinBrain b = new RejoinBrain();
        b.onJoin(0);
        long t = next(b, 0, 200_000, JOIN); b.onJoin(t);
        t = next(b, t, t + 200_000, JOIN); b.onJoin(t);
        t = next(b, t, t + 200_000, WARN_NO_SCRIPT);
        assertEquals(-1, next(b, t, t + 3_600_000, NONE));
        assertTrue("a late signal still works", b.onAlive(t + 3_700_000));
    }

    @Test public void sendsLinkAgainWhenStuckOnHomeScreen() {
        RejoinBrain b = new RejoinBrain();
        b.onJoin(0);
        assertEquals(40_000, next(b, 0, 100_000, NUDGE)); b.onNudge(40_000);
        assertEquals(80_000, next(b, 41_000, 100_000, NUDGE)); b.onNudge(80_000);
        assertEquals("only twice, then starts over", 150_000, next(b, 81_000, 300_000, JOIN));
        b.onJoin(150_000);
        assertTrue(b.onLoading(170_000));
        assertFalse(b.onLoading(171_000));
        assertEquals("slow loading is left alone", 300_000, next(b, 172_000, 400_000, JOIN));
    }

    @Test public void closedWhilePlaying() {
        RejoinBrain b = new RejoinBrain();
        b.onJoin(0);
        b.onAlive(30_000);
        assertEquals("signal still coming, so other apps on top don't matter", NONE, b.tick(35_000, 60_000));
        assertEquals(RESUME, b.tick(41_000, 10_000));
        b.onResume(41_000);
        assertEquals(NONE, b.tick(42_000, 0));
        assertEquals("was closed", JOIN, b.tick(70_000, 0));
    }

    @Test public void onlyInTheBackground() {
        RejoinBrain b = new RejoinBrain();
        b.onJoin(0);
        b.onAlive(30_000);
        assertEquals(50_000, next(b, 31_000, 60_000, RESUME));
        b.onResume(50_000);
        assertFalse(b.onAlive(55_000));
        assertEquals("came back, no rejoin", NONE, b.tick(74_000));
        assertEquals("works again next time", RESUME, b.tick(76_000));
    }

    @Test public void closedWhileLoading() {
        RejoinBrain b = new RejoinBrain();
        b.onJoin(0);
        b.onLoading(10_000);
        assertEquals(RESUME, b.tick(20_000, 10_000));
        b.onResume(20_000);
        assertEquals("sends the link again soon", 40_000, next(b, 21_000, 100_000, NUDGE));
    }

    @Test public void closedWithoutScript() {
        RejoinBrain b = new RejoinBrain();
        long t = 0;
        b.onJoin(t);
        for (int i = 0; i < 2; i++) { t = next(b, t, t + 200_000, JOIN); b.onJoin(t); }
        t = next(b, t, t + 200_000, WARN_NO_SCRIPT);
        assertEquals("left alone while it's open", -1, next(b, t, t + 600_000, NONE));
        for (int i = 0; i < 5; i++) {
            t += 700_000;
            assertEquals(JOIN, b.tick(t, 10_000));
            b.onJoin(t);
            assertEquals(NONE, b.tick(t + 5_000, 5_000));
            assertEquals(-1, next(b, t + 1000, t + 600_000, NONE));
        }
    }

    @Test public void appRestarted() {
        RejoinBrain b = new RejoinBrain();
        b.onRestart(1_000_000);
        b.onAlive(1_004_000);
        assertEquals("game was fine", NONE, b.tick(1_010_000));
        b = new RejoinBrain();
        b.onRestart(1_000_000);
        assertEquals("game was gone", 1_040_000, next(b, 1_000_000, 1_100_000, JOIN));
    }

    @Test public void frozen() {
        RejoinBrain b = new RejoinBrain();
        b.onJoin(0);
        b.onAlive(30_000);
        b.onKicked(60_000, "Game froze");
        assertEquals(65_000, next(b, 60_000, 90_000, JOIN));
        assertEquals("Game froze", b.reason);
    }

    /** Pretend phone: each app has an account, takes 20s to load, and signals every 5s while it's up. */
    private static final class Phone {
        final Fleet fleet;
        final java.util.Map<Fleet.Clone, Long> up = new java.util.HashMap<>();
        final java.util.Map<Fleet.Clone, Integer> joins = new java.util.HashMap<>(), session = new java.util.HashMap<>();
        final java.util.Set<Fleet.Clone> broken = new java.util.HashSet<>();
        long now = 1_000_000;
        int sessions;

        Phone(String... apps) { fleet = new Fleet(Arrays.asList(apps)); }

        String account(Fleet.Clone c) { return "user_" + c.app; }

        void signal(Fleet.Clone c, String kind) {
            Fleet.Clone got = fleet.route("" + session.get(c), account(c), now);
            assertSame("signal went to the wrong app", c, got);
            if (kind.equals("alive")) c.brain.onAlive(now); else if (kind.equals("loading")) c.brain.onLoading(now); else c.brain.onKicked(now, "Kicked");
        }

        void run(long seconds) {
            for (long end = now + seconds * 1000; now < end; now += 1000) {
                for (Fleet.Clone c : fleet.clones) {
                    Long since = up.get(c);
                    if (since == null || broken.contains(c)) continue;
                    long age = now - since;
                    if (age == 10_000) signal(c, "loading");
                    if (age >= 20_000 && age % 5_000 == 0) signal(c, "alive");
                }
                Fleet.Step step = fleet.next(now, c -> 0);
                if (step == null) continue;
                if (step.action == JOIN) {
                    up.remove(step.clone);
                    now += 15_000;
                    fleet.onJoin(step.clone, now);
                    up.put(step.clone, now);
                    session.put(step.clone, ++sessions);
                    joins.merge(step.clone, 1, Integer::sum);
                } else if (step.action == NUDGE) step.clone.brain.onNudge(now);
                else if (step.action == RESUME) step.clone.brain.onResume(now);
            }
        }
    }

    @Test public void launchesAllAndRejoinsOnlyTheOneThatDropped() {
        Phone p = new Phone("a", "b", "c", "d");
        p.run(300);
        assertEquals(4, p.fleet.inGame());
        for (Fleet.Clone c : p.fleet.clones) { assertEquals(p.account(c), c.user); assertEquals(1, (int) p.joins.get(c)); }
        Fleet.Clone b = p.fleet.clones.get(1), d = p.fleet.clones.get(3);
        p.up.remove(b); // crashed
        p.signal(d, "kicked");
        p.up.remove(d);
        p.run(300);
        assertEquals(4, p.fleet.inGame());
        assertEquals("[1, 2, 1, 2]", Arrays.toString(p.fleet.clones.stream().map(p.joins::get).toArray()));
    }

    @Test public void oneBrokenAppDoesNotStopTheOthers() {
        Phone p = new Phone("a", "b", "c");
        p.broken.add(p.fleet.clones.get(0)); // stuck on the login screen
        p.run(900);
        assertEquals(2, p.fleet.inGame());
        p.up.remove(p.fleet.clones.get(2));
        p.run(400);
        assertEquals(2, p.fleet.inGame());
    }

    @Test public void ignoresGamesThatWereAlreadyOpen() {
        Fleet f = new Fleet(Arrays.asList("a", "b"));
        assertNull(f.route("old", "Stranger", 1000));
        f.onJoin(f.clones.get(0), 2000);
        assertNull(f.route("old", "Stranger", 7000));
        assertNull("old script without a name", f.route("", "", 7000));
        assertSame(f.clones.get(0), f.route("new", "Alt1", 9000));
        Fleet one = new Fleet(Arrays.asList("a"));
        assertSame("one app still works with no name", one.clones.get(0), one.route("", "", 1));
    }

    @Test public void windowsFillTheScreen() {
        for (int[] size : new int[][]{{1280, 720}, {720, 1280}}) for (int n = 2; n <= 9; n++) {
            java.util.Set<String> spots = new java.util.HashSet<>();
            for (int i = 0; i < n; i++) {
                int[] t = Fleet.tile(i, n, size[0], size[1]);
                assertTrue(t[0] >= 0 && t[1] >= 0 && t[2] <= size[0] && t[3] <= size[1] && t[2] - t[0] >= 200);
                assertTrue("no overlap", spots.add(t[0] + "," + t[1]));
            }
        }
        assertArrayEquals(new int[]{640, 360, 1280, 720}, Fleet.tile(3, 4, 1280, 720));
    }

    @Rule public TemporaryFolder sd = new TemporaryFolder();

    private String installed(String folder) throws Exception {
        String[] names = new File(sd.getRoot(), folder).list();
        Arrays.sort(names);
        return Arrays.toString(names);
    }

    @Test public void installsIntoDeltaFolder() throws Exception {
        sd.newFolder("Delta", "Autoexecute"); sd.newFolder("Delta", "Scripts"); sd.newFolder("Download");
        assertEquals(1, ScriptInstaller.install(sd.getRoot(), "com.roblox.client", "one").size());
        assertEquals("[VipRejoin.lua, VipRejoin.txt]", installed("Delta/Autoexecute"));
        ScriptInstaller.install(sd.getRoot(), "com.roblox.client", "two");
        assertEquals("two", new String(Files.readAllBytes(new File(sd.getRoot(), "Delta/Autoexecute/VipRejoin.lua").toPath())));
    }

    @Test public void matchesYourOtherScripts() throws Exception {
        sd.newFolder("Delta", "Autoexecute"); sd.newFolder("Delta", "Scripts");
        sd.newFile("Delta/Scripts/atlas.txt"); sd.newFile("Delta/Autoexecute/mentrice.txt");
        ScriptInstaller.install(sd.getRoot(), "com.roblox.client", "x");
        assertEquals("[VipRejoin.txt, mentrice.txt]", installed("Delta/Autoexecute"));
    }

    @Test public void findsOtherPlaces() throws Exception {
        assertEquals("no Delta at all", 0, ScriptInstaller.install(sd.getRoot(), "com.roblox.client", "x").size());
        sd.newFolder("Android", "data", "com.roblox.client", "files", "delta", "autoexec");
        assertEquals(1, ScriptInstaller.install(sd.getRoot(), "com.roblox.client", "x").size());
        assertEquals(0, ScriptInstaller.install(sd.getRoot(), "com.other", "x").size());
        sd.newFolder("Delta");
        assertEquals("makes the folder", 1, ScriptInstaller.install(sd.getRoot(), "com.other", "x").size());
        assertTrue(new File(sd.getRoot(), "Delta/Autoexecute/VipRejoin.lua").isFile());
    }

    @Test public void server() throws Exception {
        List<String> got = new CopyOnWriteArrayList<>();
        SignalServer s = new SignalServer((name, session, user) -> got.add(name + session + user));
        s.start();
        for (String path : new String[]{"loading", "alive", "kicked", "frozen", "nope"}) {
            HttpURLConnection c = (HttpURLConnection) new URL("http://127.0.0.1:8765/" + path + (path.equals("alive") ? "?s=12&u=Bob_1" : "")).openConnection();
            assertEquals(path.equals("nope") ? 404 : 200, c.getResponseCode());
        }
        s.quit();
        s.join(3000);
        assertFalse(s.isAlive());
        assertEquals("[loading, alive12Bob_1, kicked, frozen]", got.toString());
    }
}
