// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.project.managed;

import com.botmaker.core.project.managed.TestOutcome;
import com.botmaker.core.project.managed.TestValue;
import com.botmaker.bot.params.Param;
import com.botmaker.plugin.api.source.ManagedValue;
import com.botmaker.java.grammar.ValueGrammar;
import com.botmaker.core.project.ProjectConfig;
import com.botmaker.java.index.BotIndex;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A plugin's values in a bot repaired on upgrade (2026-10-11): a value whose id is gone or that is declared another
 * way now is removed, or kept unmarked while the bot names it; a value that no longer compiles takes its first
 * value, marked for review; one that compiles is left alone. Nothing is converted.
 */
class ManagedRepairsTest {

    private static final ValueGrammar GRAMMAR = ValueGrammar.empty();
    private static final String NOTE = "Reset by the upgrade.";

    static final ManagedValue<String> GREETING = ManagedValue.method(TestValue.Id.GREETING).in(TestValue.Holder.VALUES)
            .holds(String.class, "hi").because("New.");
    static final ManagedValue<TestOutcome> ACTIVITIES = ManagedValue.openSet(TestValue.Id.ACTIVITIES)
            .ofEnumGroups(TestOutcome.class, ManagedRepairsTest::inGroup)
            .groupedAs(Group.class, ManagedRepairsTest::group)
            .in(TestValue.Holder.ACTIVITIES).because("New.");

    /** What the version the bot moves to declares: no {@code GREETING_V1}, and {@code ACTIVITIES} nested now. */
    private static final List<ManagedValue<?>> LIVE = List.of(GREETING, ACTIVITIES);

    record Group(String name) {}

    public static TestOutcome inGroup(String group, String name) {
        return new TestOutcome.Named(group + "." + name);
    }

    public static Group group(String name) {
        return new Group(name);
    }

    private static final String GREETINGS = """
            package %s.plugins.test;

            import com.botmaker.core.project.managed.TestValue;

            public final class Greetings {
                @TestValue(TestValue.Id.GREETING_V1)
                public static String greeting() {
                    return "hello";
                }

                private Greetings() {}
            }
            """;

    private static final String VALUES = """
            package %s.plugins.test;

            import com.botmaker.core.project.managed.TestValue;

            public final class Values {
                @TestValue(TestValue.Id.GREETING)
                public static String greeting() {
                    return %s;
                }

                private Values() {}
            }
            """;

    @Test
    void aValueWhoseIdIsGoneIsRemovedWithItsFile(@TempDir Path dir) {
        ProjectConfig config = ProjectConfig.forDirectory(dir.resolve("bot"));
        Path greetings = holder(config, "Greetings");
        BotIndex index = index(config, Map.of(greetings, GREETINGS.formatted(config.mainPackage())));

        ManagedRepairs.Planned plan = ManagedRepairs.plan(index, LIVE, GRAMMAR, NOTE);

        assertEquals(Set.of(greetings), plan.deleted(), "the holder held nothing else");
        assertTrue(plan.repaired().getFirst().contains("is no longer one of the plugin's values"),
                plan.repaired().toString());
    }

    @Test
    void aValueWhoseIdTheEnumDroppedIsRemovedToo(@TempDir Path dir) {
        ProjectConfig config = ProjectConfig.forDirectory(dir.resolve("bot"));
        Path greetings = holder(config, "Greetings");
        BotIndex index = index(config, Map.of(greetings, GREETINGS.replace("GREETING_V1", "GREETING_V0")
                .formatted(config.mainPackage())));

        ManagedRepairs.Planned plan = ManagedRepairs.plan(index, LIVE, GRAMMAR, NOTE);

        assertEquals(Set.of(greetings), plan.deleted(), "a constant the classpath lacks still marks the value");
    }

