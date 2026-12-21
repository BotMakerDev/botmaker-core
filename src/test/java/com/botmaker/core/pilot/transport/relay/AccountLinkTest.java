// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.pilot.transport.relay;

import com.botmaker.core.pilot.account.AccountDevice;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.ServerConnector;
import org.eclipse.jetty.websocket.api.Callback;
import org.eclipse.jetty.websocket.api.Session;
import org.eclipse.jetty.websocket.api.StatusCode;
import org.eclipse.jetty.websocket.server.WebSocketUpgradeHandler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Studio's one-shot use of the relay's account socket, signed in without a device: {@code auth}, then {@code devices}
 * or {@code remove-device}, against a stand-in that copies the relay's AccountHub for those messages.
 */
class AccountLinkTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String GOOD = "good-id-token";

    private final Server server = new Server();
    /** The account's devices, by id. */
    private final Map<String, String> devices = new ConcurrentHashMap<>();
    /** Every text the stand-in received, in order. */
    private final BlockingQueue<String> received = new LinkedBlockingQueue<>();

    @BeforeEach
    void start() throws Exception {
        devices.put("dev-a", "Pixel 8");
        devices.put("dev-b", "Galaxy");
        ServerConnector connector = new ServerConnector(server);
        connector.setHost("127.0.0.1");
        connector.setPort(0);
        server.addConnector(connector);
        server.setHandler(WebSocketUpgradeHandler.from(server, container ->
                container.addMapping("/relay/account", (request, response, callback) -> new Account())));
        server.start();
    }

    @AfterEach
    void stop() throws Exception {
        server.stop();
    }

    private URI base() {
        return URI.create("http://127.0.0.1:" + ((ServerConnector) server.getConnectors()[0]).getLocalPort());
    }

    /** The relay's account socket, for the messages Studio sends. */
    public final class Account implements Session.Listener.AutoDemanding {
        private Session session;
        private boolean signedIn;

        @Override
        public void onWebSocketOpen(Session opened) {
            session = opened;
        }

        @Override
        public void onWebSocketText(String text) {
            received.add(text);
            JsonNode m;
            try {
                m = JSON.readTree(text);
            } catch (Exception e) {
                return;
            }
            if (m.path("v").asInt() != 1) {
                session.sendText("{\"type\":\"error\",\"v\":1,\"of\":\"message\",\"reason\":\"invalid\"}", Callback.NOOP);
                return;
            }
            String type = m.path("type").asText();
            if (!signedIn) {
                if (!"auth".equals(type) || !GOOD.equals(m.path("idToken").asText())) {
                    session.close(StatusCode.POLICY_VIOLATION, "Not signed in", Callback.NOOP);
                    return;
                }
                signedIn = true;
                return;
            }
            switch (type) {
                case "devices" -> session.sendText(list(), Callback.NOOP);
                case "remove-device" -> {
                    if (devices.remove(m.path("deviceId").asText()) == null) {
                        session.sendText("{\"type\":\"error\",\"v\":1,\"of\":\"remove-device\",\"reason\":\"unknown-device\"}",
                                Callback.NOOP);
                    } else {
                        session.sendText(list(), Callback.NOOP);
                    }
                }
                default -> session.sendText("{\"type\":\"error\",\"v\":1,\"of\":\"message\",\"reason\":\"invalid\"}",
                        Callback.NOOP);
            }
        }

        private String list() {
            ObjectNode out = JSON.createObjectNode().put("type", "devices").put("v", 1);
            var array = out.putArray("list");
            devices.entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(e -> array.addObject()
                    .put("deviceId", e.getKey()).put("name", e.getValue()).put("lastSeen", "2026-12-20T09:00:00Z"));
            return out.toString();
        }
    }

    @Test
    void devicesListedWithoutRegisteringADevice() throws Exception {
        List<AccountDevice> list = AccountLink.devices(base(), GOOD).get(10, TimeUnit.SECONDS);

        assertEquals(List.of(new AccountDevice("dev-a", "Pixel 8", "2026-12-20T09:00:00Z"),
                new AccountDevice("dev-b", "Galaxy", "2026-12-20T09:00:00Z")), list);
        JsonNode auth = JSON.readTree(received.poll(5, TimeUnit.SECONDS));
        assertEquals("auth", auth.path("type").asText());
        assertEquals(GOOD, auth.path("idToken").asText());
        JsonNode ask = JSON.readTree(received.poll(5, TimeUnit.SECONDS));
        assertEquals("devices", ask.path("type").asText());
        assertEquals(1, ask.path("v").asInt());
        assertTrue(received.stream().noneMatch(t -> t.contains("register-device") || t.contains("hello-device")));
    }

    @Test
    void removeDeviceAnswersTheNewList() throws Exception {
        List<AccountDevice> list = AccountLink.removeDevice(base(), GOOD, "dev-a").get(10, TimeUnit.SECONDS);

        assertEquals(List.of(new AccountDevice("dev-b", "Galaxy", "2026-12-20T09:00:00Z")), list);
        received.poll(5, TimeUnit.SECONDS);
        JsonNode ask = JSON.readTree(received.poll(5, TimeUnit.SECONDS));
        assertEquals("remove-device", ask.path("type").asText());
        assertEquals("dev-a", ask.path("deviceId").asText());
        assertFalse(devices.containsKey("dev-a"));
    }

    @Test
    void unknownDeviceFails() {
        ExecutionException e = assertThrows(ExecutionException.class,
                () -> AccountLink.removeDevice(base(), GOOD, "dev-x").get(10, TimeUnit.SECONDS));
        assertTrue(e.getCause().getMessage().contains("no longer"), e.getCause().getMessage());
    }

    @Test
    void relayWithoutAccountsSaysSoRatherThanUnreachable() throws Exception {
        Server bare = new Server();
        ServerConnector connector = new ServerConnector(bare);
        connector.setHost("127.0.0.1");
        connector.setPort(0);
        bare.addConnector(connector);
        bare.start();
        try {
            URI old = URI.create("http://127.0.0.1:" + connector.getLocalPort());
            ExecutionException e = assertThrows(ExecutionException.class,
                    () -> AccountLink.devices(old, GOOD).get(10, TimeUnit.SECONDS));
            assertTrue(e.getCause().getMessage().contains("accounts turned off"), e.getCause().getMessage());
        } finally {
            bare.stop();
        }
    }

    @Test
    void refusedSignInFailsWithoutTheToken() {
        ExecutionException e = assertThrows(ExecutionException.class,
                () -> AccountLink.devices(base(), "bad-id-token").get(10, TimeUnit.SECONDS));
        assertTrue(e.getCause().getMessage().contains("sign in again"), e.getCause().getMessage());
        assertFalse(e.getCause().getMessage().contains("bad-id-token"));
    }
}
