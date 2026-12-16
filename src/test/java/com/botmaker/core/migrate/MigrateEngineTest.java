// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.migrate;

import com.botmaker.core.TestSources;
import com.botmaker.java.index.nav.Refactor;
import com.botmaker.java.index.nav.Uses;
import com.botmaker.java.index.BotIndex;
import com.botmaker.plugin.host.PluginCoordinate;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * The author's migration over two real jars — the old API and the new, compiled here — and a bot that uses every
 * kind of element the new one breaks: an instance method, a method gone with nothing in its place, a static one
 * called as a statement, a constructor, a constant and a whole type.
 */
class MigrateEngineTest {

    @TempDir
    static Path dir;

    private static Path oldJar;
    private static Path newJar;

    private static final String SCREEN_OLD = """
            package lib;
            public class Screen {
                public static Screen named(String name) { return new Screen(); }
                public Screen marker(String marker) { return this; }
                public Screen markers(java.util.List<String> markers) { return this; }
            }
            """;
    private static final String SCREEN_NEW = """
            package lib;
            public class Screen {
                public static Screen named(String name) { return new Screen(); }
                public Screen markers(java.util.List<String> markers) { return this; }
            }
            """;
    private static final String RUN_OLD = """
            package lib;
            public class Run {
                public static Run of() { return new Run(); }
                public Run home(Runnable home) { return this; }
                public Run popups(Runnable popups) { return this; }
            }
            """;
    private static final String RUN_NEW = """
            package lib;
            public class Run {
                public static Run of() { return new Run(); }
                public Run home(Runnable home) { return this; }
            }
            """;
    private static final String FINDER_OLD = """
            package lib;
            public final class Finder {
                public static void untilFind(String picture, Runnable step) {}
                public static void repeatUntil(String picture, Runnable step) {}
            }
            """;
    private static final String FINDER_NEW = """
            package lib;
            public final class Finder {
                public static void repeatUntil(String picture, Runnable step) {}
            }
            """;
    private static final String RECT_OLD = """
            package lib;
            public class Rect {
                public Rect(int x, int y) {}
                public Rect(int x, int y, int width, int height) {}
            }
            """;
    private static final String RECT_NEW = """
            package lib;
            public class Rect {
                public Rect(int x, int y, int width, int height) {}
            }
            """;
    private static final String STATE_OLD = "package lib; public enum State { OFF, ON, DISABLED }";
    private static final String STATE_NEW = "package lib; public enum State { ON, DISABLED }";
    private static final String CALC_OLD = """
            package lib;
            public final class Calc {
                public static int twice(int value) { return value * 2; }
                public static int inc(int value) { return value + 1; }
                public static int keep(int value) { return value; }
                public static int neg(int value) { return -value; }
                public static int minus(int total, int value) { return total - value; }
                public static int bump(int value) { return value + 1; }
                public static int[] cells(int size) { return new int[size]; }
                public static int first(int[] value) { return value[0]; }
            }
            """;
    private static final String CALC_NEW = """
            package lib;
            public final class Calc {
                public static int keep(int value) { return value; }
            }
            """;
    private static final String MARK_OLD = "package lib; public @interface Mark {}";
    private static final String TAG_NEW = "package lib; public @interface Tag {}";
    private static final String AREA_OLD = """
            package lib;
            public class Area {
                public Area(int x, int y, int width, int height) {}
            }
            """;

    private static final String BOT = """
            package bot;

            import lib.Area;
            import lib.Finder;
            import lib.Rect;
            import lib.Run;
            import lib.Screen;
            import lib.State;

            public class Bot {
                static Screen HOME = Screen.named("home").marker("a").marker("b");

                static Run run() {
                    Runnable r = () -> {};
                    return Run.of().home(r).popups(r);
                }

                static void step() {
                    Finder.untilFind("p", () -> {});
                }

                static Rect rect() {
                    return new Rect(1, 2);
                }

                static State state() {
                    return State.OFF;
                }

                static Area area() {
                    Area a = new Area(1, 2, 3, 4);
                    return a;
                }
            }
            """;

    private static final String RULES = """
            package bot;

            import com.botmaker.plugin.api.meta.Migrate;
            import java.util.List;
            import lib.Finder;
            import lib.Rect;
            import lib.Run;
            import lib.Screen;
            import lib.State;

            public class Migrations {
                @Migrate(Screen.class)
                static Screen marker(@Migrate.Self Screen self, String marker) {
                    return self.markers(List.of(marker));
                }

                @Migrate(Run.class)
                static Run popups(@Migrate.Self Run self, Runnable popups) {
                    return self;
                }

                @Migrate(Finder.class)
                static void untilFind(String picture, Runnable step) {
                    Finder.repeatUntil(picture, step);
                }

                @Migrate(value = Rect.class, kind = Migrate.Kind.CONSTRUCTOR)
                static Rect rect(int x, int y) {
                    return new Rect(x, y, 0, 0);
                }

                @Migrate(value = State.class, kind = Migrate.Kind.FIELD)
                static State OFF() {
                    return State.DISABLED;
                }

                @Migrate(name = "lib.Area", kind = Migrate.Kind.TYPE)
                static Rect area(int x, int y, int width, int height) {
                    return new Rect(x, y, width, height);
                }
            }
            """;

    @BeforeAll
    static void jars() throws IOException {
        Map<String, String> old = new LinkedHashMap<>(Map.of("Screen", SCREEN_OLD, "Run", RUN_OLD, "Finder",
                FINDER_OLD, "Rect", RECT_OLD, "State", STATE_OLD, "Area", AREA_OLD, "Calc", CALC_OLD,
                "Mark", MARK_OLD, "Input", INPUT_OLD));
        old.putAll(Map.of("Note", NOTE_OLD, "Twin", TWIN_OLD, "Util", UTIL.formatted("lib"), "Pick", PICK_OLD));
        oldJar = jar("old", old);
        Map<String, String> now = new LinkedHashMap<>(Map.of("Screen", SCREEN_NEW, "Run", RUN_NEW, "Finder",
                FINDER_NEW, "Rect", RECT_NEW, "State", STATE_NEW, "Calc", CALC_NEW, "Tag", TAG_NEW, "Input",
                INPUT_NEW, "Typed", TYPED_NEW));
        now.putAll(Map.of("moved/Note", NOTE_MOVED, "a/Twin", "package a; public @interface Twin {}",
                "b/Twin", "package b; public @interface Twin {}", "moved/Util", UTIL.formatted("moved"), "Pick",
                PICK_NEW));
        newJar = jar("new", now);
    }

    private static final String PICK_OLD = """
            package lib;
            public final class Pick {
                public static int sum(int... values) { return 0; }
                public static int add(int first, int... rest) { return 0; }
                public static int twice(int value) { return 0; }
                public static int once(int value) { return 0; }
                public static void log(String text) {}
                public static int maybe(boolean flag, int value) { return 0; }
                public static int later(int value) { return 0; }
                public static int swap(int a, int b) { return 0; }
            }
            """;
    private static final String PICK_NEW = """
            package lib;
            public final class Pick {
                public static int total(int... values) { return 0; }
                public static int plus(int first, int... rest) { return 0; }
            }
            """;

