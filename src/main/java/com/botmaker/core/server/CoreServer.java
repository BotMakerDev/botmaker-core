// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.server;

import com.botmaker.core.CoreJson;
import com.botmaker.core.pilot.PilotState;
import com.botmaker.core.pilot.transport.TransportKind;
import com.botmaker.core.assist.McpEndpoint;
import com.botmaker.core.assist.McpTools;
import com.botmaker.core.dashboard.DashboardAccess;
import com.botmaker.core.dashboard.DashboardEvents;
import com.botmaker.core.dashboard.DashboardFeed;
import com.botmaker.core.dashboard.DashboardServlet;
import com.botmaker.core.dashboard.Inside;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.modelcontextprotocol.json.jackson2.JacksonMcpJsonMapper;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.server.transport.HttpServletStreamableServerTransportProvider;
import io.modelcontextprotocol.spec.McpSchema;
import jakarta.servlet.AsyncContext;
import jakarta.servlet.AsyncEvent;
import jakarta.servlet.AsyncListener;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.Filter;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.eclipse.jetty.ee11.servlet.FilterHolder;
import org.eclipse.jetty.ee11.servlet.ServletContextHandler;
import org.eclipse.jetty.ee11.servlet.ServletHolder;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.ServerConnector;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * The core's one server: Jetty on {@code 127.0.0.1}, every path behind {@link McpEndpoint}'s token but its hello.
 * It serves the MCP at {@link McpEndpoint#PATH}, what it is at {@link #INFO}, a quit at {@link #QUIT}, and the
 * clients' channels at {@link #STUDIO} ({@link Channel}). It ends itself, through {@link Hooks#exit}, after
 * {@link Idle#after} with no channel, no request and nothing {@link Hooks#busy}, or on a quit while nothing uses it.
 */
public final class CoreServer implements AutoCloseable {

    public static final String INFO = "/core";
    public static final String QUIT = "/core/quit";
    /**
     * The Remote Pilot's state and acts for {@code botmaker core pilot}: {@code POST} {@code {"act": "status" | "start" |
     * "stop" | "reset", "transport": "<id>"}}, answered with the {@code PilotState} as JSON, which holds the pairing
     * link. Not an MCP tool, so no assistant reads it (2026-11-27).
     */
    public static final String PILOT = "/pilot";
    public static final String STUDIO = "/studio";
    /** The version a client is; a channel opens only for a client of the core's own version. */
    public static final String VERSION_HEADER = "X-BotMaker-Version";

    /** How long the core waits with nothing to do before it ends, and how often it looks. */
    public record Idle(Duration after, Duration every) {
        /** Ten minutes (the spec's, Claude's call), looked at every 30 seconds, which also beats each channel. */
        public static final Idle DEFAULT = new Idle(Duration.ofMinutes(10), Duration.ofSeconds(30));
    }

    /**
     * What the server asks of its process.
     *
     * @param busy   true while something must keep the core up with no client (a run, from phase 10b)
     * @param opened hears each channel as it opens, before its first message; it sets the channel's listener
     * @param exit   ends the core; called once, off the server's threads
     * @param inside what the core is now, for the dashboard; null from a server with no core behind it (a test's)
     * @param feed   what the dashboard shows happened
     * @param pilot  what {@link #PILOT} drives; {@link PilotPort#NONE} from a server with no core behind it
     * @param sessions what each MCP session works on, told of the sessions heard; a held bot keeps the core from a
     *                 quit
     * @param stale  whether the jars the core runs from were rebuilt and left alone since it started: {@link #INFO}
     *               then ends the core when nothing uses it, and its asker starts a fresh one
     */
    public record Hooks(Idle idle, BooleanSupplier busy, Consumer<Channel> opened, Runnable exit,
                        Supplier<Inside> inside, DashboardFeed feed, PilotPort pilot, McpSessions sessions,
                        BooleanSupplier stale) {

        /** Never stale: a server whose core runs from no jars of its own. */
        public Hooks(Idle idle, BooleanSupplier busy, Consumer<Channel> opened, Runnable exit,
                     Supplier<Inside> inside, DashboardFeed feed, PilotPort pilot, McpSessions sessions) {
            this(idle, busy, opened, exit, inside, feed, pilot, sessions, () -> false);
        }

        /** With no assistant's bots: a server whose core opens none. */
        public Hooks(Idle idle, BooleanSupplier busy, Consumer<Channel> opened, Runnable exit,
                     Supplier<Inside> inside, DashboardFeed feed, PilotPort pilot) {
            this(idle, busy, opened, exit, inside, feed, pilot, new McpSessions(Clock.systemUTC()));
        }

        /** With no pilot: a server whose core has none to show. */
        public Hooks(Idle idle, BooleanSupplier busy, Consumer<Channel> opened, Runnable exit,
                     Supplier<Inside> inside, DashboardFeed feed) {
            this(idle, busy, opened, exit, inside, feed, PilotPort.NONE);
        }

        /** With nothing inside to show, and a feed no one tells: a server with no core behind it. */
        public Hooks(Idle idle, BooleanSupplier busy, Consumer<Channel> opened, Runnable exit) {
            this(idle, busy, opened, exit, () -> null, new DashboardFeed(Clock.systemUTC()));
        }
    }

    /** What {@link #INFO} answers; {@code ending} once the core has begun to end, when it opens no channel. */
    public record Info(String version, long pid, int clients, boolean busy, boolean ending) {}

    private static final ObjectMapper JSON = new ObjectMapper();
    /** How often MCP sessions that no client uses are closed: a bridge's ping keeps its own, every few seconds. */
    static final Duration SESSION_SWEEP = Duration.ofMinutes(10);

    private final Server jetty;
    private final McpSyncServer mcp;
    private final String version;
    private final Hooks hooks;
    private final DashboardAccess dashboard = new DashboardAccess(Clock.systemUTC());
    private final DashboardEvents events;
    private final Map<String, Channel> channels = new ConcurrentHashMap<>();
    private final AtomicLong lastActive = new AtomicLong(System.nanoTime());
    private final AtomicBoolean ending = new AtomicBoolean();
    private final AtomicBoolean closed = new AtomicBoolean();
    private final ScheduledExecutorService ticks = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread tick = new Thread(r, "core-idle");
        tick.setDaemon(true);
        return tick;
    });
    private int port;

    private CoreServer(String token, String version, Hooks hooks, Duration sweep) {
        this.version = version;
        this.hooks = hooks;
        CoreJars.remember();
        // A session with no stream open and no request for a whole sweep is a client gone without its DELETE: closed,
        // so a change of the tools is pushed to the living only (91 sessions kept, 2026-11-28).
        HttpServletStreamableServerTransportProvider transport = HttpServletStreamableServerTransportProvider.builder()
                .jsonMapper(new JacksonMcpJsonMapper(new ObjectMapper())).mcpEndpoint(McpEndpoint.PATH)
                .sessionSweepInterval(sweep).build();
        this.mcp = McpServer.sync(transport)
                .serverInfo("botmaker-core", version)
                .instructions(McpTools.instructions(List.of()))
                .capabilities(McpSchema.ServerCapabilities.builder().tools(true).build())
                .tools(List.of())
                .build();
        this.jetty = new Server();
        ServletContextHandler context = new ServletContextHandler();
        context.setContextPath("/");
        context.addServlet(new ServletHolder(transport), McpEndpoint.PATH);
        context.addServlet(new ServletHolder(new InfoServlet()), INFO);
        context.addServlet(new ServletHolder(new QuitServlet()), QUIT);
        context.addServlet(new ServletHolder(new StudioServlet()), STUDIO);
        context.addServlet(new ServletHolder(new StudioServlet()), STUDIO + "/*");
        context.addServlet(new ServletHolder(new DashboardKeyServlet()), DashboardAccess.KEY_PATH);
        // Behind the bearer alone: the dashboard's cookie admits only the dashboard's own paths, so a page cannot ask
        // for the pairing link this answers with.
        context.addServlet(new ServletHolder(new PilotServlet()), PILOT);
        // The page first: a jar without it fails here, before the stream starts its ticks.
        DashboardServlet page = new DashboardServlet(dashboard);
        this.events = new DashboardEvents(hooks.feed(), hooks.inside());
        context.addServlet(new ServletHolder(page), DashboardAccess.PATH);
        context.addServlet(new ServletHolder(events), DashboardEvents.PATH);
        McpEndpoint.guard(context, token, dashboard::admits);
        // After the guard: a request refused for its token keeps no core up, nor does a dashboard's.
        context.addFilter(new FilterHolder(activity()), "/*", EnumSet.of(DispatcherType.REQUEST));
        jetty.setHandler(context);
    }

    /**
     * Starts serving on {@code port} ({@code 0} for any free one) behind {@code token}.
     *
     * @throws Exception when the port is taken or Jetty will not start; nothing is left running
     */
    public static CoreServer start(int port, String token, String version, Hooks hooks) throws Exception {
        return start(port, token, version, hooks, SESSION_SWEEP);
    }

    /** As {@link #start(int, String, String, Hooks)}, its idle MCP sessions closed every {@code sweep}. */
    static CoreServer start(int port, String token, String version, Hooks hooks, Duration sweep) throws Exception {
        Objects.requireNonNull(token, "token");
        CoreServer server = new CoreServer(token, version, hooks, sweep);
        server.listen(port);
        return server;
    }

    private void listen(int wanted) throws Exception {
        ServerConnector connector = new ServerConnector(jetty);
        connector.setHost("127.0.0.1");
        connector.setPort(wanted);
        // Well above the heartbeat: Jetty's own 30 s would cut a quiet channel before its next beat.
        connector.setIdleTimeout(hooks.idle().every().multipliedBy(4).toMillis());
        jetty.addConnector(connector);
        try {
            jetty.start();
        } catch (Exception e) {
            events.close();
            mcp.close();
            jetty.stop();
            throw e;
        }
        port = connector.getLocalPort();
        long every = hooks.idle().every().toMillis();
        ticks.scheduleAtFixedRate(this::tick, every, every, TimeUnit.MILLISECONDS);
    }

    public int port() {
        return port;
    }

    /** A link to the dashboard carrying a new one-time key, good once within {@link DashboardAccess#KEY_LIFE}. */
    public String dashboardLink() {
        return "http://127.0.0.1:" + port + DashboardAccess.PATH + "?key=" + dashboard.newKey();
    }

    /** The MCP server, whose tools {@link ServedTools} keeps; a test serves its own on it. */
    public McpSyncServer mcp() {
        return mcp;
    }

    /** The clients whose channel is open now. */
    public int clients() {
        return channels.size();
    }

    public Info info() {
        return new Info(version, ProcessHandle.current().pid(), clients(), hooks.busy().getAsBoolean(), ending.get());
    }

    private static Info answered(Info now) {
        return new Info(now.version(), now.pid(), now.clients(), now.busy(), true);
    }

    /** Stops serving; every channel's stream ends. Does not call {@link Hooks#exit}. */
    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) return;
        ticks.shutdownNow();
        List.copyOf(channels.values()).forEach(Channel::close);
        // Before Jetty stops: each open page hears that the core ended.
        events.close();
        try {
            mcp.close();
        } finally {
            try {
                jetty.stop();
            } catch (Exception ignored) {
                // Stopping is best-effort: the port is released with the process in any case.
            }
        }
    }

    /** How long until this core ends with nothing to do; empty while a client or a run keeps it up. */
    public Optional<Long> idleLeftMillis() {
        if (!idle()) return Optional.empty();
        long quiet = System.nanoTime() - lastActive.get();
        return Optional.of(Math.max(0, hooks.idle().after().minusNanos(quiet).toMillis()));
    }

    /** Never throws: a scheduled task that throws is never run again, and no gone client would be let go after. */
    private void tick() {
        try {
            List.copyOf(channels.values()).forEach(Channel::heartbeat);
            long quiet = System.nanoTime() - lastActive.get();
            if (idle() && quiet >= hooks.idle().after().toNanos()) end();
        } catch (RuntimeException e) {
            System.err.println("Warning: the core's heartbeat failed once: " + e);
        }
    }

    private boolean idle() {
        return channels.isEmpty() && !hooks.busy().getAsBoolean();
    }

    /**
     * Ends the core for an assistant's {@code quit_core} (2026-11-10): refused while a bot runs, and, unless
     * {@code force}, while a client is attached, when Studio joins a fresh core, or an MCP session other than
     * {@code caller} holds a bot. Ends a moment later, so this answer goes out first.
     *
     * @param caller the calling MCP session; null for none
     * @throws IllegalArgumentException with why it keeps running
     */
    public String quit(boolean force, String caller) {
        Optional<String> refused = keepsRunning(force, caller);
        if (refused.isPresent()) throw new IllegalArgumentException(refused.get());
        try {
            // Asked again when it ends: a run started in between keeps the core.
            ticks.schedule(() -> {
                if (keepsRunning(force, caller).isEmpty()) end();
            }, 500, TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException closing) {
            return "BotMaker's core is already ending.";
        }
        return "BotMaker's core " + version + " (pid " + ProcessHandle.current().pid() + ") quits now; the next "
                + "BotMaker call starts a fresh one on the jars built now.";
    }

    /**
     * Why a quit is refused now, the one rule {@link #QUIT} and {@link #quit} share: a bot runs, or, the quit not
     * forced, a client is attached or an MCP session other than {@code caller} holds a bot.
     */
    private Optional<String> keepsRunning(boolean force, String caller) {
        if (hooks.busy().getAsBoolean()) {
            return Optional.of("A bot runs or the Remote Pilot is on in BotMaker's core: stop it first, then quit.");
        }
        int attached = clients();
        if (attached > 0 && !force) {
            return Optional.of("BotMaker Studio is attached to the core (" + attached + " window"
                    + (attached == 1 ? "" : "s") + "): close it first, or quit with force, after which Studio joins a "
                    + "fresh core.");
        }
        List<Path> held = hooks.sessions().heldByOthers(caller);
        if (!held.isEmpty() && !force) {
            return Optional.of("An assistant session works on " + String.join(", ", held.stream()
                    .map(bot -> String.valueOf(bot.getFileName())).toList())
                    + ": close it there, or quit with force.");
        }
        return Optional.empty();
    }

    /** Calls {@link Hooks#exit} once, on a thread of its own, so a request that asked for it gets its answer. */
    private void end() {
        if (!ending.compareAndSet(false, true)) return;
        Thread exit = new Thread(hooks.exit(), "core-exit");
        exit.start();
    }

    private Filter activity() {
        return (request, response, chain) -> {
            HttpServletRequest http = (HttpServletRequest) request;
            if (!DashboardAccess.isDashboard(http)) lastActive.set(System.nanoTime());
            String session = http.getHeader("Mcp-Session-Id");
            if (session != null) {
                if ("DELETE".equals(http.getMethod())) hooks.sessions().ended(session);
                else hooks.sessions().seen(session);
            }
            chain.doFilter(request, response);
        };
    }

    /** Answers a client holding the bearer token with a one-time link to the dashboard. */
    private final class DashboardKeyServlet extends HttpServlet {
        @Override
        protected void doPost(HttpServletRequest request, HttpServletResponse response) throws IOException {
            response.setContentType("application/json");
            response.getOutputStream().write(JSON.writeValueAsBytes(Map.of("url", dashboardLink())));
        }
    }

    /** Runs one act of the Remote Pilot ({@link #PILOT}); a start waits until it settled. */
    private final class PilotServlet extends HttpServlet {
        @Override
        protected void doPost(HttpServletRequest request, HttpServletResponse response) throws IOException {
            JsonNode body;
            try {
                body = JSON.readTree(request.getInputStream());
            } catch (IOException unreadable) {
                response.sendError(HttpServletResponse.SC_BAD_REQUEST, "The body is not JSON.");
                return;
            }
            String act = body == null ? "" : body.path("act").asText("status");
            try {
                PilotState state = switch (act) {
                    case "status" -> hooks.pilot().pilotState();
                    case "start" -> hooks.pilot().startPilot(body.hasNonNull("transport")
                            ? transportOf(body.path("transport").asText()) : null);
                    case "stop" -> hooks.pilot().stopPilot();
                    case "reset" -> hooks.pilot().resetPilot();
                    default -> throw new IllegalArgumentException("Unknown act '" + act + "': status, start, stop or reset.");
                };
                response.setContentType("application/json");
                response.getOutputStream().write(CoreJson.write(state).getBytes(StandardCharsets.UTF_8));
            } catch (IllegalArgumentException refused) {
                response.sendError(HttpServletResponse.SC_CONFLICT, refused.getMessage());
            }
        }

        private static TransportKind transportOf(String id) {
            TransportKind kind = TransportKind.fromId(id);
            if (kind == TransportKind.UNKNOWN) {
                throw new IllegalArgumentException("Unknown transport '" + id
                        + "': relay, tailnet, funnel, quick-tunnel or lan.");
            }
            return kind;
        }
    }

    private final class InfoServlet extends HttpServlet {
        @Override
        protected void doGet(HttpServletRequest request, HttpServletResponse response) throws IOException {
            // A core on jars rebuilt since, that nothing uses, ends as it answers: its asker waits it out and starts
            // a fresh one on the new jars. One in use stays, and the asker uses it.
            boolean replaced = !ending.get() && hooks.stale().getAsBoolean() && keepsRunning(false, null).isEmpty();
            Info answer = info();
            response.setContentType("application/json");
            response.getOutputStream().write(JSON.writeValueAsBytes(replaced ? answered(answer) : answer));
            response.flushBuffer();
            if (replaced) end();
        }
    }

    /** Ends the core when nothing uses it; else 409, and it keeps running. */
    private final class QuitServlet extends HttpServlet {
        @Override
        protected void doPost(HttpServletRequest request, HttpServletResponse response) throws IOException {
            if (keepsRunning(false, null).isPresent()) {
                response.sendError(HttpServletResponse.SC_CONFLICT, "The core is in use");
                return;
            }
            response.setStatus(HttpServletResponse.SC_NO_CONTENT);
            response.flushBuffer();
            end();
        }
    }

    /**
     * {@code GET /studio} opens a channel: its first line is {@code {"channel":"<id>"}}, then the core's messages.
     * {@code POST /studio/<id>} is one message from the client, {@code DELETE /studio/<id>} closes it.
     */
    private final class StudioServlet extends HttpServlet {

        @Override
        protected void doGet(HttpServletRequest request, HttpServletResponse response) throws IOException {
            String theirs = request.getHeader(VERSION_HEADER);
            if (ending.get()) {
                response.sendError(HttpServletResponse.SC_SERVICE_UNAVAILABLE, "The core is ending");
                return;
            }
            if (!version.equals(theirs) && (theirs == null || !CoreLauncher.winsOver(version, theirs))) {
                response.setStatus(HttpServletResponse.SC_CONFLICT);
                response.setContentType("text/plain");
                response.getOutputStream().write(otherVersion(version, theirs).getBytes(StandardCharsets.UTF_8));
                return;
            }
            response.setContentType("application/x-ndjson");
            AsyncContext async = request.startAsync();
            async.setTimeout(0);
            Channel channel = new Channel(UUID.randomUUID().toString(), async, response.getOutputStream());
            async.addListener(new Ends(channel));
            channel.onClose(() -> {
                channels.remove(channel.id());
                lastActive.set(System.nanoTime());
            });
            hooks.opened().accept(channel);
            channels.put(channel.id(), channel);
            channel.send(JSON.writeValueAsString(Map.of("channel", channel.id())));
        }

        @Override
        protected void doPost(HttpServletRequest request, HttpServletResponse response) throws IOException {
            Channel channel = channelOf(request);
            if (channel == null) {
                response.sendError(HttpServletResponse.SC_NOT_FOUND, "No such channel");
                return;
            }
            String message = new String(request.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
            if (!message.isEmpty()) channel.received(message);
            response.setStatus(HttpServletResponse.SC_NO_CONTENT);
        }

        @Override
        protected void doDelete(HttpServletRequest request, HttpServletResponse response) {
            Channel channel = channelOf(request);
            if (channel != null) channel.close();
            response.setStatus(HttpServletResponse.SC_NO_CONTENT);
        }

        private Channel channelOf(HttpServletRequest request) {
            String path = request.getPathInfo();
            return path == null || path.length() < 2 ? null : channels.get(path.substring(1));
        }
    }

    /** The sentence a client of another version is refused with, naming both. */
    static String otherVersion(String core, String client) {
        return "BotMaker's core is version " + core + " and this client is " + (client == null ? "unnamed" : client)
                + "; both must be the same version.";
    }

    /** Closes the channel when its stream ends from the client's side or fails. */
    private record Ends(Channel channel) implements AsyncListener {
        @Override
        public void onComplete(AsyncEvent event) {
            channel.close();
        }

        @Override
        public void onTimeout(AsyncEvent event) {
            channel.close();
        }

        @Override
        public void onError(AsyncEvent event) {
            channel.close();
        }

        @Override
        public void onStartAsync(AsyncEvent event) {
            // A channel's stream is started once.
        }
    }
}
