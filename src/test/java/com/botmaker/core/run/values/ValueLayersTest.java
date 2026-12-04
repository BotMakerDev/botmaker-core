// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run.values;

import com.botmaker.bot.params.ParamKey;
import com.botmaker.bot.params.RunValues;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class ValueLayersTest {

    private static final ParamKey KEY = new ParamKey("p.Farm", "battles");

    private static RunValues bound(String java) {
        return RunValues.of(Map.of(RunValues.BOT, Map.of(KEY, new RunValues.Entry(java, 0))));
    }

    private static String valueOf(RunValues values) {
        return values.get(RunValues.BOT, KEY).orElseThrow().java();
    }

    @Test
    void laterLayerWins() {
        assertEquals("9", valueOf(ValueLayers.build(bound("7"), bound("9"), RunValues.none(), RunValues.none())));
    }

    @Test
    void setBeatsFollowedBeatsPool() {
        assertEquals("3", valueOf(ValueLayers.build(bound("1"), bound("2"), bound("4"), bound("3"))));
        assertEquals("4", valueOf(ValueLayers.build(bound("1"), bound("2"), bound("4"), RunValues.none())));
    }

    @Test
    void storedFileMissingIsEmptyAndCreatesNothing(@TempDir Path bot) {
        assertEquals(RunValues.none(), StoredValues.read(bot));
        assertFalse(Files.exists(bot.resolve(".botmaker")));
    }

    @Test
    void storedValuesRoundTrip(@TempDir Path bot) {
        StoredValues.write(bot, bound("7"));
        assertEquals("7", valueOf(StoredValues.read(bot)));
    }
}
