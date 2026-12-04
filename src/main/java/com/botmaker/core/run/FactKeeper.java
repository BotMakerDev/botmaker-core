// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run;

import com.botmaker.bot.params.RunValues;
import com.botmaker.core.run.agent.RunPlan;
import com.botmaker.core.run.values.FactStore;
import com.botmaker.core.run.values.RunRow;

import java.nio.file.Path;
import java.util.List;

/**
 * Where a run's kept values go: the core's one writer of the facts of {@code row} of {@code bot} (spec
 * {@code 2026-12-04-per-run-values-design.md} §Facts). A run's {@code fact} ask reaches {@link #keep}, one line each.
 *
 * @param bot the bot's folder
 * @param row the run's row ({@code RunRow})
 */
public record FactKeeper(Path bot, String row) {

    private static final Object ONE_WRITER = new Object();

    /**
     * The row of a run dealt {@code pooled}: made from what it was dealt, hashed, so no secret is in it; a run dealt
     * nothing is the default row. Two runs of one bot dealt different accounts or places never share a fact.
     */
    public static String rowOf(List<RunPlan.Pooled> pooled) {
        return RunRow.of(pooled.stream().map(each -> each.key() + "=" + each.value()).toList());
    }

    /** The keeper of the run dealt {@code pooled} in the bot at {@code bot}. */
    public static FactKeeper of(Path bot, List<RunPlan.Pooled> pooled) {
        return new FactKeeper(bot, rowOf(pooled));
    }

    /**
     * Remembers the line {@code prompt} holds ({@code RunValues} format): a value, or, with no Java, the forgetting of
     * it. Serialised over every run of this process, so two runs of one row never write the file at once.
     *
     * @throws IllegalArgumentException for a torn line
     */
    public void keep(String prompt) {
        for (String line : RunValues.lines(prompt)) {
            RunValues.Parsed parsed = RunValues.parseLine(line);
            synchronized (ONE_WRITER) {
                if (parsed.entry().java().isEmpty()) FactStore.forget(bot, row, parsed.key());
                else FactStore.keep(bot, row, parsed.key(), parsed.entry().java(), parsed.entry().atMillis());
            }
        }
    }
}
