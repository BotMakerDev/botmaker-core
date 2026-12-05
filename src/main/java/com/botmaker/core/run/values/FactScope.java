// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run.values;

import com.botmaker.bot.Coordinate;

import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Where a run's facts of one group are kept (spec {@code 2026-12-04-params-variants-design.md} § Worlds, locks and fact
 * scopes): the store of the declaration's owner ({@link FactStore}), the folder of its scope there ({@link ScopeHash}),
 * and whether the run owns it.
 *
 * @param owner  whose declaration the facts are: the bot's own, or a plugin's
 * @param folder the scope's folder name, 24 hex digits
 * @param owned  whether the run holds the scope alone (its session lock, capacity one): written at once, committed at
 *               its end; else shared, the newest reading winning, committed on a timer and at a run's end
 */
public record FactScope(Coordinate owner, String folder, boolean owned) {

    private static final Pattern HASH = Pattern.compile("[0-9a-f]{24}");

    public FactScope {
        Objects.requireNonNull(owner, "owner");
        if (folder == null || !HASH.matcher(folder).matches()) {
            throw new IllegalArgumentException("not a scope's folder: " + folder);
        }
    }
}