    @Test
    void aValueTheBotStillNamesIsKeptUnmarked(@TempDir Path dir) {
        ProjectConfig config = ProjectConfig.forDirectory(dir.resolve("bot"));
        Path greetings = holder(config, "Greetings");
        BotIndex index = index(config, Map.of(
                greetings, GREETINGS.formatted(config.mainPackage()),
                config.mainPackageDir().resolve("Bot.java").toAbsolutePath().normalize(), """
                        package %s;

                        import %s.plugins.test.Greetings;

                        class Bot {
                            String say() {
                                return Greetings.greeting();
                            }
                        }
                        """.formatted(config.mainPackage(), config.mainPackage())));

        ManagedRepairs.Planned plan = ManagedRepairs.plan(index, LIVE, GRAMMAR, NOTE);

        assertTrue(plan.deleted().isEmpty(), "Bot.java still calls it");
        assertTrue(plan.left().getFirst().contains("the bot still names it"), plan.left().toString());
        String kept = plan.rewrites().get(greetings);
        assertTrue(kept != null && !kept.contains("@TestValue") && kept.contains("return \"hello\";"),
                "kept as the user's code, unmarked: " + kept);
        assertTrue(kept.contains("public final class Greetings {\n    public static String greeting() {"),
                "its line goes with it, no blank left: " + kept);
    }

    /** An enum where the plugin now declares a class of enums is declared another way: removed. */
    @Test
    void aHolderOfAnotherKindIsRemoved(@TempDir Path dir) {
        ProjectConfig config = ProjectConfig.forDirectory(dir.resolve("bot"));
        Path activities = holder(config, "Activities");
        BotIndex index = index(config, Map.of(activities, """
                package %s.plugins.test;

                import com.botmaker.core.project.managed.TestOutcome;
                import com.botmaker.core.project.managed.TestValue;

                @TestValue(TestValue.Id.ACTIVITIES)
                public enum Activities implements TestOutcome { WON, LOST }
                """.formatted(config.mainPackage())));

        ManagedRepairs.Planned plan = ManagedRepairs.plan(index, LIVE, GRAMMAR, NOTE);

        assertEquals(Set.of(activities), plan.deleted());
        assertTrue(plan.repaired().getFirst().contains("is declared another way now"), plan.repaired().toString());
    }

    /** The kept enum is in the file the plugin's class of enums needs: it is renamed out of the way. */
    @Test
    void aKeptHolderInThePluginsFileIsRenamed(@TempDir Path dir) {
        ProjectConfig config = ProjectConfig.forDirectory(dir.resolve("bot"));
        Path activities = holder(config, "Activities");
        Path bot = config.mainPackageDir().resolve("Bot.java").toAbsolutePath().normalize();
        BotIndex index = index(config, Map.of(activities, """
                package %s.plugins.test;

                import com.botmaker.core.project.managed.TestOutcome;
                import com.botmaker.core.project.managed.TestValue;

                @TestValue(TestValue.Id.ACTIVITIES)
                public enum Activities implements TestOutcome { WON, LOST }
                """.formatted(config.mainPackage()), bot, """
                package %s;

                import %s.plugins.test.Activities;

                class Bot {
                    Object won() {
                        return Activities.WON;
                    }
                }
                """.formatted(config.mainPackage(), config.mainPackage())));

        ManagedRepairs.Planned plan = ManagedRepairs.plan(index, LIVE, GRAMMAR, NOTE);

        String retired = plan.rewrites().get(holder(config, "ActivitiesRetired"));
        assertTrue(retired != null && retired.contains("enum ActivitiesRetired") && !retired.contains("@TestValue"),
                String.valueOf(retired));
        assertTrue(plan.rewrites().get(bot).contains("ActivitiesRetired.WON"), plan.rewrites().get(bot));
        assertTrue(plan.left().getFirst().contains("as ActivitiesRetired"), plan.left().toString());
    }

    /** A method returning another type than the value's is the old shape: removed, never reset. */
    @Test
    void aMethodOfAnotherTypeIsRemoved(@TempDir Path dir) {
        ProjectConfig config = ProjectConfig.forDirectory(dir.resolve("bot"));
        Path values = holder(config, "Values");
        BotIndex index = index(config, Map.of(values, VALUES.formatted(config.mainPackage(), "\"hello\"")
                .replace("public static String greeting()", "public static Integer greeting()")
                .replace("return \"hello\";", "return 1;")));

        ManagedRepairs.Planned plan = ManagedRepairs.plan(index, LIVE, GRAMMAR, NOTE);

        assertEquals(Set.of(values), plan.deleted(), plan.sentences().toString());
        assertTrue(plan.repaired().getFirst().contains("is declared another way now"), plan.repaired().toString());
    }