    private static final String NOTE_OLD = """
            package lib;
            public @interface Note {
                @interface Shown { String value() default ""; }
            }
            """;
    private static final String NOTE_MOVED = """
            package moved;
            public @interface Note {
                @interface Shown { String value() default ""; }
            }
            """;
    private static final String TWIN_OLD = "package lib; public @interface Twin {}";
    private static final String UTIL = """
            package %s;
            public class Util {
                public Util() {}
                public static int twice(int n) { return 2 * n; }
            }
            """;

    private static final String INPUT_OLD = """
            package lib;
            public class Input {
                public static Input of() { return new Input(); }
                public Input free() { return this; }
                public Input typed() { return this; }
            }
            """;
    private static final String INPUT_NEW = """
            package lib;
            public class Input {
                public static Input of() { return new Input(); }
                public Input free() { return this; }
                public Typed typed() { return new Typed(); }
            }
            """;
    private static final String TYPED_NEW = "package lib; public class Typed {}";

    /**
     * A chain whose last call now answers another type breaks only the declaration it is assigned to: the type and
     * every call in the chain are still there, so none is broken and nothing is seeded (2026-12-02, the user's report:
     * GoogleSignIn's {@code Button} fields, given a {@code TextField} by {@code typesSecret}, were all set to null).
     */
    @Test
    void aChainThatNowAnswersAnotherTypeBreaksNothingTheNewJarsStillHave() throws IOException {
        Bot bot = bot("""
                package bot;

                import lib.Input;

                public class Bot {
                    static final Input FIELD = Input.of().free().typed();
                    static final Input OTHER = Input.of().free();
                }
                """, "package bot; public class Migrations {}");
        Migration migration = Migration.of(bot.now(), bot.old());
        assertFalse(bot.now().errors().getOrDefault(bot.botFile(), List.of()).isEmpty(), "the field no longer compiles");
        List<String> broken = migration.broken().stream().map(b -> b.element().display()).toList();
        assertEquals(List.of(), broken);
    }

    @Test
    void everyKindOfUseIsRewrittenThroughItsRuleAndTheBotCompiles() throws IOException {
        Bot bot = bot(BOT, RULES);
        Migration migration = Migration.of(bot.now(), bot.old());
        migration.rules().forEach(rule -> assertNull(rule.problem(), rule.qualified() + " " + rule.problem()));

        Rewrite.Result result = migration.plan(true);
        Refactor.Planned plan = assertInstanceOf(Refactor.Planned.class, result.outcome(),
                () -> result.outcome() + " left " + result.left());
        assertTrue(result.left().isEmpty(), () -> "left " + result.left());
        String text = plan.rewrites().get(bot.botFile());

        assertTrue(text.contains("Screen.named(\"home\").markers(List.of(\"a\")).markers(List.of(\"b\"))"), text);
        assertTrue(text.contains("return Run.of().home(r);"), text);
        assertTrue(text.contains("Finder.repeatUntil(\"p\", () -> {});"), text);
        assertTrue(text.contains("return new Rect(1, 2, 0, 0);"), text);
        assertTrue(text.contains("return State.DISABLED;"), text);
        assertTrue(text.contains("static Rect area()"), text);
        assertTrue(text.contains("Rect a = new Rect(1, 2, 3, 4);"), text);
        assertTrue(text.contains("import java.util.List;"), text);
        assertTrue(!text.contains("import lib.Area;"), text);

        BotIndex after = bot.now().with(plan.rewrites());
        assertEquals(List.of(), after.errors().get(bot.botFile()), text);
    }

    @Test
    void aPreviewShowsEachOutermostUseBeforeAndAfter() throws IOException {
        Bot bot = bot(BOT, RULES);
        Rewrite.Result result = Migration.of(bot.now(), bot.old()).plan(false);
        List<String> changes = result.changes().stream().map(c -> c.before() + " => " + c.after()).toList();
        assertTrue(changes.contains("Screen.named(\"home\").marker(\"a\").marker(\"b\") => "
                + "Screen.named(\"home\").markers(List.of(\"a\")).markers(List.of(\"b\"))"), changes.toString());
        assertTrue(result.changes().stream().noneMatch(c -> c.before().equals("Screen.named(\"home\").marker(\"a\")")),
                changes.toString());
    }

    @Test
    void onceNoUseIsLeftEveryRuleIsFinishedAndRemovingThemDeletesTheirFile() throws IOException {
        Bot bot = bot(BOT, RULES);
        Refactor.Planned plan = assertInstanceOf(Refactor.Planned.class,
                Migration.of(bot.now(), bot.old()).plan(false).outcome());
        BotIndex migrated = bot.now().replacing(merged(bot.now().sources(), plan.rewrites()));
        Migration after = Migration.of(migrated, bot.old());
        List<Broken> broken = after.broken();
        assertEquals(List.of(), broken.stream().map(b -> b.element().display()).toList());
        List<Rule> done = after.done(broken);
        assertEquals(after.rules().size(), done.size());

        Migration.Removal removal = after.remove(done);
        assertInstanceOf(Refactor.Planned.class, removal.outcome(), () -> removal.outcome().toString());
        assertEquals(java.util.Set.of(bot.botFile().resolveSibling("Migrations.java")), removal.deleted());
        // Before the uses are rewritten, no rule is finished.
        Migration before = Migration.of(bot.now(), bot.old());
        assertEquals(List.of(), before.done(before.broken()).stream().map(Rule::qualified).toList());
    }

    @Test
    void withNoRuleNothingIsRewrittenAndEveryBreakIsListed() throws IOException {
        Bot bot = bot(BOT, "package bot; public class Migrations {}");
        Migration migration = Migration.of(bot.now(), bot.old());

        assertInstanceOf(Refactor.Refused.class, migration.plan(true).outcome());
        List<String> broken = migration.broken().stream().map(b -> b.element().display() + " " + b.state()).toList();
        assertTrue(broken.contains("Screen#marker(String) NONE"), broken.toString());
        assertTrue(broken.contains("Run#popups(Runnable) NONE"), broken.toString());
        assertTrue(broken.contains("Finder#untilFind(String, Runnable) NONE"), broken.toString());
        assertTrue(broken.contains("new Rect(int, int) NONE"), broken.toString());
        assertTrue(broken.contains("State#OFF NONE"), broken.toString());
        assertTrue(broken.contains("Area NONE"), broken.toString());
        Broken marker = migration.broken().stream().filter(b -> b.element().name().equals("marker")).findFirst()
                .orElseThrow();
        assertEquals(2, marker.sites().size());
    }

