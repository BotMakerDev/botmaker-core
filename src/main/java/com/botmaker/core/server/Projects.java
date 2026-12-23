// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.server;

import com.botmaker.core.CoreJson;
import com.botmaker.core.assist.CoreHome;
import com.botmaker.core.assist.PluginTools;
import com.botmaker.core.assist.RunLog;
import com.botmaker.core.dashboard.DashboardAccess;
import com.botmaker.core.dashboard.DashboardFeed;
import com.botmaker.core.dashboard.Inside;
import com.botmaker.core.edit.EditResult;
import com.botmaker.core.event.CoreEvent;
import com.botmaker.core.pilot.Pilot;
import com.botmaker.core.pilot.PilotPreferences;
import com.botmaker.core.pilot.PilotState;
import com.botmaker.core.pilot.account.AccountNote;
import com.botmaker.core.pilot.picker.Pickers;
import com.botmaker.core.pilot.transport.TransportKind;
import com.botmaker.core.plugin.HomePlugins;
import com.botmaker.core.plugin.HomeServices;
import com.botmaker.core.plugin.HostFolders;
import com.botmaker.core.plugin.HostServices;
import com.botmaker.core.plugin.PluginHost;
import com.botmaker.core.plugin.PluginSet;
import com.botmaker.core.plugin.UiPort;
import com.botmaker.core.project.ProjectKind;
import com.botmaker.core.project.ProjectManager;
import com.botmaker.core.calls.HomeRuns;
import com.botmaker.core.config.AppPaths;
import com.botmaker.core.run.RunEntries;
import com.botmaker.core.run.claims.PooledRuns;
import com.botmaker.core.run.claims.RunRegistry;
import com.botmaker.core.run.claims.SeveralAsk;
import com.botmaker.core.run.claims.SeveralRuns;
import com.botmaker.core.run.variant.Variants;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.json.jackson2.JacksonMcpJsonMapper;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.LongFunction;
import java.util.function.Supplier;

/**
 * The projects this core has open and the channels attached to each. Several at once (2026-11-29, plan
 * {@code 2026-11-29-run-page-and-open-bots.md} phase 1): each binds its own {@link PluginSet}, so a client opening
 * another bot leaves the first open for its other clients and its runs.
 *
 * <p>Opening, leaving and a channel's end run one after another on one thread of their own, since resolving a
 * project's libraries can take minutes: a client that leaves while its project opens is let go once it has opened, and
 * a close waits for the asks the client sent before it. The other asks go to the project's own thread.
 *
 * <p>A project stays open with no client in two cases (plan phase 11): the MCP opened it ({@code open_project}, no
 * Studio), until a client opens it or {@code close_project} closes it; or its last client left asking to keep its run
 * going, until that run ends.
 *
 * <p>The core's own tools act on the project last opened or opened again ({@link #target}), until phase 2 has them
 * name theirs.
 */
public final class Projects implements AutoCloseable, CoreHome.Host, PilotPort {

    private static final ObjectMapper LENIENT = new ObjectMapper();
    private static final McpJsonMapper JSON = new JacksonMcpJsonMapper(new ObjectMapper());
    /** How long a start of the pilot is waited for: a tunnel may take a minute to answer. */
    private static final Duration PILOT_START_WAIT = Duration.ofSeconds(90);

    private final OpenProject.Libraries libraries;
    private final ServedTools tools;
    /** The Remote Pilot of one open project ({@link #piloted}): it stops with that project. */
    private final Pilot pilot;
    /** The BotMaker account's asks, through {@link #pilot}'s account and the relay's account socket. */
    private final AccountAsks accounts;
    private final Map<Channel, OpenProject> attached = new ConcurrentHashMap<>();
    private final ExecutorService opener = Executors.newSingleThreadExecutor(work -> {
        Thread thread = new Thread(work, "core-open");
        thread.setDaemon(true);
        return thread;
    });
    /** What the open project's runs printed and traced, for the core's own run tools. */
    private final RunLog log = new RunLog(Clock.systemUTC(), this::launching);
    private final AtomicLong asks = new AtomicLong();
    /** What the core's dashboard is told, and builds its snapshot from. */
    private final CoreWatch watch = new CoreWatch(Clock.systemUTC());
    /** What each start of several runs the MCP asked for was told to have started, until it is answered. */
    private final Map<String, Optional<CoreEvent.RunsStarted>> several = new ConcurrentHashMap<>();
    /** What starts the runs of a bot that is not open (plan 2026-11-29 phase 3). */
    private volatile HomeRuns homeRuns = HomeRuns.ofThisPc();
    /**
     * Every open project by its folder, the one last opened or opened again last. Replaced whole on the opener's
     * thread (and by {@link #close}), read anywhere.
     */
    private volatile Map<Path, OpenProject> opened = Map.of();
    /**
     * The open plugin projects by folder, in the order they opened (plan {@code 2026-12-19-plugin-project.md} phase 1),
     * held until {@code close_project}. Written on the opener's thread (and by {@link #close}), read anywhere.
     */
    private volatile Map<Path, OpenPlugin> plugins = Map.of();
    /** The folder a client last opened: the bot Studio shows. On the opener's thread; read anywhere. */
    private volatile Path shown;
    /** The server serving these projects; null in Studio's in-process core and until it runs. */
    private volatile CoreServer server;
    /** Projects the MCP opened and no client took over. On the opener's thread, and by {@link #close}. */
    private final Set<OpenProject> held = ConcurrentHashMap.newKeySet();
    /** Projects whose last client left keeping their run going, or whose run a phone started. On the opener's thread, and by {@link #close}. */
    private final Set<OpenProject> kept = ConcurrentHashMap.newKeySet();
    /** Projects a phone is starting: kept whatever ends or leaves meanwhile. On the opener's thread. */
    private final Set<OpenProject> starting = new HashSet<>();
    /** What each MCP session works on: where its calls naming no bot go, and who holds which. */
    private final McpSessions sessions = new McpSessions(Clock.systemUTC());
    /** The project the Remote Pilot's background follows and stops with; null with none. On the opener's thread. */
    private OpenProject piloted;
    /** The catalog's plugins bound with no project open, resolved once; null until the server runs. On the opener's thread. */
    private CompletableFuture<HomePlugins.Home> home;
    /** Whether the core binds the catalog's plugins with no project open ({@link #serveHomePlugins}). */
    private volatile boolean servesHome;
    /** Whether {@link #home}'s plugins are the ones bound now. On the opener's thread. */
    private boolean homeBound;
    /** What draws a parameter's own editor for a phone, on whatever project the pilot was started. */
    private final Pickers pickers = new Pickers(Variants.Libraries.MAVEN);
    /** What {@link #home} bound and left out, for {@code core_status}. */
    private volatile List<String> homeSaid = List.of();

    public Projects(OpenProject.Libraries libraries) {
        this(libraries, new ServedTools());
    }

    Projects(OpenProject.Libraries libraries, ServedTools tools) {
        this(libraries, tools, new Pilot(PilotPreferences.inMemory()));
    }

    /** Projects whose open one's own tools, each client's, and the core's home and run tools, {@code tools} serves. */
    Projects(OpenProject.Libraries libraries, ServedTools tools, Pilot pilot) {
        this.libraries = libraries;
        this.tools = tools;
        this.pilot = pilot;
        this.accounts = AccountAsks.of(pilot::account);
        pilot.watch(state -> accounts.followSent().check());
        tools.watch(event -> watch.feed().told(event, "mcp"));
        tools.bySessions(sessions);
        tools.resolveBy(this::resolve, this::resolveBot, this::resolveAny, this::on);
        tools.fallback(CoreHome.served(JSON, this, log));
        tools.held(CoreHome.device(JSON));
        tools.lasting(CoreHome.lasting(JSON, this));
    }

    /** Serves {@code channel}'s requests from now on; what {@link CoreServer.Hooks#opened} is given. */
    public void attach(Channel channel) {
        watch.attached(channel.id());
        channel.onMessage(text -> received(channel, text));
        channel.onClose(() -> {
            watch.left(channel.id());
            inTurn(() -> leave(channel));
        });
    }

