// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run.agent.run;

import com.botmaker.bot.Coordinate;
import com.botmaker.bot.calls.CallResult;
import com.botmaker.bot.calls.CalledBot;
import com.botmaker.bot.params.ParamKey;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What a run's call carries (plan {@code 2026-11-29-bot-calls-local.md} phase 7). */
class RunCallsTest {

    private static final CalledBot BOT = CalledBot.of(Coordinate.of("g", "a"), "1.0");
    private static final ParamKey TRIES = new ParamKey(Coordinate.of("g", "a"), "TRIES");

    @Test
    void anAskCarriesItsSetsAsJavaByKey() throws Exception {
        CallAsk ask = CallAsk.of(BOT, List.of(CallAsk.Value.of(TRIES, "5L")));

        CallAsk read = CallAsk.read(ask.json());
        assertEquals(ask, read);
        assertEquals(BOT, read.called());
        assertEquals(TRIES, read.sets().getFirst().key());
    }

    @Test
    void anAskWithABrokenKeyIsNotRead() {
        String json = CallAsk.of(BOT, List.of(CallAsk.Value.of(TRIES, "5L"))).json().replace("\"TRIES\"", "\" \"");
        assertThrows(Exception.class, () -> CallAsk.read(json));
    }

    @Test
    void anAnswerSaysEachEnding() {
        for (CallResult result : List.of(new CallResult.Done(), new CallResult.Stopped(),
                new CallResult.Failed("no account"))) {
            assertEquals(result, CallAsk.Answer.read(CallAsk.Answer.of(result).json()).result());
        }
        CallResult unknown = CallAsk.Answer.read("{\"ending\":\"LATER\",\"why\":\"\"}").result();
        assertTrue(unknown instanceof CallResult.Failed failed && failed.why().startsWith("the host's answer"),
                unknown.toString());
    }
}
