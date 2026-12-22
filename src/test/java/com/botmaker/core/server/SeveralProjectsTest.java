// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.server;

import com.botmaker.core.calls.HomeRuns;
import com.botmaker.core.edit.EditResult;
import com.botmaker.core.event.CoreEvent;
import com.botmaker.core.pilot.PilotState;
import com.botmaker.core.pilot.transport.TransportKind;
import com.botmaker.core.project.ProjectConfig;
import com.botmaker.core.project.ProjectState;
import com.botmaker.core.run.claims.RunRegistry;
import com.botmaker.core.run.claims.SeveralAsk;
import com.botmaker.core.run.claims.SeveralRuns;
import com.botmaker.core.services.MavenService;
import com.botmaker.java.types.ProjectAnalyzer;
import com.botmaker.shared.tools.UserDirs;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * One core, several bots open (2026-11-29, plan {@code 2026-11-29-run-page-and-open-bots.md} phase 1): a client opening
 * one never closes another that a client, the MCP or a kept run holds.
 */
class SeveralProjectsTest {

    private static final CoreServer.Idle SLOW = new CoreServer.Idle(Duration.ofMinutes(10), Duration.ofSeconds(30));

    private static final String RUNS = """
            package com.mybot;
            public class Mybot {
                public static void main(String[] args) throws Exception {
                    if (java.nio.file.Files.exists(java.nio.file.Path.of("loop"))) {
                        Thread.sleep(600_000);
                    }
                }
            }
            """;

    @Test
    void twoChannelsOpenTwoBots(@TempDir Path cache, @TempDir Path projects) throws Exception {
        Path a = bot(projects, "a");
        Path b = bot(projects, "b");
        try (CoreMain.Running core = CoreMain.serve(cache, "1.0", SLOW, CoreServerTest.TEST_LIBRARIES, () -> { })) {
            CoreLauncher.Address at = new CoreLauncher.Address(core.server().port(), CoreLauncher.token(cache));
            try (CoreClient first = CoreClient.connect(at, "1.0", event -> { }, () -> { });
                 CoreClient second = CoreClient.connect(at, "1.0", event -> { }, () -> { })) {
                assertInstanceOf(EditResult.Accepted.class, first.open(a));
                assertInstanceOf(EditResult.Accepted.class, second.open(b));

                Projects open = core.projects();
                assertEquals(List.of(a, b), open.projectDirs());
                long pid = ProcessHandle.current().pid();
                assertEquals(OptionalLong.of(pid), ProjectLock.owner(a), "a's lock");
                assertEquals(OptionalLong.of(pid), ProjectLock.owner(b), "b's lock");
                assertEquals(b, open.shown().orElseThrow(), "the bot a client opened last");
                String status = open.coreStatus();
                assertTrue(status.contains("Open: a, b."), status);
                assertEquals(List.of("a", "b"), open.inside().openProjects());

                second.leave();
                awaitTrue(() -> open.projectDirs().equals(List.of(a)), () -> "b closes with its client gone: "
                        + open.projectDirs());
            }
        }
    }

    @Test
    void aClientSaysWhichOfItsBotsIsShown(@TempDir Path cache, @TempDir Path projects) throws Exception {
        Path a = bot(projects, "a");
        Path b = bot(projects, "b");
        try (CoreMain.Running core = CoreMain.serve(cache, "1.0", SLOW, CoreServerTest.TEST_LIBRARIES, () -> { })) {
            CoreLauncher.Address at = new CoreLauncher.Address(core.server().port(), CoreLauncher.token(cache));
            try (CoreClient first = CoreClient.connect(at, "1.0", event -> { }, () -> { });
                 CoreClient second = CoreClient.connect(at, "1.0", event -> { }, () -> { });
                 CoreClient none = CoreClient.connect(at, "1.0", event -> { }, () -> { })) {
                first.open(a);
                second.open(b);
                Projects open = core.projects();

                assertInstanceOf(EditResult.Accepted.class, first.shown(true));
                assertEquals(a, open.shown().orElseThrow(), "switched back to a");
                assertInstanceOf(EditResult.Accepted.class, second.shown(false));
                assertEquals(a, open.shown().orElseThrow(), "b left, a's shown kept");
                assertInstanceOf(EditResult.Accepted.class, first.shown(false));
                assertTrue(open.shown().isEmpty(), "Home shown");
                assertEquals(List.of(a, b), open.projectDirs(), "a bot left stays open");
                assertInstanceOf(EditResult.Refused.class, none.shown(true), "no project on that channel");
            }
        }
    }

