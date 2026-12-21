// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.pilot.transport.relay;

import com.botmaker.core.pilot.PairingStore;
import com.botmaker.shared.Diag;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.eclipse.jetty.client.HttpClient;
import org.eclipse.jetty.util.thread.QueuedThreadPool;
import org.eclipse.jetty.util.thread.ScheduledExecutorScheduler;
import org.eclipse.jetty.websocket.api.Callback;
import org.eclipse.jetty.websocket.api.Session;
import org.eclipse.jetty.websocket.client.ClientUpgradeRequest;
import org.eclipse.jetty.websocket.client.WebSocketClient;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;

/**
 * This PC's side of the relay: its identity ({@code POST /relay/register}), its control socket ({@code /relay/pc}),
 * and one {@link PhoneBridge} per phone the relay announces with {@code incoming}.
 *
 * <p>The control socket is pinged every {@link Timing#ping}. When it drops, it is dialled again after a backoff of
 * {@link Timing#firstBackoff}, doubling to {@link Timing#maxBackoff}, each wait with up to half taken off at random.
 * {@link #lost} completes on {@code replaced} (another core took this PC's place: it is never dialled again), after
 * {@link Timing#maxFailures} failed dials in a row, or when a freshly registered identity is refused at once. A
 * socket that drops before it proved itself (a message or a pong, or one {@link Timing#ping} up) counts as a failed
 * dial; one that proved itself resets the count. Only a 401 means the identity is gone (ruling R16): the PC registers
 * again, and keeps its old id and secret until a new pair came back; a 403, a 429 or a 5xx is a failed dial.
 *
 * <p>Nothing secret is logged or put in a message: the PC's secret, the relay key, the token and what phones send stay
 * out of every log line, exception and {@link #toString}. Ids, close codes and counts only.
 */
public final class RelayClient implements AutoCloseable {

    /**
     * The clocks, injectable so tests run in milliseconds.
     *
     * @param ping           how often the control and data sockets are pinged (30 s)
     * @param firstBackoff   the first wait before dialling a dropped control socket again (1 s)
     * @param maxBackoff     the longest wait (60 s)
     * @param maxFailures    failed dials in a row after which the relay is lost (10)
     * @param connectTimeout how long a dial, a registration or a health check may take (10 s)
     */
    public record Timing(Duration ping, Duration firstBackoff, Duration maxBackoff, int maxFailures,
                         Duration connectTimeout) {

        public static final Timing DEFAULT = new Timing(Duration.ofSeconds(30), Duration.ofSeconds(1),
                Duration.ofSeconds(60), 10, Duration.ofSeconds(10));

        /**
         * The wait before dial {@code attempt} (from 1): {@link #firstBackoff} doubled each attempt up to
         * {@link #maxBackoff}, times {@code 0.5 + random / 2}.
         *
         * @param random in {@code [0, 1]}: the jitter
         */
        public Duration backoff(int attempt, double random) {
            long max = maxBackoff.toNanos();
            long wait = Math.min(firstBackoff.toNanos(), max);
            for (int i = 1; i < attempt && wait < max; i++) wait = Math.min(max, wait * 2);
            return Duration.ofNanos(Math.round(wait * (0.5 + 0.5 * random)));
        }
    }

    /** Why the relay could not be used; its message is a sentence a client shows, with nothing secret in it. */
    public static final class Failure extends Exception {
        private final boolean fatal;

        Failure(String message, boolean fatal) {
            super(message, null, false, false);
            this.fatal = fatal;
        }
    }

    public static final String UNREACHABLE = "The BotMaker relay cannot be reached.";
    public static final String UNREACHABLE_FIX = "Check this PC's internet, or pick another way to connect.";
    static final String REGISTER_LIMITED =
            "The BotMaker relay takes no new PC from this address for now; try again within the hour.";
    static final String NOT_ACCEPTED = "The BotMaker relay did not accept this PC.";

