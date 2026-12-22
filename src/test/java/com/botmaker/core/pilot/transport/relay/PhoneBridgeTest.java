// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.pilot.transport.relay;

import com.botmaker.core.pilot.PairingStore;
import com.botmaker.core.pilot.PilotBots;
import com.botmaker.core.pilot.PilotRuns;
import com.botmaker.core.pilot.PilotServer;
import com.botmaker.core.pilot.account.PcAccount;
import com.botmaker.core.pilot.transport.RelayTransport;
import com.botmaker.core.runview.PilotFakes;
import com.botmaker.core.runview.RunViews;
import com.botmaker.core.runview.RunViewsTest;
import com.botmaker.plugin.api.Runs;
import com.botmaker.plugin.api.StudioPlugin;
import com.botmaker.plugin.api.TraceLine;
import com.botmaker.shared.capture.NativeControllerFactory;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.eclipse.jetty.websocket.client.WebSocketClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.OptionalLong;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What the bridge reads inside the encrypted pipe for accounts: the {@code device} message and the status-only flag. */
class PhoneBridgeTest {

    private static final RelayClient.Timing FAST = new RelayClient.Timing(Duration.ofMillis(200),
            Duration.ofMillis(10), Duration.ofMillis(40), 10, Duration.ofSeconds(5));
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String DEVICE_ID = "abcdefghijklmnopqrstuvwxyz";

    private static final class IdleRuns implements Runs {
        @Override public void start() { }
        @Override public void stop() { }
        @Override public boolean isRunning() { return false; }
        @Override public OptionalLong pid() { return OptionalLong.empty(); }
        @Override public AutoCloseable onStateChanged(Consumer<Boolean> l) { return () -> { }; }
        @Override public AutoCloseable onTelemetry(Consumer<byte[]> l) { return () -> { }; }
        @Override public AutoCloseable onTrace(Consumer<TraceLine> l) { return () -> { }; }
    }

    @TempDir
    Path dir;

    private FakeRelay relay;
    private EchoPilot echo;
    private PilotServer server;
    private RelayTransport transport;
    private final WebSocketClient phones = new WebSocketClient();

    @BeforeEach
    void setUp() throws Exception {
        NativeControllerFactory.setForTesting(new PilotFakes.RecordingController());
        RunViewsTest.Shows.open = false;
        relay = FakeRelay.start();
        phones.start();
    }

    @AfterEach
    void tearDown() throws Exception {
        if (transport != null) transport.close();
        if (echo != null) echo.close();
        if (server != null) server.close();
        phones.stop();
        relay.close();
        NativeControllerFactory.setForTesting(null);
        RunViewsTest.Shows.open = true;
    }