    @Test
    void oneChannelOpeningAnotherLeavesTheFirstOpenForItsOtherClients(@TempDir Path cache, @TempDir Path projects)
            throws Exception {
        Path a = bot(projects, "a");
        Path b = bot(projects, "b");
        try (CoreMain.Running core = CoreMain.serve(cache, "1.0", SLOW, CoreServerTest.TEST_LIBRARIES, () -> { })) {
            CoreLauncher.Address at = new CoreLauncher.Address(core.server().port(), CoreLauncher.token(cache));
            try (CoreClient first = CoreClient.connect(at, "1.0", event -> { }, () -> { });
                 CoreClient second = CoreClient.connect(at, "1.0", event -> { }, () -> { })) {
                assertInstanceOf(EditResult.Accepted.class, first.open(a));
                assertInstanceOf(EditResult.Accepted.class, second.open(a));

                assertInstanceOf(EditResult.Accepted.class, first.open(b));

                assertEquals(List.of(a, b), core.projects().projectDirs(), "a stays open, the second client on it");
            }
        }
    }

    @Test
    void closingABotKeepsItsRunLive(@TempDir Path cache, @TempDir Path projects) throws Exception {
        Path a = bot(projects, "a");
        Path b = bot(projects, "b");
        Files.writeString(a.resolve("src/main/java/com/mybot/Mybot.java"), RUNS);
        Files.writeString(a.resolve("loop"), "");
        try (CoreMain.Running core = CoreMain.serve(cache, "1.0", SLOW, CoreServerTest.TEST_LIBRARIES, () -> { })) {
            Projects open = core.projects();
            open.open(a);
            open.runBot(List.of());
            OpenProject running = open.project(a).orElseThrow();
            awaitTrue(running::running, () -> "a's bot never ran");

            open.open(b);
            assertEquals("a closes once its bot ends; stop ends it now.", open.closeProject(a, true));
            assertEquals(List.of(a, b), open.projectDirs(), "a stays while its bot runs");
            assertTrue(running.running(), "its run goes on");

            running.ask(new Request.Stop(0)).join();
            awaitTrue(() -> open.projectDirs().equals(List.of(b)), () -> "a closes once its run ended: "
                    + open.projectDirs());
        }
    }

    @Test
    void startingABotThatIsNotOpenOpensNothing(@TempDir Path cache, @TempDir Path projects, @TempDir Path data)
            throws Exception {
        Path a = bot(projects, "a");
        Path b = bot(projects, "b");
        Files.writeString(b.resolve("src/main/java/com/mybot/Mybot.java"), RUNS);
        Files.writeString(b.resolve("loop"), "");
        String before = System.getProperty(UserDirs.DATA_PROPERTY);
        System.setProperty(UserDirs.DATA_PROPERTY, data.toString());
        try (CoreMain.Running core = CoreMain.serve(cache, "1.0", SLOW, CoreServerTest.TEST_LIBRARIES, () -> { })) {
            Projects open = core.projects();
            HomeRuns runs = new HomeRuns(dir -> List.of(), RunRegistry.ofThisPc());
            open.homeRunsBy(runs);
            open.open(a);

            CoreEvent.RunsStarted started = open.startRuns(b, SeveralAsk.of(2), "home-1");

            assertEquals(2, started.runs().size(), started.words());
            assertEquals(List.of(a), open.projectDirs(), "b is not opened");
            assertEquals(2, SeveralRuns.of(runs.registry(), b).size(), "both of b's runs live");
            assertEquals(2, runs.stopAll(b));
            // Each stopped run releases its entry and deletes its plan on its own thread: left to race, they change
            // the folders while JUnit deletes them.
            awaitTrue(() -> liveRuns(data.resolve("live-runs")) == 0 && plans(b.resolve("target")) == 0,
                    () -> "the runs never let go of their files");
        } finally {
            if (before == null) System.clearProperty(UserDirs.DATA_PROPERTY);
            else System.setProperty(UserDirs.DATA_PROPERTY, before);
        }
    }

