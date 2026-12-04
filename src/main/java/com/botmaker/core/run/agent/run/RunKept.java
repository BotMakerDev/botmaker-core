// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run.agent.run;

import com.botmaker.bot.params.ParamsMemory;
import com.botmaker.shared.ipc.TelemetryClient;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.lang.reflect.Method;
import java.util.List;
import java.util.Objects;

/**
 * A run's change of a parameter, told to the core so the next runs start with it (spec
 * {@code 2026-12-04-params-variants-design.md} § During a run, § Facts): each set or forget of a parameter that
 * changes during the run, a fact's too, goes as a {@link #KIND} ask carrying a {@link Change}, its Java spelled by the
 * run's {@code ValueSpeller}, empty for a forget. The run does not wait for the answer.
 */
public final class RunKept implements ParamsMemory.Kept {

    /** The ask kind a change goes as on the run's channel. */
    public static final String KIND = "kept";

    private static final ObjectMapper JSON = new ObjectMapper();

    private final TelemetryClient client;

    /**
     * One change, by its group's binary name and its method.
     *
     * @param java     the value as a Java expression; empty for a forget
     * @param atMillis when the run made it, epoch milliseconds: a fact's read time
     */
    public record Change(String group, String method, String java, long atMillis) {

        public Change {
            Objects.requireNonNull(group, "group");
            Objects.requireNonNull(method, "method");
            java = java == null ? "" : java;
        }

        /** This change as the prompt of a {@link #KIND} ask. */
        public String json() {
            try {
                return JSON.writeValueAsString(this);
            } catch (JsonProcessingException e) {
                throw new IllegalStateException(e);
            }
        }

        /** The change {@code json} carries. */
        public static Change read(String json) throws JsonProcessingException {
            return JSON.readValue(json, Change.class);
        }
    }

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
    public void set(Method parameter, Object value, long atMillis) {
        RunCalls.written(value).ifPresentOrElse(
                java -> tell(new Change(parameter.getDeclaringClass().getName(), parameter.getName(), java, atMillis)),
                () -> System.err.println("[BotMaker] " + parameter.getName()
                        + " is kept for this run only: no plugin of this bot writes it"));
    }

    @Override
    public void forgot(Method parameter) {
        tell(new Change(parameter.getDeclaringClass().getName(), parameter.getName(), "",
                System.currentTimeMillis()));
    }

    private void tell(Change change) {
        try {
            client.ask(KIND, change.json(), List.of(), -1);
        } catch (RuntimeException lost) {
            System.err.println("[BotMaker] " + change.method() + " could not be kept for the next runs: "
                    + lost.getMessage());
        }
    }
}
