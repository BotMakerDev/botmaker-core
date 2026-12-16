// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.migrate;

import com.botmaker.core.TestSources;
import com.botmaker.java.index.nav.Refactor;
import com.botmaker.java.index.BotIndex;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * A plugin's own {@code @Migrate} rules, read from its sources jar (2026-10-28): a fixture plugin whose release N
 * marks {@code Screen.marker} deprecated and ships its rule, and whose release N+1 removes both. The bot is
 * migrated on N, where the element still compiles, and from N to N+1, where it is gone.
 */
class PluginRulesTest {

    @TempDir
    static Path dir;

    private static Path deprecatedJar;
    private static Path deprecatedSources;
    private static Path twinsJar;
    private static Path twinsSources;
    private static Path removedJar;
    private static String contract;

    private static final String SCREEN_DEPRECATED = """
            package lib;
            public class Screen {
                public static Screen named(String name) { return new Screen(); }
                @Deprecated(forRemoval = true)
                public Screen marker(String marker) { return this; }
                public Screen markers(java.util.List<String> markers) { return this; }
            }
            """;
    private static final String SCREEN_REMOVED = """
            package lib;
            public class Screen {
                public static Screen named(String name) { return new Screen(); }
                public Screen markers(java.util.List<String> markers) { return this; }
            }
            """;
    private static final String RULES = """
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
    private static final String TWIN = """
            package lib;

            import com.botmaker.plugin.api.meta.Migrate;

            final class MoreMigrations {
                @Migrate(Screen.class)
                static Screen marker(@Migrate.Self Screen self, String marker) {
                    return self;
                }
            }
            """;

    private static final String OVERREACH = """
            package lib;

            import com.botmaker.plugin.api.meta.Migrate;

            final class Migrations {
                @Migrate(Screen.class)
                static Screen named(String name) {
                    return new Screen();
                }

                @Migrate(String.class)
                static String strip(@Migrate.Self String self) {
                    return self;
                }
            }
            """;

    private static final String BOT = """
            package bot;

            import lib.Screen;

            public class Bot {
                static Screen HOME = Screen.named("home").marker("a");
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
    static void jars() throws IOException {
        contract = TestSources.contractOnClasspath();
        deprecatedJar = plugin("deprecated", Map.of("Screen", SCREEN_DEPRECATED, "Migrations", RULES));
        deprecatedSources = sources("deprecated", Map.of("Screen", SCREEN_DEPRECATED, "Migrations", RULES));
        twinsJar = plugin("twins", Map.of("Screen", SCREEN_DEPRECATED, "Migrations", RULES, "MoreMigrations", TWIN));
        twinsSources = sources("twins", Map.of("Screen", SCREEN_DEPRECATED, "Migrations", RULES,
                "MoreMigrations", TWIN));
        removedJar = plugin("removed", Map.of("Screen", SCREEN_REMOVED));
        overreachJar = plugin("overreach", Map.of("Screen", SCREEN_DEPRECATED, "Migrations", OVERREACH));
        overreachSources = sources("overreach", Map.of("Screen", SCREEN_DEPRECATED, "Migrations", OVERREACH));
    }

    private static Path overreachJar;
    private static Path overreachSources;

    /** Each plugin jar's sources jar, as the fixture built it; none for the release that removed the rule. */
    private static PluginRules shipping() {
        return new PluginRules((jar, coordinate) -> Optional.ofNullable(Map.of(
                deprecatedJar, deprecatedSources, twinsJar, twinsSources, overreachJar, overreachSources).get(jar)));
    }

