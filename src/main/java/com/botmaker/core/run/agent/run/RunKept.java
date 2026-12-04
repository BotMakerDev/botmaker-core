// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run.agent.run;

import com.botmaker.bot.params.ParamsMemory;
import com.botmaker.shared.ipc.TelemetryClient;

import java.lang.reflect.Method;
import java.util.List;

/**
 * A run's change of a parameter, told to the core so the next runs start with it (spec
 * {@code 2026-12-04-params-variants-design.md} § During a run): each set or forget of a parameter that changes during
 * the run goes as a {@link #KIND} ask carrying a {@link CallAsk.Value}, its Java spelled by the run's
 * {@code ValueSpeller}, empty for a forget. The run does not wait for the answer.
 */
public final class RunKept implements ParamsMemory.Kept {

    /** The ask kind a change goes as on the run's channel. */
    public static final String KIND = "kept";

    private final TelemetryClient client;

    private RunKept(TelemetryClient client) {
        this.client = client;
    }

    /** Tells the core this run's changes over {@code client}; a bot with an older bot-api keeps none. */
    static void serve(TelemetryClient client) {
        try {
            ParamsMemory.keepWith(new RunKept(client));
        } catch (LinkageError older) {
            // A bot-api with no Kept: a change lasts the run.
        }
    }

    @Override
    public void set(Method parameter, Object value) {
        RunCalls.written(value).ifPresentOrElse(
                java -> tell(new CallAsk.Value(parameter.getDeclaringClass().getName(), parameter.getName(), java)),
                () -> System.err.println("[BotMaker] " + parameter.getName()
                        + " is kept for this run only: no plugin of this bot writes it"));
    }

    @Override
    public void forgot(Method parameter) {
        tell(new CallAsk.Value(parameter.getDeclaringClass().getName(), parameter.getName(), ""));
    }

    private void tell(CallAsk.Value value) {
        try {
            client.ask(KIND, value.json(), List.of(), -1);
        } catch (RuntimeException lost) {
            System.err.println("[BotMaker] " + value.method() + " could not be kept for the next runs: "
                    + lost.getMessage());
        }
    }
}