    @Test
    void aRuleIsRefusedWhenItNamesNothingOrTwiceOrBothWays() throws IOException {
        String rules = """
                package bot;

                import com.botmaker.plugin.api.meta.Migrate;
                import lib.Run;
                import lib.Screen;

                public class Migrations {
                    @Migrate(value = Screen.class, name = "lib.Screen")
                    static Screen marker(@Migrate.Self Screen self, String marker) { return self; }

                    @Migrate(Screen.class)
                    static Screen marker(String marker) { return null; }

                    @Migrate(Run.class)
                    static Run popups(@Migrate.Self Run self, Runnable popups) { return self; }

                    @Migrate(Run.class)
                    static Run popups(@Migrate.Self Run self, Runnable popups, int twice) { return self; }

                    @Migrate(Run.class)
                    static Run nothing(@Migrate.Self Run self) { return self; }

                    @Migrate(value = lib.Area.class, kind = Migrate.Kind.TYPE)
                    static lib.Rect area(int x, int y, int width, int height) { return null; }
                }
                """;
        Bot bot = bot(BOT, rules);
        Map<String, String> problems = new LinkedHashMap<>();
        Migration.of(bot.now(), bot.old()).rules()
                .forEach(rule -> problems.put(rule.method() + rule.params().size(), String.valueOf(rule.problem())));

        assertTrue(problems.get("marker2").contains("both a class and a name"), problems.toString());
        assertTrue(problems.get("marker1").contains("@Migrate.Self"), problems.toString());
        assertEquals("null", problems.get("popups2"), problems.toString());
        assertTrue(problems.get("popups3").contains("matches no method popups"), problems.toString());
        assertTrue(problems.get("nothing1").contains("matches no method nothing"), problems.toString());
        assertTrue(problems.get("area4").contains("@Migrate(name ="), problems.toString());
    }

    /** A type rule renames an annotation type where it marks a class. */
    @Test
    void aTypeRuleRenamesAnAnnotationOfAClass() throws IOException {
        String source = """
                package bot;

                import lib.Mark;

                @Mark
                public class Bot {}
                """;
        String rules = """
                package bot;

                import com.botmaker.plugin.api.meta.Migrate;
                import lib.Tag;

                public class Migrations {
                    @Migrate(name = "lib.Mark", kind = Migrate.Kind.TYPE)
                    static Tag mark() { return null; }
                }
                """;
        Bot bot = bot(source, rules);
        Migration migration = Migration.of(bot.now(), bot.old());
        migration.rules().forEach(rule -> assertNull(rule.problem(), rule.qualified() + " " + rule.problem()));

        Rewrite.Result result = migration.plan(true);
        Refactor.Planned plan = assertInstanceOf(Refactor.Planned.class, result.outcome(),
                () -> result.outcome() + " left " + result.left());
        assertTrue(result.left().isEmpty(), () -> "left " + result.left());
        String text = plan.rewrites().get(bot.botFile());

        assertTrue(text.contains("@Tag\n"), text);
        assertTrue(text.contains("import lib.Tag;"), text);
        assertTrue(!text.contains("lib.Mark"), text);
        assertEquals(List.of(), bot.now().with(plan.rewrites()).errors().getOrDefault(bot.botFile(), List.of()), text);
    }

    @Test
    void twoRulesForOneElementAreBothRefused() throws IOException {
        String rules = """
                package bot;

                import com.botmaker.plugin.api.meta.Migrate;
                import lib.Run;

                public class Migrations {
                    @Migrate(Run.class)
                    static Run popups(@Migrate.Self Run self, Runnable popups) { return self; }
                }
                """;
        String more = """
                package bot;

                import com.botmaker.plugin.api.meta.Migrate;
                import lib.Run;

                public class MoreMigrations {
                    @Migrate(Run.class)
                    static Run popups(@Migrate.Self Run run, Runnable ignored) { return run; }
                }
                """;
        Bot bot = bot(BOT, rules, Map.of("MoreMigrations", more));
        List<Rule> read = Migration.of(bot.now(), bot.old()).rules();
        assertEquals(2, read.size());
        read.forEach(rule -> assertTrue(String.valueOf(rule.problem()).contains("names the same element"),
                rule.qualified() + " " + rule.problem()));
    }

    @Test
    void aUseNoRuleCanStandAtIsLeftAndItsFunctionMarked() throws IOException {
        String bot = """
                package bot;

                import java.util.function.BiFunction;
                import lib.Screen;

                public class Bot {
                    static BiFunction<Screen, String, Screen> mark() {
                        return Screen::marker;
                    }

                    static Screen home() {
                        return Screen.named("home").marker("a");
                    }
                }
                """;
        Bot project = bot(bot, RULES);
        Rewrite.Result result = Migration.of(project.now(), project.old()).plan(true);

        Refactor.Planned plan = assertInstanceOf(Refactor.Planned.class, result.outcome());
        assertEquals(1, result.applied().size());
        assertEquals(1, result.left().size());
        assertEquals(Uses.Shape.REFERENCE, result.left().getFirst().site().shape());
        String text = plan.rewrites().get(project.botFile());
        assertTrue(text.contains("@Refactor(\"Migrations.marker could not rewrite Screen#marker(String) here"), text);
        assertTrue(text.contains("return Screen.named(\"home\").markers(List.of(\"a\"));"), text);
    }

    @Test
    void aSeededRuleIsListedAndNeverApplied() throws IOException {
        String rules = """
                package bot;

                import com.botmaker.plugin.api.meta.Migrate;
                import com.botmaker.plugin.api.meta.Refactor;
                import lib.Run;

                public class Migrations {
                    @Refactor("write the replacement")
                    @Migrate(Run.class)
                    static Run popups(@Migrate.Self Run self, Runnable popups) { return self; }
                }
                """;
        Bot bot = bot(BOT, rules);
        Migration migration = Migration.of(bot.now(), bot.old());
        Broken popups = migration.broken().stream().filter(b -> b.element().name().equals("popups")).findFirst()
                .orElseThrow();
        assertEquals(Broken.State.SEEDED, popups.state());
        assertInstanceOf(Refactor.Refused.class, migration.plan(true).outcome());
    }

    /**
     * The last resort, an upgrade the author finishes anyway: each broken element no rule names gets a default rule
     * seeded into Migrations and applied — the receiver for a method giving its owner back, nothing for a call that
     * returns nothing, the type's default otherwise, a {@code new} of a gone type too — and a whole type, which has
     * no default, is left and marked.
     */
    @Test
    void finishingAnywaySeedsADefaultRuleForEachElementNoRuleCovers() throws IOException {
        String rules = """
                package bot;

                import com.botmaker.plugin.api.meta.Migrate;
                import java.util.List;
                import lib.Screen;

                public class Migrations {
                    @Migrate(Screen.class)
                    static Screen marker(@Migrate.Self Screen self, String marker) {
                        return self.markers(List.of(marker));
                    }
                }
                """;
        Bot bot = bot(BOT, rules);
        Path file = bot.botFile().resolveSibling("Migrations.java");
        Migration.Finished finished = Migration.of(bot.now(), bot.old()).finished(file, "bot", true);

        Refactor.Planned plan = assertInstanceOf(Refactor.Planned.class, finished.result().outcome(),
                () -> finished.result().outcome() + " left " + finished.result().left());
        List<String> seeded = finished.seeded().stream().map(OldElement::display).toList();
        assertTrue(seeded.containsAll(List.of("Run#popups(Runnable)", "Finder#untilFind(String, Runnable)",
                "new Rect(int, int)", "State#OFF", "new Area(int, int, int, int)")), seeded.toString());
        assertTrue(finished.unseeded().keySet().stream().anyMatch(e -> e.display().equals("Area")),
                finished.unseeded().toString());

        String migrations = plan.rewrites().get(file);
        assertTrue(migrations.contains("@Refactor(\"" + Seed.MARK + "\")"), migrations);
        assertTrue(migrations.contains("static Run popups(@Migrate.Self Run self, Runnable runnable)"), migrations);
        assertTrue(migrations.contains("return self;"), migrations);
        assertTrue(migrations.contains("static void untilFind(String string, Runnable runnable)"), migrations);
        assertTrue(migrations.contains("@Migrate(name = \"lib.Area\", kind = Migrate.Kind.CONSTRUCTOR)"), migrations);

        String text = plan.rewrites().get(bot.botFile());
        assertTrue(text.contains("Screen.named(\"home\").markers(List.of(\"a\")).markers(List.of(\"b\"))"), text);
        assertTrue(text.contains("return Run.of().home(r);"), text);
        assertTrue(!text.contains("untilFind"), "a call that returns nothing is deleted:\n" + text);
        assertTrue(!text.contains("new Rect(1, 2)") && !text.contains("State.OFF"), text);
        assertTrue(text.contains("@Refactor(\"Area is gone and was left as written here"), text);

        BotIndex after = bot.now().replacing(merged(bot.now().sources(), plan.rewrites()));
        assertEquals(List.of(), after.errors().getOrDefault(file, List.of()), migrations);
        assertTrue(after.errors().getOrDefault(bot.botFile(), List.of()).stream()
                .allMatch(problem -> problem.message().contains("Area")), () -> after.errors().toString());
    }

