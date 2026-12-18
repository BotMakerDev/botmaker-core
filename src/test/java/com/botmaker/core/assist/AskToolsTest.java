// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.assist;

import com.botmaker.core.event.CoreEvent;
import com.botmaker.core.run.AskAnswers;
import com.botmaker.core.run.RunEntries;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** run_state lists what a run asks and answer answers it by id (plan ask-once-choices, phase 2). */
class AskToolsTest {

    private static CoreEvent.InputAsked ask(long id, String kind, String prompt, List<String> choices, String type,
                                            String start) {
        return new CoreEvent.InputAsked(id, kind, prompt, choices, -1, "", "", null, type, start);
    }

    private static final CoreEvent.InputAsked LEVEL = ask(1, "one", "Level?", List.of("Easy", "Hard"), "", "");
    private static final CoreEvent.InputAsked DEVICES = ask(2, "ordered", "Which devices first?",
            List.of("Pixel 8", "Galaxy Tab", "Emulator"), "", "");
    private static final CoreEvent.InputAsked ROUNDS = ask(3, "value", "Rounds?", List.of(), "int", "3");
    private static final CoreEvent.InputAsked PAUSE = ask(4, "value", "Pause?", List.of(), "java.time.Duration", "");
    private static final CoreEvent.InputAsked CODE = ask(5, "value", "Code?", List.of(),
            "com.botmaker.bot.secrets.Secret", "");
    private static final CoreEvent.InputAsked OLD = ask(6, "text", "Name?", List.of(), "", "");

    /** A run asking each kind; an answer is sent as the core sends it, the first one wins. */
    private static final class Asking implements BotRuns {
        final Map<Long, CoreEvent.InputAsked> open = new LinkedHashMap<>();
        final Map<Long, String> sent = new LinkedHashMap<>();

        Asking(CoreEvent.InputAsked... asks) {
            for (CoreEvent.InputAsked ask : asks) open.put(ask.id(), ask);
        }

        @Override
        public List<CoreEvent.InputAsked> asks() {
            return List.copyOf(open.values());
        }

        @Override
        public Optional<String> answer(long id, String value) {
            CoreEvent.InputAsked ask = open.remove(id);
            if (ask == null) return Optional.of("Answered elsewhere already.");
            sent.put(id, AskAnswers.wire(ask, value).orElseThrow());
            return Optional.empty();
        }

        @Override
        public String runBot(List<String> pins) {
            return "";
        }

        @Override
        public String runEntry(RunEntries.Declared entry, String arguments, List<String> pins) {
            return "";
        }

        @Override
        public String stop() {
            return "";
        }
    }

    private static AskTools.Answer picks(long id, String... labels) {
        return new AskTools.Answer(id, List.of(labels), null);
    }

    private static AskTools.Answer value(long id, String value) {
        return new AskTools.Answer(id, null, value);
    }

    @Test
    void runStateListsEachQuestionWithItsKindLabelsAndType() {
        Asking run = new Asking(LEVEL, DEVICES, ROUNDS, CODE);
        String state = RunTools.state(run, new RunLog(Clock.systemUTC(), () -> true), null);
        assertTrue(state.contains("It asks 4 questions:"), state);
        assertTrue(state.contains("ask 1, one: \"Level?\", choices \"Easy\", \"Hard\""), state);
        assertTrue(state.contains("ask 2, ordered: \"Which devices first?\", choices \"Pixel 8\", \"Galaxy Tab\", "
                + "\"Emulator\""), state);
        assertTrue(state.contains("ask 3, value: \"Rounds?\", type int, starting at 3"), state);
        assertTrue(state.contains("(a secret: answered only on the PC that asks)"), state);
        assertFalse(RunTools.state(new Asking(), new RunLog(Clock.systemUTC(), () -> true), null).contains("asks"));
    }

    @Test
    void eachKindIsAnsweredByIdAndSentAsTheRunReadsIt() {
        Asking run = new Asking(LEVEL, DEVICES, ROUNDS, PAUSE, OLD);
        assertEquals("Answered \"Level?\".", AskTools.answered(run, picks(1, "Hard")));
        AskTools.answered(run, picks(2, "Emulator", "Pixel 8"));
        AskTools.answered(run, value(3, "12"));
        AskTools.answered(run, value(4, "java.time.Duration.ofMinutes(5)"));
        AskTools.answered(run, value(6, "Bo"));
        assertEquals(Map.of(1L, "1", 2L, "2,0", 3L, "12", 4L, "java.time.Duration.ofMinutes(5)", 6L, "Bo"), run.sent);
    }

    @Test
    void anAnswerThatDoesNotFitIsRefusedAndTheQuestionStaysOpen() {
        Asking run = new Asking(LEVEL, DEVICES, ROUNDS);
        assertThrows(IllegalArgumentException.class, () -> AskTools.answered(run, picks(1, "Easy", "Hard")));
        assertThrows(IllegalArgumentException.class, () -> AskTools.answered(run, picks(1, "Medium")));
        assertThrows(IllegalArgumentException.class, () -> AskTools.answered(run, picks(2, "Pixel 8", "Pixel 8")));
        assertThrows(IllegalArgumentException.class, () -> AskTools.answered(run, value(3, "twelve")));
        assertThrows(IllegalArgumentException.class, () -> AskTools.answered(run, value(3, null)));
        assertEquals(3, run.asks().size());
        assertTrue(run.sent.isEmpty());
    }

    @Test
    void aSecretIsNeverAnsweredByTool() {
        Asking run = new Asking(CODE);
        IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                () -> AskTools.answered(run, value(5, "123456")));
        assertTrue(refused.getMessage().contains("never answered by tool"), refused.getMessage());
        assertEquals(1, run.asks().size());
    }

    @Test
    void theFirstAnswerWinsAndALaterOneIsRefused() {
        Asking run = new Asking(LEVEL);
        AskTools.answered(run, picks(1, "Easy"));
        IllegalArgumentException later = assertThrows(IllegalArgumentException.class,
                () -> AskTools.answered(run, picks(1, "Hard")));
        assertTrue(later.getMessage().contains("not asked now"), later.getMessage());
        assertEquals(Map.of(1L, "0"), run.sent);
    }
}
