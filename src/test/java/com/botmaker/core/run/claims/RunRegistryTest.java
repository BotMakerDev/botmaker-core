// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run.claims;

import com.botmaker.core.run.claims.RunRegistry.Hold;
import com.botmaker.core.run.claims.RunRegistry.LiveRun;
import com.botmaker.core.run.locks.LockRegistry;
import com.botmaker.core.run.locks.TakenLock;
import com.botmaker.shared.ipc.TelemetryEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RunRegistryTest {

    private static final String ACCOUNT = "com.refbot.params.bot.Farm#account";
    private static final String INSTANCE = "com.botmaker.sdk.Sdk#instance";
    private static final String SDK = "com.github.BotMakerDev:botmaker-sdk";

    @TempDir
    Path dir;

    private RunRegistry registry() {
        return new RunRegistry(dir, RunRegistry.Alive.PROCESSES);
    }

    private static LiveRun run(String id, String bot, Hold... holds) {
        return LiveRun.ofThisProcess(id, bot, List.of(holds));
    }

    /** A clock the test moves. */
    private static final class Moving extends Clock {
        private Instant now = Instant.parse("2026-12-06T18:00:00Z");

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    @Test
    void aRunRestsWhatItOrItsCallerHoldsUntilItsTimeAndAPastRestIsDropped() throws IOException {
        Moving clock = new Moving();
        RunRegistry registry = new RunRegistry(dir, RunRegistry.Alive.PROCESSES, clock);
        Hold main = Hold.bot("farm", ACCOUNT, "GameAccount.MAIN");
        assertTrue(registry.hold(run("r1", "farm", main)).isEmpty());
        assertTrue(registry.hold(LiveRun.calledBy("r2", "helper", List.of(), List.of(), "r1")).isEmpty());

        assertTrue(registry.rest("r1", List.of("type:x.Nothing"), clock.now.plusSeconds(60), "why").isEmpty(),
                "it holds nothing for that parameter");
        assertTrue(registry.rest("gone", List.of(ACCOUNT), clock.now.plusSeconds(60), "why").isEmpty(),
                "a run that is not live rests nothing");

        RunRegistry.Rest rest = registry.rest("r2", List.of("type:x.Nothing", ACCOUNT),
                clock.now.plus(Duration.ofHours(3)), "Google locked it").getFirst();
        assertTrue(rest.rests(main), "a called run rests its caller's hold");
        assertEquals("helper", rest.bot());
        assertEquals(List.of(rest), registry.rests());
        // A second rest of the same element replaces the first.
        RunRegistry.Rest again = registry.rest("r1", List.of(ACCOUNT), clock.now.plus(Duration.ofHours(1)), "again")
                .getFirst();
        assertEquals(List.of(again), registry.rests());
        assertTrue(registry.live().stream().map(LiveRun::runId).toList().containsAll(List.of("r1", "r2")),
                "the rests file is not read as a run");

        clock.now = clock.now.plus(Duration.ofHours(2));
        assertTrue(registry.rests().isEmpty(), "past its time");
        assertEquals("[]", Files.readString(dir.resolve(".rests")), "dropped from the file");
    }

    @Test
    void clearEndsOneRestByItsIdOrEveryRest() {
        RunRegistry registry = registry();
        Hold main = Hold.bot("farm", ACCOUNT, "GameAccount.MAIN");
        Hold alt = Hold.bot("farm", ACCOUNT, "GameAccount.ALT");
        Hold instance = Hold.plugin(SDK, INSTANCE, "Place.of(\"one\")");
        Hold mail = Hold.plugin(SDK, "type:x.GoogleAccount", "GoogleAccount.of(\"jane.doe@example.com\")");
        Hold work = Hold.plugin(SDK, "type:x.GoogleAccount", "GoogleAccount.of(\"work@example.com\")");
        assertTrue(registry.hold(run("r1", "farm", main, instance)).isEmpty());
        assertTrue(registry.hold(run("r2", "farm", alt, mail, work)).isEmpty());
        Instant later = Instant.now().plus(Duration.ofHours(1));
        RunRegistry.Rest first = registry.rest("r1", List.of(ACCOUNT), later, "a").getFirst();
        registry.rest("r1", List.of(INSTANCE), later, "b").getFirst();
        registry.rest("r2", List.of(ACCOUNT), later, "c").getFirst();
        List<RunRegistry.Rest> both = registry.rest("r2", List.of("type:x.GoogleAccount"), later, "locked");
        assertEquals(2, both.size(), "every element held under the key rests");
        assertTrue(both.getFirst().words().startsWith("GoogleAccount.of(\"j…@example.com\") rests until "),
                both.getFirst().words());

        assertTrue(registry.clear(Optional.of("nope")).isEmpty());
        assertEquals(List.of(first), registry.clear(Optional.of(first.id())));
        assertEquals(4, registry.rests().size());
        assertEquals(4, registry.clear(Optional.empty()).size());
        assertTrue(registry.rests().isEmpty());
    }

    @Test
    void aHeldElementIsRefusedUntilItsRunIsReleased() {
        RunRegistry registry = registry();
        assertTrue(registry.hold(run("r1", "farm", Hold.bot("farm", ACCOUNT, "GameAccount.MAIN"))).isEmpty());

        var conflict = registry.hold(run("r2", "farm", Hold.bot("farm", ACCOUNT, "GameAccount.MAIN")));
        assertTrue(conflict.isPresent());
        assertEquals("r1", conflict.get().by().orElseThrow().runId());
        assertEquals("GameAccount.MAIN is held by a run of farm (r1)", conflict.get().words());
        assertTrue(registry.hold(run("r3", "farm", Hold.bot("farm", ACCOUNT, "GameAccount.ALT"))).isEmpty());

        registry.release("r1");
        assertTrue(registry.hold(run("r2", "farm", Hold.bot("farm", ACCOUNT, "GameAccount.MAIN"))).isEmpty());
        assertEquals(List.of("r2", "r3"), registry.live().stream().map(LiveRun::runId).toList());
    }

    @Test
    void aLockARowHoldsIsRefusedToAnotherRowAndGrantedToItsOwnTake() {
        RunRegistry registry = registry();
        TakenLock pointer = DealerTest.lock("POINTER", "this-pc", 1);
        Hold desktop = Hold.plugin(SDK, INSTANCE, "Place.desktop()").sharedBy(Integer.MAX_VALUE);
        assertTrue(registry.hold(LiveRun.ofThisProcess("r1", "Firestone", List.of(desktop), List.of(pointer)))
                .isEmpty());

        var conflict = registry.hold(LiveRun.ofThisProcess("r2", "Arena", List.of(desktop), List.of(pointer)));
        assertEquals("(POINTER=this-pc) is held by a run of Firestone (r1)", conflict.orElseThrow().words());
        assertTrue(registry.hold(run("r3", "Arena", desktop)).isEmpty(), "a run that posts its input shares it");
        LockRegistry locks = new LockRegistry(registry);
        assertInstanceOf(LockRegistry.Taken.class, locks.take("r1", List.of(pointer)), "what it was dealt");
        assertInstanceOf(LockRegistry.Busy.class, locks.take("r3", List.of(pointer)),
                "another run's take-over is refused");

        registry.release("r1");
        assertInstanceOf(LockRegistry.Taken.class, locks.take("r3", List.of(pointer)));
        assertTrue(registry.hold(LiveRun.ofThisProcess("r4", "Firestone", List.of(desktop), List.of(pointer)))
                .isPresent(), "a lock taken while running is held too");
    }

    @Test
    void aRefusedRowHoldsNothingAndALiveRunIdIsRefused() {
        RunRegistry registry = registry();
        registry.hold(run("r1", "farm", Hold.bot("farm", ACCOUNT, "\"b\"")));
        assertTrue(registry.hold(run("r2", "farm", Hold.bot("farm", ACCOUNT, "\"a\""),
                Hold.bot("farm", ACCOUNT, "\"b\""))).isPresent());
        assertTrue(registry.hold(run("r3", "farm", Hold.bot("farm", ACCOUNT, "\"a\""))).isEmpty());
        assertThrows(IllegalStateException.class, () -> registry.hold(run("r1", "farm")));
    }

    @Test
    void anElementSharedByEachIsHeldByThatManyRuns() {
        RunRegistry registry = registry();
        Hold hero = Hold.bot("farm", "com.refbot.params.bot.Farm#team", "Hero.CYRA").sharedBy(2);
        assertTrue(registry.hold(run("r1", "farm", hero)).isEmpty());
        assertTrue(registry.hold(run("r2", "farm", hero)).isEmpty());
        assertTrue(registry.hold(run("r3", "farm", hero)).isPresent());
    }

    @Test
    void theSmallestShareAnyHoldAllowsIsTheLimitAndEveryHoldCounts() {
        RunRegistry registry = registry();
        Hold alone = Hold.bot("farm", ACCOUNT, "GameAccount.MAIN");
        registry.hold(run("r1", "farm", alone));
        assertTrue(registry.hold(run("r2", "farm", alone.sharedBy(2))).isPresent(), "r1 holds it alone");

        Hold hero = Hold.bot("farm", ACCOUNT, "Hero.CYRA").sharedBy(2);
        var twice = registry.hold(run("r3", "farm", hero, hero, hero));
        assertEquals("The row asks for Hero.CYRA more often than it may be held", twice.orElseThrow().words());
        assertTrue(registry.hold(run("r4", "farm", hero, hero)).isEmpty());
        assertTrue(registry.hold(run("r5", "farm", hero)).isPresent(), "r4 holds both");
    }

    @Test
    void anotherVersionsRunIsKeptAndAFileThatIsNoRunIsDropped() throws IOException {
        RunRegistry registry = registry();
        registry.hold(run("r1", "farm", Hold.bot("farm", ACCOUNT, "GameAccount.MAIN")));
        Path file = dir.resolve("r1.json");
        Files.writeString(file, Files.readString(file).replaceFirst("\\{", "{\"later\":true,"));
        Files.writeString(dir.resolve("torn.json"), "{\"runId\":");

        assertEquals(List.of("r1"), registry.live().stream().map(LiveRun::runId).toList());
        assertFalse(Files.exists(dir.resolve("torn.json")));
    }

    @Test
    void twoBotsAreRefusedOneSdkInstanceButNotEachOthersOwnPools() {
        RunRegistry registry = registry();
        assertTrue(registry.hold(run("r1", "farm", Hold.plugin(SDK, INSTANCE, "Instances.LDPLAYER_1"),
                Hold.bot("farm", ACCOUNT, "\"main\""))).isEmpty());

        var conflict = registry.hold(run("r2", "arena", Hold.plugin(SDK, INSTANCE, "Instances.LDPLAYER_1")));
        assertTrue(conflict.isPresent());
        assertEquals("farm", conflict.get().by().orElseThrow().bot());
        assertTrue(registry.hold(run("r3", "arena", Hold.plugin(SDK, INSTANCE, "Instances.LDPLAYER_2"),
                Hold.bot("arena", ACCOUNT, "\"main\""))).isEmpty());
    }

    @Test
    void aHeldRunIsLiveWithNothingHeldUntilItIsClosed() {
        RunRegistry registry = registry();
        HeldRun held = HeldRun.open(registry, "farm").orElseThrow();
        LiveRun live = registry.live().getFirst();
        assertEquals(held.runId(), live.runId());
        assertEquals(List.of(), live.holds());
        assertEquals(dir.toAbsolutePath().normalize(), held.registry());

        held.movedTo(ProcessHandle.current());
        assertTrue(registry.claim(held.runId(), "k"));
        held.close();
        held.close();
        assertEquals(List.of(), registry.live());
    }

    @Test
    void aDealtRunsHandleNamesItsRunAndNeverFreesIt() {
        // A run of several is held by PooledRuns until its process ends: the handle its calls go by frees nothing.
        RunRegistry registry = registry();
        HeldRun owner = HeldRun.open(registry, "farm").orElseThrow();
        HeldRun dealt = HeldRun.dealt(registry, owner.runId());
        assertEquals(owner.runId(), dealt.runId());

        dealt.close();
        assertEquals(List.of(owner.runId()), registry.live().stream().map(LiveRun::runId).toList());
    }

    @Test
    void aClaimIsRefusedToAnotherRunAndFreedWithItsRun() {
        RunRegistry registry = registry();
        registry.hold(run("r1", "farm"));
        registry.hold(run("r2", "farm"));

        assertTrue(registry.claim("r1", "\"guild-7\""));
        assertTrue(registry.claim("r1", "\"guild-7\""));
        assertFalse(registry.claim("r2", "\"guild-7\""));
        assertFalse(registry.claim("gone", "\"other\""));

        registry.unclaim("r1", "\"guild-7\"");
        assertTrue(registry.claim("r2", "\"guild-7\""));
        registry.release("r2");
        assertTrue(registry.claim("r1", "\"guild-7\""));
    }

    @Test
    void aRunWhoseProcessIsGoneIsDropped() throws Exception {
        Process child = child("hold-and-exit", "dead", "GameAccount.MAIN");
        assertTrue(child.waitFor(60, TimeUnit.SECONDS), "the child ends");
        assertEquals(0, child.exitValue());
        assertTrue(Files.exists(dir.resolve("dead.json")), "the child held its row");

        RunRegistry registry = registry();
        assertEquals(List.of(), registry.live());
        assertFalse(Files.exists(dir.resolve("dead.json")));
        assertTrue(registry.hold(run("r1", "farm", Hold.bot("farm", ACCOUNT, "GameAccount.MAIN"))).isEmpty());
    }

    @Test
    void aRowMovedToTheRunsProcessGoesWithIt() throws Exception {
        RunRegistry registry = registry();
        registry.hold(run("r1", "farm", Hold.bot("farm", ACCOUNT, "GameAccount.MAIN")));
        Process child = new ProcessBuilder(java(), "-version").redirectErrorStream(true).start();
        boolean moved = registry.locked(locked -> locked.moveTo("r1", child.toHandle()));
        assertTrue(moved);
        child.getInputStream().readAllBytes();
        assertTrue(child.waitFor(60, TimeUnit.SECONDS));
        assertEquals(List.of(), registry.live());
    }

    @Test
    void twoProcessesAtOnceNeverHoldOneElementTwice() throws Exception {
        Process child = child("race", "child", "-");
        try (BufferedReader out = new BufferedReader(new InputStreamReader(child.getInputStream(),
                StandardCharsets.UTF_8));
             Writer in = child.outputWriter(StandardCharsets.UTF_8)) {
            assertEquals("ready", out.readLine());
            in.write("go\n");
            in.flush();
            race(new RunRegistry(dir, RunRegistry.Alive.PROCESSES), "parent");
            assertEquals("done", out.readLine());

            List<LiveRun> live = registry().live();
            Map<String, Long> byElement = live.stream()
                    .collect(Collectors.groupingBy(run -> run.holds().getFirst().element(), Collectors.counting()));
            assertEquals(RACED, byElement.size(), "every element dealt");
            assertTrue(byElement.values().stream().allMatch(count -> count == 1), "none twice: " + byElement);
        } finally {
            child.destroy();
            child.waitFor(60, TimeUnit.SECONDS);
        }
    }

    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10, 7};
    private static final String CAPTCHA = "com.example:captcha-plugin";

    private static TelemetryEvent.Status waiting(String plugin, String headline) {
        return new TelemetryEvent.Status(plugin, headline, 0, 0, List.of(),
                List.of(new TelemetryEvent.Status.Picture(PNG, "")), true);
    }

    /** Each run keeps each plugin's status apart, its pictures as files; a later status replaces its plugin's own. */
    @Test
    void twoPluginsOfTwoRunsKeepTheirOwnStatuses() throws IOException {
        RunRegistry registry = registry();
        registry.hold(run("r1", "farm"));
        registry.hold(run("r2", "farm"));

        StoredStatus first = registry.status("r1", SDK, waiting(SDK, "Type the code")).orElseThrow();
        registry.status("r1", CAPTCHA, waiting(CAPTCHA, "Pick the tiles"));
        registry.status("r2", SDK, waiting(SDK, "Approve on the phone"));
        StoredStatus second = registry.status("r1", SDK, waiting(SDK, "Type the new code")).orElseThrow();

        Map<String, LiveRun> live = registry.live().stream().collect(Collectors.toMap(LiveRun::runId, r -> r));
        assertEquals(List.of(SDK, CAPTCHA), List.copyOf(live.get("r1").statuses().keySet()));
        assertEquals("Type the new code", live.get("r1").statuses().get(SDK).headline());
        assertEquals("Approve on the phone", live.get("r2").statuses().get(SDK).headline());
        assertTrue(live.get("r1").waits());
        assertFalse(Files.exists(first.pictures().getFirst().in(dir).orElseThrow()), "the replaced picture is gone");
        assertTrue(Files.isRegularFile(second.pictures().getFirst().in(dir).orElseThrow()));
        assertTrue(registry.status("r9", SDK, waiting(SDK, "Nobody")).isEmpty(), "a run not live keeps nothing");

        assertTrue(registry.status("r1", SDK, TelemetryEvent.Status.none(SDK)).isEmpty());
        assertFalse(Files.exists(second.pictures().getFirst().in(dir).orElseThrow()), "none deletes its pictures");
        assertEquals(List.of(CAPTCHA), List.copyOf(registry.live().stream().filter(r -> r.runId().equals("r1"))
                .findFirst().orElseThrow().statuses().keySet()));
    }

    /** A run released takes its pictures with it; another run's stay. */
    @Test
    void aReleasedRunsPicturesAreDeleted() throws IOException {
        RunRegistry registry = registry();
        registry.hold(run("r1", "farm"));
        registry.hold(run("r2", "farm"));
        Path mine = registry.status("r1", SDK, waiting(SDK, "Type the code")).orElseThrow().pictures().getFirst()
                .in(dir).orElseThrow();
        Path theirs = registry.status("r2", SDK, waiting(SDK, "Type the code")).orElseThrow().pictures().getFirst()
                .in(dir).orElseThrow();

        registry.release("r1");

        assertFalse(Files.exists(mine));
        assertTrue(Files.exists(theirs));
    }

    /** An entry written before statuses reads with none; a picture no live run names is swept on the next read. */
    @Test
    void anOldEntryReadsWithNoStatusAndAStrayPictureIsSwept() throws IOException {
        LiveRun self = run("old", "farm");
        Files.writeString(dir.resolve("old.json"), "{\"runId\":\"old\",\"bot\":\"farm\",\"pid\":" + self.pid()
                + ",\"startedMillis\":" + self.startedMillis() + ",\"holds\":[],\"claims\":[]}");
        Path stray = Files.write(dir.resolve("gone~0a1b2c3d.png"), PNG);
        Path backup = Files.write(dir.resolve("notes.txt~"), PNG);

        LiveRun old = registry().live().stream().filter(r -> r.runId().equals("old")).findFirst().orElseThrow();

        assertTrue(old.statuses().isEmpty());
        assertFalse(old.waits());
        assertFalse(Files.exists(stray));
        assertTrue(Files.exists(backup), "a file named otherwise is not the registry's to sweep");
    }

    private static final int RACED = 10;

    /** Tries every run of the race in turn; each takes one of {@link #RACED} elements, so some are refused. */
    private static void race(RunRegistry registry, String who) {
        for (int i = 0; i < 4 * RACED; i++) {
            registry.hold(run(who + "-" + i, "farm", Hold.bot("farm", ACCOUNT, "GameAccount.A" + (i % RACED))));
        }
    }

    private Process child(String mode, String id, String element) throws IOException {
        return new ProcessBuilder(java(), "-cp", System.getProperty("java.class.path"), Child.class.getName(),
                dir.toString(), mode, id, element).redirectError(ProcessBuilder.Redirect.INHERIT).start();
    }

    private static String java() {
        return Path.of(System.getProperty("java.home"), "bin", "java").toString();
    }

    /** The other process: holds one row and ends, or races the test's process. */
    public static final class Child {
        public static void main(String[] args) throws IOException {
            RunRegistry registry = new RunRegistry(Path.of(args[0]), RunRegistry.Alive.PROCESSES);
            if (args[1].equals("hold-and-exit")) {
                registry.hold(run(args[2], "farm", Hold.bot("farm", ACCOUNT, args[3])));
                return;
            }
            BufferedReader in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
            System.out.println("ready");
            System.out.flush();
            if (!"go".equals(in.readLine())) return;
            race(registry, args[2]);
            System.out.println("done");
            System.out.flush();
            // Stays alive, its runs with it, until the test has read them and closes this input.
            while (in.readLine() != null) {
                Thread.onSpinWait();
            }
        }
    }
}
