// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.plugin.chainfixture;

/** A plugin value of factories and links, which no plugin declares a factory for. */
public record Step(String press, String then, boolean unmet) {

    public static Step press(String input) {
        return new Step(input, null, false);
    }

    public Step then(String next) {
        return new Step(press, next, unmet);
    }

    public Step ifUnmet() {
        return new Step(press, then, true);
    }
}
