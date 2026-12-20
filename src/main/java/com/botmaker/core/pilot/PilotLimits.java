// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.pilot;

import com.botmaker.core.pilot.transport.TransportKind;
import com.botmaker.session.Preview;

/**
 * How much picture the pilot sends over a way: the H.264 encode's longest edge and frame rate, and the period of the
 * JPEG loop.
 *
 * <p>The relay carries about 3 Mbit/s a phone. The session's {@code openVideoStream(maxEdge, fps, sink)} takes no bitrate
 * (ruling R5: its API stays), so on the relay the encode is made smaller and slower instead: 960 px and 15 fps. The JPEG
 * path goes at 3 fps. Every other way keeps what it always had.
 *
 * @param videoEdge     longest edge of the encoded picture, in pixels
 * @param videoFps      frames a second of the encode
 * @param framePeriodMs the least time between two ticks of the frame loop, which is what a JPEG frame waits for
 */
record PilotLimits(int videoEdge, int videoFps, long framePeriodMs) {

    static final int FULL_FPS = 24;
    static final int RELAY_VIDEO_EDGE = 960;
    static final int RELAY_VIDEO_FPS = 15;
    static final int RELAY_JPEG_FPS = 3;

    /** What every way but the relay gets. */
    static final PilotLimits FULL = new PilotLimits(Preview.MAX_EDGE, FULL_FPS, 1000L / FULL_FPS);

    static PilotLimits of(TransportKind kind) {
        return kind == TransportKind.RELAY
                ? new PilotLimits(RELAY_VIDEO_EDGE, RELAY_VIDEO_FPS, 1000L / RELAY_JPEG_FPS)
                : FULL;
    }
}
