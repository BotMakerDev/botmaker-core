// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run;

import com.botmaker.bot.pools.Claims;
import com.botmaker.core.run.agent.RunPlan;
import com.botmaker.core.run.agent.TracePlan;
import com.botmaker.core.run.claims.Dealer;
import com.botmaker.core.run.claims.PoolSources;
import com.botmaker.core.run.claims.PooledRuns;
import com.botmaker.core.run.claims.RunRegistry;
import com.botmaker.core.run.claims.SeveralAsk;
import com.botmaker.core.run.locks.RunKeys;
import com.botmaker.core.run.locks.ScopeKey;
import com.botmaker.core.run.locks.TakenLock;
import com.botmaker.core.run.pooled.PooledBot;
import com.botmaker.core.run.pooled.PooledParams;
import com.botmaker.core.run.pooled.PooledPools;
import com.botmaker.java.grammar.JavaValue;
import com.botmaker.java.index.PoolReader;
import com.botmaker.plugin.api.StudioPlugin;
import com.botmaker.runlog.RunLog;
import com.botmaker.shared.Diag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.Writer;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Several runs of one bot as the core starts them: real JVMs with the run agent, each dealt its own row of a
 * {@code @Pools} group, reading it through a direct call to the pooled method, and each held in the live runs until its
 * process ends.
 */
class PooledRunsTest {

    private static final String FIRST = "account-1@example.com";
    private static final String SECOND = "account-2@example.com";
    /** A key type of a library-bot Farm and Quests both link. */
    private static final String SERVER = "com.game.Shapes$Server";
    private static final ScopeKey.Part WORLD_W1 = new ScopeKey.Part("sdk.GameAxis", "WORLD", "w1");

    @Test
    void twoRunsAreHeldWhileTheyRunAndFreedWhenTheyEnd(@TempDir Path dir) throws Exception {
        RunRegistry registry = new RunRegistry(dir.resolve("live"), RunRegistry.Alive.PROCESSES);

        PooledRuns.Outcome outcome = PooledRuns.start("bot", dir.resolve("bot"), read(FIRST, SECOND),
                SeveralAsk.of(2), registry, launcher(dir, registry));
        assertEquals(2, outcome.started().size(), outcome.words());
        assertEquals(2, registry.live().size(), "held while they run");
        for (PooledRuns.Started run : outcome.started()) assertEquals(0, finished(run.process()).exit());
        awaitEmpty(registry);
    }

    @Test
    void aLoneRunIsDealtTheFirstFreeRowHeldUntilItCloses(@TempDir Path dir) throws Exception {
        RunRegistry registry = new RunRegistry(dir.resolve("live"), RunRegistry.Alive.PROCESSES);

        PooledRuns.Dealt dealt = PooledRuns.dealOne("bot", dir.resolve("bot"), read(FIRST, SECOND), List.of(),
                registry, PooledRuns.Keys.NONE);

        assertTrue(dealt.row().picks().values().iterator().next().getFirst().contains(FIRST), dealt.row().toString());
        assertEquals(1, registry.live().size(), "held from its deal");
        dealt.held().close();
        assertEquals(0, registry.live().size(), "freed at its close");
    }

    @Test
    void aLoneRunsPinPicksAnotherCandidate(@TempDir Path dir) throws Exception {
        RunRegistry registry = new RunRegistry(dir.resolve("live"), RunRegistry.Alive.PROCESSES);
        PoolSources.Read read = read(FIRST, SECOND);
        String pool = read.pools().getFirst().parameter();

        PooledRuns.Dealt dealt = PooledRuns.dealOne("bot", dir.resolve("bot"), read,
                List.of(pool + "=\"" + SECOND + "\""), registry, PooledRuns.Keys.NONE);

        assertTrue(dealt.row().picks().get(pool).getFirst().contains(SECOND), dealt.row().toString());
        dealt.held().close();
    }