    /** The relay's own cap on a message ({@code Pairings.MAX_MESSAGE}); the local socket gets the same. */
    static final int MAX_MESSAGE = 4 * 1024 * 1024;
    /** More phones than the relay lets in ({@code Pairings.MAX_PHONES} is 4): a stranger beyond is ignored. */
    static final int MAX_BRIDGES = 8;

    /** The least time between two wakes of this PC; the relay holds the same cap on its side. */
    static final Duration WAKE_GAP = Duration.ofMinutes(1);

    static final String TAG = "Pilot";
    private static final Pattern ID = Pattern.compile("[a-z2-7]{26}");
    private static final Pattern SECRET = Pattern.compile("[A-Za-z0-9_-]{43}");
    private static final Duration HEALTH_TIMEOUT = Duration.ofSeconds(5);
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final SecureRandom RANDOM = new SecureRandom();

    private final URI base;
    private final String root;
    private final PairingStore store;
    private final Timing timing;
    private final LongSupplier nanos;
    /** Guards {@link #wokenAt}; taken before {@link #lock}, never the other way round. */
    private final Object wakeLock = new Object();
    /** When the last wake went, by {@link #nanos}; null before the first. */
    private Long wokenAt;
    private final CompletableFuture<Void> lost = new CompletableFuture<>();
    private final Set<PhoneBridge> bridges = ConcurrentHashMap.newKeySet();
    private final RelayAccount account;

    private final Object lock = new Object();
    // Guarded by lock.
    private WebSocketClient sockets;
    private ScheduledExecutorService timer;
    private Control control;
    private int failures;
    private boolean ended;
    private int port;

    public RelayClient(URI base, PairingStore store, Timing timing) {
        this(base, store, timing, System::nanoTime);
    }

    /** @param nanos the clock the wake cap is read from, like {@link System#nanoTime}; a test's own is stepped by hand */
    public RelayClient(URI base, PairingStore store, Timing timing, LongSupplier nanos) {
        this.base = base;
        this.root = trimmed(base);
        this.store = store;
        this.timing = timing;
        this.nanos = nanos;
        this.account = new RelayAccount(this, store);
    }

    /** This PC's account side: claim, join requests, re-key. */
    public com.botmaker.core.pilot.account.PcAccount account() {
        return account;
    }

    /**
     * The reset a {@code rekey-due} runs before it seals the new pairing: the Pilot's token reset (a new pairing token
     * and relay key). A re-key the relay asked for earlier runs now.
     */
    public void rekeyWith(Runnable reset) {
        account.rekeyWith(reset);
    }

    /**
     * A bridged phone proved itself with a {@code device} message: its key is trusted for a re-key, and the relay is
     * told when this PC is claimed.
     */
    boolean deviceOverPipe(String deviceId, byte[] publicKey, String idToken) {
        return account.deviceOverPipe(deviceId, publicKey, idToken);
    }

    /**
     * Tells the relay to push this PC's phones, if the control socket is up and no wake went in the last
     * {@link #WAKE_GAP}. Otherwise the wake is dropped, never queued: it would be stale by the time a socket came back,
     * and a dropped one does not use up the minute.
     *
     * @return whether the wake was sent
     */
    public boolean wake() {
        synchronized (wakeLock) {
            long now = nanos.getAsLong();
            if (wokenAt != null && now - wokenAt < WAKE_GAP.toNanos()) return false;
            if (!sendControl(RelayMessages.wake())) return false;
            wokenAt = now;
            return true;
        }
    }

    /** {@code base} as text without a trailing slash. */
    public static String trimmed(URI base) {
        String text = base.toString();
        return text.endsWith("/") ? text.substring(0, text.length() - 1) : text;
    }

    /** {@code path} on the relay as a socket address: {@code ws} for {@code http}, {@code wss} for {@code https}. */
    public static URI socketUri(URI base, String path) {
        String text = trimmed(base);
        if (text.startsWith("https:")) return URI.create("wss:" + text.substring("https:".length()) + path);
        if (text.startsWith("http:")) return URI.create("ws:" + text.substring("http:".length()) + path);
        return URI.create(text + path);
    }

