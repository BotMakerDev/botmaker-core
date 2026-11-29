// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.server;

import com.botmaker.core.calls.HomeRuns;
import com.botmaker.core.edit.EditResult;
import com.botmaker.core.event.CoreEvent;
import com.botmaker.core.run.claims.RunRegistry;
import com.botmaker.core.run.claims.SeveralAsk;
import com.botmaker.core.run.claims.SeveralRuns;
import com.botmaker.shared.tools.UserDirs;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.OptionalLong;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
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
            open.runBot();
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
        } finally {
            if (before == null) System.clearProperty(UserDirs.DATA_PROPERTY);
            else System.setProperty(UserDirs.DATA_PROPERTY, before);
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
        } finally {
            if (before == null) System.clearProperty(UserDirs.DATA_PROPERTY);
            else System.setProperty(UserDirs.DATA_PROPERTY, before);
        }
    }

    private static void awaitTrue(BooleanSupplier done, Supplier<String> why)
            throws InterruptedException {
        long until = System.nanoTime() + TimeUnit.MINUTES.toNanos(2);
        while (!done.getAsBoolean()) {
            assertTrue(System.nanoTime() < until, why);
            Thread.sleep(20);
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
