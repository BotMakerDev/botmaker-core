// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run.agent;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Properties;

/**
 * What the run agent does in one run, read from the file Studio names on the agent's command line: the calls it
 * traces ({@link TracePlan}), where the bot's runs keep their folders, the agent's inner jar, and how the run is held
 * among this PC's live runs (spec {@code 2026-11-15-run-claims-design.md} §5). The agent answers no parameter: a run's
 * values are compiled into it (spec {@code 2026-12-04-params-variants-design.md}).
 *
 * @param trace      the calls traced; nothing traced when its {@code traced} is empty
 * @param runs       the folder each run's own folder is made under ({@code <bot>/target/botmaker-runs}); empty when no
 *                   log is kept
 * @param inner      the agent's inner jar ({@code runtime.agent.run}, with the wire, the log writer, Jackson and the
 *                   plugin-pom reader); empty when Studio could not write it, and the run gets the trace only
 * @param runId      this run's id in the live runs of this PC, for a run the core holds there; empty otherwise
 * @param registry   the folder of those live runs, which the run's claims are checked against; empty with no run id
 * @param hostValues the folder the plugins' values of this PC are under ({@code UserDirs.config()}), which the run's
 *                   plugins read and write through {@code RunHostValues}; empty when the run keeps none
 * @param several    this run is one of several, dealt its row: its claims must be checked, and the agent stops it when
 *                   they cannot be
 * @param parameters the bot's parameters in the order the host declares them, each {@code <group's binary name>#<method>}
 *                   as a pool's hold names it: the agent finds the run's identity among them, the first of a
 *                   {@code Key.Identity} type, as the host's own key types do (2026-12-06, {@code Rests.restIdentity})
 */
public record RunPlan(TracePlan trace, Optional<Path> runs, Optional<Path> inner, Optional<String> runId,
                      Optional<Path> registry, Optional<Path> hostValues, boolean several, List<String> parameters) {

    private static final String RUNS = "runs";
    private static final String INNER = "inner";
    private static final String RUN_ID = "runId";
    private static final String REGISTRY = "registry";
    private static final String HOST_VALUES = "hostValues";
    private static final String SEVERAL = "several";
    private static final String PARAMETERS = "parameters";

    public RunPlan {
        parameters = List.copyOf(parameters);
    }

    /** A plan of one run: held nowhere. */
    public RunPlan(TracePlan trace, Optional<Path> runs, Optional<Path> inner) {
        this(trace, runs, inner, Optional.empty(), Optional.empty(), Optional.empty(), false);
    }

    /** A plan that names none of the bot's parameters. */
    public RunPlan(TracePlan trace, Optional<Path> runs, Optional<Path> inner, Optional<String> runId,
                   Optional<Path> registry, Optional<Path> hostValues, boolean several) {
        this(trace, runs, inner, runId, registry, hostValues, several, List.of());
    }

    public void write(Path file) throws IOException {
        Properties properties = new Properties();
        trace.into(properties);
        runs.ifPresent(p -> properties.setProperty(RUNS, p.toAbsolutePath().toString()));
        inner.ifPresent(p -> properties.setProperty(INNER, p.toAbsolutePath().toString()));
        runId.ifPresent(id -> properties.setProperty(RUN_ID, id));
        registry.ifPresent(p -> properties.setProperty(REGISTRY, p.toAbsolutePath().toString()));
        hostValues.ifPresent(p -> properties.setProperty(HOST_VALUES, p.toAbsolutePath().toString()));
        properties.setProperty(SEVERAL, Boolean.toString(several));
        if (!parameters.isEmpty()) properties.setProperty(PARAMETERS, String.join(",", parameters));
        TracePlan.store(properties, file);
    }

    public static RunPlan read(Path file) throws IOException {
        Properties properties = TracePlan.load(file);
        String runId = properties.getProperty(RUN_ID, "").strip();
        return new RunPlan(TracePlan.from(properties), path(properties, RUNS), path(properties, INNER),
                runId.isEmpty() ? Optional.empty() : Optional.of(runId), path(properties, REGISTRY),
                path(properties, HOST_VALUES), Boolean.parseBoolean(properties.getProperty(SEVERAL, "false").strip()),
                Arrays.stream(properties.getProperty(PARAMETERS, "").split(",")).map(String::strip)
                        .filter(each -> !each.isEmpty()).toList());
    }

    private static Optional<Path> path(Properties properties, String key) {
        String value = properties.getProperty(key, "").strip();
        return value.isEmpty() ? Optional.empty() : Optional.of(Path.of(value));
    }
}
