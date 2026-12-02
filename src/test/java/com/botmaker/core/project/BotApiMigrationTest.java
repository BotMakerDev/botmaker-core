// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.project;

import com.botmaker.core.config.HostBotApi;
import com.botmaker.core.services.MavenService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The open-time pass of the bot contract: bot-api in the pom, the coordinate, the moved imports. */
class BotApiMigrationTest {

    private static final String FARM = """
            package demo.params.bot;

            import com.botmaker.plugin.api.params.Param;
            import com.botmaker.sdk.api.secrets.Secret;

            import static com.botmaker.plugin.api.params.Param.Changes.DURING_RUN;

            /** The account a run plays. */
            @Param
            public class Farm {

                public String account() { return "a@example.com"; }

                public Secret password() { return Secret.of("farm password"); }

                @Param.Shown(changes = DURING_RUN)
                public int level() { return 1; }
            }
            """;

    private static final String POOLS = """
            package demo.params.bot;

            import com.botmaker.plugin.api.params.*;

            @Pools
            public class FarmPools {

                public Pool<String> accounts() { return Pool.of("a@example.com", "b@example.com").fills(Farm::account); }
            }
            """;

    private static final String MAIN = """
            package demo;

            import com.botmaker.sdk.api.params.Params;
            import demo.params.bot.Farm;

            public class Demo {

                public static void main(String[] args) {
                    // A comment the pass must keep, byte for byte.
                    Params.set(Farm::level,   2);
                }
            }
            """;

    @Test
    void anOldBotCompilesAfterOpen(@TempDir Path root) throws IOException {
        ProjectConfig config = ProjectConfig.forProject("Demo", root);
        Path bot = config.projectPath();
        Files.createDirectories(bot);
        Files.writeString(bot.resolve("pom.xml"), """
                <?xml version="1.0" encoding="UTF-8"?>
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>com.demo</groupId>
                  <artifactId>Demo</artifactId>
                  <version>0.0.1-SNAPSHOT</version>
                </project>
                """);
        Path sources = bot.resolve("src/main/java/demo");
        write(sources.resolve("params/bot/Farm.java"), FARM);
        write(sources.resolve("params/bot/FarmPools.java"), POOLS);
        write(sources.resolve("Demo.java"), MAIN);
        write(bot.resolve("starting-params/demo/params/bot/Farm.java"), FARM);

        BotApiMigration.Result result = BotApiMigration.run(config);

        assertEquals(4, result.rewritten().size(), result.report().toString());
        assertEquals(List.of(), compile(bot.resolve("src/main/java")));
        String farm = Files.readString(sources.resolve("params/bot/Farm.java"));
        assertEquals(FARM.replace("com.botmaker.plugin.api.params.Param", "com.botmaker.bot.params.Param")
                .replace("com.botmaker.sdk.api.secrets.Secret", "com.botmaker.bot.secrets.Secret"), farm);
        assertEquals(MAIN.replace("com.botmaker.sdk.api.params.Params", "com.botmaker.bot.params.Params"),
                Files.readString(sources.resolve("Demo.java")));
        assertEquals(farm, Files.readString(bot.resolve("starting-params/demo/params/bot/Farm.java")));
        String pools = Files.readString(sources.resolve("params/bot/FarmPools.java"));
        assertTrue(pools.contains("import com.botmaker.bot.params.*;\nimport com.botmaker.bot.pools.*;\n"), pools);
        assertEquals(Optional.of(BotApiMigration.botApi(bot).version()),
                MavenService.readDependencyVersion(bot, HostBotApi.GROUP_ID, HostBotApi.ARTIFACT_ID));
        // No GitHub origin: the coordinate is left as it was, for the first Publish to give.
        assertTrue(Files.readString(bot.resolve("pom.xml")).contains("<groupId>com.demo</groupId>"));
    }