    /** What the core's dashboard shows happened. */
    public DashboardFeed feed() {
        return watch.feed();
    }

    /** The whole core now, for the core's dashboard. */
    public Inside inside() {
        return watch.inside(server, target(), List.copyOf(opened.values()));
    }

    /** The tools these projects serve. */
    ServedTools servedTools() {
        return tools;
    }

    /** What each MCP session works on, which the server tells of the sessions it hears. */
    McpSessions sessions() {
        return sessions;
    }

    /** Whether a project is open. */
    public boolean hasOpen() {
        return !opened.isEmpty();
    }

    /** Every open project's folder, in the order they opened or were opened again. */
    public List<Path> projectDirs() {
        return List.copyOf(opened.keySet());
    }

    /** The open project of {@code dir}. */
    Optional<OpenProject> project(Path dir) {
        return Optional.ofNullable(opened.get(dir.toAbsolutePath().normalize()));
    }

    /** The folder of the bot a client last opened, while it is open: the one Studio shows; empty with Home shown. */
    public Optional<Path> shown() {
        Path folder = shown;
        return folder != null && opened.containsKey(folder) ? Optional.of(folder) : Optional.empty();
    }

    /**
     * The folder of the bot {@code client}'s tools act on: the one its channel is on, else the one Studio shows, since
     * Studio registers its tools on a channel of their own, which opens nothing.
     */
    private Optional<Path> on(Channel client) {
        return Optional.ofNullable(attached.get(client)).map(OpenProject::directory).or(this::shown);
    }

    /**
     * The open project a tool call names, by its folder's name or its folder; with none named, the one {@code session}
     * works on, refused if it closed since (plan 2026-11-30 core coexistence), else the bot Studio shows, else the only
     * one open; else refused, naming the open ones (plan 2026-11-29 phase 2).
     */
    ServedTools.Resolved resolve(String named, String session) {
        // A plugin project the call names, or the session works on, is refused by name: the bot tools act on a bot.
        Optional<Path> plugin = pluginCalled(named, session);
        if (plugin.isPresent()) {
            return ServedTools.Resolved.refused(plugin.get().getFileName() + " is a plugin project: this tool works "
                    + "on a bot. plugin_engine works on a plugin; open_project opens a bot.");
        }
        return resolveBots(named, session);
    }

    /**
     * As {@link #resolve}, an open plugin project resolved too: what the tools of
     * {@link ServedTools#ON_A_PLUGIN} act on.
     */
    ServedTools.Resolved resolveAny(String named, String session) {
        return pluginCalled(named, session).map(ServedTools.Resolved::of).orElseGet(() -> resolveBots(named, session));
    }

    /** The open plugin project {@code named} names, else, with none named, the one {@code session} works on. */
    private Optional<Path> pluginCalled(String named, String session) {
        Map<Path, OpenPlugin> now = plugins;
        if (named != null) return now.keySet().stream().filter(dir -> names(dir, named)).findFirst();
        return sessions.current(session).filter(now::containsKey);
    }

    /** {@link #resolve} over the open bots alone. */
    private ServedTools.Resolved resolveBots(String named, String session) {
        Map<Path, OpenProject> now = opened;
        if (named != null) {
            List<Path> matching = now.keySet().stream().filter(dir -> names(dir, named)).toList();
            if (matching.size() == 1) return ServedTools.Resolved.of(matching.getFirst());
            if (matching.size() > 1) {
                return ServedTools.Resolved.refused("Several open bots are named " + named + ": say which by its "
                        + "folder.");
            }
            return notOpen(named, now.keySet());
        }
        Optional<Path> mine = sessions.current(session);
        if (mine.isPresent()) {
            return now.containsKey(mine.get()) ? ServedTools.Resolved.of(mine.get())
                    : notOpen(mine.get().getFileName().toString(), now.keySet());
        }
        Optional<Path> studio = shown();
        if (studio.isPresent()) return ServedTools.Resolved.of(studio.get());
        if (now.isEmpty()) return ServedTools.Resolved.NONE_OPEN;
        if (now.size() == 1) return ServedTools.Resolved.of(now.keySet().iterator().next());
        return ServedTools.Resolved.refused("Several bots are open (" + names(now.keySet())
                + "): say which by project.");
    }

    private static ServedTools.Resolved notOpen(String name, Collection<Path> open) {
        return ServedTools.Resolved.refused(name + " is not open" + (open.isEmpty() ? "" : " (open: " + names(open)
                + ")") + ": open_project opens it.");
    }

    /**
     * As {@link #resolve}, a named bot that is not open found too: its folder, absolute or by its name under
     * {@link AppPaths#projectsRoot()}, when it holds a bot (plan 2026-11-29 phase 3, the run tools).
     */
    ServedTools.Resolved resolveBot(String named, String session) {
        ServedTools.Resolved open = resolve(named, session);
        if (named == null || open.refused() == null || opened.keySet().stream().anyMatch(dir -> names(dir, named))
                || pluginCalled(named, session).isPresent()) {
            return open;
        }
        return botFolder(named).map(ServedTools.Resolved::of).orElse(open);
    }

    /** The bot folder {@code named} names: a folder of its own, or one under the projects folder; empty for none. */
    private static Optional<Path> botFolder(String named) {
        try {
            Path given = Path.of(named);
            Path root = AppPaths.projectsRoot().toAbsolutePath().normalize();
            Path dir = (given.isAbsolute() ? given : root.resolve(given)).toAbsolutePath().normalize();
            // A name stays inside the projects folder; a folder outside it is named by its absolute path.
            if (!given.isAbsolute() && !dir.startsWith(root)) return Optional.empty();
            // A plugin's repository is no bot to run, open or not.
            return ProjectKind.of(dir) == ProjectKind.BOT ? Optional.of(dir) : Optional.empty();
        } catch (RuntimeException notAPath) {
            return Optional.empty();
        }
    }

    /** The bot the running run tool names that is not open; empty for an open one, or outside such a call. */
    private Optional<Path> homeBot() {
        return ServedTools.calledOn().filter(dir -> !opened.containsKey(dir));
    }

    /** Who starts the runs of a bot that is not open, from now on: a test's builds and registry. */
    void homeRunsBy(HomeRuns runs) {
        this.homeRuns = runs;
    }

    /**
     * Starts the runs {@code ask} asks for of the bot in {@code bot}, opening nothing (plan 2026-11-29 phase 3): an open
     * one's through its project, as its own several runs, told to its clients too; another built and started apart.
     *
     * @param token what the told start is named by
     * @throws IllegalArgumentException with why none started
     */
    public CoreEvent.RunsStarted startRuns(Path bot, SeveralAsk ask, String token) {
        Path dir = bot.toAbsolutePath().normalize();
        OpenProject project = opened.get(dir);
        if (project == null) {
            try {
                return homeRuns.start(dir, ask, token);
            } catch (PooledRuns.Refused refused) {
                throw new IllegalArgumentException(refused.getMessage());
            }
        }
        several.put(token, Optional.empty());
        Optional<CoreEvent.RunsStarted> started;
        try {
            if (project.ask(new Request.RunSeveral(asks.incrementAndGet(), ask, token)).join()
                    instanceof EditResult.Refused refused) {
                throw new IllegalArgumentException(refused.reason());
            }
        } finally {
            started = several.remove(token);
        }
        return started.orElseThrow(() -> new IllegalArgumentException("The runs were stopped before they started."));
    }

    private static boolean names(Path dir, String named) {
        if (dir.getFileName().toString().equals(named)) return true;
        try {
            return dir.equals(Path.of(named).toAbsolutePath().normalize());
        } catch (RuntimeException notAPath) {
            return false;
        }
    }

    private static String names(Collection<Path> dirs) {
        return String.join(", ", dirs.stream().map(dir -> dir.getFileName().toString()).toList());
    }

