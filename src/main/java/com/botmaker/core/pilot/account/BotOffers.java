// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.pilot.account;

import com.botmaker.core.sharing.GalleryEntry;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

/**
 * The bots sent to this PC from the website that wait for the user (spec {@code 2026-12-21-website-account-design.md}):
 * the last offer of each repository, for {@link #KEPT} at most, kept in the core so a Studio that starts later still
 * hears it. Held in memory only: a core restart forgets them, as the website's "Sent" promised no more.
 */
public final class BotOffers {

    /** How long an offer waits. */
    public static final Duration KEPT = Duration.ofHours(24);

    private record Waiting(BotOffer offer, Instant at) {
    }

    private final Clock clock;
    // Guarded by this; by repository, lower case, oldest first.
    private final Map<String, Waiting> waiting = new LinkedHashMap<>();
    private final List<Consumer<BotOffer>> listeners = new ArrayList<>();

    public BotOffers(Clock clock) {
        this.clock = clock;
    }

    /** Offers {@code bot}, replacing an earlier offer of the same repository, and tells every listener. */
    public synchronized void offer(GalleryEntry bot) {
        BotOffer offer = new BotOffer(bot.slug(), bot.name(), bot.owner(), bot.rank());
        String key = key(offer.repo());
        waiting.remove(key);
        waiting.put(key, new Waiting(offer, clock.instant()));
        // Told under the lock, so a listener that joins meanwhile hears it once: in its pending list or here.
        for (Consumer<BotOffer> listener : List.copyOf(listeners)) listener.accept(offer);
    }

    /** The offers still waiting, oldest first; those older than {@link #KEPT} are dropped. */
    public synchronized List<BotOffer> pending() {
        Instant oldest = clock.instant().minus(KEPT);
        waiting.values().removeIf(w -> w.at().isBefore(oldest));
        return waiting.values().stream().map(Waiting::offer).toList();
    }

    /** Lets the offer of {@code repo} go (opened or declined); nothing when none waits. */
    public synchronized void dismiss(String repo) {
        if (repo != null) waiting.remove(key(repo));
    }

    /** Tells {@code listener} the offers waiting now, then each new one, until the returned handle is closed. */
    public synchronized AutoCloseable listen(Consumer<BotOffer> listener) {
        pending().forEach(listener);
        listeners.add(listener);
        return () -> {
            synchronized (BotOffers.this) {
                listeners.remove(listener);
            }
        };
    }

    private static String key(String repo) {
        return repo.toLowerCase(Locale.ROOT);
    }
}
