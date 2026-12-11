// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.plugin;

import com.botmaker.bot.chains.Chains;
import com.botmaker.core.plugin.chainfixture.Step;
import com.botmaker.java.grammar.JavaValue;
import com.botmaker.java.grammar.ValueGrammar;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A woven value crossing as Java text, read with its chain and edited by a tool: the write lands as an edit of that
 * text (spec {@code 2026-12-11-recorded-chains-design.md} § 4).
 */
class HostValueContextChainTest {

    @Test
    void editAfterReread() {
        String seed = """
                Step.press("go")
                        // the screen after
                        .then("next")""";
        List<JavaValue> written = new ArrayList<>();
        HostValueContext context = HostValueContext.of(Step.class, ValueGrammar.empty(), seed, null, written::add);

        Step read = context.value(Step.class).orElseThrow();
        assertTrue(Chains.woven(Step.class), "botmaker-core's pom weaves the chain fixture");
        assertEquals(Optional.empty(), context.write(read.ifUnmet()));

        assertEquals("""
                Step.press("go")
                        // the screen after
                        .then("next").ifUnmet()""", written.getLast().source());
    }

    @Test
    void refusalSentence() {
        HostValueContext context = HostValueContext.of(Step.class, ValueGrammar.empty(), "", null, value -> {});

        assertEquals(Optional.of("Step has no calls: build it by Step.press(…) and its links. The field keeps what it had."),
                context.write(new Step("go", null, false)));
    }
}
