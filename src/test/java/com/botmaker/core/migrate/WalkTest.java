// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.migrate;

import com.botmaker.core.TestSources;
import com.botmaker.java.index.BotIndex;
import com.botmaker.java.index.nav.Refactor;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * A bot that skips releases meets each one's rules (2026-12-16, {@link Walk}): one fixture plugin, released several
 * times under one coordinate, deprecates an element with a rule in one release and deletes it in the next.
 */
class WalkTest {

    @TempDir
    static Path dir;

    private static String contract;
    private static final Map<Path, Path> SOURCES = new HashMap<>();

    private static Path screen1;
    private static Path screen2;
    private static Path screen3;
    private static Path pad1;
    private static Path pad2;
    private static Path pad4;
    private static Path pad5;

    private static final String SCREEN_1 = """
            package lib;
            public class Screen {
                public static Screen named(String name) { return new Screen(); }
                public Screen marker(String marker) { return this; }
            }
            """;
    private static final String SCREEN_2 = """
            package lib;
            public class Screen {
                public static Screen named(String name) { return new Screen(); }
                @Deprecated(forRemoval = true)
                public Screen marker(String marker) { return this; }
                public Screen markers(java.util.List<String> markers) { return this; }
            }
            """;
    private static final String SCREEN_RULE = """
            package lib;

            import com.botmaker.plugin.api.meta.Migrate;
            import java.util.List;

            final class Migrations {
                @Migrate(Screen.class)
                static Screen marker(@Migrate.Self Screen self, String marker) {
                    return self.markers(List.of(marker));
                }
            }
            """;
    private static final String SCREEN_3 = """
            package lib;
            public class Screen {
                public static Screen named(String name) { return new Screen(); }
                public Screen markers(java.util.List<String> markers) { return this; }
            }
            """;
    private static final String SCREEN_BOT = """
            package bot;

            import lib.Screen;

            public class Bot {
                static Screen HOME = Screen.named("home").marker("a");
            }
            """;

    /** Release 2 renames {@code a} to {@code b}, 4 renames {@code b} to {@code c}: each by the old method's own body. */
    private static final String PAD_1 = """
            package lib;
            public class Pad {
                public static Pad of() { return new Pad(); }
                public Pad a() { return this; }
            }
            """;
    private static final String PAD_2 = """
            package lib;
            public class Pad {
                public static Pad of() { return new Pad(); }
                @Deprecated(forRemoval = true)
                public Pad a() { return b(); }
                public Pad b() { return this; }
            }
            """;
    private static final String PAD_4 = """
            package lib;
            public class Pad {
                public static Pad of() { return new Pad(); }
                @Deprecated(forRemoval = true)
                public Pad b() { return c(); }
                public Pad c() { return this; }
            }
            """;
    private static final String PAD_5 = """
            package lib;
            public class Pad {
                public static Pad of() { return new Pad(); }
                public Pad c() { return this; }
            }
            """;
    private static final String PAD_BOT = """
            package bot;

            import lib.Pad;

            public class Bot {
                static Pad P = Pad.of().a();
            }
            """;

    private static final String NO_RULES = "package bot;\n\nfinal class Migrations {}\n";
    private static final String OWN_RULE = """
            package bot;

            import com.botmaker.plugin.api.meta.Migrate;
            import lib.Screen;

            final class Migrations {
                @Migrate(Screen.class)
                static Screen marker(@Migrate.Self Screen self, String marker) {
                    return self;
                }
            }
            """;

    @BeforeAll
    static void releases() throws IOException {
        contract = TestSources.contractOnClasspath();
        screen1 = release("screen", "1", Map.of("Screen", SCREEN_1));
        screen2 = release("screen", "2", Map.of("Screen", SCREEN_2, "Migrations", SCREEN_RULE));
        screen3 = release("screen", "3", Map.of("Screen", SCREEN_3));
        pad1 = release("pad", "1", Map.of("Pad", PAD_1));
        pad2 = release("pad", "2", Map.of("Pad", PAD_2));
        pad4 = release("pad", "4", Map.of("Pad", PAD_4));
        pad5 = release("pad", "5", Map.of("Pad", PAD_5));
    }

