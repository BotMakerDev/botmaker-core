// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.pilot.account;

import com.botmaker.core.sharing.GalleryEntry;
import com.botmaker.core.sharing.PublisherRank;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The offers waiting in the core: one per repository, 24 h at most, the waiting ones told to a new listener first. */
class BotOffersTest {

    /** A clock the test moves. */
    private static final class Moving extends Clock {
        Instant now = Instant.parse("2026-12-21T08:00:00Z");

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    private static final GalleryEntry SWORD = new GalleryEntry("Sword x Staff", "LiQiyeDev", "SwordXStaff", "", List.of());
    private static final GalleryEntry SIGN_IN = new GalleryEntry("Google sign-in", "LiQiyeDev", "GoogleSignIn", "", List.of());
    private static final BotOffer SWORD_OFFER =
            new BotOffer("LiQiyeDev/SwordXStaff", "Sword x Staff", "LiQiyeDev", PublisherRank.COMMUNITY);

    private final Moving clock = new Moving();
    private final BotOffers offers = new BotOffers(clock);

    @Test
    void aListedBotIsOffered() {
        offers.offer(SWORD);
        assertEquals(List.of(SWORD_OFFER), offers.pending());
    }

    @Test
    void sameRepoTwiceIsOneOfferTheLatest() {
        offers.offer(SWORD);
        offers.offer(SIGN_IN);
        clock.now = clock.now.plusSeconds(60);
        offers.offer(SWORD);

        assertEquals(List.of("LiQiyeDev/GoogleSignIn", "LiQiyeDev/SwordXStaff"),
                offers.pending().stream().map(BotOffer::repo).toList(), "one each, the latest last");
    }

    @Test
    void offerOlderThan24hIsGone() {
        offers.offer(SWORD);
        clock.now = clock.now.plus(BotOffers.KEPT).minusSeconds(1);
        assertEquals(1, offers.pending().size());
        clock.now = clock.now.plus(Duration.ofSeconds(2));
        assertTrue(offers.pending().isEmpty());
    }

    @Test
    void watcherGetsWaitingOffersFirstThenNewOnes() throws Exception {
        offers.offer(SWORD);
        List<BotOffer> heard = new ArrayList<>();
        AutoCloseable stop = offers.listen(heard::add);
        offers.offer(SIGN_IN);
        stop.close();
        offers.offer(SWORD);

        assertEquals(List.of("LiQiyeDev/SwordXStaff", "LiQiyeDev/GoogleSignIn"),
                heard.stream().map(BotOffer::repo).toList(), "nothing after close");
    }

    @Test
    void dismissedOfferNoLongerWaits() {
        offers.offer(SWORD);
        offers.dismiss("liqiyedev/swordxstaff");
        offers.dismiss("never/sent");
        assertTrue(offers.pending().isEmpty());
    }
}