    /**
     * A type the new jars still have under its simple name, in one other package only, only moved (2026-12-07,
     * SwordXStaff's {@code Param} and {@code Facts} moving to bot-api): its rule is seeded as that move and applied,
     * the import and every use, a nested annotation's qualifier too, following it.
     */
    @Test
    void aTypeThatOnlyMovedPackageIsSeededAsItsMove() throws IOException {
        String source = """
                package bot;

                import lib.Note;

                @Note
                public class Bot {
                    @Note.Shown("seen")
                    public int gold() {
                        return 0;
                    }
                }
                """;
        Bot bot = bot(source, "package bot; public class Migrations {}");
        Path file = bot.botFile().resolveSibling("Migrations.java");
        Migration.Finished finished = Migration.of(bot.now(), bot.old()).finished(file, "bot", true);

        Refactor.Planned plan = assertInstanceOf(Refactor.Planned.class, finished.result().outcome(),
                () -> finished.result().outcome() + " left " + finished.result().left());
        assertTrue(finished.seeded().stream().anyMatch(e -> e.display().equals("Note")), finished.seeded().toString());
        String migrations = plan.rewrites().get(file);
        assertTrue(migrations.contains("@Migrate(name = \"lib.Note\", kind = Migrate.Kind.TYPE)"), migrations);
        assertTrue(migrations.contains("import moved.Note;"), migrations);

        String text = plan.rewrites().get(bot.botFile());
        assertTrue(text.contains("import moved.Note;") && !text.contains("lib.Note"), text);
        BotIndex after = bot.now().replacing(merged(bot.now().sources(), plan.rewrites()));
        assertEquals(List.of(), after.errors().getOrDefault(bot.botFile(), List.of()), text);
        assertEquals(List.of(), after.errors().getOrDefault(file, List.of()), migrations);
    }

    /**
     * A moved class's members follow its one TYPE rule: neither its constructor nor its static method is seeded a
     * default of its own, which would stand a literal in for a call the moved class still answers.
     */
    @Test
    void aMovedTypesMembersFollowItsMove() throws IOException {
        String source = """
                package bot;

                import lib.Util;

                public class Bot {
                    public int gold() {
                        Util util = new Util();
                        return Util.twice(3);
                    }
                }
                """;
        Bot bot = bot(source, "package bot; public class Migrations {}");
        Path file = bot.botFile().resolveSibling("Migrations.java");
        Migration.Finished finished = Migration.of(bot.now(), bot.old()).finished(file, "bot", true);

        Refactor.Planned plan = assertInstanceOf(Refactor.Planned.class, finished.result().outcome(),
                () -> finished.result().outcome() + " left " + finished.result().left());
        assertEquals(List.of("Util"), finished.seeded().stream().map(OldElement::display).toList());
        String text = plan.rewrites().get(bot.botFile());
        assertTrue(text.contains("import moved.Util;") && text.contains("Util.twice(3)")
                && text.contains("new Util()"), text);
        BotIndex after = bot.now().replacing(merged(bot.now().sources(), plan.rewrites()));
        assertEquals(List.of(), after.errors().getOrDefault(bot.botFile(), List.of()), text);
    }

    /** A simple name the new jars have in two packages says no move: the type is left, as any whole type is. */
    @Test
    void aTypeWhoseNameTheNewJarsHaveTwiceIsNotSeeded() throws IOException {
        String source = """
                package bot;

                import lib.Twin;

                @Twin
                public class Bot {}
                """;
        Bot bot = bot(source, "package bot; public class Migrations {}");
        Path file = bot.botFile().resolveSibling("Migrations.java");
        Migration.Finished finished = Migration.of(bot.now(), bot.old()).finished(file, "bot", true);

        assertTrue(finished.unseeded().keySet().stream().anyMatch(e -> e.display().equals("Twin")),
                finished.unseeded().toString());
    }

    /**
     * A removal is the same last resort with the plugin's jar gone: a call is deleted or defaulted, an import of a
     * type nothing names any more goes, and a type the bot writes down is left as written and marked.
     */
    @Test
    void aRemovalDeletesCallsDropsDeadImportsAndMarksWhatItLeaves() throws IOException {
        String source = """
                package bot;

                import lib.Finder;
                import lib.Rect;
                import lib.State;

                public class Bot {
                    static void step() {
                        Finder.untilFind("p", () -> {});
                    }

                    static int count() {
                        Rect r = new Rect(1, 2);
                        return 1;
                    }
                }
                """;
        Bot bot = bot(source, "package bot; public class Migrations {}", Map.of(), false);
        Path file = bot.botFile().resolveSibling("Migrations.java");
        Migration.Finished finished = Migration.of(bot.now(), bot.old()).finished(file, "bot", true);

        Refactor.Planned plan = assertInstanceOf(Refactor.Planned.class, finished.result().outcome(),
                () -> finished.result().outcome() + " left " + finished.result().left());
        String text = plan.rewrites().get(bot.botFile());
        assertTrue(!text.contains("untilFind"), text);
        assertTrue(!text.contains("import lib.Finder;"), "its only use went with the call:\n" + text);
        assertTrue(!text.contains("import lib.State;"), "an import of a gone class nothing uses goes too:\n" + text);
        assertTrue(text.contains("import lib.Rect;") && text.contains("Rect r = null;"), text);
        assertTrue(text.contains("@Refactor(\"Rect is gone and was left as written here"), text);
        assertTrue(finished.result().left().stream().allMatch(left -> left.site().element().display().equals("Rect")),
                finished.result().left().toString());
        String migrations = plan.rewrites().get(file);
        assertTrue(migrations.contains("@Migrate(name = \"lib.Finder\")"), migrations);
    }

    private static Map<Path, String> merged(Map<Path, String> sources, Map<Path, String> rewrites) {
        Map<Path, String> out = new LinkedHashMap<>(sources);
        out.putAll(rewrites);
        return out;
    }

