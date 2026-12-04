// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run.values;

import com.botmaker.bot.params.ParamKey;
import com.botmaker.bot.params.RunValues;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The facts a bot's runs remember for their next run, one set per {@linkplain RunRow row}, as data in
 * {@code <bot>/.botmaker/runs/<row>/facts.lines}: private, uncommitted, in no {@code .bmk}. The core is the only
 * writer, so several runs and their children never write one file at once.
 */
public final class FactStore {

    private FactStore() {}

    /** The file of {@code row}'s facts of {@code bot}. */
    public static Path file(Path bot, String row) {
        return bot.resolve(".botmaker").resolve("runs").resolve(row).resolve("facts.lines");
    }

    /**
     * What {@code row} remembers, with the time each was read; none when there is no file. A torn line is skipped and
     * the rest load; a time in the future is clamped to {@code now}, so a fact is never fresher than the clock.
     */
    public static RunValues read(Path bot, String row, long now) {
        Path file = file(bot, row);
        if (!Files.isRegularFile(file)) {
            return RunValues.none();
        }
        String text;
        try {
            text = Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read " + file, e);
        }
        Map<ParamKey, RunValues.Entry> facts = new LinkedHashMap<>();
        for (String line : RunValues.lines(text)) {
            try {
                RunValues.Parsed parsed = RunValues.parseLine(line);
                facts.put(parsed.key(), new RunValues.Entry(parsed.entry().java(), Math.min(parsed.entry().atMillis(), now)));
            } catch (IllegalArgumentException torn) {
                System.err.println("[BotMaker] A fact line of " + file + " is torn and was skipped.");
            }
        }
        return facts.isEmpty() ? RunValues.none() : RunValues.of(Map.of(RunValues.BOT, facts));
    }

    /** Remembers {@code java} as {@code key}'s fact for {@code row}, read at {@code atMillis}; the file is replaced whole. */
    public static void keep(Path bot, String row, ParamKey key, String java, long atMillis) {
        write(bot, row, key, new RunValues.Entry(java, atMillis));
    }

    /** Forgets {@code key}'s fact for {@code row}: the next run of the row finds none. */
    public static void forget(Path bot, String row, ParamKey key) {
        write(bot, row, key, null);
    }

    private static void write(Path bot, String row, ParamKey key, RunValues.Entry entry) {
        Path file = file(bot, row);
        Map<ParamKey, RunValues.Entry> facts = new LinkedHashMap<>(read(bot, row, Long.MAX_VALUE).slice(RunValues.BOT));
        if (entry == null) facts.remove(key);
        else facts.put(key, entry);
        try {
            Files.createDirectories(file.getParent());
            Path temp = Files.createTempFile(file.getParent(), "facts", ".tmp");
            Files.writeString(temp, RunValues.of(Map.of(RunValues.BOT, facts)).format(), StandardCharsets.UTF_8);
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot write " + file, e);
        }
    }
}
