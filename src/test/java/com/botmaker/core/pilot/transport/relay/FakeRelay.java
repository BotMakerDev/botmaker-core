// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.pilot.transport.relay;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.eclipse.jetty.http.HttpHeader;
import org.eclipse.jetty.http.HttpStatus;
import org.eclipse.jetty.server.Handler;
import org.eclipse.jetty.server.Request;
import org.eclipse.jetty.server.Response;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.ServerConnector;
import org.eclipse.jetty.websocket.api.Callback;
import org.eclipse.jetty.websocket.api.Session;
import org.eclipse.jetty.websocket.api.StatusCode;
import org.eclipse.jetty.websocket.server.WebSocketUpgradeHandler;

import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A small stand-in for botmaker-relay, on Jetty, speaking its protocol so core's tests need no relay jar (the real
 * pair is proven end to end in Task 17). It copies the relay's behaviour, not its classes:
 *
 * <ul>
 *   <li>{@code RegisterHandler}: {@code POST /relay/register} answers {@code {pcId, pcSecret}};</li>
 *   <li>{@code Pairings}: PC sockets need {@code X-Pc-Id} and {@code Authorization: Bearer} or get 401; one control
 *       socket per {@code pcId}, a newer one sends {@code replaced} to the older and closes it (1000); a phone gets a
 *       {@code connId} and the PC {@code incoming}; {@code paired} is passed to the phone without its {@code connId},
 *       {@code refused} closes the phone with 1008 "The PC refused"; {@code forget-push} is counted; a data socket for
 *       no waiting phone is 404; closing either end of a pipe closes the other with 1000;</li>
 *   <li>{@code PhoneSocket}: with no PC the phone is told {@code offline}; its hello and first frames are held until
 *       the PC's data socket opens;</li>
 *   <li>{@code PipeEnd}: binary frames go to the other end unread; one {@code hello} per end crosses, a second closes
 *       that end with 1008; other text stays;</li>
 *   <li>{@code RelayServer}: {@code GET /health} answers 200.</li>
 * </ul>
 *
 * No caps, throttles, timeouts or push: the tests here do not reach them.
 */
final class FakeRelay implements AutoCloseable {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String BEARER = "Bearer ";

    private final Server server = new Server();
    private final Map<String, String> secrets = new ConcurrentHashMap<>();
    private final Map<String, AtomicInteger> controlOpens = new ConcurrentHashMap<>();
    private final Map<String, AtomicInteger> forgetPushes = new ConcurrentHashMap<>();
    /** Each {@code wake} message of a control socket, as the exact text it arrived in. */
    private final List<String> wakes = new java.util.concurrent.CopyOnWriteArrayList<>();
    private final AtomicInteger registrations = new AtomicInteger();
    private final AtomicInteger controlDials = new AtomicInteger();

    /** When not 0, every control socket upgrade is answered with this status (a WAF's 403, a 429, a 503). */
    volatile int controlStatus;
    /** When not 0, every registration is answered with this status. */
    volatile int registerStatus;
    /** Control sockets open and are closed at once (1011), as a relay that crashes on each one would. */
    volatile boolean flap;
    /** The PC's data sockets stop reading, so what the PC sends piles up in it (backpressure). */
    volatile boolean stallData;
    /** This many forget-push are answered push-nack (the relay could not store them), the rest push-ack. */
    final AtomicInteger nackForgets = new AtomicInteger();
    /** What a {@code claim} is answered with; null answers nothing. */
    volatile String claimAnswer = message("claimed", null, null);
    /** Every account message a control socket sent ({@code claim}, {@code join-open}, …), as its exact text, in order. */
    final java.util.concurrent.BlockingQueue<String> accountTexts = new java.util.concurrent.LinkedBlockingQueue<>();

    // Guarded by this.
    private final Map<String, Control> controls = new HashMap<>();
    private final Map<String, Phone> phones = new HashMap<>();

