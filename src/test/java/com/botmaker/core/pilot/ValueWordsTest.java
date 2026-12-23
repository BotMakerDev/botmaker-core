// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.pilot;

import com.botmaker.java.grammar.SourceParser;
import com.botmaker.java.parse.JavaLevel;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** What a phone's list says of a value no line of text gives. */
class ValueWordsTest {

    @Test
    void aValueOfAFewWordsIsSaid() {
        Map<String, String> said = new LinkedHashMap<>();
        said.put("TwoStepWay.TAP_YES", "Tap yes");
        said.put("com.me.TwoStepWay.TAP_YES", "Tap yes");
        said.put("TAP_YES", "Tap yes");
        said.put("Stop.B2", "B2");
        said.put("ZoneId.of(\"Europe/Warsaw\")", "Europe/Warsaw");
        said.put("new Route(\"north\")", "north");
        said.put("List.of(TwoStepWay.TAP_YES, TwoStepWay.ENTER_CODE)", "Tap yes, Enter code");
        said.put("java.util.List.of(ZoneId.of(\"Europe/Paris\"))", "Europe/Paris");
        said.put("Set.of(\"north\", \"south\")", "north, south");
        said.put("List.of(1, -2, 2.5, 3_000L)", "1, -2, 2.5, 3000");
        said.put("List.of(true, false)", "Yes, No");
        said.put("List.of()", "None");
        said.forEach((java, words) -> assertEquals(Optional.of(words), words(java), java));
    }

    /** Half of a value would be read as the whole of it. */
    @Test
    void anyOtherIsNot() {
        for (String java : List.of("Duration.ofMinutes(5)", "LocalTime.of(18, 30)", "places()",
                "Place.of(\"kept\", 1)", "null", "0x10", "ZoneId.of(\"\")", "ZoneId.of(\"  \")",
                "List.of(Stop.MINE, places())", "Route.of(\"a\").then(\"b\")", "home().of(\"a\")", "Map.of()",
                "Farm.home", "\"a\" + \"b\"")) {
            assertEquals(Optional.empty(), words(java), java);
        }
        assertEquals(Optional.empty(), ValueWords.of(null));
    }

    private static Optional<String> words(String java) {
        return ValueWords.of(SourceParser.expression(JavaLevel.LATEST, java));
    }
}
