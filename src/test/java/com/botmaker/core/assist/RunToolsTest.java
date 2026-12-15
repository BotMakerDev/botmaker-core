// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.assist;

import com.botmaker.core.event.CoreEvent;
import com.botmaker.core.run.RunEntries;
import com.botmaker.core.run.claims.RunRegistry;
import com.botmaker.core.run.claims.SeveralAsk;
import com.botmaker.core.run.claims.SeveralRuns;
import com.botmaker.plugin.api.assist.Describe;
import com.botmaker.plugin.api.run.RunEntry;
import com.botmaker.plugin.host.PluginCoordinate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** run_bot {runs} over a fake dealing, and a run id on run_state, stop and read_trace (plan run-claims, phase 11). */
class RunToolsTest {

    @TempDir
    Path dir;

    private static final CoreEvent.RunsStarted SEVEN_OF_ELEVEN = new CoreEvent.RunsStarted("t-1",
            "7 of 11 can run: 4 instances missing",
            List.of(new CoreEvent.RunsStarted.Started(1, "r-1", Map.of("Sdk#instance", List.of("Instance.named(\"ld-1\")")),
                            List.of("ld-1 last read other@example.com")),
                    new CoreEvent.RunsStarted.Started(2, "r-2", Map.of(), List.of())),
            List.of("accounts() could not be read"), List.of("Create 4 instances"), false);

    private static final CoreEvent.RunsStarted COUNTED = new CoreEvent.RunsStarted("t-2",
            "1 of 2 can run: 1 instance missing",
            List.of(new CoreEvent.RunsStarted.Started(1, "", Map.of("Sdk#instance", List.of("Instance.named(\"ld-1\")")),
                    List.of())),
            List.of(), List.of("Create 1 instance"), true);

    private static RunTools.Run runs(Integer runs) {
        return new RunTools.Run(null, null, runs, null, null, null, null, null);
    }

    private static RunTools.Run recorded(Integer runs) {
        return new RunTools.Run(null, null, runs, null, null, null, null, CoreEvent.Recording.Look.PLAIN);
    }

    /** A bot whose several runs are dealt {@code started}, its live runs in a registry of the test's own. */
    private final class Fake implements BotRuns {
        final Path project = dir.resolve("farm");
        final RunRegistry registry = new RunRegistry(dir.resolve("live"), (pid, started) -> true);
        SeveralAsk asked;

        @Override
        public Optional<Path> projectDir() {
            return Optional.of(project);
        }

        List<String> pinned;

        @Override
        public String runBot(List<String> pins) {
            pinned = pins;
            return "Started the bot.";
        }

        @Override
        public String runEntry(RunEntries.Declared entry, String arguments, List<String> pins) {
            pinned = pins;
            return "Started " + entry;
        }

        @Override
        public CoreEvent.RunsStarted runSeveral(SeveralAsk ask) {
            asked = ask;
            return ask.how() == SeveralAsk.How.COUNT ? COUNTED : SEVEN_OF_ELEVEN;
        }

        @Override
        public RunRegistry registry() {
            return registry;
        }

        @Override
        public String stop() {
            return "Stopped the run.";
        }
    }

    private static RunLog idleLog() {
        return new RunLog(Clock.systemUTC(), () -> false);
    }

    @Test
    void severalRunsAnswerWhatStartedEachRunItsIdAndOffersOnlyListed() {
        Fake bot = new Fake();
        String answer = RunTools.run(bot, idleLog(), runs(11));
        assertEquals(SeveralAsk.of(11), bot.asked);
        assertTrue(answer.startsWith("7 of 11 can run: 4 instances missing."), answer);
        assertTrue(answer.contains("- run 1, id r-1: Sdk#instance = Instance.named(\"ld-1\")"
                + " ⚠ ld-1 last read other@example.com"), answer);
        assertTrue(answer.contains("- run 2, id r-2\n"), answer);
        assertTrue(answer.contains("Warnings: accounts() could not be read"), answer);
        assertTrue(answer.contains("nothing here runs them): Create 4 instances"), answer);
    }

