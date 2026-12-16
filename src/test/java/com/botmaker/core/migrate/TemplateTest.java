// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.migrate;

import com.botmaker.java.grammar.SourceParser;
import com.botmaker.java.parse.JavaLevel;
import org.eclipse.jdt.core.dom.Expression;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A rule's body with its parameters filled: which names are parameters, and which only share the spelling. */
class TemplateTest {

    private static Expression read(String text) {
        return SourceParser.expression(JavaLevel.LATEST, text);
    }

    private static String filled(String body, String parameter, String part) {
        return Template.filled(Template.body(body, false).orElseThrow(),
                Map.of(parameter, Template.Part.of(read(part), part))).orElseThrow().text();
    }

    @Test
    void aMethodReferencesOwnNameIsNoParameter() {
        assertEquals("Foo::step", filled("Foo::step", "step", "other"));
        assertEquals("Foo::step", Template.substituted("Foo::step", Map.of("step", read("1 + 2")))
                .orElseThrow().toString());
    }

    @Test
    void aQualifierTakesParenthesesAndBecomesAFieldRead() {
        assertEquals("(a + b).x", filled("value.x", "value", "a + b"));
        assertEquals("(a + b).x", Template.substituted("value.x", Map.of("value", read("a + b")))
                .orElseThrow().toString());
    }

    /** {@code a} at the use is the bot's own; inside the body's lambda it would be the lambda's. */
    @Test
    void aPartReadingANameTheBodyDeclaresIsNotPutInside() {
        String body = "xs.filter(a -> a.same(m))";
        assertEquals("xs.filter(a -> a.same(b.a()))", filled(body, "m", "b.a()"));
        for (String part : List.of("a", "a.b", "f(a)")) {
            assertTrue(Template.filled(Template.body(body, false).orElseThrow(),
                    Map.of("m", Template.Part.of(read(part), part))).isEmpty(), part);
            assertTrue(Template.substituted(body, Map.of("m", read(part))).isEmpty(), part);
        }
    }

    @Test
    void anArgumentNeedsNoParentheses() {
        assertEquals("f(a + b)", filled("f(value)", "value", "a + b"));
    }
}
