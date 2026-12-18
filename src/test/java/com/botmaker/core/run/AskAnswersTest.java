// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run;

import com.botmaker.core.event.CoreEvent;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;

class AskAnswersTest {

    private static CoreEvent.InputAsked ask(String kind, List<String> choices, String type) {
        return new CoreEvent.InputAsked(1, kind, "Which?", choices, -1, "", "", null, type, "");
    }

    @Test
    void aChoiceIsAnsweredByItsLabelAndSentAsItsPosition() {
        CoreEvent.InputAsked one = ask("one", List.of("1", "0"), "");
        assertEquals(Optional.of("1"), AskAnswers.wire(one, "0"));
        assertEquals(Optional.of("0"), AskAnswers.wire(ask("ordered", List.of("Pixel", "Emulator"), ""), "Pixel"));
        assertEquals(Optional.empty(), AskAnswers.wire(one, "Tablet"));
        assertEquals(Optional.of("choice"), AskAnswers.drawnAs(one));
    }

    @Test
    void anOrderedChoiceRanksSeveralLabelsEachOnce() {
        CoreEvent.InputAsked ordered = ask("ordered", List.of("Pixel", "Tablet", "Emulator"), "");
        assertEquals(Optional.of("2,0"), AskAnswers.wire(ordered, AskAnswers.picked(List.of("Emulator", "Pixel"))));
        assertEquals(Optional.empty(), AskAnswers.wire(ordered, AskAnswers.picked(List.of("Pixel", "Pixel"))));
        assertEquals(Optional.empty(), AskAnswers.wire(ordered, AskAnswers.picked(List.of("Pixel", "Phone"))));
        CoreEvent.InputAsked one = ask("one", List.of("Pixel", "Tablet"), "");
        assertEquals(Optional.empty(), AskAnswers.wire(one, AskAnswers.picked(List.of("Pixel", "Tablet"))));
    }

    @Test
    void aPlainValueIsTypedAndSentAsItsJava() {
        assertEquals(Optional.of("\"Bo\""), AskAnswers.wire(ask("value", List.of(), "java.lang.String"), "Bo"));
        assertEquals(Optional.of("true"), AskAnswers.wire(ask("value", List.of(), "boolean"), "yes"));
        assertEquals(Optional.empty(), AskAnswers.wire(ask("value", List.of(), "int"), "twelve"));
        assertEquals(Optional.of("whole"), AskAnswers.drawnAs(ask("value", List.of(), "java.lang.Long")));
    }

    @Test
    void aValueNoLineAnswersIsDrawnByNoClientButSentAsGiven() {
        CoreEvent.InputAsked duration = ask("value", List.of(), "java.time.Duration");
        assertEquals(Optional.empty(), AskAnswers.drawnAs(duration));
        assertEquals(Optional.of("java.time.Duration.ofSeconds(5)"),
                AskAnswers.wire(duration, "java.time.Duration.ofSeconds(5)"));
    }

    @Test
    void anOlderKindGoesAsGiven() {
        CoreEvent.InputAsked choice = ask("choice", List.of("farm", "fight"), "");
        assertEquals(Optional.of("anything"), AskAnswers.wire(choice, "anything"));
        assertEquals(Optional.of("choice"), AskAnswers.drawnAs(choice));
    }
}