    @Test
    void severalRunsRefuseAnEntryAWaitAndFewerThanOne() {
        Fake bot = new Fake();
        assertThrows(IllegalArgumentException.class, () -> RunTools.run(bot, idleLog(), runs(0)));
        assertThrows(IllegalArgumentException.class, () -> RunTools.run(bot, idleLog(), runs(SeveralRuns.MOST + 1)));
        assertThrows(IllegalArgumentException.class, () -> RunTools.run(bot, idleLog(),
                new RunTools.Run("Explore map", null, 2, null, null, null, null, null)));
        assertThrows(IllegalArgumentException.class, () -> RunTools.run(bot, idleLog(),
                new RunTools.Run(null, null, 2, null, null, null, "{\"minutes\": 1}", null)));
        assertThrows(IllegalArgumentException.class, () -> RunTools.run(bot, idleLog(),
                new RunTools.Run(null, 30, 2, null, null, null, null, null)));
        assertThrows(IllegalArgumentException.class, () -> RunTools.run(bot, idleLog(),
                new RunTools.Run(null, null, 2, null, null, List.of("5:Sdk#instance=x"), null, null)));
        // A dry run and all or none are a start of several runs' only; one run's pin names run 1 at most.
        assertThrows(IllegalArgumentException.class, () -> RunTools.run(bot, idleLog(),
                new RunTools.Run(null, null, null, true, null, null, null, null)));
        assertThrows(IllegalArgumentException.class, () -> RunTools.run(bot, idleLog(),
                new RunTools.Run(null, null, null, null, null, List.of("2:Sdk#instance=x"), null, null)));
        // The bot's main takes no arguments.
        assertThrows(IllegalArgumentException.class, () -> RunTools.run(bot, idleLog(),
                new RunTools.Run(null, null, null, null, null, null, "{\"minutes\": 1}", null)));
        assertEquals(null, bot.asked);
    }

    @Test
    void aRecordedRunIsTurnedOnBeforeItStartsAndOffAgainWhenItIsRefused() {
        List<Object> order = new ArrayList<>();
        boolean[] refusing = {false};
        BotRuns bot = new BotRuns() {
            @Override
            public Optional<Path> projectDir() {
                return Optional.empty();
            }

            @Override
            public String runBot(List<String> pins) {
                order.add("run");
                if (refusing[0]) throw new IllegalArgumentException("It does not compile.");
                return "Started the bot.";
            }

            @Override
            public String runEntry(RunEntries.Declared entry, String arguments, List<String> pins) {
                throw new AssertionError("no entry is run");
            }

            @Override
            public void record(boolean on, CoreEvent.Recording.Look look) {
                assertEquals(CoreEvent.Recording.Look.PLAIN, look);
                order.add(on);
            }

            @Override
            public CoreEvent.Recording recording() {
                return new CoreEvent.Recording(CoreEvent.Recording.State.ARMED, "", "");
            }

            @Override
            public String stop() {
                throw new AssertionError("nothing is stopped");
            }
        };
        String answer = RunTools.run(bot, idleLog(), recorded(null));
        assertEquals(List.of(true, "run"), order);
        assertTrue(answer.endsWith("The next run is recorded as a video."), answer);

        order.clear();
        refusing[0] = true;
        assertThrows(IllegalArgumentException.class, () -> RunTools.run(bot, idleLog(), recorded(null)));
        assertEquals(List.of(true, "run", false), order);

        order.clear();
        assertThrows(IllegalArgumentException.class, () -> RunTools.run(bot, idleLog(), recorded(2)));
        assertEquals(List.of(), order);
    }

    @Test
    void oneRunTakesPinsToo() {
        Fake bot = new Fake();
        RunTools.run(bot, idleLog(), new RunTools.Run(null, null, null, null, null, List.of("Sdk#instance=x"), null,
                null));
        assertEquals(List.of("Sdk#instance=x"), bot.pinned);
        assertEquals(null, bot.asked);
    }

    @Test
    void aDryRunListsWhatCouldRunWithNoRunIdAndPinsAndAllOrNoneReachTheStart() {
        Fake bot = new Fake();
        String answer = RunTools.run(bot, idleLog(), new RunTools.Run(null, null, 2, true, null, null, null, null));
        assertEquals(SeveralAsk.How.COUNT, bot.asked.how());
        assertTrue(answer.startsWith("1 of 2 can run: 1 instance missing.\n- run 1: Sdk#instance = "), answer);
        assertTrue(!answer.contains("read_trace"), "nothing started to read: " + answer);

        RunTools.run(bot, idleLog(), new RunTools.Run(null, null, 2, null, true,
                List.of("2:Sdk#instance=Instance.named(\"ld-2\")"), null, null));
        assertEquals(new SeveralAsk(2, SeveralAsk.How.ALL_OR_NONE,
                Map.of(1, Map.of("Sdk#instance", List.of("Instance.named(\"ld-2\")")))), bot.asked);
    }

