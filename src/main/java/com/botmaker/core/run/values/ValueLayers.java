// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run.values;

import com.botmaker.bot.params.RunValues;

import java.util.List;

/**
 * Builds one run's {@link RunValues} from its layers, last wins: the user's stored values, the pool's dealt row, the
 * caller's followed ids copied, the caller's own set. The declaration's defaults are not a layer: an unbound key
 * answers the method's body.
 */
public final class ValueLayers {

    private ValueLayers() {}

    /** The layers laid in order over nothing. */
    public static RunValues build(RunValues stored, RunValues poolRow, RunValues followed, RunValues sets) {
        return of(List.of(stored, poolRow, followed, sets));
    }

    /** {@code layers} laid in order; a later one wins a key. */
    public static RunValues of(List<RunValues> layers) {
        RunValues built = RunValues.none();
        for (RunValues layer : layers) {
            built = built.over(layer);
        }
        return built;
    }
}
