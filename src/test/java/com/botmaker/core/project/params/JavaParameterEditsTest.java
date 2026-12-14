// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.project.params;

import com.botmaker.core.TestImports;

import com.botmaker.core.project.params.TestValues;
import com.botmaker.core.project.params.JavaParameterEdits;
import com.botmaker.core.project.params.JavaParameterSource;
import com.botmaker.core.project.params.JavaParameter;
import com.botmaker.java.grammar.JavaValue;
import com.botmaker.java.grammar.ValueTypes;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Type;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The rewrites, asserted on the text that comes out — because the text is what the author reads next.
 *
 * <p>Two properties recur and are worth naming: <b>an edit that cannot be made changes nothing</b> (the
 * source comes back identical, and {@code assertSame} says so), and <b>what was not edited is untouched</b>
 * — the comment, the blank line and the second field are still where the author put them, which is what
 * {@code ASTRewrite} buys over regenerating the file.
 */
class JavaParameterEditsTest {

    private static final Type NUMBER = TestValues.WHOLE_NUMBER;
    private static final Type DURATION = TestValues.DURATION;
    private static final Type TEXT = TestValues.TEXT;

    private static final String SOURCE = """
            package com.example.bot;

            import com.botmaker.plugin.basics.params.Param;
            import java.time.Duration;

            public final class Parameters {

                /** How many times to try before giving up. */
                @Param(description = "Tries")
                public static int maxAttempts = 10;

                @Param
                public static Duration restBetween = java.time.Duration.ofMillis(3000L);
            }
            """;

    /**
     * A value edit made the way a window makes one: the grammar writes the value as a tree, and the rewrite
     * copies that tree into the file.
     */
    private static String setValue(String source, String field, Type form, Object value) {
        return JavaParameterEdits.setValue(source, "Parameters", field, initializer(form, value));
    }

    private static String add(String source, String className, String field, Type form,
                              Object value, String description) {
        return JavaParameterEdits.add(source, TestValues.GRAMMAR, className, field, form,
                initializer(form, value), description);
    }

    private static JavaValue initializer(Type form, Object value) {
        return TestValues.GRAMMAR.initializer(form, value).orElse(null);
    }

    /** Java as a value to write, kept as written and naming {@code imports}. */
    private static JavaValue java(String source, String... imports) {
        return new JavaValue(JavaValue.parse(source).orElseThrow().node(), TestImports.nodes(imports), source);
    }

    // ---- values ---------------------------------------------------------------------------------------

    @Test
    void aValueIsReplacedAndNothingElseMoves() {
        String edited = setValue(SOURCE, "maxAttempts", NUMBER, 25);

        assertTrue(edited.contains("public static int maxAttempts = 25;"), edited);
        assertTrue(edited.contains("/** How many times to try before giving up. */"), edited);
        assertTrue(edited.contains("@Param(description = \"Tries\")"), edited);
        assertTrue(edited.contains("java.time.Duration.ofMillis(3000L)"), edited);
    }

    @Test
    void aStructuralValueIsWrittenAsItsComponentsSpellIt() {
        String edited = setValue(SOURCE, "restBetween", DURATION, Duration.ofMillis(5000));

        assertTrue(edited.contains("restBetween = java.time.Duration.ofMillis(5000L);"), edited);
        // And it reads back, which is the property the window depends on.
        JavaParameter parameter = JavaParameterSource.read(null, edited, TestValues.GRAMMAR).stream()
                .filter(p -> p.name().equals("restBetween")).findFirst().orElseThrow();
        assertEquals("java.time.Duration.ofMillis(5000L)", parameter.row().valueText());
        assertTrue(parameter.editable());
    }

    @Test
    void aFieldThatIsNotThereChangesNothing() {
        assertSame(SOURCE, setValue(SOURCE, "notDeclared", NUMBER, 1));
        assertSame(SOURCE, JavaParameterEdits.setValue(SOURCE, "Elsewhere", "maxAttempts", java("1")));
    }

    @Test
    void aTypeWithNoSourceSpellingChangesNothing() {
        // An undeclared type has no initialiser the grammar can write, so the edit declines rather than
        // writing a field naming a class that does not exist.
        assertSame(SOURCE, setValue(SOURCE, "maxAttempts", new ValueTypes.Unknown("Channel"), "x"));
    }

    @Test
    void aValueWrittenBySimpleNameBringsItsImport() {
        String source = SOURCE.replace("import java.time.Duration;\n", "");
        String edited = JavaParameterEdits.setValue(source, "Parameters", "restBetween",
                TestValues.GRAMMAR.spell(DURATION, Duration.ofMillis(5)).orElseThrow());

        assertTrue(edited.contains("import java.time.Duration;"), edited);
        assertTrue(edited.contains("restBetween = Duration.ofMillis(5L);"), edited);
    }

