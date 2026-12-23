// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.pilot;

import com.botmaker.core.pilot.PhoneParameter.Control;
import com.botmaker.java.grammar.JavaValue;
import com.botmaker.java.grammar.SourceParser;
import com.botmaker.java.grammar.TypeShape;
import com.botmaker.java.parse.JavaLevel;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What a phone types for a parameter becomes a value of the parameter's own type, or nothing. */
class PhoneParameterTest {

    @Test
    void whatIsTypedIsWrittenAsTheTypeReadsIt() {
        assertEquals("5", typed("int", "5"));
        assertEquals("5L", typed("long", "5"));
        assertEquals("-3", typed("int", "-3"));
        assertEquals("2.5", typed("double", "2,5"));
        assertEquals("4.0", typed("double", "4"));
        assertEquals("true", typed("boolean", "yes"));
        assertEquals("\"5\"", typed("java.lang.String", "5"), "a text stays a text");
        assertEquals("\"\"", typed("java.lang.String", ""), "an empty text is one");
    }

    @Test
    void aTextNeverBecomesCode() {
        assertEquals("\"\\\" + System.exit(0) + \\\"\"", typed("java.lang.String", "\" + System.exit(0) + \""));
        assertEquals("", typed("int", "System.exit(0)"));
    }

    @Test
    void whatIsNotAValueOfTheTypeIsRefused() {
        assertEquals("", typed("int", "many"));
        assertEquals("", typed("int", "3000000000"));
        assertEquals("", typed("int", ""));
        assertEquals("", typed("boolean", "perhaps"));
    }

    @Test
    void aChoiceTakesOnlyItsOwnConstants() {
        TypeShape pace = new TypeShape.OfEnum("com.me.Pace", new TreeSet<>(List.of("FAST", "SLOW")));
        JavaValue slow = PhoneParameter.value(pace, "SLOW").orElseThrow();
        assertEquals("Pace.SLOW", slow.source());
        assertEquals(List.of("com.me.Pace"), slow.imports().stream().map(Object::toString).toList());
        assertEquals(Optional.empty(), PhoneParameter.value(pace, "WARP"));
    }

    @Test
    void aSecretAndATypeWithItsOwnEditorAreNotTyped() {
        assertEquals("", typed("com.botmaker.bot.secrets.Secret", "hunter2"));
        assertEquals("", typed("com.example.Area", "1"));
        assertEquals(Optional.empty(), PhoneParameter.value(null, "1"), "a type that did not load");
    }

    @Test
    void aTextIsKeptAsTyped() {
        assertEquals("\", \"", typed("java.lang.String", ", "));
        assertEquals("\"   \"", typed("java.lang.String", "   "));
    }

    @Test
    void aValueWithASecretAnywhereInItIsNotShown() {
        TypeShape secret = new TypeShape.Named("com.botmaker.bot.secrets.Secret");
        TypeShape text = new TypeShape.Named("java.lang.String");
        TypeShape list = new TypeShape.Named("java.util.List");
        TypeShape login = new TypeShape.OfCall("com.me.Login", "of", List.of(new TypeShape.Part("key", secret)));
        assertTrue(tellable(new TypeShape.Generic(list, List.of(text)), "List.of(\"north\")"));
        assertFalse(tellable(new TypeShape.Generic(list, List.of(secret)), "keys()"));
        assertFalse(tellable(new TypeShape.ArrayOf(login), "logins()"));
        assertFalse(tellable(new TypeShape.Named("com.me.Login"), "new Login(Secret.of(\"bank\"))"),
                "a type nothing declares says no parts: its value does");
        assertFalse(tellable(null, "Secret.of(\"bank\")"), "a type that did not load");
    }

    @Test
    void whatNoLineOfTextSaysIsPickedWhereThisPcCanShowItsEditor() {
        TypeShape text = new TypeShape.Named("java.lang.String");
        TypeShape secret = new TypeShape.Named("com.botmaker.bot.secrets.Secret");
        TypeShape list = new TypeShape.Named("java.util.List");
        TypeShape names = new TypeShape.Generic(list, List.of(text));
        assertEquals(Control.PICKER, control(names, "List.of(\"north\")", true));
        assertEquals(Control.PC_ONLY, control(names, "List.of(\"north\")", false));
        for (boolean pickers : List.of(true, false)) {
            assertEquals(Control.PC_ONLY, control(new TypeShape.Generic(list, List.of(secret)), "keys()", pickers));
            assertEquals(Control.PC_ONLY, control(null, "Secret.of(\"bank\")", pickers));
            assertEquals(Control.SECRET, control(secret, "Secret.of(\"bank\")", pickers));
            assertEquals(Control.WHOLE, control(new TypeShape.Named("int"), "3", pickers));
        }
    }

    private static Control control(TypeShape shape, String java, boolean pickers) {
        return PhoneParameter.control(shape, SourceParser.expression(JavaLevel.LATEST, java), pickers);
    }

    private static boolean tellable(TypeShape shape, String java) {
        return PhoneParameter.tellable(shape, SourceParser.expression(JavaLevel.LATEST, java));
    }

    /** The Java {@code text} gives a parameter of {@code type}; empty when refused. */
    private static String typed(String type, String text) {
        return PhoneParameter.value(new TypeShape.Named(type), text).map(JavaValue::source).orElse("");
    }
}
