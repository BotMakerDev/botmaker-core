// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.pilot;

import com.botmaker.core.pilot.transport.TransportKind;
import com.botmaker.session.Preview;

/**
 * How much picture the pilot sends over a way: the H.264 encode's longest edge and frame rate, and the least time
 * between two JPEG pictures.
 *
 * <p>The relay carries about 3 Mbit/s a phone. The session's {@code openVideoStream(maxEdge, fps, sink)} takes no bitrate
 * (ruling R5: its API stays), so on the relay the encode is made smaller and slower instead: 960 px and 15 fps. The JPEG
 * path goes at 3 fps. Every other way keeps what it always had.
 *
 * @param videoEdge     longest edge of the encoded picture, in pixels
 * @param videoFps      frames a second of the encode
 * @param framePeriodMs the least time between two JPEG pictures pushed for one stage, <b>not</b> the period of the frame
 *                      loop (ruling R20): the loop keeps its own rate, because it also follows the video, the host's
 *                      pause and the overlays. 0 is no gap beyond the loop's own, a picture on every round.
 */
record PilotLimits(int videoEdge, int videoFps, long framePeriodMs) {

    static final int RELAY_VIDEO_EDGE = 960;
    static final int RELAY_VIDEO_FPS = 15;
    static final int RELAY_JPEG_FPS = 3;

    /** What every way but the relay gets: the full picture at the loop's rate, {@link PilotServer#FRAME_FPS}. */
    static final PilotLimits FULL = new PilotLimits(Preview.MAX_EDGE, PilotServer.FRAME_FPS, 0);

    static PilotLimits of(TransportKind kind) {
        return kind == TransportKind.RELAY
                ? new PilotLimits(RELAY_VIDEO_EDGE, RELAY_VIDEO_FPS, 1000L / RELAY_JPEG_FPS)
                : FULL;
    }
}
