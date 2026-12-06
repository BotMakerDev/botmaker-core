// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.plugin;

import com.botmaker.plugin.api.assist.Describe;
import com.botmaker.plugin.api.run.Pin;
import com.botmaker.plugin.api.run.RunEntry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HostRunsTest {

    public static final class Explore {
        public static void main(String[] args) {
        }
    }

    private static final RunEntry EXPLORE = RunEntry.of("Keep exploring", Explore::main).offBar();

    /** What the host was asked, one line per ask. */
    private final List<String> asked = new ArrayList<>();

    private final HostRuns.Requests requests = new HostRuns.Requests() {
        @Override
        public void start() {
            asked.add("start");
        }

        @Override
        public void startEntry(String title, String mainClass, String arguments, List<String> pins) {
            asked.add(("entry " + title + " " + mainClass + " " + arguments).strip()
                    + (pins.isEmpty() ? "" : " pinned " + String.join(",", pins)));
        }

        @Override
        public void stop() {
            asked.add("stop");
        }

        @Override
        public void status(String message) {
            asked.add("status " + message);
        }
    };

    private HostRuns runs(boolean declared) {
        return HostRuns.install(requests, OptionalLong::empty, null, entry -> declared && entry.equals(EXPLORE));
    }

    @AfterEach
    void clear() {
        HostRuns.clear();
    }

    @Test
    void startEntryAsksTheHost() {
        runs(true).start(EXPLORE);
        assertEquals(List.of("entry Keep exploring " + Explore.class.getName()), asked);
    }

    @Test
    void anEntrysPinsReachTheHost() {
        runs(true).start(EXPLORE, Map.of(), List.of(Pin.written("place=ld-1")));
        assertEquals(List.of("entry Keep exploring " + Explore.class.getName() + " pinned place=ld-1"), asked);
    }

    @Test
    void aWrittenPinIsHandedOnAsItsUserWroteIt() {
        assertEquals(Optional.of("place=ld-1"), HostRuns.written(Pin.written(" place=ld-1 "), null));
    }

    /** A run's arguments: what it explores toward, optional. */
    public record Toward(@Describe(value = "the goal", optional = true) String goal) {}

    private static final RunEntry TOWARD = RunEntry.of("Keep exploring", Explore::main).takes(Toward.class).offBar();

    @Test
    void anEntrysArgumentsReachTheHostAsTheirText() {
        runs(true).start(TOWARD, Map.of("goal", "sign in"));
        assertEquals(List.of("entry Keep exploring " + Explore.class.getName() + " "
                + TOWARD.arguments(Map.of("goal", "sign in"))), asked);
    }

    @Test
    void anArgumentTheEntryDoesNotTakeIsRefused() {
        runs(true).start(TOWARD, Map.of("budget", 3));
        assertEquals(1, asked.size());
        assertTrue(asked.getFirst().startsWith("status Can't start Keep exploring: "), asked.getFirst());
    }

    @Test
    void undeclaredEntryIsRefused() {
        runs(false).start(EXPLORE);
        assertEquals(1, asked.size());
        assertTrue(asked.getFirst().startsWith("status Can't start Keep exploring"), asked.getFirst());
    }

    @Test
    void refusedWhileRunning() {
        HostRuns runs = runs(true);
        runs.ran(true);
        runs.start(EXPLORE);
        assertEquals(1, asked.size());
        assertTrue(asked.getFirst().contains("a run is going"), asked.getFirst());
    }
}
