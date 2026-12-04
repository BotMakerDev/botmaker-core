// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run.values;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;

/**
 * The identity of a run's row: what the facts it remembers are kept under. Two runs of one bot are two games (an
 * account, a place), so each row has facts of its own; a run dealt nothing is the {@value #DEFAULT} row. Made from the
 * keys the run holds, never from a value, so no secret is in it.
 */
public final class RunRow {

    /** The row of a run that holds no claim. */
    public static final String DEFAULT = "default";

    private RunRow() {}

    /** The first 16 hex digits of the SHA-256 of the sorted {@code claimKeys}; {@link #DEFAULT} for none. */
    public static String of(List<String> claimKeys) {
        if (claimKeys.isEmpty()) {
            return DEFAULT;
        }
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (String key : claimKeys.stream().sorted().toList()) {
                digest.update(key.getBytes(StandardCharsets.UTF_8));
                digest.update((byte) 0);
            }
            return HexFormat.of().formatHex(digest.digest()).substring(0, 16);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is always there", e);
        }
    }
}
