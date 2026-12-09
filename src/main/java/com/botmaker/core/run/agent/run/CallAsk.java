// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run.agent.run;

import com.botmaker.bot.Coordinate;
import com.botmaker.bot.calls.CallResult;
import com.botmaker.bot.calls.CalledBot;
import com.botmaker.bot.params.ParamKey;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Objects;

/**
 * A call of another bot as the caller's run asks the host for it (spec {@code 2026-11-29-bot-contract-design.md}
 * §5.5): the bot and the called bot's parameters the call sets, each Java as the caller's grammar wrote it; the call
 * knows no types. The core compiles the sets into the called bot's variant (spec
 * {@code 2026-12-04-params-variants-design.md} § Calls and the tree). It crosses as the prompt of a {@code call} ask,
 * and its answer is a {@link Answer}.
 *
 * <p>Its components are the JSON's fields, text only there: {@link #called} and {@link Value#key} are what code reads.
 *
 * @param groupId    the called bot's groupId
 * @param artifactId the called bot's artifactId
 * @param version    the called copy's version, as the caller's pom pins it
 * @param sets       the called bot's parameters the call sets ({@code Call.set}), each by its key
 */
public record CallAsk(String groupId, String artifactId, String version, List<Value> sets) {

    /** The ask kind a call goes as on the run's channel. */
    public static final String KIND = "call";

    private static final ObjectMapper JSON = new ObjectMapper();

    public CallAsk {
        CalledBot.of(Coordinate.of(groupId, artifactId), version);
        sets = sets == null ? List.of() : List.copyOf(sets);
    }

    /** The call of {@code bot}, setting {@code sets}. */
    public static CallAsk of(CalledBot bot, List<Value> sets) {
        return new CallAsk(bot.groupId(), bot.artifactId(), bot.version(), sets);
    }

    /** The copy called. */
    public CalledBot called() {
        return CalledBot.of(Coordinate.of(groupId, artifactId), version);
    }

    /**
     * One value a call sets, by its parameter's key, Java as the caller's grammar wrote it.
     *
     * @param groupId    the groupId of the key's owner
     * @param artifactId the artifactId of the key's owner
     * @param id         the key's id
     * @param java       the value as a Java expression
     */
    public record Value(String groupId, String artifactId, String id, String java) {

        public Value {
            new ParamKey(Coordinate.of(groupId, artifactId), id);
            java = java == null ? "" : java;
        }

        /** {@code java} for the parameter {@code key}. */
        public static Value of(ParamKey key, String java) {
            return new Value(key.owner().groupId(), key.owner().artifactId(), key.id(), java);
        }

        /** The parameter it sets. */
        public ParamKey key() {
            return new ParamKey(Coordinate.of(groupId, artifactId), id);
        }
    }

    /**
     * How a call ended, the ask's answer.
     *
     * @param ending how it ended
     * @param why    a failure's words; empty otherwise
     */
    public record Answer(Ending ending, String why) {

        /** How a call ended, as the answer's JSON names it. */
        public enum Ending { DONE, FAILED, STOPPED }

        public Answer {
            Objects.requireNonNull(ending, "ending");
            why = why == null ? "" : why;
        }

        /** A failure saying {@code why}. */
        public static Answer failed(String why) {
            return new Answer(Ending.FAILED, why);
        }

        public static Answer of(CallResult result) {
            return switch (result) {
                case CallResult.Done ignored -> new Answer(Ending.DONE, "");
                case CallResult.Failed failed -> failed(failed.why());
                case CallResult.Stopped ignored -> new Answer(Ending.STOPPED, "");
            };
        }

        /** The result it says. */
        public CallResult result() {
            return switch (ending) {
                case DONE -> new CallResult.Done();
                case STOPPED -> new CallResult.Stopped();
                case FAILED -> new CallResult.Failed(why);
            };
        }

        public String json() {
            return write(this);
        }

        public static Answer read(String json) {
            try {
                return JSON.readValue(json, Answer.class);
            } catch (JsonProcessingException e) {
                return failed("the host's answer could not be read: " + e.getOriginalMessage());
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
