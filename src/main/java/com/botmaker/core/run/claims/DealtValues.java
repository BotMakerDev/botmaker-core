// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run.claims;

import com.botmaker.core.run.agent.RunPlan;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * What each live run of this core was handed beyond its files: the values its pools dealt it, or a call gave it (spec
 * {@code 2026-11-30-linked-parameters-design.md}). A call it makes reads them, so a linked parameter takes the value
 * the caller runs with, not the one in its files. Kept from the run's start to its process's end.
 */
public final class DealtValues {

    private static final Map<String, List<RunPlan.Pooled>> BY_RUN = new ConcurrentHashMap<>();

    private DealtValues() {}

    /** Keeps what {@code runId} was handed; an empty list keeps nothing. */
    public static void keep(String runId, List<RunPlan.Pooled> values) {
        if (runId == null || runId.isEmpty() || values.isEmpty()) return;
        BY_RUN.put(runId, List.copyOf(values));
    }

    /** What {@code runId} was handed; empty for a run that was handed nothing, or one gone. */
    public static List<RunPlan.Pooled> of(String runId) {
        return runId == null ? List.of() : BY_RUN.getOrDefault(runId, List.of());
    }

    /** Forgets {@code runId}, at its end. */
    public static void forget(String runId) {
        if (runId != null) BY_RUN.remove(runId);
    }
}