    private String device(String idToken) {
        return "{\"type\":\"device\",\"deviceId\":\"" + DEVICE_ID + "\",\"publicKey\":\""
                + Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[32]) + "\",\"idToken\":\"" + idToken
                + "\"}";
    }

    @Test
    void deviceMessageForwardedOnlyWhenClaimed() throws Exception {
        echo = new EchoPilot();
        PairingStore store = PairingStore.inMemory();
        transport = new RelayTransport(relay.base(), store, FAST);
        assertTrue(transport.open(echo.port()).ok());
        String link = transport.pairingLink("", "any");
        byte[] key = Base64.getUrlDecoder().decode(link.substring(link.indexOf("&k=") + 3));
        TestPhone phone = TestPhone.connect(phones, relay.base(), store.relayId(), key);
        phone.sendToken("any");
        assertEquals("{\"type\":\"paired\",\"v\":1}", phone.relayTexts.poll(10, TimeUnit.SECONDS));

        // Not claimed: the device message goes nowhere, neither to the relay nor to the local server.
        phone.sendText(device("token-a"));
        phone.sendText("{\"type\":\"marker\",\"n\":1}");
        assertNotNull(phone.nextText("marker"), "what follows the device message still flows");
        assertNull(relay.nextAccountNow("device-approved"), "an unclaimed PC tells the relay nothing");

        assertEquals(PcAccount.ClaimResult.CLAIMED, transport.account().claim("owner", "Desk").get(10, TimeUnit.SECONDS));
        phone.sendText(device("token-b"));
        phone.sendText("{\"type\":\"marker\",\"n\":2}");

        String approved = relay.nextAccount("device-approved");
        assertNotNull(approved, "a claimed PC forwards the device to the relay");
        JsonNode node = JSON.readTree(approved);
        assertEquals(DEVICE_ID, node.path("deviceId").asText());
        assertEquals("token-b", node.path("idToken").asText());
        assertEquals(1, node.path("v").asInt());
        assertNotNull(phone.nextText("marker"));
        // The echo server would have sent a device message back: none ever reached it.
        boolean echoed = phone.frames.stream()
                .anyMatch(f -> new String(f.payload(), StandardCharsets.UTF_8).contains("\"type\":\"device\""));
        assertTrue(!echoed, "the device message never reaches the local server");
        phone.close();
    }

    /** The pipe proves the phone holds the pairing: its device key is trusted for a later re-key, claimed or not. */
    @Test
    void deviceMessageOverPipeIsRecorded() throws Exception {
        echo = new EchoPilot();
        PairingStore store = PairingStore.inMemory();
        transport = new RelayTransport(relay.base(), store, FAST);
        assertTrue(transport.open(echo.port()).ok());
        String link = transport.pairingLink("", "any");
        byte[] key = Base64.getUrlDecoder().decode(link.substring(link.indexOf("&k=") + 3));
        TestPhone phone = TestPhone.connect(phones, relay.base(), store.relayId(), key);
        phone.sendToken("any");
        assertEquals("{\"type\":\"paired\",\"v\":1}", phone.relayTexts.poll(10, TimeUnit.SECONDS));
        byte[] devicePub = Seal.rawPublic(Seal.deviceKeys().getPublic());

        phone.sendText("{\"type\":\"device\",\"deviceId\":\"" + DEVICE_ID + "\",\"publicKey\":\""
                + Base64.getUrlEncoder().withoutPadding().encodeToString(devicePub) + "\",\"idToken\":\"t\"}");
        phone.sendText("{\"type\":\"marker\"}");
        assertNotNull(phone.nextText("marker"));

        org.junit.jupiter.api.Assertions.assertArrayEquals(devicePub, store.trustedDevices().get(DEVICE_ID));
        phone.close();
    }

    @Test
    void statusOnlyPhoneGetsTheRunsAndIsClosed() throws Exception {
        PairingStore store = PairingStore.inMemory();
        List<StudioPlugin> bound = List.of(new RunViewsTest.Plugin());
        RunViews views = new RunViews(() -> bound, null, Runnable::run, () -> { });
        server = PilotServer.forProject(new IdleRuns(), views, dir, PilotRuns.NONE, PilotBots.NONE, store);
        PilotServer.Endpoint endpoint = server.start("127.0.0.1");
        transport = new RelayTransport(relay.base(), store, FAST);
        assertTrue(transport.open(endpoint.port()).ok());
        String link = transport.pairingLink("", endpoint.token());
        byte[] key = Base64.getUrlDecoder().decode(link.substring(link.indexOf("&k=") + 3));
        TestPhone phone = TestPhone.connect(phones, relay.base(), store.relayId(), key);

        phone.keyed.get(5, TimeUnit.SECONDS);
        phone.sendText("{\"token\":\"" + endpoint.token() + "\",\"statusOnly\":true}");

        assertNotNull(phone.nextText("runs"), "a status-only phone is told the runs");
        assertTrue(server.connected().isEmpty(), "and is never a connected phone");
        String closed = phone.closed.get(5, TimeUnit.SECONDS);
        assertNotNull(closed);
    }
}
