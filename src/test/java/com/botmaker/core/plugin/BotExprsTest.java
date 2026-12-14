// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.plugin;

import com.botmaker.core.TestImports;

import com.botmaker.bot.params.Params;
import com.botmaker.core.project.managed.ManagedConstants;
import com.botmaker.core.project.params.JavaParameter;
import com.botmaker.core.project.params.ParameterRow;
import com.botmaker.java.grammar.BotNames;
import com.botmaker.java.grammar.JavaValue;
import com.botmaker.java.grammar.SourceNode;
import com.botmaker.java.grammar.ValueGrammar;
import com.botmaker.java.grammar.chains.StandIns;
import com.botmaker.java.grammar.expr.HostExpr;
import com.botmaker.java.index.BotIndex;
import com.botmaker.plugin.api.value.Expr;
import org.eclipse.jdt.core.dom.MethodReference;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The bot's constants and parameters as the expressions a plugin picks from (plan phase 3). */
class BotExprsTest {

    private static final Path FARM = Path.of("/bot/params/bot/Farm.java");
    private static final String FARM_SOURCE = """
            package com.bot.params.bot;

            public class Farm {
                public String name() { return "x"; }
                public int rounds() { return 1; }
            }
            """;

    private static JavaParameter parameter(String name, Class<?> type) {
        return new JavaParameter(FARM, "Farm", ParameterRow.named(name, type.getSimpleName()).build(), type, "",
                true, "", "", "", true);
    }

    private static final List<JavaParameter> PARAMETERS = List.of(parameter("name", String.class),
            parameter("rounds", int.class));

    @Test
    void constantsOfATypeEachNameTheirConstant() {
        ManagedConstants.Lookup lookup = new ManagedConstants.Lookup(List.of(
                new ManagedConstants.Constant("com.bot.Pictures", "OK", "\"ok\"", "ok"),
                new ManagedConstants.Constant("com.bot.Counts", "TEN", "10", 10)), ValueGrammar.empty());

        List<Expr<String>> constants = BotExprs.constants(String.class, lookup);

        assertEquals(1, constants.size());
        assertEquals("Pictures.OK", constants.getFirst().label().orElseThrow());
        assertEquals("ok", constants.getFirst().value());
        JavaValue written = ValueGrammar.empty().write(constants.getFirst(), null, BotNames.NONE).orElseThrow();
        assertEquals("Pictures.OK", written.source());
        assertTrue(TestImports.names(written.imports()).contains("com.bot.Pictures"), written.imports().toString());
    }

    /** {@code StudioServices.constant}: a member found by its set and name, a nested class's field too, never by label. */
    @Test
    void aSetsMemberIsFoundByItsNameAndWrittenAsTheBotNamesIt() {
        ManagedConstants.Lookup lookup = new ManagedConstants.Lookup(List.of(
                new ManagedConstants.Constant("com.bot.Screens.MARKET", "beerBuy", null, "buy", "com.bot.Screens",
                        "SCREEN_MAP"),
                new ManagedConstants.Constant("com.bot.Pictures", "OK", null, "ok", "com.bot.Pictures", "PICTURES")),
                ValueGrammar.empty());

        Expr<String> field = lookup.member("SCREEN_MAP", "MARKET.beerBuy")
                .flatMap(found -> BotExprs.constant(String.class, found, lookup)).orElseThrow();

        assertEquals("buy", field.value());
        JavaValue written = ValueGrammar.empty().write(field, null, BotNames.NONE).orElseThrow();
        assertEquals("Screens.MARKET.beerBuy", written.source());
        assertTrue(TestImports.names(written.imports()).contains("com.bot.Screens"), written.imports().toString());
        assertTrue(lookup.member("PICTURES", "MARKET.beerBuy").isEmpty(), "another set's member");
        assertTrue(lookup.member("SCREEN_MAP", "MARKET.beerBuy")
                .flatMap(found -> BotExprs.constant(Integer.class, found, lookup)).isEmpty(), "another type");
    }