    @Test
    void aValueThatNoLongerCompilesTakesItsFirstValueMarked(@TempDir Path dir) {
        ProjectConfig config = ProjectConfig.forDirectory(dir.resolve("bot"));
        Path values = holder(config, "Values");
        BotIndex index = index(config, Map.of(values, VALUES.formatted(config.mainPackage(), "Gone.greeting()")));

        ManagedRepairs.Planned plan = ManagedRepairs.plan(index, LIVE, GRAMMAR, NOTE);

        String repaired = plan.rewrites().get(values);
        assertTrue(repaired != null && repaired.contains("return \"hi\";"), String.valueOf(repaired));
        assertTrue(repaired.contains("@Refactor") && repaired.contains(NOTE), repaired);
        assertTrue(repaired.contains("@TestValue(TestValue.Id.GREETING)"), "still the plugin's: " + repaired);
        assertTrue(plan.repaired().getFirst().contains("takes its first value again"), plan.repaired().toString());
    }

    @Test
    void aValueThatCompilesIsLeftAlone(@TempDir Path dir) {
        ProjectConfig config = ProjectConfig.forDirectory(dir.resolve("bot"));
        BotIndex index = index(config, Map.of(holder(config, "Values"),
                VALUES.formatted(config.mainPackage(), "\"hello\"")));

        ManagedRepairs.Planned plan = ManagedRepairs.plan(index, LIVE, GRAMMAR, NOTE);

        assertTrue(plan.isEmpty() && plan.sentences().isEmpty(), plan.sentences().toString());
    }

    /**
     * An open set's constant that no longer compiles has no first value to take: it is kept as written and listed,
     * never skipped (2026-10-16), so the author writes a {@code @Migrate} rule for what it uses.
     */
    @Test
    void anOpenSetConstantThatNoLongerCompilesIsListed(@TempDir Path dir) {
        ProjectConfig config = ProjectConfig.forDirectory(dir.resolve("bot"));
        Path words = holder(config, "Words");
        BotIndex index = index(config, Map.of(words, """
                package %s.plugins.test;

                import com.botmaker.core.project.managed.TestValue;

                @TestValue(TestValue.Id.WORDS)
                public final class Words {
                    public static final String HELLO = Gone.word();

                    private Words() {}
                }
                """.formatted(config.mainPackage())));
        ManagedValue<String> set = ManagedValue.openSet(TestValue.Id.WORDS).of(String.class).in(TestValue.Holder.WORDS)
                .because("New.");

        ManagedRepairs.Planned plan = ManagedRepairs.plan(index, List.of(set), GRAMMAR, NOTE);

        assertTrue(plan.isEmpty(), "kept as written");
        assertTrue(plan.left().size() == 1 && plan.left().getFirst().contains("Words")
                && plan.left().getFirst().contains("@Migrate rule"), plan.left().toString());
    }

    static final ManagedValue<List<Integer>> NUMBERS = ManagedValue.param(TestValue.Id.NAMES).in(TestValue.Holder.SDK)
            .startsAs(ManagedRepairsTest::noNumbers).shown("Numbers").because("New.");

    public static List<Integer> noNumbers() {
        return List.of();
    }

    private static final String SDK_NUMBERS = """
            package %s.plugins.test;

            import %s;
            import java.util.List;

            public final class Sdk {
                @TestValue(TestValue.Id.NAMES)
                public static List<%s> numbers = List.of();
            }
            """;

    /**
     * A parameter field is the old shape, whatever its type (2026-11-04: a plugin's parameter is a method of its
     * group in params/): removed, so the bind writes it anew there.
     */
    @Test
    void aParameterFieldIsRemovedWhateverItsType(@TempDir Path dir) {
        ProjectConfig config = ProjectConfig.forDirectory(dir.resolve("bot"));
        Path sdk = holder(config, "Sdk");
        String test = TestValue.class.getCanonicalName();

        for (String element : List.of("String", "Integer")) {
            ManagedRepairs.Planned old = ManagedRepairs.plan(index(config, Map.of(sdk,
                    SDK_NUMBERS.formatted(config.mainPackage(), test, element))), List.of(NUMBERS), GRAMMAR, NOTE);
            assertEquals(Set.of(sdk), old.deleted(), old.sentences().toString());
            assertTrue(old.repaired().getFirst().contains("is declared another way now"), old.repaired().toString());
        }
    }

