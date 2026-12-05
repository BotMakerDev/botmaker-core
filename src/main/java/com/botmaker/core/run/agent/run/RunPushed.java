// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run.agent.run;

import com.botmaker.bot.params.ParamKey;
import com.botmaker.bot.params.ParamsMemory;
import com.botmaker.shared.ipc.TelemetryClient;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;

/**
 * The readings other runs keep in a shared fact scope of this run, pushed into its {@link ParamsMemory} (spec
 * {@code 2026-12-04-params-variants-design.md} § Live runs, plan phase 5g): the run asks a {@link #KIND} ask that the
 * core answers only once it has readings for it, each a {@link RunKept.Change}, then asks again. A reading is held only
 * when newer than what the run holds ({@link ParamsMemory#heard}); one whose parameter or value the run cannot read is
 * dropped.
 */
public final class RunPushed {

    /** The ask kind the run waits for pushed readings by. */
    public static final String KIND = "pushed";

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final TypeReference<List<RunKept.Change>> CHANGES = new TypeReference<>() {};

    private RunPushed() {}

    /** {@code changes} as the answer to a {@link #KIND} ask. */
    public static String json(List<RunKept.Change> changes) {
        try {
            return JSON.writeValueAsString(changes);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The readings an answer to a {@link #KIND} ask carries. */
    public static List<RunKept.Change> read(String json) throws JsonProcessingException {
        return JSON.readValue(json, CHANGES);
    }

    /** How many waits in a row may fail, a reconnect's, before the run stops hearing. */
    private static final int FAILURES = 5;
    private static final long RETRY_MS = 1_000;

    /**
     * Readings whose parameter the run cannot find yet, the newest of each fact: pushed before the bot's runtime gave
     * its groups, or while a generation loads its classes again. Tried again on each answer and each second.
     */
    private static final Map<ParamKey, RunKept.Change> PENDING = new ConcurrentHashMap<>();

    /**
     * Waits for pushed readings over {@code client} on a thread of its own, for the run's life: it stops when the
     * channel has failed {@link #FAILURES} waits in a row. A bot with an older bot-api hears none.
     */
    static void serve(TelemetryClient client) {
        Thread.ofVirtual().name("run-pushed").start(() -> {
            int failed = 0;
            while (failed < FAILURES) {
                String answer;
                try {
                    answer = client.ask(KIND, "", List.of(), -1).get();
                    failed = 0;
                } catch (InterruptedException e) {
                    return;
                } catch (ExecutionException dropped) {
                    failed++;
                    if (!pause()) return;
                    continue;
                }
                if (answer == null) continue;
                try {
                    for (RunKept.Change change : read(answer)) offer(change);
                } catch (JsonProcessingException | RuntimeException | LinkageError unread) {
                    System.err.println("[BotMaker] readings of other runs could not be read: " + unread.getMessage());
                }
            }
        });
        Thread.ofVirtual().name("run-pushed-pending").start(() -> {
            while (pause()) {
                for (RunKept.Change change : List.copyOf(PENDING.values())) offer(change);
            }
        });
    }

    /** Waits {@link #RETRY_MS}; false when interrupted. */
    private static boolean pause() {
        try {
            Thread.sleep(RETRY_MS);
            return true;
        } catch (InterruptedException e) {
            return false;
        }
    }

    /** {@link #hear}s {@code change}, keeping it for later while its parameter is not found. */
    private static void offer(RunKept.Change change) {
        Heard heard = hear(change);
        PENDING.compute(change.key(), (key, waiting) -> {
            if (heard != Heard.NOT_FOUND) return waiting == change ? null : waiting;
            return waiting == null || waiting.atMillis() < change.atMillis() ? change : waiting;
        });
    }

    /** What became of a pushed reading. */
    enum Heard { HELD, IGNORED, NOT_FOUND }

    /** Holds {@code change}'s reading when this run knows its parameter, reads its value, and holds nothing newer. */
    static Heard hear(RunKept.Change change) {
        if (change.java().isEmpty()) return Heard.IGNORED;
        Optional<Method> parameter = ParamsMemory.parameter(change.key());
        if (parameter.isEmpty()) return Heard.NOT_FOUND;
        Optional<Object> value = RunCalls.read(parameter.get().getGenericReturnType(), change.java());
        if (value.isEmpty()) return Heard.IGNORED;
        return ParamsMemory.heard(parameter.get(), value.get(), change.atMillis()) ? Heard.HELD : Heard.IGNORED;
    }
}
