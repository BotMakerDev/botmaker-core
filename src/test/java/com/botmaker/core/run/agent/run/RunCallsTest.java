// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run.agent.run;

import com.botmaker.bot.calls.CallResult;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** What a run's call carries (plan {@code 2026-11-29-bot-calls-local.md} phase 7). */
class RunCallsTest {

    @Test
    void anAskCarriesItsValuesAsJavaWithQualifiedGroups() throws Exception {
        CallAsk ask = new CallAsk("g:a", List.of(CallAsk.Value.of("a.b.Group#x", "5L")));

        CallAsk read = CallAsk.read(ask.json());
        assertEquals(ask, read);
        assertEquals("a.b.Group", read.values().getFirst().group());
        assertThrows(IllegalArgumentException.class, () -> CallAsk.Value.of("x", "5L"));
    }

    @Test
    void anAnswerSaysEachEnding() {
        for (CallResult result : List.of(new CallResult.Done(), new CallResult.Stopped(),
                new CallResult.Failed("no account"))) {
            assertEquals(result, CallAsk.Answer.read(CallAsk.Answer.of(result).json()).result());
        }
        assertEquals(new CallResult.Failed("the host answered the call with later"),
                new CallAsk.Answer("later", "").result());
    }
}