    /**
     * Dev mode runs the host's own bot-api, as it does its plugins (2026-12-02): a released pin moves to the dev build's
     * {@code -SNAPSHOT} on open, so a bot compiles against what the editor offers (Call a Bot's {@code Calls.call}), and
     * leaving dev mode puts a {@code -SNAPSHOT} pin back on the release. A released pin outside dev mode is left alone.
     */
    @Test
    void devModePinsTheHostsOwnBotApiAndLeavingItPutsTheReleaseBack(@TempDir Path root) throws IOException {
        ProjectConfig config = ProjectConfig.forProject("Demo", root);
        Path bot = config.projectPath();
        Files.createDirectories(bot);
        Files.writeString(bot.resolve("pom.xml"), MavenService.blankPomXml(config, Optional.empty()));
        write(bot.resolve("src/main/java/demo/Demo.java"), MAIN);
        String coordinate = HostBotApi.GROUP_ID + ":" + HostBotApi.ARTIFACT_ID;
        MavenService.setDependencyVersions(bot, Map.of(coordinate, "0.0.9"));

        BotApiMigration.run(config);
        assertEquals(Optional.of("0.0.9"), pin(bot), "a released pin outside dev mode is the author's");

        StudioProjectSettings.empty().withDevMode(true).write(bot.resolve(ProjectConfig.STUDIO_DIR));
        BotApiMigration.run(config);
        assertEquals(Optional.of(HostBotApi.devVersion()), pin(bot), "dev mode: the host's own");

        MavenService.setDependencyVersions(bot, Map.of(coordinate, "0.0.9-SNAPSHOT"));
        StudioProjectSettings.empty().withDevMode(false).write(bot.resolve(ProjectConfig.STUDIO_DIR));
        BotApiMigration.run(config);
        assertEquals(Optional.of(HostBotApi.version()), pin(bot), "out of dev mode: no -SNAPSHOT left");
    }

    private static Optional<String> pin(Path bot) {
        return MavenService.readDependencyVersion(bot, HostBotApi.GROUP_ID, HostBotApi.ARTIFACT_ID);
    }

    @Test
    void aSecondOpenChangesNothing(@TempDir Path root) throws IOException {
        ProjectConfig config = ProjectConfig.forProject("Demo", root);
        Path bot = config.projectPath();
        Files.createDirectories(bot);
        Files.writeString(bot.resolve("pom.xml"), MavenService.blankPomXml(config, Optional.empty()));
        write(bot.resolve("src/main/java/demo/Demo.java"), MAIN);
        BotApiMigration.run(config);
        String pom = Files.readString(bot.resolve("pom.xml"));
        String main = Files.readString(bot.resolve("src/main/java/demo/Demo.java"));

        BotApiMigration.Result second = BotApiMigration.run(config);

        assertEquals(List.of(), second.report());
        assertEquals(Map.of(), second.rewritten());
        assertEquals(pom, Files.readString(bot.resolve("pom.xml")));
        assertEquals(main, Files.readString(bot.resolve("src/main/java/demo/Demo.java")));
    }

    @Test
    void aHalfMovedFileLosesTheOldImport() {
        String source = """
                package demo;

                import com.botmaker.plugin.api.params.*;
                import com.botmaker.bot.params.*;
                import com.botmaker.plugin.api.params.Pool;
                import com.botmaker.bot.pools.Pool;

                class Half {}
                """;
        String updated = BotApiMigration.rewriteImports(source);
        assertFalse(updated.contains("plugin.api.params"), updated);
        assertTrue(updated.contains("import com.botmaker.bot.params.*;"), updated);
        assertTrue(updated.contains("import com.botmaker.bot.pools.*;"), updated);
        assertEquals(updated, BotApiMigration.rewriteImports(updated));
    }

    @Test
    void aNameWrittenOutInFullMovesToo() {
        String source = """
                package demo;

                @com.botmaker.plugin.api.params.Param
                class Spelled {
                    @com.botmaker.plugin.api.params.Param.Shown(changes = com.botmaker.plugin.api.params.Param.Changes.DURING_RUN)
                    public int level() { return 1; }
                    void keep() { com.botmaker.sdk.api.params.Params.set(Spelled::level, 2); }
                }
                """;
        assertEquals(source.replace("com.botmaker.plugin.api.params.", "com.botmaker.bot.params.")
                        .replace("com.botmaker.sdk.api.params.Params", "com.botmaker.bot.params.Params"),
                BotApiMigration.rewriteImports(source));
    }

    @Test
    void theIdentityFollowsOrigin(@TempDir Path root) throws Exception {
        assertEquals(Optional.of(new BotIdentity("com.github.BotMakerDev", "botmaker-google-sign-in")),
                BotIdentity.ofOrigin("git@github.com:BotMakerDev/botmaker-google-sign-in.git"));
        assertEquals(Optional.of(new BotIdentity("com.github.LiQiyeDev", "SwordXStaff")),
                BotIdentity.ofOrigin("https://github.com/LiQiyeDev/SwordXStaff.git"));
        assertEquals(Optional.empty(), BotIdentity.ofOrigin("https://gitlab.com/someone/bot.git"));

        ProjectConfig config = ProjectConfig.forProject("SignIn", root);
        Path bot = config.projectPath();
        Files.createDirectories(bot);
        Files.writeString(bot.resolve("pom.xml"), MavenService.blankPomXml(config, Optional.empty()));
        git(bot, "init", "-q");
        git(bot, "remote", "add", "origin", "git@github.com:BotMakerDev/botmaker-google-sign-in.git");
        // upstream, a cloned bot's author, decides nothing.
        git(bot, "remote", "add", "upstream", "https://github.com/Someone/other.git");

        BotApiMigration.run(config);

        String pom = Files.readString(bot.resolve("pom.xml"));
        assertTrue(pom.contains("<groupId>com.github.BotMakerDev</groupId>"), pom);
        assertTrue(pom.contains("<artifactId>botmaker-google-sign-in</artifactId>"), pom);
    }

