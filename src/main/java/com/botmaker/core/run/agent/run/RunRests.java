// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run.agent.run;

import com.botmaker.bot.pools.Rests;
import com.botmaker.core.run.claims.RunRegistry;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * The {@link Rests} of a run the host dealt a row (spec {@code 2026-12-06-tool-walks-and-rests-design.md} § Rests):
 * kept in this PC's run registry beside the live runs, so every starter leaves the candidate out until its time. A run
 * rests only what it, or a run that called it, holds.
 */
final class RunRests implements Rests.Service {

    /** How a type pool's parameter is named in a hold: {@code PoolSources.TYPE}, which the agent's jar lacks. */
    static final String TYPE = "type:";
    /** The run's identity's marker, named as the host's key types name it ({@code KeyTypes.IDENTITY}). */
    private static final String IDENTITY = "com.botmaker.bot.keys.Key$Identity";

    private final RunRegistry registry;
    private final String runId;
    private final List<String> parameters;
    private final ClassLoader bot;

    /**
     * @param parameters the bot's parameters in declaration order, {@code <group>#<method>} ({@code RunPlan.parameters})
     * @param bot        the loader of the bot's classes, which their types are read in
     */
    RunRests(RunRegistry registry, String runId, List<String> parameters, ClassLoader bot) {
        this.registry = registry;
        this.runId = runId;
        this.parameters = List.copyOf(parameters);
        this.bot = bot;
    }

    /** Serves {@code runId}'s rests; here for the reason {@link RunClaims#serve} is. */
    static void serve(RunRegistry registry, String runId, List<String> parameters) {
        Rests.serve(new RunRests(registry, runId, parameters, ClassLoader.getSystemClassLoader()));
    }

    @Override
    public Optional<String> rest(Optional<String> parameter, String type, Duration time, String why) {
        List<String> keys = new ArrayList<>();
        parameter.ifPresent(keys::add);
        keys.add(TYPE + type);
        return rested(keys, parameter.orElse(type), time, why);
    }

    /**
     * Rests the first of the bot's parameters whose type is a class implementing {@code Key.Identity}, an interface
     * type left out, as the host's key types choose the run's identity; its own pool's hold first, then its type's.
     */
    @Override
    public Optional<String> restIdentity(Duration time, String why) {
        Class<?> identity;
        try {
            identity = Class.forName(IDENTITY, false, bot);
        } catch (ClassNotFoundException | LinkageError none) {
            return Optional.of("the bot's bot-api has no Key.Identity, so it has no identity to rest");
        }
        for (String parameter : parameters) {
            Optional<Class<?>> type = typeOf(parameter);
            if (type.isPresent() && !type.get().isInterface() && identity.isAssignableFrom(type.get())) {
                return rested(List.of(parameter, TYPE + type.get().getName()), parameter, time, why);
            }
        }
        return Optional.of("the bot has no parameter of an identity type"
                + (parameters.isEmpty() ? " the host could read" : ""));
    }

    /** What {@code parameter}, {@code <group>#<method>}, returns in the bot's loader; empty when it does not load. */
    private Optional<Class<?>> typeOf(String parameter) {
        int hash = parameter.lastIndexOf('#');
        if (hash < 0) return Optional.empty();
        try {
            return Optional.of(Class.forName(parameter.substring(0, hash), false, bot)
                    .getDeclaredMethod(parameter.substring(hash + 1)).getReturnType());
        } catch (ReflectiveOperationException | LinkageError gone) {
            return Optional.empty();
        }
    }

    private Optional<String> rested(List<String> keys, String named, Duration time, String why) {
        try {
            List<RunRegistry.Rest> rested = registry.rest(runId, keys, Instant.now().plus(time), why);
            if (!rested.isEmpty()) {
                rested.forEach(rest -> System.err.println("[BotMaker] " + rest.words()));
                return Optional.empty();
            }
            return Optional.of("this run holds nothing a pool dealt for " + named);
        } catch (RuntimeException e) {
            return Optional.of("the rests could not be kept: " + e.getMessage());
        }
    }
}
