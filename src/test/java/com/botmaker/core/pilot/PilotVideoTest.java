// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.pilot;

import com.botmaker.core.pilot.transport.TransportKind;
import com.botmaker.session.Capability;
import com.botmaker.session.Preview;
import com.botmaker.shared.capture.GenericWindow;
import com.botmaker.core.runview.PilotFakes.FakeSession;
import com.botmaker.core.runview.PilotFakes.RecordingController;
import org.junit.jupiter.api.Test;

import java.awt.Rectangle;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link PilotVideo}'s two answers to "what is being encoded, and is it still there".
 *
 * <p>Both matter because the H.264 path has no picture to inspect. A JPEG frame that is wrong is visibly
 * wrong; a stream aimed at the wrong drawable is a healthy encoder producing black, and a stream whose rect is
 * wrong is a correct picture whose taps land somewhere else entirely.
 */
class PilotVideoTest {

    private static FakeSession session(Rectangle screen) {
        FakeSession s = new FakeSession(new RecordingController(),
                new GenericWindow(1L, "Game", screen), null, Set.of(Capability.BACKGROUND_CLICK));
        s.screenRect = screen;
        return s;
    }

    /**
     * The gamescope shape: the session is 1920×1080 but the drawable with pixels on it is a window inset
     * inside that. The client fits its canvas to this rect and maps every tap through it.
     */
    @Test
    void theRectIsTheStreamsSurfaceNotTheSessionScreen() {
        FakeSession s = session(new Rectangle(0, 0, 1920, 1080));
        s.videoSurface = new Rectangle(307, 239, 1280, 661);

        try (PilotVideo video = new PilotVideo(1280, 24)) {
            video.follow(s, packet -> { });

            assertEquals(new Rectangle(307, 239, 1280, 661), video.rect());
            assertNotEquals(s.screen(), video.rect(), "assuming the screen would misplace taps by the offset");
        }
    }

    /** A session with nothing painted has no drawable to encode, and must not be handed one that is black. */
    @Test
    void aSessionWithNothingPaintedIsNotStreamed() {
        FakeSession s = session(new Rectangle(0, 0, 1920, 1080));
        s.videoSurface = null;

        try (PilotVideo video = new PilotVideo(1280, 24)) {
            assertFalse(video.follow(s, packet -> { }));
            assertFalse(video.live());
        }
    }

    /**
     * A decline is temporary — a game that has not mapped its window yet maps it a moment later — but it must
     * not become a per-tick retry in the meantime. Ten ticks inside the retry window cost one attempt.
     */
    @Test
    void aDeclineIsRetriedButNotEveryTick() {
        FakeSession s = session(new Rectangle(0, 0, 1920, 1080));
        s.videoSurface = null;

        try (PilotVideo video = new PilotVideo(1280, 24)) {
            for (int tick = 0; tick < 10; tick++) {
                video.follow(s, packet -> { });
            }

            assertEquals(1, s.videoOpens, "the frame loop runs at 24 fps — this cannot be one ffmpeg per tick");
        }
    }

    /**
     * The case the root grab never had: a launcher chain swaps its own window for the game's, so the surface
     * moves under a stream that was aimed at one drawable and cannot be re-aimed. The stream ends and reopens
     * on the new one, carrying the new rect — otherwise the client keeps fitting to a window that is gone.
     */
    @Test
    void aSurfaceThatMovesEndsTheStreamAndReopensOnTheNewOne() {
        FakeSession s = session(new Rectangle(0, 0, 1920, 1080));
        s.videoSurface = new Rectangle(0, 0, 640, 480);

        try (PilotVideo video = new PilotVideo(1280, 24)) {
            video.follow(s, packet -> { });
            assertEquals(1, s.videoOpens);

            s.videoSurface = new Rectangle(0, 0, 1920, 1080);   // the game replaced the launcher's window
            video.follow(s, packet -> { });

            assertEquals(2, s.videoOpens, "an encoder holding a destroyed drawable cannot be told to move");
            assertEquals(new Rectangle(0, 0, 1920, 1080), video.rect());
        }
    }

    /**
     * The relay carries about 3 Mbit/s a phone. The session's {@code openVideoStream(maxEdge, fps, sink)} has no
     * bitrate (ruling R5: the session API stays), so the relay's cap is a smaller picture at a lower rate, 960 px and
     * 15 fps, not a bitrate. This asserts those two numbers, and that a stream opens with them.
     */
    @Test
    void relayVideoCapsAt960And15fps() {
        PilotLimits relay = PilotLimits.of(TransportKind.RELAY);
        assertEquals(960, relay.videoEdge());
        assertEquals(15, relay.videoFps());

        FakeSession s = session(new Rectangle(0, 0, 1920, 1080));
        s.videoSurface = new Rectangle(0, 0, 1920, 1080);
        try (PilotVideo video = new PilotVideo(Preview.MAX_EDGE, 24)) {
            video.limit(relay.videoEdge(), relay.videoFps());
            video.follow(s, packet -> { });

            assertEquals(960, s.lastMaxEdge);
            assertEquals(15, s.lastFps);
        }
    }

    /** The other ways keep the picture they always had. */
    @Test
    void otherTransportsKeepFullVideoAndJpegRate() {
        for (TransportKind kind : new TransportKind[]{TransportKind.LAN, TransportKind.TAILNET, TransportKind.FUNNEL,
                TransportKind.QUICK_TUNNEL}) {
            PilotLimits limits = PilotLimits.of(kind);
            assertEquals(Preview.MAX_EDGE, limits.videoEdge(), kind.id());
            assertEquals(PilotServer.FRAME_FPS, limits.videoFps(), kind.id());
            assertEquals(0, limits.framePeriodMs(), kind.id() + ": a JPEG on every round of the loop");
        }
    }

    /** JPEG over the relay goes at 3 fps: a frame at most every third of a second. */
    @Test
    void relayJpegAtThreeFps() {
        assertTrue(PilotLimits.of(TransportKind.RELAY).framePeriodMs() >= 333);
    }

    /** A surface that has not moved must not restart the stream — the check runs on every one of 24 ticks. */
    @Test
    void anUnchangedSurfaceKeepsTheStreamRunning() {
        FakeSession s = session(new Rectangle(0, 0, 1920, 1080));
        s.videoSurface = new Rectangle(307, 239, 1280, 661);

        try (PilotVideo video = new PilotVideo(1280, 24)) {
            for (int tick = 0; tick < 10; tick++) {
                assertTrue(video.follow(s, packet -> { }) || tick == 0, "tick " + tick);
            }

            assertEquals(1, s.videoOpens);
        }
    }
}