    /**
     * The open project the core's run and project tools act on: the one the running call resolved, else as an unnamed
     * call resolves; null with none open.
     *
     * @throws IllegalArgumentException when several are open and none is shown, or the call's project closed since
     */
    private OpenProject called() {
        Path dir = ServedTools.calledOn().orElse(null);
        if (dir == null) {
            ServedTools.Resolved on = resolve(null, ServedTools.callingSession().orElse(null));
            if (on.refused() != null) throw new IllegalArgumentException(on.refused());
            dir = on.dir();
            if (dir == null) return null;
        }
        OpenProject project = opened.get(dir);
        if (project == null) throw new IllegalArgumentException(dir.getFileName() + " is no longer open.");
        return project;
    }

    /** The project last opened or opened again, which the dashboard and the pilot follow; null with none open. */
    private OpenProject target() {
        OpenProject last = null;
        for (OpenProject project : opened.values()) last = project;
        return last;
    }

    /**
     * Whether a bot runs, its compile included, or the Remote Pilot is up: what keeps the core up with no client
     * ({@link CoreServer.Hooks#busy}).
     */
    public boolean busy() {
        return opened.values().stream().anyMatch(OpenProject::running) || pilot.busy();
    }

    /** The Remote Pilot, which {@code POST /pilot} and a channel's {@link Request.ForPilot} drive. */
    public Pilot pilot() {
        return pilot;
    }

    @Override
    public PilotState pilotState() {
        return pilot.state();
    }

    @Override
    public PilotState stopPilot() {
        pilot.stop();
        return pilot.state();
    }

    @Override
    public PilotState resetPilot() {
        pilot.resetToken();
        return pilot.state();
    }

