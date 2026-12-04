// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run.values;

import com.botmaker.bot.params.RunValues;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * The user's stored parameter values of a bot: data in {@code <bot>/.botmaker/values.lines}, private, uncommitted,
 * in no {@code .bmk}. The core is the only writer.
 */
public final class StoredValues {

    private StoredValues() {}

    /** The file of {@code bot}'s stored values. */
    public static Path file(Path bot) {
        return bot.resolve(".botmaker").resolve("values.lines");
    }

    /** What {@code bot} stores; none when the file is missing, and nothing is created. */
    public static RunValues read(Path bot) {
        Path file = file(bot);
        if (!Files.isRegularFile(file)) {
            return RunValues.none();
        }
        try {
            return RunValues.parse(Files.readString(file, StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read " + file, e);
        }
    }

    /** Stores {@code values} as the whole file, atomically. */
    public static void write(Path bot, RunValues values) {
        Path file = file(bot);
        try {
            Files.createDirectories(file.getParent());
            Path temp = Files.createTempFile(file.getParent(), "values", ".tmp");
            Files.writeString(temp, values.format(), StandardCharsets.UTF_8);
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot write " + file, e);
        }
    }
}