    private static final String INPUT = """
            package lib;
            public interface Input {
                Input leaving();
                @Deprecated(forRemoval = true)
                default Input leaves() { return leaving(); }
            }
            """;
    private static final String BUTTON = """
            package lib;
            public record Button(boolean left) implements Input {
                public static Button of() { return new Button(false); }
                @Override
                public Button leaving() { return new Button(true); }
                @Override
                @Deprecated(forRemoval = true)
                public Button leaves() { return leaving(); }
            }
            """;
    private static final String OVERRIDE_RULES = """
            package lib;

            import com.botmaker.plugin.api.meta.Migrate;

            final class Migrations {
                @Migrate(Input.class)
                static Input leaves(@Migrate.Self Input self) {
                    return self.leaving();
                }

                @Migrate(Button.class)
                static Button leaves(@Migrate.Self Button self) {
                    return self.leaving();
                }
            }
            """;
    private static final String OVERRIDE_BOT = """
            package bot;

            import lib.Button;
            import lib.Input;

            public class Bot {
                static Button OK = Button.of().leaves();
                static Input ANY = ((Input) Button.of()).leaves();
            }
            """;

    /**
     * A plugin renames an annotation it deprecates, with the new one beside it in the same release: every class it
     * marks takes the new name and import, and the bot compiles (2026-11-06).
     */
    @Test
    void aPluginsTypeRuleRenamesAnAnnotationItDeprecates() throws IOException {
        Map<String, String> classes = Map.of(
                "Old", "package lib; @Deprecated(forRemoval = true) public @interface Old {}",
                "Fresh", "package lib; public @interface Fresh {}",
                "Migrations", """
                        package lib;

                        import com.botmaker.plugin.api.meta.Migrate;

                        final class Migrations {
                            @Migrate(value = Old.class, kind = Migrate.Kind.TYPE)
                            static Fresh old() {
                                return null;
                            }
                        }
                        """);
        Path jar = plugin("annotation", classes);
        Path sources = sources("annotation", classes);
        BotIndex now = bot("""
                package bot;

                import lib.Old;

                @Old
                public class Bot {}
                """, NO_RULES, jar);
        Migration migration = Migration.of(now, now.classpath(),
                new PluginRules((at, coordinate) -> Optional.ofNullable(at.equals(jar) ? sources : null)));
        for (Rule rule : migration.rules()) assertNull(rule.problem(), rule.toString());

        Rewrite.Result result = migration.plan(false);
        Refactor.Planned planned = assertInstanceOf(Refactor.Planned.class, result.outcome(),
                () -> result.outcome() + " left " + result.left());
        assertTrue(result.left().isEmpty(), () -> "left " + result.left());
        String bot = planned.rewrites().values().iterator().next();
        assertTrue(bot.contains("@Fresh\n"), bot);
        assertTrue(bot.contains("import lib.Fresh;"), bot);
        assertFalse(bot.contains("lib.Old"), bot);
        assertTrue(now.with(planned.rewrites()).errors().values().stream().allMatch(List::isEmpty), bot);
    }

    /** A rule for an override is the override's, not ambiguous with the method it overrides (2026-11-01). */
    @Test
    void aRuleForAnOverrideTakesTheOwnersMethodNotTheOneItOverrides() throws IOException {
        Map<String, String> classes = Map.of("Input", INPUT, "Button", BUTTON, "Migrations", OVERRIDE_RULES);
        Path jar = plugin("overrides", classes);
        Path sources = sources("overrides", classes);
        BotIndex now = bot(OVERRIDE_BOT, NO_RULES, jar);
        Migration migration = Migration.of(now, now.classpath(),
                new PluginRules((at, coordinate) -> Optional.ofNullable(at.equals(jar) ? sources : null)));

        assertEquals(2, migration.rules().size(), migration.rules().toString());
        for (Rule rule : migration.rules()) assertNull(rule.problem(), rule.toString());
        Refactor.Planned planned = assertInstanceOf(Refactor.Planned.class, migration.plan(false).outcome());
        String bot = planned.rewrites().values().iterator().next();
        assertTrue(bot.contains("Button.of().leaving()"), bot);
        assertTrue(bot.contains("((Input) Button.of()).leaving()"), bot);
    }