    /**
     * Brings the pilot up over {@code transport} (the remembered one when null) on the project the core's tools act on
     * and waits until it settled.
     *
     * @throws IllegalArgumentException when no project is open
     */
    @Override
    public PilotState startPilot(TransportKind transport) {
        OpenProject project = inTurnAwaited(() -> {
            OpenProject on = target();
            if (on != null && !pilot.busy()) pilotOn(on);
            return pilot.busy() ? piloted : on;
        });
        if (project == null) throw new IllegalArgumentException("No project is open: open_project opens one.");
        try {
            return pilot.start(transport, served(project)).get(PILOT_START_WAIT.toSeconds(), TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalArgumentException("Interrupted while the Remote Pilot started.");
        } catch (ExecutionException | TimeoutException e) {
            return pilot.state();
        }
    }

    /** What the pilot started on {@code project} shows: it, and the runs of the other open bots beside it. */
    private Pilot.Served served(OpenProject project) {
        return project.served(id -> opened.values().stream().filter(OpenProject::runningOne)
                        .flatMap(open -> open.viewsOf(id).stream()).findFirst(),
                new OpenAsks(() -> opened.values().stream()
                        .map(open -> new OpenAsks.Bot(open.directory(), open.asks(), open == project)).toList()),
                new PhoneBots(new ProjectManager(), () -> opened.keySet(), this::startFromPhone,
                        Variants.Libraries.MAVEN, pickers));
    }

    /**
     * Runs the bot in {@code bot} for a phone and answers the run's id. It is opened when it is not, and closed again
     * at the run's end unless a client or the MCP is on it by then: only an open bot's run asks its questions here and
     * is shown, which a phone away from this PC needs.
     *
     * @throws IllegalArgumentException with why it does not run
     */
    String startFromPhone(Path bot) {
        Path dir = bot.toAbsolutePath().normalize();
        OpenProject project = inTurnAwaited(() -> {
            OpenProject open = opened.get(dir);
            // The registry knows a run started apart too, from Studio's Home page or another process.
            if (open != null && goes(open) || !SeveralRuns.of(homeRuns.registry(), dir).isEmpty()) {
                throw new IllegalArgumentException(dir.getFileName() + " is running already.");
            }
            Optional<String> refused = openedWhole(dir, kept);
            if (refused.isPresent()) throw new IllegalArgumentException(refused.get());
            OpenProject whole = opened.get(dir);
            starting.add(whole);
            return whole;
        });
        try {
            if (project.ask(new Request.Run(asks.incrementAndGet(), List.of())).join()
                    instanceof EditResult.Refused refused) {
                throw new IllegalArgumentException(refused.reason());
            }
            return project.awaitRun();
        } finally {
            // A run refused before it began tells no end, and one already over told it while this start held the bot.
            inTurn(() -> {
                starting.remove(project);
                letGo();
            });
        }
    }

    /** Whether {@code project} has a run, or a phone's start of one that its run has not taken over yet. */
    private boolean goes(OpenProject project) {
        return starting.contains(project) || project.running();
    }

    /** One run of an open project was asked for and has not ended: what the run log says is starting. */
    private boolean launching() {
        return opened.values().stream().anyMatch(OpenProject::runningOne);
    }

    private void received(Channel channel, String text) {
        Request request;
        try {
            request = CoreJson.read(text, Request.class);
        } catch (IllegalArgumentException unreadable) {
            refuseUnreadable(channel, text, unreadable);
            return;
        }
        watch.received(channel.id(), request);
        switch (request) {
            case Request.Open ask -> inTurn(() -> answer(channel, ask.id(), open(channel, ask.project())));
            // A client's tools and its answers to the core's calls need no project, and never wait behind one.
            case Request.Tools registered -> {
                EditResult result;
                try {
                    tools.register(channel, registered);
                    result = new EditResult.Accepted(List.of());
                } catch (IllegalArgumentException e) {
                    result = new EditResult.Refused(e.getMessage());
                }
                answer(channel, registered.id(), result);
            }
            case Request.WatchCalls watch -> {
                // Every MCP call, the kept ones first, whatever the channel has open (the Assistant window's Calls).
                channel.onClose(tools.watch(event -> channel.send(CoreJson.write(new Reply.Told(event)))));
                answer(channel, watch.id(), new EditResult.Accepted(List.of()));
            }
            case Request.Called called -> {
                tools.called(channel, called);
                answer(channel, called.id(), new EditResult.Accepted(List.of()));
            }
            case Request.ForPilot ask -> pilotAsk(channel, ask);
            // A plugin's window: on a thread of its own, as the engine's read runs Maven; the channel's project stays.
            case Request.PluginLook look -> Thread.ofVirtual().name("core-plugin-look")
                    .start(() -> answer(channel, look.id(), pluginLook(channel, look)));
            case Request.PluginEdit edit -> Thread.ofVirtual().name("core-plugin-edit")
                    .start(() -> answer(channel, edit.id(), pluginEdit(edit)));
            case Request.PluginTry attempt -> Thread.ofVirtual().name("core-plugin-try")
                    .start(() -> answer(channel, attempt.id(), pluginTry(attempt)));
            case Request.PluginShowcase asked -> Thread.ofVirtual().name("core-plugin-showcase")
                    .start(() -> answer(channel, asked.id(), pluginShowcase(asked)));
            // Home's run page: with or without a project, on a thread of its own, as a compile takes a while.
            case Request.StartRuns start -> Thread.ofVirtual().name("core-start-runs").start(() -> {
                EditResult result;
                try {
                    Path bot = Path.of(start.bot()).toAbsolutePath().normalize();
                    CoreEvent.RunsStarted started = startRuns(bot, start.ask(), start.token());
                    // A channel on that bot heard it already, as its project told its clients.
                    OpenProject on = attached.get(channel);
                    if (on == null || !on.directory().equals(bot)) channel.send(CoreJson.write(new Reply.Told(started)));
                    result = new EditResult.Accepted(List.of());
                } catch (IllegalArgumentException | CompletionException refused) {
                    result = new EditResult.Refused(refused.getMessage());
                } catch (RuntimeException failed) {
                    // Any other failure still answers, or the client waits on this id for good.
                    result = new EditResult.Refused("The runs could not start: " + failed);
                }
                answer(channel, start.id(), result);
            });
            case Request.Shown ask -> inTurn(() -> answer(channel, ask.id(), shown(channel, ask.shown())));
            case Request.Close ask -> inTurn(() -> {
                OpenProject project = attached.get(channel);
                if (project != null) project.drain();
                if (project != null && opened.get(project.directory()) == project && ask.keepRun()
                        && project.running()) {
                    kept.add(project);
                }
                leave(channel);
                answer(channel, ask.id(), new EditResult.Accepted(List.of()));
            });
            default -> {
                OpenProject project = attached.get(channel);
                if (project == null) {
                    answer(channel, request.id(), new EditResult.Refused("No project is open."));
                } else {
                    long start = System.nanoTime();
                    project.ask(request).thenAccept(result -> {
                        if (CoreWatch.isEdit(request)) watch.answered(channel.id(), request, result, start);
                        answer(channel, request.id(), result);
                    });
                }
            }
        }
    }

    /**
     * A client's ask of the pilot. Never on the opener's thread, which a library resolve may hold for minutes; a start
     * waits on a thread of its own. The state goes only to a channel that watches.
     */
    private void pilotAsk(Channel channel, Request.ForPilot ask) {
        switch (ask) {
            case Request.PilotWatch watching -> {
                AutoCloseable stop = pilot.watch(state -> channel.send(CoreJson.write(new Reply.Pilot(state))));
                channel.onClose(() -> {
                    try {
                        stop.close();
                    } catch (Exception ignored) {
                        // Nothing to release that the channel's end did not.
                    }
                });
                answer(channel, watching.id(), new EditResult.Accepted(List.of()));
            }
            case Request.PilotStart start -> {
                Thread starting = new Thread(() -> {
                    try {
                        PilotState state = startPilot(start.transport());
                        answer(channel, start.id(), state.phase() == PilotState.Phase.ON
                                ? new EditResult.Accepted(List.of())
                                : new EditResult.Refused(state.problem() == null
                                        ? "The Remote Pilot did not start." : state.problem()));
                    } catch (IllegalArgumentException refused) {
                        answer(channel, start.id(), new EditResult.Refused(refused.getMessage()));
                    }
                }, "pilot-start-ask");
                starting.setDaemon(true);
                starting.start();
            }
            case Request.PilotStop stop -> {
                pilot.stop();
                answer(channel, stop.id(), new EditResult.Accepted(List.of()));
            }
            case Request.PilotReset reset -> {
                pilot.resetToken();
                answer(channel, reset.id(), new EditResult.Accepted(List.of()));
            }
            case Request.PilotBackgroundStart start -> {
                // The launcher's own thread does the bring-up; this only checks and hands it over.
                Optional<String> refused = pilot.startBackground();
                answer(channel, start.id(), refused.<EditResult>map(EditResult.Refused::new)
                        .orElseGet(() -> new EditResult.Accepted(List.of())));
            }
            case Request.PilotBackgroundStop stop -> {
                pilot.stopBackground();
                answer(channel, stop.id(), new EditResult.Accepted(List.of()));
            }
            case Request.PilotDisconnect gone -> {
                pilot.disconnect(gone.phone());
                answer(channel, gone.id(), new EditResult.Accepted(List.of()));
            }
            case Request.ForAccount asked -> accountAsk(channel, asked);
        }
    }

    /**
     * A client's ask of the BotMaker account, on a thread of its own as a claim or a device list waits on the relay.
     * What only that client may see goes to its channel alone as {@link Reply.Account}.
     */
    private void accountAsk(Channel channel, Request.ForAccount ask) {
        Consumer<AccountNote> told = note -> channel.send(CoreJson.write(new Reply.Account(note)));
        if (ask instanceof Request.AccountWatch watching) {
            AccountAsks.Follower<?> follower = accounts.follow(told);
            AutoCloseable stop = pilot.watch(state -> follower.check());
            channel.onClose(() -> {
                follower.close();
                try {
                    stop.close();
                } catch (Exception ignored) {
                    // Nothing to release that the channel's end did not.
                }
            });
            answer(channel, watching.id(), new EditResult.Accepted(List.of()));
            return;
        }
        if (ask instanceof Request.OfferWatch watching) {
            // Answered first: the client then reads the waiting offers as notes after its accepted watch.
            answer(channel, watching.id(), new EditResult.Accepted(List.of()));
            AutoCloseable stop = accounts.watchOffers(told);
            channel.onClose(() -> {
                try {
                    stop.close();
                } catch (Exception ignored) {
                    // Only a listener to drop.
                }
            });
            return;
        }
        Thread.ofVirtual().name("core-account-ask").start(() -> {
            EditResult result;
            try {
                result = switch (ask) {
                    case Request.AccountWatch ignored -> new EditResult.Accepted(List.of());
                    case Request.OfferWatch ignored -> new EditResult.Accepted(List.of());
                    case Request.OfferDismiss dismiss -> accounts.dismissOffer(dismiss.repo());
                    case Request.AccountClaim claim -> accounts.claim(claim.idToken(), claim.pcName());
                    case Request.AccountRelease ignored -> accounts.release();
                    case Request.AccountOpen open -> accounts.open(open.requestId(), told);
                    case Request.AccountApprove approve -> accounts.approve(approve.requestId());
                    case Request.AccountRefuse refuse -> accounts.refuse(refuse.requestId());
                    case Request.AccountDevices list -> accounts.devices(list.id(), list.idToken(), told);
                    case Request.AccountRemoveDevice remove ->
                            accounts.removeDevice(remove.id(), remove.idToken(), remove.deviceId(), told);
                };
            } catch (RuntimeException failed) {
                // Any failure still answers, or the client waits on this id for good; its class only, no token.
                result = new EditResult.Refused("The account ask failed: " + failed.getClass().getSimpleName());
            }
            answer(channel, ask.id(), result);
        });
    }

    /** A message no request reads as: refused by its id when it has one, so its client does not wait for nothing. */
    private static void refuseUnreadable(Channel channel, String text, IllegalArgumentException why) {
        try {
            JsonNode id = LENIENT.readTree(text).path("id");
            if (id.canConvertToLong()) {
                answer(channel, id.asLong(), new EditResult.Refused("The core could not read that: " + why.getMessage()));
                return;
            }
        } catch (IOException notJson) {
            // Nothing to answer by.
        }
        System.err.println("A client sent what is no request: " + why.getMessage());
    }

    /** Runs {@code work} after every open, leave and close before it; nothing once the core is ending. */
    private void inTurn(Runnable work) {
        try {
            opener.execute(work);
        } catch (RejectedExecutionException ending) {
            // The core is closing: every project goes with it.
        }
    }

    /** {@code work} done in turn, its answer awaited; refused once the core is ending. */
    private <T> T inTurnAwaited(Supplier<T> work) {
        try {
            return CompletableFuture.supplyAsync(work, opener).join();
        } catch (RejectedExecutionException ending) {
            throw new IllegalArgumentException("BotMaker's core is ending.");
        } catch (CompletionException failed) {
            // A refusal said in turn is said as it was.
            if (failed.getCause() instanceof IllegalArgumentException refused) throw refused;
            throw failed;
        }
    }

    /**
     * The bot {@code channel} is on is the one Studio shows, or no longer is ({@link Request.Shown}): another client's
     * shown bot is left alone. On the opener's thread.
     */
    private EditResult shown(Channel channel, boolean isShown) {
        OpenProject project = attached.get(channel);
        if (project == null) return new EditResult.Refused("No project is open.");
        if (isShown) shown = project.directory();
        else if (project.directory().equals(shown)) shown = null;
        return new EditResult.Accepted(List.of());
    }

    private EditResult open(Channel channel, String directory) {
        Path dir;
        try {
            dir = Path.of(directory).toAbsolutePath().normalize();
        } catch (RuntimeException e) {
            return new EditResult.Refused(directory + " is not a folder.");
        }
        Opening opening = opened(dir);
        if (opening.refused().isPresent()) return new EditResult.Refused(opening.refused().get());
        OpenProject project = opening.project();
        // What the MCP opened, or a run kept past an earlier client, stays so with this client on it: its leaving
        // closes neither (plan 2026-11-30 core coexistence).
        shown = project.directory();
        OpenProject was = attached.put(channel, project);
        // The bot this client was on stays open while another client is on it or its run is kept.
        if (was != null && was != project) closeIfLeft(was, channel);
        boolean takenUp = !opening.fresh() && project.unattended();
        project.attach(channel);
        // Kept open with nobody on it: its libraries may be of a pom since changed. This client hears the new ones.
        if (takenUp) project.reloadIfPomChanged();
        // With a client on it: what the first passes say, that client is who must hear it.
        if (opening.fresh()) {
            try {
                prepare(project);
            } catch (RuntimeException | LinkageError failed) {
                // Answered, or the client's open waits forever; half prepared is not open.
                attached.remove(channel);
                close(project);
                return new EditResult.Refused(dir.getFileName() + " could not be opened: " + said(failed));
            }
        }
        // A channel that ended while the project opened heard nothing and never will: let it go now.
        if (!channel.isOpen()) leave(channel);
        return new EditResult.Accepted(List.of());
    }

    /** An open asked for: the project, whether this open opened it, or why it is not open. */
    private record Opening(OpenProject project, boolean fresh, Optional<String> refused) {

        static Opening refused(String why) {
            return new Opening(null, false, Optional.of(why));
        }
    }

    /**
     * {@code dir} open, or why not; another open project stays open. The one asked for becomes the one the core's tools
     * act on ({@link #target}). On the opener's thread.
     */
    private Opening opened(Path dir) {
        // Every open comes here, whichever client or route asked: a plugin's folder of this PC is never one.
        Optional<String> owned = HostFolders.ownedByAPlugin(dir);
        if (owned.isPresent()) return Opening.refused(owned.get());
        if (ProjectKind.of(dir) == ProjectKind.PLUGIN) {
            return Opening.refused(dir.getFileName() + " is a plugin project, not a bot: Studio's plugin window looks "
                    + "at it (Request.PluginLook), the MCP's open_project opens it for plugin_engine.");
        }
        OpenProject already = opened.get(dir);
        if (already != null) {
            last(already);
            return new Opening(already, false, Optional.empty());
        }
        // The home plugins go first: a project binds its own, and none of theirs may write into it.
        if (homeBound) {
            homeBound = false;
            tools.homePlugins(List.of());
            PluginHost.unbind();
        }
        OpenProject project;
        // Shown before the bind: a thread a plugin starts as it is told of its project binds no set, and finds this
        // one. With another project open, that thread finds the newest (phase 1's ruling: the core's own threads bind
        // their set by PluginHost.in).
        PluginSet plugins = new PluginSet();
        PluginSet before = PluginHost.shown();
        PluginHost.show(plugins);
        try {
            project = OpenProject.open(dir, libraries, plugins);
        } catch (IOException | RuntimeException | LinkageError e) {
            // A LinkageError too, answered, or the opener waits forever (2026-11-10). The failed open unbound the
            // home plugins: bound again.
            PluginHost.show(opened.isEmpty() ? null : before);
            serveHome();
            return Opening.refused(said(e));
        }
        last(project);
        if (piloted == null || !pilot.busy()) pilotOn(project);
        project.watch(event -> {
            watch.feed().told(event, "project");
            heard(project, event);
        });
        return new Opening(project, true, Optional.empty());
    }

    /** {@code project} put last among the open ones: the one the core's tools act on. On the opener's thread. */
    private void last(OpenProject project) {
        Map<Path, OpenProject> now = new LinkedHashMap<>(opened);
        now.remove(project.directory());
        now.put(project.directory(), project);
        opened = Collections.unmodifiableMap(now);
    }

    /** The Remote Pilot's background follows {@code project}'s runs from now on. On the opener's thread. */
    private void pilotOn(OpenProject project) {
        if (project == piloted) return;
        // The other project's background mode goes with it: nothing would stop it once the pilot follows this one.
        if (piloted != null) pilot.stopBackground();
        piloted = project;
        pilot.background(project.background(pilot::refresh));
    }

    /**
     * A project just opened made whole: a holder a plugin brings and a value the fit moved or reset are said once, the
     * holders first, since a new parameter group is fitted like the others; then its tools are served. A plugin that
     * cannot write its holders leaves the project open without them, as Studio's open did.
     */
    private void prepare(OpenProject project) {
        try {
            project.createMissing();
        } catch (RuntimeException e) {
            System.err.println("[core] A plugin's missing values were not written: " + e);
        }
        project.fitParams();
        tools.own(project.directory(), project.bot());
        servePlugins(project);
    }

    /**
     * Why an open failed, in a sentence. A class that would not load is the core's own jars rebuilt under it (a dev
     * {@code mvn install}) when {@link CoreJars} sees one changed, else a library or plugin that doesn't fit the rest.
     */
    static String said(Throwable failure) {
        String message = failure.getMessage() == null ? failure.toString() : failure.getMessage();
        if (!(failure instanceof LinkageError)) return message;
        List<String> rebuilt = CoreJars.changed();
        if (!rebuilt.isEmpty()) {
            return "BotMaker's core can't load " + message + ": " + String.join(", ", rebuilt) + " was rebuilt since it "
                    + "started. quit_core (or closing Studio and every assistant using BotMaker) restarts it on them.";
        }
        return "a library or plugin of the bot doesn't fit the others: " + failure;
    }

    /** {@code project}'s bound plugins' tools, served by the core while no Studio serves them (2026-11-10). */
    private void servePlugins(OpenProject project) {
        tools.plugins(project.directory(), PluginTools.headless(JSON, project::plugins, () -> PluginHost.in(project.plugins(),
                () -> HostServices.forProject(project.config(), UiPort.NONE))));
    }

    private void leave(Channel channel) {
        OpenProject project = attached.remove(channel);
        if (project != null) closeIfLeft(project, channel);
    }

    private void closeIfLeft(OpenProject project, Channel channel) {
        if (!project.detach(channel)) return;
        if (opened.get(project.directory()) == project) {
            // No client is on it, so Studio shows it no more, though it may stay open.
            if (project.directory().equals(shown)) shown = null;
            if (held.contains(project) || kept.contains(project) && goes(project)) return;
            if (pilotNeeds(project)) {
                kept.add(project);
                return;
            }
            close(project);
            return;
        }
        closeQuietly(project);
    }

    /** Closes {@code project}; the other open ones stay. On the opener's thread, or the core's end. */
    private void close(OpenProject project) {
        Map<Path, OpenProject> now = new LinkedHashMap<>(opened);
        now.remove(project.directory(), project);
        opened = Collections.unmodifiableMap(now);
        held.remove(project);
        kept.remove(project);
        sessions.closed(project.directory());
        OpenProject next = target();
        // Its tools go first; the other open projects' stay.
        tools.own(project.directory(), null);
        tools.plugins(project.directory(), List.of());
        if (project == piloted) {
            // The pilot shows this project: it stops first, so no phone drives a project being closed.
            piloted = null;
            pilot.stop();
            pilot.stopBackground();
            pilot.background(null);
            if (next != null) pilotOn(next);
        }
        try {
            closeQuietly(project);
        } finally {
            // Another open project's set, else the process's own, which the home plugins bind into, whatever a
            // plugin's close threw.
            if (PluginHost.shown() == project.plugins() || next == null) {
                PluginHost.show(next == null ? null : next.plugins());
            }
        }
        serveHome();
    }

    /**
     * With no project open, the catalog's admin and trusted plugins bound and their tools served (2026-11-10): resolved
     * once on a thread of its own, since it may download them, and again while that found none (offline at start);
     * bound on the opener's, unless a project opened meanwhile. Only once {@link #serveHomePlugins} asked. On the
     * opener's thread.
     */
    private void serveHome() {
        if (!servesHome || !opened.isEmpty() || homeBound || opener.isShutdown()) return;
        if (home == null || home.isDone() && home.join().classpath().isEmpty()) {
            home = CompletableFuture.supplyAsync(HomePlugins::resolve, task -> {
                Thread thread = new Thread(task, "core-home-plugins");
                thread.setDaemon(true);
                thread.start();
            });
        }
        home.thenAccept(found -> inTurn(() -> {
            if (!opened.isEmpty() || homeBound) return;
            try {
                HomePlugins.bind(found);
                homeBound = true;
                homeSaid = found.said().isEmpty() ? List.of("none.") : found.said();
            } catch (RuntimeException | LinkageError e) {
                homeSaid = List.of("The catalog's plugins could not be bound: " + said(e));
                return;
            }
            // The set the home's plugins were bound in, whichever is shown when a tool is called.
            PluginSet bound = PluginHost.current();
            tools.homePlugins(PluginTools.headless(JSON, () -> bound, HomeServices::new));
        }));
    }

    private static void closeQuietly(OpenProject project) {
        try {
            project.close();
        } catch (IOException e) {
            System.err.println("Couldn't let " + project.directory().getFileName() + " go: " + e.getMessage());
        }
    }

    /** What {@code project} tells, for the core's run log; a kept run's end closes a project nobody is on. */
    private void heard(OpenProject project, CoreEvent event) {
        switch (event) {
            case CoreEvent.RunState state -> {
                switch (state.phase()) {
                    case COMPILING -> log.cleared();
                    case RUNNING -> log.started();
                    case ENDED -> {
                        log.stopped();
                        inTurn(this::letGo);
                    }
                    case PAUSED -> {
                    }
                }
            }
            // A client changed the libraries: the plugins were bound again, their tools with them.
            // On the opener's thread, as close: a close in between serves no closed project's tools.
            case CoreEvent.LibrariesResolved ignored -> inTurn(() -> {
                if (opened.get(project.directory()) == project) servePlugins(project);
            });
            // Only the MCP's own starts are waited for here; a client's is answered on its channel.
            case CoreEvent.RunsStarted started -> several.replace(started.asked(), Optional.of(started));
            case CoreEvent.RunOutput output -> log.output(output.text());
            // What the start says while it goes (its compile, a refusal): else a refused start reads as nothing.
            case CoreEvent.Status status when project.runningOne() ->
                    log.output("[BotMaker] " + status.message() + "\n");
            case CoreEvent.RunTraced traced -> log.trace(traced.traceLine());
            case CoreEvent.DebugSession session -> {
                switch (session.phase()) {
                    case STARTED -> log.debugging(true);
                    case FINISHED -> log.debugging(false);
                    case RESUMED -> {
                    }
                }
            }
            default -> {
            }
        }
    }

    /**
     * Each project kept for a run no longer, once none goes: closed when nobody is on it. All of them, as the one the
     * pilot serves may have waited for another's run. On the opener's thread.
     */
    private void letGo() {
        for (OpenProject project : List.copyOf(kept)) {
            if (opened.get(project.directory()) != project || goes(project) || pilotNeeds(project)) continue;
            // The keep was for that run: a later one is closed with its client.
            if (project.unattended() && !held.contains(project)) close(project);
            else kept.remove(project);
        }
    }

    /**
     * Whether closing {@code project} would cut the phones off a run they follow: the pilot stops with the project it
     * serves, while another bot is kept for its run, which may ask its questions of nobody else. On the opener's thread.
     */
    private boolean pilotNeeds(OpenProject project) {
        return project == piloted && pilot.busy()
                && kept.stream().anyMatch(other -> other != project && goes(other));
    }

    /**
     * {@code wanted} open and whole, in {@code keep} so that it outlives whoever else is on it; or why not. On the
     * opener's thread.
     */
    private Optional<String> openedWhole(Path wanted, Set<OpenProject> keep) {
        Opening opening = opened(wanted);
        if (opening.refused().isPresent()) return opening.refused();
        keep.add(opening.project());
        if (opening.fresh()) {
            try {
                prepare(opening.project());
            } catch (RuntimeException | LinkageError failed) {
                // Half prepared is not open: no file tools would act on it.
                close(opening.project());
                return Optional.of(wanted.getFileName() + " could not be opened: " + said(failed));
            }
        }
        return Optional.empty();
    }

    // ---- the core's own home and run tools (CoreHome.Host) ----

    @Override
    public String open(Path dir) {
        // Read here: the opener's thread is bound to no session.
        Optional<String> session = ServedTools.callingSession();
        Optional<Path> plugin = ProjectKind.pluginRepository(dir);
        if (plugin.isPresent()) return openPlugin(plugin.get(), session);
        Path wanted = dir.toAbsolutePath().normalize();
        Optional<String> refused = inTurnAwaited(() -> {
            // Held until the MCP closes it, whoever opened it first.
            Optional<String> why = openedWhole(wanted, held);
            if (why.isPresent()) return why;
            // In this turn: a close after it releases what the session holds.
            session.ifPresent(id -> sessions.opened(id, wanted));
            return Optional.<String>empty();
        });
        if (refused.isPresent()) throw new IllegalArgumentException(refused.get());
        List<Path> open = projectDirs();
        return openedAnswer(wanted, open, session.isPresent()) + staleNote();
    }

    /**
     * The plugin repository {@code wanted} open, held until {@code close_project}, and the calling session's own (plan
     * {@code 2026-12-19-plugin-project.md} phase 1). The bot tools refuse it ({@link #resolve}).
     */
    private String openPlugin(Path wanted, Optional<String> session) {
        Optional<String> refused = inTurnAwaited(() -> {
            if (!plugins.containsKey(wanted)) {
                OpenPlugin open;
                try {
                    open = OpenPlugin.open(wanted);
                } catch (IOException | RuntimeException e) {
                    return Optional.of(wanted.getFileName() + " could not be opened: " + said(e));
                }
                Map<Path, OpenPlugin> now = new LinkedHashMap<>(plugins);
                now.put(wanted, open);
                plugins = Collections.unmodifiableMap(now);
            }
            session.ifPresent(id -> sessions.opened(id, wanted));
            return Optional.<String>empty();
        });
        if (refused.isPresent()) throw new IllegalArgumentException(refused.get());
        return wanted.getFileName() + " is a plugin project, open in BotMaker's core: plugin_engine works on it, "
                + "the bot tools refuse it; name a bot by project for them, or open_project it again.";
    }

    /**
     * {@link Request.PluginLook}: the plugin opened when it is not, as {@code open_project} opens one, and the channel
     * told its view now and after each read until it ends.
     */
    private EditResult pluginLook(Channel channel, Request.PluginLook look) {
        try {
            Path repository = ProjectKind.pluginRepository(Path.of(look.plugin()).toAbsolutePath().normalize())
                    .orElseThrow(() -> new IllegalArgumentException(look.plugin() + " holds no plugin."));
            if (!plugins.containsKey(repository)) openPlugin(repository, Optional.empty());
            OpenPlugin plugin = plugin(repository).orElseThrow(() -> new IllegalArgumentException(
                    repository.getFileName() + " is not open."));
            AutoCloseable stop = plugin.watch(channel.id(), event -> channel.send(CoreJson.write(new Reply.Told(event))));
            channel.onClose(() -> {
                try {
                    stop.close();
                } catch (Exception ignored) {
                    // Nothing held that the channel's end did not let go.
                }
            });
            return new EditResult.Accepted(List.of());
        } catch (IllegalArgumentException refused) {
            return new EditResult.Refused(refused.getMessage());
        } catch (RuntimeException | LinkageError failed) {
            return new EditResult.Refused("The plugin could not be read: " + failed);
        }
    }

    /** {@link Request.PluginEdit} on the open plugin it names; refused when that plugin is not open. */
    private EditResult pluginEdit(Request.PluginEdit edit) {
        try {
            Path repository = ProjectKind.pluginRepository(Path.of(edit.plugin()).toAbsolutePath().normalize())
                    .orElseThrow(() -> new IllegalArgumentException(edit.plugin() + " holds no plugin."));
            return plugin(repository).map(p -> p.edit(edit.edits(), edit.seenVersion()))
                    .orElseGet(() -> new EditResult.Refused(repository.getFileName() + " is not open: look at it first."));
        } catch (IllegalArgumentException refused) {
            return new EditResult.Refused(refused.getMessage());
        } catch (RuntimeException | LinkageError failed) {
            return new EditResult.Refused("The edit could not be made: " + failed);
        }
    }

    /**
     * {@link Request.PluginTry} on the open plugin it names: the bot, when this core holds it open, is reloaded on its
     * own thread after each move, so the client showing it binds the plugin's new build.
     */
    private EditResult pluginTry(Request.PluginTry attempt) {
        try {
            Path repository = ProjectKind.pluginRepository(Path.of(attempt.plugin()).toAbsolutePath().normalize())
                    .orElseThrow(() -> new IllegalArgumentException(attempt.plugin() + " holds no plugin."));
            Optional<Path> bot = Optional.of(attempt.bot()).filter(b -> !b.isBlank())
                    .map(b -> Path.of(b).toAbsolutePath().normalize());
            return plugin(repository).map(p -> p.tryIn(bot, PluginTry.Installer.maven(), this::reloadBot))
                    .orElseGet(() -> new EditResult.Refused(repository.getFileName() + " is not open: look at it first."));
        } catch (IllegalArgumentException refused) {
            return new EditResult.Refused(refused.getMessage());
        } catch (RuntimeException | LinkageError failed) {
            return new EditResult.Refused("The try could not be made: " + failed);
        }
    }

    /**
     * {@link Request.PluginShowcase} on the open plugin it names: its showcase bot opened here, or loaded again when it
     * is open, then filled.
     */
    private EditResult pluginShowcase(Request.PluginShowcase asked) {
        try {
            Path repository = ProjectKind.pluginRepository(Path.of(asked.plugin()).toAbsolutePath().normalize())
                    .orElseThrow(() -> new IllegalArgumentException(asked.plugin() + " holds no plugin."));
            return plugin(repository).map(p -> p.showcase(Showcases.ofThisPc(), PluginTry.Installer.maven(),
                            this::showcaseBound))
                    .orElseGet(() -> new EditResult.Refused(repository.getFileName() + " is not open: look at it first."));
        } catch (IllegalArgumentException refused) {
            return new EditResult.Refused(refused.getMessage());
        } catch (RuntimeException | LinkageError failed) {
            return new EditResult.Refused("The showcase could not be made: " + failed);
        }
    }

    /** The showcase {@code ready} names, opened or loaded again on the plugin's new build, then filled. */
    private List<String> showcaseBound(Showcases.Ready ready) throws IOException {
        Path dir = ready.folder().toAbsolutePath().normalize();
        Optional<OpenProject> open = project(dir);
        OpenProject project;
        if (open.isPresent()) {
            project = open.get();
            EditResult reloaded = project.ask(new Request.Reload(0)).join();
            if (reloaded instanceof EditResult.Refused(String why)) throw new IOException(why);
        } else {
            // Opened as the MCP's open_project opens a bot: held, so no client's leaving closes it, and prepared. Its
            // plugin's close closes it.
            Opening opening = inTurnAwaited(() -> {
                Opening opened = opened(dir);
                if (opened.refused().isPresent()) return opened;
                held.add(opened.project());
                if (opened.fresh()) {
                    try {
                        prepare(opened.project());
                    } catch (RuntimeException | LinkageError failed) {
                        close(opened.project());
                        return Opening.refused(dir.getFileName() + " could not be opened: " + said(failed));
                    }
                }
                return opened;
            });
            if (opening.refused().isPresent()) throw new IOException(opening.refused().get());
            project = opening.project();
        }
        return Showcases.fill(project, ready);
    }

    /** The bot in {@code dir} resolved and bound again when it is open here, as its Reload plugins does. */
    private void reloadBot(Path dir) {
        project(dir).ifPresent(open -> open.ask(new Request.Reload(0)));
    }

    /** The open plugin project of {@code dir}. */
    Optional<OpenPlugin> plugin(Path dir) {
        return Optional.ofNullable(plugins.get(dir.toAbsolutePath().normalize()));
    }

    /** {@code plugin} closed and forgotten. On the opener's thread, and by {@link #close}. */
    private void close(OpenPlugin plugin) {
        Map<Path, OpenPlugin> now = new LinkedHashMap<>(plugins);
        now.remove(plugin.directory(), plugin);
        plugins = Collections.unmodifiableMap(now);
        sessions.closed(plugin.directory());
        try {
            plugin.close();
        } catch (IOException e) {
            System.err.println("[core] " + plugin.directory().getFileName() + "'s lock: " + e.getMessage());
        }
        // Its showcase goes with it, unless a client took it up or it runs.
        plugin.showcaseFolder().map(dir -> opened.get(dir.toAbsolutePath().normalize()))
                .filter(showcase -> showcase.unattended() && !showcase.running())
                .ifPresent(showcase -> {
                    held.remove(showcase);
                    showcase.drain();
                    close(showcase);
                });
    }

    private String openedAnswer(Path wanted, List<Path> open, boolean bySession) {
        if (bySession) {
            return wanted.getFileName() + " is open in BotMaker's core: your file and run tools act on it"
                    + (open.size() > 1 ? ", unless they name another by project." : ".");
        }
        if (open.size() > 1 && shown().isEmpty()) {
            return wanted.getFileName() + " is open in BotMaker's core beside " + names(open.stream()
                    .filter(each -> !each.equals(wanted)).toList()) + ": name it by project in each file and run tool.";
        }
        return wanted.getFileName() + " is open in BotMaker's core: the file and run tools act on it"
                + (open.size() > 1 ? " when they name it by project." : ".");
    }

    /**
     * One line when this core runs on jars rebuilt since: it is in use, or the call would have found it replaced, so
     * it says why it is not (2026-11-30).
     */
    private static String staleNote() {
        List<String> rebuilt = CoreJars.settledChanges();
        return rebuilt.isEmpty() ? "" : "\nThis core runs on jars rebuilt since it started (" + String.join(", ", rebuilt)
                + "); it is replaced once nothing uses it: quit_core, or close what holds it.";
    }

    /**
     * The folder of the project the core's run tools act on ({@link #called}).
     *
     * @throws IllegalArgumentException when several are open and none is named or shown
     */
    @Override
    public Optional<Path> projectDir() {
        Optional<Path> home = homeBot();
        if (home.isPresent()) return home;
        return Optional.ofNullable(called()).map(OpenProject::directory);
    }

    @Override
    public boolean notOpen() {
        return homeBot().isPresent();
    }

    @Override
    public RunRegistry registry() {
        return homeRuns.registry();
    }

    @Override
    public String runBot(List<String> pins) {
        Optional<Path> home = homeBot();
        if (home.isPresent()) {
            CoreEvent.RunsStarted started = startRuns(home.get(), SeveralAsk.pinned(1, SeveralAsk.How.START, pins),
                    UUID.randomUUID().toString());
            String name = home.get().getFileName().toString();
            if (started.runs().isEmpty()) throw new IllegalArgumentException(name + " did not start: " + started.words());
            return "Started " + name + " without opening it, run " + started.runs().getFirst().runId()
                    + ". read_trace and run_state with its run_id read it; stop with it ends it.";
        }
        return started("the bot", id -> new Request.Run(id, pins));
    }

    @Override
    public String runEntry(RunEntries.Declared entry, String arguments, List<String> pins) {
        return started(entry.title(), id -> new Request.RunEntry(id, entry.title(), entry.mainClass(), arguments,
                pins));
    }

    @Override
    public CoreEvent.RunsStarted runSeveral(SeveralAsk ask) {
        String token = UUID.randomUUID().toString();
        Optional<Path> home = homeBot();
        if (home.isPresent()) return startRuns(home.get(), ask, token);
        several.put(token, Optional.empty());
        Optional<CoreEvent.RunsStarted> started;
        try {
            asked(id -> new Request.RunSeveral(id, ask, token));
        } finally {
            // Told before its answer, and heard as it was told: in by now when it was told at all.
            started = several.remove(token);
        }
        return started.orElseThrow(() -> new IllegalArgumentException("The runs were stopped before they started."));
    }

    @Override
    public String stop() {
        Optional<Path> home = homeBot();
        if (home.isPresent()) {
            int stopped = homeRuns.stopAll(home.get());
            return stopped == 0 ? "None of this bot's runs goes." : "Stopped " + stopped
                    + (stopped == 1 ? " run" : " runs") + ". run_state says when they have ended.";
        }
        if (!log.busy()) return "Nothing runs.";
        boolean debugging = log.debugging();
        asked(debugging ? id -> new Request.Debugging(id, Request.Debugging.Step.STOP) : Request.Stop::new);
        return "Stopping. run_state says when it has.";
    }

    @Override
    public List<CoreEvent.InputAsked> asks() {
        OpenProject project = homeBot().isPresent() ? null : called();
        return project == null ? List.of() : project.asks().open();
    }

    @Override
    public Optional<String> answer(long id, String value) {
        OpenProject project = called();
        return project == null ? Optional.of("Open the bot to answer what its run asks.")
                : project.asks().answer(id, value);
    }

    @Override
    public void record(boolean on, CoreEvent.Recording.Look look) {
        asked(id -> new Request.Record(id, on, look));
    }

    @Override
    public CoreEvent.Recording recording() {
        OpenProject project = homeBot().isPresent() ? null : called();
        return project == null ? CoreHome.Host.super.recording() : project.recording();
    }

    private String started(String what, LongFunction<Request> request) {
        log.requested(what);
        try {
            asked(request);
        } catch (RuntimeException refused) {
            // A refused run names no later one.
            log.requested(null);
            throw refused;
        }
        return "Starting " + what + ". run_state says when it runs; read_trace what it does.";
    }

    /** {@code request} done on the project the core's tools act on; refused, saying why, when refused or none is open. */
    private void asked(LongFunction<Request> request) {
        OpenProject project = called();
        if (project == null) throw new IllegalArgumentException("No project is open: open_project opens one.");
        if (project.ask(request.apply(asks.incrementAndGet())).join() instanceof EditResult.Refused refused) {
            throw new IllegalArgumentException(refused.reason());
        }
    }

    /** The server that serves these projects, which {@code core_status} and {@code quit_core} ask; set once it runs. */
    void servedBy(CoreServer server) {
        this.server = server;
    }

    /**
     * From now on, with no project open, the catalog's plugins are bound and their tools served (2026-11-10): the
     * core's own process only, which {@link CoreMain} says; Studio's in-process core has Studio's plugins.
     */
    void serveHomePlugins() {
        inTurn(() -> {
            servesHome = true;
            serveHome();
        });
    }

    @Override
    public String coreStatus() {
        CoreServer serving = server;
        List<String> lines = new ArrayList<>();
        if (serving != null) {
            CoreServer.Info info = serving.info();
            lines.add("BotMaker's core " + info.version() + ", pid " + info.pid() + (info.ending() ? ", ending" : "")
                    + ".");
            lines.add(info.clients() == 0 ? "No Studio is attached." : "Studio is attached (" + info.clients()
                    + " window" + (info.clients() == 1 ? "" : "s") + ").");
            lines.add("Its dashboard, opened once within " + DashboardAccess.KEY_LIFE.toSeconds() + " s: "
                    + serving.dashboardLink());
        }
        List<OpenProject> open = List.copyOf(opened.values());
        if (open.isEmpty()) {
            lines.add("No project is open.");
        } else if (open.size() == 1) {
            lines.add(open.getFirst().directory().getFileName() + " is open" + (busy() ? ", and its bot runs." : "."));
        } else {
            lines.add("Open: " + String.join(", ", open.stream().map(each -> each.directory().getFileName()
                    + (each.running() ? " (its bot runs)" : "")).toList()) + ".");
            shown().ifPresent(folder -> lines.add("Studio shows: " + folder.getFileName() + "."));
        }
        if (open.isEmpty() && servesHome) {
            List<String> said = homeSaid;
            lines.add(said.isEmpty() ? "It is still getting the catalog's plugins."
                    : "With no project open, the catalog's plugins:\n  " + String.join("\n  ", said));
        }
        List<String> rebuilt = CoreJars.changed();
        lines.add(rebuilt.isEmpty() ? "Its jars are the ones it started on."
                : "Rebuilt since it started, so it may fail to load their classes: " + String.join(", ", rebuilt)
                + ". quit_core, and the next call starts a fresh core on them.");
        return String.join("\n", lines);
    }

    @Override
    public String quitCore(boolean force) {
        CoreServer serving = server;
        if (serving == null) throw new IllegalArgumentException("This core runs inside Studio: quit Studio instead.");
        return serving.quit(force, ServedTools.callingSession().orElse(null));
    }

    /**
     * Closes the project the call goes to ({@link #called}); unless {@code force}, not one another MCP session holds.
     */
    @Override
    public String closeProject(boolean keepRun, boolean force) {
        // The opener's thread carries no call: the call's project and session cross by hand.
        String session = ServedTools.callingSession().orElse(null);
        Path dir = ServedTools.calledOn().orElseGet(() -> {
            // A plugin project too: close_project closes either kind.
            ServedTools.Resolved on = resolveAny(null, session);
            if (on.refused() != null) throw new IllegalArgumentException(on.refused());
            return on.dir();
        });
        if (dir == null) throw new IllegalArgumentException("No project is open.");
        return inTurnAwaited(() -> {
            OpenPlugin plugin = plugins.get(dir);
            OpenProject project = opened.get(dir);
            if (project == null && plugin == null) throw new IllegalArgumentException(dir.getFileName() + " is not open.");
            if (!force && sessions.heldByOthers(session).contains(dir)) {
                throw new IllegalArgumentException("Another assistant session works on " + dir.getFileName()
                        + ": close it there, or with force.");
            }
            String words;
            if (plugin != null) {
                close(plugin);
                words = dir.getFileName() + " is closed.";
            } else {
                words = closed(project, keepRun);
            }
            sessions.released(session, dir);
            return words;
        });
    }

    /**
     * Closes the open project of {@code dir} that no client holds; with {@code keepRun} and its bot running, once that
     * run ends. The other open projects stay.
     */
    public String closeProject(Path dir, boolean keepRun) {
        Path wanted = dir.toAbsolutePath().normalize();
        return inTurnAwaited(() -> {
            OpenProject project = opened.get(wanted);
            if (project == null) throw new IllegalArgumentException(wanted.getFileName() + " is not open.");
            return closed(project, keepRun);
        });
    }

    /** {@code project} closed, or kept until its run ends, in words. On the opener's thread. */
    private String closed(OpenProject project, boolean keepRun) {
        String name = project.directory().getFileName().toString();
        if (!project.unattended()) throw new IllegalArgumentException("Studio holds " + name + ": close it there.");
        if (keepRun && project.running()) {
            // As a client's close keeping its run: the run's end closes it (heard).
            held.remove(project);
            kept.add(project);
            return name + " closes once its bot ends; stop ends it now.";
        }
        boolean ran = project.running();
        project.drain();
        close(project);
        return name + " is closed" + (ran ? ", and its bot stopped." : ".");
    }

    @Override
    public String reloadPlugins() {
        OpenProject project = called();
        if (project == null) throw new IllegalArgumentException("No project is open: open_project opens one.");
        asked(Request.Reload::new);
        // LibrariesResolved queued the plugins' tools in turn before the reload answered: served once this turn runs.
        if (inTurnAwaited(() -> opened.get(project.directory()) != project)) {
            throw new IllegalArgumentException(project.directory().getFileName() + " closed during the reload.");
        }
        return project.directory().getFileName() + "'s libraries are resolved again and its plugins bound again.";
    }

    @Override
    public void linkBot(String bot, String version, String name) {
        asked(id -> new Request.LinkBot(id, bot, version, name == null ? "" : name));
    }

    @Override
    public void unlinkBot(String name) {
        asked(id -> new Request.UnlinkBot(id, name));
    }

    private static void answer(Channel channel, long id, EditResult result) {
        channel.send(CoreJson.write(new Reply.Answer(id, result)));
    }

    /** Closes every open project, whoever is attached; the core is ending. */
    @Override
    public void close() {
        opener.shutdownNow();
        try {
            // An open or close under way finishes first: the closes below change the same map.
            if (!opener.awaitTermination(5, TimeUnit.SECONDS)) System.err.println("[core] An open was still going.");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        attached.clear();
        for (OpenProject project : List.copyOf(opened.values()).reversed()) close(project);
        for (OpenPlugin plugin : List.copyOf(plugins.values())) close(plugin);
        PluginHost.show(null);
        // The home plugins' jars stay open while bound, which on Windows keeps them from being replaced.
        if (homeBound) {
            homeBound = false;
            PluginHost.unbind();
        }
        pilot.close();
        pickers.close();
        log.close();
    }
}
