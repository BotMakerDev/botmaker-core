// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.project.managed;

import com.botmaker.core.TestImports;

import com.botmaker.java.index.nav.Refactor;
import com.botmaker.java.grammar.JavaValue;
import com.botmaker.java.index.BotIndex;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link BotMethods#appendCall}: what {@code PluginValues.appendCall} writes — a call as the method's last
 * statement, before its closing {@code return}, laid out, its class imported.
 */
class AppendCallTest {

    private static final String TAVERN = """
            package com.bot;

            public final class Tavern {

                public static Outcome body() {
                    Log.info("in");
                    return Outcome.DONE;
                }

                public static void chores() {
                }
            }
            """;

    private static JavaValue value(String source) {
        return JavaValue.parse(source).orElseThrow();
    }

    /** {@code source} written whole, needing {@code imports}: what the grammar answers for a plugin's {@code Expr}. */
    private static JavaValue call(String source, String... imports) {
        return JavaValue.built(value(source).node(), TestImports.nodes(imports));
    }

    @Test
    void theCallLandsBeforeTheClosingReturnWithItsImports() {
        String written = BotMethods.withCall(TAVERN, "Tavern", "body",
                call("Navigate.press(Screens.TAVERN.beerBuy)", "com.sdk.Navigate"));

        assertTrue(written.contains("import com.sdk.Navigate;"), written);
        int call = written.indexOf("Navigate.press(Screens.TAVERN.beerBuy);");
        assertTrue(call > written.indexOf("Log.info(\"in\");"), written);
        assertTrue(call < written.indexOf("return Outcome.DONE;"), written);
        assertTrue(written.contains("        Navigate.press(Screens.TAVERN.beerBuy);\n"), "laid out: " + written);
    }

    @Test
    void aMethodWithNoReturnTakesTheCallLast() {
        String written = BotMethods.withCall(TAVERN, "Tavern", "chores",
                call("Navigate.to(Screens.TAVERN)", "com.sdk.Navigate"));

        String chores = written.substring(written.indexOf("chores()"));
        assertTrue(chores.contains("Navigate.to(Screens.TAVERN);"), written);
    }

    @Test
    void everyImportOfTheCallIsAdded() {
        String written = BotMethods.withCall(TAVERN, "Tavern", "body",
                call("Navigate.press(Screens.TAVERN.beerBuy, Pick.first())", "com.sdk.Navigate", "com.sdk.Pick"));

        assertTrue(written.contains("import com.sdk.Pick;"), written);
        assertTrue(written.contains("Navigate.press(Screens.TAVERN.beerBuy, Pick.first());"), written);
    }

    @Test
    void aMethodTheBotLacksIsRefused() {
        BotIndex index = BotIndex.over(Map.of(Path.of("/bot/Tavern.java"), TAVERN), List.of(), Path.of("/bot"));

        Refactor.Outcome outcome = BotMethods.appendCall(index, "Tavern::missing",
                call("Navigate.press(Screens.TAVERN.beerBuy)", "com.sdk.Navigate"));

        assertEquals("The bot has no method Tavern::missing.",
                assertInstanceOf(Refactor.Refused.class, outcome).reason());
        assertInstanceOf(Refactor.Refused.class, BotMethods.appendCall(index, "body",
                call("Navigate.to(Screens.TAVERN)", "com.sdk.Navigate")));
    }

    @Test
    void aValueThatIsNoCallIsRefused() {
        BotIndex index = BotIndex.over(Map.of(Path.of("/bot/Tavern.java"), TAVERN), List.of(), Path.of("/bot"));

        Refactor.Outcome outcome = BotMethods.appendCall(index, "Tavern::walk", call("Screens.TAVERN"));

        assertEquals("Only a call can be added to a method; Screens.TAVERN is not one.",
                assertInstanceOf(Refactor.Refused.class, outcome).reason());
    }
}