    @Test
    void parametersOfATypeAreReferencesWhoseValueNeverCrosses() {
        BotIndex index = BotIndex.over(Map.of(FARM, FARM_SOURCE), List.of(), Path.of("/bot"));

        List<Expr<String>> names = BotExprs.parameters(String.class, index, PARAMETERS);
        List<Expr<Integer>> rounds = BotExprs.parameters(Integer.class, index, PARAMETERS);

        assertEquals(List.of("Farm › name"), names.stream().map(e -> e.label().orElseThrow()).toList());
        assertEquals(List.of("Farm › rounds"), rounds.stream().map(e -> e.label().orElseThrow()).toList());
        assertThrows(Expr.Unreadable.class, () -> names.getFirst().value());
        JavaValue written = ValueGrammar.empty().write(names.getFirst(), null, BotNames.NONE).orElseThrow();
        assertEquals("Farm::name", written.source());
        assertTrue(TestImports.names(written.imports()).contains("com.bot.params.bot.Farm"), written.imports().toString());
    }

    @Test
    void everyParameterIsAParamsOfReadAsItsStandIn() {
        BotIndex index = BotIndex.over(Map.of(FARM, FARM_SOURCE), List.of(), Path.of("/bot"));

        List<Expr<Params.Of>> all = BotExprs.parameters(Params.Of.class, index, PARAMETERS);

        assertEquals(List.of("Farm › name", "Farm › rounds"), all.stream().map(e -> e.label().orElseThrow()).toList());
        Params.Of<?, ?> name = all.getFirst().value();
        assertEquals(Optional.of("Farm::name"), StandIns.source(name));
        assertEquals(name, BotExprs.parameters(Params.Of.class, index, PARAMETERS).getFirst().value(),
                "the same parameter read twice is one value");
    }

    private static final Path PUZZLES = Path.of("/bot/logic/Puzzles.java");
    private static final String PUZZLES_SOURCE = """
            package com.bot.logic;
            public class Puzzles {
                public static void solve() {}
                public static boolean eventOn() { return true; }
                public void tidy() {}
                public record Account(String email) {}
                public enum Way { SMS_CODE, TAP_YES }
            }
            """;

    /** A constant of the bot's own enum, for an argument typed by it. */
    @Test
    void aBotEnumConstantIsFoundByItsTypedName() {
        BotIndex index = BotIndex.over(Map.of(PUZZLES, PUZZLES_SOURCE), List.of(), Path.of("/bot"));

        Expr<Enum> sms = BotExprs.reference(Enum.class, index, "Puzzles.Way.SMS_CODE").orElseThrow();
        JavaValue written = ValueGrammar.empty().write(sms, null, BotNames.NONE).orElseThrow();

        assertEquals("Puzzles.Way.SMS_CODE", written.source());
        assertTrue(TestImports.names(written.imports()).contains("com.bot.logic.Puzzles"), written.imports().toString());
        assertTrue(BotExprs.reference(Enum.class, index, "Puzzles.Way.ABSENT").isEmpty());
    }

    /** A method the bot declares, found by what was typed and written as a reference of the asked type. */
    @Test
    void aBotMethodIsFoundByItsTypedReference() {
        BotIndex index = BotIndex.over(Map.of(PUZZLES, PUZZLES_SOURCE), List.of(), Path.of("/bot"));

        Expr<Runnable> solve = BotExprs.reference(Runnable.class, index, " Puzzles::solve ").orElseThrow();
        JavaValue written = ValueGrammar.empty().write(solve, null, BotNames.NONE).orElseThrow();

        assertEquals("Puzzles::solve", written.source());
        assertTrue(TestImports.names(written.imports()).contains("com.bot.logic.Puzzles"), written.imports().toString());
        assertEquals(Optional.of("Puzzles::solve"), solve.label());
        assertEquals(Optional.of("Puzzles::solve"), StandIns.source(solve.value()), "read as the reader reads one");
        assertTrue(BotExprs.reference(Function.class, index, "Puzzles.Account::email").isPresent(),
                "a record's component, its receiver counted");
        assertTrue(BotExprs.reference(BooleanSupplier.class, index, "Puzzles::eventOn").isPresent());
        assertTrue(BotExprs.reference(BooleanSupplier.class, index, "Puzzles::solve").isEmpty(),
                "a void method answers no value");
    }

