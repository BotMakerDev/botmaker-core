// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.plugin;

import com.botmaker.core.project.managed.ManagedConstants;
import com.botmaker.core.project.params.JavaParameter;
import com.botmaker.core.project.params.ParameterRow;
import com.botmaker.java.grammar.BotNames;
import com.botmaker.java.grammar.JavaValue;
import com.botmaker.java.grammar.SourceNode;
import com.botmaker.java.grammar.ValueGrammar;
import com.botmaker.java.grammar.expr.HostExpr;
import com.botmaker.java.index.BotIndex;
import com.botmaker.plugin.api.value.Expr;
import org.eclipse.jdt.core.dom.MethodReference;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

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
        assertTrue(written.imports().contains("com.bot.Pictures"), written.imports().toString());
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
        assertTrue(written.imports().contains("com.bot.Screens"), written.imports().toString());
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
        assertTrue(written.imports().contains("com.bot.params.bot.Farm"), written.imports().toString());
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