    @Test
    void aPluginsRuleCoversOnlyAnElementOfItsOwnThatItMarksDeprecated() throws IOException {
        BotIndex now = bot(NO_RULES, overreachJar);
        Migration migration = Migration.of(now, now.classpath(), shipping());

        Map<String, String> problems = new LinkedHashMap<>();
        for (Rule rule : migration.rules()) problems.put(rule.method(), rule.problem());
        assertEquals(3, problems.size(), migration.rules().toString());
        assertNull(problems.get("marker"), "no rule names marker, so its own body is its rule");
        assertTrue(problems.get("named").contains("does not mark @Deprecated"), problems.toString());
        assertTrue(problems.get("strip").contains("does not declare"), problems.toString());
    }

    @Test
    void aDeprecatedUseIsListedWithItsPluginsRuleAndRewritten() throws IOException {
        BotIndex now = bot(NO_RULES, deprecatedJar);
        Migration migration = Migration.of(now, now.classpath(), shipping());
        assertTrue(migration.unchanged());

        List<Broken> broken = migration.broken();
        assertEquals(1, broken.size(), broken.toString());
        Broken marker = broken.getFirst();
        assertEquals(Broken.State.WRITTEN, marker.state());
        assertTrue(marker.rule().shipped());
        assertEquals("Fixture deprecated", marker.rule().plugin().name());
        assertEquals("fixture:deprecated", marker.rule().plugin().coordinate().toString());

        Refactor.Planned planned = assertInstanceOf(Refactor.Planned.class, migration.plan(false).outcome());
        String bot = planned.rewrites().values().iterator().next();
        assertTrue(bot.contains("Screen.named(\"home\").markers(List.of(\"a\"))"), bot);
        assertTrue(bot.contains("import java.util.List;"), bot);
        assertEquals(1, planned.rewrites().size(), "only the bot's file is rewritten: " + planned.rewrites().keySet());
    }

    @Test
    void anUpgradePastTheReleaseIsMigratedByTheRuleInTheJarItLeaves() throws IOException {
        BotIndex now = bot(NO_RULES, removedJar);
        Migration migration = Migration.of(now, List.of(deprecatedJar.toString(), contract), shipping());

        List<Broken> broken = migration.broken();
        assertEquals(1, broken.size(), broken.toString());
        assertEquals(Broken.State.WRITTEN, broken.getFirst().state());
        assertTrue(broken.getFirst().rule().shipped());

        Refactor.Planned planned = assertInstanceOf(Refactor.Planned.class, migration.plan(false).outcome());
        Map<Path, String> after = new LinkedHashMap<>(now.sources());
        after.putAll(planned.rewrites());
        assertEquals(List.of(), now.replacing(after).errors().values().stream().flatMap(List::stream).toList());
    }

    @Test
    void theAuthorsRuleWinsOverThePluginsForTheSameElement() throws IOException {
        BotIndex now = bot(OWN_RULE, deprecatedJar);
        Migration migration = Migration.of(now, now.classpath(), shipping());

        assertEquals(1, migration.rules().size(), migration.rules().toString());
        Rule only = migration.rules().getFirst();
        assertFalse(only.shipped());
        assertNull(only.problem());
        assertEquals(Broken.State.WRITTEN, migration.broken().getFirst().state());
        assertFalse(migration.broken().getFirst().rule().shipped());
    }

    @Test
    void theAuthorsOwnSeedOverAPluginsRuleTakesItsPlace() throws IOException {
        BotIndex now = bot(NO_RULES, deprecatedJar);
        Migration migration = Migration.of(now, now.classpath(), shipping());
        Broken marker = migration.broken().getFirst();
        Path file = now.sources().keySet().stream().filter(path -> path.endsWith("Migrations.java")).findFirst()
                .orElseThrow();

        Refactor.Planned seeded = assertInstanceOf(Refactor.Planned.class,
                migration.seed(marker.element(), file, "bot"));
        Map<Path, String> after = new LinkedHashMap<>(now.sources());
        after.putAll(seeded.rewrites());
        Migration over = Migration.of(now.replacing(after), now.classpath(), shipping());

        Broken mine = over.broken().getFirst();
        assertEquals(Broken.State.SEEDED, mine.state(), over.rules().toString());
        assertFalse(mine.rule().shipped());
        assertTrue(over.rules().stream().noneMatch(Rule::shipped), over.rules().toString());
    }

