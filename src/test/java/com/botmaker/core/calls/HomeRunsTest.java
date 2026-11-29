// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.calls;

import com.botmaker.bot.calls.Calls;
import com.botmaker.core.event.CoreEvent;
import com.botmaker.core.run.agent.RunPlan;
import com.botmaker.core.run.claims.PooledRuns;
import com.botmaker.core.run.claims.RunRegistry;
import com.botmaker.core.run.claims.SeveralAsk;
import com.botmaker.core.run.claims.SeveralRuns;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Runs of a bot that is not open, in real JVMs (plan {@code 2026-11-29-run-page-and-open-bots.md} phase 3): built as a
 * call is, on the runner's own values, held in the registry under the bot's folder.
 */
class HomeRunsTest {

    @TempDir
    Path root;

    @Test
    void aRunGoesOnItsRunnersValuesAndLeavesTheBotsCompileAlone() throws Exception {
        Path bot = bot("""
                java.nio.file.Files.writeString(java.nio.file.Path.of("seen.txt"), new Login().name());
                """, "mine");
        CoreEvent.RunsStarted started = runs().start(bot, SeveralAsk.of(1), "t-1");

        assertEquals(1, started.runs().size(), started.words());
        await(() -> Files.isRegularFile(bot.resolve("seen.txt")), "the run wrote what it was given");
        assertEquals("mine", Files.readString(bot.resolve("seen.txt")), "the runner's value, not the starting one");
        assertFalse(Files.exists(bot.resolve("target/classes")), "the bot's own compile is untouched");
        assertTrue(Files.isRegularFile(SeveralRuns.log(bot, started.runs().getFirst().runId())), "its own log");
    }

    @Test
    void aBotNeverOpenedRunsOnItsStartingValues() throws Exception {
        Path bot = bot("""
                java.nio.file.Files.writeString(java.nio.file.Path.of("seen.txt"), new Login().name());
                """, null);
        runs().start(bot, SeveralAsk.of(1), "t-2");

        await(() -> Files.isRegularFile(bot.resolve("seen.txt")), "the run wrote what it was given");
        assertEquals("starter", Files.readString(bot.resolve("seen.txt")));
    }

    @Test
    void severalRunsLiveInTheRegistryAndStopAllEndsOnlyThatBots() throws Exception {
        Path bot = bot("Thread.sleep(60_000);\n", "mine");
        Path other = bot("other", "Thread.sleep(60_000);\n", "mine");
        HomeRuns runs = runs();
        CoreEvent.RunsStarted started = runs.start(bot, SeveralAsk.of(2), "t-3");
        runs.start(other, SeveralAsk.of(1), "t-4");

        assertEquals(2, started.runs().size(), started.words());
        assertTrue(started.words().startsWith("2 of 2 started"), started.words());
        await(() -> SeveralRuns.of(runs.registry(), bot).stream()
                .allMatch(run -> run.pid() != ProcessHandle.current().pid())
                && SeveralRuns.of(runs.registry(), bot).size() == 2, "both held by their own processes");

        assertEquals(2, runs.stopAll(bot));
        await(() -> SeveralRuns.of(runs.registry(), bot).isEmpty(), "both ended");
        assertEquals(1, SeveralRuns.of(runs.registry(), other).size(), "the other bot's run goes on");
        assertEquals(1, runs.stopAll(other));
    }

    @Test
    void aBotThatDoesNotCompileSaysItsFirstError() throws Exception {
        Path bot = bot("this is not Java;\n", "mine");
        PooledRuns.Refused refused = assertThrows(PooledRuns.Refused.class,
                () -> runs().start(bot, SeveralAsk.of(1), "t-5"));
        assertTrue(refused.getMessage().startsWith("callee doesn't compile: "), refused.getMessage());
        assertTrue(runs().registry().live().isEmpty(), "nothing held");
    }

    @Test
    void theRunnersValueWinsUnlessThePoolDealsIt() {
        List<RunPlan.Pooled> own = List.of(new RunPlan.Pooled("a.Login", "name", "()Ljava/lang/String;",
                "\"mine\"", "", List.of()));
        List<RunPlan.Pooled> dealt = List.of(new RunPlan.Pooled("a.Login", "name", "()Ljava/lang/String;",
                "\"dealt\"", "pool", List.of("\"dealt\"")));
        assertEquals("\"dealt\"", HomeRuns.merged(own, dealt).getFirst().value());
        assertEquals(1, HomeRuns.merged(own, dealt).size());
    }

    /** {@code projects/callee}, its main {@code body}; its runner's {@code Login.name()} is {@code mine}, none: never opened. */
    private Path bot(String body, String mine) throws IOException {
        return bot("callee", body, mine);
    }

    private Path bot(String name, String body, String mine) throws IOException {
        Path dir = BotFolders.folder(root, "com.github.x", name, "callee");
        Files.writeString(dir.resolve("src/main/java/com/callee/Main.java"), """
                package com.callee;

                import com.callee.params.bot.Login;

                public class Main {
                    public static void main(String[] args) throws Exception {
                        %s
                    }
                }
                """.formatted(body));
        Files.createDirectories(dir.resolve("starting-params/bot"));
        Files.writeString(dir.resolve("starting-params/bot/Login.java"), login("starter"));
        if (mine != null) {
            Path params = dir.resolve("src/main/java/com/callee/params/bot/Login.java");
            Files.createDirectories(params.getParent());
            Files.writeString(params, login(mine));
        }
        return dir.toAbsolutePath().normalize();
    }

    private static String login(String name) {
        return """
                package com.callee.params.bot;

                import com.botmaker.bot.params.Param;

                @Param
                public class Login {
                    public String name() {
                        return "%s";
                    }
                }
                """.formatted(name);
    }

    private HomeRuns runs() {
        return new HomeRuns(this::libraries, new RunRegistry(root.resolve("live"), RunRegistry.Alive.PROCESSES));
    }

    private List<String> libraries(Path dir) {
        try {
            return List.of(Path.of(Calls.class.getProtectionDomain().getCodeSource().getLocation().toURI())
                    .toString());
        } catch (URISyntaxException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void await(BooleanSupplier done, String what) throws InterruptedException {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
        while (!done.getAsBoolean()) {
            assertTrue(System.nanoTime() < until, what);
            Thread.sleep(50);
        }
    }
}