    /** What reaches the file is the grammar's tree, laid out by the rewrite — spaced as a person writes it. */
    @Test
    void aNestedValueIsLaidOutLikeTheRestOfTheFile() {
        Map<String, Integer> value = new LinkedHashMap<>();
        value.put("a", 1);
        String edited = setValue(SOURCE, "maxAttempts", ValueTypes.mapOf(TEXT, NUMBER), value);

        assertTrue(edited.contains("maxAttempts = java.util.Map.ofEntries(java.util.Map.entry(\"a\", 1));"), edited);
    }

    // Renames are project-wide and found by binding since 2026-09-27: JavaParametersTest holds them.

    // ---- types ----------------------------------------------------------------------------------------

    @Test
    void retypingChangesTheTypeAndResetsTheValue() {
        String edited = JavaParameterEdits.retype(SOURCE, TestValues.GRAMMAR, "Parameters", "maxAttempts",
                DURATION);

        // By its simple name, since the file imports it — and the import would have been added if not.
        assertTrue(edited.contains("public static Duration maxAttempts = Duration.ofMillis(0L);"), edited);
    }

    @Test
    void retypingToATypeTheFileDoesNotImportAddsTheImport() {
        String source = SOURCE.replace("import java.time.Duration;\n", "")
                .replace("public static Duration restBetween", "public static java.time.Duration restBetween");
        String edited = JavaParameterEdits.retype(source, TestValues.GRAMMAR, "Parameters", "maxAttempts",
                DURATION);

        assertTrue(edited.contains("import java.time.Duration;"), edited);
        assertTrue(edited.contains("public static Duration maxAttempts"), edited);
    }

    /** A type with no fresh value is declared with no initialiser at all — legal Java for every type. */
    @Test
    void retypingToATypeWithNoFreshValueLeavesNoInitialiser() {
        String edited = JavaParameterEdits.retype(SOURCE, TestValues.GRAMMAR, "Parameters", "maxAttempts",
                new ValueTypes.BotClass("com.example.bot.Point", List.of()));

        // The bot's own class by its simple name; the same package needs no import (2026-10-13).
        assertTrue(edited.contains("public static Point maxAttempts;"), edited);
        assertFalse(edited.contains("import com.example.bot.Point;"), edited);
    }

    /**
     * A container's default is an <b>empty</b> one, which is what changed when the type became a tree: the
     * flat pair seeded one item because a list was a shape over a single type's default, and a list a user
     * has not filled in has no items. It is the same rule a plugin's own store has always applied.
     */
    @Test
    void retypingToAListWritesTheListTypeAndAnEmptyList() {
        String edited = JavaParameterEdits.retype(SOURCE, TestValues.GRAMMAR, "Parameters", "maxAttempts",
                ValueTypes.listOf(TestValues.WHOLE_NUMBER));

        // Boxed: List<int> does not compile. The container by its simple name, with its import.
        assertTrue(edited.contains("public static List<Integer> maxAttempts = List.of();"), edited);
        assertTrue(edited.contains("import java.util.List;"), edited);
    }

    /** A map is a type a bot may declare, so it is a type this window may write. */
    @Test
    void retypingToAMapWritesBothArgumentsAndAnEmptyMap() {
        String edited = JavaParameterEdits.retype(SOURCE, TestValues.GRAMMAR, "Parameters", "maxAttempts",
                ValueTypes.mapOf(TestValues.TEXT, TestValues.DURATION));

        assertTrue(edited.contains("public static Map<String, Duration> maxAttempts = Map.ofEntries();"), edited);
        assertTrue(edited.contains("import java.util.Map;"), edited);
    }

    // ---- annotation members ---------------------------------------------------------------------------

    @Test
    void aBareParamGrowsMembersWhenOneIsSet() {
        String edited = JavaParameterEdits.setMembers(SOURCE, "Parameters", "restBetween",
                Map.of("description", "Timing"));

        assertTrue(edited.contains("@Param(description = \"Timing\")"), edited);
    }

    @Test
    void aBlankValueRemovesTheMemberRatherThanWritingAnEmptyOne() {
        Map<String, String> edits = new LinkedHashMap<>();
        edits.put("description", "");
        String edited = JavaParameterEdits.setMembers(SOURCE, "Parameters", "maxAttempts", edits);

        assertFalse(edited.contains("description"), edited);
        assertTrue(edited.contains("public static int maxAttempts = 10;"), edited);
    }

