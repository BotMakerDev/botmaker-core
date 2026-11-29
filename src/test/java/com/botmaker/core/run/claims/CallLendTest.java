// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run.claims;

import com.botmaker.core.run.claims.RunRegistry.LiveRun;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A call is lent what its callers hold (plan {@code 2026-11-29-bot-calls-local.md} phase 7). */
class CallLendTest {

    @TempDir
    Path dir;

    @Test
    void aLendGivesTheParentsPlace() {
        RunRegistry registry = new RunRegistry(dir.resolve("live"), RunRegistry.Alive.PROCESSES);
        registry.hold(LiveRun.ofThisProcess("parent", "caller", List.of()));
        registry.hold(LiveRun.calledBy("child", "callee", List.of(), List.of(), "parent"));
        registry.hold(LiveRun.calledBy("grandchild", "deeper", List.of(), List.of(), "child"));
        registry.hold(LiveRun.ofThisProcess("stranger", "other", List.of()));
        assertTrue(registry.claim("parent", "desk:1"));

        assertTrue(registry.claim("child", "desk:1"), "the caller's place is its call's");
        assertTrue(registry.claim("grandchild", "desk:1"), "and its call's call's");
        assertFalse(registry.claim("stranger", "desk:1"), "never another run's");
        assertEquals(List.of(), registry.live().stream().filter(run -> run.runId().equals("child")).findFirst()
                .orElseThrow().claims(), "lent, not taken: it stays the caller's");

        registry.release("child");
        assertFalse(registry.claim("stranger", "desk:1"), "the caller holds it still");
    }

    @Test
    void aCallerHoldsWhatItsCallClaims() {
        RunRegistry registry = new RunRegistry(dir.resolve("live"), RunRegistry.Alive.PROCESSES);
        registry.hold(LiveRun.ofThisProcess("parent", "caller", List.of()));
        registry.hold(LiveRun.calledBy("child", "callee", List.of(), List.of(), "parent"));
        assertTrue(registry.claim("child", "phone:2"));
        assertFalse(registry.claim("parent", "phone:2"), "a call's own claim is its own while it runs");
        registry.release("child");
        assertTrue(registry.claim("parent", "phone:2"));
    }
}