    /** A record's component, found by the names it was declared with, and what an expression names read off its node. */
    @Test
    void aRecordComponentIsFoundByItsDeclaredNamesAndReadBack() {
        BotIndex index = BotIndex.over(Map.of(PUZZLES, PUZZLES_SOURCE), List.of(), Path.of("/bot"));

        Expr<Function> email = BotExprs.component(Function.class, index, "Puzzles", "Account", "email").orElseThrow();
        JavaValue written = ValueGrammar.empty().write(email, null, BotNames.NONE).orElseThrow();

        assertEquals("Puzzles.Account::email", written.source());
        assertTrue(TestImports.names(written.imports()).contains("com.bot.logic.Puzzles"), written.imports().toString());
        assertEquals(Optional.of(new BotExprs.Named(List.of("Puzzles", "Account"), "email")), BotExprs.named(email));
        assertTrue(BotExprs.component(Function.class, index, "Puzzles", "Account", "absent").isEmpty());
        assertTrue(BotExprs.component(Runnable.class, index, "Puzzles", "Account", "email").isEmpty(),
                "needs its receiver");
        Expr<Runnable> solve = BotExprs.reference(Runnable.class, index, "Puzzles::solve").orElseThrow();
        assertEquals(Optional.of(new BotExprs.Named(List.of("Puzzles"), "solve")), BotExprs.named(solve));
    }

    /** A plugin's own class the bot declares not: written as typed, its top class imported; two answering: none. */
    @Test
    void aPluginClassMethodIsFoundWhenTheBotDeclaresNone() {
        BotIndex index = BotIndex.over(Map.of(PUZZLES, PUZZLES_SOURCE), List.of(), Path.of("/bot"));
        Function<List<String>, List<Class<?>>> declared = path -> path.equals(List.of("Map", "Entry"))
                ? List.of(Map.Entry.class) : List.of();

        Expr<Function> key = BotExprs.reference(Function.class, index, declared, "Map.Entry::getKey").orElseThrow();
        JavaValue written = ValueGrammar.empty().write(key, null, BotNames.NONE).orElseThrow();

        assertEquals("Map.Entry::getKey", written.source());
        assertTrue(TestImports.names(written.imports()).contains("java.util.Map"), written.imports().toString());
        assertEquals(Optional.of("java.util.Map.Entry::getKey"), StandIns.source(key.value()),
                "its value names the class in full");
        assertTrue(BotExprs.reference(Runnable.class, index, declared, "Map.Entry::getKey").isEmpty(),
                "needs its receiver");
        assertTrue(BotExprs.reference(Function.class, index, declared, "Map.Entry::absent").isEmpty());
        assertTrue(BotExprs.reference(Function.class, index, path -> List.of(Map.Entry.class, Map.class),
                "Map.Entry::getKey").isEmpty(), "two classes answering");
    }

    @Test
    void aReferenceThatFitsNothingIsEmpty() {
        BotIndex index = BotIndex.over(Map.of(PUZZLES, PUZZLES_SOURCE), List.of(), Path.of("/bot"));

        assertTrue(BotExprs.reference(Runnable.class, index, "Puzzles::absent").isEmpty(), "no such method");
        assertTrue(BotExprs.reference(Runnable.class, index, "Puzzles::tidy").isEmpty(), "needs its receiver");
        assertTrue(BotExprs.reference(Runnable.class, index, "Other::solve").isEmpty(), "no such class");
        assertTrue(BotExprs.reference(Runnable.class, index, "Puzzles.solve()").isEmpty(), "no reference");
        assertTrue(BotExprs.reference(String.class, index, "Puzzles::solve").isEmpty(), "no functional type");
    }

    @Test
    void aWrittenParameterReferenceReadsBackAsOne() {
        BotNames names = BotExprs.names(new ManagedConstants.Lookup(List.of(), ValueGrammar.empty()), PARAMETERS);
        SourceNode farmName = SourceNode.parse("Farm::name").orElseThrow();
        SourceNode other = SourceNode.parse("Facts::name").orElseThrow();
        SourceNode qualified = SourceNode.parse("com.other.Farm::name").orElseThrow();

        assertTrue(names.parameter((MethodReference) farmName.node()));
        assertFalse(names.parameter((MethodReference) other.node()));
        assertFalse(names.parameter((MethodReference) qualified.node()), "another package's Farm");
        Expr<String> read = ValueGrammar.empty().expression(String.class, farmName, names).orElseThrow();
        assertInstanceOf(HostExpr.Parameter.class, ((HostExpr<?>) read).part());
    }
}