    @Test
    void twoPluginRulesForOneElementAreBothRefused() throws IOException {
        BotIndex now = bot(NO_RULES, twinsJar);
        Migration migration = Migration.of(now, now.classpath(), shipping());

        assertEquals(2, migration.rules().size(), migration.rules().toString());
        for (Rule rule : migration.rules()) {
            assertTrue(rule.shipped());
            assertNotNull(rule.problem());
            assertTrue(rule.problem().contains("names the same element"), rule.problem());
        }
        assertEquals(Broken.State.REFUSED, migration.broken().getFirst().state());
    }

    /** Release N marks {@code marker} dropped and ships no rule, nor a sources jar: the mark is in the class file. */
    @Test
    void anUpgradePastADroppedElementListsItsUsesWithThePluginsReason() throws IOException {
        Path droppedJar = plugin("dropped", Map.of("Screen", SCREEN_DEPRECATED.replace(
                "@Deprecated(forRemoval = true)", "@Deprecated(forRemoval = true)"
                        + " @com.botmaker.plugin.api.meta.Migrate.Dropped(\"a screen has one marker list now\")")));
        BotIndex now = bot(NO_RULES, removedJar);
        Migration migration = Migration.of(now, List.of(droppedJar.toString(), contract), shipping());

        List<Broken> broken = migration.broken();
        assertEquals(1, broken.size(), broken.toString());
        Broken marker = broken.getFirst();
        assertEquals(Broken.State.NONE, marker.state());
        assertEquals(1, marker.sites().size());
        assertEquals(new Broken.Dropped("Fixture dropped", "a screen has one marker list now"), marker.dropped());
        assertEquals("dropped by Fixture dropped: a screen has one marker list now", marker.dropped().text());
    }

    private static final String AREA = """
            package lib;
            import com.botmaker.plugin.api.meta.Migrate;
            import java.util.List;
            public class Area {
                private static int made;
                public static final int WIDE = 4;
                @Deprecated(forRemoval = true) public static final int BROAD = WIDE;
                public Area(int wide, int tall) {}
                @Deprecated(forRemoval = true) public Area(int side) { this(side, side); }
                public Area members(List<String> members) { return this; }
                public void clear() {}
                @Deprecated(forRemoval = true)
                public Area member(String member) { return members(List.of(member)); }
                @Deprecated(forRemoval = true)
                public void empty() { clear(); }
                @Deprecated(forRemoval = true)
                public int count() { return made; }
                @Deprecated(forRemoval = true) @Migrate.Dropped("nothing counts areas")
                public int total() { return 0; }
            }
            """;
    private static final String WORDS = """
            package lib;
            @Deprecated(forRemoval = true)
            public class Words {
                public static Area of(int wide) { return new Area(wide, 1); }
            }
            """;
    private static final String AREA_REMOVED = """
            package lib;
            import java.util.List;
            public class Area {
                public static final int WIDE = 4;
                public Area(int wide, int tall) {}
                public Area members(List<String> members) { return this; }
                public void clear() {}
            }
            """;