    static final ManagedValue<java.util.Set<Class<? extends TestOutcome>>> SKIP = ManagedValue.param(TestValue.Id.WORDS)
            .in(TestValue.Holder.SDK).startsAs(ManagedRepairsTest::noSkip).shown("Skip").because("New.");
    static final ManagedValue<String[]> TAGS = ManagedValue.param(TestValue.Id.WORDS_TOO).in(TestValue.Holder.SDK)
            .startsAs(ManagedRepairsTest::noTags).shown("Tags").because("New.");
    static final ManagedValue<Boolean> SETUP = ManagedValue.param(TestValue.Id.DO_SETUP).in(TestValue.Holder.SDK)
            .startsAs(ManagedRepairsTest::setup).shown("Setup").because("New.");

    public static java.util.Set<Class<? extends TestOutcome>> noSkip() {
        return java.util.Set.of();
    }

    public static String[] noTags() {
        return new String[0];
    }

    public static boolean setup() {
        return true;
    }

    /** A wildcard, a nested type argument, an array and a primitive each spell the same on both sides: all kept. */
    @Test
    void parametersOfTheirOwnTypeAreLeftAlone(@TempDir Path dir) {
        ProjectConfig config = ProjectConfig.forDirectory(dir.resolve("bot"));
        Path sdk = holder(config, "Sdk");
        BotIndex index = index(config, Map.of(sdk, """
                package %s.plugins.test;

                import %s;
                import %s;
                import %s;
                import java.util.Set;

                @Param
                public class Sdk {
                    @TestValue(TestValue.Id.WORDS)
                    public Set<Class<? extends TestOutcome>> skip() {
                        return Set.of(TestOutcome.Named.class);
                    }
                    @TestValue(TestValue.Id.WORDS_TOO)
                    public String[] tags() {
                        return new String[]{"a"};
                    }
                    @TestValue(TestValue.Id.DO_SETUP)
                    public boolean doSetup() {
                        return false;
                    }
                }
                """.formatted(config.mainPackage(), TestValue.class.getCanonicalName(),
                TestOutcome.class.getCanonicalName(), com.botmaker.bot.params.Param.class.getCanonicalName())));

        ManagedRepairs.Planned plan = ManagedRepairs.plan(index, List.of(SKIP, TAGS, SETUP), GRAMMAR, NOTE);

        assertTrue(plan.isEmpty(), plan.sentences().toString());
    }

    /** A plugin's parameter is a marked field, which counts as held (2026-10-11). */
    @Test
    void aMarkedFieldIsHeld(@TempDir Path dir) {
        ProjectConfig config = ProjectConfig.forDirectory(dir.resolve("bot"));
        BotIndex index = index(config, Map.of(holder(config, "Sdk"), """
                package %s.plugins.test;

                import %s;

                public final class Sdk {
                    @TestValue(TestValue.Id.DO_SETUP)
                    public static boolean doSetup = true;
                }
                """.formatted(config.mainPackage(), TestValue.class.getCanonicalName())));

        assertTrue(ManagedRepairs.held(index).contains(ManagedValue.idOf(TestValue.Id.DO_SETUP)));
    }

    /**
     * A marked field whose value became a method value is rewritten as that method, returning what it held
     * (2026-11-04: the SDK's {@code launchTargets} and {@code vm}, bot data now).
     */
    @Test
    void aFieldWhoseValueIsAMethodNowIsRewrittenAsOne(@TempDir Path dir) {
        ProjectConfig config = ProjectConfig.forDirectory(dir.resolve("bot"));
        Path values = holder(config, "Values");
        BotIndex index = index(config, Map.of(values, """
                package %s.plugins.test;

                import %s;

                public final class Values {
                    @TestValue(TestValue.Id.GREETING)
                    public static String greeting = "hello";
                }
                """.formatted(config.mainPackage(), TestValue.class.getCanonicalName())));

        ManagedRepairs.Planned plan = ManagedRepairs.plan(index, List.of(GREETING), GRAMMAR, NOTE);

        String after = plan.rewrites().get(values);
        assertTrue(after != null && after.contains("public static String greeting()"), plan.sentences().toString());
        assertTrue(after.contains("return \"hello\";"), after);
        assertTrue(plan.repaired().getFirst().contains("is a method now"), plan.repaired().toString());
    }

