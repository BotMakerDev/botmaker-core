// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run.agent.run;

import com.botmaker.bot.calls.CallResult;
import org.junit.jupiter.api.Test;

import java.time.DayOfWeek;
import java.time.Duration;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** What a run's call carries (plan {@code 2026-11-29-bot-calls-local.md} phase 7). */
class RunCallsTest {

    @Test
    void anAskCarriesItsWithAndQualifiedGroups() throws Exception {
        var method = RunCallsTest.class.getDeclaredMethod("onlyWhatBothBotsLoadCrosses");
        String key = CallAsk.key(method);
        assertEquals(RunCallsTest.class.getName() + "#onlyWhatBothBotsLoadCrosses", key);
        CallAsk ask = new CallAsk("g:a", List.of(key), List.of(CallAsk.Value.of(method, "x").orElseThrow()));

        CallAsk read = CallAsk.read(ask.json());
        assertEquals(ask, read);
        assertEquals(RunCallsTest.class.getName(), read.values().getFirst().group());
    }

    @Test
    void onlyWhatBothBotsLoadCrosses() throws NoSuchMethodException {
        var method = RunCallsTest.class.getDeclaredMethod("onlyWhatBothBotsLoadCrosses");
        assertEquals("PT2M", CallAsk.Value.of(method, Duration.ofMinutes(2)).orElseThrow().value());
        assertEquals("java.time.DayOfWeek#MONDAY", CallAsk.Value.of(method, DayOfWeek.MONDAY).orElseThrow().value());
        assertEquals("long", CallAsk.Value.of(method, 5L).orElseThrow().type());
        assertEquals(Optional.empty(), CallAsk.Value.of(method, Double.NaN));
        assertEquals(Optional.empty(), CallAsk.Value.of(method, new Object()));
        assertEquals(Optional.empty(), CallAsk.Value.of(method, List.of("a")));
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
