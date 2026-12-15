// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.plugin;

import com.botmaker.core.run.claims.RunRegistry.LiveRun;
import com.botmaker.plugin.api.run.RunWatcher;
import com.botmaker.plugin.api.run.ViewedRun;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The open bot's going runs, oldest first, and a watch's telemetry kept to its own run. */
class HostRunsGoingTest {

    private static final String BOT = "/home/me/BotMakerProjects/Farm";
    private static final String OTHER = "/home/me/BotMakerProjects/Mine";
    private static final HostRuns.Requests NOTHING = new HostRuns.Requests() {
        @Override public void start() { }
        @Override public void stop() { }
        @Override public void status(String message) { }
        @Override public void startEntry(String title, String mainClass, String arguments, List<String> pins) { }
    };

    @AfterEach
    void clear() {
        HostRuns.clear();
    }

    @Test
    void onlyOpenBotsRuns() {
        List<ViewedRun> going = HostRuns.going(List.of(run("r1", BOT, 10), run("r2", OTHER, 5),
                run("r3", BOT, 20)), BOT);
        assertEquals(List.of("r1", "r3"), going.stream().map(ViewedRun::id).toList());
        assertEquals("Farm", going.getFirst().bot());
    }

    @Test
    void oldestFirst() {
        List<ViewedRun> going = HostRuns.going(List.of(run("late", BOT, 30), run("b", BOT, 10),
                run("a", BOT, 10)), BOT);
        assertEquals(List.of("a", "b", "late"), going.stream().map(ViewedRun::id).toList());
    }

    @Test
    void watchHearsOnlyItsRunsTelemetry() throws Exception {
        HostRuns runs = HostRuns.install(NOTHING, OptionalLong::empty, null);
        runs.serveGoing(() -> List.of(new ViewedRun("r1", "Farm"), new ViewedRun("r2", "Farm")), null, null);
        List<String> heard = new ArrayList<>();
        AutoCloseable watch = runs.watch("r1", new RunWatcher() {
            @Override
            public void telemetry(byte[] frame) {
                heard.add(new String(frame));
            }
        });
        runs.telemetry("r2", false, "two".getBytes());
        runs.telemetry("r1", false, "one".getBytes());
        watch.close();
        runs.telemetry("r1", false, "after".getBytes());
        assertEquals(List.of("one"), heard);
    }

    /** A registry read that fails ends no watch; the run's own end, read next, does. */
    @Test
    void unreadableRegistryKeepsWatches() throws Exception {
        HostRuns runs = HostRuns.install(NOTHING, OptionalLong::empty, null);
        AtomicInteger reads = new AtomicInteger();
        runs.serveGoing(() -> switch (reads.incrementAndGet()) {
            case 1, 2 -> List.of(new ViewedRun("r1", "Farm"));
            case 3 -> throw new IllegalStateException("half written");
            default -> List.of();
        }, null, null);
        AtomicInteger ended = new AtomicInteger();
        runs.watch("r1", new RunWatcher() {
            @Override
            public void ended() {
                ended.incrementAndGet();
            }
        });
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(6);
        while (reads.get() < 3 && System.nanoTime() < until) Thread.sleep(20);
        assertEquals(0, ended.get());
        while (ended.get() == 0 && System.nanoTime() < until) Thread.sleep(20);
        assertEquals(1, ended.get());
    }

    @Test
    void notGoingIsEndedAtOnce() {
        HostRuns runs = HostRuns.install(NOTHING, OptionalLong::empty, null);
        int[] ended = {0};
        runs.watch("gone", new RunWatcher() {
            @Override
            public void ended() {
                ended[0]++;
            }
        });
        assertEquals(1, ended[0]);
    }

    private static LiveRun run(String id, String bot, long started) {
        LiveRun self = LiveRun.ofThisProcess(id, bot, List.of());
        return new LiveRun(id, bot, self.pid(), started, List.of(), List.of(), Map.of());
    }
}