    /** The SDK's {@code launchTargets} is declared by its raw class; the field spells its element: still carried. */
    @Test
    @SuppressWarnings("unchecked")
    void aGenericFieldIsCarriedAsTheMethodOfItsRawClass(@TempDir Path dir) {
        ManagedValue<List<String>> names = ManagedValue.method(TestValue.Id.NAMES).in(TestValue.Holder.VALUES)
                .holds((Class<List<String>>) (Class<?>) List.class, List.of()).because("New.");
        ProjectConfig config = ProjectConfig.forDirectory(dir.resolve("bot"));
        Path values = holder(config, "Values");
        BotIndex index = index(config, Map.of(values, """
                package %s.plugins.test;

                import %s;
                import java.util.List;

                public final class Values {
                    @TestValue(TestValue.Id.NAMES)
                    public static List<String> names = List.of("steam:1");
                }
                """.formatted(config.mainPackage(), TestValue.class.getCanonicalName())));

        ManagedRepairs.Planned plan = ManagedRepairs.plan(index, List.of(names), GRAMMAR, NOTE);

        String after = plan.rewrites().get(values);
        assertTrue(after != null && after.contains("public static List<String> names()"), plan.sentences().toString());
        assertTrue(after.contains("return List.of(\"steam:1\");"), after);
    }

    private static final String OLD_SETUP_FIELD = """
            package %s.plugins.test;

            import %s;

            public final class Sdk {
                @TestValue(TestValue.Id.DO_SETUP)
                public static boolean doSetup = true;
            }
            """;

    private static final String SETUP_GROUP = """
            package %s.params.test;

            import %s;
            import %s;

            @Param
            public class Sdk {
                @TestValue(TestValue.Id.DO_SETUP)
                public boolean doSetup() {
                    return false;
                }
            }
            """;

    /** The old field and the group the bind wrote for the same id: what a bot opened on the new shape holds. */
    private static Map<Path, String> fieldBesideGroup(ProjectConfig config) {
        return Map.of(
                holder(config, "Sdk"), OLD_SETUP_FIELD.formatted(config.mainPackage(), TestValue.class.getCanonicalName()),
                group(config, "Sdk"), SETUP_GROUP.formatted(config.mainPackage(), TestValue.class.getCanonicalName(),
                        Param.class.getCanonicalName()));
    }

    /**
     * A plugin's old parameter field beside the group method that now holds its id is removed on bind (2026-11-05):
     * the duplicate a dev-mode reload of the same {@code -SNAPSHOT} left, since only an upgrade repaired values.
     */
    @Test
    void aPluginFieldBesideItsGroupMethodIsRemoved(@TempDir Path dir) {
        ProjectConfig config = ProjectConfig.forDirectory(dir.resolve("bot"));

        ManagedRepairs.Planned plan = ManagedRepairs.leftoverFields(index(config, fieldBesideGroup(config)),
                List.of(SETUP));

        assertEquals(Set.of(holder(config, "Sdk")), plan.deleted(), plan.sentences().toString());
        assertTrue(!plan.rewrites().containsKey(group(config, "Sdk")), "the group method is the value now");
    }

    /**
     * A mark whose id its plugin no longer declares goes on bind too (2026-12-07): a dev-mode reload of the same
     * {@code -SNAPSHOT} runs no upgrade, and the SDK's removed {@code DO_SETUP} left SwordXStaff not compiling.
     */
    @Test
    void aValueWhoseIdIsGoneIsRemovedOnBind(@TempDir Path dir) {
        ProjectConfig config = ProjectConfig.forDirectory(dir.resolve("bot"));
        Path greetings = holder(config, "Greetings");
        BotIndex index = index(config, Map.of(greetings, GREETINGS.replace("GREETING_V1", "GREETING_V0")
                .formatted(config.mainPackage())));

        ManagedRepairs.Planned plan = ManagedRepairs.leftoverFields(index, LIVE);

        assertEquals(Set.of(greetings), plan.deleted(), plan.sentences().toString());
    }

    @Test
    void aFieldTheBotReadsIsKeptUnmarked(@TempDir Path dir) {
        ProjectConfig config = ProjectConfig.forDirectory(dir.resolve("bot"));
        Map<Path, String> sources = new HashMap<>(fieldBesideGroup(config));
        sources.put(config.mainPackageDir().resolve("Bot.java").toAbsolutePath().normalize(), """
                package %s;

                import %s.plugins.test.Sdk;

                class Bot {
                    boolean setUp() {
                        return Sdk.doSetup;
                    }
                }
                """.formatted(config.mainPackage(), config.mainPackage()));

        ManagedRepairs.Planned plan = ManagedRepairs.leftoverFields(index(config, sources), List.of(SETUP));

        assertTrue(plan.deleted().isEmpty(), "Bot.java still reads it");
        String kept = plan.rewrites().get(holder(config, "Sdk"));
        assertTrue(kept != null && !kept.contains("@TestValue") && kept.contains("doSetup = true"), kept);
        assertTrue(plan.left().getFirst().contains("the bot still names it"), plan.left().toString());
    }

