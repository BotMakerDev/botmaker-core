// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.pilot;

import com.botmaker.core.pilot.transport.PilotTransport;
import com.botmaker.core.pilot.transport.TransportKind;
import com.botmaker.core.runview.RunRoutes;
import com.botmaker.core.runview.RunRoute;
import com.botmaker.core.runview.TargetCapture;
import com.botmaker.core.runview.RunViews;
import com.botmaker.core.pilot.PilotMessages.RunState;
import com.botmaker.plugin.api.Runs;
import com.botmaker.plugin.api.TraceLine;
import com.botmaker.session.DesktopSession;
import com.botmaker.session.Preview;
import com.botmaker.session.video.VideoPacket;
import com.botmaker.shared.Diag;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import javax.imageio.ImageIO;
import org.eclipse.jetty.server.Request;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.ServerConnector;
import org.eclipse.jetty.server.handler.ResourceHandler;
import org.eclipse.jetty.util.resource.ResourceFactory;
import org.eclipse.jetty.websocket.api.Callback;
import org.eclipse.jetty.websocket.api.Session;
import org.eclipse.jetty.websocket.server.WebSocketUpgradeHandler;

import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.UUID;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.BiFunction;
import java.util.Optional;
import java.util.Set;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The remote <b>BotPilot</b> server: one embedded Jetty instance that serves the pilot web app as static files and
 * speaks a WebSocket protocol at {@code /ws?token=…} carrying, over a single connection:
 *
 * <ul>
 *   <li><b>binary</b> server→client: a live JPEG frame of the bot's target surface, prefixed with a 16-byte
 *       header ({@code sx,sy,sw,sh} as big-endian int32) so the client can map overlays. Loss-tolerant —
 *       a frame is <em>dropped</em> for any client whose previous send is still in flight (backpressure).</li>
 *   <li><b>binary</b> server→client, <em>instead of</em> the above for a client that asked: one H.264 access
 *       unit behind a {@link #BINARY_H264} tag byte, at the encoder's own pace rather than the frame loop's —
 *       see {@link #followVideo}.</li>
 *   <li><b>binary</b> server→client, to the one phone that opened a parameter's own editor: a picture of it behind a
 *       {@link PhonePicker#BINARY_PICKER} tag byte, the length of its facts (big-endian int32), the facts (JSON:
 *       its number, size, title and text fields) and a JPEG, empty while nothing of it may leave this PC.</li>
 *   <li><b>text</b> server→client: what the run's views draw over the picture ({@code {"type":"telemetry",…}},
 *       written by {@link RunViews#overlay}), run-state
 *       ({@code {"type":"state","run":"running|stopped|paused","backgroundInput":true}}, plus a
 *       {@code "reason"} sentence while the stream has no frames to send — see {@link #reportEmpty}) and the
 *       video stream's start/stop ({@code {"type":"video","codec":"avc1.42E01E","sx":…}}), the run's trace
 *       lines ({@code {"type":"trace","line":{"ts":…,"level":"debug","source":"Vision","text":…,"count":1}}},
 *       the last {@link #TRACE_BACKLOG} of them replayed to a phone that connects mid-run), on connect the
 *       input kinds this host takes ({@code {"type":"input","kinds":["tap",…,"key","text"]}}), and a
 *       {@code {"type":"notice","text":…}} when a key or text was not sent.</li>
 *   <li><b>text</b> client→server: control commands ({@code {"cmd":"start|stop|pause|resume"}}), the
 *       Interact arm/disarm ({@code {"cmd":"interact","on":true}}), once armed, manual gestures
 *       ({@code {"cmd":"input","kind":"tap|down|move|up|scroll","x":…,"y":…,"button":1,"amount":-3}} in
 *       absolute screen coordinates — see {@link PilotInputService}), keys and text
 *       ({@code {"cmd":"input","kind":"key","key":"ENTER"}}, {@code {"cmd":"input","kind":"text","text":"hi"}};
 *       an unknown kind is ignored and logged) and the codec negotiation
 *       ({@code {"cmd":"hello","accept":["h264"]}} — see {@link #handleHello}).</li>
 * </ul>
 *
 * <p><b>Several runs, one view.</b> The phone is sent {@code {"type":"runs","selected":id,"runs":[{id,bot,state,
 * startedMillis}]}}, the live runs of this PC by the core's run id, and picks its own with
 * {@code {"cmd":"select","run":id}} (kept per socket; none: the run the open project holds, else the first). The
 * pilot holds a view for the open project's run alone: a phone on another run is told it is running and why nothing
 * shows, is sent no picture, trace or overlay, and its commands are refused. Every message about a run names it
 * ({@code runId}); a command's {@code run} must be the one it is shown. A phone that never lists or selects (the
 * released app) is shown the open project exactly as before.
 *
 * <p><b>Two frame formats, and only one of them is negotiated.</b> JPEG is what every client gets and what
 * every client got before there was anything to negotiate; H.264 is offered only to a client that asks for it
 * by name, only on a session route, and only while an encoder is actually producing. Every step of that can
 * fail — no {@code ffmpeg}, no working encoder, no {@code VideoDecoder} in the phone's WebView, a route that is
 * an emulator — and every failure lands on the JPEG path, which is why it is not a fallback so much as the
 * floor.
 *
 * <p>Interact is <b>armed per connection</b> and starts disarmed: a passive viewer must never poke the game
 * because someone brushed the screen, and a leaked URL must not become a remote desktop.
 *
 * <p>It is meant to be reachable remotely over a tunnel, so the WS handshake is token-gated. Which surface is shown
 * comes from {@link RunRoutes}, its pixels from {@link TargetCapture}, its text messages from
 * {@link PilotMessages}.
 */
public final class PilotServer implements AutoCloseable {

    /**
     * The frame rate the loop <em>aims</em> for. Raised from 12 once a session frame stopped costing three codec
     * passes ({@link Preview}); a route that can't sustain it simply runs slower, because
     * {@link #tick} never queues a frame behind an unfinished one.
     */
    static final int FRAME_FPS = 24;

    private static final long FRAME_PERIOD_MS = 1000L / FRAME_FPS;

    /** The floor between frames, so a route slower than the period yields the thread rather than spinning. */
    private static final long MIN_FRAME_GAP_MS = 5;

    /** Where the phone's web app sits on the classpath. */
    private static final String WEB = "com/botmaker/core/pilot/web/";

    /** The open project's bot, as the host exposes it: start, stop, and what it reports while it runs. */
    private final Runs runs;
    /** What the open project's run shows, and what it draws over the picture. */
    private final RunViews views;
    /** The subscriptions taken on {@link #runs}, closed with the server so a rebound pilot is not fed twice. */
    private final List<AutoCloseable> subscriptions = new ArrayList<>();
    /**
     * The open project's stage: its views, the surface they resolve to ({@code :0} / {@code :N} / an emulator), its
     * picture, its at-most-one H.264 encode (see {@link #followVideo}) and the input replayed on it.
     */
    private final PilotStage main;
    /** The stages of the runs this core started beside the open bot, by run id, built while a phone is shown one. */
    private final Map<String, PilotStage> side = new ConcurrentHashMap<>();
    private final PilotControlService control;
    private final PairingStore pairing;
    private final ObjectMapper json = new ObjectMapper();
    /** The registry's live runs, which a phone lists and picks from. */
    private final PilotRuns listing;
    /** The bots of this PC, which a phone sets up and starts. */
    private final PilotBots bots;
    /** What reads and sets a bot, in the order the phones asked: each may build one, too long for a socket. */
    private final ExecutorService botJobs = Executors.newSingleThreadExecutor(
            Thread.ofVirtual().name("pilot-bots").factory());

    /**
     * Per-connection state: its outgoing {@link SendQueue}, and whether this client has armed Interact. Both are
     * per-client on purpose — one phone driving the game must not arm a second viewer, and one slow client must
     * not stall anyone else's messages.
     */
    private static final class Client {
        final SendQueue out;
        final AtomicBoolean interact = new AtomicBoolean(false);
        /** What the computer names this connection by, to disconnect it; no secret and no use to the phone. */
        final String id = UUID.randomUUID().toString().substring(0, 8);
        final String address;
        final long sinceMillis = System.currentTimeMillis();
        /** The last JPEG message queued for this client, so an unchanged picture is not sent again. */
        volatile byte[] lastFrame;
        /** The run this phone picked, or null for the default; it is only honoured while that run is listed. */
        volatile String selected;
        /** The stage this phone was last told it is shown ({@code null}: none), so a change is announced once. */
        volatile PilotStage stage;
        /** The run this phone was last told it is shown, or null. */
        volatile String shown;
        /** Whether this phone has its overview open, and so is sent a thumbnail of every listed run. */
        volatile boolean overview;
        /** Whether this phone shows another page than its live screen, and so is sent no picture. */
        volatile boolean away;
        /** Whether the phone has been told its first list and state, so the frame loop never races that first tell. */
        volatile boolean told;
        /** The connection, so a change of view can release what this phone holds. */
        volatile Session session;
        /** The parameter it has open in its own editor. */
        final PhonePicker picker;

        Client(SendQueue out, String address, PilotBots bots, Executor botJobs) {
            this.out = out;
            this.address = address;
            this.picker = new PhonePicker(bots, out, botJobs, id);
        }

        /** Whether this client said hello and named H.264 — false for every build that predates {@code hello}. */
        volatile boolean h264;
        /**
         * Whether this client has been given a decodable entry point and may therefore be sent inter-coded
         * pictures. Cleared whenever a packet is dropped for it: a decoder fed a picture whose reference is
         * missing does not recover on its own, so a dropped frame has to cost a resync to the next keyframe
         * rather than a stream that stays broken until the route changes.
         */
        final AtomicBoolean decoding = new AtomicBoolean(false);
    }

    /**
     * The first byte of an H.264 binary message. There is no such byte on a JPEG frame, and deliberately so:
     * the JPEG framing is already deployed on phones this host cannot update, so the new payload is the one
     * that carries a tag. A client only ever sees this after the {@code video} text message that announced the
     * stream, on the same ordered socket, so the tag is a check rather than the discriminator.
     */
    private static final byte BINARY_H264 = 2;

    /**
     * The same tag for an access unit a decoder can start on. It is a separate value rather than a second byte
     * because the client needs the fact anyway — WebCodecs' {@code EncodedVideoChunk} is constructed with
     * {@code type: "key" | "delta"} and has no way to work it out from the bytes — and the tag byte had 254
     * spare values.
     */
    private static final byte BINARY_H264_KEY = 3;

    /**
     * The close code for a socket whose token is wrong or was reset (policy violation), so a phone can tell "scan
     * again" from a link that dropped.
     */
    public static final int BAD_TOKEN = 1008;

    /** The reason sent with {@link #BAD_TOKEN} for a wrong or reset token; the relay bridge tells it from a disconnect. */
    public static final String BAD_TOKEN_REASON = "pairing token rejected";

    private static final String DISCONNECTED_REASON = "disconnected on the computer";

    /**
     * How many H.264 pictures may wait for one client. Dropping one costs a wait for the next keyframe, so a
     * link that stutters is given a quarter of a second before that.
     */
    private static final int H264_QUEUE = 6;

    /** How often each phone is sent a heartbeat; it gives up on the link after three that did not arrive. */
    private static final int PING_SECONDS = 5;

    private static final String COVERED_NOTICE =
            "Something covers the game on the computer and it could not be brought forward.";

    /** Connected, authorized clients. */
    private final Map<Session, Client> clients = new ConcurrentHashMap<>();

    /** How many trace lines a phone that connects mid-run is sent first. */
    static final int TRACE_BACKLOG = 200;
    /** The current run's last {@link #TRACE_BACKLOG} trace messages, oldest first; emptied when a run starts. */
    private final ArrayDeque<String> traceBacklog = new ArrayDeque<>();

    private Server server;
    private ServerConnector connector;
    private ScheduledExecutorService frameExec;
    /** Guards who is paired: a phone let in and a token revoked must not pass each other. */
    private final Object pairingLock = new Object();
    private volatile Runnable phonesChanged = () -> { };
    private volatile String token;
    private volatile RunState runState = RunState.STOPPED;
    /** Guards {@link #runState}'s changes; not {@code this}, which {@link #close} holds while ticks finish. */
    private final Object runStateLock = new Object();
    /** When the host was last asked whether the run is paused, by {@link System#nanoTime}. Frame thread only. */
    private long pauseCheckedAt = System.nanoTime();
    /** When the last heartbeat went, by {@link System#nanoTime}. Frame thread only. */
    private long pingedAt = System.nanoTime();
    /** Builds the stage of a run this core started beside the open bot, from the views that run has. */
    private final BiFunction<String, RunViews, PilotStage> sideStage;

    PilotServer(Runs runs, RunViews views, RunRoutes routes, TargetCapture capture, PilotControlService control,
                PairingStore pairing) {
        this(runs, views, routes, capture, control, pairing, PilotRuns.NONE);
    }

    PilotServer(Runs runs, RunViews views, RunRoutes routes, TargetCapture capture, PilotControlService control,
                PairingStore pairing, PilotRuns listing) {
        this(runs, views, routes, capture, control, pairing, listing, PilotBots.NONE);
    }

    PilotServer(Runs runs, RunViews views, RunRoutes routes, TargetCapture capture, PilotControlService control,
                PairingStore pairing, PilotRuns listing, PilotBots bots) {
        this(runs, views, routes, capture, control, pairing, listing, bots, (run, shown) -> PilotStage.side(run, shown,
                FRAME_FPS));
    }

    PilotServer(Runs runs, RunViews views, RunRoutes routes, TargetCapture capture, PilotControlService control,
                PairingStore pairing, PilotRuns listing, BiFunction<String, RunViews, PilotStage> sideStage) {
        this(runs, views, routes, capture, control, pairing, listing, PilotBots.NONE, sideStage);
    }

    PilotServer(Runs runs, RunViews views, RunRoutes routes, TargetCapture capture, PilotControlService control,
                PairingStore pairing, PilotRuns listing, PilotBots bots,
                BiFunction<String, RunViews, PilotStage> sideStage) {
        this.listing = listing == null ? PilotRuns.NONE : listing;
        this.bots = bots == null ? PilotBots.NONE : bots;
        this.runs = runs == null ? Runs.NONE : runs;
        this.views = views;
        this.main = new PilotStage(null, views, routes, capture, new PilotVideo(Preview.MAX_EDGE, FRAME_FPS));
        this.control = control;
        this.pairing = pairing;
        this.sideStage = sideStage;
    }

    /**
     * The pilot of an open project: {@code runs} its bot, {@code views} what its plugins show of a run, and the
     * background session the one held in this process for {@code resourcesRoot}.
     */
    public static PilotServer forProject(Runs runs, RunViews views, Path resourcesRoot, PilotRuns listing,
                                         PilotBots bots, PairingStore pairing) {
        return new PilotServer(runs, views, RunRoutes.of(resourcesRoot, views), TargetCapture.of(resourcesRoot),
                new PilotControlService(runs), pairing, listing, bots);
    }

    /**
     * Where the server is bound. The address a phone opens is the transport's: the same {@code http://host:port} for
     * a direct bind, a tunnel's public address otherwise.
     */
    public record Endpoint(String host, int port, String token) {}

    /**
     * What makes this server reachable when that is more than its own bind — a Funnel, a tunnel process — so it
     * is torn down with the server in {@link #close()}.
     */
    private volatile AutoCloseable front;
    // One server fronts exactly one way (Pilot builds a server per way), which is why the limits and the waker below are
    // per server and not per client.
    /** What the way in front sends: the full picture, or less over the relay. */
    private volatile PilotLimits limits = PilotLimits.FULL;
    /** The way in front of this server, which wakes sleeping phones; null until one is attached. */
    private volatile PilotTransport waker;
    /** The asks and waits the phones know already; a new one wakes. Under {@link #runsLock}. */
    private final PilotWakes wakes = new PilotWakes(System::nanoTime);

    /** Guards the one-time run subscriptions so a stop()+start() doesn't double-register handlers. */
    private boolean subscribed;

    /**
     * Starts the server bound to {@code host} (e.g. {@code 127.0.0.1}, a Tailscale IP, or {@code 0.0.0.0}).
     * Idempotent — returns the existing endpoint if already running.
     *
     * @throws IllegalStateException when no port could be bound on {@code host}
     */
    public synchronized Endpoint start(String host) {
        if (server != null) return new Endpoint(host, connector.getLocalPort(), token);

        // Reuse a kept token so the pairing URL is stable across restarts — a phone that paired
        // once reconnects without rescanning. Only mint (and keep) a fresh one the very first time.
        token = pairing.token();
        if (token == null || token.isBlank()) {
            token = newToken();
            pairing.token(token);
        }
        // Reuse the last bound port when it's free, so a direct address is stable across restarts as the token is.
        // Fall back to an OS-assigned ephemeral port if it's taken, then keep whatever we actually got.
        int desired = pairing.port();
        try {
            listen(host, desired); // desired 0 → OS-assigned ephemeral port
        } catch (Exception bindFailed) {
            try {
                listen(host, 0);
            } catch (Exception e) {
                throw new IllegalStateException("The Remote Pilot could not listen on " + host + ": " + e.getMessage(), e);
            }
        }
        pairing.port(connector.getLocalPort());

        // Subscribe once per instance — a stop()+start() (e.g. a tunnel-failure rebind) must not double-register
        // these handlers. The host's subscriptions are AutoCloseable, but this server outlives a rebind and
        // is closed once, so registering twice would deliver every frame twice.
        if (!subscribed) {
            subscribed = true;
            subscriptions.add(runs.onTelemetry(this::onTelemetryFrame));
            subscriptions.add(runs.onTrace(this::onTrace));
            subscriptions.add(runs.onStateChanged(running -> {
                if (running) {
                    clearTraceBacklog();
                    setRunState(RunState.RUNNING);
                } else {
                    control.onRunStopped();
                    setRunState(RunState.STOPPED);
                }
            }));
            // A run already going when the pilot opens announces nothing, so it is asked for.
            // Under the lock, so a run ending meanwhile writes its STOPPED after this and not before.
            synchronized (runStateLock) {
                if (runs.isRunning()) setRunState(control.isPaused() ? RunState.PAUSED : RunState.RUNNING);
            }
        }

        startFrameLoop();
        return new Endpoint(host, connector.getLocalPort(), token);
    }

    /** Builds and starts a server on {@code host:port}; keeps nothing when it cannot. */
    private void listen(String host, int port) throws Exception {
        Server built = new Server();
        ServerConnector bound = new ServerConnector(built);
        bound.setHost(host);
        bound.setPort(port);
        built.addConnector(bound);
        WebSocketUpgradeHandler sockets = WebSocketUpgradeHandler.from(built, container ->
                container.addMapping("/ws", (request, response, callback) -> {
                    var query = Request.extractQueryParameters(request, StandardCharsets.UTF_8);
                    return new Phone(query.getValue("token"), "1".equals(query.getValue("statusOnly")));
                }));
        ResourceHandler files = new ResourceHandler();
        files.setDirAllowed(false);
        // A build that carries no web app serves the socket alone.
        if (PilotServer.class.getClassLoader().getResource(WEB + "index.html") != null) {
            files.setBaseResource(ResourceFactory.of(files).newClassLoaderResource(WEB, false));
        }
        sockets.setHandler(files);
        built.setHandler(sockets);
        try {
            built.start();
        } catch (Exception e) {
            stop(built);
            throw e;
        }
        server = built;
        connector = bound;
    }

    private static void stop(Server running) {
        try {
            running.stop();
        } catch (Exception e) {
            Diag.error("[Pilot] the server did not stop cleanly: " + e.getMessage());
        }
    }

    /**
     * Records what fronts this already-started server — a transport that opened a tunnel or a Funnel onto it —
     * so {@link #close()} closes it with the server.
     *
     * @return false when the server was closed in the meantime: {@code front} is then closed at once, since
     *         nothing else would close it
     */
    public synchronized boolean attach(AutoCloseable front) {
        if (server == null) {
            closeFront(front);
            return false;
        }
        this.front = front;
        if (front instanceof PilotTransport way) fitTo(way);
        return true;
    }

    /**
     * Takes the limits of the way now fronting this server (a relay carries less than the full picture) and keeps the way
     * to wake phones through.
     */
    private void fitTo(PilotTransport way) {
        PilotLimits fitted = PilotLimits.of(way.kind());
        limits = fitted;
        waker = way;
        main.video.limit(fitted.videoEdge(), fitted.videoFps());
        side.values().forEach(stage -> stage.video.limit(fitted.videoEdge(), fitted.videoFps()));
    }

    /** What this server sends over the way that fronts it. */
    PilotLimits limits() {
        return limits;
    }

    /** A stage for run {@code id}, with the picture limits of the way in use. */
    private PilotStage sideStageOf(String id, RunViews shownViews) {
        PilotStage stage = sideStage.apply(id, shownViews);
        PilotLimits now = limits;
        if (stage != null) stage.video.limit(now.videoEdge(), now.videoFps());
        return stage;
    }

    /**
     * Wakes sleeping phones when {@code needed}, what a phone is shown now that needs its user, holds an ask or a wait
     * they do not know and no phone is connected: a phone with its app hidden has closed its socket, so any connected
     * client is watching. Under {@link #runsLock}.
     */
    private void wakeForNew(PilotWakes.NeedsUser needed) {
        PilotTransport way = waker;
        wakes.read(needed, way == null || !clients.isEmpty(), () -> {
            try {
                return way.wake();
            } catch (RuntimeException broken) {
                Diag.error("[Pilot] waking the phones failed: " + broken);
                return true;   // said once, not at every read
            }
        });
    }

    private static void closeFront(AutoCloseable front) {
        try {
            front.close();
        } catch (Exception e) {
            Diag.error("[Pilot] Couldn't close what made the Remote Pilot reachable: " + e.getMessage());
        }
    }

    /**
     * Stops the frame loop and waits for a tick already running: one left going could start an encoder or open
     * an emulator connection after they were closed, with nothing left to close it.
     */
    private void stopFrameLoop() {
        ScheduledExecutorService thumbs = thumbExec;
        thumbExec = null;
        if (thumbs != null) {
            // Awaited before any stage is closed: a grab still going would reopen what close() just let go.
            thumbs.shutdownNow();
            try {
                if (!thumbs.awaitTermination(5, TimeUnit.SECONDS)) {
                    Diag.error("[Pilot] the thumbnail thread did not stop within 5 s");
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        if (frameExec == null) return;
        frameExec.shutdownNow();
        try {
            if (!frameExec.awaitTermination(5, TimeUnit.SECONDS)) {
                Diag.error("[Pilot] the frame loop did not stop within 5 s");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        frameExec = null;
    }

    @Override
    public synchronized void close() {
        stopFrameLoop();
        // One already going is let end: a start cut off half way would leave its run unheld.
        botJobs.shutdown();
        main.close();
        side.values().forEach(PilotStage::close);
        side.clear();
        clients.values().forEach(client -> client.picker.left());
        clients.clear();
        for (AutoCloseable subscription : subscriptions) {
            try {
                subscription.close();
            } catch (Exception ignored) {
                // A host that cannot unsubscribe us has nothing left to deliver to either.
            }
        }
        subscriptions.clear();
        subscribed = false;
        if (server != null) {
            stop(server);
            server = null;
            connector = null;
        }
        if (front != null) {
            closeFront(front);
            front = null;
        }
    }

    public synchronized boolean isRunning() {
        return server != null;
    }

    private void drop(Session session) {
        Client was = clients.remove(session);
        releaseHeldBy(session);
        if (was == null) return;
        was.picker.left();
        phonesChanged.run();
    }

    /**
     * How long a status-only phone may stay at most: it is closed once its status went, and at the latest this long
     * after it opened, so it never keeps one of the PC's phone places.
     */
    static final Duration STATUS_ONLY_LIMIT = Duration.ofSeconds(4);

    /** The reason a status-only phone is closed with (1000). */
    static final String STATUS_ONLY_REASON = "status sent";

    /**
     * One phone's socket, with the token it asked with. Public because Jetty calls it. A {@code statusOnly} phone
     * (the account home's look at the runs) is sent the runs and their statuses once and closed: it is never one of
     * {@link #connected}, so it does not count as watching and never holds back a wake.
     */
    public final class Phone implements Session.Listener.AutoDemanding {

        private final String provided;
        private final boolean statusOnly;
        private volatile Session session;

        private Phone(String provided, boolean statusOnly) {
            this.provided = provided;
            this.statusOnly = statusOnly;
        }

        @Override
        public void onWebSocketOpen(Session opened) {
            session = opened;
            if (statusOnly) {
                synchronized (pairingLock) {
                    if (!authorized(provided)) {
                        opened.close(BAD_TOKEN, BAD_TOKEN_REASON, Callback.NOOP);
                        return;
                    }
                }
                sendStatusOnce(opened);
                return;
            }
            Client client = new Client(new SendQueue(linkTo(opened)), addressOf(opened), bots,
                    PilotServer.this::botJob);
            client.session = opened;
            synchronized (pairingLock) {
                if (!authorized(provided)) {
                    opened.close(BAD_TOKEN, BAD_TOKEN_REASON, Callback.NOOP);
                    return;
                }
                clients.put(opened, client);
            }
            phonesChanged.run();
            // Nothing is sent before the token passed: the relay bridge takes this first message as "paired".
            client.out.text(PilotMessages.inputJson(PilotInputService.Kind.wireNames()));
            // The runs, the run state to render at once, and the run's recent trace, so a phone that connects
            // mid-run opens on context, not blank.
            refreshRuns();
            tell(client);
            // Each run's status as every other phone holds it: later ones come as they change.
            synchronized (runsLock) {
                statusSent.values().forEach(client.out::text);
            }
            // The list is what tells a phone that this host sets up and starts bots.
            tellBots(client);
        }

        @Override
        public void onWebSocketText(String message) {
            Session open = session;
            Client client = open == null ? null : clients.get(open);
            if (client != null) handleCommand(client, open, message);
        }

        // A phone that vanishes mid-drag never sends its UP, so the release happens here instead. Only its
        // own: another client leaving, or one refused for a bad token, must not cut this one's drag.
        @Override
        public void onWebSocketClose(int status, String reason, Callback callback) {
            if (session != null) drop(session);
            callback.succeed();
        }

        @Override
        public void onWebSocketError(Throwable cause) {
            if (session != null) drop(session);
        }
    }

    /**
     * The runs and each run's status, one after the other, then a close (1000); closed by {@link #STATUS_ONLY_LIMIT}
     * whatever happens to the sends.
     */
    private void sendStatusOnce(Session opened) {
        CompletableFuture.delayedExecutor(STATUS_ONLY_LIMIT.toMillis(), TimeUnit.MILLISECONDS)
                .execute(() -> closeStatusOnly(opened));
        List<String> messages = new ArrayList<>();
        refreshRuns();
        synchronized (runsLock) {
            Snapshot now = snapshot;
            messages.add(PilotMessages.runsJson(null, now.live().stream()
                    .map(run -> new PilotMessages.Listed(run.id(), run.bot(), run.instance(),
                            now.stateOf(run.id()), run.startedMillis()))
                    .toList()));
            messages.addAll(statusSent.values());
        }
        sendInTurn(opened, messages, 0);
    }

    private void sendInTurn(Session to, List<String> messages, int next) {
        if (next >= messages.size() || !to.isOpen()) {
            closeStatusOnly(to);
            return;
        }
        to.sendText(messages.get(next), Callback.from(() -> sendInTurn(to, messages, next + 1),
                failure -> closeStatusOnly(to)));
    }

    private static void closeStatusOnly(Session session) {
        try {
            if (session.isOpen()) session.close(1000, STATUS_ONLY_REASON, Callback.NOOP);
        } catch (Exception ignored) {
            // Already gone.
        }
    }

    private static String addressOf(Session session) {
        return session.getRemoteSocketAddress() instanceof InetSocketAddress from ? from.getHostString() : "unknown";
    }

    private SendQueue.Link linkTo(Session session) {
        return new SendQueue.Link() {
            @Override
            public void text(String text, Callback done) {
                session.sendText(text, done);
            }

            @Override
            public void binary(ByteBuffer bytes, Callback done) {
                session.sendBinary(bytes, done);
            }

            @Override
            public void giveUp() {
                drop(session);
                try {
                    session.close();
                } catch (Exception ignored) {
                    // Already gone.
                }
            }
        };
    }

    // --- Auth ---

    private boolean authorized(String provided) {
        if (token == null || provided == null) return false;
        // Constant-time compare: behind a tunnel this handshake is on the public internet, so avoid leaking the
        // token length/prefix through String.equals's early-out timing.
        return MessageDigest.isEqual(token.getBytes(StandardCharsets.UTF_8),
                provided.getBytes(StandardCharsets.UTF_8));
    }

    private static String newToken() {
        byte[] b = new byte[24]; // 192 bits — the sole guard once a tunnel exposes this publicly.
        new SecureRandom().nextBytes(b);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    /**
     * Revokes the current pairing token: generates + keeps a fresh one so previously-paired phones can no
     * longer authorize (they must rescan), and disconnects every phone connected now. A revoke that left an
     * open socket connected would leave exactly the phone it was pressed against still watching and driving
     * the bot. Returns the new token.
     */
    public synchronized String resetToken() {
        synchronized (pairingLock) {
            token = newToken();
            pairing.token(token);
            for (Session session : clients.keySet()) {
                Client revoked = clients.remove(session);
                if (revoked != null) revoked.picker.done();
                try {
                    session.close(BAD_TOKEN, BAD_TOKEN_REASON, Callback.NOOP);
                } catch (Exception ignored) {
                    // Already gone; removing it was the part that mattered.
                }
            }
        }
        main.input.releaseHeld();
        side.values().forEach(stage -> stage.input.releaseHeld());
        phonesChanged.run();
        return token;
    }

    /** Lets go of what {@code session} holds, on whichever stage it was driving. */
    private void releaseHeldBy(Session session) {
        main.input.releaseHeldBy(session);
        side.values().forEach(stage -> stage.input.releaseHeldBy(session));
    }

    /** The token a phone pairs with now; null before the first start. */
    String token() {
        return token;
    }

    // --- Connected phones ---

    /**
     * One connected phone.
     *
     * @param id          what {@link #disconnect} takes
     * @param address     where its connection comes from; this computer's own, behind a tunnel
     * @param sinceMillis when it connected, in epoch milliseconds
     * @param interact    whether it armed Interact, so its gestures reach the game
     */
    public record Connected(String id, String address, long sinceMillis, boolean interact) {}

    /** The phones connected now, the longest first. */
    public List<Connected> connected() {
        return clients.values().stream()
                .map(c -> new Connected(c.id, c.address, c.sinceMillis, c.interact.get()))
                .sorted(Comparator.comparingLong(Connected::sinceMillis).thenComparing(Connected::id))
                .toList();
    }

    /**
     * Closes the connection of the phone {@code id} of {@link #connected}, with the code that makes a phone stop
     * retrying. Its token still stands: it may pair again, and only {@link #resetToken} keeps it out.
     */
    public void disconnect(String id) {
        for (Map.Entry<Session, Client> phone : clients.entrySet()) {
            if (!phone.getValue().id.equals(id)) continue;
            Session session = phone.getKey();
            drop(session);
            try {
                session.close(BAD_TOKEN, DISCONNECTED_REASON, Callback.NOOP);
            } catch (Exception ignored) {
                // Already gone; dropping it was the part that mattered.
            }
        }
    }

    /**
     * What to run when a phone connects, leaves or changes. Set before {@link #start}; it runs on the connection's
     * own thread, so it must not wait for anything this server does.
     */
    void onPhonesChanged(Runnable heard) {
        phonesChanged = heard;
    }

    // --- Inbound control commands ---

    private void handleCommand(Client client, Session session, String message) {
        JsonNode node;
        try {
            node = json.readTree(message);
        } catch (Exception e) {
            return;
        }
        PilotCommand cmd = PilotCommand.from(node.path("cmd").asText(null)).orElse(null);
        if (cmd == null) return;   // an older or newer phone build; ignore, never drop the connection
        String named = node.hasNonNull("run") ? node.path("run").asText() : null;
        if (cmd == PilotCommand.SELECT) {
            select(client, session, named);
            return;
        }
        if (cmd == PilotCommand.OVERVIEW) {
            client.overview = node.path("on").asBoolean(false);
            return;
        }
        if (cmd == PilotCommand.WATCH) {
            // Either way what it holds is stale once it looks again: the next picture is sent whole.
            client.decoding.set(false);
            client.lastFrame = null;
            client.away = !node.path("on").asBoolean(true);
            return;
        }
        if (cmd == PilotCommand.ANSWER) {
            answer(client, node);
            return;
        }
        if (cmd == PilotCommand.BOTS) {
            tellBots(client);
            return;
        }
        if (cmd == PilotCommand.PARAMS || cmd == PilotCommand.SET || cmd == PilotCommand.START_BOT) {
            onBot(client, cmd, node);
            return;
        }
        if (PICKERS.contains(cmd)) {
            client.picker.command(cmd, node);
            return;
        }
        String other = otherRunOf(client, cmd, named);
        if (other != null) {
            controlOther(client, cmd, other);
            return;
        }
        // Disarming takes control away, so it is never refused: the phone disarms on its own when the run it is
        // shown changes, whether or not the new one can be controlled.
        boolean disarm = cmd == PilotCommand.INTERACT && !node.path("on").asBoolean(false);
        if (cmd != PilotCommand.HELLO && !disarm && !mayControl(client, cmd, named)) {
            notice(client, NO_VIEW_NOTICE);
            return;
        }
        switch (cmd) {
            case START -> runs.start();
            case STOP -> runs.stop();
            case PAUSE -> { control.pause().ifPresent(why -> notice(client, why)); refreshPausedState(); }
            case RESUME -> { control.resume().ifPresent(why -> notice(client, why)); refreshPausedState(); }
            case INTERACT -> {
                boolean on = node.path("on").asBoolean(false);
                boolean was = client.interact.getAndSet(on);
                if (!on) releaseHeldBy(session);
                if (was != on) phonesChanged.run();
            }
            case INPUT -> handleInput(client, session, node);
            case HELLO -> handleHello(client, node);
            case SELECT, OVERVIEW, WATCH, ANSWER, BOTS, PARAMS, SET, START_BOT, OPEN_PICKER, FINGER, TYPED, PICKER_BACK,
                 SEEN_PICTURE, CLOSE_PICKER -> { }   // answered above
        }
    }

    /** What a phone says of the parameter it has open in its own editor. */
    private static final Set<PilotCommand> PICKERS = EnumSet.of(PilotCommand.OPEN_PICKER, PilotCommand.FINGER,
            PilotCommand.TYPED, PilotCommand.PICKER_BACK, PilotCommand.SEEN_PICTURE, PilotCommand.CLOSE_PICKER);

    /** Tells {@code client} the bots of this PC; nothing when this host offers none. */
    private void tellBots(Client client) {
        if (bots == PilotBots.NONE) return;
        botJob(() -> client.out.text(PilotMessages.botsJson(bots.bots())));
    }

    /** Reads, sets or starts a bot for {@code client}, which alone is told how it went. */
    private void onBot(Client client, PilotCommand cmd, JsonNode node) {
        String bot = node.path("bot").asText("");
        String param = node.path("param").asText("");
        Optional<String> value = node.hasNonNull("value") ? Optional.of(node.path("value").asText())
                : Optional.empty();
        Runnable job = () -> {
            String told;
            try {
                told = switch (cmd) {
                    case SET -> PilotMessages.paramsJson(bot, bots.set(bot, param, value));
                    case START_BOT -> {
                        String run = bots.start(bot);
                        refreshRuns();   // the phone picks the run by its id, so its list holds it first
                        yield PilotMessages.startedJson(bot, run);
                    }
                    default -> PilotMessages.paramsJson(bot, bots.params(bot));
                };
            } catch (RuntimeException e) {
                String why = PilotBots.why(e);
                told = cmd == PilotCommand.START_BOT ? PilotMessages.startRefusedJson(bot, why)
                        : PilotMessages.paramsRefusedJson(bot, why);
            }
            client.out.text(told);
        };
        // A start waits for the values set before it, then goes on a thread of its own: its compile may take minutes,
        // and another phone's list must not wait behind it.
        botJob(cmd == PilotCommand.START_BOT ? () -> Thread.ofVirtual().name("pilot-start-bot").start(job) : job);
    }

    private void botJob(Runnable job) {
        try {
            botJobs.execute(job);
        } catch (RejectedExecutionException closed) {
            // The server closed, and its phones with it.
        }
    }

    /**
     * The listed run a stop, pause or resume is for when the pilot holds no view of it, else {@code null}: the run the
     * phone is shown (the command may name it, never another).
     */
    private String otherRunOf(Client client, PilotCommand cmd, String named) {
        if (cmd != PilotCommand.STOP && cmd != PilotCommand.PAUSE && cmd != PilotCommand.RESUME) return null;
        Snapshot now = snapshot;
        String shown = effective(client, now);
        if (shown == null || sees(shown, now) || !listed(now, shown)) return null;
        return named == null || named.equals(shown) ? shown : null;
    }

    private void controlOther(Client client, PilotCommand cmd, String id) {
        Optional<String> why = switch (cmd) {
            case STOP -> listing.stop(id);
            case PAUSE -> listing.pause(id);
            default -> listing.resume(id);
        };
        why.ifPresent(text -> notice(client, text));
        refreshRuns();
    }

    private static final String NO_VIEW_NOTICE ="There is no view of this run on the computer yet, so it cannot "
            + "be controlled from here.";

    private static final String GONE_NOTICE = "That run is not running any more.";

    /**
     * Whether a command may act: only on the run the pilot holds a view for, named by the command's {@code run} or,
     * when it names none (the released app), the one this phone is shown. Starting a run names none and starts the
     * open project's bot, so it is also allowed while that bot is not among the runs.
     */
    private boolean mayControl(Client client, PilotCommand cmd, String named) {
        Snapshot now = snapshot;
        if (cmd == PilotCommand.START && named == null && now.viewed() == null) return true;
        String shown = effective(client, now);
        if (named != null && !named.equals(shown)) return false;   // a command names the run the phone is shown
        // Arming Interact and a gesture act on whichever stage the phone is shown, a side run's included.
        if (cmd == PilotCommand.INTERACT || cmd == PilotCommand.INPUT) return stageOf(client, now, true) != null;
        return sees(shown, now);
    }

    /**
     * This phone picks, for itself, which run it is shown ({@code null}: the default). A run not listed is refused,
     * and the phone is told the list again, since a pick of a run that just ended means its list is stale.
     */
    private void select(Client client, Session session, String wanted) {
        String pick = wanted == null || wanted.isBlank() ? null : wanted;
        if (pick != null && !listed(snapshot, pick)) {
            refreshRuns();
            if (!listed(snapshot, pick)) {
                notice(client, GONE_NOTICE);
                tell(client);
                return;
            }
        }
        synchronized (runsLock) {
            client.selected = pick;
            tell(client);
        }
    }

    private static void notice(Client client, String text) {
        client.out.text(PilotMessages.noticeJson(text));
    }

    /**
     * The client naming what it can decode. Only {@code h264} means anything today, and saying nothing means
     * JPEG — so an older phone, or one whose WebView has no {@code VideoDecoder}, needs no special case
     * anywhere: it simply never appears in the set of clients the video path sends to.
     *
     * <p>A client may say hello again at any time, and the pilot client does exactly that when configuring its
     * decoder throws — a hardware decoder can refuse a stream it advertised support for, and the only honest
     * recovery is to stop being an H.264 client. Re-sending hello with an empty {@code accept} is that.
     */
    private void handleHello(Client client, JsonNode node) {
        boolean wantsH264 = false;
        for (JsonNode codec : node.path("accept")) {
            wantsH264 |= "h264".equals(codec.asText(null));
        }
        client.h264 = wantsH264;
        client.decoding.set(false);
        client.lastFrame = null; // a phone that gave up on its decoder needs the picture again, changed or not
        if (!wantsH264) {
            return;
        }
        // A client that joins a running stream is told about it now rather than at the next route change,
        // which on a stable session would be never.
        PilotStage shown = client.stage;
        if (shown != null && shown.video.live()) {
            sendVideoStart(client, shown);
        }
    }

    /**
     * One manual Interact gesture. Dropped silently unless this connection armed Interact and we have a
     * frame surface to bound it by — an unarmed client's pointer events must never reach the desktop.
     */
    private void handleInput(Client client, Session session, JsonNode node) {
        if (!client.interact.get()) return;
        PilotInputService.Kind kind;
        String named = node.path("kind").asText("");
        try {
            kind = PilotInputService.Kind.valueOf(named.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException unknownKind) {
            // A newer phone's gesture: ignored, never a dropped connection, and said once in the log.
            Diag.warn("Pilot", "Ignoring input of unknown kind \"" + named + "\"");
            return;
        }
        PilotStage stage = client.stage;   // the stage the phone was shown the frame it touches by
        if (stage == null) return;
        PilotInputService input = stage.input;
        PilotStage.Pushed seen = stage.pushed;
        if (kind == PilotInputService.Kind.KEY || kind == PilotInputService.Kind.TEXT) {
            PilotInputService.Typed typed = input.type(seen.route(), kind, node.path("key").asText(""),
                    node.path("text").asText(""), seen.window(), seen.bounds());
            if (typed != PilotInputService.Typed.SENT) notice(client, typed.notice());
            return;
        }
        boolean landsOnThePointer = kind == PilotInputService.Kind.TAP || kind == PilotInputService.Kind.DOWN
                || kind == PilotInputService.Kind.SCROLL;
        if (landsOnThePointer && !input.bringForward(seen.route(), seen.window(), seen.bounds())) {
            if (kind == PilotInputService.Kind.DOWN) input.cancelGesture(session);
            notice(client, COVERED_NOTICE);
            return;
        }
        input.apply(session, seen.route(), kind, node.path("x").asInt(), node.path("y").asInt(),
                node.path("button").asInt(1), node.path("amount").asInt(0), seen.bounds());
    }

    /**
     * Brings the run-state in line with whether the run is paused, here or in the host (only meaningful while a
     * run is active).
     */
    private void refreshPausedState() {
        synchronized (runStateLock) {
            if (runState == RunState.STOPPED) return;
            RunState now = control.isPaused() ? RunState.PAUSED : RunState.RUNNING;
            if (now != runState) setRunState(now);
        }
    }

    /** The host announces no pause, so it is asked about once a second while somebody watches. */
    private void followHostPause() {
        // By the clock, not by ticks, as the heartbeat is: a slow grab stretches a tick far past a frame's length.
        long now = System.nanoTime();
        if (clients.isEmpty() || now - pauseCheckedAt < TimeUnit.SECONDS.toNanos(1)) return;
        pauseCheckedAt = now;
        refreshPausedState();
    }

    private void heartbeat() {
        // By the clock, not by ticks: a slow grab stretches a tick far past a frame's length.
        long now = System.nanoTime();
        if (clients.isEmpty() || now - pingedAt < TimeUnit.SECONDS.toNanos(PING_SECONDS)) return;
        pingedAt = now;
        broadcastText(PilotMessages.pingJson());
    }

    // --- Telemetry + state fan-out (text messages) ---

    /**
     * One telemetry frame as the host delivered it — the bytes the bot wrote. Only the run's views can read it; one
     * that draws nothing, or that none can read, is dropped.
     */
    private void onTelemetryFrame(byte[] frame) {
        if (frame == null || frame.length == 0 || viewers(main).isEmpty()) return;
        views.overlay(frame).ifPresent(message -> broadcastToViewers(main, message));
    }

    /**
     * One line of the run's trace, as the host read it, sent to every phone for its log drawer and kept for the
     * next phone to connect (docs/refactor/40-run-trace.md).
     */
    private void onTrace(TraceLine line) {
        if (line == null) return;
        String message = PilotMessages.traceJson(line, snapshot.viewed());
        synchronized (traceBacklog) {
            traceBacklog.addLast(message);
            if (traceBacklog.size() > TRACE_BACKLOG) traceBacklog.removeFirst();
        }
        broadcastToViewers(main, message);
    }

    /** What a phone connecting now is sent after the run state, oldest first. */
    List<String> traceBacklog() {
        synchronized (traceBacklog) {
            return List.copyOf(traceBacklog);
        }
    }

    private void clearTraceBacklog() {
        synchronized (traceBacklog) {
            traceBacklog.clear();
        }
    }

    private void setRunState(RunState state) {
        synchronized (runStateLock) {
            runState = state;
            broadcastState();
        }
        refreshRuns(); // a run that started or ended changes which run the open project holds
    }

    /** Each phone is sent the state of the run it is shown. */
    private void broadcastState() {
        for (Client client : clients.values()) client.out.text(stateJson(client));
    }

    /** Each phone is sent the state of the stage it is shown ({@code stage}'s phones only). */
    private void broadcastState(PilotStage stage) {
        for (Client client : viewers(stage)) client.out.text(stateJson(client));
    }

    private String stateJson(Client client) {
        Snapshot now = snapshot;
        String shown = effective(client, now);
        PilotStage stage = stageOf(client, now, false);
        if (stage == main) {
            return PilotMessages.stateJson(runState, main.input.supportsBackgroundInput(main.pushed.route()),
                    main.emptyReason, now.viewed());
        }
        RunState other = shown != null && now.paused().contains(shown) ? RunState.PAUSED : RunState.RUNNING;
        if (stage == null) return PilotMessages.stateJson(other, false, NO_VIEW_REASON, shown);
        return PilotMessages.stateJson(other, stage.input.supportsBackgroundInput(stage.pushed.route()),
                stage.emptyReason, shown);
    }

    // --- The runs a phone lists and picks from ---

    private static final String NO_VIEW_REASON = "no view of this run yet";

    /** The live runs and the one the pilot holds a view for, as of the last {@link #refreshRuns}. */
    private record Snapshot(List<PilotRuns.Listed> live, String viewed, String viewedState, Set<String> paused) {

        /** What a listed run is doing: the viewed run's state, else paused when the list paused it, else running. */
        String stateOf(String id) {
            if (id.equals(viewed)) return viewedState;
            return paused.contains(id) ? RunState.PAUSED.id() : RunState.RUNNING.id();
        }
    }

    private volatile Snapshot snapshot = new Snapshot(List.of(), null, RunState.STOPPED.id(), Set.of());
    private final Object runsLock = new Object();
    /** When the registry was last read, by {@link System#nanoTime}. Frame thread only. */
    private long runsReadAt = System.nanoTime();
    private static final int RUNS_SECONDS = 1;
    /** Builds each run's {@code status} message. Under {@link #runsLock}. */
    private final PilotStatuses statusMaker = new PilotStatuses();
    /** Each run's last {@code status} message every phone was sent, by run id. Under {@link #runsLock}. */
    private Map<String, String> statusSent = Map.of();
    /** An answer longer than this is not a phone's typing. */
    private static final int ANSWER_MAX = 500;

    private static boolean listed(Snapshot in, String id) {
        return in.live().stream().anyMatch(run -> run.id().equals(id));
    }

    /**
     * The run {@code client} is shown: its pick while that run is listed, else the run the open project holds, else
     * none (the open project's idle views, as the released app has always seen them).
     */
    private static String effective(Client client, Snapshot in) {
        String picked = client.selected;
        if (picked != null && listed(in, picked)) return picked;
        return in.viewed() != null && listed(in, in.viewed()) ? in.viewed() : null;
    }

    /** Whether the run {@code shown} is the one the pilot holds a view for ({@code null}: the idle views). */
    private static boolean sees(String shown, Snapshot in) {
        return shown == null ? in.viewed() == null : shown.equals(in.viewed());
    }

    /** The phones shown {@code stage}: they are sent its picture, and the main stage's trace and overlay. */
    private List<Client> viewers(PilotStage stage) {
        Snapshot now = snapshot;
        return clients.values().stream().filter(c -> stageOf(c, now, false) == stage).toList();
    }

    /** The {@link #viewers} whose live screen is on: the ones a picture is grabbed, encoded and sent for. */
    private List<Client> watchers(PilotStage stage) {
        return viewers(stage).stream().filter(c -> !c.away).toList();
    }

    /**
     * The stage {@code client} is shown: the main one for the run the pilot holds a view for (or its idle views), else
     * the stage of a run this core started beside it, built when {@code create} and the run has views; {@code null}
     * for a run with none (a run of another process).
     */
    private PilotStage stageOf(Client client, Snapshot in, boolean create) {
        String shown = effective(client, in);
        if (sees(shown, in)) return main;
        if (shown == null) return null;
        if (!create) return side.get(shown);
        return side.computeIfAbsent(shown, id -> listing.viewsOf(id).map(shownViews -> sideStageOf(id, shownViews))
                .orElse(null));
    }

    /**
     * Keeps the stages in step with the runs: one whose run ended or has no phone left is closed, and a phone whose
     * stage came to be (a side run's views are built just after its process) or went is told.
     */
    private void followStages() {
        side.values().removeIf(stage -> {
            boolean gone = listing.viewsOf(stage.run).filter(shownViews -> shownViews == stage.views).isEmpty()
                    || viewers(stage).isEmpty() && !overviewOpen();
            gone &= !stage.thumbing.get();   // a thumbnail's grab in flight: closed the next tick
            if (gone) stage.close();
            return gone;
        });
        Snapshot now = snapshot;
        for (Client client : clients.values()) {
            if (client.told && stageOf(client, now, true) != client.stage) tell(client);
        }
    }

    /** Reads the registry once a second while the loop runs; it is files and a liveness check each time. */
    private void followRuns() {
        long now = System.nanoTime();
        // With no phone connected the registry is still read when the way can wake one: a question or a wait wakes it.
        PilotTransport way = waker;
        boolean wakes = way != null && way.kind() == TransportKind.RELAY;
        if (clients.isEmpty() && !wakes || now - runsReadAt < TimeUnit.SECONDS.toNanos(RUNS_SECONDS)) return;
        runsReadAt = now;
        refreshRuns();
    }

    /** Reads the registry, and tells every phone whose list or shown run changed. */
    private void refreshRuns() {
        synchronized (runsLock) {
            List<PilotRuns.Listed> live = List.copyOf(listing.live());
            String viewed = listing.viewed().filter(id -> live.stream().anyMatch(run -> run.id().equals(id)))
                    .orElse(null);
            Snapshot read = new Snapshot(live, viewed, runState.id(), Set.copyOf(listing.paused()));
            if (!read.equals(snapshot)) {
                snapshot = read;
                clients.values().forEach(this::tell);
            }
            refreshStatuses();
        }
    }

    /**
     * Tells every phone each run's status that changed since the last time, and takes back the status of a run that
     * ended or told none any more; read from what {@link #refreshRuns} last read of the registry.
     */
    private void refreshStatuses() {
        synchronized (runsLock) {
            Snapshot now = snapshot;
            Map<String, String> made;
            try {
                made = statusMaker.messages(now.live(), now.viewed(), listing.statuses(), listing.pictures(),
                        listing.asks());
            } catch (RuntimeException broken) {
                Diag.error("[Pilot] run statuses failed: " + broken);
                return;
            }
            made.forEach((run, message) -> {
                if (!message.equals(statusSent.get(run))) broadcastText(message);
            });
            for (String gone : statusSent.keySet()) {
                if (!made.containsKey(gone)) broadcastText(PilotMessages.statusJson(gone, List.of(), null));
            }
            statusSent = made;
            wakeForNew(statusMaker.needsUser());
        }
    }

    /** {@code client} answers ask {@code id}: taken once, whichever client answers first. */
    private void answer(Client client, JsonNode node) {
        JsonNode id = node.path("ask");
        if (!id.canConvertToLong()) return;
        String value = node.path("value").asText("");
        if (value.length() > ANSWER_MAX) value = value.substring(0, ANSWER_MAX);
        Optional<String> why;
        try {
            why = listing.answer(id.asLong(), value);
        } catch (RuntimeException broken) {
            why = Optional.of("The answer could not be sent.");
        }
        why.ifPresent(text -> notice(client, text));
        refreshStatuses();
    }

    /**
     * Tells {@code client} the list, the run it is shown and that run's state; and, when it has just come to be shown
     * the open project's run, its trace so far and the stream; when it has just left it, that the stream ended.
     */
    private void tell(Client client) {
        synchronized (runsLock) {
            Snapshot now = snapshot;
            String shown = effective(client, now);
            PilotStage stage = stageOf(client, now, true);
            PilotStage was = client.stage;
            client.stage = stage;
            // Another run on the same stage: its first picture is sent even if it looks like the last one.
            if (!Objects.equals(shown, client.shown)) client.lastFrame = null;
            client.shown = shown;
            client.told = true;
            client.out.text(PilotMessages.runsJson(shown, now.live().stream()
                    .map(run -> new PilotMessages.Listed(run.id(), run.bot(), run.instance(),
                            now.stateOf(run.id()), run.startedMillis()))
                    .toList()));
            client.out.text(stateJson(client));
            if (stage == was) return;
            client.lastFrame = null;
            client.decoding.set(false);
            if (was != null) {
                // Leaving a run: Interact is disarmed and what the phone holds is let go, so nothing it armed
                // drives the next run it is shown.
                Session session = client.session;
                if (client.interact.getAndSet(false) && session != null) {
                    releaseHeldBy(session);
                    phonesChanged.run();
                }
                if (client.h264 && was.video.live()) {
                    client.out.text(PilotMessages.videoStoppedJson(was == main ? now.viewed() : was.run));
                }
            }
            if (stage != null) {
                if (stage == main) for (String line : traceBacklog()) client.out.text(line);
                if (client.h264 && stage.video.live()) sendVideoStart(client, stage);
            }
        }
    }

    /**
     * How many consecutive frameless ticks are worth mentioning. A grab that misses once is normal — an
     * emulator between screens, a window mid-swap — and saying so would flicker a warning on every route. Two
     * seconds of nothing at {@link #FRAME_FPS} is not a hiccup.
     */
    private static final int EMPTY_FRAMES_BEFORE_SAYING_SO = FRAME_FPS * 2;

    /**
     * A tick produced no frame. Count it, and once the run is long enough to mean something, tell the client
     * <em>why</em> instead of leaving it staring at a canvas that simply stopped updating.
     *
     * <p>The reason is derived from the route, because that is what determines the answer: a session route with
     * nothing on its {@code :N} root is the Wayland-only case ({@code RunRoutes} rung 1 and
     * {@link DesktopSession#x11Capturable()}); an emulator route is a device that stopped answering ADB. Said once,
     * and again only when the sentence changes during the same outage.
     */
    private void reportEmpty(PilotStage stage, RunRoute route) {
        if (++stage.emptyFrames < EMPTY_FRAMES_BEFORE_SAYING_SO) return;
        String why = switch (route) {
            case RunRoute.Missing(String missing) -> missing;
            case RunRoute.Session ignored ->
                    "The background session is not showing any pixels on its X display. A Wayland-only app "
                            + "(such as Waydroid) renders where an X11 grab cannot see it.";
            case RunRoute.Emulator ignored ->
                    "The emulator stopped answering over ADB — check that the instance is still running.";
            case RunRoute.Screen(var shown) -> TargetCapture.whyNothing(shown);
        };
        if (why.equals(stage.emptyReason)) return;
        stage.emptyReason = why;
        // Forget what was last logged, so the frames coming back is a line too and not just their stopping.
        stage.loggedSurface = null;
        Diag.log("[Pilot] no frame for " + stage.emptyFrames + " ticks on " + route);
        // A phone may blank its picture on the reason, so the frame that comes back is sent even if unchanged.
        viewers(stage).forEach(c -> c.lastFrame = null);
        broadcastState(stage);
    }

    /**
     * A tick on {@code asked} produced no frame. On the user's own screen, and on a change of route (another emulator
     * included), the last frame's rect is no longer what a tap would land on, so it is dropped: gestures are refused
     * until a frame arrives. The same session or emulator that merely missed a grab keeps it, since its rect is its
     * own.
     */
    private void forgetSurface(PilotStage stage, RunRoute asked) {
        PilotStage.Pushed last = stage.pushed;
        if (last.bounds() == null) return;
        if (!(last.route() instanceof RunRoute.Screen) && last.route().equals(asked)) return;
        stage.pushed = last.withoutFrame();
        stage.input.releaseHeld();
    }

    /**
     * Say what is being streamed, and from where, <b>whenever that changes</b>.
     *
     * <p>This exists because its absence was expensive. "The pilot is black" was indistinguishable from the
     * outside between a route that had been demoted, a grab that returned nothing, and a grab that returned a
     * frame of a display nothing was painting — and the answer turned out to be the third, which no log line
     * anywhere would have shown. One line per change costs nothing on a stable session and names the surface
     * the next report is about.
     */
    private void logSurface(PilotStage stage, RunRoute route, int sx, int sy, int sw, int sh) {
        String line = switch (route) {
            case RunRoute.Session ignored -> "session";
            case RunRoute.Emulator ignored -> "emulator";
            case RunRoute.Screen ignored -> "screen";
            case RunRoute.Missing ignored -> "nothing";
        } + " " + sw + "x" + sh + "+" + sx + "+" + sy;
        if (line.equals(stage.loggedSurface)) return;
        stage.loggedSurface = line;
        Diag.log("[Pilot] streaming " + (stage.run == null ? "" : "run " + stage.run + ": ") + line);
    }

    /** A frame arrived — by either path. Retract the warning, or the client explains a problem it no longer has. */
    private void clearEmptyReport(PilotStage stage) {
        stage.emptyFrames = 0;
        if (stage.emptyReason != null) {
            stage.emptyReason = null;
            broadcastState(stage);
        }
    }

    private void broadcastText(String text) {
        for (Client client : clients.values()) client.out.text(text);
    }

    private void broadcastToViewers(PilotStage stage, String text) {
        for (Client client : viewers(stage)) client.out.text(text);
    }

    // --- H.264 (the fast path, when both ends can take it) ---

    /**
     * Brings the H.264 encode in line with {@code asked} and reports whether it now carries <em>every</em>
     * client — in which case this tick has no JPEG to grab at all, which is the saving that makes the video
     * path worth having on the computer's side as well as the phone's.
     *
     * <p>Video is only ever offered on a {@link RunRoute.Session}: it grabs an X display directly, so the
     * emulator route (pixels that arrive over ADB, never on a display) and the {@code :0} route (the user's own
     * screen, which this must not hand a GPU encoder) have nothing for it to read. Both keep the JPEG path,
     * which is what they had.
     */
    private boolean followVideo(PilotStage stage, RunRoute asked) {
        DesktopSession wanted = asked instanceof RunRoute.Session(DesktopSession s) && anyClientWantsVideo(stage)
                ? s : null;
        boolean live = stage.video.follow(wanted, packet -> onVideoPacket(stage, packet));
        if (live != stage.videoAnnounced) {
            stage.videoAnnounced = live;
            announceVideo(stage, live);
        }
        if (!live) return false;

        // The video is the frame source now, so it owes the same two facts the JPEG path publishes: an Interact
        // gesture is clamped to the surface the client was shown and replayed on the route that produced it.
        Rectangle surface = stage.video.rect();
        stage.pushed = new PilotStage.Pushed(asked, null,
                new PilotInputService.Bounds(surface.x, surface.y, surface.width, surface.height));
        clearEmptyReport(stage);
        logSurface(stage, asked, surface.x, surface.y, surface.width, surface.height);
        return watchers(stage).stream().allMatch(c -> c.h264);
    }

    private boolean anyClientWantsVideo(PilotStage stage) {
        return watchers(stage).stream().anyMatch(c -> c.h264);
    }

    /** The run id a stage's messages carry: the open project's viewed run for the main stage, else its own. */
    private String runIdOf(PilotStage stage) {
        return stage == main ? snapshot.viewed() : stage.run;
    }

    /** Tells the H.264 clients of {@code stage} that a stream started (with its codec and rect) or ended. */
    private void announceVideo(PilotStage stage, boolean started) {
        for (Client client : viewers(stage)) {
            if (!client.h264) continue;
            client.decoding.set(false);
            client.lastFrame = null;
            if (started) {
                sendVideoStart(client, stage);
            } else {
                client.out.text(PilotMessages.videoStoppedJson(runIdOf(stage)));
            }
        }
    }

    private void sendVideoStart(Client client, PilotStage stage) {
        Rectangle r = stage.video.rect();
        client.out.text(PilotMessages.videoJson(stage.video.codec(), r.x, r.y, r.width, r.height, runIdOf(stage)));
    }

    /**
     * One encoded picture, on the encoder's reader thread. Queued for each H.264 client that has an entry point,
     * up to {@link #H264_QUEUE} pictures behind — and past that a dropped picture puts that client back to
     * waiting for a keyframe, because a decoder handed a picture whose reference never arrived produces garbage
     * indefinitely rather than one bad frame.
     */
    private void onVideoPacket(PilotStage stage, VideoPacket packet) {
        List<Client> viewing = watchers(stage);
        if (viewing.isEmpty()) return;
        byte[] payload = new byte[1 + packet.annexB().length];
        payload[0] = packet.keyframe() ? BINARY_H264_KEY : BINARY_H264;
        System.arraycopy(packet.annexB(), 0, payload, 1, packet.annexB().length);

        for (Client client : viewing) {
            if (!client.h264) continue;
            // A client that has not been given a decodable entry point yet waits for the next keyframe; the
            // encoder's GOP is what bounds that wait.
            if (!client.decoding.get() && !packet.keyframe()) continue;
            client.decoding.set(client.out.frame(payload, H264_QUEUE, () -> client.stage == stage));
        }
    }

    // --- Frame loop (binary messages, per-client backpressure) ---

    private void startFrameLoop() {
        frameExec = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "pilot-frame");
            t.setDaemon(true);
            return t;
        });
        frameExec.schedule(this::tick, 300, TimeUnit.MILLISECONDS);
        thumbExec = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "pilot-thumbs");
            t.setDaemon(true);
            return t;
        });
        // Fixed delay, never a fixed rate: a round that runs long is followed by one a second after it ends, so
        // thumbnails are skipped when late rather than queued behind each other.
        thumbExec.scheduleWithFixedDelay(this::thumbs, THUMB_SECONDS, THUMB_SECONDS, TimeUnit.SECONDS);
    }

    private static final int THUMB_SECONDS = 1;
    /** How wide a thumbnail is, and how hard it is compressed: a tile is a glance, not a picture to read. */
    private static final int THUMB_EDGE = 160;
    private static final float THUMB_QUALITY = 0.5f;
    /** A thumbnail is dropped for a phone with this many texts waiting; it would only be older when it arrived. */
    private static final int THUMB_BACKLOG = 2;
    /** The frame loop's last picture is good for a thumbnail this long; older, the thumbnail grabs its own. */
    private static final long LAST_IMAGE_NANOS = TimeUnit.SECONDS.toNanos(2);
    private volatile ScheduledExecutorService thumbExec;

    private boolean overviewOpen() {
        return clients.values().stream().anyMatch(c -> c.overview);
    }

    /**
     * Sends every phone with its overview open a small picture of each listed run that has one. Runs on its own thread,
     * off the frame loop: a run a phone is shown is drawn from the frame the loop already grabbed; any other is grabbed
     * here, from a stage no phone is shown, so the frame loop never waits on it.
     */
    private void thumbs() {
        try {
            List<Client> watching = clients.values().stream().filter(c -> c.overview).toList();
            if (watching.isEmpty()) return;
            Snapshot now = snapshot;
            for (PilotRuns.Listed run : now.live()) {
                try {
                    byte[] jpeg = thumbOf(run.id(), now);
                    if (jpeg == null) continue;
                    String message = PilotMessages.thumbJson(run.id(), jpeg);
                    for (Client client : watching) {
                        if (client.overview) client.out.textUnlessBusy(message, THUMB_BACKLOG);
                    }
                } catch (RuntimeException ex) {
                    Diag.error("[Pilot] thumbnail of run " + run.id() + " failed: " + ex);
                }
            }
        } catch (Throwable ex) {
            Diag.error("[Pilot] thumbnails failed: " + ex);
        }
    }

    private byte[] thumbOf(String runId, Snapshot now) {
        PilotStage stage = sees(runId, now) ? main : side.get(runId);
        if (stage == null) {
            // Built here only for the overview: followStages keeps it while one is open, and closes it after.
            stage = side.computeIfAbsent(runId, id -> listing.viewsOf(id)
                    .map(shownViews -> sideStageOf(id, shownViews)).orElse(null));
        }
        if (stage == null) return null;
        BufferedImage img;
        if (!watchers(stage).isEmpty()) {
            // A phone watches this run: its frame loop owns the surface, so the thumbnail is made from the last picture
            // it grabbed, or there is none (an H.264 or session picture never leaves the encoder as pixels).
            img = System.nanoTime() - stage.lastImageAt > LAST_IMAGE_NANOS ? null : stage.lastImage;
        } else {
            img = grabFor(stage, runId);
        }
        return img == null ? null : Preview.jpeg(img, THUMB_EDGE, THUMB_QUALITY);
    }

    /** One grab of a stage no phone is shown, held off {@link #followStages}' closing it while it goes. */
    private BufferedImage grabFor(PilotStage stage, String runId) {
        stage.thumbing.set(true);
        try {
            if (stage != main && side.get(runId) != stage) return null;   // closed meanwhile
            TargetCapture.Resolved resolved = stage.capture.resolve(stage.routes.current());
            if (resolved == null) return null;
            if (resolved.cap().img() != null) return resolved.cap().img();
            if (resolved.jpeg() == null) return null;
            try {
                // A background session's frame comes already encoded.
                return ImageIO.read(new ByteArrayInputStream(resolved.jpeg()));
            } catch (IOException e) {
                return null;
            }
        } finally {
            stage.thumbing.set(false);
        }
    }

    /**
     * One frame, then reschedule for what is <em>left</em> of the period.
     *
     * <p>This replaced a fixed delay, and it is not the same thing as a fixed rate. A fixed rate queues ticks
     * back-to-back on this single thread the moment a grab runs long — an emulator frame pulled over ADB
     * routinely does — which is a backlog, not a frame rate, and the reason the loop was a fixed *delay* to
     * begin with. But a fixed delay charges the full period <em>on top of</em> the work, so a route that
     * captures in 5 ms still ran at {@link #FRAME_FPS} rather than at what it could sustain. Subtracting the
     * work keeps the no-backlog property (the next tick is only ever scheduled once this one has returned)
     * while letting a fast route reach the target rate. The floor is there so a route that cannot keep up still
     * yields the thread instead of spinning.
     */
    private void tick() {
        long started = System.nanoTime();
        try {
            main.input.releaseStale();
            side.values().forEach(stage -> stage.input.releaseStale());
            followHostPause();
            heartbeat();
            followRuns();
            followStages();
            pushFrame(main);
            for (PilotStage stage : List.copyOf(side.values())) {
                try {
                    pushFrame(stage);
                } catch (RuntimeException ex) {
                    Diag.error("[Pilot] frame of run " + stage.run + " failed: " + ex);
                }
            }
        } catch (Throwable ex) {
            // A frame that threw must not silently end the loop — that is a pilot that goes dark forever.
            Diag.error("[Pilot] frame failed: " + ex);
        }
        long workMs = (System.nanoTime() - started) / 1_000_000L;
        long delay = Math.max(MIN_FRAME_GAP_MS, Math.min(FRAME_PERIOD_MS, FRAME_PERIOD_MS - workMs));
        ScheduledExecutorService exec = frameExec;
        if (exec == null || exec.isShutdown()) return;
        try {
            exec.schedule(this::tick, delay, TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException stopped) {
            // close() won the race; there is nothing left to serve frames to.
        }
    }

    private void pushFrame(PilotStage stage) {
        List<Client> viewing = watchers(stage);
        if (viewing.isEmpty()) {
            followVideo(stage, null);   // nobody to encode for; let the ffmpeg go rather than heat a GPU for no one
            stage.pushed = stage.pushed.withoutFrame(); // the next phone was shown nothing yet, so it may touch nothing yet
            return;
        }
        RunRoute asked = stage.routes.current();
        if (followVideo(stage, asked)) return;   // every client is on video; there is no JPEG left to grab one for
        // A way that carries less (the relay) gets its JPEGs at most this often; the rest of the round has run already.
        // The time is taken only from a grab that gave a picture, so a missing one is retried and counted every round.
        long now = System.nanoTime();
        if (stage.jpegGrabbed && now - stage.lastJpegAt < TimeUnit.MILLISECONDS.toNanos(limits.framePeriodMs())) return;
        TargetCapture.Resolved resolved = stage.capture.resolve(asked);
        // Already-encoded on the session route: the agent that holds :N produced these bytes, so nothing here
        // decoded a PNG only to re-encode it.
        byte[] jpeg = resolved == null ? null : resolved.bytes();
        if (jpeg == null) {
            stage.lastImage = null;   // a missing surface shows nothing, thumbnail included
            forgetSurface(stage, asked);
            reportEmpty(stage, asked);
            return;
        }
        TargetCapture.Capture cap = resolved.cap();
        stage.lastImage = cap.img();
        stage.lastImageAt = System.nanoTime();
        stage.lastJpegAt = stage.lastImageAt;
        stage.jpegGrabbed = true;
        clearEmptyReport(stage);
        logSurface(stage, resolved.route(), cap.sx(), cap.sy(), cap.sw(), cap.sh());

        // Interact gestures are replayed on the route that produced this frame and clamped to what the client
        // was actually shown, so both must be published from here — the one place that knows what went over the
        // wire — and both must come from the *same* resolution. The route is therefore the one the capture
        // reports, never the one we asked for: those differed whenever a grab failed, and the client was then
        // told it was touching a surface it had not been shown. A route change also changes whether input is
        // background-safe, which the client renders as a warning, so tell it rather than leaving a stale one up.
        RunRoute route = resolved.route();
        boolean routeChanged = !stage.pushed.route().getClass().equals(route.getClass());
        stage.pushed = new PilotStage.Pushed(route, cap.window(),
                new PilotInputService.Bounds(cap.sx(), cap.sy(), cap.sw(), cap.sh()));
        if (routeChanged) broadcastState(stage);

        byte[] payload = new byte[16 + jpeg.length];
        ByteBuffer.wrap(payload)
                .putInt(cap.sx()).putInt(cap.sy()).putInt(cap.sw()).putInt(cap.sh())
                .put(jpeg);

        for (Client client : viewing) {
            // A client being fed H.264 must not also be fed JPEG: it would draw the two interleaved, at two
            // different latencies, which looks exactly like a stutter in the video.
            if (client.h264 && stage.video.live()) continue;
            if (Arrays.equals(payload, client.lastFrame)) continue;
            // One frame at a time: a client still flushing the previous one skips this one — keeps the
            // real-time feel on a slow link.
            // The grab took a while: a client shown another stage since then is not sent it.
            if (client.out.frame(payload, 1, () -> client.stage == stage)) client.lastFrame = payload;
        }
    }
}