    @Test
    void aRunIdSaysWhetherItGoesAndReadsItsOwnOutput() throws Exception {
        Fake bot = new Fake();
        bot.registry.hold(RunRegistry.LiveRun.ofThisProcess("r-1", SeveralRuns.bot(bot.project), List.of()));
        Files.createDirectories(SeveralRuns.outputs(bot.project));
        Files.writeString(SeveralRuns.log(bot.project, "r-1"), "one\ntwo\nthree\n");

        assertEquals("Run r-1 goes.", RunTools.state(bot, idleLog(), "r-1"));
        assertTrue(RunTools.state(bot, idleLog(), "r-9").startsWith("Run r-9 does not go"));
        assertTrue(RunTools.state(bot, idleLog(), null).endsWith("1 run of this bot go: r-1."));
        assertEquals("Run r-1 goes.\ntwo\nthree", RunTools.ownOutput(bot, "r-1", 2));
        assertThrows(IllegalArgumentException.class, () -> RunTools.ownOutput(bot, "r-9", 5));
        assertThrows(IllegalArgumentException.class, () -> RunTools.ownOutput(bot, "../x", 5));

        // One more run waits for them, and a plain stop is for them; this test's own process is never killed.
        String refused = assertThrows(IllegalArgumentException.class,
                () -> RunTools.run(bot, idleLog(), runs(null))).getMessage();
        assertTrue(refused.startsWith("1 run of this bot goes"), refused);
        assertEquals("Stopped 0 runs. run_state says when they have ended.", RunTools.stopped(bot, idleLog(), null));
    }

    public static final class Explore {
        public static void main(String[] args) {
        }
    }

    record Budget(@Describe(value = "minutes at most", optional = true) Integer minutes,
                  @Describe("screens at most") int maxScreens) {
    }

    @Test
    void anEntrysArgumentsAreCheckedAgainstWhatItTakesAndRefusedInItsWords() {
        RunEntries.Declared entry = new RunEntries.Declared(PluginCoordinate.parse("com.example:sdk"), "sdk", null,
                RunEntry.of("Keep exploring", Explore::main).takes(Budget.class));
        assertEquals("Keep exploring (minutes: integer, optional — minutes at most; maxScreens: integer — screens "
                + "at most)", entry.described());
        assertFalse(entry.onBar(), "a required parameter keeps it off the bar");

        String text = RunTools.arguments(entry, "{\"minutes\": 1, \"maxScreens\": 3}");
        assertEquals("{\"minutes\":1,\"maxScreens\":3}",
                new String(Base64.getUrlDecoder().decode(text), StandardCharsets.UTF_8));

        String missing = assertThrows(IllegalArgumentException.class,
                () -> RunTools.arguments(entry, "{\"minutes\": 1}")).getMessage();
        assertTrue(missing.startsWith("Keep exploring: 'maxScreens' is required. It takes: Keep exploring ("),
                missing);
        String notJson = assertThrows(IllegalArgumentException.class,
                () -> RunTools.arguments(entry, "{minutes")).getMessage();
        assertTrue(notJson.startsWith("args is a JSON object of Keep exploring ("), notJson);
    }

    @Test
    void aStopWithoutARunIdStopsTheRunAndAnUnknownIdStopsNothing() {
        Fake bot = new Fake();
        assertEquals("Stopped the run.", RunTools.stopped(bot, idleLog(), null));
        assertTrue(RunTools.stopped(bot, idleLog(), "r-9").startsWith("Run r-9 does not go"));
        assertEquals("None of this bot's several runs goes.", RunTools.stopped(bot, idleLog(), "all"));
    }

    @Test
    void aLongOutputIsReadFromItsEnd() throws Exception {
        Fake bot = new Fake();
        Files.createDirectories(SeveralRuns.outputs(bot.project));
        StringBuilder printed = new StringBuilder();
        for (int line = 1; line <= 5000; line++) printed.append("line ").append(line).append('\n');
        Files.writeString(SeveralRuns.log(bot.project, "r-2"), printed);
        assertEquals(List.of("line 4999", "line 5000"), SeveralRuns.lastLines(bot.project, "r-2", 2));
        assertEquals(5000, SeveralRuns.lastLines(bot.project, "r-2", 5000).size());
    }
}