    @Test
    void theRemovedMembersComeOffAndNothingElseDoes() {
        String old = SOURCE.replace("@Param(description = \"Tries\")",
                "@Param(min = 1, options = {\"a\"}, description = \"Tries\")");
        JavaParameterEdits.Stripped stripped = JavaParameterEdits.stripRemovedMembers(old);

        assertFalse(stripped.source().contains("min ="), stripped.source());
        assertFalse(stripped.source().contains("options"), stripped.source());
        assertTrue(stripped.source().contains("description = \"Tries\""), stripped.source());
        assertEquals(List.of("maxAttempts"), stripped.fields());
        assertEquals(SOURCE, JavaParameterEdits.stripRemovedMembers(SOURCE).source(), "nothing to take off");
    }

    /** The contract's Param, Pools, Pool and Claims went to bot-api (2026-11-29): an older bot's imports follow. */
    @Test
    void moveContractImportsPointsAtBotApi() {
        String old = """
                package com.example.bot.params.bot;

                import com.botmaker.plugin.api.params.Param;
                import com.botmaker.plugin.api.params.Pool;
                import java.util.List;

                @Param
                public class Running {}
                """;
        String moved = JavaParameterEdits.moveContractImports(old);

        assertTrue(moved.contains("import com.botmaker.bot.params.Param;"), moved);
        assertTrue(moved.contains("import com.botmaker.bot.pools.Pool;"), moved);
        assertTrue(moved.contains("import java.util.List;") && !moved.contains("plugin.api"), moved);
        assertEquals(moved, JavaParameterEdits.moveContractImports(moved), "nothing left to move");
    }

    /** An older bind wrote a method's Shown again on every rebind (2026-12-07): the repeats go, a different one stays. */
    @Test
    void stripRemovedMembersDropsARepeatedShown() {
        String group = """
                package com.example.bot.params.bot;

                import com.botmaker.bot.params.Param;

                @Param
                public class Running {

                    @Param.Shown(description = "How many times")
                    @Param.Shown(description = "How many times")
                    public int tries() { return 3; }

                    @Param.Shown(description = "Rounds")
                    public int rounds() { return 2; }
                }
                """;
        JavaParameterEdits.Stripped stripped = JavaParameterEdits.stripRemovedMembers(group);

        assertEquals(1, stripped.source().split("How many times", -1).length - 1, stripped.source());
        assertTrue(stripped.source().contains("@Param.Shown(description = \"Rounds\")"), stripped.source());
        assertEquals(List.of("tries"), stripped.fields());
    }

    /** The group is the category (2026-11-05): a category comes off a group, its methods' Shown, and a field. */
    @Test
    void stripRemovedMembersTakesCategory() {
        String group = """
                package com.example.bot.params.bot;

                import com.botmaker.bot.params.Param;

                @Param(category = "Run", description = "The run's own")
                public class Running {

                    @Param.Shown(category = "Run", description = "How many times")
                    public int tries() { return 3; }

                    public int rounds() { return 2; }
                }
                """;
        JavaParameterEdits.Stripped stripped = JavaParameterEdits.stripRemovedMembers(group);

        assertFalse(stripped.source().contains("category"), stripped.source());
        assertTrue(stripped.source().contains("@Param(description = \"The run's own\")"), stripped.source());
        assertTrue(stripped.source().contains("@Param.Shown(description = \"How many times\")"), stripped.source());
        assertEquals(List.of("Running", "tries"), stripped.fields());

        String field = SOURCE.replace("@Param(description = \"Tries\")", "@Param(category = \"Limits\")");
        assertEquals(List.of("maxAttempts"), JavaParameterEdits.stripRemovedMembers(field).fields());
    }

    /** A visibility went in 0.20 (2026-11-22): off a group, its methods' Shown and a field, which is left bare. */
    @Test
    void stripRemovedMembersTakesVisibility() {
        String group = """
                package com.example.bot.params.bot;

                import com.botmaker.bot.params.Param;

                @Param(visibility = "public", description = "The run's own")
                public class Running {

                    @Param.Shown(visibility = Param.PUBLIC, description = "How many times")
                    public int tries() { return 3; }
                }
                """;
        JavaParameterEdits.Stripped stripped = JavaParameterEdits.stripRemovedMembers(group);

        assertFalse(stripped.source().contains("visibility"), stripped.source());
        assertEquals(List.of("Running", "tries"), stripped.fields());

        String field = SOURCE.replace("@Param(description = \"Tries\")", "@Param(visibility = Param.PUBLIC)");
        String bare = JavaParameterEdits.stripRemovedMembers(field).source();
        assertFalse(bare.contains("visibility") || bare.contains("@Param("), bare);
    }

    // ---- adding and removing --------------------------------------------------------------------------

