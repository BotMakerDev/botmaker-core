// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.pilot.picker;

import com.botmaker.core.CoreJson;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * What a picker's program is told on its input as it starts: never on its command line, which others on this PC read
 * and Windows cuts.
 *
 * @param port  where the core listens, on this PC only
 * @param token what the program's first message holds
 * @param bot   the bot's folder
 * @param jars  the bot's, already resolved
 */
public record PickerStart(int port, String token, String bot, List<String> jars) {

    /** Reads {@code in} to its end. */
    public static PickerStart read(InputStream in) throws IOException {
        try {
            return CoreJson.read(new String(in.readAllBytes(), StandardCharsets.UTF_8), PickerStart.class);
        } catch (IllegalArgumentException e) {
            throw new IOException("Nothing says which bot to draw: " + e.getMessage(), e);
        }
    }

    /** Writes this and ends {@code out}. */
    void write(OutputStream out) throws IOException {
        try (out) {
            out.write(CoreJson.write(this).getBytes(StandardCharsets.UTF_8));
        }
    }

    @Override
    public String toString() {
        return "PickerStart[port=" + port + ", bot=" + bot + "]";
    }
}
