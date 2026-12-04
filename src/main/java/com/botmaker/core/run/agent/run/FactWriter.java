// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run.agent.run;

import com.botmaker.bot.params.ParamKey;
import com.botmaker.bot.params.ParamsMemory;
import com.botmaker.bot.params.ParamsWriter;
import com.botmaker.bot.params.RunValues;
import com.botmaker.shared.ipc.TelemetryClient;

import java.lang.reflect.Method;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.ServiceConfigurationError;
import java.util.ServiceLoader;

/**
 * The keeper of a run the core started (spec {@code 2026-12-04-per-run-values-design.md} §Facts): what the run keeps
 * of a parameter goes to the core as a {@link #KIND} ask on the run's channel, which remembers it for the run's row.
 * The value is Java as the bot's own {@link ParamsWriter} writes it; a value no plugin writes stays in memory, with a
 * warning. The ask is not waited on: the run goes on, and a lost core only costs the memory of the value.
 */
public final class FactWriter implements ParamsWriter {

    /** The ask kind a kept value goes as on the run's channel. */
    public static final String KIND = "fact";

    private final TelemetryClient client;

    private FactWriter(TelemetryClient client) {
        this.client = client;
    }

    /** Takes the run's kept values over {@code client}; a bot without bot-api's seam keeps them in memory. */
    static void serve(TelemetryClient client) {
        try {
            ParamsMemory.install(new FactWriter(client));
        } catch (LinkageError older) {
            // No bot-api, or one without the seam: values stay in memory.
        }
    }

    @Override
    public void keep(Method parameter, Object value, Instant at) {
        Optional<String> java = written(value);
        if (java.isEmpty()) {
            System.err.println("[BotMaker] " + parameter.getName() + " stays in memory for this run: no plugin of this bot"
                    + " writes a " + (value == null ? "null" : value.getClass().getSimpleName()));
            return;
        }
        tell(parameter, java.get(), at.toEpochMilli());
    }

    @Override
    public void forget(Method parameter) {
        tell(parameter, "", System.currentTimeMillis());
    }

    /** The prompt of a fact: one {@link RunValues} line. */
    public static String prompt(Method parameter, String java, long atMillis) {
        return RunValues.of(Map.of(RunValues.BOT, Map.of(ParamKey.of(parameter), new RunValues.Entry(java, atMillis))))
                .format();
    }

    private void tell(Method parameter, String java, long atMillis) {
        client.ask(KIND, prompt(parameter, java, atMillis), List.of(), -1).whenComplete((answer, lost) -> {
            if (lost != null || !"ok".equals(answer)) {
                System.err.println("[BotMaker] " + parameter.getName() + " stays in memory for this run: BotMaker did not"
                        + " remember it (" + (lost != null ? lost.getMessage() : answer) + ")");
            }
        });
    }

    private static Optional<String> written(Object value) {
        if (value == null) return Optional.of("null");
        try {
            for (ParamsWriter writer : ServiceLoader.load(ParamsWriter.class)) {
                if (writer instanceof FactWriter) continue;
                Optional<String> java = writer.java(value);
                if (java.isPresent()) return java;
            }
        } catch (ServiceConfigurationError | LinkageError older) {
            // A runtime older than the member, or one that does not load: nothing writes it.
        }
        return Optional.empty();
    }
}
