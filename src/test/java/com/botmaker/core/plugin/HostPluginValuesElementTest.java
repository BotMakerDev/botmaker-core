// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.plugin;

import com.botmaker.plugin.api.source.ManagedOpenSet;
import com.botmaker.plugin.api.source.ManagedValue;
import com.botmaker.core.project.managed.TestScreen;
import com.botmaker.core.project.managed.TestValue;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * An open set's declaration names the class of each constant, and {@code PluginValues.add} refuses a value of
 * another one (2026-10-05) — which would otherwise compile into the set and read back as the wrong type.
 */
class HostPluginValuesElementTest {

    private static final List<ManagedValue<?>> DECLARED = List.of(
            ManagedValue.openSet(TestValue.Id.WORDS).of(CharSequence.class).in(TestValue.Holder.WORDS).because("Mine."),
            ManagedValue.method(TestValue.Id.WORDS_TOO).in(TestValue.Holder.VALUES).holds(Integer.class, 1).because("Mine."));

    private static final String WORDS = ManagedValue.idOf(TestValue.Id.WORDS);

    @Test
    void aValueOfTheElementTypeOrASubtypeJoins() {
        assertEquals(Optional.empty(), DeclaredValues.notAnElement(DECLARED, WORDS,"HELLO", "hello"));
        assertEquals(Optional.empty(),
                DeclaredValues.notAnElement(DECLARED, WORDS,"HELLO", new StringBuilder("hello")));
    }

    @Test
    void aValueOfAnotherClassIsRefusedNamingBoth() {
        assertEquals(Optional.of("COUNT cannot join Words: it is an Integer, and every constant there is a"
                        + " CharSequence."),
                DeclaredValues.notAnElement(DECLARED, WORDS,"COUNT", 3));
    }

    @Test
    void anExpressionIsCheckedByTheTypeItBuilds() {
        // PluginValues.add(set, member, Expr): no value is evaluated, its type answers (2026-12-13).
        ManagedOpenSet<?> words = DeclaredValues.openSet(DECLARED, WORDS).orElseThrow();
        assertEquals(Optional.empty(), DeclaredValues.notAnElement(words, "HELLO", StringBuilder.class));
        assertEquals(Optional.of("COUNT cannot join Words: it is an Integer, and every constant there is a"
                        + " CharSequence."),
                DeclaredValues.notAnElement(words, "COUNT", Integer.class));
    }

    @Test
    void aNewConstantIsDeclaredAsTheSetsTypeNotItsValuesClass() {
        // Goal.of(…) returns a Goal: a field typed Goal.Of, the value's class, did not compile (2026-11-29).
        Optional<ManagedOpenSet<?>> words = DeclaredValues.openSet(DECLARED, WORDS);
        assertEquals(CharSequence.class, DeclaredValues.fieldType(words, StringBuilder.class));
        assertEquals(Integer.class, DeclaredValues.fieldType(Optional.empty(), Integer.class),
                "a set no plugin declares keeps the value's class");
    }

    @Test
    void aNewFieldOfASetOfClassesKeepsItsValuesClass() {
        // Screens.HOME.ore = Button.of(…) is a Button that Do.press takes; typed ScreenPart it did not compile, and an
        // action, a Do, is no ScreenPart at all (2026-11-29).
        Optional<ManagedOpenSet<?>> screens = Optional.of((ManagedOpenSet<?>) ManagedValue
                .openSet(TestValue.Id.SCREENS).ofClasses(TestScreen.class)
                .fields(Object.class, TestScreen::field).setup(TestScreen::setup).referredToAs(TestScreen::named)
                .in(TestValue.Holder.SCREENS).because("Mine."));
        assertEquals(TestScreen.Field.class, DeclaredValues.fieldType(screens, TestScreen.Field.class));
    }

    @Test
    void aSetNoPluginDeclaresIsNotCheckedHere() {
        assertEquals(Optional.empty(), DeclaredValues.notAnElement(DECLARED, ManagedValue.idOf(TestValue.Id.WORDS_TOO), "X",
                3));
        assertEquals(Optional.empty(), DeclaredValues.notAnElement(DECLARED, "nobody", "X", 3));
    }
}
