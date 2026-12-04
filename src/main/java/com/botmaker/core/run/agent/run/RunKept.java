// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run.agent.run;

import com.botmaker.bot.Coordinate;
import com.botmaker.bot.params.ParamKey;
import com.botmaker.bot.params.ParamsMemory;
import com.botmaker.shared.ipc.TelemetryClient;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.lang.reflect.Method;
import java.util.List;
import java.util.Optional;

/**
 * A run's change of a parameter, told to the core so the next runs start with it (spec
 * {@code 2026-12-04-params-variants-design.md} § During a run, § Facts): each set or forget of a parameter that
 * changes during the run, a fact's too, goes as a {@link #KIND} ask carrying a {@link Change}, its Java spelled by the
 * run's {@code ValueSpeller}, empty for a forget. The run does not wait for the answer. A parameter with no key (no
 * mark, or an owner the run cannot read) lasts the run.
 */
public final class RunKept implements ParamsMemory.Kept {

    /** The ask kind a change goes as on the run's channel. */
    public static final String KIND = "kept";

    private static final ObjectMapper JSON = new ObjectMapper();

    private final TelemetryClient client;

    /**
     * One change, by its parameter's key. Its components are the JSON's fields, text only there: {@link #key} is what
     * code reads.
     *
     * @param groupId    the groupId of the key's owner
     * @param artifactId the artifactId of the key's owner
     * @param id         the key's id
     * @param java       the value as a Java expression; empty for a forget
     * @param atMillis   when the run made it, epoch milliseconds: a fact's read time
     */
    public record Change(String groupId, String artifactId, String id, String java, long atMillis) {

        public Change {
            new ParamKey(Coordinate.of(groupId, artifactId), id);
            java = java == null ? "" : java;
        }

        /** {@code key} changed to {@code java} at {@code atMillis}. */
        public static Change of(ParamKey key, String java, long atMillis) {
            return new Change(key.owner().groupId(), key.owner().artifactId(), key.id(), java, atMillis);
        }

        /** The parameter changed. */
        public ParamKey key() {
            return new ParamKey(Coordinate.of(groupId, artifactId), id);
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
        Optional<ParamKey> key = keyOf(parameter);
        if (key.isEmpty()) return;
        RunCalls.written(value).ifPresentOrElse(
                java -> tell(parameter, Change.of(key.get(), java, atMillis)),
                () -> System.err.println("[BotMaker] " + parameter.getName()
                        + " is kept for this run only: no plugin of this bot writes it"));
    }

    @Override
    public void forgot(Method parameter) {
        keyOf(parameter).ifPresent(key -> tell(parameter, Change.of(key, "", System.currentTimeMillis())));
    }

    private static Optional<ParamKey> keyOf(Method parameter) {
        Optional<ParamKey> key = ParamKey.of(parameter);
        if (key.isEmpty()) {
            System.err.println("[BotMaker] " + parameter.getName()
                    + " is kept for this run only: it has no id (no mark, or its mark's owner is unknown"
                    + " to this run); mark it in the Parameters window");
        }
        return key;
    }

    private void tell(Method parameter, Change change) {
        try {
            client.ask(KIND, change.json(), List.of(), -1);
        } catch (RuntimeException lost) {
            System.err.println("[BotMaker] " + parameter.getName() + " could not be kept for the next runs: "
                    + lost.getMessage());
        }
    }
}
