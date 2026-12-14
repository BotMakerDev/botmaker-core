// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.plugin;

import com.botmaker.core.plugin.chainfixture.Step;
import com.botmaker.java.grammar.JavaValue;
import com.botmaker.java.grammar.ValueGrammar;
import com.botmaker.plugin.api.value.ComponentType;
import com.botmaker.plugin.api.value.Expr;
import com.botmaker.plugin.api.value.Ref;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A value context gives a plugin the value as the bot wrote it and takes an edit of it back (plan
 * {@code 2026-12-13-plugin-expressions.md} phase 3); a plain value goes on through {@code value}/{@code set(Object)}.
 */
class HostValueContextTest {

    private static final String SEED = """
            Step.press("go")
                    // the screen after
                    .then("next")""";
    private static final Ref.Of2<Step, String, Step> THEN = Step::then;
    private static final Ref.Of1<Step, Step> IF_UNMET = Step::ifUnmet;

    @Test
    void expressionReadsTheBotsChain() {
        HostValueContext context = HostValueContext.of(Step.class, ValueGrammar.empty(), SEED, null, value -> {});

        Expr<Step> read = context.expression(Step.class);

        assertTrue(read.has(THEN));
        assertFalse(read.has(IF_UNMET));
        assertEquals("next", read.arg(THEN).orElseThrow().value());
    }

    @Test
    void setWritesOnlyTheChangedCall() {
        List<JavaValue> written = new ArrayList<>();
        HostValueContext context = HostValueContext.of(Step.class, ValueGrammar.empty(), SEED, null, written::add);

        assertEquals(Optional.empty(), context.set(context.expression(Step.class).add(IF_UNMET)));

        assertEquals("""
                Step.press("go")
                        // the screen after
                        .then("next").ifUnmet()""", written.getLast().source());
        assertTrue(context.value(Step.class).orElseThrow().unmet(), "the value reads the tree written");
    }

    @Test
    void chainedObjectRefused() {
        List<JavaValue> written = new ArrayList<>();
        HostValueContext context = HostValueContext.of(Step.class, ValueGrammar.empty(), SEED, null, written::add);

        Optional<String> refused = context.set(Step.press("go").ifUnmet());

        assertTrue(refused.orElseThrow().startsWith("A Step is built by its calls"), refused.toString());
        assertTrue(written.isEmpty());
        assertEquals(SEED, context.source());
    }

    /** A record with a method answering itself, so its class reads as a chain, as the SDK's {@code Point} does. */
    public record Spot(int x, int y) {
        public Spot plus(int d) {
            return new Spot(x + d, y + d);
        }
    }

    @Test
    void aDeclaredTypeIsWrittenByItsFactoryThoughItHasLinks() {
        List<JavaValue> written = new ArrayList<>();
        ValueGrammar grammar = ValueGrammar.of(List.of(), List.of(ComponentType.part(Spot.class).writtenAsRecord()));
        HostValueContext context = HostValueContext.of(Spot.class, grammar, "new Spot(0, 0)", null, written::add);

        assertEquals(Optional.empty(), context.set(new Spot(120, 80)));

        assertEquals(Optional.of(new Spot(120, 80)), context.value(Spot.class));
        assertTrue(written.getLast().source().contains("120, 80"), written.getLast().source());
    }

    @Test
    void plainValueAsToday() {
        List<JavaValue> written = new ArrayList<>();
        HostValueContext context = HostValueContext.of(String.class, ValueGrammar.empty(), "\"a\"", null,
                written::add);

        assertEquals(Optional.of("a"), context.value(String.class));
        assertEquals(Optional.empty(), context.set("b"));
        assertEquals("\"b\"", written.getLast().source());
    }
}
