// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.pilot.transport.relay;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.eclipse.jetty.websocket.api.Callback;
import org.eclipse.jetty.websocket.api.Session;
import org.eclipse.jetty.websocket.client.WebSocketClient;

import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * A phone as Task 13 will build it, on {@link RelayCrypto#phoneSide}: it opens {@code /relay/phone/{pcId}}, sends its
 * hello, waits for the PC's, then sends {@code {"token":…}} as its first sealed text frame. What it hears is kept:
 * the relay's text messages, and each opened frame. Public because Jetty calls it.
 */
public final class TestPhone implements Session.Listener.AutoDemanding {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final byte[] key;
    private final byte[] salt = new byte[16];
    private volatile Session session;
    private volatile RelayCrypto crypto;

    /** The relay's own messages ({@code paired}, {@code offline}). */
    final BlockingQueue<String> relayTexts = new LinkedBlockingQueue<>();
    /** The PC's frames, opened. */
    final BlockingQueue<RelayCrypto.Opened> frames = new LinkedBlockingQueue<>();
    /** The PC's hello arrived and the keys are made. */
    final CompletableFuture<Void> keyed = new CompletableFuture<>();
    /** The close code and reason, as {@code "1008 The PC refused"}. */
    final CompletableFuture<String> closed = new CompletableFuture<>();
    /** The payload of a kind-2 (close) frame that arrived while the socket was still open. */
    final CompletableFuture<String> closeNotice = new CompletableFuture<>();

    private TestPhone(byte[] key) {
        this.key = key;
        new SecureRandom().nextBytes(salt);
    }

    static TestPhone connect(WebSocketClient client, URI relayBase, String pcId, byte[] key) throws Exception {
        TestPhone phone = new TestPhone(key);
        URI ws = URI.create(relayBase.toString().replaceFirst("^http", "ws") + "/relay/phone/" + pcId);
        client.connect(phone, ws).get(5, TimeUnit.SECONDS);
        return phone;
    }

    @Override
    public void onWebSocketOpen(Session opened) {
        session = opened;
        opened.sendText("{\"type\":\"hello\",\"v\":1,\"salt\":\"" + b64(salt) + "\"}", Callback.NOOP);
    }

    @Override
    public void onWebSocketText(String message) {
        try {
            JsonNode node = JSON.readTree(message);
            if ("hello".equals(node.path("type").asText()) && crypto == null) {
                byte[] pcSalt = Base64.getUrlDecoder().decode(node.path("salt").asText());
                crypto = RelayCrypto.phoneSide(key, salt, pcSalt);
                keyed.complete(null);
                return;
            }
        } catch (Exception ignored) {
            // Kept as is below.
        }
        relayTexts.add(message);
    }

    @Override
    public void onWebSocketBinary(ByteBuffer payload, Callback callback) {
        byte[] frame = new byte[payload.remaining()];
        payload.get(frame);
        callback.succeed();
        try {
            RelayCrypto.Opened opened = crypto.open(frame);
            if (opened.kind() == RelayCrypto.CLOSE && !closed.isDone()) {
                closeNotice.complete(new String(opened.payload(), StandardCharsets.UTF_8));
            }
            frames.add(opened);
        } catch (RuntimeException e) {
            session.close(1008, "bad frame", Callback.NOOP);
        }
    }

    @Override
    public void onWebSocketClose(int status, String reason, Callback callback) {
        closed.complete(status + " " + reason);
        callback.succeed();
    }

    @Override
    public void onWebSocketError(Throwable cause) {
        closed.complete("error " + cause.getClass().getSimpleName());
    }

    /** Waits for the PC's hello, then sends the pairing token as the first frame. */
    void sendToken(String token) throws Exception {
        keyed.get(5, TimeUnit.SECONDS);
        sendText("{\"token\":\"" + token + "\"}");
    }

    synchronized void sendText(String text) {
        byte[] sealed = crypto.seal(RelayCrypto.TEXT, text.getBytes(StandardCharsets.UTF_8));
        session.sendBinary(ByteBuffer.wrap(sealed), Callback.NOOP);
    }

    /** A relay control text, in clear (as the app's {@code register-push}). */
    void sendRelayText(String text) {
        session.sendText(text, Callback.NOOP);
    }

    /** The next text frame from the PC whose JSON {@code type} is {@code type}, waiting up to 10 s. */
    String nextText(String type) throws InterruptedException {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < end) {
            RelayCrypto.Opened frame = frames.poll(100, TimeUnit.MILLISECONDS);
            if (frame == null || frame.kind() != RelayCrypto.TEXT) continue;
            String text = new String(frame.payload(), StandardCharsets.UTF_8);
            if (text.contains("\"type\":\"" + type + "\"")) return text;
        }
        return null;
    }

    void close() {
        Session open = session;
        if (open != null && open.isOpen()) open.close();
    }

    private static String b64(byte[] bytes) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
