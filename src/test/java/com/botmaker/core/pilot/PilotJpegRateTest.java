// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.pilot;

import com.botmaker.core.pilot.PilotWakeTest.CountingTransport;
import com.botmaker.core.pilot.PilotWakeTest.IdleRuns;
import com.botmaker.core.pilot.transport.TransportKind;
import com.botmaker.core.runview.PilotFakes;
import com.botmaker.core.runview.RunRoute;
import com.botmaker.core.runview.RunRoutes;
import com.botmaker.core.runview.RunViews;
import com.botmaker.core.runview.RunViewsTest;
import com.botmaker.core.runview.TargetCapture;
import com.botmaker.plugin.api.StudioPlugin;
import com.botmaker.shared.capture.NativeControllerFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What the frame loop does over the relay: the JPEG push is held to 3 a second, and the loop itself, which also follows
 * the video, the host's pause and the overlays, keeps its own pace (ruling R20).
 */
class PilotJpegRateTest {

    private final AtomicInteger ticks = new AtomicInteger();
    private final AtomicInteger grabs = new AtomicInteger();
    private PilotServer server;
    private WebSocket phone;

    @BeforeEach
    void noRealInput() {
        NativeControllerFactory.setForTesting(new PilotFakes.RecordingController());
        RunViewsTest.Shows.open = false;
    }

    @AfterEach
    void tearDown() {
        if (phone != null) phone.abort();
        if (server != null) server.close();
        NativeControllerFactory.setForTesting(null);
        RunViewsTest.Shows.open = true;
    }

    /** A server with a phone connected, a capture that counts its grabs, and a route that counts the loop's ticks. */
    private void serve(TransportKind kind) throws Exception {
        IdleRuns runs = new IdleRuns();
        List<StudioPlugin> bound = List.of(new RunViewsTest.Plugin());
        RunViews views = new RunViews(() -> bound, null, Runnable::run, () -> { });
        // Each tick of a stage a phone watches asks the routes for the current one, and so for the session, once.
        RunRoutes routes = new RunRoutes(() -> {
            ticks.incrementAndGet();
            return null;
        }, views::shown, serial -> null);
        TargetCapture picture = new TargetCapture(null) {
            @Override public Resolved resolve(RunRoute route) {
                grabs.incrementAndGet();
                return new Resolved(route, new Capture(new BufferedImage(32, 20, BufferedImage.TYPE_INT_RGB),
                        0, 0, 32, 20));
            }
        };
        server = new PilotServer(runs, views, routes, picture, new PilotControlService(runs), PairingStore.inMemory(),
                PilotRuns.NONE);
        PilotServer.Endpoint endpoint = server.start("127.0.0.1");
        server.attach(new CountingTransport(kind));
        phone = HttpClient.newHttpClient().newWebSocketBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .buildAsync(URI.create("ws://127.0.0.1:" + endpoint.port() + "/ws?token=" + endpoint.token()),
                        new WebSocket.Listener() {
                            @Override public CompletionStage<?> onText(WebSocket w, CharSequence data, boolean last) {
                                w.request(1);
                                return null;
                            }

                            @Override public CompletionStage<?> onBinary(WebSocket w, java.nio.ByteBuffer data,
                                                                         boolean last) {
                                w.request(1);
                                return null;
                            }
                        })
                .get(5, TimeUnit.SECONDS);
        await(() -> grabs.get() > 0, "the phone is shown a picture");
    }

    private static void await(BooleanSupplier condition, String what) throws InterruptedException {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > end) throw new AssertionError("timed out: " + what);
            Thread.sleep(10);
        }
    }

    /** Pushes and ticks counted over {@code seconds} of real time: a rate has no marker but the clock. */
    private int[] measure(double seconds) throws InterruptedException {
        int grabsBefore = grabs.get();
        int ticksBefore = ticks.get();
        long started = System.nanoTime();
        Thread.sleep((long) (seconds * 1000));
        double elapsed = (System.nanoTime() - started) / 1e9;
        return new int[]{grabs.get() - grabsBefore, ticks.get() - ticksBefore, (int) Math.ceil(elapsed)};
    }

    @Test
    void relayJpegPushIsAtMostThreeASecondWhileTheLoopStaysFast() throws Exception {
        serve(TransportKind.RELAY);

        int[] seen = measure(2);
        int pushes = seen[0];
        int loops = seen[1];
        int seconds = seen[2];

        assertTrue(pushes >= 1, "the phone is still shown pictures");
        assertTrue(pushes <= 3 * seconds + 1, pushes + " pictures in " + seconds + " s is more than 3 a second");
        assertTrue(loops >= 4 * pushes, "the loop made " + loops + " rounds for " + pushes
                + " pictures: it must not be slowed to the picture rate");
    }

    /** The control: every other way keeps the full rate, so the cap above is the relay's and not the test's. */
    @Test
    void otherWaysKeepTheFullJpegRate() throws Exception {
        serve(TransportKind.LAN);

        int[] seen = measure(1);

        assertTrue(seen[0] >= 10, seen[0] + " pictures in a second is not the full rate");
    }
}