    @Test
    void anAddedParameterIsAPublicStaticAnnotatedField() {
        String edited = add(SOURCE, "Parameters", "label", TEXT, "hello", "What to call it");

        assertTrue(edited.contains("@Param(description = \"What to call it\")"), edited);
        assertTrue(edited.contains("public static String label = \"hello\";"), edited);
        // Appended: the author's own order is theirs.
        assertTrue(edited.indexOf("restBetween") < edited.indexOf("label"), edited);
    }

    /**
     * The annotation is written {@code @Param}, so a file that did not import it gains the import — and one
     * that imports a class of that simple name already is left with it, since a second would not compile.
     */
    @Test
    void anAddedParameterBringsTheAnnotationsImportUnlessTheNameIsTaken() {
        String bare = """
                package com.example.bot;

                public final class Settings {
                }
                """;
        String edited = add(bare, "Settings", "label", TEXT, "hello", "");
        assertTrue(edited.contains("import " + com.botmaker.bot.params.Param.class.getCanonicalName() + ";"),
                edited);

        String taken = add(SOURCE, "Parameters", "label", TEXT, "hello", "");
        assertFalse(taken.contains("import com.botmaker.bot.params.Param;"), taken);
    }

    @Test
    void anAddedParameterIsIndentedWithSpacesLikeTheRestOfTheFile() {
        String edited = add(SOURCE, "Parameters", "label", TEXT, "hello", "");

        assertFalse(edited.contains("\t"), edited);
        assertTrue(edited.contains("\n    public static String label = \"hello\";"), edited);
    }

    @Test
    void anAddedParameterWithNothingToSayGetsABareAnnotation() {
        String edited = add(SOURCE, "Parameters", "label", TEXT, "hello", "");

        assertTrue(edited.contains("@Param" + System.lineSeparator())
                || edited.contains("@Param\n") || edited.contains("@Param "), edited);
        assertFalse(edited.contains("@Param()"), edited);
    }

    @Test
    void addingANameThatIsTakenOrAClassThatIsNotThereChangesNothing() {
        assertSame(SOURCE, add(SOURCE, "Parameters", "maxAttempts", NUMBER, 1, ""));
        assertSame(SOURCE, add(SOURCE, "Missing", "a", NUMBER, 1, ""));
        assertSame(SOURCE, add(SOURCE, "Parameters", "  ", NUMBER, 1, ""));
    }

    @Test
    void removingTakesTheWholeDeclarationWithItsAnnotation() {
        String edited = JavaParameterEdits.remove(SOURCE, "Parameters", "maxAttempts");

        assertFalse(edited.contains("maxAttempts"), edited);
        assertFalse(edited.contains("description = \"Tries\""), edited);
        assertTrue(edited.contains("restBetween"), edited);
    }

    @Test
    void removingOneOfTwoFragmentsLeavesTheOther() {
        String source = """
                package com.example.bot;
                public final class Parameters {
                    @Param public static int a = 1, b = 2;
                }
                """;
        String edited = JavaParameterEdits.remove(source, "Parameters", "a");

        assertFalse(edited.contains("a = 1"), edited);
        assertTrue(edited.contains("b = 2"), edited);
    }

    @Test
    void removingSomethingThatIsNotThereChangesNothing() {
        assertSame(SOURCE, JavaParameterEdits.remove(SOURCE, "Parameters", "notDeclared"));
        assertSame(SOURCE, JavaParameterEdits.remove(SOURCE, "Elsewhere", "maxAttempts"));
    }

    // ---- the round trip -------------------------------------------------------------------------------

    @Test
    void whatIsWrittenIsWhatIsReadBack() {
        String edited = add(SOURCE, "Parameters", "label", TEXT, "a \"quoted\" value", "");
        JavaParameter parameter = JavaParameterSource.read(null, edited, TestValues.GRAMMAR).stream()
                .filter(p -> p.name().equals("label")).findFirst().orElseThrow();

        assertEquals("\"a \\\"quoted\\\" value\"", parameter.row().valueText());
        assertEquals("a \"quoted\" value", TestValues.GRAMMAR.valueOf(TEXT, parameter.row().valueText()).orElseThrow());
        assertEquals("Parameters", parameter.row().category(), "the class it was added to");
        assertTrue(parameter.editable(), parameter.note());
    }

    @Test
    void duringARunImportsParamWhenOnlyShownWasImported() {
        String source = """
                package p;

                import com.botmaker.bot.params.Param.Shown;

                public class Run {
                    @Shown(description = "x")
                    public int tries() { return 1; }
                }
                """;
        String out = JavaParameterEdits.setShown(source, "Run", "tries", Map.of("changes", "during-run"));
        assertTrue(out.contains("Param.Changes.DURING_RUN"), out);
        assertTrue(out.contains("import com.botmaker.bot.params.Param;"), out);
    }
}