    @Test
    void aRestedCandidateIsLeftOutOfALoneRunUntilItsRestIsCleared(@TempDir Path dir) throws Exception {
        RunRegistry registry = new RunRegistry(dir.resolve("live"), RunRegistry.Alive.PROCESSES);
        PooledRuns.Dealt first = PooledRuns.dealOne("bot", dir.resolve("bot"), read(FIRST), List.of(), registry,
                PooledRuns.Keys.NONE);
        String parameter = first.row().picks().keySet().iterator().next();
        assertEquals(1, registry.rest(first.held().runId(), List.of(parameter), Instant.now().plus(Duration.ofHours(3)),
                "Google locked it").size());
        first.held().close();

        PooledRuns.Refused refused = assertThrows(PooledRuns.Refused.class, () -> PooledRuns.dealOne("bot",
                dir.resolve("bot"), read(FIRST), List.of(), registry, PooledRuns.Keys.NONE));
        assertTrue(refused.getMessage().startsWith("0 of 1 can run: "), refused.getMessage());
        assertTrue(refused.getMessage().contains("rests until"), refused.getMessage());
        assertTrue(refused.getMessage().endsWith(": Google locked it"), refused.getMessage());
        assertTrue(registry.live().isEmpty(), "the refused run holds nothing");

        assertEquals(1, registry.clear(Optional.empty()).size());
        PooledRuns.dealOne("bot", dir.resolve("bot"), read(FIRST), List.of(), registry, PooledRuns.Keys.NONE)
                .held().close();
    }

    @Test
    void aLoneRunIsRefusedInTheDealersWordsWhenEveryRowIsHeld(@TempDir Path dir) throws Exception {
        RunRegistry registry = new RunRegistry(dir.resolve("live"), RunRegistry.Alive.PROCESSES);
        PooledRuns.Dealt first = PooledRuns.dealOne("bot", dir.resolve("bot"), read(FIRST), List.of(), registry,
                PooledRuns.Keys.NONE);

        PooledRuns.Refused refused = assertThrows(PooledRuns.Refused.class, () -> PooledRuns.dealOne("bot",
                dir.resolve("bot"), read(FIRST), List.of(), registry, PooledRuns.Keys.NONE));

        assertTrue(refused.getMessage().startsWith("0 of 1 can run: "), refused.getMessage());
        assertEquals(1, registry.live().size(), "the refused run holds nothing");
        first.held().close();
        assertThrows(PooledRuns.Refused.class, () -> PooledRuns.dealOne("bot", dir.resolve("bot"), read(FIRST),
                List.of("5:x=y"), registry, PooledRuns.Keys.NONE), "a pin past run 1 does not read");
    }

    @Test
    void aSessionLockTheStartStepGivesAdmitsOneRunOfTwo(@TempDir Path dir) throws Exception {
        RunRegistry registry = new RunRegistry(dir.resolve("live"), RunRegistry.Alive.PROCESSES);
        PoolSources.Read base = read(FIRST, SECOND);
        TakenLock world = new TakenLock(new ScopeKey(List.of(new ScopeKey.Part("sdk.Axis", "WORLD", "w1"))), 1);
        ScopeKey scope = new ScopeKey(List.of(new ScopeKey.Part("sdk.Axis", "SERVER", "eu-3")));
        PoolSources.Read locked = new PoolSources.Read(base.pools(), base.targets(), base.warnings(), base.spread(),
                picks -> new PoolSources.Start(scope, List.of(world)));
        List<Process> launched = new ArrayList<>();
        List<RunRegistry.LiveRun> atLaunch = new ArrayList<>();
        PooledRuns.Launcher quick = (runId, row) -> {
            // The second row is not dealt, its session lock full: only the first comes here.
            atLaunch.addAll(registry.live());
            Process process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                    "-version").start();
            launched.add(process);
            return process;
        };

