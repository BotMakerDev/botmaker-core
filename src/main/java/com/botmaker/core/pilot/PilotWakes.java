// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.pilot;

import com.botmaker.core.run.claims.StoredStatus;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;

/**
 * Which asks and waits the phones already know, so each wakes them once. One a connected phone saw wakes too, when it is
 * still open once no phone has been there for {@link #AWAY}. A wake that did not go (the cap of one a minute, a link
 * that is down) is tried again at the next read, while what it was for is still open. Not thread-safe: the pilot uses
 * it under its runs' lock.
 */
final class PilotWakes {

    /** How long a wait may be gone and come back as the same one: a run tells it works while a frame shows no screen. */
    static final Duration GONE = Duration.ofSeconds(30);

    /**
     * How long after the last phone left what it saw is taken as left undone: time to look a code up in another app, or
     * for a dropped connection to come back.
     */
    static final Duration AWAY = Duration.ofMinutes(1);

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

    /** What the phones have of an ask or a wait. */
    private sealed interface Told {
        /** A wake went for it: it never wakes again. */
        record Woken() implements Told { }

        /** A connected phone showed it, last at {@code at}. */
        record Seen(long at) implements Told { }
    }

    /** A wait the phones know: the last caption read, when it was last shown, and how they know it. */
    private record Known(String caption, long at, Told told) {
        /** Whether {@code now} is this caption, or one of the two was not read. */
        boolean says(String now) {
            return now.isEmpty() || caption.isEmpty() || caption.equals(now);
        }
    }

    private final LongSupplier nanos;
    private final Map<Long, Told> asks = new HashMap<>();
    private final Map<Wait, Known> waits = new HashMap<>();

    /** @param nanos the clock, like {@link System#nanoTime}; a test steps its own */
    PilotWakes(LongSupplier nanos) {
        this.nanos = nanos;
    }

    /**
     * Takes one read of what needs the user, and asks {@code wake} when it holds something the phones do not know, or
     * left undone.
     *
     * @param watched whether a phone is connected, which sees it all without a wake
     * @param wake    wakes the phones; false when no wake went
     */
    void read(NeedsUser needed, boolean watched, BooleanSupplier wake) {
        long now = nanos.getAsLong();
        asks.keySet().retainAll(needed.asks());
        waits.values().removeIf(known -> now - known.at() > GONE.toNanos());
        boolean due = needed.asks().stream().anyMatch(id -> isDue(asks.get(id), now))
                || needed.waits().entrySet().stream().anyMatch(wait -> isDue(toldOf(wait.getKey(), wait.getValue()), now));
        boolean woke = due && !watched && wake.getAsBoolean();
        for (long id : needed.asks()) {
            Told told = after(asks.get(id), watched, woke, now);
            if (told != null) asks.put(id, told);
        }
        needed.waits().forEach((wait, caption) -> {
            Told told = after(toldOf(wait, caption), watched, woke, now);
            if (told == null) return;
            Known before = waits.get(wait);
            waits.put(wait, new Known(caption.isEmpty() && before != null ? before.caption() : caption, now, told));
        });
    }

    /** Whether what the phones have as {@code told} (null: nothing) is worth a wake. */
    private static boolean isDue(Told told, long now) {
        return switch (told) {
            case null -> true;
            case Told.Woken woken -> false;
            case Told.Seen seen -> now - seen.at() >= AWAY.toNanos();
        };
    }

    /** What the phones have of it after this read; null when still nothing. */
    private static Told after(Told before, boolean watched, boolean woke, long now) {
        if (woke || before instanceof Told.Woken) return new Told.Woken();
        return watched ? new Told.Seen(now) : before;
    }

    /** What the phones have of {@code wait} with this caption: nothing when the caption is another one. */
    private Told toldOf(Wait wait, String caption) {
        Known known = waits.get(wait);
        return known != null && known.says(caption) ? known.told() : null;
    }
}