    @Test
    void aBotAPhoneStartsIsOpenForItsRunAndClosesWithIt(@TempDir Path cache, @TempDir Path projects)
            throws Exception {
        Path a = bot(projects, "a");
        Path b = bot(projects, "b");
        Files.writeString(b.resolve("src/main/java/com/mybot/Mybot.java"), RUNS);
        Files.writeString(b.resolve("loop"), "");
        try (CoreMain.Running core = CoreMain.serve(cache, "1.0", SLOW, CoreServerTest.TEST_LIBRARIES, () -> { })) {
            CoreLauncher.Address at = new CoreLauncher.Address(core.server().port(), CoreLauncher.token(cache));
            try (CoreClient studio = CoreClient.connect(at, "1.0", event -> { }, () -> { })) {
                studio.open(a);
                Projects open = core.projects();

                String run = open.startFromPhone(b);
                assertEquals(List.of(a, b), open.projectDirs());
                assertFalse(run.isBlank());
                String again = assertThrows(IllegalArgumentException.class, () -> open.startFromPhone(b)).getMessage();
                assertTrue(again.contains("running already"), again);

                HomeRuns.ofThisPc().stopAll(b);
                awaitTrue(() -> open.projectDirs().equals(List.of(a)), () -> "b closes at its run's end: "
                        + open.projectDirs());
            }
        }
    }

    @Test
    void aBotRunningApartIsNotStartedAgainFromAPhone(@TempDir Path cache, @TempDir Path projects, @TempDir Path data)
            throws Exception {
        Path b = bot(projects, "b");
        Files.writeString(b.resolve("src/main/java/com/mybot/Mybot.java"), RUNS);
        Files.writeString(b.resolve("loop"), "");
        String before = System.getProperty(UserDirs.DATA_PROPERTY);
        System.setProperty(UserDirs.DATA_PROPERTY, data.toString());
        try (CoreMain.Running core = CoreMain.serve(cache, "1.0", SLOW, CoreServerTest.TEST_LIBRARIES, () -> { })) {
            Projects open = core.projects();
            HomeRuns runs = new HomeRuns(dir -> List.of(), RunRegistry.ofThisPc());
            open.homeRunsBy(runs);
            open.startRuns(b, SeveralAsk.of(1), "home-1");

            String why = assertThrows(IllegalArgumentException.class, () -> open.startFromPhone(b)).getMessage();
            assertTrue(why.contains("running already"), why);
            assertEquals(List.of(), open.projectDirs());

            runs.stopAll(b);
            awaitTrue(() -> liveRuns(data.resolve("live-runs")) == 0 && plans(b.resolve("target")) == 0,
                    () -> "the run never let go of its files");
        } finally {
            if (before == null) System.clearProperty(UserDirs.DATA_PROPERTY);
            else System.setProperty(UserDirs.DATA_PROPERTY, before);
        }
    }

