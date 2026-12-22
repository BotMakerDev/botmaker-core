// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.server;

import com.botmaker.core.event.CoreEvent;
import com.botmaker.core.pilot.PilotRuns;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A phone sees and answers what every open bot's run asks, though each run numbers its questions from 1. */
class OpenAsksTest {

    private final Held farmer = new Held();
    private final Held fisher = new Held();
    private final OpenAsks asks = new OpenAsks(() -> List.of(new OpenAsks.Bot(Path.of("/farmer"), farmer, true),
            new OpenAsks.Bot(Path.of("/fisher"), fisher, false)));

    @Test
    void twoRunsFirstQuestionsAreToldApartAndEachAnswerReachesItsOwn() {
        farmer.open.add(ask(1, "run-a"));
        fisher.open.add(ask(1, "run-b"));
        List<CoreEvent.InputAsked> open = asks.open();

        assertEquals(List.of("run-a", "run-b"), open.stream().map(CoreEvent.InputAsked::runId).toList());
        assertNotEquals(open.get(0).id(), open.get(1).id());
        assertEquals(Optional.empty(), asks.answer(open.get(1).id(), "64"));
        assertEquals(List.of(), farmer.answered);
        assertEquals(List.of("1=64"), fisher.answered);
    }

    @Test
    void aQuestionKeepsItsNumberWhileItIsOpenAndTheNextRunsIsAnother() {
        farmer.open.add(ask(1, "run-a"));
        long first = asks.open().getFirst().id();
        assertEquals(first, asks.open().getFirst().id());

        farmer.open.set(0, ask(1, "run-c"));
        assertNotEquals(first, asks.open().getFirst().id(), "the next run's first question is a new one");
        assertTrue(asks.answer(first, "late").isPresent());
        assertEquals(List.of(), farmer.answered);
    }

    @Test
    void aQuestionOfNoListedRunIsTheServedBotsOnly() {
        farmer.open.add(ask(1, ""));
        fisher.open.add(ask(1, ""));
        assertEquals(1, asks.open().size());
    }

    private static CoreEvent.InputAsked ask(long id, String run) {
        return new CoreEvent.InputAsked(id, "text", "Which number?", List.of(), 3, run, "", null);
    }

    private static final class Held implements PilotRuns.Asks {
        private final List<CoreEvent.InputAsked> open = new ArrayList<>();
        private final List<String> answered = new ArrayList<>();

        @Override
        public List<CoreEvent.InputAsked> open() {
            return open;
        }

        @Override
        public Optional<String> answer(long id, String value) {
            answered.add(id + "=" + value);
            return Optional.empty();
        }
    }
}
