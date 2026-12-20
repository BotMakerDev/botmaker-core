// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.pilot;

import com.botmaker.core.event.CoreEvent;
import com.botmaker.core.pilot.transport.PilotTransport;
import com.botmaker.core.pilot.transport.TransportKind;
import com.botmaker.core.runview.PilotFakes;
import com.botmaker.core.runview.RunRoutes;
import com.botmaker.core.runview.RunViews;
import com.botmaker.core.runview.RunViewsTest;
import com.botmaker.core.runview.TargetCapture;
import com.botmaker.plugin.api.Runs;
import com.botmaker.plugin.api.StudioPlugin;
import com.botmaker.plugin.api.TraceLine;
import com.botmaker.shared.capture.NativeControllerFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The pilot wakes sleeping phones, through its transport, when a run asks a question a phone could answer and no phone
 * is connected: a phone with its app hidden closes its socket, so "watching" is a connected client (ruling R19).
 */
class PilotWakeTest {

    private static final class IdleRuns implements Runs {
        @Override public void start() { }
        @Override public void stop() { }
        @Override public boolean isRunning() { return false; }
        @Override public OptionalLong pid() { return OptionalLong.empty(); }
        @Override public AutoCloseable onStateChanged(Consumer<Boolean> l) { return () -> { }; }
        @Override public AutoCloseable onTelemetry(Consumer<byte[]> l) { return () -> { }; }
        @Override public AutoCloseable onTrace(Consumer<TraceLine> l) { return () -> { }; }
    }

    /** A relay-kind transport that only counts the wakes it is asked for. */
    private static final class CountingTransport implements PilotTransport {
        final AtomicInteger wakes = new AtomicInteger();

        @Override public TransportKind kind() { return TransportKind.RELAY; }
        @Override public Availability available() { return Availability.yes(); }
        @Override public String bindHost() { return "127.0.0.1"; }
        @Override public Opened open(int port) { return Opened.at("http://127.0.0.1:" + port); }
        @Override public void wake() { wakes.incrementAndGet(); }
        @Override public void close() { }
    }

    /** The asks the open project holds, which a test changes. */
    private final AtomicReference<List<CoreEvent.InputAsked>> asks = new AtomicReference<>(List.of());
    private final CountingTransport transport = new CountingTransport();
    private PilotServer server;
    private PilotServer.Endpoint endpoint;
    private WebSocket phone;

    @BeforeEach
    void setUp() {
        NativeControllerFactory.setForTesting(new PilotFakes.RecordingController());
        RunViewsTest.Shows.open = false;
        Runs runs = new IdleRuns();
        List<StudioPlugin> bound = List.of(new RunViewsTest.Plugin());
        RunViews views = new RunViews(() -> bound, null, Runnable::run, () -> { });
        PilotRuns listing = new PilotRuns() {
            @Override public List<Listed> live() { return List.of(); }
            @Override public Optional<String> viewed() { return Optional.empty(); }
            @Override public List<CoreEvent.InputAsked> asks() { return asks.get(); }
        };
        server = new PilotServer(runs, views, new RunRoutes(() -> null, views::shown, serial -> null),
                new TargetCapture(null), new PilotControlService(runs), PairingStore.inMemory(), listing);
        endpoint = server.start("127.0.0.1");
        server.attach(transport);
    }

    @AfterEach
    void tearDown() {
        if (phone != null) phone.abort();
        server.close();
        NativeControllerFactory.setForTesting(null);
        RunViewsTest.Shows.open = true;
    }

    private static CoreEvent.InputAsked ask(long id) {
        return new CoreEvent.InputAsked(id, "text", "Code?", List.of(), 0, "", "", null);
    }

    private static void await(BooleanSupplier condition, String what) throws InterruptedException {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > end) throw new AssertionError("timed out: " + what);
            Thread.sleep(10);
        }
    }

    private void connectPhone() throws Exception {
        phone = HttpClient.newHttpClient().newWebSocketBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .buildAsync(URI.create("ws://127.0.0.1:" + endpoint.port() + "/ws?token=" + endpoint.token()),
                        new WebSocket.Listener() {
                            @Override public CompletionStage<?> onText(WebSocket w, CharSequence data, boolean last) {
                                w.request(1);
                                return null;
                            }
                        })
                .get(5, TimeUnit.SECONDS);
        await(() -> server.connected().size() == 1, "the phone is connected");
    }

    /** Attached over the relay, the server frames and encodes for the relay's cap, not the full rate. */
    @Test
    void attachingTheRelayLowersTheServersLimits() {
        assertEquals(PilotLimits.of(TransportKind.RELAY), server.limits());
    }

    @Test
    void askWithNoPhoneWakes() throws Exception {
        asks.set(List.of(ask(1)));

        await(() -> transport.wakes.get() == 1, "the transport is asked to wake the phones");
        Thread.sleep(2500);   // two more reads of the registry: the same ask wakes nobody again
        assertEquals(1, transport.wakes.get());
    }

    @Test
    void askWhilePhoneWatchingDoesNotWake() throws Exception {
        connectPhone();

        asks.set(List.of(ask(1)));
        Thread.sleep(2500);   // two reads of the registry at least

        assertEquals(0, transport.wakes.get(), "a connected phone sees the question itself");
    }

    @Test
    void askOfAValueOnlyThePcCanTypeWakesNobody() throws Exception {
        asks.set(List.of(new CoreEvent.InputAsked(1, "value", "How long?", List.of(), -1, "", "", null,
                "java.time.Duration", "")));
        Thread.sleep(2500);

        assertEquals(0, transport.wakes.get(), "a phone is never shown this ask, so it is not woken for it");
    }
}