    private static PluginRules shipping() {
        return new PluginRules((jar, coordinate) -> Optional.ofNullable(SOURCES.get(jar)));
    }

    /** A bot on 1 upgraded to 3 walks 2: the move from 2 to 3 meets the rule 2 ships before 3 deletes the element. */
    @Test
    void aBotThatSkipsTheReleaseWithTheRuleStillMeetsIt() throws IOException {
        BotIndex now = bot(SCREEN_BOT, NO_RULES, screen1);
        Walk.Walked walked = Walk.over(now, "screen 1", List.of(step("2", screen2)), classpath(screen3), true,
                shipping());

        assertEquals(List.of("screen 2"), walked.carried().stream().map(Walk.Carried::release).toList());
        assertEquals(1, walked.carried().getFirst().uses());
        assertTrue(walked.last().broken().isEmpty(), () -> "still broken: " + walked.last().broken());
        BotIndex ended = ended(walked);
        String bot = botSource(ended);
        assertTrue(bot.contains("Screen.named(\"home\").markers(List.of(\"a\"))"), bot);
        assertTrue(compiles(ended), bot);
    }

    /** With no release walked the move is the one step it always was: the rule is never met, the element open. */
    @Test
    void withNoReleaseBetweenTheRuleIsNeverMet() throws IOException {
        BotIndex now = bot(SCREEN_BOT, NO_RULES, screen1);
        Walk.Walked walked = Walk.over(now, "screen 1", List.of(), classpath(screen3), true, shipping());

        assertTrue(walked.rewrites().isEmpty());
        assertTrue(walked.carried().isEmpty());
        assertEquals(List.of(Broken.State.NONE), walked.last().broken().stream().map(Broken::state).toList());
    }

    /**
     * Two renames in a chain, each by the old method's own body: 2 renames {@code a}, met by the move from 2 to 4,
     * and 4 renames it again, met by the move from 4 to 5.
     */
    @Test
    void twoRulesInAChainAreEachApplied() throws IOException {
        BotIndex now = bot(PAD_BOT, NO_RULES, pad1);
        Walk.Walked walked = Walk.over(now, "pad 1", List.of(step("2", pad2), step("4", pad4)), classpath(pad5),
                true, shipping());

        assertEquals(List.of("pad 2", "pad 4"), walked.carried().stream().map(Walk.Carried::release).toList());
        assertTrue(walked.carried().stream().allMatch(step -> step.uses() == 1), () -> "" + walked.carried());
        assertTrue(walked.last().broken().isEmpty(), () -> "still broken: " + walked.last().broken());
        BotIndex ended = ended(walked);
        String bot = botSource(ended);
        assertTrue(bot.contains("Pad.of().c()"), bot);
        assertTrue(compiles(ended), bot);
    }

    /**
     * A release between that could not be had is not walked: the rule only it ships is not met, and the element, gone
     * before the last release walked, is still seen broken against the jars the bot left, for its default rule.
     */
    @Test
    void aMissingMiddleReleaseIsPassedOver() throws IOException {
        BotIndex now = bot(PAD_BOT, NO_RULES, pad1);
        Walk.Walked walked = Walk.over(now, "pad 1", List.of(step("4", pad4)), classpath(pad5), true, shipping());

        assertTrue(walked.rewrites().isEmpty(), () -> "rewrote " + walked.rewrites());
        assertTrue(walked.carried().isEmpty());
        assertTrue(botSource(walked.last().now()).contains("Pad.of().a()"));
        assertEquals(List.of(Broken.State.NONE), walked.last().broken().stream().map(Broken::state).toList());
    }

    /** The bot's own rule for an element wins over the plugin's, applied first from the release it leaves. */
    @Test
    void theBotsOwnRuleWinsOverTheOneAReleaseShips() throws IOException {
        BotIndex now = bot(SCREEN_BOT, OWN_RULE, screen1);
        Walk.Walked walked = Walk.over(now, "screen 1", List.of(step("2", screen2)), classpath(screen3), true,
                shipping());

        assertEquals(List.of(""), walked.carried().stream().map(Walk.Carried::release).toList());
        BotIndex ended = ended(walked);
        String bot = botSource(ended);
        assertTrue(bot.contains("Screen.named(\"home\");"), bot);
        assertFalse(bot.contains("markers"), bot);
        assertTrue(compiles(ended), bot);
    }