    @Test
    void anAuthorOnlyFieldBecomesItsMethod(@TempDir Path dir) {
        ProjectConfig config = ProjectConfig.forDirectory(dir.resolve("bot"));
        Path values = holder(config, "Values");
        BotIndex index = index(config, Map.of(values, """
                package %s.plugins.test;

                import %s;

                public final class Values {
                    @TestValue(TestValue.Id.GREETING)
                    public static String greeting = "hello";
                }
                """.formatted(config.mainPackage(), TestValue.class.getCanonicalName())));

        ManagedRepairs.Planned plan = ManagedRepairs.leftoverFields(index, List.of(GREETING));

        String after = plan.rewrites().get(values);
        assertTrue(after != null && after.contains("public static String greeting()")
                && after.contains("return \"hello\";"), plan.sentences().toString());
    }

    /** A generic value a holder wrote raw — before ManagedMethod.form — takes its arguments on bind, since no reader edits it raw. */
    @Test
    void aGenericValueWrittenRawTakesItsArguments(@TempDir Path dir) {
        ProjectConfig config = ProjectConfig.forDirectory(dir.resolve("bot"));
        Path values = holder(config, "Values");
        BotIndex index = index(config, Map.of(values, """
                package %s.plugins.test;

                import %s;
                import java.util.List;

                public final class Values {
                    @TestValue(TestValue.Id.GREETING)
                    public static List greeting() {
                        return List.of();
                    }
                }
                """.formatted(config.mainPackage(), TestValue.class.getCanonicalName())));
        ManagedValue<List<Integer>> numbers = ManagedValue.method(TestValue.Id.GREETING).in(TestValue.Holder.VALUES)
                .startsAs(ManagedRepairsTest::noNumbers).because("New.");

        ManagedRepairs.Planned plan = ManagedRepairs.leftoverFields(index, List.of(numbers));

        String after = plan.rewrites().get(values);
        assertTrue(after != null && after.contains("public static List<Integer> greeting()")
                && after.contains("return List.of();"), plan.sentences() + "\n" + after);
        ManagedRepairs.Planned again = ManagedRepairs.leftoverFields(index(config, Map.of(values, after)),
                List.of(numbers));
        assertTrue(again.isEmpty(), "typed once: " + again.sentences());
    }

    /** A method value's field the bind cannot carry (no initialiser) is its value's one copy: kept, never removed. */
    @Test
    void anAuthorOnlyFieldItCannotCarryIsKept(@TempDir Path dir) {
        ProjectConfig config = ProjectConfig.forDirectory(dir.resolve("bot"));
        BotIndex index = index(config, Map.of(holder(config, "Values"), """
                package %s.plugins.test;

                import %s;

                public final class Values {
                    @TestValue(TestValue.Id.GREETING)
                    public static String greeting;
                }
                """.formatted(config.mainPackage(), TestValue.class.getCanonicalName())));

        ManagedRepairs.Planned plan = ManagedRepairs.leftoverFields(index, List.of(GREETING));

        assertTrue(plan.isEmpty(), plan.sentences().toString());
    }

    /** With no group method for its id, the field is the only copy of the value: the bind leaves it. */
    @Test
    void aFieldWithNoGroupMethodIsLeftAlone(@TempDir Path dir) {
        ProjectConfig config = ProjectConfig.forDirectory(dir.resolve("bot"));
        BotIndex index = index(config, Map.of(holder(config, "Sdk"),
                OLD_SETUP_FIELD.formatted(config.mainPackage(), TestValue.class.getCanonicalName())));

        assertTrue(ManagedRepairs.leftoverFields(index, List.of(SETUP)).isEmpty());
    }

    /** A method whose id is gone, its constant still in the enum, goes on bind as well (2026-12-07). */
    @Test
    void aMethodWhoseIdIsGoneIsRemovedOnBind(@TempDir Path dir) {
        ProjectConfig config = ProjectConfig.forDirectory(dir.resolve("bot"));
        Path greetings = holder(config, "Greetings");
        BotIndex index = index(config, Map.of(greetings, GREETINGS.formatted(config.mainPackage())));

        assertEquals(Set.of(greetings), ManagedRepairs.leftoverFields(index, LIVE).deleted());
    }