    @Test
    void noOriginNoLoginIsLocal(@TempDir Path root) {
        Path bot = root.resolve("GoogleSignOut");
        assertEquals("local.GoogleSignOut:GoogleSignOut", BotIdentity.coordinate(bot, Optional.empty()).toString());
        assertEquals("com.github.LiQiyeDev:GoogleSignOut",
                BotIdentity.coordinate(bot, Optional.of("LiQiyeDev")).toString());
    }

    @Test
    void aNewPomNamesBotApiAndTheIdentity(@TempDir Path root) throws IOException {
        ProjectConfig config = ProjectConfig.forProject("Fresh", root);
        String pom = MavenService.blankPomXml(config, Optional.empty());
        assertTrue(pom.contains("<groupId>local.Fresh</groupId>"), pom);
        assertTrue(pom.contains("<artifactId>" + HostBotApi.ARTIFACT_ID + "</artifactId>"), pom);
        Files.createDirectories(config.projectPath());
        Files.writeString(config.projectPath().resolve("pom.xml"), pom);
        assertFalse(MavenService.readUserLibraries(config.projectPath()).stream()
                .anyMatch(l -> l.artifactId().equals(HostBotApi.ARTIFACT_ID)), "bot-api is not a user library");
    }

    @Test
    void theMigrationIsJournaled(@TempDir Path root) throws IOException {
        ProjectConfig config = ProjectConfig.forProject("Demo", root);
        Path main = config.projectPath().resolve("src/main/java/demo/Demo.java");
        write(main, MAIN);
        FileJournal journal = new FileJournal();

        journal.keeping(() -> BotApiMigration.run(config));

        assertEquals(MAIN, journal.before().get(main.toAbsolutePath().normalize()));
    }

    @Test
    void aFailedFileRestoresTheEarlierOnes(@TempDir Path root) throws IOException {
        ProjectConfig config = ProjectConfig.forProject("Demo", root);
        Path src = config.projectPath().resolve("src/main/java");
        Path first = src.resolve("a/Demo.java");
        Path locked = src.resolve("z/Demo.java");
        write(first, MAIN);
        write(locked, MAIN);
        Path dir = locked.getParent();
        assertTrue(dir.toFile().setWritable(false));
        try {
            BotApiMigration.Result result = BotApiMigration.run(config);

            assertTrue(result.rewritten().isEmpty(), result.report().toString());
            assertEquals(MAIN, Files.readString(first), "the earlier file is back as it was");
            assertEquals(MAIN, Files.readString(locked));
        } finally {
            dir.toFile().setWritable(true);
        }
    }

    @Test
    void aFileThatDoesNotParseIsLeftAloneAndTheRestMigrate(@TempDir Path root) throws IOException {
        ProjectConfig config = ProjectConfig.forProject("Demo", root);
        Path src = config.projectPath().resolve("src/main/java/demo");
        String broken = "import com.botmaker.sdk.api.params.Params;\nclass B { void f( {";
        write(src.resolve("Demo.java"), MAIN);
        write(src.resolve("B.java"), broken);

        BotApiMigration.Result result = BotApiMigration.run(config);

        assertEquals(1, result.rewritten().size(), result.report().toString());
        assertEquals(broken, Files.readString(src.resolve("B.java")));
        assertTrue(Files.readString(src.resolve("Demo.java")).contains("com.botmaker.bot.params.Params"));
    }

    private static void write(Path file, String text) throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, text);
    }

    private static void git(Path dir, String... args) throws Exception {
        List<String> command = new ArrayList<>(List.of("git", "-C", dir.toString()));
        command.addAll(List.of(args));
        assertEquals(0, new ProcessBuilder(command).inheritIO().start().waitFor());
    }

    /** The compile errors of every source under {@code root}, against this test's classpath. */
    private static List<String> compile(Path root) throws IOException {
        JavaCompiler javac = ToolProvider.getSystemJavaCompiler();
        List<String> args = new ArrayList<>(List.of("-proc:none", "-d", root.resolveSibling("classes").toString(),
                "-cp", System.getProperty("java.class.path")));
        try (Stream<Path> walk = Files.walk(root)) {
            walk.filter(p -> p.toString().endsWith(".java")).forEach(p -> args.add(p.toString()));
        }
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        int code = javac.run(null, null, err, args.toArray(String[]::new));
        return code == 0 ? List.of() : List.of(err.toString());
    }
}
