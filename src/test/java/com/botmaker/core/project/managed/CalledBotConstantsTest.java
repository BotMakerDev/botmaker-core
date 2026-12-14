// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.project.managed;

import com.botmaker.core.TestImports;

import com.botmaker.bot.calls.CalledBot;
import com.botmaker.java.grammar.JavaValue;
import com.botmaker.java.grammar.ValueGrammar;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The host's {@code calls/Bots.java} constants stand for their {@code CalledBot}, so a plugin's value holding one, the
 * SDK's {@code Do.then(Bots.GOOGLE_CHOOSE_ACCOUNT)}, reads and writes as that reference (2026-12-09).
 */
class CalledBotConstantsTest {

    private static final String BOTS = """
            package com.bot.calls;

            import com.botmaker.bot.calls.CalledBot;

            public final class Bots {
                public static final CalledBot GOOGLE_CHOOSE_ACCOUNT = CalledBot
                        .from("com.github.x:GoogleChooseAccount:0.0.1-SNAPSHOT");
                private static final CalledBot HIDDEN = CalledBot.from("com.github.x:hidden:1.0");
                private Bots() {}
            }
            """;

    private static final CalledBot CHOOSER = CalledBot.from("com.github.x:GoogleChooseAccount:0.0.1-SNAPSHOT");

    @Test
    void eachPublicCalledBotOfBotsIsAConstantHoldingIt() {
        List<ManagedConstants.Constant> read = ManagedConstants.read(BOTS, List.of());

        assertEquals(1, read.size(), read.toString());
        assertEquals("com.bot.calls.Bots", read.getFirst().owner());
        assertEquals("GOOGLE_CHOOSE_ACCOUNT", read.getFirst().field());
        assertEquals(CHOOSER, read.getFirst().member());
    }

    @Test
    void aCalledBotIsSpelledAsItsConstantWithTheImport() {
        ManagedConstants.Lookup lookup = new ManagedConstants.Lookup(ManagedConstants.read(BOTS, List.of()),
                ValueGrammar.empty());

        JavaValue spelled = lookup.spell(CHOOSER).orElseThrow();

        assertEquals("Bots.GOOGLE_CHOOSE_ACCOUNT", spelled.source());
        assertTrue(TestImports.names(spelled).contains("com.bot.calls.Bots"), spelled.imports().toString());
    }

    @Test
    void aClassNamedBotsOutsideCallsIsNotTheHosts() {
        assertTrue(ManagedConstants.read(BOTS.replace("com.bot.calls", "com.bot.other"), List.of()).isEmpty());
    }
}