    @Test
    void thePilotsBotStaysWhileABotAPhoneStartedRuns(@TempDir Path cache, @TempDir Path projects) throws Exception {
        Path a = bot(projects, "a");
        Path b = bot(projects, "b");
        Files.writeString(b.resolve("src/main/java/com/mybot/Mybot.java"), RUNS);
        Files.writeString(b.resolve("loop"), "");
        try (CoreMain.Running core = CoreMain.serve(cache, "1.0", SLOW, CoreServerTest.TEST_LIBRARIES, () -> { })) {
            CoreLauncher.Address at = new CoreLauncher.Address(core.server().port(), CoreLauncher.token(cache));
            Projects open = core.projects();
            try (CoreClient studio = CoreClient.connect(at, "1.0", event -> { }, () -> { })) {
                studio.open(a);
                assertEquals(PilotState.Phase.ON, open.startPilot(TransportKind.LAN).phase());
                open.startFromPhone(b);

                // Answered once the project was left, so what it closed is closed by now.
                assertInstanceOf(EditResult.Accepted.class, studio.leave());
                assertEquals(List.of(a, b), open.projectDirs(), "a stays: the phone follows b through its pilot");
                assertTrue(open.pilot().busy());

                HomeRuns.ofThisPc().stopAll(b);
                awaitTrue(() -> open.projectDirs().isEmpty(), () -> "both close at b's end: " + open.projectDirs());
                awaitTrue(() -> !open.pilot().busy(), () -> "the pilot stops with the project it serves");
            }
        }
    }

    @Test
    void aBotThatDoesNotCompileIsNotStartedFromAPhoneAndIsLeftClosed(@TempDir Path cache, @TempDir Path projects)
            throws Exception {
        Path b = bot(projects, "b");
        Files.writeString(b.resolve("src/main/java/com/mybot/Mybot.java"), RUNS.replace("Thread.sleep", "Nothing.at"));
        try (CoreMain.Running core = CoreMain.serve(cache, "1.0", SLOW, CoreServerTest.TEST_LIBRARIES, () -> { })) {
            Projects open = core.projects();
            String why = assertThrows(IllegalArgumentException.class, () -> open.startFromPhone(b)).getMessage();
            assertFalse(why.isBlank());
            assertFalse(why.contains("Compiling"), why);
            awaitTrue(() -> open.projectDirs().isEmpty(), () -> "b is left closed: " + open.projectDirs());
        }
    }

    @Test
    void startingAnOpenBotGoesThroughItsProject(@TempDir Path cache, @TempDir Path projects, @TempDir Path data)
            throws Exception {
        Path a = bot(projects, "a");
        String before = System.getProperty(UserDirs.DATA_PROPERTY);
        System.setProperty(UserDirs.DATA_PROPERTY, data.toString());
        try (CoreMain.Running core = CoreMain.serve(cache, "1.0", SLOW, CoreServerTest.TEST_LIBRARIES, () -> { })) {
            CoreLauncher.Address at = new CoreLauncher.Address(core.server().port(), CoreLauncher.token(cache));
            List<CoreEvent> heard = new CopyOnWriteArrayList<>();
            try (CoreClient studio = CoreClient.connect(at, "1.0", heard::add, () -> { })) {
                assertInstanceOf(EditResult.Accepted.class, studio.open(a));

                CoreEvent.RunsStarted started = core.projects().startRuns(a, SeveralAsk.of(1), "home-2");

                assertEquals(1, started.runs().size(), started.words());
                awaitTrue(() -> heard.stream().anyMatch(event -> event instanceof CoreEvent.RunsStarted told
                        && told.asked().equals("home-2")), () -> "a's client heard its project start it: " + heard);
            }
            // The run releases its live-runs entry on its own thread once its bot ends: left to race, it writes
            // into the folder while JUnit deletes it (CI, 2026-12-14).
            awaitTrue(() -> liveRuns(data.resolve("live-runs")) == 0, () -> "the run never released its entry");
        } finally {
            if (before == null) System.clearProperty(UserDirs.DATA_PROPERTY);
            else System.setProperty(UserDirs.DATA_PROPERTY, before);
        }
    }

