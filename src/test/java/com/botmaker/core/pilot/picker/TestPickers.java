// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.pilot.picker;

import com.botmaker.core.run.variant.Variants;

import java.util.concurrent.TimeUnit;

/** {@link Pickers} whose programs draw nothing, for a test that only needs some offered. */
public final class TestPickers {

    private TestPickers() {}

    public static Pickers fake(Variants.Libraries libraries) {
        return new Pickers(FakePicker.PROGRAM, libraries, () -> TimeUnit.NANOSECONDS.toMillis(System.nanoTime()));
    }
}
