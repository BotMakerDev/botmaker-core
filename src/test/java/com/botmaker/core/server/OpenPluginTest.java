// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
package com.botmaker.core.server;

import com.botmaker.core.project.ProjectKind;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A plugin project open in the core beside the bots (plan {@code 2026-12-19-plugin-project.md} phase 1). */
class OpenPluginTest {

    private static final CoreServer.Idle SLOW = new CoreServer.Idle(Duration.ofMinutes(10), Duration.ofSeconds(30));

    /** A library {@code greeter} and its plugin {@code greeter-plugin}, as {@code plugin new} writes them. */
    static Path pluginRepository(Path parent) throws IOException {
        Path repo = Files.createDirectories(parent.resolve("greeter-repo"));
        Files.writeString(repo.resolve("pom.xml"), pom("greeter-parent", "pom",
                "<modules><module>greeter</module><module>greeter-plugin</module></modules>"));
        Path library = Files.createDirectories(repo.resolve("greeter/src/main/java"));
        Files.writeString(library.getParent().getParent().getParent().resolve("pom.xml"), pom("greeter", "jar", ""));
        Path plugin = Files.createDirectories(repo.resolve("greeter-plugin/src/main/java"));
        // A plugin that does not compile opens all the same: opening builds nothing.
        Files.writeString(plugin.resolve("Broken.java"), "class Broken { not java");
        Files.writeString(repo.resolve("greeter-plugin/pom.xml"), pom("greeter-plugin", "jar",
                "<properties><botmaker.plugin>example.GreeterPlugin</botmaker.plugin></properties>"));
        return repo;
    }

    private static String as(String session, Supplier<String> call) {
        return ScopedValue.where(ServedTools.SESSION, session).call(call::get);
    }

    private static String pom(String artifactId, String packaging, String more) {
        return "<project xmlns=\"http://maven.apache.org/POM/4.0.0\"><modelVersion>4.0.0</modelVersion>"
                + "<groupId>com.example</groupId><artifactId>" + artifactId + "</artifactId><version>1.0.0</version>"
                + "<packaging>" + packaging + "</packaging>" + more + "</project>";
    }

    @Test
    void theKindIsReadFromThePoms(@TempDir Path dir) throws IOException {
        Path repo = pluginRepository(dir);
        assertEquals(ProjectKind.PLUGIN, ProjectKind.of(repo));
        assertEquals(ProjectKind.PLUGIN, ProjectKind.of(repo.resolve("greeter-plugin")), "its plugin module");
        assertEquals(repo, ProjectKind.pluginRepository(repo.resolve("greeter-plugin")).orElseThrow(),
                "the module's repository is the aggregator");
        assertEquals(ProjectKind.BOT, ProjectKind.of(repo.resolve("greeter")), "a library alone is no plugin");
        assertEquals(ProjectKind.UNKNOWN, ProjectKind.of(Files.createDirectories(dir.resolve("empty"))));
        assertEquals(ProjectKind.PLUGIN, ProjectKind.fromId("plugin"));
        assertEquals(ProjectKind.UNKNOWN, ProjectKind.fromId("nonsense"));
    }

    @Test
    void anOpenPluginHoldsItsLock(@TempDir Path dir) throws IOException {
        Path repo = pluginRepository(dir);
        try (OpenPlugin open = OpenPlugin.open(repo.resolve("greeter-plugin"))) {
            assertEquals(repo, open.directory(), "opened at its repository");
            assertEquals(repo.resolve("greeter-plugin"), open.pluginModule());
            assertThrows(ProjectLock.Held.class, () -> OpenPlugin.open(repo));
            assertEquals(3, open.alone(() -> 3));
        }
        try (OpenPlugin again = OpenPlugin.open(repo)) {
            assertEquals(repo, again.directory(), "its close let it go");
        }
        assertThrows(IllegalArgumentException.class, () -> OpenPlugin.open(repo.resolve("greeter")));
    }

    /** The core opens a plugin by open_project, the bot tools refuse it by name, and close_project closes it. */
    @Test
    void theBotToolsRefuseAPluginProject(@TempDir Path cache, @TempDir Path dir) throws Exception {
        Path repo = pluginRepository(dir);
        try (CoreMain.Running core = CoreMain.serve(cache, "1.0", SLOW, CoreServerTest.TEST_LIBRARIES, () -> { })) {
            Projects projects = core.projects();
            String opened = as("s1", () -> projects.open(repo.resolve("greeter-plugin")));
            assertTrue(opened.startsWith("greeter-repo is a plugin project"), opened);
            assertTrue(projects.plugin(repo).isPresent());
            assertFalse(projects.hasOpen(), "no bot is open");

            String refusal = "greeter-repo is a plugin project: this tool works on a bot. plugin_engine works on a "
                    + "plugin; open_project opens a bot.";
            assertEquals(refusal, projects.resolve(null, "s1").refused(), "the session's own");
            assertEquals(refusal, projects.resolve("greeter-repo", null).refused(), "named");
            assertEquals(ServedTools.Resolved.NONE_OPEN, projects.resolve(null, null), "no bot for another");
            IllegalArgumentException run = assertThrows(IllegalArgumentException.class,
                    () -> as("s1", () -> projects.runBot(List.of())));
            assertTrue(run.getMessage().startsWith("greeter-repo is a plugin project"), run.getMessage());
            assertEquals(repo, projects.resolveAny(null, "s1").dir(), "close_project reaches it");

            assertEquals("greeter-repo is closed.", as("s1", () -> projects.closeProject(false, false)));
            assertTrue(projects.plugin(repo).isEmpty());
            try (OpenPlugin free = OpenPlugin.open(repo)) {
                assertEquals(repo, free.directory(), "its lock went with it");
            }
            // Closed, its folder named is still no bot to run.
            assertTrue(projects.resolveBot(repo.toString(), null).dir() == null, "never a bot folder");
        }
    }

    /** Beside an open bot, a plugin is no second bot: an unnamed call still goes to the bot, a named one is refused. */
    @Test
    void aBotBesideAPluginIsStillTheOnlyBot(@TempDir Path cache, @TempDir Path dir) throws Exception {
        Path repo = pluginRepository(dir);
        Path bot = ServedToolsTest.bot(dir, "mybot");
        try (CoreMain.Running core = CoreMain.serve(cache, "1.0", SLOW, CoreServerTest.TEST_LIBRARIES, () -> { })) {
            Projects projects = core.projects();
            projects.open(bot);
            projects.open(repo);
            assertEquals(bot, projects.resolve(null, null).dir(), "the only bot");
            String refused = projects.resolveBot("greeter-repo", null).refused();
            assertTrue(refused != null && refused.startsWith("greeter-repo is a plugin project"), refused);
            assertEquals(repo, projects.resolveAny("greeter-repo", null).dir());
        }
    }
}
