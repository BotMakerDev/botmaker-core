// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run;

import com.botmaker.bot.params.ParamKey;
import com.botmaker.bot.params.RunValues;
import com.botmaker.core.project.ProjectConfig;
import com.botmaker.core.run.values.StoredValues;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StoredFileTest {

    @TempDir
    Path bot;

    private ProjectConfig config() throws IOException {
        Path main = bot.resolve("src/main/java/com/demo/Demo.java");
        Files.createDirectories(main.getParent());
        Files.writeString(main, "package com.demo; public class Demo { public static void main(String[] a) {} }");
        return ProjectConfig.forDirectory(bot);
    }

    @Test
    void storedValuesBecomeTheRunsFile() throws IOException {
        ProjectConfig config = config();
        RunValues stored = RunValues.of(Map.of(RunValues.BOT,
                Map.of(new ParamKey("com.demo.params.bot.Farm", "battles"), new RunValues.Entry("9", 1))));
        StoredValues.write(bot, stored);
        Path plan = bot.resolve("target/botmaker-run.properties");
        Files.createDirectories(plan.getParent());

        Path file = BotJvm.storedFile(config, plan).orElseThrow();

        assertEquals("botmaker-run.lines", file.getFileName().toString());
        assertEquals(stored.format(), Files.readString(file));
    }

    @Test
    void theFactsOfTheRowJoinTheFileAndOtherRowsNeverDo() throws IOException {
        ProjectConfig config = config();
        ParamKey gold = new ParamKey("com.demo.params.bot.Progress", "gold");
        com.botmaker.core.run.values.FactStore.keep(bot, "r1", gold, "42", 1_000);
        Path plan = bot.resolve("target/botmaker-run.properties");
        Files.createDirectories(plan.getParent());

        Path file = BotJvm.storedFile(config, plan, "r1").orElseThrow();
        assertTrue(Files.readString(file).contains("\t42\n"), Files.readString(file));
        assertTrue(Files.readString(file).contains("\t1000\t"), "the fact keeps its time");

        assertTrue(BotJvm.storedFile(config, plan, "r2").isEmpty(), "another row finds no fact");
    }

    @Test
    void nothingStoredLeavesNoFileAndRemovesAStaleOne() throws IOException {
        ProjectConfig config = config();
        Path plan = bot.resolve("target/botmaker-run.properties");
        Files.createDirectories(plan.getParent());
        Path stale = plan.resolveSibling("botmaker-run.lines");
        Files.writeString(stale, "old");

        assertTrue(BotJvm.storedFile(config, plan).isEmpty());
        assertFalse(Files.exists(stale));
    }
}
