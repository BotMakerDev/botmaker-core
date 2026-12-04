// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run;

import com.botmaker.bot.params.ParamKey;
import com.botmaker.bot.params.RunValues;
import com.botmaker.core.run.agent.RunPlan;
import com.botmaker.core.run.values.FactStore;
import com.botmaker.core.run.values.RunRow;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A run's {@code fact} ask reaches the core's one writer, for the row the run was dealt. */
class FactKeeperTest {

    private static final ParamKey GOLD = new ParamKey("com.b.Progress", "gold");

    @TempDir
    Path bot;

    private static String line(String java, long at) {
        return RunValues.of(Map.of(RunValues.BOT, Map.of(GOLD, new RunValues.Entry(java, at)))).format();
    }

    @Test
    void aKeptValueIsRememberedForItsRow() {
        new FactKeeper(bot, "r1").keep(line("42", 1_000));

        assertEquals(new RunValues.Entry("42", 1_000),
                FactStore.read(bot, "r1", 5_000).get(RunValues.BOT, GOLD).orElseThrow());
        assertTrue(FactStore.read(bot, "r2", 5_000).get(RunValues.BOT, GOLD).isEmpty());
    }

    @Test
    void aForgottenValueIsGoneFromItsRow() {
        FactKeeper keeper = new FactKeeper(bot, "r1");
        keeper.keep(line("42", 1_000));
        keeper.keep(line("", 2_000));

        assertTrue(FactStore.read(bot, "r1", 5_000).get(RunValues.BOT, GOLD).isEmpty());
    }

    @Test
    void aTornLineIsRefusedAndWritesNothing() {
        assertThrows(IllegalArgumentException.class, () -> new FactKeeper(bot, "r1").keep("not a line"));
        assertTrue(FactStore.read(bot, "r1", 5_000).get(RunValues.BOT, GOLD).isEmpty());
    }

    @Test
    void runsDealtOtherRowsHoldOtherFactsAndNoneIsTheDefaultRow() {
        RunPlan.Pooled one = new RunPlan.Pooled("com.b.Farm", "account", "()Ljava/lang/String;", "\"a@x\"", "", List.of());
        RunPlan.Pooled other = new RunPlan.Pooled("com.b.Farm", "account", "()Ljava/lang/String;", "\"b@x\"", "", List.of());

        assertNotEquals(FactKeeper.rowOf(List.of(one)), FactKeeper.rowOf(List.of(other)));
        assertEquals(RunRow.DEFAULT, FactKeeper.rowOf(List.of()));
        assertTrue(!FactKeeper.rowOf(List.of(one)).contains("a@x"), "no value in the row's name");
    }
}