    private static Path group(ProjectConfig config, String className) {
        return config.mainPackageDir().resolve("params").resolve("test").resolve(className + ".java")
                .toAbsolutePath().normalize();
    }

    /** A value the plugin declares as {@link TestOutcome}: the type the bot below names from a package it left. */
    static final ManagedValue<TestOutcome> FAREWELL = ManagedValue.method(TestValue.Id.FAREWELL)
            .in(TestValue.Holder.VALUES).holds(TestOutcome.class, TestOutcome.named("bye")).because("New.");

    /** {@code farewell} names its type from the package it moved out of; {@code greeting}'s id is gone. */
    private static final String MOVED = """
            package %s.plugins.test;

            import com.botmaker.core.project.managed.TestValue;
            import com.botmaker.gone.Layout;
            import com.botmaker.gone.TestOutcome;

            public final class Values {
                @TestValue(TestValue.Id.FAREWELL)
                public static TestOutcome farewell() {
                    return null;
                }

                @TestValue(TestValue.Id.GREETING_V1)
                public static Layout greeting() {
                    return null;
                }

                private Values() {}
            }
            """;

    @Test
    void aValueWhoseTypeMovedNamesItWhereItIsNow(@TempDir Path dir) {
        ProjectConfig config = ProjectConfig.forDirectory(dir.resolve("bot"));
        Path values = holder(config, "Values");
        BotIndex index = index(config, Map.of(values, MOVED.formatted(config.mainPackage())));

        ManagedRepairs.Planned plan = ManagedRepairs.plan(index, List.of(FAREWELL), GRAMMAR, NOTE);

        String after = plan.rewrites().get(values);
        assertTrue(after.contains("import com.botmaker.core.project.managed.TestOutcome;")
                && !after.contains("com.botmaker.gone.TestOutcome"), "the import follows the type: " + after);
        assertTrue(after.contains("public static TestOutcome farewell()"), after);
        assertTrue(plan.repaired().stream().anyMatch(s -> s.contains("names a type that moved")), plan.repaired().toString());
        assertTrue(index.replacing(Map.of(values, after)).errors().getOrDefault(values, List.of()).isEmpty(),
                "it compiles: " + index.replacing(Map.of(values, after)).errors());
    }

    @Test
    void anImportOnlyARemovedValueUsedGoesWithIt(@TempDir Path dir) {
        ProjectConfig config = ProjectConfig.forDirectory(dir.resolve("bot"));
        Path values = holder(config, "Values");
        BotIndex index = index(config, Map.of(values, MOVED.formatted(config.mainPackage())));

        String after = ManagedRepairs.plan(index, List.of(FAREWELL), GRAMMAR, NOTE).rewrites().get(values);

        assertTrue(!after.contains("greeting()") && !after.contains("com.botmaker.gone.Layout"),
                "the gone value and the import only it used are both gone: " + after);
    }

    @Test
    void anUnusedImportTheAuthorLeftStays(@TempDir Path dir) {
        ProjectConfig config = ProjectConfig.forDirectory(dir.resolve("bot"));
        Path values = holder(config, "Values");
        String source = MOVED.formatted(config.mainPackage())
                .replace("import com.botmaker.gone.Layout;", "import com.botmaker.gone.Layout;\nimport com.elsewhere.Unused;");
        BotIndex index = index(config, Map.of(values, source));

        String after = ManagedRepairs.plan(index, List.of(FAREWELL), GRAMMAR, NOTE).rewrites().get(values);

        assertTrue(after.contains("import com.elsewhere.Unused;") && !after.contains("com.botmaker.gone.Layout"),
                "only what the removed value used goes; the author's own unused import stays: " + after);
    }

    private static Path holder(ProjectConfig config, String className) {
        return config.mainPackageDir().resolve("plugins").resolve("test").resolve(className + ".java")
                .toAbsolutePath().normalize();
    }

    private static BotIndex index(ProjectConfig config, Map<Path, String> sources) {
        return BotIndex.over(sources, List.of(locationOf(com.botmaker.plugin.api.meta.Refactor.class),
                locationOf(TestValue.class)), config.sourceRoot());
    }

    private static String locationOf(Class<?> type) {
        try {
            return Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
        } catch (java.net.URISyntaxException e) {
            throw new IllegalStateException(e);
        }
    }
}
