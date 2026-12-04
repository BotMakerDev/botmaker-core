// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run.locks;

import com.botmaker.core.run.claims.RunRegistry;
import com.botmaker.core.run.claims.RunRegistry.LiveRun;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LockRegistryTest {

    @TempDir
    Path dir;

    private static TakenLock lock(int capacity, String... axisValues) {
        List<ScopeKey.Part> parts = new ArrayList<>();
        for (int i = 0; i < axisValues.length; i += 2) {
            parts.add(new ScopeKey.Part("sdk.HostAxis", axisValues[i], axisValues[i + 1]));
        }
        return new TakenLock(new ScopeKey(parts), capacity);
    }

    private RunRegistry registry() {
        return new RunRegistry(dir, RunRegistry.Alive.PROCESSES);
    }

    /** A live run of {@code bot} holding nothing yet. */
    private static LiveRun run(String runId, String bot) {
        return LiveRun.ofThisProcess(runId, bot, List.of(), List.of());
    }

    @Test
    void capacityTwoAdmitsTwo() {
        RunRegistry registry = registry();
        LockRegistry locks = new LockRegistry(registry);
        TakenLock world = lock(2, "WORLD", "w1");
        for (String id : List.of("r1", "r2", "r3")) registry.hold(run(id, "farm"));

        assertInstanceOf(LockRegistry.Taken.class, locks.take("r1", List.of(world)));
        assertInstanceOf(LockRegistry.Taken.class, locks.take("r2", List.of(world)));
        LockRegistry.Busy busy = assertInstanceOf(LockRegistry.Busy.class, locks.take("r3", List.of(world)));
        assertEquals("(WORLD=w1)", busy.lock().words());
        assertInstanceOf(LockRegistry.Taken.class, locks.take("r1", List.of(world)), "held already: granted");
    }

    @Test
    void aScopeBuiltInAnotherOrderIsTheSameLock() {
        RunRegistry registry = registry();
        LockRegistry locks = new LockRegistry(registry);
        registry.hold(run("r1", "farm"));
        registry.hold(run("r2", "farm"));

        assertEquals(lock(1, "WORLD", "w1", "ACCOUNT", "a7"), lock(1, "ACCOUNT", "a7", "WORLD", "w1"));
        locks.take("r1", List.of(lock(1, "WORLD", "w1", "ACCOUNT", "a7")));
        assertInstanceOf(LockRegistry.Busy.class, locks.take("r2", List.of(lock(1, "ACCOUNT", "a7", "WORLD", "w1"))));
    }

    @Test
    void sameShapeOtherValueFree() {
        RunRegistry registry = registry();
        LockRegistry locks = new LockRegistry(registry);
        registry.hold(run("r1", "farm"));
        registry.hold(run("r2", "farm"));

        assertInstanceOf(LockRegistry.Taken.class,
                locks.take("r1", List.of(lock(1, "WORLD", "w1", "ACCOUNT", "alice"))));
        assertInstanceOf(LockRegistry.Taken.class,
                locks.take("r2", List.of(lock(1, "WORLD", "w1", "ACCOUNT", "bob"))));
        assertInstanceOf(LockRegistry.Busy.class,
                locks.take("r2", List.of(lock(1, "WORLD", "w1", "ACCOUNT", "alice"))));
    }

    @Test
    void acrossBots() {
        RunRegistry registry = registry();
        LockRegistry locks = new LockRegistry(registry);
        registry.hold(run("r1", "farm"));
        registry.hold(run("r2", "arena"));
        TakenLock pointer = lock(1, "POINTER", "this-pc");

        assertInstanceOf(LockRegistry.Taken.class, locks.take("r1", List.of(pointer)));
        LockRegistry.Busy busy = assertInstanceOf(LockRegistry.Busy.class, locks.take("r2", List.of(pointer)));
        assertEquals("farm", busy.holder().orElseThrow().bot());
        assertTrue(registry.hold(LiveRun.ofThisProcess("r3", "arena", List.of(), List.of(pointer))).isPresent(),
                "a row that brings it is refused too");
    }

    @Test
    void freedAtEnd() {
        RunRegistry registry = registry();
        LockRegistry locks = new LockRegistry(registry);
        TakenLock instance = lock(1, "INSTANCE", "i1");
        registry.hold(run("r1", "farm"));
        registry.hold(run("r2", "farm"));
        locks.take("r1", List.of(instance));

        registry.release("r1");
        assertInstanceOf(LockRegistry.Taken.class, locks.take("r2", List.of(instance)), "the run's end frees it");
        locks.release("r2", instance);
        assertTrue(registry.live().stream().allMatch(live -> live.locks().isEmpty()), "and a release frees it");
    }

    @Test
    void aCalledRunIsLentItsCallersLock() {
        RunRegistry registry = registry();
        LockRegistry locks = new LockRegistry(registry);
        TakenLock pointer = lock(1, "POINTER", "this-pc");
        registry.hold(LiveRun.ofThisProcess("top", "farm", List.of(), List.of(pointer)));
        registry.hold(LiveRun.calledBy("child", "sign-in", List.of(), List.of(), "top"));

        assertInstanceOf(LockRegistry.Taken.class, locks.take("child", List.of(pointer)));
        assertTrue(registry.live().stream().filter(live -> live.runId().equals("child")).findFirst().orElseThrow()
                .locks().isEmpty(), "lent, not taken: it stays the caller's");
    }
}