    private static Walk.Step step(String release, Path jar) {
        return new Walk.Step(jar.getFileName().toString().split("-")[0] + " " + release, classpath(jar));
    }

    private static List<String> classpath(Path jar) {
        return List.of(jar.toString(), contract);
    }

    /** The bot after the last step, its rules applied as an upgrade applies them. */
    private static BotIndex ended(Walk.Walked walked) {
        Rewrite.Result result = walked.last().plan(false);
        return result.outcome() instanceof Refactor.Planned planned
                ? walked.last().now().with(planned.rewrites()) : walked.last().now();
    }

    private static String botSource(BotIndex index) {
        return index.sources().entrySet().stream()
                .filter(e -> e.getKey().getFileName().toString().equals("Bot.java"))
                .map(Map.Entry::getValue).findFirst().orElseThrow();
    }

    private static boolean compiles(BotIndex index) {
        return index.errors().values().stream().allMatch(List::isEmpty);
    }

    private static BotIndex bot(String botClass, String rules, Path pluginJar) throws IOException {
        Path root = Files.createTempDirectory(dir, "bot").resolve("src/main/java");
        Map<Path, String> sources = new LinkedHashMap<>();
        sources.put(root.resolve("bot/Bot.java").toAbsolutePath().normalize(), botClass);
        sources.put(root.resolve("bot/Migrations.java").toAbsolutePath().normalize(), rules);
        for (Map.Entry<Path, String> entry : sources.entrySet()) {
            Files.createDirectories(entry.getKey().getParent());
            Files.writeString(entry.getKey(), entry.getValue());
        }
        return BotIndex.over(sources, classpath(pluginJar), root);
    }

    /** One release of plugin {@code fixture:<artifact>}: its jar, and its sources jar kept for {@link #shipping}. */
    private static Path release(String artifact, String version, Map<String, String> classes) throws IOException {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        assumeTrue(compiler != null, "no platform compiler on this JRE; the fixture jars cannot be built");
        String label = artifact + "-" + version;
        Path src = Files.createDirectories(dir.resolve("src-" + label + "/lib"));
        for (Map.Entry<String, String> entry : classes.entrySet()) {
            Files.writeString(src.resolve(entry.getKey() + ".java"), entry.getValue(), StandardCharsets.UTF_8);
        }
        Path out = Files.createDirectories(dir.resolve("classes-" + label));
        List<String> args = new ArrayList<>(List.of("-cp", contract, "-d", out.toString()));
        try (Stream<Path> files = Files.list(src)) {
            files.forEach(file -> args.add(file.toString()));
        }
        assertEquals(0, compiler.run(null, null, null, args.toArray(String[]::new)), label + " must compile");
        Path pom = out.resolve("META-INF/maven/fixture/" + artifact + "/pom.xml");
        Files.createDirectories(pom.getParent());
        Files.writeString(pom, """
                <project>
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>fixture</groupId>
                  <artifactId>%s</artifactId>
                  <version>%s</version>
                  <name>Fixture %s</name>
                  <properties><botmaker.plugin>lib.plugin.Plugin</botmaker.plugin></properties>
                </project>
                """.formatted(artifact, version, artifact));
        Path jar = jarred(out, dir.resolve(label + ".jar"));
        SOURCES.put(jar, jarred(src.getParent(), dir.resolve(label + "-sources.jar")));
        return jar;
    }

    private static Path jarred(Path from, Path jar) throws IOException {
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar));
             Stream<Path> walk = Files.walk(from)) {
            for (Path file : walk.filter(Files::isRegularFile).toList()) {
                out.putNextEntry(new JarEntry(from.relativize(file).toString().replace('\\', '/')));
                out.write(Files.readAllBytes(file));
                out.closeEntry();
            }
        }
        return jar;
    }
}
