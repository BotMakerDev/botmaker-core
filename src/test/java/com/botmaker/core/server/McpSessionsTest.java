// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.server;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;

class McpSessionsTest {

    private static final Path A = Path.of("/bots/a");
    private static final Path B = Path.of("/bots/b");

    private final Settable clock = new Settable();
    private final McpSessions sessions = new McpSessions(clock);

    @Test
    void aSessionsBotsAreHeldForTheOthersOnly() {
        sessions.opened("one", A);
        sessions.opened("one", B);

        assertEquals(List.of(), sessions.heldByOthers("one"));
        assertEquals(List.of(A, B), sessions.heldByOthers("two"));
        assertEquals(List.of(A, B), sessions.heldByOthers(null));
        assertEquals(Optional.of(B), sessions.current("one"), "the one opened last");
        assertEquals(Optional.empty(), sessions.current("two"));
    }

    @Test
    void aSessionUnseenPastItsTimeHoldsNothing() {
        sessions.opened("one", A);
        clock.pass(Duration.ofSeconds(29));
        assertEquals(List.of(A), sessions.heldByOthers(null));
        clock.pass(Duration.ofSeconds(2));
        assertEquals(List.of(), sessions.heldByOthers(null));
        assertEquals(Optional.of(A), sessions.current("one"), "its calls still go to its bot");
        sessions.seen("one");
        assertEquals(List.of(A), sessions.heldByOthers(null), "seen again, it holds it again");
    }

    @Test
    void anEndedSessionIsForgotten() {
        sessions.opened("one", A);
        sessions.ended("one");
        assertEquals(List.of(), sessions.heldByOthers(null));
        assertEquals(Optional.empty(), sessions.current("one"));
    }

    @Test
    void aBotClosedUnderASessionStaysItsCurrentOne() {
        sessions.opened("one", A);
        sessions.closed(A);
        assertEquals(List.of(), sessions.heldByOthers(null));
        assertEquals(Optional.of(A), sessions.current("one"), "an unnamed call is refused, never moved");
    }

    @Test
    void aSessionThatLetsItsBotGoOrFollowsStudioHasNoCurrentOne() {
        sessions.opened("one", A);
        sessions.released("one", A);
        assertEquals(List.of(), sessions.heldByOthers(null));
        assertEquals(Optional.empty(), sessions.current("one"));

        sessions.opened("one", B);
        sessions.follow("one");
        assertEquals(Optional.empty(), sessions.current("one"));
        assertEquals(List.of(B), sessions.heldByOthers(null), "it still holds what it opened");
    }

    @Test
    void aCallWithNoSessionHoldsNothing() {
        sessions.opened(null, A);
        sessions.seen(null);
        sessions.released(null, A);
        sessions.follow(null);
        sessions.ended(null);
        assertEquals(List.of(), sessions.heldByOthers(null));
        assertEquals(Optional.empty(), sessions.current(null));
    }

    private static final class Settable extends Clock {
        private Instant now = Instant.parse("2026-11-30T12:00:00Z");

        void pass(Duration time) {
            now = now.plus(time);
        }

        @Override
        public Instant instant() {
            return now;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }
    }
}
