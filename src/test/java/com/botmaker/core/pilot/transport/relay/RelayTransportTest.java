// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.pilot.transport.relay;

import com.botmaker.core.event.CoreEvent;
import com.botmaker.core.pilot.PairingStore;
import com.botmaker.core.pilot.PilotBots;
import com.botmaker.core.pilot.PilotRuns;
import com.botmaker.core.pilot.PilotServer;
import com.botmaker.core.pilot.transport.PilotTransport;
import com.botmaker.core.pilot.transport.RelayTransport;
import com.botmaker.core.pilot.transport.TransportKind;
import com.botmaker.core.runview.PilotFakes;
import com.botmaker.core.runview.RunViews;
import com.botmaker.core.runview.RunViewsTest;
import com.botmaker.plugin.api.Runs;
import com.botmaker.plugin.api.StudioPlugin;
import com.botmaker.plugin.api.TraceLine;
import com.botmaker.shared.capture.NativeControllerFactory;
import org.eclipse.jetty.websocket.client.WebSocketClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.ServerSocket;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The relay transport against {@link FakeRelay}, a real {@link PilotServer} on loopback, and a {@link TestPhone}
 * built on {@link RelayCrypto#phoneSide}.
 */
class RelayTransportTest {

    /** Fast clocks: the backoff in milliseconds, so a test waits on futures, never on the real schedule. */
    private static final RelayClient.Timing FAST = new RelayClient.Timing(Duration.ofMillis(200),
            Duration.ofMillis(10), Duration.ofMillis(40), 10, Duration.ofSeconds(5));

    private static final Pattern LINK = Pattern.compile("#t=([^&]+)&k=(.+)$");

    /** A bot that never runs, and counts the starts a phone asks for. */
    private static final class CountedRuns implements Runs {
        final CountDownLatch started = new CountDownLatch(1);

        @Override public void start() { started.countDown(); }
        @Override public void stop() { }
        @Override public boolean isRunning() { return false; }
        @Override public OptionalLong pid() { return OptionalLong.empty(); }
        @Override public AutoCloseable onStateChanged(Consumer<Boolean> l) { return () -> { }; }
        @Override public AutoCloseable onTelemetry(Consumer<byte[]> l) { return () -> { }; }
        @Override public AutoCloseable onTrace(Consumer<TraceLine> l) { return () -> { }; }
    }

    @TempDir
    Path dir;

    private final CountedRuns runs = new CountedRuns();
    private FakeRelay relay;
    private PilotServer server;
    private final WebSocketClient phones = new WebSocketClient();
    private final List<AutoCloseable> closing = new ArrayList<>();

    @BeforeEach
    void setUp() throws Exception {
        NativeControllerFactory.setForTesting(new PilotFakes.RecordingController());
        RunViewsTest.Shows.open = false;
        relay = FakeRelay.start();
        phones.start();
    }

    @AfterEach
    void tearDown() throws Exception {
        for (AutoCloseable each : closing.reversed()) each.close();
        if (server != null) server.close();
        phones.stop();
        relay.close();
        NativeControllerFactory.setForTesting(null);
        RunViewsTest.Shows.open = true;
    }

    private RelayTransport transport(PairingStore store) {
        RelayTransport transport = new RelayTransport(relay.base(), store, FAST);
        closing.add(transport);
        return transport;
    }

    /** A real Pilot server on loopback, as the relay transport binds it. */
    private PilotServer.Endpoint pilotServer(PairingStore store) {
        return pilotServer(store, PilotRuns.NONE);
    }

    private PilotServer.Endpoint pilotServer(PairingStore store, PilotRuns listing) {
        List<StudioPlugin> bound = List.of(new RunViewsTest.Plugin());
        RunViews views = new RunViews(() -> bound, null, Runnable::run, () -> { });
        server = PilotServer.forProject(runs, views, dir, listing, PilotBots.NONE, store);
        return server.start("127.0.0.1");
    }

    /** The token and key from a pairing link's fragment. */
    private static String[] secretsOf(String link) {
        Matcher m = LINK.matcher(link);
        assertTrue(m.find(), "a pairing link carries t and k in its fragment");
        return new String[]{m.group(1), m.group(2)};
    }

    private static void await(BooleanSupplier condition, String what) throws InterruptedException {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > end) throw new AssertionError("timed out: " + what);
            Thread.sleep(10);
        }
    }

    /** A transport open onto a real server, and the link a phone scans. */
    private record Paired(RelayTransport transport, PilotServer.Endpoint endpoint, String pcId, String link) {}

    /** Open on both sides: a phone that comes before the relay has kept the PC's socket is told the PC is offline. */
    private Paired openPilot(PairingStore store) throws InterruptedException {
        PilotServer.Endpoint endpoint = pilotServer(store);
        RelayTransport transport = transport(store);
        assertEquals("127.0.0.1", transport.bindHost());
        PilotTransport.Opened opened = transport.open(endpoint.port());
        assertTrue(opened.ok(), "opened: " + opened.error());
        await(() -> relay.connected(store.relayId()), "the relay has the PC's socket");
        return new Paired(transport, endpoint, store.relayId(), transport.pairingLink(opened.baseUrl(), endpoint.token()));
    }

    @Test
    void phoneTalksToPilotServerThroughRelay() throws Exception {
        PairingStore store = PairingStore.inMemory();
        Paired pilot = openPilot(store);
        String[] secrets = secretsOf(pilot.link());
        assertEquals(pilot.endpoint().token(), secrets[0]);

        TestPhone phone = TestPhone.connect(phones, relay.base(), pilot.pcId(), Base64.getUrlDecoder().decode(secrets[1]));
        phone.sendToken(secrets[0]);

        String paired = phone.relayTexts.poll(10, TimeUnit.SECONDS);
        assertEquals("{\"type\":\"paired\",\"v\":1}", paired, "the PC confirmed the phone to the relay");
        assertNotNull(phone.nextText("runs"), "the server's runs message reaches the phone, sealed");
        await(() -> server.connected().size() == 1, "the phone shows as connected");

        // And the other way: a phone's command reaches the server.
        phone.sendText("{\"cmd\":\"start\"}");
        assertTrue(runs.started.await(10, TimeUnit.SECONDS), "the phone's start reached the server");
        assertFalse(phone.closed.isDone(), "a phone that paired stays connected");
        phone.close();
    }

    @Test
    void wrongKeyIsRefused() throws Exception {
        PairingStore store = PairingStore.inMemory();
        Paired pilot = openPilot(store);
        String[] secrets = secretsOf(pilot.link());
        byte[] wrong = new byte[32];

        TestPhone phone = TestPhone.connect(phones, relay.base(), pilot.pcId(), wrong);
        phone.sendToken(secrets[0]);

        assertEquals("1008 The PC refused", phone.closed.get(10, TimeUnit.SECONDS));
        assertNull(phone.relayTexts.poll(), "never paired");
        assertEquals(0, server.connected().size());
    }

    @Test
    void wrongTokenIsRefused() throws Exception {
        PairingStore store = PairingStore.inMemory();
        Paired pilot = openPilot(store);
        String[] secrets = secretsOf(pilot.link());

        TestPhone phone = TestPhone.connect(phones, relay.base(), pilot.pcId(), Base64.getUrlDecoder().decode(secrets[1]));
        phone.sendToken("not-the-token");

        assertEquals("1008 The PC refused", phone.closed.get(10, TimeUnit.SECONDS));
        assertNull(phone.relayTexts.poll(), "never paired");
    }

    @Test
    void replacedStopsReconnecting() throws Exception {
        PairingStore store = PairingStore.inMemory();
        RelayTransport first = transport(store);
        assertTrue(first.open(port()).ok());
        String pcId = store.relayId();

        RelayTransport second = transport(store);
        assertTrue(second.open(port()).ok(), "a second core with the same identity takes the PC's place");

        first.lost().toCompletableFuture().get(10, TimeUnit.SECONDS);
        // Ten backoffs' worth: a client that reconnected would have taken the place back by now.
        Thread.sleep(FAST.maxBackoff().toMillis() * FAST.maxFailures());
        assertEquals(2, relay.controlOpens(pcId), "the replaced client never dials again");
        assertTrue(relay.connected(pcId));
        assertFalse(second.lost().toCompletableFuture().isDone());
    }

    @Test
    void tenFailedReconnectsAreLost() throws Exception {
        PairingStore store = PairingStore.inMemory();
        RelayTransport transport = transport(store);
        assertTrue(transport.open(port()).ok());

        relay.close();

        transport.lost().toCompletableFuture().get(10, TimeUnit.SECONDS);
    }

    @Test
    void relayDownIsUnavailable() throws Exception {
        URI nowhere;
        try (ServerSocket free = new ServerSocket(0)) {
            nowhere = URI.create("http://127.0.0.1:" + free.getLocalPort());
        }
        RelayTransport transport = new RelayTransport(nowhere, PairingStore.inMemory(), FAST);
        closing.add(transport);

        PilotTransport.Availability availability = transport.available();

        assertFalse(availability.ok());
        assertEquals("The BotMaker relay cannot be reached.", availability.reason());
        assertEquals("Check this PC's internet, or pick another way to connect.", availability.fix());
        assertEquals(TransportKind.RELAY, transport.kind());
        assertTrue(transport(PairingStore.inMemory()).available().ok(), "the fake relay answers /health");
    }

    @Test
    void linkHasSecretsOnlyInFragment() {
        PairingStore store = PairingStore.inMemory();
        RelayTransport transport = transport(store);
        PilotTransport.Opened opened = transport.open(port());
        assertTrue(opened.ok());
        assertEquals(relay.base() + "/p/" + store.relayId(), opened.baseUrl());
        assertTrue(store.relayId().matches("[a-z2-7]{26}"));
        assertNull(store.relayKey(), "the key is minted with the first link");

        String link = transport.pairingLink(opened.baseUrl(), "tok_en-1");

        URI uri = URI.create(link);
        assertEquals("/p/" + store.relayId(), uri.getPath());
        assertNull(uri.getQuery(), "nothing secret in the query");
        assertEquals("t=tok_en-1&k=" + store.relayKey(), uri.getRawFragment());
        assertEquals(32, Base64.getUrlDecoder().decode(store.relayKey()).length);
        assertFalse(store.relayKey().contains("="), "base64url without padding");
        assertEquals(link, transport.pairingLink(opened.baseUrl(), "tok_en-1"), "the key is kept, not minted again");
        assertFalse(transport.toString().contains(store.relaySecret()));
        assertFalse(transport.toString().contains(store.relayKey()));
    }

    /** Waits for two more reads of the asks: one of them began after this call, so it saw what the test just set. */
    private static void awaitReads(AtomicInteger reads, String what) throws InterruptedException {
        int seen = reads.get();
        await(() -> reads.get() >= seen + 2, what);
    }

    /** A transport whose wake cap runs on {@code clock}, a test's own, so no test waits a minute. */
    private RelayTransport transport(PairingStore store, AtomicLong clock) {
        RelayTransport transport = new RelayTransport(relay.base(), store, FAST, clock::get);
        closing.add(transport);
        return transport;
    }

    @Test
    void secondAskWithinAMinuteDoesNotWake() throws Exception {
        PairingStore store = PairingStore.inMemory();
        AtomicLong clock = new AtomicLong(1_000_000_000L);
        RelayTransport transport = transport(store, clock);
        assertTrue(transport.open(pilotServer(store).port()).ok());
        await(() -> relay.connected(store.relayId()), "the control socket is up");

        transport.wake();
        await(() -> relay.wakes().size() == 1, "the first wake reaches the relay");
        assertEquals(List.of("{\"type\":\"wake\",\"v\":1}"), relay.wakes());

        clock.addAndGet(Duration.ofSeconds(59).toNanos());
        transport.wake();
        transport.tokenReset();   // sent after the wake on the same socket: once it is heard, a wake would have been
        await(() -> relay.forgetPushes(store.relayId()) == 1, "the marker after the second wake arrived");
        assertEquals(1, relay.wakes().size(), "59 s after the first wake is still the same minute");

        clock.addAndGet(Duration.ofSeconds(2).toNanos());
        transport.wake();
        await(() -> relay.wakes().size() == 2, "a minute after the first wake, the next one goes");
    }

    /**
     * The real server over the real transport, no phone: a question wakes, a different one inside the minute is held
     * back by the cap, and one after the minute wakes again.
     */
    @Test
    void aDifferentAskWakesAgainOnlyOnceTheMinuteHasPassed() throws Exception {
        PairingStore store = PairingStore.inMemory();
        AtomicLong clock = new AtomicLong(1_000_000_000L);
        AtomicReference<List<CoreEvent.InputAsked>> asks = new AtomicReference<>(List.of());
        AtomicInteger reads = new AtomicInteger();
        PilotRuns listing = new PilotRuns() {
            @Override public List<Listed> live() { return List.of(); }
            @Override public Optional<String> viewed() { return Optional.empty(); }
            @Override public List<CoreEvent.InputAsked> asks() { reads.incrementAndGet(); return asks.get(); }
        };
        PilotServer.Endpoint endpoint = pilotServer(store, listing);
        RelayTransport transport = transport(store, clock);
        assertTrue(transport.open(endpoint.port()).ok());
        assertTrue(server.attach(transport));
        await(() -> relay.connected(store.relayId()), "the control socket is up");

        asks.set(List.of(new CoreEvent.InputAsked(1, "text", "Code?", List.of(), 0, "", "", null)));
        await(() -> relay.wakes().size() == 1, "the first question wakes");

        asks.set(List.of());   // answered
        awaitReads(reads, "the server saw the answer");
        asks.set(List.of(new CoreEvent.InputAsked(2, "text", "Name?", List.of(), 0, "", "", null)));
        awaitReads(reads, "the server saw the second question");
        assertEquals(1, relay.wakes().size(), "inside the minute the cap holds the second wake back");

        asks.set(List.of());   // answered
        awaitReads(reads, "the server saw the second answer");
        clock.addAndGet(Duration.ofSeconds(61).toNanos());
        asks.set(List.of(new CoreEvent.InputAsked(3, "text", "Age?", List.of(), 0, "", "", null)));

        await(() -> relay.wakes().size() == 2, "a question after the minute wakes again");
    }

    @Test
    void wakeWithNoControlSocketIsDroppedNotQueued() throws Exception {
        PairingStore store = PairingStore.inMemory();
        AtomicLong clock = new AtomicLong(1_000_000_000L);
        RelayTransport transport = transport(store, clock);

        transport.wake();   // never opened: no socket to send on
        assertTrue(transport.open(pilotServer(store).port()).ok());
        await(() -> relay.connected(store.relayId()), "the control socket is up");
        transport.tokenReset();
        await(() -> relay.forgetPushes(store.relayId()) == 1, "a marker went through the socket");

        assertEquals(List.of(), relay.wakes(), "a wake while the socket was down is gone, not kept for later");

        transport.wake();   // the dropped one did not use up the minute
        await(() -> relay.wakes().size() == 1, "a wake with the socket up goes");
    }

    @Test
    void tokenResetForgetsPushAndClosesPhones() throws Exception {
        PairingStore store = PairingStore.inMemory();
        Paired pilot = openPilot(store);
        String[] secrets = secretsOf(pilot.link());
        TestPhone phone = TestPhone.connect(phones, relay.base(), pilot.pcId(), Base64.getUrlDecoder().decode(secrets[1]));
        phone.sendToken(secrets[0]);
        assertNotNull(phone.nextText("runs"));

        pilot.transport().tokenReset();

        assertEquals("1008 The PC refused", phone.closed.get(10, TimeUnit.SECONDS),
                "the phone hears the pairing changed, not a dropped link");
        await(() -> relay.forgetPushes(pilot.pcId()) == 1, "the relay is told to forget the push registrations");
    }

    @Test
    void forgottenPcRegistersAgain() throws Exception {
        PairingStore store = PairingStore.inMemory();
        RelayTransport transport = transport(store);
        assertTrue(transport.open(port()).ok());
        String old = store.relayId();
        String oldSecret = store.relaySecret();

        // The relay lost this PC while it was connected: the reconnect is refused, so the PC registers again.
        relay.forget(old);
        relay.kick(old);

        await(() -> store.relayId() != null && !store.relayId().equals(old) && relay.connected(store.relayId()),
                "a fresh identity, connected");
        assertNotEquals(oldSecret, store.relaySecret());
        assertEquals(2, relay.registrations());
        assertFalse(transport.lost().toCompletableFuture().isDone());
        assertTrue(transport.pairingLink(relay.base() + "/p/" + old, "t").contains("/p/" + store.relayId() + "#"),
                "the link shown from now on names the new identity");

        // At open too: a kept identity the relay no longer knows is replaced before the link is shown.
        transport.close();
        String second = store.relayId();
        relay.forget(second);
        RelayTransport again = transport(store);
        PilotTransport.Opened opened = again.open(port());
        assertTrue(opened.ok());
        assertNotEquals(second, store.relayId());
        assertTrue(opened.baseUrl().endsWith("/p/" + store.relayId()));
    }

    /** Slower backoff than {@link #FAST}, so a test can change the fake relay before ten dials have gone. */
    private static final RelayClient.Timing PATIENT = new RelayClient.Timing(Duration.ofMillis(200),
            Duration.ofMillis(60), Duration.ofMillis(120), 10, Duration.ofSeconds(5));

    private RelayTransport patient(PairingStore store) {
        RelayTransport transport = new RelayTransport(relay.base(), store, PATIENT);
        closing.add(transport);
        return transport;
    }

    @Test
    void forbiddenKeepsTheIdentity() throws Exception {
        PairingStore store = PairingStore.inMemory();
        RelayTransport transport = patient(store);
        assertTrue(transport.open(port()).ok());
        String id = store.relayId();
        String secret = store.relaySecret();
        int dials = relay.controlDials();

        // A WAF or CrowdSec block answers 403: no sign the relay forgot this PC (ruling R16).
        relay.controlStatus = 403;
        relay.kick(id);
        await(() -> relay.controlDials() >= dials + 3, "the PC dials again through the 403s");

        assertEquals(1, relay.registrations(), "a 403 never registers a new identity");
        assertEquals(id, store.relayId());
        assertEquals(secret, store.relaySecret());

        relay.controlStatus = 0;
        await(() -> relay.connected(id), "back on the same identity once the block lifts");
        assertEquals(1, relay.registrations());
        assertFalse(transport.lost().toCompletableFuture().isDone());
    }

    @Test
    void failedRegistrationKeepsTheOldIdentity() throws Exception {
        PairingStore store = PairingStore.inMemory();
        RelayTransport transport = patient(store);
        assertTrue(transport.open(port()).ok());
        String old = store.relayId();
        String oldSecret = store.relaySecret();

        // The relay forgot the PC (401), and registering again is refused, first by a 403, then by a 429.
        relay.forget(old);
        for (int status : new int[]{403, 429}) {
            relay.registerStatus = status;
            int dials = relay.controlDials();
            if (status == 403) relay.kick(old);
            await(() -> relay.controlDials() >= dials + 2, "the PC tries again after a " + status);
            assertEquals(old, store.relayId(), "a failed registration keeps the old id (" + status + ")");
            assertEquals(oldSecret, store.relaySecret(), "and the old secret (" + status + ")");
            assertEquals(1, relay.registrations());
        }

        relay.registerStatus = 0;
        await(() -> !old.equals(store.relayId()) && relay.connected(store.relayId()), "a new pair, written once it came");
        assertNotEquals(oldSecret, store.relaySecret());
        assertFalse(transport.lost().toCompletableFuture().isDone());
    }

    @Test
    void socketsThatDropAtOnceAreLost() throws Exception {
        // A ping interval longer than the test: no ping, pong or one-interval timer can prove a socket here, so the
        // count does not hang on how a flapping socket's few milliseconds line up with the clock.
        RelayClient.Timing quiet = new RelayClient.Timing(Duration.ofMinutes(10), Duration.ofMillis(10),
                Duration.ofMillis(40), 10, Duration.ofSeconds(5));
        PairingStore store = PairingStore.inMemory();
        RelayTransport transport = new RelayTransport(relay.base(), store, quiet);
        closing.add(transport);
        assertTrue(transport.open(port()).ok());
        int dials = relay.controlDials();

        // Every new control socket opens, then drops (after the PC took it as open) before it proved itself: each
        // counts as a failed dial. The fake's flapping sockets answer no ping either.
        relay.flap = true;
        relay.kick(store.relayId());

        transport.lost().toCompletableFuture().get(10, TimeUnit.SECONDS);
        // The kicked socket, never proven either, is failure 1; then nine flapping dials make ten.
        assertEquals(quiet.maxFailures() - 1, relay.controlDials() - dials, "lost on the tenth failure, not later");
    }

    /** A bridge refused on one of the phone-frame paths reads the relay's close at once, not after its grace. */
    private void refusedBridgeHearsTheRelayClose(boolean wrongKey) throws Exception {
        PairingStore store = PairingStore.inMemory();
        PilotServer.Endpoint endpoint = pilotServer(store);
        RelayClient client = new RelayClient(relay.base(), store, FAST);
        closing.add(client::close);
        String pcId = client.open(endpoint.port());
        await(() -> relay.connected(pcId), "the relay has the PC's socket");
        byte[] key = Base64.getUrlDecoder().decode(client.key());
        TestPhone phone = TestPhone.connect(phones, relay.base(), pcId, wrongKey ? new byte[32] : key);
        phone.keyed.get(10, TimeUnit.SECONDS);
        await(() -> client.bridges().size() == 1, "one bridge");
        PhoneBridge bridge = client.bridges().iterator().next();

        if (wrongKey) {
            phone.sendToken(endpoint.token()); // "a frame did not open"
        } else {
            phone.sendText("{\"cmd\":\"start\"}"); // "no token first"
        }

        assertEquals("1008 The PC refused", phone.closed.get(10, TimeUnit.SECONDS));
        await(() -> bridge.dataClosed != null, "the data socket closed");
        // The relay's own close of the other end ("The other end left"), not the PC's after REFUSE_GRACE.
        assertEquals("1000 The other end left", bridge.dataClosed);
        await(() -> client.bridges().isEmpty(), "the bridge is gone");
    }

    @Test
    void refusedForAWrongKeyTheBridgeReadsTheRelayClose() throws Exception {
        refusedBridgeHearsTheRelayClose(true);
    }

    @Test
    void refusedForNoTokenTheBridgeReadsTheRelayClose() throws Exception {
        refusedBridgeHearsTheRelayClose(false);
    }

    @Test
    void forgetPushOwedFromAResetWhileOffIsSentOnConnect() throws Exception {
        PairingStore store = PairingStore.inMemory();
        store.relayForgetPush(true); // as Pilot.resetToken leaves it with no relay link up

        RelayTransport transport = transport(store);
        assertTrue(transport.open(port()).ok());

        await(() -> relay.forgetPushes(store.relayId()) == 1, "the owed forget-push goes on the first control socket");
        await(() -> !store.relayForgetPush(), "and is no longer owed once sent");
    }

    @Test
    void aForgetPushTheRelayNacksIsOwedAgainAndSentLater() throws Exception {
        Duration was = RelayClient.forgetRetry;
        RelayClient.forgetRetry = Duration.ofMillis(200);
        try {
            PairingStore store = PairingStore.inMemory();
            store.relayForgetPush(true);
            relay.nackForgets.set(1);              // the relay's database is down for the first one
            RelayTransport transport = transport(store);
            assertTrue(transport.open(port()).ok());

            await(() -> relay.forgetPushes(store.relayId()) == 2, "sent again after the push-nack");
            await(() -> !store.relayForgetPush(), "owed no more once the relay acked it");
            Thread.sleep(500);
            assertEquals(2, relay.forgetPushes(store.relayId()), "an ack ends the retries");
        } finally {
            RelayClient.forgetRetry = was;
        }
    }

    @Test
    void aPhoneThatNeverSendsItsTokenIsRefusedBeforeTheRelaysDeadline() throws Exception {
        Duration was = PhoneBridge.pairWait;
        PhoneBridge.pairWait = Duration.ofMillis(300);
        try {
            PairingStore store = PairingStore.inMemory();
            Paired pilot = openPilot(store);
            String[] secrets = secretsOf(pilot.link());
            TestPhone phone = TestPhone.connect(phones, relay.base(), pilot.pcId(),
                    Base64.getUrlDecoder().decode(secrets[1]));
            // Keyed (hellos swapped) but no token frame: the PC refuses on its own clock.
            assertEquals("1008 The PC refused", phone.closed.get(10, TimeUnit.SECONDS));
            assertNull(phone.relayTexts.poll(), "never paired");
            assertEquals(0, server.connected().size());
        } finally {
            PhoneBridge.pairWait = was;
        }
    }

    @Test
    void aPairedPhoneOutlivesThePairWait() throws Exception {
        Duration was = PhoneBridge.pairWait;
        PhoneBridge.pairWait = Duration.ofMillis(300);
        try {
            PairingStore store = PairingStore.inMemory();
            Paired pilot = openPilot(store);
            String[] secrets = secretsOf(pilot.link());
            TestPhone phone = TestPhone.connect(phones, relay.base(), pilot.pcId(),
                    Base64.getUrlDecoder().decode(secrets[1]));
            phone.sendToken(secrets[0]);
            assertNotNull(phone.nextText("runs"));
            Thread.sleep(800);
            assertFalse(phone.closed.isDone(), "paired in time: the deadline does nothing");
            phone.close();
        } finally {
            PhoneBridge.pairWait = was;
        }
    }

    @Test
    void disconnectOnThePcReachesThePhoneAsACloseFrame() throws Exception {
        PairingStore store = PairingStore.inMemory();
        Paired pilot = openPilot(store);
        String[] secrets = secretsOf(pilot.link());
        TestPhone phone = TestPhone.connect(phones, relay.base(), pilot.pcId(), Base64.getUrlDecoder().decode(secrets[1]));
        phone.sendToken(secrets[0]);
        assertNotNull(phone.nextText("runs"));
        await(() -> server.connected().size() == 1, "the phone shows as connected");

        server.disconnect(server.connected().get(0).id());

        assertEquals("{\"code\":1008,\"reason\":\"disconnected on the computer\"}",
                phone.closeNotice.get(10, TimeUnit.SECONDS), "the phone hears why, before its socket closes (R15)");
        phone.closed.get(10, TimeUnit.SECONDS);
    }

    @Test
    void aSlowRelayHoldsTheLocalServerBack() throws Exception {
        PairingStore store = PairingStore.inMemory();
        try (FloodPilot flood = new FloodPilot()) {
            RelayClient client = new RelayClient(relay.base(), store, FAST);
            closing.add(client::close);
            String pcId = client.open(flood.port());
            await(() -> relay.connected(pcId), "the relay has the PC's socket");
            TestPhone phone = TestPhone.connect(phones, relay.base(), pcId, Base64.getUrlDecoder().decode(client.key()));
            phone.sendToken("any");
            assertNotNull(phone.nextText("runs"), "the flood started");
            await(() -> client.bridges().size() == 1, "one bridge");
            PhoneBridge bridge = client.bridges().iterator().next();

            // The relay stops reading the PC's data socket: the bridge must stop reading the local server.
            relay.stallData = true;
            long seen;
            long now = bridge.localMessages.get();
            do {
                seen = now;
                Thread.sleep(500);
                now = bridge.localMessages.get();
            } while (now != seen);

            assertTrue(bridge.maxInFlight.get() <= 1, "at most one sealed frame in flight: " + bridge.maxInFlight.get());
            assertTrue(now < FloodPilot.FRAMES, "the bridge stopped reading the local server: " + now);
            assertTrue(flood.written.get() < FloodPilot.FRAMES, "and the server's sends backed up: " + flood.written.get());
        }
    }

    @Test
    void timingBacksOffFromOneSecondToAMinute() {
        RelayClient.Timing timing = RelayClient.Timing.DEFAULT;
        assertEquals(Duration.ofSeconds(30), timing.ping());
        assertEquals(10, timing.maxFailures());
        assertEquals(Duration.ofSeconds(1), timing.backoff(1, 1.0));
        assertEquals(Duration.ofSeconds(2), timing.backoff(2, 1.0));
        assertEquals(Duration.ofSeconds(60), timing.backoff(9, 1.0));
        assertEquals(Duration.ofSeconds(60), timing.backoff(40, 1.0));
        assertEquals(Duration.ofMillis(500), timing.backoff(1, 0.0), "jitter takes up to half off");
    }

    /** A port no server listens on: these tests never connect a phone. */
    private static int port() {
        return 1;
    }
}
