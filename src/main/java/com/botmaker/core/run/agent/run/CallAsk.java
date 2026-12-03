// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run.agent.run;

import com.botmaker.bot.calls.CallResult;
import com.botmaker.bot.secrets.Secret;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.lang.reflect.Method;
import java.time.Duration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * A call of another bot as the caller's run asks the host for it (spec {@code 2026-11-29-bot-contract-design.md}
 * §5.5): the bot, the called bot's parameters the call sets, and each value of the caller's own parameters this run
 * set, typed, never Java, which a plugin parameter that follows its caller takes (spec
 * {@code 2026-12-03-called-bot-takes-design.md}). It crosses as the prompt of a {@code call} ask, and its answer is a
 * {@link Answer}.
 *
 * @param bot    the called bot, {@code groupId:artifactId}
 * @param values what this run set (or forgot) of the caller's own parameters
 * @param sets   the called bot's parameters the call sets ({@code Call.set}), each by its group's qualified name and
 *               its method; the core checks each and ends the call failed on one it cannot hand over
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
     * @param type  {@link Type#id()}
     * @param value the value in that type's words: a number's digits, a duration's ISO text, an enum's class and
     *              constant ({@code java.time.DayOfWeek#MONDAY}), a secret's keyring name; empty for {@code starting}
     */
    public record Value(String group, String method, String type, String value) {

        public Value {
            Objects.requireNonNull(group, "group");
            Objects.requireNonNull(method, "method");
            Objects.requireNonNull(type, "type");
            value = value == null ? "" : value;
        }

        /** {@code parameter}'s value {@code set} in its words, or empty for a type that does not cross. */
        public static Optional<Value> of(Method parameter, Object set) {
            String group = parameter.getDeclaringClass().getName();
            String method = parameter.getName();
            return Type.of(set).map(type -> new Value(group, method, type.id(), type.words(set)));
        }

        /**
         * {@code set} for the parameter {@code key} ({@code pkg.Group#method}), in its words.
         *
         * @throws IllegalArgumentException for a key that is not {@code pkg.Group#method} or a value of a type that
         *                                  does not cross a call
         */
        public static Value ofSet(String key, Object set) {
            int hash = key.indexOf('#');
            if (hash <= 0 || hash == key.length() - 1) {
                throw new IllegalArgumentException("a parameter's key is pkg.Group#method, not " + key);
            }
            Type type = Type.of(set).orElseThrow(() -> new IllegalArgumentException(key + " is set to a "
                    + set.getClass().getName() + ", which does not cross a call"));
            return new Value(key.substring(0, hash), key.substring(hash + 1), type.id(), type.words(set));
        }

        /**
         * A plugin's {@code set} for the parameter {@code key}, as the caller's grammar wrote it. Its words are the
         * value's class and every supertype, comma-separated, a newline, then the Java: the core checks the
         * parameter's type against the names without loading either bot's classes.
         *
         * @throws IllegalArgumentException for a key that is not {@code pkg.Group#method} or when {@code java} is empty
         */
        public static Value ofSpelled(String key, Object set, Optional<String> java) {
            int hash = key.indexOf('#');
            if (hash <= 0 || hash == key.length() - 1) {
                throw new IllegalArgumentException("a parameter's key is pkg.Group#method, not " + key);
            }
            String written = java.orElseThrow(() -> new IllegalArgumentException(key + " is set to a "
                    + set.getClass().getName() + ", which does not cross a call"));
            Set<String> types = new LinkedHashSet<>();
            supertypes(set.getClass(), types);
            return new Value(key.substring(0, hash), key.substring(hash + 1), Type.PLUGIN.id(),
                    String.join(",", types) + "\n" + written);
        }

        private static void supertypes(Class<?> type, Set<String> out) {
            if (type == null || type == Object.class) return;
            out.add(type.getName());
            supertypes(type.getSuperclass(), out);
            for (Class<?> each : type.getInterfaces()) supertypes(each, out);
        }

        /** {@code parameter} back at its starting value. */
        public static Value starting(Method parameter) {
            return new Value(parameter.getDeclaringClass().getName(), parameter.getName(), Type.STARTING.id(),
                    "");
        }
    }

    /** What a value is, as it crosses. A closed set: anything else stays at the caller's file value. */
    public enum Type {
        STRING("string"), BOOLEAN("boolean"), CHAR("char"), INT("int"), LONG("long"), DOUBLE("double"),
        FLOAT("float"), DURATION("duration"), ENUM("enum"), SECRET("secret"),
        /** A plugin's value, written by the caller's grammar ({@link Value#ofSpelled}); only ever a set. */
        PLUGIN("plugin"),
        /** The caller forgot it: the called bot's starting value. */
        STARTING("starting"),
        /** A kind this build does not know: left out. */
        UNKNOWN("");

        private final String id;

        Type(String id) {
            this.id = id;
        }

        public String id() {
            return id;
        }

        public static Type fromId(String id) {
            for (Type type : values()) if (type.id.equals(id)) return type;
            return UNKNOWN;
        }

        /** What {@code value} crosses as; empty for one that does not cross. */
        public static Optional<Type> of(Object value) {
            return Optional.ofNullable(switch (value) {
                case String ignored -> STRING;
                case Boolean ignored -> BOOLEAN;
                case Character ignored -> CHAR;
                case Integer ignored -> INT;
                case Long ignored -> LONG;
                case Double d when Double.isFinite(d) -> DOUBLE;
                case Float f when Float.isFinite(f) -> FLOAT;
                case Duration ignored -> DURATION;
                // Only what both bots load: the called bot has none of the caller's classes.
                case Enum<?> constant when constant.getDeclaringClass().getName().startsWith("java.")
                        || constant.getDeclaringClass().getName().startsWith("com.botmaker.bot.") -> ENUM;
                case Secret ignored -> SECRET;
                case null, default -> null;
            });
        }

        /** {@code value}, of this type, in its words as it crosses. */
        public String words(Object value) {
            return switch (this) {
                case ENUM -> ((Enum<?>) value).getDeclaringClass().getName() + "#" + ((Enum<?>) value).name();
                case SECRET -> ((Secret) value).name();
                default -> String.valueOf(value);
            };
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