    @Test
    void theCacheKeepsASnapshotJarsBytesFromBeforeItsRebuild() throws IOException {
        Path cache = dir.resolve("api-cache");
        Path folder = Files.createDirectories(dir.resolve("m2/lib/1.0-SNAPSHOT"));
        Path jar = folder.resolve("lib-1.0-SNAPSHOT.jar");
        Path project = dir.resolve("project");
        Files.copy(oldJar, jar);
        ApiCache api = new ApiCache(cache);
        api.loaded(project, List.of(jar.toString()));
        assertEquals(List.of(jar.toString()), api.previous(project, List.of(jar.toString())));

        Files.copy(newJar, jar, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        Files.setLastModifiedTime(jar, java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis() + 5000));
        api.loaded(project, List.of(jar.toString()));
        api.loaded(project, List.of(jar.toString()));
        Path before = Path.of(api.previous(project, List.of(jar.toString())).getFirst());
        assertTrue(before.startsWith(cache), before.toString());
        assertTrue(java.util.Arrays.equals(Files.readAllBytes(oldJar), Files.readAllBytes(before)));
    }

    /**
     * A snapshot jar's copy keeps its sources jar beside it (2026-12-03), where {@link PluginRules} reads a plugin's
     * {@code @Migrate} rules: without it, no rule of a {@code -SNAPSHOT} plugin was ever read. A copy kept before
     * gets its sources at the next load.
     */
    @Test
    void aSnapshotJarsCopyKeepsItsSourcesBesideIt() throws IOException {
        Path cache = dir.resolve("api-cache-sources");
        Path folder = Files.createDirectories(dir.resolve("m2-sources/lib/1.0-SNAPSHOT"));
        Path jar = Files.copy(oldJar, folder.resolve("lib-1.0-SNAPSHOT.jar"));
        Path project = dir.resolve("project-sources");
        ApiCache api = new ApiCache(cache);
        api.loaded(project, List.of(jar.toString()));
        // Asked from a classpath not loaded yet, the one recorded is the copy.
        List<String> upgraded = List.of(dir.resolve("upgraded.jar").toString());
        Path copy = Path.of(api.previous(project, upgraded).getFirst());
        assertTrue(copy.startsWith(cache), copy.toString());
        PluginCoordinate lib = new PluginCoordinate("g", "lib");
        assertTrue(PluginRules.sourcesJar(copy, lib).isEmpty(), "no sources installed, none kept");

        Path sources = Files.writeString(folder.resolve("lib-1.0-SNAPSHOT-sources.jar"), "sources");
        api.loaded(project, List.of(jar.toString()));
        Path kept = copy.resolveSibling(copy.getFileName().toString().replace(".jar", "-sources.jar"));
        assertEquals("sources", Files.readString(kept));
        assertEquals(Optional.of(kept), PluginRules.sourcesJar(copy, lib));
        assertTrue(Files.isRegularFile(sources), "the installed sources are left");
    }

    /**
     * A load between {@code mvn install} writing the jar and writing its sources sees the older build's sources: they
     * are not kept for the new jar's copy, and the next load, once the new sources are in, keeps those.
     */
    @Test
    void sourcesOlderThanTheirJarAreNotKeptForItsCopy() throws IOException {
        Path cache = dir.resolve("api-cache-race");
        Path folder = Files.createDirectories(dir.resolve("m2-race/lib/1.0-SNAPSHOT"));
        Path jar = Files.copy(oldJar, folder.resolve("lib-1.0-SNAPSHOT.jar"));
        Path sources = Files.writeString(folder.resolve("lib-1.0-SNAPSHOT-sources.jar"), "old build");
        Files.setLastModifiedTime(sources, FileTime.fromMillis(Files.getLastModifiedTime(jar).toMillis() - 60_000));
        Path project = dir.resolve("project-race");
        ApiCache api = new ApiCache(cache);
        api.loaded(project, List.of(jar.toString()));
        Path copy = Path.of(api.previous(project, List.of(dir.resolve("upgraded.jar").toString())).getFirst());
        PluginCoordinate lib = new PluginCoordinate("g", "lib");
        assertTrue(PluginRules.sourcesJar(copy, lib).isEmpty(), "an older build's sources are not this jar's");

        Files.writeString(sources, "new build");
        Files.setLastModifiedTime(sources, FileTime.fromMillis(Files.getLastModifiedTime(jar).toMillis() + 1_000));
        api.loaded(project, List.of(jar.toString()));
        assertEquals("new build", Files.readString(PluginRules.sourcesJar(copy, lib).orElseThrow()));
    }

    @Test
    void theClasspathBeforeAnUpgradeIsTheOneLoadedBeforeIt() throws IOException {
        ApiCache api = new ApiCache(dir.resolve("api-cache-upgrade"));
        Path project = dir.resolve("upgraded");
        String before = Files.copy(oldJar, Files.createDirectories(dir.resolve("m2/lib/1.0")).resolve("lib-1.0.jar"))
                .toString();
        String after = Files.copy(newJar, Files.createDirectories(dir.resolve("m2/lib/2.0")).resolve("lib-2.0.jar"))
                .toString();
        api.loaded(project, List.of(before));
        // The pom moved and the new classpath is not loaded yet: the one recorded is the one before.
        assertEquals(List.of(before), api.previous(project, List.of(after)));
        api.loaded(project, List.of(after));
        api.loaded(project, List.of(after));
        assertEquals(List.of(before), api.previous(project, List.of(after)));
        // A project never loaded before has nothing to compare with.
        assertEquals(List.of(after), api.previous(dir.resolve("new"), List.of(after)));
    }

    private static final String SEEDED = """
            package bot;

            import com.botmaker.plugin.api.meta.Migrate;
            import com.botmaker.plugin.api.meta.Refactor;
            import lib.Screen;

            public class Migrations {
                @Refactor("write the replacement")
                @Migrate(Screen.class)
                static Screen marker(@Migrate.Self Screen self, String marker) {
                    return self;
                }
            }
            """;

    /** What migration write does: the seeded body replaced, its mark gone, an import added, then applied. */
    @Test
    void aSeededRuleWrittenLosesItsMarkAndIsApplied() throws IOException {
        Bot bot = bot(BOT, SEEDED);
        Migration migration = Migration.of(bot.now(), bot.old());
        Rule rule = migration.rules().getFirst();
        assertTrue(rule.seeded(), rule.toString());

        Refactor.Planned plan = assertInstanceOf(Refactor.Planned.class,
                migration.write(rule, "self.markers(List.of(marker));", List.of("java.util.List")));
        String text = plan.rewrites().get(rule.file());
        assertTrue(!text.contains("@Refactor("), text);
        assertTrue(text.contains("\n        return self.markers(List.of(marker));\n    }"), text);
        assertTrue(text.contains("import java.util.List;"), text);

        Migration written = Migration.of(bot.now().replacing(merged(bot.now().sources(), plan.rewrites())), bot.old());
        Rule ready = written.rules().getFirst();
        assertTrue(ready.ready(), ready.toString());
        String migrated = assertInstanceOf(Refactor.Planned.class, written.plan(false).outcome()).rewrites()
                .get(bot.botFile());
        assertTrue(migrated.contains("Screen.named(\"home\").markers(List.of(\"a\")).markers(List.of(\"b\"))"),
                migrated);
    }