        PooledRuns.Outcome outcome = PooledRuns.start("bot", dir.resolve("bot"), locked, SeveralAsk.of(2), registry,
                quick);
        assertEquals(1, launched.size(), outcome.words());
        assertEquals(1, outcome.dealing().rows().size(), "the dealer sees the session lock: " + outcome.words());
        assertTrue(outcome.words().contains("(WORLD=w1) is held by one run at a time"), outcome.words());
        assertEquals(List.of(world), atLaunch.getFirst().locks());
        assertEquals(scope, atLaunch.getFirst().scope());
        for (Process process : launched) process.waitFor(30, TimeUnit.SECONDS);
        awaitEmpty(registry);
    }

    @Test
    void sessionLockAcrossBots(@TempDir Path dir) throws Exception {
        RunRegistry registry = new RunRegistry(dir.resolve("live"), RunRegistry.Alive.PROCESSES);
        RunKeys s12 = RunKeys.of(Map.of(SERVER, "s12"));
        // Quests plays alice on s12: its session is the one Farm's rule names.
        TakenLock quests = new TakenLock(new ScopeKey(List.of(WORLD_W1,
                ScopeKey.Part.key(SERVER, s12.of(SERVER).orElseThrow()))), 1);
        assertTrue(registry.hold(RunRegistry.LiveRun.ofThisProcess(RunRegistry.newRunId(), "quests", List.of(),
                List.of(quests))).isEmpty());
        List<Process> launched = new ArrayList<>();

        PooledRuns.Outcome outcome = PooledRuns.start("farm", dir.resolve("farm"), perServer(read(FIRST)),
                SeveralAsk.of(1), registry, row -> s12, quick(launched));

        assertEquals(0, launched.size(), outcome.words());
        assertTrue(outcome.words().contains("is held by a run of quests"), outcome.words());
    }

    @Test
    void perServerRuleAdmitsTwoServers(@TempDir Path dir) throws Exception {
        RunRegistry registry = new RunRegistry(dir.resolve("live"), RunRegistry.Alive.PROCESSES);
        List<Process> launched = new ArrayList<>();
        PooledRuns.Keys servers = row -> RunKeys.of(Map.of(SERVER, row.index() == 0 ? "s12" : "s13"));

        PooledRuns.Outcome outcome = PooledRuns.start("farm", dir.resolve("farm"), perServer(read(FIRST, SECOND)),
                SeveralAsk.of(2), registry, servers, quick(launched));

        assertEquals(2, launched.size(), outcome.words());
        for (Process process : launched) process.waitFor(30, TimeUnit.SECONDS);
        awaitEmpty(registry);

        List<Process> again = new ArrayList<>();
        PooledRuns.Outcome oneServer = PooledRuns.start("farm", dir.resolve("farm"), perServer(read(FIRST, SECOND)),
                SeveralAsk.of(2), registry, row -> RunKeys.of(Map.of(SERVER, "s12")), quick(again));
        assertEquals(1, again.size(), "one server, one session: " + oneServer.words());
        for (Process process : again) process.waitFor(30, TimeUnit.SECONDS);
        awaitEmpty(registry);
    }

    @Test
    void fullSessionLockDealsTheNextCandidate(@TempDir Path dir) throws Exception {
        RunRegistry registry = new RunRegistry(dir.resolve("live"), RunRegistry.Alive.PROCESSES);
        // FIRST plays on s12, SECOND on s13; a run of quests holds s12's session.
        PooledRuns.Keys byAccount = row -> RunKeys.of(Map.of(SERVER, picked(row, FIRST) ? "s12" : "s13"));
        TakenLock s12 = new TakenLock(new ScopeKey(List.of(WORLD_W1,
                ScopeKey.Part.key(SERVER, RunKeys.of(Map.of(SERVER, "s12")).of(SERVER).orElseThrow()))), 1);
        assertTrue(registry.hold(RunRegistry.LiveRun.ofThisProcess(RunRegistry.newRunId(), "quests", List.of(),
                List.of(s12))).isEmpty());
        List<Process> launched = new ArrayList<>();

        PooledRuns.Outcome outcome = PooledRuns.start("farm", dir.resolve("farm"), perServer(read(FIRST, SECOND)),
                SeveralAsk.of(1), registry, byAccount, quick(launched));

        assertEquals(1, launched.size(), outcome.words());
        assertTrue(outcome.failed().isEmpty(), outcome.words());
        assertTrue(picked(new Dealer.Row(0, outcome.started().getFirst().picks()), SECOND),
                "s12 is full, so the next candidate: " + outcome.started().getFirst().picks());
        for (Process process : launched) process.waitFor(30, TimeUnit.SECONDS);
        // The launched run's entry goes after its process: wait, or the temp folder is deleted under that write.
        awaitLeft(registry, 1);
    }

    @Test
    void capacityIsTheLeastTheRowsAsk(@TempDir Path dir) throws Exception {
        RunRegistry registry = new RunRegistry(dir.resolve("live"), RunRegistry.Alive.PROCESSES);
        ScopeKey world = new ScopeKey(List.of(WORLD_W1));
        // FIRST's row asks the world for one run alone, SECOND's for two: one dealing holds the least, one.
        PoolSources.Read base = read(FIRST, SECOND);
        PoolSources.Read asking = new PoolSources.Read(base.pools(), base.targets(), base.warnings(), base.spread(),
                picks -> new PoolSources.Start(world, List.of(new TakenLock(world,
                        picked(new Dealer.Row(0, picks), FIRST) ? 1 : 2))));
        List<Process> launched = new ArrayList<>();

        PooledRuns.Outcome outcome = PooledRuns.start("farm", dir.resolve("farm"), asking, SeveralAsk.of(2), registry,
                quick(launched));

        assertEquals(1, outcome.dealing().rows().size(), outcome.words());
        assertEquals(1, launched.size(), outcome.words());
        assertTrue(outcome.words().contains("(WORLD=w1) is held by one run at a time"), outcome.words());
        for (Process process : launched) process.waitFor(30, TimeUnit.SECONDS);
        awaitEmpty(registry);
    }

    /** Whether {@code row} was dealt {@code account}, each pick written as Java (a quoted literal). */
    private static boolean picked(Dealer.Row row, String account) {
        return row.picks().values().stream().flatMap(List::stream)
                .anyMatch(element -> element.equals("\"" + account + "\""));
    }

    /** {@code base} whose start step says world w1 and a session lock per server, {@code (WORLD, Server)}. */
    private static PoolSources.Read perServer(PoolSources.Read base) {
        TakenLock session = new TakenLock(new ScopeKey(List.of(WORLD_W1, ScopeKey.Part.key(SERVER, ""))), 1);
        return new PoolSources.Read(base.pools(), base.targets(), base.warnings(), base.spread(),
                picks -> new PoolSources.Start(new ScopeKey(List.of(WORLD_W1)), List.of(session)));
    }

    /** A launcher that starts {@code java -version} and keeps each process in {@code launched}. */
    private static PooledRuns.Launcher quick(List<Process> launched) {
        return (runId, row) -> {
            Process process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                    "-version").start();
            launched.add(process);
            return process;
        };
    }

    @Test
    void aCountAndAnAllOrNoneThatFallsShortHoldAndStartNothing(@TempDir Path dir) {
        RunRegistry registry = new RunRegistry(dir.resolve("live"), RunRegistry.Alive.PROCESSES);
        PooledRuns.Launcher never = (runId, row) -> {
            throw new AssertionError("nothing starts");
        };

        PooledRuns.Outcome counted = PooledRuns.start("bot", dir.resolve("bot"), read(FIRST, SECOND),
                new SeveralAsk(3, SeveralAsk.How.COUNT, Map.of()), registry, never);
        assertEquals(2, counted.dealing().rows().size());
        assertTrue(counted.words().startsWith("2 of 3 can run: "), counted.words());
        assertEquals(List.of(), counted.started());
        assertEquals(List.of("", ""), counted.listed().stream().map(PooledRuns.Listed::runId).toList());

        PooledRuns.Outcome none = PooledRuns.start("bot", dir.resolve("bot"), read(FIRST, SECOND),
                new SeveralAsk(3, SeveralAsk.How.ALL_OR_NONE, Map.of()), registry, never);
        assertEquals(List.of(), none.started());
        assertTrue(none.words().startsWith("0 of 3 started: "), none.words());
        assertTrue(none.words().endsWith("all or none was asked, so none started"), none.words());
        assertEquals(List.of(), registry.live(), "nothing held");
    }

    @Test
    @Timeout(60)
    void allOrNoneStopsTheRunsItLaunchedWhenOneDoesNotStart(@TempDir Path dir) throws Exception {
        RunRegistry registry = new RunRegistry(dir.resolve("live"), RunRegistry.Alive.PROCESSES);
        PooledRuns.Launcher real = launcher(dir, registry);
        List<String> launched = new ArrayList<>();
        List<Process> processes = new ArrayList<>();
        PooledRuns.Launcher secondFails = (runId, row) -> {
            launched.add(runId);
            if (launched.size() == 2) throw new IOException("no JVM");
            Process process = real.launch(runId, row);
            processes.add(process);
            return process;
        };

        PooledRuns.Outcome outcome = PooledRuns.start("bot", dir.resolve("bot"), read(FIRST, SECOND),
                new SeveralAsk(2, SeveralAsk.How.ALL_OR_NONE, Map.of()), registry, secondFails);
        assertEquals(List.of(), outcome.started(), outcome.words());
        assertTrue(outcome.words().contains("did not start: no JVM"), outcome.words());
        assertTrue(outcome.words().endsWith("all or none was asked, so none started"), outcome.words());
        assertEquals(List.of(), registry.live(), "both freed");
        // The stopped JVM may still be writing into dir: left to race, JUnit's delete of dir failed (CI, 2026-12-14).
        for (Process process : processes) process.onExit().get();
    }

    @Test
    void aRunThatCrashesFreesItsRowForTheNextStart(@TempDir Path dir) throws Exception {
        RunRegistry registry = new RunRegistry(dir.resolve("live"), RunRegistry.Alive.PROCESSES);
        PoolSources.Read read = read(FIRST, SECOND);

        PooledRuns.Outcome crashed = PooledRuns.start("bot", dir.resolve("bot"), read, SeveralAsk.of(2), registry,
                launcher(dir, registry, "crash"));
        for (PooledRuns.Started run : crashed.started()) assertEquals(9, finished(run.process()).exit());
        awaitEmpty(registry);

        PooledRuns.Outcome again = PooledRuns.start("bot", dir.resolve("bot"), read, SeveralAsk.of(2), registry,
                launcher(dir, registry));
        assertEquals(2, again.started().size(), "both rows were freed: " + again.words());
        for (PooledRuns.Started run : again.started()) finished(run.process());
        awaitEmpty(registry);
    }

    @Test
    @Timeout(value = 90, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void ofTwoLiveRunsClaimingOneKeyOnlyOneGetsIt(@TempDir Path dir) throws Exception {
        RunRegistry registry = new RunRegistry(dir.resolve("live"), RunRegistry.Alive.PROCESSES);
        PooledRuns.Outcome outcome = PooledRuns.start("bot", dir.resolve("bot"), read(FIRST, SECOND), SeveralAsk.of(2),
                registry, launcher(dir, registry, "claim"));
        try {
            assertEquals(2, outcome.started().size(), outcome.words());

            List<String> claimed = new ArrayList<>();
            List<BufferedReader> outputs = new ArrayList<>();
            for (PooledRuns.Started run : outcome.started()) {
                BufferedReader out = run.process().inputReader(StandardCharsets.UTF_8);
                outputs.add(out);
                claimed.add(claimedLine(out));
            }
            assertEquals(List.of("claimed=false", "claimed=true"), claimed.stream().sorted().toList(),
                    claimed.toString());
            assertEquals(1, registry.live().stream().filter(run -> run.claims().contains(PooledBot.KEY)).count());

            for (int i = 0; i < outcome.started().size(); i++) {
                Process process = outcome.started().get(i).process();
                process.getOutputStream().close();
                outputs.get(i).transferTo(Writer.nullWriter());
                assertTrue(process.waitFor(30, TimeUnit.SECONDS));
                assertEquals(0, process.exitValue());
            }
            awaitEmpty(registry);
        } finally {
            // A run that never claimed waits on its input for ever: ended here, its row with it.
            for (PooledRuns.Started run : outcome.started()) run.process().destroyForcibly();
        }
    }

    @Test
    void aKeyACrashedRunClaimedIsFreeForTheNextRun(@TempDir Path dir) throws Exception {
        RunRegistry registry = new RunRegistry(dir.resolve("live"), RunRegistry.Alive.PROCESSES);
        for (int attempt = 1; attempt <= 2; attempt++) {
            PooledRuns.Outcome outcome = PooledRuns.start("bot", dir.resolve("bot"), read(FIRST, SECOND),
                    SeveralAsk.of(1), registry, launcher(dir, registry, "claim-and-crash"));
            Finished run = finished(outcome.started().getFirst().process());
            assertEquals(9, run.exit(), run.output());
            assertTrue(run.output().contains("claimed=true"), "run " + attempt + ": " + run.output());
            awaitEmpty(registry);
        }
    }

    /** The line a {@code claim} run says once it has claimed, read as it comes: the run stays alive after it. */
    private static String claimedLine(BufferedReader out) throws IOException {
        for (String line = out.readLine(); line != null; line = out.readLine()) {
            if (line.startsWith("claimed=")) return line;
        }
        throw new AssertionError("the run ended before it claimed");
    }

    private static PoolSources.Read read(String... accounts) {
        PoolReader.Filled filled = new PoolReader.Filled(PooledParams.class.getName(), "account",
                "()Ljava/lang/String;", String.class, String.class);
        return PoolSources.ofBot("bot", List.of(new PoolReader.Reading(PooledPools.class.getName(), "accounts",
                Optional.of(filled), Optional.empty(), values(accounts), 0, 1, false, "")));
    }

    private static List<JavaValue> values(String... accounts) {
        List<JavaValue> out = new ArrayList<>();
        for (String account : accounts) out.add(JavaValue.parse("\"" + account + "\"").orElseThrow());
        return out;
    }

    /** Starts {@link PooledBot} in a JVM of its own with the run agent, as {@code CodeExecutionService} does. */
    private static PooledRuns.Launcher launcher(Path dir, RunRegistry registry, String... args) {
        return (runId, row) -> {
            try {
                RunAgentJar.Jars jars = RunAgentJar.jars();
                Path tests = location(PooledBot.class);
                Path plan = dir.resolve("plan-" + runId + ".properties");
                new RunPlan(new TracePlan(Set.of(tests), Set.of(), Set.of()), Optional.of(dir.resolve(RunLog.FOLDER)),
                        jars.inner(), Optional.of(runId), Optional.of(registry.folder()), Optional.empty(), true)
                        .write(plan);
                String classpath = String.join(File.pathSeparator, tests.toString(),
                        location(StudioPlugin.class).toString(), location(Claims.class).toString(),
                        location(Diag.class).toString(),
                        location(RunLog.class).toString());
                List<String> command = new ArrayList<>(List.of(
                        Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                        "-javaagent:" + jars.agent() + "=" + plan, "-cp", classpath, PooledBot.class.getName()));
                command.addAll(List.of(args));
                return new ProcessBuilder(command).redirectErrorStream(true).start();
            } catch (URISyntaxException e) {
                throw new IOException(e);
            }
        };
    }

    private record Finished(int exit, String output) {}

    private static Finished finished(Process process) throws IOException, InterruptedException {
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        // Well under the sixty seconds an exit from premain takes on Windows (MainStop).
        assertTrue(process.waitFor(30, TimeUnit.SECONDS), output);
        return new Finished(process.exitValue(), output);
    }

    /** The registry once each ended run's release has landed: freed on exit, asynchronously. */
    private static void awaitEmpty(RunRegistry registry) throws InterruptedException {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!registry.live().isEmpty() && System.nanoTime() < until) Thread.sleep(50);
        assertEquals(List.of(), registry.live());
    }

    /** Waits until {@code left} runs are live: those the test holds itself. */
    private static void awaitLeft(RunRegistry registry, int left) throws InterruptedException {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (registry.live().size() > left && System.nanoTime() < until) Thread.sleep(50);
        assertEquals(left, registry.live().size(), registry.live().toString());
    }

    private static Path location(Class<?> type) throws URISyntaxException {
        return Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI());
    }
}
