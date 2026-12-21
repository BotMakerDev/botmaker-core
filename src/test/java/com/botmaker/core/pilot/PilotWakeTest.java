// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.pilot;

import com.botmaker.core.event.CoreEvent;
import com.botmaker.core.pilot.transport.PilotTransport;
import com.botmaker.core.pilot.transport.TransportKind;
import com.botmaker.core.run.claims.StoredStatus;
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
import java.util.Map;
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
 * The pilot wakes sleeping phones, through its transport, when a run asks a question a phone could answer, or waits on
 * its user, and no phone is connected: a phone with its app hidden closes its socket, so "watching" is a connected client (ruling R19).
 *
 * <p>Absence is shown by a marker, not a sleep: the server reads the registry once a second, and each test waits for
 * the read of the asks to be seen again after the ask was set before it asserts that nothing was sent.
 */
class PilotWakeTest {

    static final class IdleRuns implements Runs {
        @Override public void start() { }
        @Override public void stop() { }
        @Override public boolean isRunning() { return false; }
        @Override public OptionalLong pid() { return OptionalLong.empty(); }
        @Override public AutoCloseable onStateChanged(Consumer<Boolean> l) { return () -> { }; }
        @Override public AutoCloseable onTelemetry(Consumer<byte[]> l) { return () -> { }; }
        @Override public AutoCloseable onTrace(Consumer<TraceLine> l) { return () -> { }; }
    }

    /** A transport of {@code kind} that only counts the wakes it is asked for. */
    static final class CountingTransport implements PilotTransport {
        final TransportKind kind;
        final AtomicInteger wakes = new AtomicInteger();

        CountingTransport(TransportKind kind) {
            this.kind = kind;
        }

        @Override public TransportKind kind() { return kind; }
        @Override public Availability available() { return Availability.yes(); }
        @Override public String bindHost() { return "127.0.0.1"; }
        @Override public Opened open(int port) { return Opened.at("http://127.0.0.1:" + port); }
        @Override public boolean wake() { wakes.incrementAndGet(); return true; }
        @Override public void close() { }
    }