    private FakeRelay() {
    }

    static FakeRelay start() throws Exception {
        FakeRelay relay = new FakeRelay();
        relay.listen();
        return relay;
    }

    private void listen() throws Exception {
        ServerConnector connector = new ServerConnector(server);
        connector.setHost("127.0.0.1");
        connector.setPort(0);
        server.addConnector(connector);
        WebSocketUpgradeHandler sockets = WebSocketUpgradeHandler.from(server, container -> {
            container.setMaxBinaryMessageSize(4 * 1024 * 1024);
            container.setMaxTextMessageSize(4 * 1024 * 1024);
            container.addMapping("/relay/pc", (request, response, callback) -> {
                controlDials.incrementAndGet();
                int forced = controlStatus;
                if (forced != 0) {
                    Response.writeError(request, response, callback, forced);
                    return null;
                }
                String pcId = authorized(request, response, callback);
                return pcId == null ? null : new Control(pcId);
            });
            container.addMapping("/relay/pc/*", (request, response, callback) -> {
                String pcId = authorized(request, response, callback);
                if (pcId == null) return null;
                String connId = request.getHttpURI().getPath().substring("/relay/pc/".length());
                synchronized (this) {
                    Phone phone = phones.get(connId);
                    if (phone == null || !phone.pcId.equals(pcId) || phone.data != null) {
                        Response.writeError(request, response, callback, HttpStatus.NOT_FOUND_404);
                        return null;
                    }
                    Data data = new Data(phone);
                    phone.data = data;
                    return data;
                }
            });
            container.addMapping("/relay/phone/*", (request, response, callback) ->
                    new Phone(request.getHttpURI().getPath().substring("/relay/phone/".length())));
        });
        sockets.setHandler(new Handler.Abstract() {
            @Override
            public boolean handle(Request request, Response response, org.eclipse.jetty.util.Callback callback) {
                String path = request.getHttpURI().getPath();
                if ("/health".equals(path)) {
                    response.setStatus(200);
                    response.write(true, ByteBuffer.wrap("ok".getBytes(StandardCharsets.UTF_8)), callback);
                    return true;
                }
                if ("/relay/register".equals(path) && "POST".equals(request.getMethod())) {
                    int forced = registerStatus;
                    if (forced != 0) {
                        Response.writeError(request, response, callback, forced);
                        return true;
                    }
                    String pcId = pcId();
                    String secret = secret();
                    secrets.put(pcId, secret);
                    registrations.incrementAndGet();
                    String body = "{\"pcId\":\"" + pcId + "\",\"pcSecret\":\"" + secret + "\"}";
                    response.setStatus(200);
                    response.getHeaders().put(HttpHeader.CONTENT_TYPE, "application/json");
                    response.write(true, ByteBuffer.wrap(body.getBytes(StandardCharsets.UTF_8)), callback);
                    return true;
                }
                Response.writeError(request, response, callback, HttpStatus.NOT_FOUND_404);
                return true;
            }
        });
        server.setHandler(sockets);
        server.start();
    }

    /** {@code http://127.0.0.1:<port>}. */
    URI base() {
        return URI.create("http://127.0.0.1:" + ((ServerConnector) server.getConnectors()[0]).getLocalPort());
    }

    /** Drops {@code pcId}'s identity, as the relay's 90-day cleanup or a wiped store would. */
    void forget(String pcId) {
        secrets.remove(pcId);
    }

    /** Closes {@code pcId}'s control socket as a relay restart would (1001). */
    void kick(String pcId) {
        control(pcId).session.close(StatusCode.SHUTDOWN, "Restarting", Callback.NOOP);
    }

    /** Sends {@code text} on {@code pcId}'s control socket, as the relay's account messages come. */
    void tell(String pcId, String text) {
        control(pcId).session.sendText(text, Callback.NOOP);
    }