    /**
     * Elements marked for removal with no rule, from the release that marks them to the one that deletes them: each use
     * becomes what the element's own body says, and one whose body names what a bot cannot is left open (2026-12-16).
     */
    @Test
    void anElementsOwnBodyIsItsRuleWhenNoneIsWritten() throws IOException {
        Map<String, String> classes = Map.of("Area", AREA, "Words", WORDS);
        Path jar = plugin("bodies", classes);
        Path sources = sources("bodies", classes);
        Path after = plugin("bodies-gone", Map.of("Area", AREA_REMOVED));
        BotIndex now = bot("""
                package bot;

                import lib.Area;
                import lib.Words;

                public class Bot {
                    static Area HOME = new Area(Area.BROAD + 1).member("a");

                    static void run(String name) {
                        HOME.member(name).empty();
                        Area other = Words.of(3);
                        int n = other.count();
                        int all = other.total();
                    }
                }
                """, NO_RULES, after);
        Migration migration = Migration.of(now, List.of(jar.toString(), contract),
                new PluginRules((at, coordinate) -> Optional.ofNullable(at.equals(jar) ? sources : null)));

        Map<String, Broken.State> states = new LinkedHashMap<>();
        for (Broken each : migration.broken()) states.put(each.element().display(), each.state());
        assertEquals(Broken.State.NONE, states.get("Area#count()"), states.toString());
        assertEquals(Broken.State.NONE, states.get("Area#total()"), states.toString());
        for (String written : List.of("Area#BROAD", "new Area(int)", "Area#member(String)", "Area#empty()",
                "Words#of(int)")) {
            assertEquals(Broken.State.WRITTEN, states.get(written), states.toString());
        }

        Rewrite.Result result = migration.plan(false);
        Refactor.Planned planned = assertInstanceOf(Refactor.Planned.class, result.outcome(),
                () -> result.outcome() + " left " + result.left());
        String bot = planned.rewrites().values().iterator().next();
        assertTrue(bot.contains("HOME = new Area(Area.WIDE + 1, Area.WIDE + 1).members(List.of(\"a\"));"), bot);
        assertTrue(bot.contains("HOME.members(List.of(name)).clear();"), bot);
        assertTrue(bot.contains("Area other = new Area(3, 1);"), bot);
        assertTrue(bot.contains("other.count()"), bot);
        assertTrue(bot.contains("import java.util.List;"), bot);
    }

    /** {@code Screen.marker}'s own body answers the screen itself: a rule written for it wins, the bot's over all. */
    @Test
    void aWrittenRuleWinsOverTheElementsOwnBody() throws IOException {
        Map<String, String> classes = Map.of("Screen", SCREEN_DEPRECATED, "Migrations", RULES);
        Path jar = plugin("wins", classes);
        Path sources = sources("wins", classes);
        PluginRules shipping = new PluginRules((at, coordinate) -> Optional.of(sources));
        for (String rules : List.of(NO_RULES, OWN_RULE)) {
            Migration migration = Migration.of(bot(rules, jar), List.of(jar.toString(), contract), shipping);
            List<Rule> marker = migration.rules().stream().filter(rule -> rule.method().equals("marker")).toList();
            assertEquals(1, marker.size(), migration.rules().toString());
            assertEquals(rules.equals(NO_RULES), marker.getFirst().shipped());
            assertEquals(rules.equals(NO_RULES) ? "self.markers(List.of(marker))" : "self", marker.getFirst().body());
        }
    }

    /** The author began a rule for {@code marker} and got it wrong: theirs is shown refused, not passed over. */
    @Test
    void aRefusedRuleKeepsTheElementsOwnBodyOut() throws IOException {
        Map<String, String> classes = Map.of("Screen", SCREEN_DEPRECATED);
        Path jar = plugin("refused", classes);
        Path sources = sources("refused", classes);
        String wrong = OWN_RULE.replace("String marker)", "int marker)");
        Migration migration = Migration.of(bot(wrong, jar), List.of(jar.toString(), contract),
                new PluginRules((at, coordinate) -> Optional.of(sources)));
        assertEquals(1, migration.rules().size(), migration.rules().toString());
        assertTrue(migration.rules().getFirst().problem().contains("matches no method marker"),
                migration.rules().toString());
    }

    @Test
    void anUnmarkedElementIsNotDropped() throws IOException {
        BotIndex now = bot(NO_RULES, removedJar);
        PluginRules none = new PluginRules((jar, coordinate) -> Optional.empty());
        assertNull(Migration.of(now, List.of(deprecatedJar.toString(), contract), none).broken().getFirst().dropped());
    }

    @Test
    void aPluginWithNoSourcesJarShipsNoRule() throws IOException {
        BotIndex now = bot(NO_RULES, removedJar);
        PluginRules none = new PluginRules((jar, coordinate) -> Optional.empty());
        Migration migration = Migration.of(now, List.of(deprecatedJar.toString(), contract), none);

        assertEquals(List.of(), migration.rules());
        assertEquals(Broken.State.NONE, migration.broken().getFirst().state());
    }