    /** The asks the open project holds, which a test changes. */
    private final AtomicReference<List<CoreEvent.InputAsked>> asks = new AtomicReference<>(List.of());
    /** The live runs' statuses by run and plugin, which a test changes. */
    private final AtomicReference<Map<String, Map<String, StoredStatus>>> statuses = new AtomicReference<>(Map.of());
    /** How often the server read the asks and the live runs: the marker that it looked. */
    private final AtomicInteger asksRead = new AtomicInteger();
    private final AtomicInteger liveRead = new AtomicInteger();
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
            @Override public List<Listed> live() {
                liveRead.incrementAndGet();
                return statuses.get().keySet().stream().map(run -> new Listed(run, "Bot", 0)).toList();
            }
            @Override public Optional<String> viewed() { return Optional.empty(); }
            @Override public Map<String, Map<String, StoredStatus>> statuses() { return statuses.get(); }
            @Override public List<CoreEvent.InputAsked> asks() { asksRead.incrementAndGet(); return asks.get(); }
        };
        server = new PilotServer(runs, views, new RunRoutes(() -> null, views::shown, serial -> null),
                new TargetCapture(null), new PilotControlService(runs), PairingStore.inMemory(), listing);
        endpoint = server.start("127.0.0.1");
    }

    @AfterEach
    void tearDown() {
        if (phone != null) phone.abort();
        server.close();
        NativeControllerFactory.setForTesting(null);
        RunViewsTest.Shows.open = true;
    }

    private CountingTransport attach(TransportKind kind) {
        CountingTransport transport = new CountingTransport(kind);
        server.attach(transport);
        return transport;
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

    /** Waits until the server read the asks twice more: one of the two began after this call, so it saw them as set. */
    private void awaitTwoReads() throws InterruptedException {
        int seen = asksRead.get();
        await(() -> asksRead.get() >= seen + 2, "the server read the asks again");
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
        attach(TransportKind.RELAY);

        assertEquals(PilotLimits.of(TransportKind.RELAY), server.limits());
    }

    @Test
    void askWithNoPhoneWakes() throws Exception {
        CountingTransport transport = attach(TransportKind.RELAY);
        asks.set(List.of(ask(1)));

        await(() -> transport.wakes.get() == 1, "the transport is asked to wake the phones");
        awaitTwoReads();   // the same ask, read again: it wakes nobody twice
        assertEquals(1, transport.wakes.get());
    }

    @Test
    void askWhilePhoneWatchingDoesNotWake() throws Exception {
        CountingTransport transport = attach(TransportKind.RELAY);
        connectPhone();

        asks.set(List.of(ask(1)));
        awaitTwoReads();

        assertEquals(0, transport.wakes.get(), "a connected phone sees the question itself");
    }

    @Test
    void askOfAValueOnlyThePcCanTypeWakesNobody() throws Exception {
        CountingTransport transport = attach(TransportKind.RELAY);
        asks.set(List.of(new CoreEvent.InputAsked(1, "value", "How long?", List.of(), -1, "", "", null,
                "java.time.Duration", "")));
        awaitTwoReads();

        assertEquals(0, transport.wakes.get(), "a phone is never shown this ask, so it is not woken for it");
    }

    /** The server asks the transport for each new question; the once-a-minute cap is the transport's. */
    @Test
    void aDifferentAskAfterTheFirstWasAnsweredWakesAgain() throws Exception {
        CountingTransport transport = attach(TransportKind.RELAY);
        asks.set(List.of(ask(1)));
        await(() -> transport.wakes.get() == 1, "the first ask wakes");

        asks.set(List.of());   // answered
        awaitTwoReads();
        asks.set(List.of(ask(2)));

        await(() -> transport.wakes.get() == 2, "the second ask wakes again");
    }

    /** Run {@code run} waits on its user or not, as the SDK tells it: a fixed sentence, the number its cut's caption. */
    private void tells(String run, String number, boolean waits) {
        statuses.set(Map.of(run, Map.of("g:plugin", new StoredStatus("Tap the number on your phone.", 0, 0, List.of(),
                List.of(new StoredStatus.Shot("cut.png", number)), waits, System.currentTimeMillis()))));
    }

    /** A run may wait on its user with no question to answer: "tap 45 on your phone". */
    @Test
    void aRunThatWaitsOnItsUserWakesOnce() throws Exception {
        CountingTransport transport = attach(TransportKind.RELAY);
        tells("r1", "Tap 45", true);

        await(() -> transport.wakes.get() == 1, "the wait wakes the phones");
        tells("r1", "Tap 45", true);   // told again, the same words at a later time
        awaitTwoReads();
        assertEquals(1, transport.wakes.get());
    }

    @Test
    void aWaitWithOtherWordsAndAWaitOfAnotherRunWakeAgain() throws Exception {
        CountingTransport transport = attach(TransportKind.RELAY);
        tells("r1", "Tap 45", true);
        await(() -> transport.wakes.get() == 1, "the first wait wakes");

        tells("r1", "Tap 12", true);
        await(() -> transport.wakes.get() == 2, "the resent number wakes again");

        tells("r2", "Tap 12", true);
        await(() -> transport.wakes.get() == 3, "another run's wait wakes too");
    }

    @Test
    void aStatusThatDoesNotWaitWakesNobody() throws Exception {
        CountingTransport transport = attach(TransportKind.RELAY);
        tells("r1", "Signing in", false);
        awaitTwoReads();

        assertEquals(0, transport.wakes.get());
    }

    @Test
    void aWaitWhilePhoneWatchingDoesNotWake() throws Exception {
        CountingTransport transport = attach(TransportKind.RELAY);
        connectPhone();
        tells("r1", "Tap 45", true);
        awaitTwoReads();

        assertEquals(0, transport.wakes.get(), "a connected phone sees the card itself");
    }

    /** Only a way that can push reads the registry with no phone there; every other way keeps to its phones. */
    @Test
    void aServerOfAnotherWayWithNoPhoneNeitherPollsNorWakes() throws Exception {
        CountingTransport transport = attach(TransportKind.LAN);
        asks.set(List.of(ask(1)));

        // Not reading is an absence, so it has no marker; two and a half seconds are two reads that did not happen.
        Thread.sleep(2500);
        assertEquals(0, asksRead.get(), "no phone and no push: the registry is not read");
        assertEquals(0, liveRead.get());
        assertEquals(0, transport.wakes.get());

        connectPhone();   // control: with a phone the registry is read
        await(() -> liveRead.get() > 0, "the registry is read for a connected phone");
        assertEquals(0, transport.wakes.get(), "and the phone sees the question itself");
    }
}