    /** Whether the relay's {@code /health} answers 200. Blocks up to 5 s. */
    public boolean healthy() {
        Duration wait = timing.connectTimeout().compareTo(HEALTH_TIMEOUT) < 0 ? timing.connectTimeout() : HEALTH_TIMEOUT;
        try (java.net.http.HttpClient http = java.net.http.HttpClient.newBuilder().connectTimeout(wait).build()) {
            HttpResponse<Void> answer = http.send(HttpRequest.newBuilder(URI.create(root + "/health")).timeout(wait)
                    .GET().build(), HttpResponse.BodyHandlers.discarding());
            return answer.statusCode() == 200;
        } catch (IOException | IllegalArgumentException e) {
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /**
     * Registers this PC if it has no identity, opens the control socket, and keeps it open from now on. Phones are
     * bridged to {@code ws://127.0.0.1:<port>/ws}.
     *
     * @return the PC's id at the relay
     */
    public String open(int port) throws Failure {
        synchronized (lock) {
            if (ended) throw new Failure(UNREACHABLE, false);
            this.port = port;
            start();
        }
        Control opened = connectOrRenew();
        synchronized (lock) {
            if (ended) {
                opened.close();
                throw new Failure(UNREACHABLE, false);
            }
            long every = timing.ping().toMillis();
            timer.scheduleAtFixedRate(this::ping, every, every, TimeUnit.MILLISECONDS);
        }
        adopt(opened);
        Diag.info(TAG, "relay: PC " + store.relayId() + " connected");
        return store.relayId();
    }

    /** Completes when the relay is gone for good: see the class. Never for {@link #close}. */
    public CompletionStage<Void> lost() {
        return lost;
    }

    /**
     * The end-to-end key of the pairing link, minted (32 random bytes, base64url without padding) when the store has
     * none: at the first link after a start or a token reset.
     */
    public String key() {
        synchronized (lock) {
            String key = store.relayKey();
            if (key == null || key.isBlank()) {
                byte[] fresh = new byte[32];
                RANDOM.nextBytes(fresh);
                key = Base64.getUrlEncoder().withoutPadding().encodeToString(fresh);
                store.relayKey(key);
            }
            return key;
        }
    }

    /** The token was reset: the relay forgets this PC's push registrations, and every bridged phone is refused. */
    public void tokenReset() {
        // Owed until the relay took it: a control socket that is down, or whose send fails, sends it on the next one.
        store.relayForgetPush(true);
        Control now;
        synchronized (lock) {
            now = control;
        }
        if (now != null) sendForget(now);
        bridges.forEach(bridge -> bridge.refuse("token reset"));
    }

    /** Sends the owed {@code forget-push} on {@code to}; only a completed send clears the debt. */
    private void sendForget(Control to) {
        to.send(RelayMessages.forgetPush(), Callback.from(() -> store.relayForgetPush(false),
                failure -> store.relayForgetPush(true)));
    }

    /** How long after a relay's {@code push-nack} of {@code forget-push} it is sent again. Tests shorten it. */
    static volatile Duration forgetRetry = Duration.ofSeconds(30);
    /** A forget-push resend is scheduled; one at a time. */
    private final java.util.concurrent.atomic.AtomicBoolean forgetRetrying =
            new java.util.concurrent.atomic.AtomicBoolean();

    /**
     * The relay could not store the forget-push (busy, database down): it is owed again, sent on the control socket
     * up then ({@link #forgetRetry} later), or on the next one. An older relay never answers; the send clears it.
     */
    private void forgetRefused() {
        store.relayForgetPush(true);
        Diag.info(TAG, "relay: forget-push not stored by the relay, sent again later");
        if (!forgetRetrying.compareAndSet(false, true)) return;
        later(() -> {
            forgetRetrying.set(false);
            Control now;
            synchronized (lock) {
                now = ended ? null : control;
            }
            if (now != null && store.relayForgetPush()) sendForget(now);
        }, forgetRetry);
    }

    @Override
    public void close() {
        Control was;
        WebSocketClient client;
        ScheduledExecutorService clock;
        synchronized (lock) {
            ended = true;
            was = control;
            control = null;
            client = sockets;
            clock = timer;
        }
        shut(was, clock);
        account.close();
        if (client != null) {
            try {
                client.stop();
            } catch (Exception e) {
                Diag.warn(TAG, "relay: the socket client did not stop (" + e.getClass().getSimpleName() + ")");
            }
        }
    }

    // --- the control socket ---

    /** Under the lock: the socket client and the timer, once. */
    private void start() throws Failure {
        if (sockets != null) return;
        QueuedThreadPool threads = new QueuedThreadPool();
        threads.setName("pilot-relay");
        threads.setDaemon(true);
        HttpClient http = new HttpClient();
        http.setExecutor(threads);
        http.setScheduler(new ScheduledExecutorScheduler("pilot-relay-scheduler", true));
        http.setConnectTimeout(timing.connectTimeout().toMillis());
        WebSocketClient client = new WebSocketClient(http);
        client.setIdleTimeout(Duration.ofMinutes(5));
        client.setMaxBinaryMessageSize(MAX_MESSAGE);
        client.setMaxTextMessageSize(MAX_MESSAGE);
        client.setConnectTimeout(timing.connectTimeout().toMillis());
        try {
            client.start();
        } catch (Exception e) {
            Diag.warn(TAG, "relay: the socket client did not start (" + e.getClass().getSimpleName() + ")");
            throw new Failure(UNREACHABLE, false);
        }
        sockets = client;
        timer = Executors.newSingleThreadScheduledExecutor(task -> {
            Thread thread = new Thread(task, "pilot-relay-timer");
            thread.setDaemon(true);
            return thread;
        });
    }

    /**
     * Dials the control socket with the kept identity, registering one first if there is none. Only a 401 means the
     * relay forgot this PC (ruling R16): it registers again, and the old id and secret are replaced only once a new pair
     * came back. A 403 (Cloudflare's WAF, CrowdSec's bouncer), a 429 or a 5xx is an ordinary failure, and so is a
     * registration that fails: the kept identity stays, so no phone loses its pairing to a passing block.
     */
    private Control connectOrRenew() throws Failure {
        String id = store.relayId();
        String secret = store.relaySecret();
        if (id == null || secret == null || !ID.matcher(id).matches()) {
            register();
            return connectAsNew();
        }
        try {
            return connect(id, secret);
        } catch (Gone gone) {
            Diag.warn(TAG, "relay: the relay no longer knows PC " + id + "; registering again");
            register();
            return connectAsNew();
        }
    }

    private Control connectAsNew() throws Failure {
        try {
            return connect(store.relayId(), store.relaySecret());
        } catch (Gone again) {
            Diag.warn(TAG, "relay: a new PC " + store.relayId() + " was refused at once");
            throw new Failure(NOT_ACCEPTED, true);
        }
    }

    /** {@code POST /relay/register}; keeps the id and secret it answers. */
    private void register() throws Failure {
        HttpResponse<String> answer;
        try (java.net.http.HttpClient http = java.net.http.HttpClient.newBuilder()
                .connectTimeout(timing.connectTimeout()).build()) {
            answer = http.send(HttpRequest.newBuilder(URI.create(root + "/relay/register"))
                    .timeout(timing.connectTimeout()).POST(HttpRequest.BodyPublishers.noBody()).build(),
                    HttpResponse.BodyHandlers.ofString());
        } catch (IOException | IllegalArgumentException e) {
            Diag.warn(TAG, "relay: registering failed (" + e.getClass().getSimpleName() + ")");
            throw new Failure(UNREACHABLE, false);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new Failure(UNREACHABLE, false);
        }
        if (answer.statusCode() == 429) throw new Failure(REGISTER_LIMITED, false);
        if (answer.statusCode() != 200) {
            Diag.warn(TAG, "relay: registering answered " + answer.statusCode());
            throw new Failure(UNREACHABLE, false);
        }
        String id;
        String secret;
        try {
            JsonNode body = JSON.readTree(answer.body());
            id = body.path("pcId").asText("");
            secret = body.path("pcSecret").asText("");
        } catch (IOException e) {
            id = "";
            secret = "";
        }
        if (!ID.matcher(id).matches() || !SECRET.matcher(secret).matches()) {
            Diag.warn(TAG, "relay: registering answered no valid identity");
            throw new Failure(UNREACHABLE, false);
        }
        store.relaySecret(secret);
        store.relayId(id);
        Diag.info(TAG, "relay: registered as PC " + id);
    }

    /** The relay does not know the PC's identity (401). */
    private static final class Gone extends Exception {
        Gone() {
            super(null, null, false, false);
        }
    }

    private Control connect(String id, String secret) throws Failure, Gone {
        ClientUpgradeRequest request = new ClientUpgradeRequest(socketUri(base, "/relay/pc"));
        request.setHeader("Authorization", "Bearer " + secret);
        request.setHeader("X-Pc-Id", id);
        request.setTimeout(timing.connectTimeout().toMillis(), TimeUnit.MILLISECONDS);
        Control dialled = new Control();
        CompletableFuture<Session> future;
        WebSocketClient client;
        synchronized (lock) {
            client = sockets;
        }
        if (client == null) throw new Failure(UNREACHABLE, false);
        try {
            future = client.connect(dialled, request);
        } catch (IOException e) {
            throw new Failure(UNREACHABLE, false);
        }
        try {
            future.get(timing.connectTimeout().toMillis() + 1_000, TimeUnit.MILLISECONDS);
            return dialled;
        } catch (ExecutionException e) {
            int status = statusOf(e.getCause());
            if (status == 401) throw new Gone();
            Diag.info(TAG, "relay: control socket of PC " + id + " not opened ("
                    + (status > 0 ? "HTTP " + status : e.getCause().getClass().getSimpleName()) + ")");
            throw new Failure(UNREACHABLE, false);
        } catch (TimeoutException e) {
            dialled.abandon();
            future.cancel(true);
            throw new Failure(UNREACHABLE, false);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            dialled.abandon();
            future.cancel(true);
            throw new Failure(UNREACHABLE, false);
        }
    }

    /** The HTTP status of a refused upgrade, or 0. */
    static int statusOf(Throwable failure) {
        for (Throwable t = failure; t != null; t = t.getCause()) {
            if (t instanceof org.eclipse.jetty.websocket.api.exceptions.UpgradeException up) {
                return up.getResponseStatusCode();
            }
            if (t instanceof org.eclipse.jetty.websocket.core.exception.UpgradeException up) {
                return up.getResponseStatusCode();
            }
        }
        return 0;
    }

    /**
     * {@code opened} is the control socket now; a forget-push owed goes first. The failure count is reset only once the
     * socket proves itself ({@link #confirm}), so one that opens and drops at once still adds up to {@link #lost}.
     */
    private void adopt(Control opened) {
        boolean stopped;
        boolean dropped = false;
        synchronized (lock) {
            stopped = ended;
            if (!stopped) {
                dropped = opened.gone;
                if (!dropped) {
                    control = opened;
                    try {
                        if (timer != null) {
                            timer.schedule(() -> confirm(opened), timing.ping().toNanos(), TimeUnit.NANOSECONDS);
                        }
                    } catch (RejectedExecutionException closing) {
                        // Closed meanwhile.
                    }
                }
            }
        }
        if (stopped) {
            opened.close();
        } else if (dropped) {
            if (countFailure(opened)) redialLater();
        } else if (store.relayForgetPush()) {
            sendForget(opened);
        }
    }

    /** {@code proven} heard from the relay, or stayed up one ping interval: the dials start counting from 0 again. */
    private void confirm(Control proven) {
        synchronized (lock) {
            if (proven.confirmed) return;
            proven.confirmed = true;
            if (control == proven) failures = 0;
        }
    }

    /**
     * Counts a socket that dropped before it proved itself as a failed dial; true when dialling goes on, false when
     * that made {@link Timing#maxFailures} and the relay is lost.
     */
    private boolean countFailure(Control was) {
        int count;
        synchronized (lock) {
            if (was.confirmed) return true;
            count = ++failures;
        }
        if (count < timing.maxFailures()) return true;
        lose(count + " dials failed");
        return false;
    }

    private boolean ended() {
        synchronized (lock) {
            return ended;
        }
    }

    private void dropped(Control was, int status) {
        synchronized (lock) {
            if (was.gone) return;
            was.gone = true;
            if (control != was || ended) return;
            control = null;
        }
        Diag.info(TAG, "relay: control socket of PC " + store.relayId() + " closed (" + status + "); dialling again");
        if (countFailure(was)) redialLater();
    }

    private void redialLater() {
        synchronized (lock) {
            if (ended) return;
            Duration wait = timing.backoff(failures + 1, RANDOM.nextDouble());
            try {
                timer.schedule(this::redial, wait.toNanos(), TimeUnit.NANOSECONDS);
            } catch (RejectedExecutionException stopping) {
                // Closed meanwhile.
            }
        }
    }

    private void redial() {
        if (ended()) return;
        Control opened;
        try {
            opened = connectOrRenew();
        } catch (Failure failure) {
            if (failure.fatal) {
                lose("identity refused");
                return;
            }
            int count;
            synchronized (lock) {
                count = ++failures;
            }
            Diag.info(TAG, "relay: dial " + count + " of PC " + store.relayId() + " failed");
            if (count >= timing.maxFailures()) {
                lose(count + " dials failed");
            } else {
                redialLater();
            }
            return;
        }
        adopt(opened);
        Diag.info(TAG, "relay: PC " + store.relayId() + " connected again");
    }

    /** {@code was} told this PC another socket took its place: never dial again. */
    private void replaced(Control was) {
        synchronized (lock) {
            if (control != was) return;
        }
        lose("replaced by another connection of this PC");
    }

    /** The relay is gone for good: everything stops and {@link #lost} completes. */
    private void lose(String why) {
        Control was;
        ScheduledExecutorService clock;
        synchronized (lock) {
            if (ended) return;
            ended = true;
            was = control;
            control = null;
            clock = timer;
        }
        Diag.warn(TAG, "relay: PC " + store.relayId() + " lost the relay (" + why + ")");
        shut(was, clock);
        lost.complete(null);
    }

    private void shut(Control was, ScheduledExecutorService clock) {
        if (clock != null) clock.shutdownNow();
        if (was != null) was.close();
        bridges.forEach(PhoneBridge::end);
    }

    private void ping() {
        Control now;
        synchronized (lock) {
            now = control;
        }
        if (now != null) now.ping();
        bridges.forEach(PhoneBridge::ping);
    }

    // --- phones ---

    /** The relay announced a phone on {@code connId}: bridge it. */
    private void incoming(String connId) {
        if (!ID.matcher(connId).matches() || bridges.size() >= MAX_BRIDGES) {
            Diag.info(TAG, "relay: a phone was ignored (" + bridges.size() + " bridged)");
            return;
        }
        WebSocketClient client;
        int local;
        synchronized (lock) {
            if (ended) return;
            client = sockets;
            local = port;
        }
        PhoneBridge bridge = new PhoneBridge(this, connId, local);
        bridges.add(bridge);
        bridge.start(client, socketUri(base, "/relay/pc/" + connId), store.relayId(), store.relaySecret());
    }

    /** The relay key as bytes, or null when none is kept or it is not 32 bytes. */
    byte[] keyBytes() {
        String key = store.relayKey();
        if (key == null) return null;
        try {
            byte[] bytes = Base64.getUrlDecoder().decode(key);
            return bytes.length == 32 ? bytes : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** Sends {@code text} on the control socket; false when none is open. */
    boolean sendControl(String text) {
        Control now;
        synchronized (lock) {
            now = control;
        }
        return now != null && now.send(text);
    }

    WebSocketClient sockets() {
        synchronized (lock) {
            return sockets;
        }
    }

    /** Runs {@code task} after {@code wait}, or now when the client is closing. */
    void later(Runnable task, Duration wait) {
        synchronized (lock) {
            if (timer != null && !ended) {
                try {
                    timer.schedule(task, wait.toNanos(), TimeUnit.NANOSECONDS);
                    return;
                } catch (RejectedExecutionException stopping) {
                    // Run below.
                }
            }
        }
        task.run();
    }

    void ended(PhoneBridge bridge) {
        bridges.remove(bridge);
    }

    /** The phones bridged now. */
    Set<PhoneBridge> bridges() {
        return Set.copyOf(bridges);
    }

    @Override
    public String toString() {
        boolean connected;
        synchronized (lock) {
            connected = control != null;
        }
        return "RelayClient[pc=" + store.relayId() + ", " + (connected ? "connected" : "not connected") + ", "
                + bridges.size() + " phones]";
    }

    /** The control socket. Small messages only, so it reads as fast as they come. Public because Jetty calls it. */
    public final class Control implements Session.Listener.AutoDemanding {
        private volatile Session session;
        private volatile boolean abandoned;
        /** Guarded by the client's lock: this socket closed or failed. */
        boolean gone;
        /** Guarded by the client's lock: the relay answered on it, or it stayed up one ping interval. */
        boolean confirmed;

        @Override
        public void onWebSocketOpen(Session opened) {
            session = opened;
            if (abandoned) opened.close();
        }

        @Override
        public void onWebSocketPong(ByteBuffer payload) {
            confirm(this);
        }

        @Override
        public void onWebSocketText(String text) {
            confirm(this);
            switch (RelayMessages.type(text)) {
                case "incoming" -> {
                    String connId = RelayMessages.field(text, "connId");
                    if (connId != null) incoming(connId);
                }
                case "replaced" -> replaced(this);
                case "push-nack" -> {
                    if ("forget-push".equals(RelayMessages.field(text, "of"))) forgetRefused();
                }
                case "claimed", "claim-refused", "join-request", "join-reveal", "rekey-due", "open-bot", "error" ->
                        account.handle(RelayMessages.type(text), text);
                default -> {
                }
            }
        }

        @Override
        public void onWebSocketClose(int status, String reason, Callback callback) {
            callback.succeed();
            dropped(this, status);
        }

        @Override
        public void onWebSocketError(Throwable cause) {
            dropped(this, -1);
        }

        void abandon() {
            abandoned = true;
            Session open = session;
            if (open != null) open.close();
        }

        boolean send(String text) {
            Session open = session;
            if (open == null || !open.isOpen()) return false;
            open.sendText(text, Callback.NOOP);
            return true;
        }

        /** Sends {@code text}; {@code done} hears whether it went, a socket that is not open failing it at once. */
        void send(String text, Callback done) {
            Session open = session;
            if (open == null || !open.isOpen()) {
                done.fail(new IllegalStateException("not open"));
                return;
            }
            open.sendText(text, done);
        }

        void ping() {
            Session open = session;
            if (open != null && open.isOpen()) open.sendPing(ByteBuffer.allocate(0), Callback.NOOP);
        }

        void close() {
            Session open = session;
            if (open != null && open.isOpen()) open.close(1000, "Closed", Callback.NOOP);
        }
    }
}