    /**
     * A part or a body of lower precedence than where it lands keeps its meaning: the tree says where parentheses
     * go, as the hand-added ones did — and a part that is itself a rewritten use is judged by what it became.
     */
    @Test
    void aLowerPrecedencePartOrBodyKeepsItsMeaning() throws IOException {
        String bot = """
                package bot;

                import lib.Calc;

                public class Bot {
                    static int a(int x, int y) {
                        return Calc.twice(x + y);
                    }

                    static int b(int x) {
                        return 10 - Calc.inc(x);
                    }

                    static int c(int x) {
                        return Calc.twice(Calc.inc(x));
                    }

                    static int d(int x) {
                        return Calc.inc(x) * 3;
                    }

                    static int e(int x, int y) {
                        return Calc.inc(x > y ? x : y);
                    }
                }
                """;
        String rules = """
                package bot;

                import com.botmaker.plugin.api.meta.Migrate;
                import lib.Calc;

                public class Migrations {
                    @Migrate(Calc.class)
                    static int twice(int value) {
                        return value * 2;
                    }

                    @Migrate(Calc.class)
                    static int inc(int value) {
                        return value + 1;
                    }
                }
                """;
        Bot fixture = bot(bot, rules);
        Rewrite.Result result = Migration.of(fixture.now(), fixture.old()).plan(false);
        Refactor.Planned plan = assertInstanceOf(Refactor.Planned.class, result.outcome(),
                () -> result.outcome() + " left " + result.left());
        String text = plan.rewrites().get(fixture.botFile());
        assertTrue(text.contains("return (x + y) * 2;"), text);
        assertTrue(text.contains("return 10 - (x + 1);"), text);
        assertTrue(text.contains("return (x + 1) * 2;"), text);
        assertTrue(text.contains("return (x + 1) * 3;"), text);
        assertTrue(text.contains("return (x > y ? x : y) + 1;"), text);
        assertEquals(List.of(), fixture.now().with(plan.rewrites()).errors().get(fixture.botFile()), text);
    }

    /** Glued to an operator, {@code -y} would read as {@code --}; and {@code new int[3]} would take the index itself. */
    @Test
    void aSignOrAnArrayCreationIsPutInParenthesesWhereAnOperatorWouldBindToIt() throws IOException {
        String bot = """
                package bot;

                import lib.Calc;

                public class Bot {
                    static int a(int x) {
                        return 10-Calc.neg(x);
                    }

                    static int b(int t, int y) {
                        return Calc.minus(t, -y);
                    }

                    static int c() {
                        return Calc.first(new int[3]);
                    }
                }
                """;
        String rules = """
                package bot;

                import com.botmaker.plugin.api.meta.Migrate;
                import lib.Calc;

                public class Migrations {
                    @Migrate(Calc.class)
                    static int neg(int value) {
                        return -value;
                    }

                    @Migrate(Calc.class)
                    static int minus(int total, int value) {
                        return total-value;
                    }

                    @Migrate(Calc.class)
                    static int first(int[] value) {
                        return value[0];
                    }
                }
                """;
        Bot fixture = bot(bot, rules);
        Rewrite.Result result = Migration.of(fixture.now(), fixture.old()).plan(false);
        Refactor.Planned plan = assertInstanceOf(Refactor.Planned.class, result.outcome(),
                () -> result.outcome() + " left " + result.left());
        String text = plan.rewrites().get(fixture.botFile());
        assertTrue(text.contains("return 10-(-x);"), text);
        assertTrue(text.contains("return t-(-y);"), text);
        assertTrue(text.contains("return (new int[3])[0];"), text);
    }

    /** Where parentheses are not allowed at all, none are added: a loop's update is a statement expression. */
    @Test
    void aLoopsUpdateTakesARewriteWithoutParentheses() throws IOException {
        String bot = """
                package bot;

                import lib.Calc;

                public class Bot {
                    static void loop(int n) {
                        for (int i = 0; i < n; Calc.bump(i)) {
                        }
                    }
                }
                """;
        String rules = """
                package bot;

                import com.botmaker.plugin.api.meta.Migrate;
                import lib.Calc;

                public class Migrations {
                    @Migrate(Calc.class)
                    static int bump(int value) {
                        return value += 1;
                    }
                }
                """;
        Bot fixture = bot(bot, rules);
        Rewrite.Result result = Migration.of(fixture.now(), fixture.old()).plan(false);
        Refactor.Planned plan = assertInstanceOf(Refactor.Planned.class, result.outcome(),
                () -> result.outcome() + " left " + result.left());
        assertTrue(plan.rewrites().get(fixture.botFile()).contains("i < n; i += 1)"),
                plan.rewrites().get(fixture.botFile()));
    }

    /** A rule's author may write a statement ending in a block, which takes no {@code ;}. */
    @Test
    void aWrittenBodyEndingInABlockIsOneStatement() throws IOException {
        Bot bot = bot(BOT, """
                package bot;

                import com.botmaker.plugin.api.meta.Migrate;
                import com.botmaker.plugin.api.meta.Refactor;
                import lib.Finder;

                public class Migrations {
                    @Refactor("write the replacement")
                    @Migrate(Finder.class)
                    static void untilFind(String picture, Runnable step) {
                    }
                }
                """);
        Migration migration = Migration.of(bot.now(), bot.old());
        Rule rule = migration.rules().stream().filter(r -> r.method().equals("untilFind")).findFirst().orElseThrow();
        Refactor.Planned plan = assertInstanceOf(Refactor.Planned.class,
                migration.write(rule, "if (step != null) { Finder.repeatUntil(picture, step); }", List.of()));
        assertTrue(plan.rewrites().get(rule.file()).contains("if (step != null) {"), plan.rewrites().toString());
    }

    /** A file with CRLF line ends stays one: a part's line breaks are not the rule file's nor this machine's. */
    @Test
    void aPartKeepsItsFilesLineEnds() throws IOException {
        String bot = """
                package bot;

                import lib.Finder;

                public class Bot {
                    static void step() {
                        Finder.untilFind("p", () -> {
                            System.out.println(1);
                        });
                    }
                }
                """.replace("\n", "\r\n");
        String rules = """
                package bot;

                import com.botmaker.plugin.api.meta.Migrate;
                import lib.Finder;

                public class Migrations {
                    @Migrate(Finder.class)
                    static void untilFind(String picture, Runnable step) {
                        Finder.repeatUntil(picture, step);
                    }
                }
                """;
        Bot fixture = bot(bot, rules);
        Rewrite.Result result = Migration.of(fixture.now(), fixture.old()).plan(false);
        Refactor.Planned plan = assertInstanceOf(Refactor.Planned.class, result.outcome(),
                () -> result.outcome() + " left " + result.left());
        String text = plan.rewrites().get(fixture.botFile());
        assertTrue(text.contains("() -> {\r\n"), text);
        assertTrue(!text.replace("\r\n", "").contains("\n"), text);
    }