    /** An assistant's unnamed call stays on the bot it opened, whatever Studio shows since (plan 2026-11-30). */
    @Test
    void aSessionKeepsItsBotWhenStudioShowsAnother(@TempDir Path cache, @TempDir Path projects) throws Exception {
        Path a = bot(projects, "a");
        Path b = bot(projects, "b");
        try (CoreMain.Running core = CoreMain.serve(cache, "1.0", SLOW, CoreServerTest.TEST_LIBRARIES, () -> { })) {
            CoreLauncher.Address at = new CoreLauncher.Address(core.server().port(), CoreLauncher.token(cache));
            try (CoreClient studio = CoreClient.connect(at, "1.0", event -> { }, () -> { })) {
                Projects open = core.projects();
                as("one", () -> open.open(a));
                assertInstanceOf(EditResult.Accepted.class, studio.open(b));

                assertEquals(b, open.shown().orElseThrow());
                assertEquals(a, open.resolve(null, "one").dir());
                assertEquals(b, open.resolve(null, "two").dir(), "a session that opened none follows Studio");
            }
        }
    }

    @Test
    void aSessionWhoseBotClosedIsRefusedNotMoved(@TempDir Path cache, @TempDir Path projects) throws Exception {
        Path a = bot(projects, "a");
        Path b = bot(projects, "b");
        try (CoreMain.Running core = CoreMain.serve(cache, "1.0", SLOW, CoreServerTest.TEST_LIBRARIES, () -> { })) {
            CoreLauncher.Address at = new CoreLauncher.Address(core.server().port(), CoreLauncher.token(cache));
            try (CoreClient studio = CoreClient.connect(at, "1.0", event -> { }, () -> { })) {
                Projects open = core.projects();
                as("one", () -> open.open(a));
                assertInstanceOf(EditResult.Accepted.class, studio.open(b));

                McpSchema.CallToolResult closed = closeAs("two", core, Map.of("project", "a", "force", true));
                assertFalse(closed.isError(), text(closed));

                assertEquals("a is not open (open: b): open_project opens it.", open.resolve(null, "one").refused());
            }
        }
    }

    @Test
    void closeProjectRefusesAnothersBotUnlessForced(@TempDir Path cache, @TempDir Path projects) throws Exception {
        Path a = bot(projects, "a");
        try (CoreMain.Running core = CoreMain.serve(cache, "1.0", SLOW, CoreServerTest.TEST_LIBRARIES, () -> { })) {
            Projects open = core.projects();
            as("one", () -> open.open(a));

            McpSchema.CallToolResult refused = closeAs("two", core, Map.of("project", "a"));
            assertTrue(refused.isError() && text(refused).contains("Another assistant session works on a"),
                    text(refused));
            assertEquals(List.of(a), open.projectDirs());

            McpSchema.CallToolResult own = closeAs("one", core, Map.of());
            assertEquals("a is closed.", text(own), "its own it closes");
            assertEquals(List.of(), open.projectDirs());
        }
    }

