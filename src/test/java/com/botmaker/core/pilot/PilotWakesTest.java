// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.pilot;

import com.botmaker.core.pilot.PilotWakes.NeedsUser;
import com.botmaker.core.pilot.PilotWakes.Wait;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** What {@link PilotWakes} asks a wake for, on a clock the test steps. */
class PilotWakesTest {

    private static final Wait TAP = new Wait("r1", "g:plugin", "Tap the number on your phone.");

    private long now;
    private int asked;
    private boolean goes = true;
    private final PilotWakes wakes = new PilotWakes(() -> now);

    private void read(NeedsUser needed, boolean watched) {
        now += Duration.ofSeconds(1).toNanos();
        wakes.read(needed, watched, () -> {
            asked++;
            return goes;
        });
    }

    private void waits(String caption) {
        read(new NeedsUser(Set.of(), Map.of(TAP, caption)), false);
    }

    private void nothingFor(Duration time) {
        now += time.toNanos();
        read(NeedsUser.NOTHING, false);
    }

    @Test
    void aWaitGoneForABlankFrameIsTheSameWait() {
        waits("45");
        nothingFor(Duration.ofSeconds(3));
        waits("45");

        assertEquals(1, asked);
    }

    @Test
    void aWaitBackAfterALongWhileWakesAgain() {
        waits("45");
        nothingFor(PilotWakes.GONE);
        waits("45");

        assertEquals(2, asked);
    }

    @Test
    void aCaptionNotReadIsNoNewWait() {
        waits("");
        waits("45");
        waits("");
        waits("45");
        assertEquals(1, asked, "the number read late, or lost for a frame");

        waits("");
        waits("12");
        assertEquals(2, asked, "the number changed behind the frame that lost it");
    }

    @Test
    void aWakeThatDidNotGoIsAskedAgainWhileTheWaitIsOpen() {
        goes = false;
        waits("45");
        waits("45");
        assertEquals(2, asked);

        goes = true;
        waits("45");
        waits("45");
        assertEquals(3, asked, "sent once it could go, then known");
    }

    @Test
    void aNumberResentInsideTheCapIsSentLater() {
        waits("45");
        goes = false;
        waits("12");
        waits("12");
        goes = true;
        waits("12");
        waits("12");

        assertEquals(4, asked);
    }

    @Test
    void aWakeThatDidNotGoIsDroppedWithItsReason() {
        goes = false;
        read(new NeedsUser(Set.of(1L), Map.of()), false);
        read(NeedsUser.NOTHING, false);

        assertEquals(1, asked);
    }

    private static final NeedsUser BOTH = new NeedsUser(Set.of(1L), Map.of(TAP, "45"));

    /** Reads {@code needed} each second for {@code time}, with no phone connected. */
    private void alone(NeedsUser needed, Duration time) {
        for (long second = 0; second < time.toSeconds(); second++) read(needed, false);
    }

    @Test
    void whatAConnectedPhoneSawWakesNobodyWhenItHasJustLeft() {
        read(BOTH, true);
        alone(BOTH, PilotWakes.AWAY.minusSeconds(1));

        assertEquals(0, asked);
    }

    @Test
    void whatAConnectedPhoneSawWakesOnceWhenItStaysAway() {
        read(BOTH, true);
        alone(BOTH, PilotWakes.AWAY.multipliedBy(3));

        assertEquals(1, asked);
    }

    @Test
    void aPhoneThatCameBackAndLeftAgainIsNotWokenTwice() {
        read(BOTH, true);
        alone(BOTH, PilotWakes.AWAY.plusSeconds(1));
        read(BOTH, true);
        alone(BOTH, PilotWakes.AWAY.plusSeconds(1));

        assertEquals(1, asked);
    }

    @Test
    void whatAPhoneSawAnsweredWhileItIsAwayWakesNobody() {
        read(BOTH, true);
        alone(NeedsUser.NOTHING, PilotWakes.AWAY.multipliedBy(2));

        assertEquals(0, asked);
    }

    @Test
    void aNumberResentWhileThePhoneIsAwayWakesAtOnce() {
        read(BOTH, true);
        waits("12");

        assertEquals(1, asked);
    }
}
