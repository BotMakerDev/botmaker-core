// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.pilot;

import com.botmaker.core.run.claims.StoredStatus;

import java.time.Duration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;

/**
 * Which asks and waits the phones already know, so each wakes them once. A wake that did not go (the cap of one a
 * minute, a link that is down) is tried again at the next read, while what it was for is still open. Not thread-safe:
 * the pilot uses it under its runs' lock.
 */
final class PilotWakes {

    /** How long a wait may be gone and come back as the same one: a run tells it works while a frame shows no screen. */
    static final Duration GONE = Duration.ofSeconds(30);

    /** A run waiting on its user, as one plugin's card says it in {@code words}. */
    record Wait(String run, String plugin, String words) {
        static Wait of(String run, String plugin, StoredStatus status) {
            return new Wait(run, plugin, status.words());
        }
    }

    /**
     * What the phones are shown now that needs the user.
     *
     * @param asks  the ids of the open asks
     * @param waits each wait and its first picture's caption, which is what the user needs off the screen (the number
     *              to tap); "" when it has none, or when the look could not read it
     */
    record NeedsUser(Set<Long> asks, Map<Wait, String> waits) {
        static final NeedsUser NOTHING = new NeedsUser(Set.of(), Map.of());
    }

    /** A wait the phones know: the last caption read, and when it was last shown. */
    private record Known(String caption, long at) {
        /** Whether {@code now} is this caption, or one of the two was not read. */
        boolean says(String now) {
            return now.isEmpty() || caption.isEmpty() || caption.equals(now);
        }
    }

    private final LongSupplier nanos;
    private final Set<Long> asks = new HashSet<>();
    private final Map<Wait, Known> waits = new HashMap<>();

    /** @param nanos the clock, like {@link System#nanoTime}; a test steps its own */
    PilotWakes(LongSupplier nanos) {
        this.nanos = nanos;
    }

    /**
     * Takes one read of what needs the user, and asks {@code wake} when it holds something the phones do not know.
     *
     * @param watched whether a phone is connected, which sees it all without a wake
     * @param wake    wakes the phones; false when no wake went
     */
    void read(NeedsUser needed, boolean watched, BooleanSupplier wake) {
        long now = nanos.getAsLong();
        asks.retainAll(needed.asks());
        waits.values().removeIf(known -> now - known.at() > GONE.toNanos());
        boolean fresh = !asks.containsAll(needed.asks())
                || !needed.waits().entrySet().stream().allMatch(wait -> knows(wait.getKey(), wait.getValue()));
        boolean told = !fresh || watched || wake.getAsBoolean();
        if (told) asks.addAll(needed.asks());
        needed.waits().forEach((wait, caption) -> {
            if (!told && !knows(wait, caption)) return;
            Known before = waits.get(wait);
            waits.put(wait, new Known(caption.isEmpty() && before != null ? before.caption() : caption, now));
        });
    }

    private boolean knows(Wait wait, String caption) {
        Known known = waits.get(wait);
        return known != null && known.says(caption);
    }
}
