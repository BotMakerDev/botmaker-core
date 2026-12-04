// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run.values;

import com.botmaker.bot.params.ParamKey;
import com.botmaker.bot.params.RunValues;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FactStoreTest {

    private static final ParamKey GOLD = new ParamKey("com.b.Progress", "gold");

    @TempDir
    Path bot;

    @Test
    void sameRowFindsItsFacts() {
        FactStore.keep(bot, "r1", GOLD, "42", 1_000);
        RunValues read = FactStore.read(bot, "r1", 5_000);
        assertEquals(new RunValues.Entry("42", 1_000), read.get(RunValues.BOT, GOLD).orElseThrow());
    }

    @Test
    void otherRowNeverSeesThem() {
        FactStore.keep(bot, "r1", GOLD, "42", 1_000);
        assertTrue(FactStore.read(bot, "r2", 5_000).get(RunValues.BOT, GOLD).isEmpty());
    }

    @Test
    void aLaterKeepReplacesTheFactAndKeepsTheOthers() {
        FactStore.keep(bot, "r1", GOLD, "1", 1);
        FactStore.keep(bot, "r1", new ParamKey("com.b.Progress", "gems"), "2", 2);
        FactStore.keep(bot, "r1", GOLD, "3", 3);
        RunValues read = FactStore.read(bot, "r1", 10);
        assertEquals("3", read.get(RunValues.BOT, GOLD).orElseThrow().java());
        assertEquals("2", read.get(RunValues.BOT, new ParamKey("com.b.Progress", "gems")).orElseThrow().java());
    }

    @Test
    void aTornLineIsSkippedAndTheOthersLoad() throws IOException {
        FactStore.keep(bot, "r1", GOLD, "42", 1_000);
        Path file = FactStore.file(bot, "r1");
        Files.writeString(file, "torn\n" + Files.readString(file));
        assertEquals("42", FactStore.read(bot, "r1", 5_000).get(RunValues.BOT, GOLD).orElseThrow().java());
    }

    @Test
    void aFutureTimeIsClampedToNow() {
        FactStore.keep(bot, "r1", GOLD, "42", 9_000);
        assertEquals(5_000, FactStore.read(bot, "r1", 5_000).get(RunValues.BOT, GOLD).orElseThrow().atMillis());
    }

    @Test
    void aRowIsTheSameInAnyOrderAndHoldsNoValue() {
        assertEquals(RunRow.of(List.of("acct:a", "place:p")), RunRow.of(List.of("place:p", "acct:a")));
        assertNotEquals(RunRow.of(List.of("acct:a")), RunRow.of(List.of("acct:b")));
        assertEquals(RunRow.DEFAULT, RunRow.of(List.of()));
        assertEquals(16, RunRow.of(List.of("acct:a")).length());
    }
}
