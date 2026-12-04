// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run.agent;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

class RunPlanValuesTest {

    private static RunPlan plan(Optional<Path> values) {
        return new RunPlan(new TracePlan(Set.of(), Set.of(), Set.of()), Optional.empty(), Optional.empty(),
                java.util.List.of(), Optional.empty(), Optional.empty(), Optional.empty(), false, values);
    }

    @Test
    void theValuesFileTravelsInThePlan(@TempDir Path dir) throws IOException {
        Path values = dir.resolve("values.lines");
        Path file = dir.resolve("plan.properties");
        plan(Optional.of(values)).write(file);
        assertEquals(Optional.of(values.toAbsolutePath()), RunPlan.read(file).values());
    }

    @Test
    void noValuesFileIsNoneAfterARoundTrip(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("plan.properties");
        plan(Optional.empty()).write(file);
        assertEquals(Optional.empty(), RunPlan.read(file).values());
    }
}
