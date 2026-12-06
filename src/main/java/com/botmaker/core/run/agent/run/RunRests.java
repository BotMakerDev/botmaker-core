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

    private final RunRegistry registry;
    private final String runId;

    RunRests(RunRegistry registry, String runId) {
        this.registry = registry;
        this.runId = runId;
    }

    /** Serves {@code runId}'s rests; here for the reason {@link RunClaims#serve} is. */
    static void serve(RunRegistry registry, String runId) {
        Rests.serve(new RunRests(registry, runId));
    }

    @Override
    public Optional<String> rest(Optional<String> parameter, String type, Duration time, String why) {
        List<String> keys = new ArrayList<>();
        parameter.ifPresent(keys::add);
        keys.add(TYPE + type);
        try {
            List<RunRegistry.Rest> rested = registry.rest(runId, keys, Instant.now().plus(time), why);
            if (!rested.isEmpty()) {
                rested.forEach(rest -> System.err.println("[BotMaker] " + rest.words()));
                return Optional.empty();
            }
            return Optional.of("this run holds nothing a pool dealt for " + parameter.orElse(type));
        } catch (RuntimeException e) {
            return Optional.of("the rests could not be kept: " + e.getMessage());
        }
    }
}
