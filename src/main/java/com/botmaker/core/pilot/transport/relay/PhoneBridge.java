// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.pilot.transport.relay;

import com.botmaker.core.pilot.PilotServer;
import com.botmaker.shared.Diag;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.eclipse.jetty.websocket.api.Callback;
import org.eclipse.jetty.websocket.api.Session;
import org.eclipse.jetty.websocket.client.ClientUpgradeRequest;
import org.eclipse.jetty.websocket.client.WebSocketClient;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * One phone, bridged: the PC's data socket at the relay ({@code /relay/pc/{connId}}) on one side, the local Pilot
 * server's {@code /ws} on the other. It sends its {@code hello}, derives the keys from both salts, opens the phone's
 * first frame for the token (ruling R14: kind 0, {@code {"token":"…"}}), and connects the local socket with it. From then
 * on each phone frame is one local message, and each local message one sealed frame, of the same kind.
 *
 * <p>Flow control: neither socket demands on its own. A frame read from one side is passed on, and the next one is read
 * only once that send completed, so at most one frame per direction is in the bridge. The relay paces what the PC
 * sends by reading slowly, which holds back the local server's socket in turn.
 *
 * <p>A frame that does not open, a first frame that is no token, a token the server refuses
 * ({@link PilotServer#BAD_TOKEN} with {@link PilotServer#BAD_TOKEN_REASON}), or a token reset: the PC sends
 * {@code refused}, and the relay closes the phone with 1008, which the phone shows as {@link #PAIRING_CHANGED}.
 * Any other close of the local socket that the bridge did not cause itself reaches the phone first as a sealed
 * {@link RelayCrypto#CLOSE} frame (ruling R15), {@code {"code":<int>,"reason":"<text>"}}, then the pipe ends: the
 * phone tells "disconnected on the computer" (1008) from a dropped link.
 *
 * <p>Accounts: the token frame may carry {@code "statusOnly":true} (the account home's look at the runs), passed to
 * the local server as {@code &statusOnly=1}. A later text frame {@code {"type":"device","deviceId":…,"publicKey":…,
 * "idToken":…}} is the bridge's own, never the server's: once the server took the token, its device key joins the PC's
 * trusted record (a re-key may seal to it), and only while this PC is claimed it goes to the relay as
 * {@code device-approved}.
 * Nothing the phone sent, nor the token, the key or an ID token, is logged.
 */
final class PhoneBridge {

    /** The local socket's message cap: a sealed frame (17 bytes more) stays under the relay's own. */
    static final int LOCAL_MAX_MESSAGE = RelayClient.MAX_MESSAGE - 64;

    /**
     * The copy for a refused phone (the plan's constraint). The relay closes the phone with its own reason ("The PC
     * refused", 1008) and does not pass the PC's on, so the phone shows this itself; the PC uses it as the reason it
     * closes its data socket with.
     */
    static final String PAIRING_CHANGED = "The pairing changed: scan the code again.";

    /** How long the relay gets to close a refused phone before the PC closes its data socket itself. */
    private static final Duration REFUSE_GRACE = Duration.ofSeconds(5);
    /**
     * How long a phone's data socket may stay open without pairing (token frame read, local server answered)
     * before the PC refuses it: 15 s, under the relay's 20 s. Tests shorten it.
     */
    static volatile Duration pairWait = Duration.ofSeconds(15);
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final SecureRandom RANDOM = new SecureRandom();

    final String connId;
    private final RelayClient relay;
    private final int port;
    private final byte[] pcSalt = new byte[16];
    private final AtomicBoolean ended = new AtomicBoolean();
    private final AtomicBoolean refused = new AtomicBoolean();
    private final AtomicBoolean paired = new AtomicBoolean();
    /** The bridge closed the local socket itself: its close is no news for the phone. */
    private final AtomicBoolean closedLocal = new AtomicBoolean();
    /** A demand on the data socket is pending. */
    private final AtomicBoolean dataDemanded = new AtomicBoolean();
    /** How the data socket closed, {@code "<code> <reason>"}, once it did. */
    volatile String dataClosed;
    /** Seals and sends in one step, so the frame counter and the send order agree. */
    private final Object sealLock = new Object();

    /** Sealed frames sent to the relay whose send has not completed; never more than one. */
    final AtomicInteger inFlight = new AtomicInteger();
    final AtomicInteger maxInFlight = new AtomicInteger();
    /** Messages read from the local server. */
    final AtomicLong localMessages = new AtomicLong();

    private volatile Session data;
    private volatile Session local;
    /** Set once both salts are known. Opened on the data socket's reader, sealed on the local socket's. */
    private volatile RelayCrypto crypto;
    private volatile boolean tokenSeen;

    PhoneBridge(RelayClient relay, String connId, int port) {
        this.relay = relay;
        this.connId = connId;
        this.port = port;
        RANDOM.nextBytes(pcSalt);
    }

    /** Opens the data socket for this phone. */
    void start(WebSocketClient sockets, URI dataSocket, String pcId, String secret) {
        if (sockets == null || pcId == null || secret == null) {
            end();
            return;
        }
        ClientUpgradeRequest request = new ClientUpgradeRequest(dataSocket);
        request.setHeader("Authorization", "Bearer " + secret);
        request.setHeader("X-Pc-Id", pcId);
        try {
            sockets.connect(new DataEnd(), request).whenComplete((session, failure) -> {
                if (failure != null) {
                    Diag.info(RelayClient.TAG, "relay: data socket " + connId + " not opened ("
                            + RelayClient.statusOf(failure) + ")");
                    end();
                }
            });
        } catch (IOException e) {
            end();
        }
    }

    /** Refuses the phone: the relay closes it with 1008. Idempotent. */
    void refuse(String why) {
        if (ended.get() || !refused.compareAndSet(false, true)) return;
        Diag.info(RelayClient.TAG, "relay: phone " + connId + " refused (" + why + ")");
        closeLocal("Refused");
        // Read on, whatever path refused: the relay's close must come in now, not when the grace runs out.
        demandData();
        if (relay.sendControl(RelayMessages.refused(connId))) {
            relay.later(this::end, REFUSE_GRACE);
        } else {
            end();
        }
    }

    /** Closes both sockets. Idempotent. */
    void end() {
        if (!ended.compareAndSet(false, true)) return;
        close(data, 1000, refused.get() ? PAIRING_CHANGED : "The PC closed the link");
        closeLocal("Closed");
        relay.ended(this);
    }

    private void closeLocal(String reason) {
        closedLocal.set(true);
        close(local, 1000, reason);
    }

    /**
     * Seals {@code bytes} as {@code kind} and sends it to the phone; {@code then} runs once the relay took it, and a
     * failed send ends the pipe.
     */
    private void seal(byte kind, byte[] bytes, Runnable then) {
        Session to = data;
        RelayCrypto keys = crypto;
        if (to == null || keys == null || !to.isOpen()) {
            end();
            return;
        }
        synchronized (sealLock) {
            byte[] sealed;
            try {
                sealed = keys.seal(kind, bytes);
            } catch (RuntimeException e) {
                end();
                return;
            }
            maxInFlight.accumulateAndGet(inFlight.incrementAndGet(), Math::max);
            to.sendBinary(ByteBuffer.wrap(sealed), Callback.from(() -> {
                inFlight.decrementAndGet();
                then.run();
            }, failure -> {
                inFlight.decrementAndGet();
                end();
            }));
        }
    }

    /** {@code {"code":…,"reason":"…"}}, the payload of a {@link RelayCrypto#CLOSE} frame. */
    static byte[] closeNotice(int code, String reason) {
        ObjectNode notice = JSON.createObjectNode();
        notice.put("code", code);
        notice.put("reason", reason == null ? "" : reason);
        return notice.toString().getBytes(StandardCharsets.UTF_8);
    }

    /** Keeps the data socket alive past the relay's idle timeout. */
    void ping() {
        Session open = data;
        if (open != null && open.isOpen()) open.sendPing(ByteBuffer.allocate(0), Callback.NOOP);
    }

    private static void close(Session session, int status, String reason) {
        if (session != null && session.isOpen()) session.close(status, reason, Callback.NOOP);
    }

    /**
     * Asks the data socket for its next frame, at most once until that frame comes: Jetty refuses a second demand
     * while one is pending ({@code ReadPendingException}), and {@link #refuse} may ask from any thread. Reads on after
     * a refusal too, dropping what comes, so the relay's close is read at once.
     */
    private void demandData() {
        Session open = data;
        if (open == null || ended.get() || !dataDemanded.compareAndSet(false, true)) return;
        try {
            open.demand();
        } catch (IllegalStateException closing) {
            // Already closed or closing: nothing more to read.
        }
    }

    /** A frame came in on the data socket: the demand that brought it is spent. */
    private void dataArrived() {
        dataDemanded.set(false);
    }

    private void demandLocal() {
        Session open = local;
        if (open != null && !ended.get() && !refused.get()) open.demand();
    }

    /**
     * The phone's first frame: {@code {"token":"…"}} as text, with {@code "statusOnly":true} for the account home's
     * short look at the runs; null when it is no such frame.
     */
    private static First first(RelayCrypto.Opened first) {
        if (first.kind() != RelayCrypto.TEXT) return null;
        try {
            JsonNode node = JSON.readTree(first.payload());
            JsonNode token = node == null ? null : node.get("token");
            if (token == null || !token.isTextual() || token.textValue().isEmpty()) return null;
            return new First(token.textValue(), node.path("statusOnly").asBoolean(false));
        } catch (IOException e) {
            return null;
        }
    }

    private record First(String token, boolean statusOnly) {}

    /** The bytes {@code "device"} must hold for a frame to be read as a {@code device} message at all. */
    private static final byte[] DEVICE_MARK = "\"device\"".getBytes(StandardCharsets.UTF_8);
    /** Longer than any {@code device} message (an ID token is about 1 KB). */
    private static final int DEVICE_MAX = 32 * 1024;

    /**
     * {@code {"type":"device","deviceId":…,"publicKey":…,"idToken":…}}: a QR-paired phone, signed in, proves it holds
     * this PC's pairing. Returns {deviceId, idToken, publicKey (base64url)}, or null when the frame is anything else (it
     * goes to the server).
     */
    static String[] device(RelayCrypto.Opened frame) {
        byte[] payload = frame.payload();
        if (frame.kind() != RelayCrypto.TEXT || payload.length > DEVICE_MAX || !contains(payload, DEVICE_MARK)) {
            return null;
        }
        try {
            JsonNode node = JSON.readTree(payload);
            if (node == null || !node.isObject() || !"device".equals(node.path("type").asText(null))) return null;
            JsonNode deviceId = node.get("deviceId");
            JsonNode idToken = node.get("idToken");
            JsonNode publicKey = node.get("publicKey");
            return new String[]{deviceId != null && deviceId.isTextual() ? deviceId.textValue() : "",
                    idToken != null && idToken.isTextual() ? idToken.textValue() : "",
                    publicKey != null && publicKey.isTextual() ? publicKey.textValue() : ""};
        } catch (IOException e) {
            return null;
        }
    }

    private static boolean contains(byte[] in, byte[] part) {
        outer:
        for (int i = 0; i + part.length <= in.length; i++) {
            for (int j = 0; j < part.length; j++) if (in[i + j] != part[j]) continue outer;
            return true;
        }
        return false;
    }

    /** A {@code device} message that came before the server took the token: sent once it has. */
    private volatile String[] deviceOwed;

    /** The phone's {@code device} message: to the relay once the pairing holds; never to the local server. */
    private void device(String[] device) {
        if (!paired.get()) {
            deviceOwed = device;
            // Paired meanwhile: the owed one is taken here or by the pairing, never twice.
            if (paired.get()) sendOwedDevice();
            return;
        }
        byte[] publicKey = null;
        if (device[2].length() == 43 && !device[2].contains("=")) {
            try {
                publicKey = java.util.Base64.getUrlDecoder().decode(device[2]);
            } catch (IllegalArgumentException notAKey) {
                // Not trusted; still told to the relay, which holds the device's key itself.
            }
        }
        if (!relay.deviceOverPipe(device[0], publicKey, device[1])) {
            Diag.info(RelayClient.TAG, "relay: phone " + connId + " device message not forwarded");
        }
    }

    private void sendOwedDevice() {
        String[] owed = deviceOwed;
        if (owed == null) return;
        synchronized (this) {
            if (deviceOwed != owed) return;
            deviceOwed = null;
        }
        device(owed);
    }

    private void openLocal(String token, boolean statusOnly) {
        WebSocketClient sockets = relay.sockets();
        URI uri = URI.create("ws://127.0.0.1:" + port + "/ws?token=" + URLEncoder.encode(token, StandardCharsets.UTF_8)
                + (statusOnly ? "&statusOnly=1" : ""));
        if (sockets == null) {
            end();
            return;
        }
        try {
            sockets.connect(new LocalEnd(), uri).whenComplete((session, failure) -> {
                if (failure != null) {
                    // The class only: a failure's text may carry the address, and so the token.
                    Diag.info(RelayClient.TAG, "relay: local socket for phone " + connId + " not opened ("
                            + failure.getClass().getSimpleName() + ")");
                    end();
                }
            });
        } catch (IOException e) {
            end();
        }
    }

    /** The relay's side. Public because Jetty calls it. */
    public final class DataEnd implements Session.Listener {

        @Override
        public void onWebSocketOpen(Session opened) {
            data = opened;
            if (ended.get()) {
                opened.close();
                return;
            }
            opened.sendText(RelayMessages.hello(pcSalt), Callback.NOOP);
            demandData();
            // A phone that never sends its token (or whose local server never answers) is refused before the
            // relay's own 20 s deadline, so it cannot hold one of the PC's phone places.
            relay.later(() -> {
                if (!paired.get()) refuse("not paired in time");
            }, pairWait);
        }

        @Override
        public void onWebSocketText(String message) {
            dataArrived();
            byte[] phoneSalt = RelayMessages.helloSalt(message);
            if (phoneSalt != null && crypto == null && !refused.get()) {
                byte[] key = relay.keyBytes();
                if (key == null) {
                    refuse("no key");
                } else {
                    crypto = RelayCrypto.pcSide(key, phoneSalt, pcSalt);
                }
            }
            demandData();
        }

        @Override
        public void onWebSocketBinary(ByteBuffer payload, Callback callback) {
            byte[] frame = new byte[payload.remaining()];
            payload.get(frame);
            callback.succeed();
            dataArrived();
            if (refused.get()) {
                // Dropped unread; reading on lets the relay's close in at once.
                demandData();
                return;
            }
            RelayCrypto keys = crypto;
            if (keys == null) {
                refuse("a frame before the hello"); // refuse() reads on, for the relay's close
                return;
            }
            RelayCrypto.Opened opened;
            try {
                opened = keys.open(frame);
            } catch (RuntimeException wrongKey) {
                refuse("a frame did not open"); // refuse() reads on, for the relay's close
                return;
            }
            if (!tokenSeen) {
                tokenSeen = true;
                First first = first(opened);
                if (first == null) {
                    refuse("no token first"); // refuse() reads on, for the relay's close
                } else {
                    // The next phone frame is read once the local socket is open.
                    openLocal(first.token(), first.statusOnly());
                }
                return;
            }
            String[] device = device(opened);
            if (device != null) {
                device(device);
                demandData();
                return;
            }
            Session to = local;
            if (to == null || !to.isOpen() || opened.kind() == RelayCrypto.CLOSE) {
                end();
                return;
            }
            Callback next = Callback.from(PhoneBridge.this::demandData, failure -> end());
            if (opened.kind() == RelayCrypto.TEXT) {
                to.sendText(new String(opened.payload(), StandardCharsets.UTF_8), next);
            } else {
                to.sendBinary(ByteBuffer.wrap(opened.payload()), next);
            }
        }

        @Override
        public void onWebSocketClose(int status, String reason, Callback callback) {
            dataClosed = status + " " + reason;
            callback.succeed();
            end();
        }

        @Override
        public void onWebSocketError(Throwable cause) {
            end();
        }
    }

    /** The local Pilot server's side. Public because Jetty calls it. */
    public final class LocalEnd implements Session.Listener {

        @Override
        public void onWebSocketOpen(Session opened) {
            local = opened;
            if (ended.get() || refused.get()) {
                closeLocal("Closed");
                return;
            }
            opened.setMaxTextMessageSize(LOCAL_MAX_MESSAGE);
            opened.setMaxBinaryMessageSize(LOCAL_MAX_MESSAGE);
            opened.demand();
            demandData();
        }

        @Override
        public void onWebSocketText(String message) {
            // The server speaks only to a phone whose token it took: its first message means the pairing holds.
            if (paired.compareAndSet(false, true)) {
                relay.sendControl(RelayMessages.paired(connId));
                sendOwedDevice();
            }
            forward(RelayCrypto.TEXT, message.getBytes(StandardCharsets.UTF_8));
        }

        @Override
        public void onWebSocketBinary(ByteBuffer payload, Callback callback) {
            byte[] bytes = new byte[payload.remaining()];
            payload.get(bytes);
            callback.succeed();
            forward(RelayCrypto.BINARY, bytes);
        }

        private void forward(byte kind, byte[] bytes) {
            if (refused.get()) return; // what the server still says after a refusal goes nowhere
            localMessages.incrementAndGet();
            seal(kind, bytes, PhoneBridge.this::demandLocal);
        }

        @Override
        public void onWebSocketClose(int status, String reason, Callback callback) {
            callback.succeed();
            if (status == PilotServer.BAD_TOKEN && PilotServer.BAD_TOKEN_REASON.equals(reason)) {
                refuse("the server refused the token");
            } else if (refused.get()) {
                return; // a refusal closed this side itself: the relay ends the pair, so the phone gets its 1008 first
            } else if (closedLocal.get() || ended.get()) {
                end();
            } else {
                // The server ended it (a disconnect on the PC, a stop): the phone hears why before the pipe goes (R15).
                Diag.info(RelayClient.TAG, "relay: local socket of phone " + connId + " closed (" + status + ")");
                seal(RelayCrypto.CLOSE, closeNotice(status, reason), PhoneBridge.this::end);
            }
        }

        @Override
        public void onWebSocketError(Throwable cause) {
            if (!refused.get()) end();
        }
    }
}
