// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.project.managed;

import com.botmaker.core.TestImports;

import com.botmaker.java.grammar.JavaValue;
import com.botmaker.java.grammar.ValueGrammar;
import com.botmaker.java.grammar.chains.EnumStandIns;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A bot's own enum, which no plugin marks, stands for the host's copy of it, so a plugin's value holding one of its
 * constants, the SDK's {@code Do.pressFirst(Running::twoStepWays, TwoStepWay.TAP_YES, …)}, reads and writes as the
 * reference (2026-12-12).
 */
class BotEnumConstantsTest {

    private static final String WAYS = """
            package com.bot.params.bot;

            public enum TwoStepWay {
                TAP_YES,
                SMS_CODE("sms") {
                    @Override public String toString() { return "code"; }
                };

                TwoStepWay() {}
                TwoStepWay(String word) {}
            }
            """;

    @Test
    void eachConstantIsAnEnumConstantOfTheBotsClassName() {
        List<ManagedConstants.Constant> read = ManagedConstants.read(WAYS, List.of());

        assertEquals(List.of("TAP_YES", "SMS_CODE"), read.stream().map(ManagedConstants.Constant::field).toList());
        Enum<?> sms = (Enum<?>) read.get(1).member();
        assertEquals("SMS_CODE", sms.name());
        assertEquals(1, sms.ordinal());
        assertEquals("com.bot.params.bot.TwoStepWay", sms.getDeclaringClass().getName());
        assertTrue(sms.getDeclaringClass().isEnum());
        assertEquals(2, sms.getDeclaringClass().getEnumConstants().length);
    }

    @Test
    void twoReadsHoldTheSameConstant() {
        assertSame(ManagedConstants.read(WAYS, List.of()).getFirst().member(),
                ManagedConstants.read(WAYS, List.of()).getFirst().member());
    }

    @Test
    void aConstantIsSpelledAsItsReferenceWithTheImport() {
        List<ManagedConstants.Constant> read = ManagedConstants.read(WAYS, List.of());
        ManagedConstants.Lookup lookup = new ManagedConstants.Lookup(read, ValueGrammar.empty());

        JavaValue spelled = lookup.spell(read.getFirst().member()).orElseThrow();

        assertEquals("TwoStepWay.TAP_YES", spelled.source());
        assertTrue(TestImports.names(spelled).contains("com.bot.params.bot.TwoStepWay"), spelled.imports().toString());
    }

    /** A plugin names the enum by its simple name only (edit_plan's firstOf): spelled as the bot's, imported. */
    @Test
    void aPluginsStandInByTheSimpleNameIsSpelledAsTheBotsConstant() {
        ManagedConstants.Lookup lookup = new ManagedConstants.Lookup(ManagedConstants.read(WAYS, List.of()),
                ValueGrammar.empty());
        Enum<?> standIn = EnumStandIns.of("TwoStepWay", List.of("SMS_CODE"), "SMS_CODE").orElseThrow();

        JavaValue spelled = lookup.spell(standIn).orElseThrow();

        assertEquals("TwoStepWay.SMS_CODE", spelled.source());
        assertTrue(TestImports.names(spelled).contains("com.bot.params.bot.TwoStepWay"), spelled.imports().toString());
        assertTrue(lookup.spell(EnumStandIns.of("Other", List.of("SMS_CODE"), "SMS_CODE").orElseThrow()).isEmpty());
    }
}