    @Test
    void quitRefusesWhileAnotherSessionHoldsABot(@TempDir Path cache, @TempDir Path projects) throws Exception {
        Path a = bot(projects, "a");
        try (CoreMain.Running core = CoreMain.serve(cache, "1.0", SLOW, CoreServerTest.TEST_LIBRARIES, () -> { })) {
            Projects open = core.projects();
            as("one", () -> open.open(a));

            CoreLauncher.Address at = new CoreLauncher.Address(core.server().port(), CoreLauncher.token(cache));
            HttpResponse<Void> posted = HttpClient.newHttpClient().send(
                    HttpRequest.newBuilder(at.uri(CoreServer.QUIT))
                            .header("Authorization", "Bearer " + at.token())
                            .POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.discarding());
            assertEquals(409, posted.statusCode(), "a newer launcher does not end it either");

            ScopedValue.where(ServedTools.SESSION, "two").run(() -> {
                IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                        () -> open.quitCore(false));
                assertTrue(refused.getMessage().contains("An assistant session works on a"), refused.getMessage());
            });
            assertTrue(as("one", () -> open.quitCore(false)).contains("quits now"), "its holder may end it");
            assertTrue(as("two", () -> open.quitCore(true)).contains("core"), "as may anyone with force");
        }
    }

    /**
     * Studio registers its tools on a channel that opens nothing, and opens the bot it shows on another: its tool acts
     * on the shown bot, so a session on that bot may call it (plan 2026-11-30).
     */
    @Test
    void aToolsChannelThatOpensNothingActsOnTheShownBot(@TempDir Path cache, @TempDir Path projects) throws Exception {
        Path a = bot(projects, "a");
        Path b = bot(projects, "b");
        try (CoreMain.Running core = CoreMain.serve(cache, "1.0", SLOW, CoreServerTest.TEST_LIBRARIES, () -> { })) {
            CoreLauncher.Address at = new CoreLauncher.Address(core.server().port(), CoreLauncher.token(cache));
            CoreClient[] tools = new CoreClient[1];
            tools[0] = CoreClient.connect(at, "1.0", event -> { },
                    // Answered off the channel's reader, which reads the answer.
                    call -> Thread.ofVirtual().start(() -> answer(tools[0], call)), () -> { });
            try (CoreClient studioTools = tools[0];
                 CoreClient studio = CoreClient.connect(at, "1.0", event -> { }, () -> { })) {
                Projects open = core.projects();
                as("one", () -> open.open(a));
                assertInstanceOf(EditResult.Accepted.class, studio.open(a));
                assertInstanceOf(EditResult.Accepted.class, studioTools.tools(List.of(
                        "{\"name\":\"versions\",\"description\":\"Versions.\",\"inputSchema\":{\"type\":\"object\"}}"),
                        true));

                McpSchema.CallToolResult same = callAs("one", core, "versions", Map.of());
                assertEquals("answered by Studio", text(same));

                assertInstanceOf(EditResult.Accepted.class, studio.open(b));
                McpSchema.CallToolResult other = callAs("one", core, "versions", Map.of());
                assertTrue(other.isError() && text(other).contains("acts on b"), text(other));
            }
        }
    }

    /**
     * A bot an assistant opened stays once Studio leaves it, whichever opened it first; Studio shows it no more (plan
     * 2026-11-30).
     */
    @Test
    void studioLeavingNeverClosesTheSessionsBot(@TempDir Path cache, @TempDir Path projects) throws Exception {
        Path a = bot(projects, "a");
        Path b = bot(projects, "b");
        try (CoreMain.Running core = CoreMain.serve(cache, "1.0", SLOW, CoreServerTest.TEST_LIBRARIES, () -> { })) {
            CoreLauncher.Address at = new CoreLauncher.Address(core.server().port(), CoreLauncher.token(cache));
            try (CoreClient studio = CoreClient.connect(at, "1.0", event -> { }, () -> { })) {
                Projects open = core.projects();
                as("one", () -> open.open(a));
                assertInstanceOf(EditResult.Accepted.class, studio.open(a));
                assertInstanceOf(EditResult.Accepted.class, studio.leave());

                assertEquals(List.of(a), open.projectDirs(), "opened by the session, then by Studio");
                assertTrue(open.shown().isEmpty(), "no client is on it");

                assertInstanceOf(EditResult.Accepted.class, studio.open(b));
                as("one", () -> open.open(b));
                assertInstanceOf(EditResult.Accepted.class, studio.leave());

                assertEquals(List.of(a, b), open.projectDirs(), "opened by Studio, then by the session");
                assertTrue(open.shown().isEmpty(), "no client is on it");
            }
        }
    }

    /** A run kept past its client goes on past a later one that keeps nothing (plan 2026-11-30). */
    @Test
    void aKeptRunOutlivesALaterClient(@TempDir Path cache, @TempDir Path projects) throws Exception {
        Path a = bot(projects, "a");
        Files.writeString(a.resolve("src/main/java/com/mybot/Mybot.java"), RUNS);
        Files.writeString(a.resolve("loop"), "");
        try (CoreMain.Running core = CoreMain.serve(cache, "1.0", SLOW, CoreServerTest.TEST_LIBRARIES, () -> { })) {
            CoreLauncher.Address at = new CoreLauncher.Address(core.server().port(), CoreLauncher.token(cache));
            try (CoreClient first = CoreClient.connect(at, "1.0", event -> { }, () -> { });
                 CoreClient second = CoreClient.connect(at, "1.0", event -> { }, () -> { })) {
                Projects open = core.projects();
                assertInstanceOf(EditResult.Accepted.class, first.open(a));
                assertInstanceOf(EditResult.Accepted.class, first.run());
                OpenProject running = open.project(a).orElseThrow();
                awaitTrue(running::running, () -> "a's bot never ran");
                assertInstanceOf(EditResult.Accepted.class, first.leave(true));

                assertInstanceOf(EditResult.Accepted.class, second.open(a));
                assertInstanceOf(EditResult.Accepted.class, second.leave());

                assertEquals(List.of(a), open.projectDirs(), "the kept run holds a");
                assertTrue(running.running(), "its run goes on");

                running.ask(new Request.Stop(0)).join();
                awaitTrue(() -> open.projectDirs().isEmpty(), () -> "a closes once its run ended: "
                        + open.projectDirs());
            }
        }
    }

    /** A keep is of the run going then: once that ended with a client on the bot, a later run holds nothing. */
    @Test
    void aKeptRunThatEndedKeepsNoLaterRun(@TempDir Path cache, @TempDir Path projects) throws Exception {
        Path a = bot(projects, "a");
        Files.writeString(a.resolve("src/main/java/com/mybot/Mybot.java"), RUNS);
        Files.writeString(a.resolve("loop"), "");
        try (CoreMain.Running core = CoreMain.serve(cache, "1.0", SLOW, CoreServerTest.TEST_LIBRARIES, () -> { })) {
            CoreLauncher.Address at = new CoreLauncher.Address(core.server().port(), CoreLauncher.token(cache));
            List<CoreEvent> heard = new CopyOnWriteArrayList<>();
            try (CoreClient first = CoreClient.connect(at, "1.0", event -> { }, () -> { });
                 CoreClient second = CoreClient.connect(at, "1.0", heard::add, () -> { })) {
                Projects open = core.projects();
                assertInstanceOf(EditResult.Accepted.class, first.open(a));
                assertInstanceOf(EditResult.Accepted.class, first.run());
                OpenProject running = open.project(a).orElseThrow();
                awaitTrue(running::running, () -> "a's bot never ran");
                assertInstanceOf(EditResult.Accepted.class, first.leave(true));

                assertInstanceOf(EditResult.Accepted.class, second.open(a));
                running.ask(new Request.Stop(0)).join();
                awaitTrue(() -> ended(heard), () -> "the kept run never ended: " + heard);
                assertInstanceOf(EditResult.Accepted.class, second.run());
                awaitTrue(running::running, () -> "a's second run never ran");
                assertInstanceOf(EditResult.Accepted.class, second.leave());

                assertEquals(List.of(), open.projectDirs(), "nothing keeps the second run");
            }
        }
    }

    /** The core keeps it open, so a client taking it up again must read what a fresh open would (a pull, a rollback). */
    @Test
    void aClientTakingUpAKeptBotResolvesAChangedPomAgain(@TempDir Path cache, @TempDir Path projects)
            throws Exception {
        Path a = bot(projects, "a");
        AtomicInteger resolved = new AtomicInteger();
        try (CoreMain.Running core = CoreMain.serve(cache, "1.0", SLOW, counting(resolved), () -> { })) {
            CoreLauncher.Address at = new CoreLauncher.Address(core.server().port(), CoreLauncher.token(cache));
            Projects open = core.projects();
            as("one", () -> open.open(a));
            openAndLeave(at, a);
            openAndLeave(at, a);
            assertEquals(1, resolved.get(), "an unchanged pom is not resolved again");

            Files.writeString(a.resolve("pom.xml"), "<project/>");
            openAndLeave(at, a);
            awaitTrue(() -> resolved.get() == 2, () -> "resolved " + resolved.get() + " times");
        }
    }

    private static void openAndLeave(CoreLauncher.Address at, Path bot) {
        try (CoreClient client = CoreClient.connect(at, "1.0", event -> { }, () -> { })) {
            assertInstanceOf(EditResult.Accepted.class, client.open(bot));
            assertInstanceOf(EditResult.Accepted.class, client.leave());
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    /** The test libraries, each resolve counted. */
    private static OpenProject.Libraries counting(AtomicInteger resolved) {
        OpenProject.Libraries test = CoreServerTest.TEST_LIBRARIES;
        return new OpenProject.Libraries() {
            @Override
            public MavenService.Resolution resolve(ProjectConfig config, ProjectState state) throws IOException {
                resolved.incrementAndGet();
                return test.resolve(config, state);
            }

            @Override
            public ProjectAnalyzer analyzer(List<String> classpath, ProjectState state) {
                return test.analyzer(classpath, state);
            }

            @Override
            public void bind(ProjectConfig config, List<String> classpath) {
                test.bind(config, classpath);
            }

            @Override
            public void unbind() {
                test.unbind();
            }

            @Override
            public void reindex(ProjectAnalyzer analyzer, List<String> classpath) {
                test.reindex(analyzer, classpath);
            }
        };
    }

    private static boolean ended(List<CoreEvent> heard) {
        return heard.stream().anyMatch(event -> event instanceof CoreEvent.RunState state
                && state.phase() == CoreEvent.RunState.Phase.ENDED);
    }

    private static void answer(CoreClient client, Reply.Call call) {
        try {
            client.called(call.call(),
                    "{\"content\":[{\"type\":\"text\",\"text\":\"answered by Studio\"}],\"isError\":false}");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String as(String session, Supplier<String> call) {
        return ScopedValue.where(ServedTools.SESSION, session).call(call::get);
    }

    private static McpSchema.CallToolResult closeAs(String session, CoreMain.Running core,
                                                    Map<String, Object> arguments) {
        return callAs(session, core, "close_project", arguments);
    }

    private static McpSchema.CallToolResult callAs(String session, CoreMain.Running core, String tool,
                                                   Map<String, Object> arguments) {
        return ScopedValue.where(ServedTools.SESSION, session).call(() -> core.projects().servedTools().chosen()
                .get(tool).callHandler().apply(null, new McpSchema.CallToolRequest(tool, arguments)));
    }

    private static String text(McpSchema.CallToolResult result) {
        return String.join("\n", result.content().stream().filter(McpSchema.TextContent.class::isInstance)
                .map(content -> ((McpSchema.TextContent) content).text()).toList());
    }

    private static void awaitTrue(BooleanSupplier done, Supplier<String> why)
            throws InterruptedException {
        long until = System.nanoTime() + TimeUnit.MINUTES.toNanos(2);
        while (!done.getAsBoolean()) {
            assertTrue(System.nanoTime() < until, why);
            Thread.sleep(20);
        }
    }

    /** How many runs {@code dir} still lists: its {@code .json} entries. */
    private static long liveRuns(Path dir) {
        return count(dir, ".json");
    }

    /** The plans of runs that have not ended, {@code botmaker-run-<id>.properties}. */
    private static long plans(Path target) {
        return count(target, ".properties");
    }

    private static long count(Path dir, String ending) {
        if (!Files.isDirectory(dir)) return 0;
        try (Stream<Path> files = Files.list(dir)) {
            return files.filter(file -> file.getFileName().toString().endsWith(ending)).count();
        } catch (IOException e) {
            return -1;
        }
    }

    private static Path bot(Path projects, String name) throws IOException {
        Path project = projects.resolve(name);
        Path source = project.resolve("src/main/java/com/mybot/Mybot.java");
        Files.createDirectories(source.getParent());
        Files.writeString(source, "package com.mybot;\npublic class Mybot {\n    public static void main(String[] args) {\n"
                + "    }\n}\n");
        Files.writeString(project.resolve("pom.xml"), """
                <project><modelVersion>4.0.0</modelVersion><groupId>com.mybot</groupId>\
                <artifactId>%s</artifactId><version>1.0</version></project>
                """.formatted(name));
        return project.toAbsolutePath().normalize();
    }
}
