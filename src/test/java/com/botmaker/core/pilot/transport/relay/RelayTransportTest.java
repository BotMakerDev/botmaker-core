// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.pilot.transport.relay;

import com.botmaker.core.pilot.PairingStore;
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
import java.util.OptionalLong;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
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
        List<StudioPlugin> bound = List.of(new RunViewsTest.Plugin());
        RunViews views = new RunViews(() -> bound, null, Runnable::run, () -> { });
        server = PilotServer.forProject(runs, views, dir, PilotRuns.NONE, store);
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

    private Paired openPilot(PairingStore store) {
        PilotServer.Endpoint endpoint = pilotServer(store);
        RelayTransport transport = transport(store);
        assertEquals("127.0.0.1", transport.bindHost());
        PilotTransport.Opened opened = transport.open(endpoint.port());
        assertTrue(opened.ok(), "opened: " + opened.error());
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