    /**
     * {@code pcId}'s control socket, waited for up to 10 s: the PC takes its socket as open on the upgrade's answer,
     * which can come before this side has kept it.
     */
    private synchronized Control control(String pcId) {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!controls.containsKey(pcId)) {
            long left = TimeUnit.NANOSECONDS.toMillis(end - System.nanoTime());
            if (left <= 0) throw new IllegalStateException("no control socket for " + pcId);
            try {
                wait(left);
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("stopped waiting for the control socket of " + pcId, stopped);
            }
        }
        return controls.get(pcId);
    }

    /** The next account message of {@code type} a control socket sent, skipping others, waiting up to 10 s; or null. */
    String nextAccount(String type) throws InterruptedException {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < end) {
            String text = accountTexts.poll(100, TimeUnit.MILLISECONDS);
            if (text != null && text.contains("\"type\":\"" + type + "\"")) return text;
        }
        return null;
    }

    /** An account message of {@code type} already sent, without waiting; or null. Removes nothing. */
    String nextAccountNow(String type) {
        return accountTexts.stream().filter(t -> t.contains("\"type\":\"" + type + "\"")).findFirst().orElse(null);
    }

    int registrations() {
        return registrations.get();
    }

    /** Control socket upgrades asked for, refused ones included. */
    int controlDials() {
        return controlDials.get();
    }

    int controlOpens(String pcId) {
        AtomicInteger count = controlOpens.get(pcId);
        return count == null ? 0 : count.get();
    }

    List<String> wakes() {
        return List.copyOf(wakes);
    }

    int forgetPushes(String pcId) {
        AtomicInteger count = forgetPushes.get(pcId);
        return count == null ? 0 : count.get();
    }

    synchronized boolean connected(String pcId) {
        return controls.containsKey(pcId);
    }

    @Override
    public void close() throws Exception {
        server.stop();
    }

    private String authorized(Request request, Response response, org.eclipse.jetty.util.Callback callback) {
        String pcId = request.getHeaders().get("X-Pc-Id");
        String authorization = request.getHeaders().get(HttpHeader.AUTHORIZATION);
        if (pcId != null && authorization != null && authorization.startsWith(BEARER)
                && authorization.substring(BEARER.length()).equals(secrets.get(pcId))) {
            return pcId;
        }
        Response.writeError(request, response, callback, HttpStatus.UNAUTHORIZED_401);
        return null;
    }

    private static String pcId() {
        String alphabet = "abcdefghijklmnopqrstuvwxyz234567";
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < 26; i++) out.append(alphabet.charAt(RANDOM.nextInt(32)));
        return out.toString();
    }

    private static String secret() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String message(String type, String field, String value) {
        return "{\"type\":\"" + type + "\",\"v\":1" + (field == null ? "" : ",\"" + field + "\":\"" + value + "\"") + "}";
    }

    /** {@code type} of a version-1 message, or null. */
    private static JsonNode parse(String text) {
        try {
            JsonNode node = JSON.readTree(text);
            return node != null && node.isObject() && node.path("v").asInt() == 1 && node.path("type").isTextual()
                    ? node : null;
        } catch (Exception e) {
            return null;
        }
    }

    private static boolean isHello(String text) {
        JsonNode node = parse(text);
        return node != null && "hello".equals(node.path("type").asText());
    }

    /** A PC's control socket. */
    public final class Control implements Session.Listener.AutoDemanding {
        final String pcId;
        final List<Phone> mine = new ArrayList<>();
        volatile Session session;

        Control(String pcId) {
            this.pcId = pcId;
        }

        /** Opened while {@link #flap} was on: it never answers a ping, so it never proves itself to the PC. */
        private volatile boolean flapping;

        @Override
        public void onWebSocketPing(ByteBuffer payload) {
            Session open = session;
            if (!flapping && open != null) open.sendPong(payload, Callback.NOOP);
        }

        @Override
        public void onWebSocketOpen(Session opened) {
            session = opened;
            flapping = flap;
            if (flapping) {
                // Shortly after the PC took the socket as open, well inside one ping interval.
                CompletableFuture.delayedExecutor(30, TimeUnit.MILLISECONDS)
                        .execute(() -> opened.close(StatusCode.SERVER_ERROR, "Flapping", Callback.NOOP));
                return;
            }
            Control old;
            List<Phone> orphans;
            synchronized (FakeRelay.this) {
                old = controls.put(pcId, this);
                FakeRelay.this.notifyAll();
                orphans = old == null ? List.of() : release(old);
            }
            controlOpens.computeIfAbsent(pcId, k -> new AtomicInteger()).incrementAndGet();
            if (old != null) {
                Session was = old.session;
                was.sendText(message("replaced", null, null),
                        Callback.from(() -> was.close(StatusCode.NORMAL, "Replaced", Callback.NOOP),
                                failure -> was.close(StatusCode.NORMAL, "Replaced", Callback.NOOP)));
            }
            orphans.forEach(phone -> phone.closePair("The PC reconnected"));
        }

        @Override
        public void onWebSocketText(String text) {
            JsonNode node = parse(text);
            if (node == null) return;
            String connId = node.path("connId").asText("");
            switch (node.path("type").asText()) {
                case "paired" -> {
                    Phone phone = phoneOf(connId);
                    if (phone != null) phone.session.sendText(message("paired", null, null), Callback.NOOP);
                }
                case "refused" -> {
                    Phone phone = phoneOf(connId);
                    if (phone != null) phone.session.close(StatusCode.POLICY_VIOLATION, "The PC refused", Callback.NOOP);
                }
                case "forget-push" -> {
                    forgetPushes.computeIfAbsent(pcId, k -> new AtomicInteger()).incrementAndGet();
                    // As the real relay: push-nack when it cannot store the change (busy, database down).
                    boolean refuse = nackForgets.getAndUpdate(n -> Math.max(0, n - 1)) > 0;
                    session.sendText(message(refuse ? "push-nack" : "push-ack", "of", "forget-push"), Callback.NOOP);
                }
                case "wake" -> wakes.add(text);
                case "claim" -> {
                    accountTexts.add(text);
                    String answer = claimAnswer;
                    if (answer != null) session.sendText(answer, Callback.NOOP);
                }
                case "release", "join-open", "approve", "refuse", "device-approved", "rekeyed" -> accountTexts.add(text);
                default -> {
                }
            }
        }

        private Phone phoneOf(String connId) {
            synchronized (FakeRelay.this) {
                Phone phone = phones.get(connId);
                return phone != null && phone.control == this ? phone : null;
            }
        }

        @Override
        public void onWebSocketClose(int status, String reason, Callback callback) {
            gone();
            callback.succeed();
        }

        @Override
        public void onWebSocketError(Throwable cause) {
            gone();
        }

        private void gone() {
            List<Phone> orphans;
            synchronized (FakeRelay.this) {
                controls.remove(pcId, this);
                orphans = release(this);
            }
            orphans.forEach(phone -> phone.closePair("The PC left"));
        }
    }

    /** Under the lock: every phone of {@code control}, taken off it. */
    private List<Phone> release(Control control) {
        List<Phone> out = new ArrayList<>(control.mine);
        control.mine.clear();
        out.forEach(phone -> phones.remove(phone.connId, phone));
        return out;
    }

    /**
     * One end of a pipe: forwards binary unread and one hello. It reads one frame at a time (explicit demand), so a
     * {@link #stallData stalled} data end stops reading and its PC's sends back up.
     */
    abstract class End implements Session.Listener {
        volatile Session session;
        private boolean helloSeen;

        abstract End peer();

        /** Holds what arrives before the peer exists; true when it was held. */
        boolean hold(Object frame) {
            return false;
        }

        /** Whether this end reads on now. */
        boolean reading() {
            return true;
        }

        void more() {
            Session open = session;
            if (open != null && reading()) open.demand();
        }

        @Override
        public void onWebSocketText(String text) {
            more();
            if (!isHello(text)) return;
            synchronized (this) {
                if (helloSeen) {
                    session.close(StatusCode.POLICY_VIOLATION, "One hello per end", Callback.NOOP);
                    return;
                }
                helloSeen = true;
            }
            if (hold(text)) return;
            End to = peer();
            if (to != null) to.session.sendText(text, Callback.NOOP);
        }

        @Override
        public void onWebSocketBinary(ByteBuffer payload, Callback callback) {
            byte[] copy = new byte[payload.remaining()];
            payload.get(copy);
            callback.succeed();
            more();
            if (hold(copy)) return;
            End to = peer();
            if (to != null) to.session.sendBinary(ByteBuffer.wrap(copy), Callback.NOOP);
        }

        @Override
        public void onWebSocketClose(int status, String reason, Callback callback) {
            left();
            callback.succeed();
        }

        @Override
        public void onWebSocketError(Throwable cause) {
            left();
        }

        abstract void left();
    }

    /** {@code /relay/phone/{pcId}}. */
    public final class Phone extends End {
        final String pcId;
        String connId;
        Control control;
        volatile Data data;
        private List<Object> early = new ArrayList<>();

        Phone(String pcId) {
            this.pcId = pcId;
        }

        @Override
        End peer() {
            return data;
        }

        @Override
        public void onWebSocketOpen(Session opened) {
            session = opened;
            opened.demand();
            Control link;
            synchronized (FakeRelay.this) {
                link = controls.get(pcId);
                if (link != null) {
                    connId = pcId();
                    control = link;
                    link.mine.add(this);
                    phones.put(connId, this);
                }
            }
            if (link == null) {
                opened.sendText(message("offline", null, null),
                        Callback.from(() -> opened.close(StatusCode.NORMAL, "Offline", Callback.NOOP),
                                failure -> opened.close(StatusCode.NORMAL, "Offline", Callback.NOOP)));
            } else {
                link.session.sendText(message("incoming", "connId", connId), Callback.NOOP);
            }
        }

        @Override
        synchronized boolean hold(Object frame) {
            if (early == null) return false;
            early.add(frame);
            return true;
        }

        /** The PC's data socket opened: sends what was held, in order. */
        synchronized void attach() {
            for (Object frame : early) {
                if (frame instanceof byte[] bytes) {
                    data.session.sendBinary(ByteBuffer.wrap(bytes), Callback.NOOP);
                } else {
                    data.session.sendText((String) frame, Callback.NOOP);
                }
            }
            early = null;
        }

        void closePair(String reason) {
            close(session, reason);
            Data end = data;
            if (end != null) close(end.session, reason);
        }

        @Override
        void left() {
            synchronized (FakeRelay.this) {
                if (connId != null) phones.remove(connId, this);
                if (control != null) control.mine.remove(this);
            }
            Data end = data;
            if (end != null) close(end.session, "The other end left");
        }
    }

    /** {@code /relay/pc/{connId}}. */
    public final class Data extends End {
        final Phone phone;

        Data(Phone phone) {
            this.phone = phone;
        }

        @Override
        End peer() {
            return phone;
        }

        @Override
        public void onWebSocketOpen(Session opened) {
            session = opened;
            phone.attach();
            opened.demand();
        }

        @Override
        boolean reading() {
            return !stallData;
        }

        @Override
        void left() {
            synchronized (FakeRelay.this) {
                phones.remove(phone.connId, phone);
                if (phone.control != null) phone.control.mine.remove(phone);
            }
            close(phone.session, "The other end left");
        }
    }

    private static void close(Session session, String reason) {
        if (session != null && session.isOpen()) session.close(StatusCode.NORMAL, reason, Callback.NOOP);
    }
}