    @Test
    void aClasspathIsWorthACheckUntilItsJarsAreReadAndNoneShipsARule() {
        PluginRules rules = shipping();
        List<String> without = List.of(removedJar.toString(), contract);
        assertTrue(rules.mayShip(without), "a jar not read yet may ship one");
        assertFalse(rules.ships(without));
        assertFalse(rules.mayShip(without), "read, and none does");
        assertTrue(rules.ships(List.of(deprecatedJar.toString())));
        assertTrue(rules.mayShip(List.of(deprecatedJar.toString())));

        PluginRules fresh = shipping();
        assertTrue(fresh.ships(List.of(deprecatedJar.toString(), removedJar.toString())));
        assertFalse(fresh.mayShip(List.of(removedJar.toString())),
                "ships reads every jar, not only up to the first that ships");
    }

    @Test
    void anEntryThatClimbsOutOfItsPluginsFolderIsNotRead() throws IOException {
        Path escaping = dir.resolve("escaping-1.0-sources.jar");
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(escaping))) {
            out.putNextEntry(new JarEntry("../../../src/main/java/bot/Bot.java"));
            out.write(RULES.getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
        }
        PluginRules rules = new PluginRules((jar, coordinate) -> Optional.of(escaping));
        assertFalse(rules.ships(List.of(deprecatedJar.toString())));
    }

    @Test
    void aShippedRuleIsNeverFinishedNorWrittenFromTheBot() throws IOException {
        BotIndex now = bot(NO_RULES, deprecatedJar);
        Migration migration = Migration.of(now, now.classpath(), shipping());
        Rule shipped = migration.rules().getFirst();

        assertEquals(List.of(), migration.done(List.of()));
        assertInstanceOf(Refactor.Refused.class, migration.write(shipped, "self", List.of()));
    }

    // --- the fixture ----------------------------------------------------------------------------------------------

    private static BotIndex bot(String rules, Path pluginJar) throws IOException {
        return bot(BOT, rules, pluginJar);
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
        return BotIndex.over(sources, List.of(pluginJar.toString(), contract), root);
    }

    /** The plugin's jar: its classes compiled against the contract, and a pom that names it a plugin. */
    private static Path plugin(String label, Map<String, String> classes) throws IOException {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        assumeTrue(compiler != null, "no platform compiler on this JRE; the fixture jars cannot be built");
        Path src = written(label, classes);
        Path out = Files.createDirectories(dir.resolve("classes-" + label));
        List<String> args = new ArrayList<>(List.of("-cp", contract, "-d", out.toString()));
        try (Stream<Path> files = Files.list(src)) {
            files.forEach(file -> args.add(file.toString()));
        }
        assertEquals(0, compiler.run(null, null, null, args.toArray(String[]::new)), label + " must compile");
        Path pom = out.resolve("META-INF/maven/fixture/" + label + "/pom.xml");
        Files.createDirectories(pom.getParent());
        Files.writeString(pom, """
                <project>
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>fixture</groupId>
                  <artifactId>%s</artifactId>
                  <version>1.0</version>
                  <name>Fixture %s</name>
                  <properties><botmaker.plugin>lib.Plugin</botmaker.plugin></properties>
                </project>
                """.formatted(label, label));
        return jarred(out, dir.resolve(label + "-1.0.jar"));
    }

    /** The plugin's sources jar: each class's {@code .java} under its package. */
    private static Path sources(String label, Map<String, String> classes) throws IOException {
        Path src = written(label, classes);
        return jarred(src.getParent(), dir.resolve(label + "-1.0-sources.jar"));
    }

    private static Path written(String label, Map<String, String> classes) throws IOException {
        Path src = Files.createDirectories(dir.resolve("src-" + label + "/lib"));
        for (Map.Entry<String, String> entry : classes.entrySet()) {
            Files.writeString(src.resolve(entry.getKey() + ".java"), entry.getValue(), StandardCharsets.UTF_8);
        }
        return src;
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