    /** A rule's body laid out over lines moves a part's later lines; a use inside that part still counts as applied. */
    @Test
    void aMultiLineUseInsideAMultiLineBodyStillCountsAsApplied() throws IOException {
        String bot = """
                package bot;

                import lib.Finder;

                public class Bot {
                    static void step() {
                        Finder.untilFind("p", () -> {
                            Finder.untilFind("q", () -> {
                                System.out.println(1);
                            });
                        });
                    }
                }
                """;
        String rules = """
                package bot;

                import com.botmaker.plugin.api.meta.Migrate;
                import lib.Finder;

                public class Migrations {
                    @Migrate(Finder.class)
                    static void untilFind(String picture, Runnable step) {
                        Finder.repeatUntil(picture,
                                step);
                    }
                }
                """;
        Bot fixture = bot(bot, rules);
        Rewrite.Result result = Migration.of(fixture.now(), fixture.old()).plan(false);
        assertInstanceOf(Refactor.Planned.class, result.outcome(), () -> result.outcome() + " left " + result.left());
        assertEquals(2, result.applied().size(), () -> "applied " + result.applied());
    }

    /** A part goes in as the bot wrote it: its comments, its spacing and its line breaks stay. */
    @Test
    void aPartKeepsTheSpellingAndCommentsTheBotWroteItWith() throws IOException {
        String bot = """
                package bot;

                import lib.Finder;

                public class Bot {
                    static void step(int x) {
                        Finder.untilFind( "p"  /* the picture */, () -> {
                            // keep me
                            System.out.println(x   + 1);
                        });
                    }
                }
                """;
        String rules = """
                package bot;

                import com.botmaker.plugin.api.meta.Migrate;
                import lib.Finder;

                public class Migrations {
                    @Migrate(Finder.class)
                    static void untilFind(String picture, Runnable step) {
                        Finder.repeatUntil(picture, step);
                    }
                }
                """;
        Bot fixture = bot(bot, rules);
        Rewrite.Result result = Migration.of(fixture.now(), fixture.old()).plan(false);
        Refactor.Planned plan = assertInstanceOf(Refactor.Planned.class, result.outcome(),
                () -> result.outcome() + " left " + result.left());
        String text = plan.rewrites().get(fixture.botFile());
        assertTrue(text.contains("""
                        Finder.repeatUntil("p", () -> {
                            // keep me
                            System.out.println(x   + 1);
                        });
                """), text);
    }

    /** A seed is built as a tree and laid out as the file's other methods are. */
    @Test
    void aSeedReadsAsAMethodTheAuthorWouldWrite() throws IOException {
        Bot bot = bot(BOT, """
                package bot;

                public class Migrations {
                }
                """);
        Path file = bot.botFile().resolveSibling("Migrations.java");
        Migration.Finished finished = Migration.of(bot.now(), bot.old()).finished(file, "bot", true);
        Refactor.Planned plan = assertInstanceOf(Refactor.Planned.class, finished.result().outcome(),
                () -> finished.result().outcome() + " left " + finished.result().left());
        String migrations = plan.rewrites().get(file);
        assertTrue(migrations.contains("""
                    @Refactor("write the replacement")
                    @Migrate(Run.class)
                    static Run popups(@Migrate.Self Run self, Runnable runnable) {
                        return self;
                    }
                """), migrations);
        assertTrue(migrations.contains("""
                    @Refactor("write the replacement")
                    @Migrate(value = Rect.class, kind = Migrate.Kind.CONSTRUCTOR)
                    static Rect rect(int value, int value2) {
                        return null;
                    }
                """), migrations);
        assertTrue(migrations.contains("""
                    @Refactor("write the replacement")
                    @Migrate(Finder.class)
                    static void untilFind(String string, Runnable runnable) {
                    }
                """), migrations);
    }

    @Test
    void aWrittenBodyThatDoesNotCompileIsRefused() throws IOException {
        Bot bot = bot(BOT, SEEDED);
        Migration migration = Migration.of(bot.now(), bot.old());
        Refactor.Refused refused = assertInstanceOf(Refactor.Refused.class,
                migration.write(migration.rules().getFirst(), "self.marker(marker)", List.of()));
        assertTrue(refused.reason().startsWith("That body would stop the bot compiling"), refused.reason());
    }

    /** A dev reload rebuilds a -SNAPSHOT in place: the same path, and the bot's index parsed again against it. */
    @Test
    void theBotsIndexIsParsedAgainWhenAJarIsRebuiltInPlace() throws IOException {
        Path jar = Files.createDirectories(dir.resolve("m2-index/lib/1.0-SNAPSHOT")).resolve("lib-1.0-SNAPSHOT.jar");
        Files.copy(oldJar, jar);
        Path root = Files.createTempDirectory(dir, "rebuilt").resolve("src/main/java");
        Path file = root.resolve("bot/Bot.java").toAbsolutePath().normalize();
        Map<Path, String> sources = Map.of(file, """
                package bot;

                import lib.Screen;

                public class Bot {
                    static Screen HOME = Screen.named("home").marker("a");
                }
                """);
        assertEquals(List.of(), BotIndex.over(sources, List.of(jar.toString()), root).errors().get(file));

        Files.copy(newJar, jar, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        Files.setLastModifiedTime(jar, java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis() + 5000));
        assertTrue(BotIndex.over(sources, List.of(jar.toString()), root).errors().get(file).stream()
                .anyMatch(problem -> problem.message().contains("marker")));
    }

