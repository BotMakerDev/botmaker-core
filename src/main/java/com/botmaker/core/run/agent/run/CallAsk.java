// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run.agent.run;

import com.botmaker.bot.calls.CallResult;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Objects;

/**
 * A call of another bot as the caller's run asks the host for it (spec {@code 2026-11-29-bot-contract-design.md}
 * §5.5): the bot, the called bot's parameters the call sets, and each value of the caller's own parameters this run
 * set, which a plugin parameter that follows its caller takes (spec {@code 2026-12-03-called-bot-takes-design.md}).
 * Every value is Java as the caller's grammar wrote it; the call knows no types. It crosses as the prompt of a
 * {@code call} ask, and its answer is a {@link Answer}.
 *
 * @param bot    the called bot, {@code groupId:artifactId}
 * @param values what this run set (or forgot) of the caller's own parameters
 * @param sets   the called bot's parameters the call sets ({@code Call.set}), each by its group's qualified name and
 *               its method
 */
public record CallAsk(String bot, List<Value> values, List<Value> sets) {

    /** The ask kind a call goes as on the run's channel. */
    public static final String KIND = "call";

    private static final ObjectMapper JSON = new ObjectMapper();

    public CallAsk {
        Objects.requireNonNull(bot, "bot");
        values = values == null ? List.of() : List.copyOf(values);
        sets = sets == null ? List.of() : List.copyOf(sets);
    }

    /** A call that sets nothing of the called bot. */
    public CallAsk(String bot, List<Value> values) {
        this(bot, values, List.of());
    }

    /**
     * One value a caller set, by its group's qualified name ({@code pkg.Group}) and its method.
     *
     * @param java the value as a Java expression; empty for a parameter the caller forgot, back at its starting value
     */
    public record Value(String group, String method, String java) {

        public Value {
            Objects.requireNonNull(group, "group");
            Objects.requireNonNull(method, "method");
            java = java == null ? "" : java;
        }

        /**
         * {@code java} for the parameter {@code key} ({@code pkg.Group#method}).
         *
         * @throws IllegalArgumentException for a key that is not {@code pkg.Group#method}
         */
        /** This value as the prompt of a {@link RunKept#KIND} ask. */
        public String json() {
            return write(this);
        }

        /** The value {@code json} carries. */
        public static Value read(String json) throws JsonProcessingException {
            return JSON.readValue(json, Value.class);
        }

        public static Value of(String key, String java) {
            int hash = key.indexOf('#');
            if (hash <= 0 || hash == key.length() - 1) {
                throw new IllegalArgumentException("a parameter's key is pkg.Group#method, not " + key);
            }
            return new Value(key.substring(0, hash), key.substring(hash + 1), java);
        }
    }

    /**
     * How a call ended, the ask's answer.
     *
     * @param ending {@code done}, {@code failed} or {@code stopped}
     * @param why    a failure's words; empty otherwise
     */
    public record Answer(String ending, String why) {

        public Answer {
            Objects.requireNonNull(ending, "ending");
            why = why == null ? "" : why;
        }

        public static Answer of(CallResult result) {
            return switch (result) {
                case CallResult.Done ignored -> new Answer("done", "");
                case CallResult.Failed failed -> new Answer("failed", failed.why());
                case CallResult.Stopped ignored -> new Answer("stopped", "");
            };
        }

        /** The result it says; one this build cannot read is a failure saying so. */
        public CallResult result() {
            return switch (ending) {
                case "done" -> new CallResult.Done();
                case "stopped" -> new CallResult.Stopped();
                case "failed" -> new CallResult.Failed(why);
                default -> new CallResult.Failed("the host answered the call with " + ending);
            };
        }

        public String json() {
            return write(this);
        }

        public static Answer read(String json) {
            try {
                return JSON.readValue(json, Answer.class);
            } catch (JsonProcessingException e) {
                return new Answer("failed", "the host's answer could not be read: " + e.getOriginalMessage());
            }
        }
    }

    public String json() {
        return write(this);
    }

    /** The ask {@code json} carries. */
    public static CallAsk read(String json) throws JsonProcessingException {
        return JSON.readValue(json, CallAsk.class);
    }

    private static String write(Object value) {
        try {
            return JSON.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }
}
