// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run.agent.run;

import com.botmaker.bot.calls.CallResult;
import com.botmaker.bot.calls.CalledBot;
import com.botmaker.bot.calls.Calls;
import com.botmaker.bot.params.ParamsMemory;
import com.botmaker.bot.params.ValueSpeller;
import com.botmaker.shared.ipc.TelemetryClient;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.ServiceConfigurationError;
import java.util.ServiceLoader;
import java.util.concurrent.ExecutionException;

/**
 * The {@link Calls} of a run the core started (spec {@code 2026-11-29-bot-contract-design.md} §5.5): a call goes to
 * the core as a {@link CallAsk#KIND} ask on the run's channel, carrying the parameters its {@code with} names and what
 * this run set of its own parameters, typed, and waits for the core's answer. The rest of the caller's values the core
 * reads itself, off the caller's {@code params/} by the grammar, and hands the called bot those of the types it takes
 * (spec {@code 2026-12-03-called-bot-inputs-design.md}).
 */
final class RunCalls implements Calls.Service {

    private final TelemetryClient client;

    private RunCalls(TelemetryClient client) {
        this.client = client;
    }

    /**
     * Serves this run's calls over {@code client}. Here, not in {@link AgentRun}: a bot without bot-api on its class
     * path (an older one) loads nothing of it, and goes on with no calls.
     */
    static void serve(TelemetryClient client) {
        try {
            Calls.serve(new RunCalls(client));
        } catch (LinkageError older) {
            // No bot-api, or one without calls: the bot calls nothing.
        }
    }

    @Override
    public CallResult run(CalledBot bot, Map<String, Object> sets) {
        List<CallAsk.Value> given = new ArrayList<>();
        for (Map.Entry<String, Object> set : sets.entrySet()) {
            try {
                String java = written(set.getValue()).orElseThrow(() -> new IllegalArgumentException(set.getKey()
                        + " is set to a " + set.getValue().getClass().getName()
                        + ", which no plugin of this bot writes"));
                given.add(CallAsk.Value.of(set.getKey(), java));
            } catch (IllegalArgumentException e) {
                return new CallResult.Failed(bot.artifactId() + " was not called: " + e.getMessage());
            }
        }
        CallAsk ask = new CallAsk(bot.coordinate(), values(bot), given);
        try {
            String answer = client.ask(CallAsk.KIND, ask.json(), List.of(), -1).get();
            return answer == null ? new CallResult.Stopped() : CallAsk.Answer.read(answer).result();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new CallResult.Stopped();
        } catch (ExecutionException e) {
            return new CallResult.Failed("the call of " + bot + " lost BotMaker: " + e.getCause().getMessage());
        }
    }

    /** {@code value} as Java, by the run's speller; empty when none spells it. */
    static Optional<String> written(Object value) {
        for (ValueSpeller speller : spellers()) {
            Optional<String> java = speller.java(value);
            if (java.isPresent()) return java;
        }
        return Optional.empty();
    }

    private static volatile List<ValueSpeller> spellers;

    /** The run's spellers, found once: a run that keeps its changes spells at each set. */
    private static List<ValueSpeller> spellers() {
        List<ValueSpeller> found = spellers;
        if (found != null) return found;
        List<ValueSpeller> loaded = new ArrayList<>();
        try {
            for (ValueSpeller speller : ServiceLoader.load(ValueSpeller.class)) loaded.add(speller);
        } catch (ServiceConfigurationError | LinkageError unloaded) {
            // A speller that does not load: nothing it would spell is spelled.
        }
        spellers = List.copyOf(loaded);
        return spellers;
    }

    /** What this run set or forgot of its own parameters, each by its group's qualified name. */
    static List<CallAsk.Value> values(CalledBot bot) {
        List<CallAsk.Value> out = new ArrayList<>();
        for (Map.Entry<Method, Object> set : ParamsMemory.setValues().entrySet()) {
            Method parameter = set.getKey();
            written(set.getValue()).ifPresentOrElse(
                    java -> out.add(new CallAsk.Value(parameter.getDeclaringClass().getName(), parameter.getName(),
                            java)),
                    () -> System.err.println("[BotMaker] " + parameter.getName() + " goes to " + bot
                            + " at its value in params/: no plugin of this bot writes it"));
        }
        for (Method forgot : ParamsMemory.forgotten()) {
            out.add(new CallAsk.Value(forgot.getDeclaringClass().getName(), forgot.getName(), ""));
        }
        return out;
    }
}
