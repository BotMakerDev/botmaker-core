// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run.agent;

import java.io.IOException;
import java.lang.reflect.Method;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.ServiceConfigurationError;
import java.util.ServiceLoader;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiFunction;

/**
 * Serves a run's parameter values to the methods {@link ParamAdvice} instruments (spec
 * {@code 2026-12-04-per-run-values-design.md}): each bound parameter's Java text is decoded once, in the bot's JVM,
 * against the method's declared generic return type, and answered to every call after. A parameter the map does not
 * bind answers its own body. Public, as the instrumented classes call it from the bot's own packages; it names only the
 * JDK, like the rest of this half of the agent.
 */
public final class ParamServe {

    /** The decoder of the bot's own plugins, {@code ParamsWriter.read}, reached by reflection. */
    private static final BiFunction<Type, String, Optional<Object>> SERVICES = ParamServe::readByServices;

    private static volatile Map<String, String> bound = Map.of();
    private static final Map<String, Object> DECODED = new ConcurrentHashMap<>();
    private static volatile BiFunction<Type, String, Optional<Object>> decoder = SERVICES;

    private ParamServe() {}

    /** Whether the run's values bind {@code owner}'s {@code method}: asked by every instrumented method, first. */
    public static boolean bound(String owner, String method) {
        return !bound.isEmpty() && bound.containsKey(owner + "#" + method);
    }

    /**
     * The decoded value of a bound parameter.
     *
     * @throws IllegalStateException naming the parameter (never its value, which is private) when it does not read as
     *                               the method's declared type
     */
    public static Object value(String owner, String method) {
        String key = owner + "#" + method;
        Object kept = DECODED.get(key);
        if (kept != null) return kept instanceof Null ? null : kept;
        String java = bound.get(key);
        if (java == null) throw new IllegalStateException("BotMaker bound no value for " + key);
        Object read = decode(owner, method, key, java);
        DECODED.put(key, read == null ? Null.NULL : read);
        return read;
    }

    private static Object decode(String owner, String method, String key, String java) {
        Type type;
        try {
            Method declared = Class.forName(owner, false, ClassLoader.getSystemClassLoader()).getDeclaredMethod(method);
            type = declared.getGenericReturnType();
        } catch (ReflectiveOperationException | LinkageError e) {
            throw new IllegalStateException("BotMaker could not find the parameter " + key + ": " + e, e);
        }
        Optional<Object> read = decoder.apply(type, java);
        if (read.isEmpty()) {
            throw new IllegalStateException("The value this run holds for " + key + " does not read as a "
                    + type.getTypeName() + ": no plugin of this bot reads it as one");
        }
        return read.get();
    }

    /**
     * Reads {@code file}, the lines {@code RunValues.format} wrote ({@code slice, key, time, java}), and serves them,
     * dropping what an earlier run served.
     *
     * @throws IOException        when the file cannot be read
     * @throws IllegalArgumentException naming the first torn line
     */
    static void load(Path file) throws IOException {
        load(file, SERVICES);
    }

    /** {@link #load(Path)} decoding with {@code with}. */
    static void load(Path file, BiFunction<Type, String, Optional<Object>> with) throws IOException {
        Map<String, String> read = new HashMap<>();
        for (String line : Files.readString(file, StandardCharsets.UTF_8).split("\n", -1)) {
            if (line.isEmpty()) continue;
            String[] fields = line.split("\t", -1);
            if (fields.length != 4) throw new IllegalArgumentException("Torn value line: " + line);
            read.put(unescape(fields[1]), unescape(fields[3]));
            remember(unescape(fields[1]), fields[2]);
        }
        install(read, with);
    }

    /** Tells bot-api's memory when an earlier run kept {@code key}, so a fact stays known (and goes stale) across runs. */
    private static void remember(String key, String atMillis) {
        try {
            // By reflection on the bot's own loader: the agent's classes cannot see bot-api.
            ClassLoader bot = ClassLoader.getSystemClassLoader();
            Class<?> keyType = Class.forName("com.botmaker.bot.params.ParamKey", true, bot);
            Object paramKey = keyType.getMethod("parse", String.class).invoke(null, key);
            Class.forName("com.botmaker.bot.params.ParamsMemory", true, bot)
                    .getMethod("remembered", keyType, long.class).invoke(null, paramKey, Long.parseLong(atMillis));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError none) {
            // A time that does not read, or a bot without bot-api's memory: the value is served, its time unknown.
        }
    }

    /** For tests and {@link #load}: serves {@code values} (by {@code owner#method}), decoded by {@code with}. */
    static void install(Map<String, String> values, BiFunction<Type, String, Optional<Object>> with) {
        DECODED.clear();
        decoder = with;
        bound = Map.copyOf(values);
    }

    /** Serves nothing: every parameter answers its body. */
    static void clear() {
        install(Map.of(), SERVICES);
    }

    private static Optional<Object> readByServices(Type type, String java) {
        try {
            Class<?> service = Class.forName("com.botmaker.bot.params.ParamsWriter", false,
                    ClassLoader.getSystemClassLoader());
            Method reader = service.getMethod("read", Type.class, String.class);
            for (Object writer : ServiceLoader.load(service, ClassLoader.getSystemClassLoader())) {
                Optional<?> value = (Optional<?>) reader.invoke(writer, type, java);
                if (value.isPresent()) return Optional.of(value.get());
            }
            return Optional.empty();
        } catch (ReflectiveOperationException | ServiceConfigurationError | LinkageError e) {
            throw new IllegalStateException("The bot's plugins could not read a value: " + e, e);
        }
    }

    private static String unescape(String text) {
        StringBuilder out = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c != '\\') {
                out.append(c);
                continue;
            }
            if (++i == text.length()) throw new IllegalArgumentException("Dangling escape in " + text);
            out.append(switch (text.charAt(i)) {
                case 'n' -> '\n';
                case 't' -> '\t';
                case 'r' -> '\r';
                case '\\' -> '\\';
                default -> throw new IllegalArgumentException("Unknown escape in " + text);
            });
        }
        return out.toString();
    }

    /** A decoded {@code null}, which a concurrent map cannot hold. */
    private enum Null { NULL }
}