    /**
     * A part that does something is put in exactly once (2026-12-16): one the body would repeat or drop is left as
     * written, with why. A lambda only names code, and a value's factory or a record only builds a value.
     */
    @Test
    void aPartThatDoesSomethingIsNeverRepeatedOrLost() throws IOException {
        String bot = """
                package bot;

                import lib.Pick;
                import lib.Run;

                public class Bot {
                    static int n;

                    record Point(int x, int y) {}

                    static int next() {
                        return ++n;
                    }

                    static int plain(int x) {
                        return Pick.twice(x);
                    }

                    static int twiceCalled() {
                        return Pick.twice(next());
                    }

                    static int dropped() {
                        return Pick.once(next());
                    }

                    static int bumped() {
                        return Pick.once(n++);
                    }

                    static int factory() {
                        return Pick.once(Integer.valueOf(3)) + Pick.once(new Point(1, 2).x());
                    }

                    static Run lambda(Runnable r) {
                        return Run.of().home(r).popups(() -> next());
                    }

                    static void logged() {
                        Pick.log(String.valueOf(next()));
                        Pick.log("x");
                    }

                    static int conditional(boolean flag) {
                        return Pick.maybe(flag, next()) + Pick.maybe(flag, 2);
                    }

                    static int deferred() {
                        return Pick.later(next());
                    }

                    static int swapped(int x) {
                        return Pick.swap(next(), n++) + Pick.swap(x, next());
                    }
                }
                """;
        String rules = """
                package bot;

                import com.botmaker.plugin.api.meta.Migrate;
                import lib.Pick;
                import lib.Run;

                public class Migrations {
                    @Migrate(Pick.class)
                    static int twice(int value) {
                        return value + value;
                    }

                    @Migrate(Pick.class)
                    static int once(int value) {
                        return 1;
                    }

                    @Migrate(Pick.class)
                    static void log(String text) {
                    }

                    @Migrate(Run.class)
                    static Run popups(@Migrate.Self Run self, Runnable popups) {
                        return self;
                    }

                    @Migrate(Pick.class)
                    static int maybe(boolean flag, int value) {
                        return flag ? value : 0;
                    }

                    @Migrate(Pick.class)
                    static int later(int value) {
                        return ((java.util.function.IntSupplier) () -> value).getAsInt();
                    }

                    @Migrate(Pick.class)
                    static int swap(int a, int b) {
                        return b - a;
                    }
                }
                """;
        Bot fixture = bot(bot, rules);
        Rewrite.Result result = Migration.of(fixture.now(), fixture.old()).plan(false);
        Refactor.Planned plan = assertInstanceOf(Refactor.Planned.class, result.outcome(),
                () -> result.outcome() + " left " + result.left());
        String text = plan.rewrites().get(fixture.botFile());
        assertTrue(text.contains("return x + x;"), text);
        assertTrue(text.contains("return Pick.twice(next());"), text);
        assertTrue(text.contains("return Pick.once(next());"), text);
        assertTrue(text.contains("return Pick.once(n++);"), text);
        assertTrue(text.contains("return 1 + 1;"), text);
        assertTrue(text.contains("return Run.of().home(r);"), text);
        assertTrue(text.contains("Pick.log(String.valueOf(next()));"), text);
        assertTrue(!text.contains("Pick.log(\"x\");"), text);
        assertTrue(text.contains("return Pick.maybe(flag, next()) + (flag ? 2 : 0);"), text);
        assertTrue(text.contains("return Pick.later(next());"), text);
        assertTrue(text.contains("return Pick.swap(next(), n++) + (next() - x);"), text);
        List<String> why = result.left().stream().map(Rewrite.Left::why).toList();
        assertEquals(7, why.size(), why.toString());
        assertTrue(why.contains("Migrations.maybe puts its parameter value where it may not run, or run again, and"
                + " next() does something"), why.toString());
        assertTrue(why.contains("Migrations.later puts its parameter value where it may not run, or run again, and"
                + " next() does something"), why.toString());
        assertTrue(why.contains("Migrations.swap puts its parameter b before a, and n++ does something, which would"
                + " be done out of order"), why.toString());
        assertTrue(why.contains("Migrations.twice puts its parameter value in 2 times, and next() does something,"
                + " which would be done 2 times"), why.toString());
        assertTrue(why.contains("Migrations.once leaves out its parameter value, and next() does something, which"
                + " would be lost"), why.toString());
        assertTrue(why.contains("Migrations.once leaves out its parameter value, and n++ does something, which"
                + " would be lost"), why.toString());
        assertTrue(why.contains("Migrations.log deletes the call, and String.valueOf(next()) does something,"
                + " which would be lost"), why.toString());
    }

    /** A varargs element's trailing arguments, none, several or an array, go where the rule's array stands. */
    @Test
    void aVarargsCallPassesItsTrailingArgumentsAsWritten() throws IOException {
        String bot = """
                package bot;

                import lib.Pick;

                public class Bot {
                    static int none() {
                        return Pick.sum();
                    }

                    static int several() {
                        return Pick.sum(1, 2, 3);
                    }

                    static int array(int[] values) {
                        return Pick.sum(values);
                    }

                    static int after(int x) {
                        return Pick.add(x, 2, /* three */ 3) + Pick.add(x);
                    }
                }
                """;
        String rules = """
                package bot;

                import com.botmaker.plugin.api.meta.Migrate;
                import lib.Pick;

                public class Migrations {
                    @Migrate(Pick.class)
                    static int sum(int... values) {
                        return Pick.total(values);
                    }

                    @Migrate(Pick.class)
                    static int add(int first, int... rest) {
                        return Pick.plus(first, rest);
                    }
                }
                """;
        Bot fixture = bot(bot, rules);
        Rewrite.Result result = Migration.of(fixture.now(), fixture.old()).plan(false);
        Refactor.Planned plan = assertInstanceOf(Refactor.Planned.class, result.outcome(),
                () -> result.outcome() + " left " + result.left());
        assertTrue(result.left().isEmpty(), () -> "left " + result.left());
        String text = plan.rewrites().get(fixture.botFile());
        assertTrue(text.contains("return Pick.total();"), text);
        assertTrue(text.contains("return Pick.total(1, 2, 3);"), text);
        assertTrue(text.contains("return Pick.total(values);"), text);
        assertTrue(text.contains("return Pick.plus(x, 2, /* three */ 3) + Pick.plus(x);"), text);
        assertEquals(List.of(), fixture.now().with(plan.rewrites()).errors().get(fixture.botFile()), text);
    }

    // --- the bot ------------------------------------------------------------------------------------------------

    private record Bot(BotIndex now, List<String> old, Path botFile) {}

    private static Bot bot(String bot, String rules) throws IOException {
        return bot(bot, rules, Map.of());
    }

    private static Bot bot(String bot, String rules, Map<String, String> more) throws IOException {
        return bot(bot, rules, more, true);
    }

    /** @param upgraded whether the new jar takes the old one's place, else the library is removed */
    private static Bot bot(String bot, String rules, Map<String, String> more, boolean upgraded) throws IOException {
        Path root = Files.createTempDirectory(dir, "bot").resolve("src/main/java");
        Map<Path, String> sources = new LinkedHashMap<>();
        Path botFile = root.resolve("bot/Bot.java").toAbsolutePath().normalize();
        sources.put(botFile, bot);
        sources.put(root.resolve("bot/Migrations.java").toAbsolutePath().normalize(), rules);
        more.forEach((name, text) -> sources.put(root.resolve("bot/" + name + ".java").toAbsolutePath().normalize(),
                text));
        for (Map.Entry<Path, String> entry : sources.entrySet()) {
            Files.createDirectories(entry.getKey().getParent());
            Files.writeString(entry.getKey(), entry.getValue());
        }
        String contract = TestSources.contractOnClasspath();
        BotIndex now = BotIndex.over(sources, upgraded ? List.of(newJar.toString(), contract) : List.of(contract),
                root);
        return new Bot(now, List.of(oldJar.toString(), contract), botFile);
    }

    private static Path jar(String label, Map<String, String> classes) throws IOException {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        assumeTrue(compiler != null, "no platform compiler on this JRE; the fixture jars cannot be built");
        Path src = dir.resolve("src-" + label + "/lib");
        Files.createDirectories(src);
        List<String> args = new ArrayList<>();
        Path out = dir.resolve("classes-" + label);
        Files.createDirectories(out);
        args.addAll(List.of("-d", out.toString()));
        for (Map.Entry<String, String> entry : classes.entrySet()) {
            Path file = src.resolve(entry.getKey() + ".java");
            Files.createDirectories(file.getParent());
            Files.writeString(file, entry.getValue());
            args.add(file.toString());
        }
        assertEquals(0, compiler.run(null, null, null, args.toArray(String[]::new)), label + " must compile");
        Path jar = dir.resolve("lib-" + label + ".jar");
        try (JarOutputStream jos = new JarOutputStream(Files.newOutputStream(jar));
             Stream<Path> walk = Files.walk(out)) {
            for (Path p : walk.filter(Files::isRegularFile).toList()) {
                jos.putNextEntry(new JarEntry(out.relativize(p).toString().replace('\\', '/')));
                jos.write(Files.readAllBytes(p));
                jos.closeEntry();
            }
        }
        return jar;
    }
}
