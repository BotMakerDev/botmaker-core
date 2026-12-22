// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.server;

import com.botmaker.bot.Coordinate;
import com.botmaker.bot.calls.CalledBot;
import com.botmaker.core.CoreJson;
import com.botmaker.core.calls.CallLinks;
import com.botmaker.core.calls.CalledBots;
import com.botmaker.core.calls.LinkedLibraries;
import com.botmaker.core.assist.AssistTurn;
import com.botmaker.core.assist.LiveBot;
import com.botmaker.core.config.AppPaths;
import com.botmaker.core.edit.CoreEditor;
import com.botmaker.core.edit.EditWorkspace;
import com.botmaker.core.edit.TypeCatalog;
import com.botmaker.java.index.BotIndex;
import com.botmaker.java.index.nav.Refactor;
import com.botmaker.core.edit.EditResult;
import com.botmaker.core.edit.HistoryStep;
import com.botmaker.core.event.CoreEvent;
import com.botmaker.core.events.EventBus;
import com.botmaker.core.events.FileEdit;
import com.botmaker.core.index.TypeSummaryManager;
import com.botmaker.core.parser.EditorOutput;
import com.botmaker.core.pilot.Pilot;
import com.botmaker.core.pilot.PilotBackground;
import com.botmaker.core.pilot.PilotBots;
import com.botmaker.core.pilot.PilotRuns;
import com.botmaker.core.pilot.RegistryRuns;
import com.botmaker.core.parser.refactor.FunctionRestore;
import com.botmaker.core.plugin.DevReloads;
import com.botmaker.core.plugin.HostHistory;
import com.botmaker.core.plugin.HostPluginValues;
import com.botmaker.core.plugin.HostRuns;
import com.botmaker.core.plugin.HostServices;
import com.botmaker.core.plugin.PluginHost;
import com.botmaker.core.plugin.PluginSet;
import com.botmaker.core.plugin.PluginWrite;
import com.botmaker.core.plugin.WriteSteps;
import com.botmaker.plugin.api.StudioServices;
import com.botmaker.plugin.api.run.DevReload;
import com.botmaker.plugin.api.run.RunEntry;
import com.botmaker.plugin.api.run.ViewedRun;
import com.botmaker.plugin.host.LoadedPlugin;
import com.botmaker.plugin.host.PluginCoordinate;
import com.botmaker.shared.platform.DesktopNotice;
import com.botmaker.core.project.ProjectConfig;
import com.botmaker.core.project.ProjectFile;
import com.botmaker.core.project.ProjectMode;
import com.botmaker.core.project.ProjectOpenMigrations;
import com.botmaker.core.project.ProjectRepair;
import com.botmaker.core.project.ProjectState;
import com.botmaker.core.project.ProjectTemplate;
import com.botmaker.core.project.ProjectWrites;
import com.botmaker.core.project.StudioProjectSettings;
import com.botmaker.core.project.vcs.ProjectVcs;
import com.botmaker.core.run.AskAnswers;
import com.botmaker.core.run.CodeExecutionService;
import com.botmaker.core.run.DebuggingService;
import com.botmaker.core.project.params.BotEnums;
import com.botmaker.core.project.params.BotMarks;
import com.botmaker.core.project.params.SharedGroups;
import com.botmaker.core.run.RunCheck;
import com.botmaker.core.run.variant.Variants;
import com.botmaker.core.run.values.BotValuesFit;
import com.botmaker.core.runview.RunCapture;
import com.botmaker.core.runview.RunRecorder;
import com.botmaker.core.runview.RunRoutes;
import com.botmaker.core.runview.RunViews;
import com.botmaker.core.pilot.SideViews;
import com.botmaker.core.run.RunEntries;
import com.botmaker.core.run.RunTelemetry;
import com.botmaker.core.run.claims.PooledRuns;
import com.botmaker.core.run.claims.RunRegistry;
import com.botmaker.core.run.claims.SeveralRuns;
import com.botmaker.core.run.claims.SeveralAsk;
import com.botmaker.core.run.debug.DebugSnapshot;
import com.botmaker.core.run.debug.DebugView;
import com.botmaker.core.run.debug.FollowPacer;
import com.botmaker.core.run.trial.TrialAsk;
import com.botmaker.cli.bmk.BotJson;
import com.botmaker.core.sharing.Advisories;
import com.botmaker.core.sharing.CatalogClient;
import com.botmaker.core.sharing.UnpackedBots;
import com.botmaker.core.services.BotSources;
import com.botmaker.core.runtime.JavacRelease;
import com.botmaker.core.services.ContractDependency;
import com.botmaker.core.services.EditorCompanions;
import com.botmaker.core.services.MavenService;
import com.botmaker.core.services.ProgressReporter;
import com.botmaker.java.edit.palette.BlockType;
import com.botmaker.java.types.ProjectAnalyzer;
import org.eclipse.jdt.core.dom.CompilationUnit;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;

/**
 * A project open in the core's process, with the clients attached to it: its state, its editor and its
 * {@link ProjectLock}. Every ask runs on the project's one thread, the one that owns its {@link ProjectState}, in the
 * order the asks arrived, so two clients editing one method are served one after the other: the second edit lands on
 * what the first left, or is refused saying why.
 *
 * <p>Each accepted change of the open file is written to disk as it lands, so a core that is killed loses nothing, and
 * the sources are read from disk before each ask: disk is where every client's change is. The open-time writes
 * (the remotes' names, the contract's dependency, a plugin's editor libraries) are the core's since phase 10a1.
 */
public final class OpenProject implements AutoCloseable {

    /** What a project's libraries are and what is bound from them: Maven's and the plugin host's, or a test's. */
    public interface Libraries {
        /**
         * The project's libraries, resolved after the writes its pom may need; {@code state} holds its sources. What
         * did not resolve is in the resolution's problems, and a pom that cannot be read at all throws.
         */
        MavenService.Resolution resolve(ProjectConfig config, ProjectState state) throws IOException;

        /** The analyzer the editor resolves types with, over the project's {@code state}. */
        ProjectAnalyzer analyzer(List<String> classpath, ProjectState state);

        /** Binds the plugins the project's own jars declare, as Studio binds them on its open. */
        void bind(ProjectConfig config, List<String> classpath);

        /** Lets the plugins go when the project closes. */
        void unbind();

        /** Brings {@code analyzer}'s type index up to the libraries' new {@code classpath}. */
        void reindex(ProjectAnalyzer analyzer, List<String> classpath);

        /**
         * The project's pom, resolved by Maven, after the writes it may need: the contract declared for a bot whose
         * source imports it, a declared plugin's editor libraries the pom lost put back (never in a bot opened
         * read-only), and, once everything resolved, the contract's entry put right for the bot's imports (dropped
         * when a plugin brings it again; Studio's {@code LibraryService} did it until phase 10c). The plugins are
         * bound by the plugin host, in this process.
         */
        Libraries MAVEN = new Libraries() {
            @Override
            public MavenService.Resolution resolve(ProjectConfig config, ProjectState state) throws IOException {
                MavenService.Resolution resolution = resolved(config);
                try {
                    if (ContractDependency.ensureFor(config, state, resolution.jars())) resolution = resolved(config);
                } catch (IOException | RuntimeException e) {
                    System.err.println("Warning: Could not declare the plugin contract: " + e.getMessage());
                }
                if (state.isReaderMode()) return resolution;
                try {
                    if (EditorCompanions.restore(config.projectPath(), resolution.jars(), ProgressReporter.NONE)) {
                        resolution = resolved(config);
                    }
                } catch (IOException | RuntimeException e) {
                    System.err.println("Warning: Could not restore a plugin's editor libraries: " + e.getMessage());
                }
                // Only after a complete resolve: a jar that failed to download is not a plugin gone, and an entry
                // written then would outlive it and pin the contract once it came back.
                if (!resolution.problems().isEmpty()) return resolution;
                try {
                    if (ContractDependency.reconcile(config.projectPath(), ContractDependency.usedBy(config, state),
                            resolution.jars())) {
                        resolution = resolved(config);
                    }
                } catch (IOException | RuntimeException e) {
                    System.err.println("Could not put the plugin contract right in pom.xml: " + e.getMessage());
                }
                return resolution;
            }

            private static MavenService.Resolution resolved(ProjectConfig config) throws IOException {
                MavenService.Resolution resolution;
                try {
                    resolution = MavenService.resolve(config.projectPath(), ProgressReporter.NONE);
                } catch (RuntimeException e) {
                    throw new IOException("Couldn't resolve the bot's libraries: " + e.getMessage(), e);
                }
                // The library-bots it links, compiled against its jars (plan params-variants phase 5h).
                List<String> jars = new ArrayList<>(resolution.jars());
                List<String> problems = new ArrayList<>(resolution.problems());
                try {
                    jars.addAll(LinkedLibraries.classpath(config.projectPath(), resolution.jars()));
                } catch (IOException | RuntimeException e) {
                    problems.add(e.getMessage());
                }
                return new MavenService.Resolution(jars, problems);
            }

            @Override
            public ProjectAnalyzer analyzer(List<String> classpath, ProjectState state) {
                return new ProjectAnalyzer(TypeSummaryManager.buildOrLoad(classpath), state);
            }

            @Override
            public void bind(ProjectConfig config, List<String> classpath) {
                PluginHost.bind(classpath, HostServices.forProject(config),
                        StudioProjectSettings.devModeIn(config.projectPath()));
            }

            @Override
            public void unbind() {
                PluginHost.unbind();
            }

            @Override
            public void reindex(ProjectAnalyzer analyzer, List<String> classpath) {
                if (analyzer.libraryIndex() instanceof TypeSummaryManager index) index.refresh(classpath);
            }
        };
    }

    /** How long a close waits for the asks already sent. */
    private static final Duration CLOSE_WAIT = Duration.ofSeconds(30);

    private final ProjectConfig config;
    private final ProjectState state;
    private final ProjectLock lock;
    private final Libraries libraries;
    /** This project's plugins, bound apart from any other open project's; its threads ask them first. */
    private final PluginSet plugins;
    private final ExecutorService owner;
    private final Set<Channel> clients = new CopyOnWriteArraySet<>();
    /** Hears every event the clients hear, a client or none ({@link Projects}: the core's run log, a kept run's end). */
    private volatile Consumer<CoreEvent> watcher = event -> { };
    /** Where what steers a run is done: never behind an ask the owner is busy with ({@link Request.Control}). */
    private final ExecutorService control;
    /** How many stops have arrived, counted as they arrive: see {@link #ask}. */
    private final AtomicLong stops = new AtomicLong();
    private final ProjectAnalyzer analyzer;
    private final CoreEditor editor;
    private final CodeExecutionService execution;
    private final DebuggingService debugger;
    /** The plugins' values, which write the bot: every plugin write, a client's or this process's, lands on them. */
    private final HostPluginValues values;
    /** What this process's plugins are told of a run. */
    private final HostRuns runs;
    /** The companions of the entry that runs: this process alone starts them, one set per run. */
    private final RunEntries.Companions companions;
    /** What the Remote Pilot shows: the plugins' views, one set per run and one while none goes. */
    private final RunViews views;
    /** Records a run as a video of what {@link #views} show. */
    private final RunRecorder recorder;
    /** Each live run that waits on its user, shown on this computer's desktop; taken back when it waits no more or ends. */
    private final WaitNotices notices = new WaitNotices(WaitNotices.Desk.of(DesktopNotice.ofThisDesktop()),
            () -> RunRegistry.ofThisPc().live(), RunRegistry.ofThisPc().folder()).polling();
    /** The plugins whose status this project's run told, by run id: each is told none at the run's end. */
    private final Map<String, Set<String>> toldStatuses = new ConcurrentHashMap<>();
    /**
     * The run's questions open now, by id, which the Remote Pilot shows; and those answered, which no second answer
     * reaches. Both guarded by {@link #openAsks}, cleared at the run's end.
     */
    private final Map<Long, CoreEvent.InputAsked> openAsks = new LinkedHashMap<>();
    private final Set<Long> answeredAsks = new HashSet<>();
    /** The thread {@link #owner} runs on, so a write made on it is not queued behind itself. */
    private volatile Thread ownerThread;
    /** The batch open now and how many opened it, on the owner thread; null when none is ({@link Request.Batch}). */
    private WriteSteps.Held batch;
    private int batchDepth;
    /** A together runs on the owner thread: each write's redraw waits for its end ({@link #together}). */
    private boolean redrawHeld;
    private boolean redrawAsked;
    private volatile MavenService.Resolution resolution;
    /** The {@code pom.xml} {@link #resolution} comes from. On the project's thread once it is open. */
    private String resolvedPom;

    private OpenProject(ProjectConfig config, ProjectState state, ProjectLock lock, Libraries libraries,
                        PluginSet plugins, ProjectAnalyzer analyzer, MavenService.Resolution resolution) {
        this.config = config;
        this.state = state;
        this.lock = lock;
        this.libraries = libraries;
        this.plugins = plugins;
        this.analyzer = analyzer;
        this.resolution = resolution;
        this.resolvedPom = pomText();
        // Each thread asks this project's plugins for its whole life, whichever project another thread shows.
        this.owner = Executors.newSingleThreadExecutor(work -> {
            Thread thread = new Thread(() -> PluginHost.in(plugins, work), "core-project-" + config.projectName());
            thread.setDaemon(true);
            ownerThread = thread;
            return thread;
        });
        this.control = Executors.newSingleThreadExecutor(work -> {
            Thread thread = new Thread(() -> PluginHost.in(plugins, work), "core-control-" + config.projectName());
            thread.setDaemon(true);
            return thread;
        });
        this.editor = new CoreEditor(config, state, new Said(), analyzer, this::changed);
        // A run's check: the parameters' ids (2026-12-04); the rest javac judges.
        RunTelemetry.Listener telemetry = RunTelemetry.told(this::tell);
        RunCheck ids = () -> BotMarks.refusal(PluginHost.in(plugins,
                        () -> BotMarks.check(config, state, PluginHost.plugins())))
                .map(words -> new RunCheck.Verdict(Optional.empty(), Optional.of(words)))
                .orElse(RunCheck.Verdict.PASS);
        this.execution = new CodeExecutionService(config, state, ids, this::tell, telemetry,
                this::sourcesWritten);
        this.debugger = new DebuggingService(state, config, execution, EventBus.UiThread.INLINE, new ToldDebug(),
                this::tell, telemetry);
        // The plugins of this process reach the project as Studio's did (plan phase 10c): their writes, a client's
        // too, land on the project's thread; a run, the history and the run properties are this project's.
        HostServices services = HostServices.forProject(config);
        this.companions = RunEntries.Companions.bound(services);
        this.views = RunViews.bound(services, owner, () -> { });
        this.recorder = new RunRecorder(RunCapture.of(), () -> RunRoutes.of(config.resourcesRoot(), views),
                views::paint, AppPaths.recordings(config.projectPath().getFileName().toString()), this::tell);
        // The runs this core starts beside the bot are shown with this project's services, on its thread.
        SideViews.ofThisCore().serve(plugins, services, owner);
        this.values =HostPluginValues.writing(config, state, services, new PluginEdits());
        // Installed in this project's set, so a plugin of another open project reaches its own.
        this.runs = PluginHost.in(plugins, () -> {
            HostPluginValues.installForwarding(config, state, services, this::written);
            HostHistory.install(new PluginHistory());
            DevReloads.install(new PluginReloads());
            return HostRuns.install(new PluginRuns(), execution::runningBotPid, new RunProperties());
        });
        // The core shows no window, so a watch of a run here hears its telemetry only (2026-12-15).
        String bot = SeveralRuns.bot(config.projectPath());
        if (runs != null) runs.serveGoing(() -> HostRuns.going(RunRegistry.ofThisPc().live(), bot), null, null);
    }

    /**
     * Opens the project in {@code dir}: takes its lock, reads its sources and settings, resolves its libraries and binds
     * its plugins. No file is open until a client shows one.
     *
     * @throws ProjectLock.Held when another core holds the project
     */
    public static OpenProject open(Path dir, Libraries libraries) throws IOException {
        return open(dir, libraries, new PluginSet());
    }

    /**
     * {@link #open(Path, Libraries)}, binding its plugins into {@code plugins}: a host that shows the set before the
     * bind lets a thread a plugin starts while told of its project find it.
     */
    public static OpenProject open(Path dir, Libraries libraries, PluginSet plugins) throws IOException {
        ProjectConfig config = ProjectConfig.forDirectory(dir);
        ProjectLock lock = ProjectLock.take(config.projectPath());
        boolean bound = false;
        try {
            // The remotes' git names first: what reads origin and upstream reads them so (2026-10-25).
            try {
                new ProjectVcs(config.projectPath()).adoptRemoteNames();
            } catch (IOException e) {
                System.err.println("Warning: " + e.getMessage());
            }
            ProjectState state = new ProjectState();
            state.setSavedByCore(true);
            state.setSourcePath(config.sourceRoot());
            state.setReaderMode(ProjectMode.isReader(config.projectPath()));
            state.setLevel(JavacRelease.level(config.projectPath()));
            StudioProjectSettings settings = StudioProjectSettings.read(config.studioRoot());
            state.setSettings(settings);
            state.setTemplate(settings.template() != null ? settings.template()
                    : ProjectRepair.looksLikeGameBot(config) ? ProjectTemplate.GAME_BOT : ProjectTemplate.EMPTY);
            // The open-time passes, here since plan phase 10d: before the sources are read, so no file is held yet
            // that a pass could rewrite behind it.
            state.setOpenReport(ProjectOpenMigrations.run(config, state, (now, before) -> { }));
            readSources(config.sourceRoot()).forEach(state::addFile);
            MavenService.Resolution resolution;
            try {
                resolution = libraries.resolve(config, state);
            } catch (IOException e) {
                // A pom that does not resolve still opens, so the user can repair it; Studio says what failed.
                System.err.println("Warning: " + e.getMessage());
                resolution = new MavenService.Resolution(List.of(), List.of(e.getMessage()));
            }
            List<String> classpath = resolution.jars();
            state.setResolvedClasspath(classpath);
            PluginHost.in(plugins, () -> libraries.bind(config, classpath));
            bound = true;
            // What keeps the parameters from running, said once the plugins' marks are known.
            BotMarks.refusal(PluginHost.in(plugins, () -> BotMarks.check(config, state, PluginHost.plugins())))
                    .ifPresent(words -> state.setOpenReport(Stream.concat(state.openReport().stream(),
                            Stream.of(words)).toList()));
            List<String> fitted = PluginHost.in(plugins,
                    () -> BotValuesFit.fit(config, state, PluginHost.plugins()));
            state.setOpenReport(Stream.concat(state.openReport().stream(), fitted.stream()).toList());
            // Built in its set: the services, views and companions it makes answer for this project's plugins.
            MavenService.Resolution resolved = resolution;
            return PluginHost.in(plugins, () -> new OpenProject(config, state, lock, libraries, plugins,
                    libraries.analyzer(classpath, state), resolved));
        } catch (IOException | RuntimeException | LinkageError e) {
            // A LinkageError too (a jar rebuilt under the core, a plugin built for another contract): the core lives
            // on, so the lock and the bind go with the failed open.
            try {
                if (bound) PluginHost.in(plugins, libraries::unbind);
            } finally {
                lock.close();
            }
            throw e;
        }
    }

    public Path directory() {
        return config.projectPath();
    }

    /** This project's bound plugins, which its own threads ask and {@link Projects} shows while it is open. */
    public PluginSet plugins() {
        return plugins;
    }

    /** The project's folders and pom, what a plugin's services are made over. */
    public ProjectConfig config() {
        return config;
    }

    /** What {@link #filled} does with the project's plugin values and services, its plugins bound. */
    @FunctionalInterface
    interface Fill<T> {
        T fill(HostPluginValues values, StudioServices services);
    }

    /**
     * {@code fill} on the project's thread with its plugins bound, its sources read again after (plan
     * {@code 2026-12-19-plugin-window-guidance.md} phase 7, the showcase bot filled with what its plugin declares).
     */
    <T> T filled(Fill<T> fill) {
        return onOwner(() -> touching(() -> PluginHost.in(plugins,
                () -> fill.fill(values, HostServices.forProject(config)))), Duration.ofMinutes(2));
    }

    /** On open, the generated {@code Bots.java} follows the pom's bot links; why it could not, or empty. */
    Optional<String> fitParams() {
        return execution.fitParams();
    }

    private Optional<String> fitParams(Optional<String> before) {
        return execution.fitParams(before);
    }

    /**
     * On open, every bound plugin's holder the project lacks is written, and a plugin's parameter kept as it declares
     * it (2026-09-26; Studio's until phase 10c). Never over a file, never in a bot opened read-only.
     */
    void createMissing() {
        onOwner(() -> touching(values::missing));
    }

    /** Attaches {@code channel}: it hears every change from now on, starting with what the libraries resolved to. */
    void attach(Channel channel) {
        clients.add(channel);
        MavenService.Resolution resolved = resolution;
        channel.send(CoreJson.write(new Reply.Told(new CoreEvent.LibrariesResolved(resolved.jars(),
                resolved.problems()))));
        channel.send(CoreJson.write(new Reply.Told(new CoreEvent.Opened(state.openReport()))));
        // A bot kept running, or started through the MCP, is this client's to see and stop too (plan phase 11).
        // Before its process exists the run still compiles; RUNNING follows when it starts.
        if (execution.isRunning()) {
            OptionalLong pid = execution.runningBotPid();
            CoreEvent.RunState.Phase phase = pid.isPresent() ? CoreEvent.RunState.Phase.RUNNING
                    : CoreEvent.RunState.Phase.COMPILING;
            channel.send(CoreJson.write(new Reply.Told(new CoreEvent.RunState(phase, ""))));
            pid.ifPresent(id -> channel.send(CoreJson.write(new Reply.Told(new CoreEvent.RunProcess(id)))));
        }
    }

    /** What runs now with its companions, and their class names: the dashboard's Runs and Companions. */
    Optional<String> runningTitle() {
        return companions.runningTitle();
    }

    /** The plugins' views, which the Remote Pilot asks what to show. */
    RunViews views() {
        return views;
    }

    /** This project's Background mode; {@code changed} is called when what a client shows of it differs. */
    PilotBackground background(Runnable changed) {
        return new PilotBackground(views, config.resourcesRoot(), changed);
    }

    /**
     * What the Remote Pilot shows and drives of this project, and what it does beside it.
     *
     * @param others the views of the run by this id of another open bot
     * @param asks   what the runs of every open bot ask
     * @param bots   the bots of this PC a phone may start
     */
    Pilot.Served served(Function<String, Optional<RunViews>> others, PilotRuns.Asks asks, PilotBots bots) {
        PilotRuns live = new RegistryRuns(RunRegistry.ofThisPc(), execution::runningBotPid,
                id -> SideViews.ofThisCore().of(id).or(() -> others.apply(id)), asks);
        return new Pilot.Served(runs, views, config.resourcesRoot(), live, bots);
    }

    /** What the plugins show of the run {@code runId}, when it is this project's own. */
    Optional<RunViews> viewsOf(String runId) {
        return Optional.ofNullable(viewedRun()).filter(run -> run.id().equals(runId)).map(run -> views);
    }

    /**
     * Waits until the run just asked for goes, its compile included, and answers its id in the run registry.
     *
     * @throws IllegalArgumentException with why it does not go
     */
    String awaitRun() {
        boolean ran = false;
        while (execution.isRunning()) {
            ViewedRun run = viewedRun();
            if (run != null) return run.id();
            ran |= execution.runningBotPid().isPresent();
            try {
                Thread.sleep(RUN_POLL.toMillis());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalArgumentException("Interrupted while the bot started.");
            }
        }
        throw new IllegalArgumentException(ran ? "It ended as soon as it started." : lastStatus);
    }

    private static final Duration RUN_POLL = Duration.ofMillis(50);
    /** The last {@link CoreEvent.Status} told: why a run that was asked for does not go. */
    private volatile String lastStatus = "It did not start.";

    /** What this project's run asks now, and its answer from the phone or a tool: the first answer wins. */
    PilotRuns.Asks asks() {
        return new PilotRuns.Asks() {
            @Override
            public List<CoreEvent.InputAsked> open() {
                synchronized (openAsks) {
                    return List.copyOf(openAsks.values());
                }
            }

            @Override
            public Optional<String> answer(long id, String value) {
                EditResult result = steer(new Request.Answer(0, id, value));
                return result instanceof EditResult.Refused refused ? Optional.of(refused.reason())
                        : Optional.empty();
            }
        };
    }

    /** Why a second answer to one ask is refused. */
    static final String ANSWERED_ELSEWHERE = "Answered elsewhere already.";

    /** The open project's run as the registry names it, for the views built when it starts; {@code null} until named. */
    private ViewedRun viewedRun() {
        OptionalLong pid = execution.runningBotPid();
        if (pid.isEmpty()) return null;
        return RunRegistry.ofThisPc().live().stream().filter(run -> run.pid() == pid.getAsLong())
                .map(run -> new ViewedRun(run.runId(), run.bot())).findFirst().orElse(null);
    }

    /** How the recording of a run stands, with the last video saved. */
    CoreEvent.Recording recording() {
        return recorder.last();
    }

    List<String> companionsGoing() {
        return companions.going();
    }

    boolean devMode() {
        return StudioProjectSettings.devModeIn(config.projectPath());
    }

    /** {@code watcher} hears every event from now on. */
    void watch(Consumer<CoreEvent> watcher) {
        this.watcher = watcher;
    }

    /** Whether a run is asked for and has not ended, its compile included. */
    boolean running() {
        return execution.isRunning() || execution.severalGoing();
    }

    /** Whether one run (not several) was asked for and has not ended, its compile included. */
    boolean runningOne() {
        return execution.isRunning();
    }

    /** Whether no client is attached. */
    boolean unattended() {
        return clients.isEmpty();
    }

    /**
     * Detaches {@code channel}; true when no client is left. A batch still open ends: its client may be the one that
     * left, and a batch nobody ends would make every later write part of it.
     */
    boolean detach(Channel channel) {
        clients.remove(channel);
        try {
            owner.execute(() -> {
                while (batch != null) closeBatch();
            });
        } catch (RejectedExecutionException closed) {
            // Closing: what the batch wrote is on disk already.
        }
        return clients.isEmpty();
    }

    /** {@code request} done on the project's thread, after every ask that came before it; refused once it closed. */
    CompletableFuture<EditResult> ask(Request request) {
        long stopsBefore = stops.get();
        if (request instanceof Request.Stop
                || request instanceof Request.Debugging debugging && debugging.step() == Request.Debugging.Step.STOP) {
            stops.incrementAndGet();
        }
        if (request instanceof Request.RunSeveral several) {
            // Several runs of the bot: no companion serves them, whatever an earlier ask left.
            companions.asked(null, execution.isRunning());
            return runSeveral(several, stopsBefore);
        }
        try {
            return CompletableFuture.supplyAsync(() -> {
                try {
                    if (request instanceof Request.Control steer) return steer(steer);
                    // A stop goes straight past what still waits its turn here, so a run it overtook does not start.
                    return startsABot(request) && stops.get() != stopsBefore ? stoppedBeforeItStarted(request)
                            : answer(request);
                } catch (RuntimeException e) {
                    return new EditResult.Refused("The core could not do that: " + e);
                }
            }, request instanceof Request.Control ? control : owner);
        } catch (RejectedExecutionException closed) {
            return CompletableFuture.completedFuture(new EditResult.Refused("The project was closed."));
        }
    }

    /** Waits until every ask that came before this has been done. */
    void drain() {
        try {
            CompletableFuture.runAsync(() -> { }, owner).join();
        } catch (RejectedExecutionException | CompletionException closed) {
            // Closed already: nothing is left to do.
        }
    }

    /**
     * The sources and settings as disk has them, since something other than this core may have written them (a client's
     * new, renamed or restored class, a plugin, a settings window): an edit landing on an older text would overwrite that
     * write, and a call migration would miss a new class's callers. Every client hears of a new text of the open file.
     */
    private void readDiskAgain() {
        try {
            state.setSettings(StudioProjectSettings.read(config.studioRoot()));
        } catch (RuntimeException e) {
            // Settings that cannot be read: the last ones stand.
        }
        List<ProjectFile> onDisk;
        try {
            onDisk = readSources(config.sourceRoot());
        } catch (IOException e) {
            return; // What was last read stands, and the edit's save says what is wrong.
        }
        ProjectFile active = state.getActiveFile();
        Set<Path> seen = new HashSet<>();
        List<String> others = new ArrayList<>();
        for (ProjectFile read : onDisk) {
            seen.add(read.getPath());
            Optional<ProjectFile> known = state.getFile(read.getPath());
            if (known.isEmpty()) {
                state.addFile(read);
                others.add(named(read.getPath()));
            } else if (!read.getContent().equals(known.get().getContent())) {
                known.get().setContent(read.getContent());
                known.get().setAst(null);
                if (known.get() == active) openFileRead();
                else others.add(named(read.getPath()));
            }
        }
        for (ProjectFile file : List.copyOf(state.getAllFiles())) {
            if (file != active && !seen.contains(file.getPath())) {
                state.removeFile(file.getPath());
                others.add(named(file.getPath()));
            }
        }
        if (!others.isEmpty()) tell(new CoreEvent.SourcesChanged(others));
    }

    /** {@code file} as the protocol names it: its path below the source root, with forward slashes. */
    private String named(Path file) {
        return config.sourceRoot().relativize(file).toString().replace(File.separatorChar, '/');
    }

    /** A fit or a run wrote to disk: read back in turn, and every client told. Nothing once the project closed. */
    private void sourcesWritten() {
        try {
            owner.execute(() -> {
                try {
                    readDiskAgain();
                } catch (RuntimeException e) {
                    System.err.println("Couldn't read the bot's sources again: " + e);
                }
            });
        } catch (RejectedExecutionException closed) {
            // Closing: nobody is left to tell, and the next open reads the disk.
        }
    }

    /** The libraries resolved again, in turn, when {@code pom.xml} is not the one they come from; clients are told. */
    void reloadIfPomChanged() {
        try {
            owner.execute(() -> {
                if (Objects.equals(resolvedPom, pomText())) return;
                try {
                    readDiskAgain();
                    if (reload() instanceof EditResult.Refused(String why)) {
                        System.err.println("Couldn't resolve the changed pom: " + why);
                    }
                } catch (RuntimeException | LinkageError e) {
                    System.err.println("Couldn't resolve the changed pom: " + e);
                }
            });
        } catch (RejectedExecutionException closed) {
            // Closing: the next open resolves it.
        }
    }

    /** The text of the bot's {@code pom.xml}; null when it cannot be read. */
    private String pomText() {
        try {
            return Files.readString(config.projectPath().resolve("pom.xml"));
        } catch (IOException unreadable) {
            return null;
        }
    }

    /** The open file's text came from disk: parsed for the next edit, and told, since no client's mirror has it for sure. */
    private void openFileRead() {
        ProjectFile active = state.getActiveFile();
        state.setCompilationUnit(parse(active.getPath(), active.getContent()));
        editor.openFile().ifPresent(name ->
                tell(new CoreEvent.MethodsChanged(name, List.of(), List.of(), active.getContent(), false)));
    }

    private EditResult answer(Request request) {
        readDiskAgain();
        Optional<BotJson> runCopy = startsABot(request) ? UnpackedBots.at(directory()) : Optional.empty();
        if (runCopy.isPresent()) {
            // A run copy whose release an advisory names runs only after this computer's Run anyway (spec 2026-11-21
            // § 5), checked against the last verified catalog, so it holds offline. Studio asks before it sends.
            Optional<Advisories.Refused> advised = Advisories.here().refusingRun(runCopy,
                    CatalogClient.session().kept());
            if (advised.isPresent()) return new EditResult.Refused(advised.get().text());
        }
        return switch (request) {
            case Request.Show show -> show(show.file());
            case Request.Reload reload -> reload();
            case Request.DevReload asked -> devReload(asked);
            case Request.LinkBot asked -> {
                CalledBot bot;
                try {
                    bot = CalledBot.of(Coordinate.parse(asked.bot()), asked.version());
                } catch (IllegalArgumentException bad) {
                    yield new EditResult.Refused(asked.bot() + " " + asked.version() + " is no bot copy: "
                            + bad.getMessage());
                }
                boolean known = CalledBots.links(directory()).stream()
                        .anyMatch(link -> link.bot().coordinate().equals(bot.coordinate()));
                EditResult linked = linked(() -> CallLinks.link(directory(), bot,
                        Optional.of(asked.name()).filter(n -> !n.isEmpty()), devMode()));
                // A bot newly linked starts on the tree's shared plugin values (plan params-variants phase 6), never
                // a further copy of one linked already: values are per bot. It builds the tree: off this project's thread.
                if (linked instanceof EditResult.Accepted && !known) {
                    Path top = directory();
                    boolean dev = devMode();
                    Thread.ofVirtual().name("seed-" + bot.artifactId()).start(() -> SharedGroups.seedLink(top, bot,
                            dev, Variants.Libraries.MAVEN).ifPresent(why -> System.err.println("[BotMaker] " + why)));
                }
                yield linked;
            }
            case Request.UnlinkBot asked -> linked(() -> CallLinks.unlink(directory(), asked.name())
                    ? new CallLinks.Outcome.Linked(true)
                    : new CallLinks.Outcome.Refused(asked.name() + " is no link of this bot."));
            case Request.ApplyUpdate asked -> linked(() -> CallLinks.update(directory(), asked.name(),
                    asked.version(), devMode()));
            case Request.Apply apply -> editor.apply(apply.request());
            case Request.UserEdit edit -> editor.userEdit(edit.edit());
            case Request.Step step -> editor.step(step.step()) ? new EditResult.Accepted(List.of())
                    : new EditResult.Refused(step.step() == HistoryStep.UNDO ? "There is nothing to undo."
                    : "There is nothing to redo.");
            case Request.Restore asked -> restore(asked);
            case Request.PluginWriting writing -> perform(writing.write())
                    .<EditResult>map(EditResult.Refused::new).orElseGet(() -> new EditResult.Accepted(List.of()));
            case Request.Together together -> together(together.label(), together.writes())
                    .<EditResult>map(EditResult.Refused::new).orElseGet(() -> new EditResult.Accepted(List.of()));
            case Request.Batch batched -> {
                if (batched.open()) openBatch(batched.label());
                else if (batch != null) closeBatch();
                yield new EditResult.Accepted(List.of());
            }
            case Request.Compile compile -> started(() -> execution.compileCode(state.snapshot()));
            case Request.Run run -> {
                companions.asked(null, execution.isRunning());
                yield started(() -> execution.runCode(state.snapshot(), run.pins()));
            }
            case Request.RunEntry entry -> {
                // Busy from the run's claim on, while it still compiles too: a start then is refused, its ask kept out.
                companions.asked(declaredEntry(entry.title(), entry.mainClass()), execution.isRunning());
                yield started(() -> execution.runEntry(state.snapshot(), entry.title(), entry.mainClass(),
                        entry.arguments(), entry.pins()));
            }
            // Never here: ask starts it apart, since its start leaves the project's thread.
            case Request.RunSeveral several -> new EditResult.Refused("Several runs are asked through ask.");
            case Request.Try attempt -> {
                companions.asked(null, execution.isRunning());
                yield trial(attempt.trial());
            }
            case Request.Debug debug -> {
                companions.asked(null, execution.isRunning());
                yield started(() -> debugger.startDebugging(debug.follow(), breakpoints(debug)));
            }
            case Request.Control steer -> steer(steer);
            case Request.StartRuns start -> new EditResult.Refused("A start of a bot's runs is the core's to handle.");
            case Request.Open open -> new EditResult.Refused("The project is open already.");
            case Request.Close close -> new EditResult.Refused("A close is the core's to handle.");
            case Request.Shown shown -> new EditResult.Refused("Which bot Studio shows is the core's to handle.");
            case Request.PluginLook _, Request.PluginEdit _, Request.PluginTry _, Request.PluginShowcase _ ->
                    new EditResult.Refused("A plugin project is the core's to handle, not a bot's.");
            case Request.Tools _, Request.Called _, Request.WatchCalls _ -> new EditResult.Refused("A client's tools are the core's to handle.");
            case Request.ForPilot _ -> new EditResult.Refused("The Remote Pilot is the core's to handle.");
        };
    }

    /** The declared entry an ask to run {@code title} starts, by title and main class; null for one no plugin declares. */
    private static RunEntry declaredEntry(String title, String mainClass) {
        return RunEntries.all().stream().map(RunEntries.Declared::entry)
                .filter(e -> e.title().equals(title) && e.mainClass().equals(mainClass)).findFirst().orElse(null);
    }

    private static boolean startsABot(Request request) {
        return request instanceof Request.Run || request instanceof Request.RunEntry || request instanceof Request.Try
                || request instanceof Request.Debug;
    }

    /**
     * Compiles once and starts several runs, on this thread: what started is told before the answer, so a client
     * reads it before it reads that the ask was accepted. Refused, saying why, when none could start.
     */
    /**
     * {@code several} in its turn: the sources read on the project's thread, then compiled and started on a thread of
     * their own, as one run's compile is, so the asks after it are not held for minutes. A stop that overtook it
     * starts nothing.
     */
    private CompletableFuture<EditResult> runSeveral(Request.RunSeveral several, long stopsBefore) {
        try {
            return CompletableFuture.supplyAsync(() -> stops.get() != stopsBefore ? null : state.snapshot(), owner)
                    .thenApplyAsync(snapshot -> snapshot == null
                            ? new EditResult.Refused("The runs were stopped before they started.")
                            : startSeveral(several, snapshot),
                            // In this bot's set: the host services and pools it builds read this bot's values, never
                            // those of the bot another client shows (2026-12-09).
                            work -> Thread.ofVirtual().name("core-several")
                                    .start(() -> PluginHost.in(plugins, work)))
                    .exceptionally(e -> new EditResult.Refused("The core could not do that: " + e));
        } catch (RejectedExecutionException closed) {
            return CompletableFuture.completedFuture(new EditResult.Refused("The project was closed."));
        }
    }

    private EditResult startSeveral(Request.RunSeveral several, ProjectState.Snapshot snapshot) {
        PooledRuns.Outcome outcome;
        try {
            outcome = execution.startSeveral(snapshot, several.ask(), HostServices.forProject(config));
        } catch (PooledRuns.Refused refused) {
            return new EditResult.Refused(refused.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new EditResult.Refused("The start of several runs was interrupted.");
        }
        List<CoreEvent.RunsStarted.Started> runs = outcome.listed().stream()
                .map(row -> new CoreEvent.RunsStarted.Started(row.row() + 1, row.runId(), row.picks(), row.notes()))
                .toList();
        tell(new CoreEvent.RunsStarted(several.token(), outcome.words(), runs, outcome.warnings(), outcome.offers(),
                outcome.how() == SeveralAsk.How.COUNT));
        return new EditResult.Accepted(List.of());
    }

    /** A client that asked for a run waits for its end; a debug session it asked for never began, so nothing ends. */
    private EditResult stoppedBeforeItStarted(Request request) {
        if (!(request instanceof Request.Debug)) {
            tell(new CoreEvent.RunState(CoreEvent.RunState.Phase.ENDED, "stopped before it started"));
        }
        return new EditResult.Accepted(List.of());
    }

    /** {@code work} started, how it goes told as events. */
    private static EditResult started(Runnable work) {
        work.run();
        return new EditResult.Accepted(List.of());
    }

    /** What steers a run, on {@link #control}: no source is read for it. */
    private EditResult steer(Request.Control request) {
        switch (request) {
            case Request.Stop stop -> execution.stopRunningProgram();
            case Request.Record recording -> {
                Optional<String> refused = recorder.record(recording.on(), recording.look());
                if (refused.isPresent()) return new EditResult.Refused(refused.get());
            }
            case Request.Answer answer -> {
                // Once, whichever client answers first: the bar, the Runs window, a plugin's view or a phone.
                synchronized (openAsks) {
                    if (answeredAsks.contains(answer.asked())) {
                        return new EditResult.Refused(ANSWERED_ELSEWHERE);
                    }
                    CoreEvent.InputAsked open = openAsks.get(answer.asked());
                    Optional<String> sent = open == null || answer.value() == null ? Optional.ofNullable(answer.value())
                            : AskAnswers.wire(open, answer.value());
                    if (answer.value() != null && sent.isEmpty()) {
                        return new EditResult.Refused("That does not answer \"" + open.prompt() + "\".");
                    }
                    String value = sent.orElse(null);
                    if (!execution.answer(answer.asked(), value) && !debugger.answer(answer.asked(), value)) {
                        return new EditResult.Refused("No bot is waiting for that answer.");
                    }
                    answeredAsks.add(answer.asked());
                    openAsks.remove(answer.asked());
                }
                tell(new CoreEvent.InputAnswered(answer.asked()));
            }
            case Request.Debugging debugging -> {
                switch (debugging.step()) {
                    case STEP_OVER -> debugger.stepOver();
                    case CONTINUE -> debugger.continueExecution();
                    case STOP -> debugger.stopDebugging();
                }
            }
        }
        return new EditResult.Accepted(List.of());
    }

    /** A debug request's marks by the paths the sources are held under. */
    private Map<Path, Set<String>> breakpoints(Request.Debug debug) {
        Map<Path, Set<String>> marks = new HashMap<>();
        debug.breakpoints().forEach((file, nodes) ->
                marks.put(config.sourceRoot().resolve(file).toAbsolutePath().normalize(), nodes));
        return marks;
    }

    /**
     * Opens {@code file}. A refusal leaves no file open, so an edit meant for the file a client went to is refused
     * rather than landing on the one it left.
     */
    private EditResult show(String file) {
        state.clearActiveFile();
        Path path = config.sourceRoot().resolve(file).toAbsolutePath().normalize();
        // The real paths, so a link inside the sources cannot open, and later save over, a file outside them.
        try {
            if (!path.toString().endsWith(".java") || !Files.isRegularFile(path)
                    || !path.toRealPath().startsWith(config.sourceRoot().toRealPath())) {
                return new EditResult.Refused(file + " is not in the bot's sources.");
            }
        } catch (IOException e) {
            return new EditResult.Refused(file + " is not in the bot's sources.");
        }
        String text;
        try {
            text = Files.readString(path);
        } catch (IOException e) {
            return new EditResult.Refused("Couldn't read " + file + ": " + e.getMessage());
        }
        Optional<ProjectFile> known = state.getFile(path);
        if (known.isPresent()) known.get().setContent(text);
        else state.addFile(new ProjectFile(path, text));
        state.setActiveFile(path);
        openFileRead();
        return new EditResult.Accepted(List.of());
    }

    /** A change of what the bot calls (spec 2026-11-29 §5.2, §5.6): written, then the libraries reloaded. */
    @FunctionalInterface
    private interface LinkChange {
        CallLinks.Outcome make() throws IOException;
    }

    private EditResult linked(LinkChange change) {
        String pomBefore = pomText();
        // What Bots.java was before the change: the change is judged by what it breaks, not by an earlier link's breaks.
        Optional<String> botsBefore = execution.botsSource();
        CallLinks.Outcome outcome;
        try {
            outcome = change.make();
        } catch (IOException | IllegalArgumentException e) {
            return new EditResult.Refused(e.getMessage());
        }
        if (outcome instanceof CallLinks.Outcome.Refused(String why)) return new EditResult.Refused(why);
        EditResult reloaded = reload();
        // The names of the bots it calls follow the pom now, not at the next run's compile: a block names a bot as soon
        // as it is linked (2026-12-02).
        if (!(reloaded instanceof EditResult.Accepted)) return reloaded;
        Optional<String> refused = fitParams(botsBefore);
        boolean changed = !(outcome instanceof CallLinks.Outcome.Linked(boolean moved)) || moved;
        if (refused.isEmpty() || !changed) return reloaded;
        if (pomBefore == null) return new EditResult.Refused("The link is in the pom, but " + refused.get());
        // A link whose bot would break Bots.java is not kept (plan params-variants phase 9): the pom goes back, so the
        // bot stays as it compiled.
        try {
            ProjectWrites.replace(config, config.projectPath().resolve("pom.xml"), pomBefore, "Link refused");
        } catch (UncheckedIOException e) {
            return new EditResult.Refused("The link is in the pom, but " + refused.get()
                    + " The pom could not be put back: " + e.getMessage());
        }
        EditResult back = reload();
        String after = back instanceof EditResult.Refused(String why)
                ? " The libraries could not be resolved again (" + why + "): reload the project." : "";
        return new EditResult.Refused("This link was not kept: " + refused.get() + after);
    }

    /**
     * The project's libraries again, after a client changed them: resolved, the plugins bound again and the type index
     * brought up to date. A pom that does not resolve leaves the libraries there were.
     */
    private EditResult reload() {
        MavenService.Resolution resolved;
        try {
            resolved = libraries.resolve(config, state);
        } catch (IOException e) {
            return new EditResult.Refused(e.getMessage());
        }
        resolution = resolved;
        resolvedPom = pomText();
        List<String> classpath = resolved.jars();
        state.setLevel(JavacRelease.level(config.projectPath()));
        state.setResolvedClasspath(classpath);
        PluginHost.in(plugins, () -> libraries.bind(config, classpath));
        PluginHost.in(plugins, () -> BotValuesFit.fit(config, state, PluginHost.plugins()))
                .forEach(words -> tell(new CoreEvent.Status(words)));
        libraries.reindex(analyzer, classpath);
        ProjectFile active = state.getActiveFile();
        if (active != null) state.setCompilationUnit(parse(active.getPath(), active.getContent()));
        // Told before the holders a plugin just added brings, so a client binds its copy of that plugin first.
        tell(new CoreEvent.LibrariesResolved(classpath, resolved.problems()));
        touching(values::missing);
        return new EditResult.Accepted(List.of());
    }

    /** ▶ Try: planned and its caller written here, then compiled and run beside the bot. */
    private EditResult trial(TrialAsk ask) {
        TrialAsk.Prepared prepared;
        try {
            prepared = TrialAsk.prepare(ask, state, () -> BotSources.index(config, state));
        } catch (IllegalArgumentException refused) {
            return new EditResult.Refused(refused.getMessage());
        }
        return started(() -> execution.tryCode(state.snapshot(), prepared.caller(), prepared.label()));
    }

    // ── a plugin's writes, on the project's one thread ───────────────────────────────────────────────────

    /** A write a plugin of this process asked for, from whatever thread: queued behind the asks before it. */
    private Optional<String> written(PluginWrite write) {
        return onOwner(() -> {
            readDiskAgain();
            return perform(write);
        });
    }

    /**
     * Review's Undo: {@code asked}'s function put back from the bot's versions ({@link FunctionRestore}), saved, one step
     * of the history. The open file's new text is told as {@code MethodsChanged}, another file's by name.
     */
    private EditResult restore(Request.Restore asked) {
        Path file = config.sourceRoot().resolve(asked.file()).normalize();
        ProjectFile known = file.startsWith(config.sourceRoot()) ? state.getFile(file).orElse(null) : null;
        if (known == null) return new EditResult.Refused(asked.file() + " is not one of this bot's files.");
        String original = known.getContent();
        return switch (FunctionRestore.restore(config.projectPath(), file, original, asked.function(), asked.entries())) {
            case FunctionRestore.Outcome.Refused refused -> new EditResult.Refused(refused.reason());
            case FunctionRestore.Outcome.Restored restored -> {
                try {
                    Files.writeString(file, restored.source());
                } catch (IOException e) {
                    yield new EditResult.Refused(file.getFileName() + " could not be saved (" + e.getMessage() + ").");
                }
                known.setContent(restored.source());
                known.setAst(null);
                editor.recordRewrite("Undo the change to " + asked.function() + "()",
                        List.of(new FileEdit(file, original, restored.source())));
                if (known == state.getActiveFile()) openFileRead();
                else tell(new CoreEvent.SourcesChanged(List.of(named(file))));
                tell(new CoreEvent.Status(asked.function() + "() is back as \"" + restored.version() + "\" had it."));
                yield new EditResult.Accepted(List.of());
            }
        };
    }

    /** {@code write} made on the bot, as part of the batch open now if one is; every client told what it changed. */
    private Optional<String> perform(PluginWrite write) {
        WriteSteps.Held open = batch;
        return touching(() -> open != null ? open.during(() -> values.perform(write)) : values.perform(write));
    }

    /**
     * {@code writes} made whole or not at all, as part of the batch open now if one is (2026-11-21). The open file is
     * redrawn once at the end, not after each write, and not at all when the together was taken back: its text is
     * then what every client already has.
     */
    private Optional<String> together(String label, List<PluginWrite> writes) {
        WriteSteps.Held open = batch;
        redrawHeld = true;
        redrawAsked = false;
        Optional<String> refused;
        try {
            refused = touching(() -> open != null ? open.during(() -> values.performAll(label, writes))
                    : values.performAll(label, writes));
        } finally {
            redrawHeld = false;
        }
        if (redrawAsked && refused.isEmpty()) openFileRead();
        return refused;
    }

    private void openBatch(String label) {
        if (batchDepth++ == 0) batch = WriteSteps.hold(label);
    }

    private void closeBatch() {
        if (batchDepth == 0 || --batchDepth > 0) return;
        WriteSteps.Held ended = batch;
        batch = null;
        ended.finish(editor::recordRewrite);
    }

    /**
     * {@code work}, which writes the bot's files, then every client told the files beside the open one it changed, by
     * name, and any file it made on disk alone (a new class): the open file's new text is told by its redraw.
     */
    private <T> T touching(Supplier<T> work) {
        Map<Path, String> before = new HashMap<>();
        for (ProjectFile file : state.getAllFiles()) before.put(file.getPath(), file.getContent());
        try {
            return work.get();
        } finally {
            ProjectFile active = state.getActiveFile();
            List<String> changed = new ArrayList<>();
            for (ProjectFile file : state.getAllFiles()) {
                // By identity: a rewrite sets a new text, and comparing every file's whole text would cost a read.
                if (file != active && before.get(file.getPath()) != file.getContent()) changed.add(named(file.getPath()));
            }
            if (!changed.isEmpty()) tell(new CoreEvent.SourcesChanged(changed));
            readDiskAgain();
        }
    }

    /** {@code work} on the project's thread, waited for; at once when this is that thread. */
    private <T> T onOwner(Supplier<T> work) {
        return onOwner(work, CoreClient.ANSWER_TIMEOUT);
    }

    /** {@code work} on the project's thread, waited for up to {@code timeout}; at once when this is that thread. */
    private <T> T onOwner(Supplier<T> work, Duration timeout) {
        if (Thread.currentThread() == ownerThread) return work.get();
        try {
            return CompletableFuture.supplyAsync(work, owner).get(timeout.toSeconds(), TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while the project wrote.", e);
        } catch (ExecutionException e) {
            throw e.getCause() instanceof RuntimeException failed ? failed : new IllegalStateException(e.getCause());
        } catch (TimeoutException | RejectedExecutionException e) {
            throw new IllegalStateException("The project did not get to that write: " + e, e);
        }
    }

    /** What a write of the plugins' values tells: its undo step, and the open file's new text drawn by every client. */
    private final class PluginEdits implements HostPluginValues.Edits {
        @Override
        public void step(String label, List<FileEdit> edits) {
            editor.recordRewrite(label, edits);
        }

        @Override
        public void redraw(String content) {
            if (redrawHeld) redrawAsked = true;
            else openFileRead();
        }
    }

    /** A plugin's start and stop, as a client's ask would; its status line told to every client. */
    private final class PluginRuns implements HostRuns.Requests {
        @Override
        public void start() {
            ask(new Request.Run(0));
        }

        @Override
        public void startEntry(String title, String mainClass, String arguments, List<String> pins) {
            ask(new Request.RunEntry(0, title, mainClass, arguments, pins));
        }

        @Override
        public void stop() {
            ask(new Request.Stop(0));
        }

        @Override
        public void status(String message) {
            tell(new CoreEvent.Status(message));
        }
    }

    /**
     * A client's plugin restarting its run on its rebuilt jar: the core's own copy of the plugin, bound here, asks it,
     * so the checks and the restart are the core's as when its copy asks itself.
     */
    private EditResult devReload(Request.DevReload asked) {
        PluginCoordinate coordinate = new PluginCoordinate(asked.groupId(), asked.artifactId());
        Optional<LoadedPlugin> plugin = PluginHost.plugins().stream()
                .filter(p -> PluginHost.same(p.coordinate(), coordinate)).findFirst();
        if (plugin.isEmpty()) {
            return new EditResult.Refused(asked.groupId() + ":" + asked.artifactId() + " is not bound in the core.");
        }
        var entry = plugin.get().plugin().runEntries().stream().filter(e -> e.title().equals(asked.entry()))
                .findFirst();
        if (entry.isEmpty()) {
            return new EditResult.Refused(plugin.get().name() + " declares no run \"" + asked.entry() + "\".");
        }
        return switch (DevReloads.reload(plugin, entry.get())) {
            case DevReload.Started ignored -> new EditResult.Accepted(List.of());
            case DevReload.Refused refused -> new EditResult.Refused(refused.why());
        };
    }

    /** A plugin's restart of its own run on its rebuilt jar: Stop, Reload and the entry's start, as a client asks them. */
    private final class PluginReloads implements DevReloads.Project {
        @Override
        public boolean devMode() {
            return StudioProjectSettings.devModeIn(config.projectPath());
        }

        @Override
        public List<String> classpath() {
            return PluginHost.admitted();
        }

        /** The one run a Stop ends: several runs at once are not a plugin's to restart. */
        @Override
        public boolean running() {
            return runningOne();
        }

        @Override
        public void stop() {
            ask(new Request.Stop(0));
        }

        @Override
        public DevReloads.Bound rebind() {
            EditResult answer;
            try {
                answer = ask(new Request.Reload(0)).get(CoreClient.OPEN_TIMEOUT.toSeconds(), TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("interrupted while the plugins reloaded", e);
            } catch (ExecutionException | TimeoutException e) {
                throw new IllegalStateException("the plugins did not reload: " + e, e);
            }
            if (answer instanceof EditResult.Refused(String reason)) throw new IllegalStateException(reason);
            return DevReloads.Bound.of(PluginHost.plugins(), PluginHost.failures());
        }

        @Override
        public void start(String title, String mainClass) {
            ask(new Request.RunEntry(0, title, mainClass)).thenAccept(answer -> {
                if (answer instanceof EditResult.Refused(String reason)) {
                    status("Dev reload: the plugins reloaded, but " + title + " did not start: " + reason);
                }
            });
        }

        /** On the status line and in the core's log, where a run's own words go: the caller was answered already. */
        @Override
        public void status(String message) {
            System.err.println(message);
            tell(new CoreEvent.Status(message));
        }
    }

    /** The checkout's run properties, read and written in its settings file. */
    private final class RunProperties implements HostRuns.Properties {
        @Override
        public String get(String name) {
            return StudioProjectSettings.read(config.studioRoot()).runProperties().get(name);
        }

        @Override
        public void set(String name, String value) {
            try {
                StudioProjectSettings.read(config.studioRoot()).withRunProperty(name, value).write(config.studioRoot());
            } catch (IOException e) {
                tell(new CoreEvent.Status("Couldn't save " + name + ": " + e.getMessage()));
            }
        }
    }

    /** A plugin's ↶, ↷ and batch, on the project's thread. */
    private final class PluginHistory implements HostHistory.Requests {
        @Override
        public void undo() {
            onOwner(() -> editor.step(HistoryStep.UNDO));
        }

        @Override
        public void redo() {
            onOwner(() -> editor.step(HistoryStep.REDO));
        }

        @Override
        public void step(String label, List<FileEdit> edits) {
            onOwner(() -> {
                editor.recordRewrite(label, edits);
                return null;
            });
        }

        @Override
        public void batch(String label, Runnable writes) {
            onOwner(() -> {
                openBatch(label);
                return null;
            });
            try {
                writes.run();
            } finally {
                onOwner(() -> {
                    closeBatch();
                    return null;
                });
            }
        }

        @Override
        public Optional<String> together(String label, Runnable writes) {
            List<PluginWrite> queued = HostPluginValues.queued(writes);
            if (queued.isEmpty()) return Optional.empty();
            return onOwner(() -> {
                readDiskAgain();
                return OpenProject.this.together(label, queued);
            }, CoreClient.togetherTimeout(queued.size()));
        }
    }

    /** The bot's files as the core's own MCP tools read and edit them (plan phase 10d). */
    LiveBot bot() {
        return new CoreBot();
    }

    /**
     * An assistant's turn, run in the core: begun on a file's text as the project holds it, and landed on the project's
     * thread as one step. A turn on the open file lands through the editor, so every client redraws it; on another file
     * it is written and recorded as one step, and every client told the file changed.
     */
    private final class CoreBot implements LiveBot {
        @Override
        public Optional<AssistTurn> begin(String file) {
            return Optional.of(onOwner(() -> {
                readDiskAgain();
                Path path;
                if (file == null || file.isBlank()) {
                    ProjectFile active = state.getActiveFile();
                    if (active == null) {
                        throw new IllegalArgumentException("No file is open. Give `file`; list_files names them.");
                    }
                    path = active.getPath();
                } else {
                    path = LiveBot.resolve(paths(), config.sourceRoot(), file);
                }
                String source = state.getFile(path).map(ProjectFile::getContent).orElseThrow(() ->
                        new IllegalArgumentException("The core cannot read " + file + "."));
                EditWorkspace workspace = EditWorkspace.of(config, state,
                        analyzer == null ? null : analyzer.libraryIndex(), path);
                return new AssistTurn(workspace, source, TypeCatalog::declarable);
            }));
        }

        @Override
        public String commit(AssistTurn turn, String label) {
            return onOwner(() -> {
                readDiskAgain();
                String name = turn.file().getFileName().toString();
                String original = turn.session().original();
                if (turn.acceptedEdits() == 0 || turn.source().equals(original)) {
                    return "Not applied: No edit was kept, so there is nothing to apply.";
                }
                String step = AssistTurn.labelOf(label);
                ProjectFile active = state.getActiveFile();
                if (active != null && active.getPath().equals(turn.file())) {
                    if (editor.commit(turn.session(), state.getCurrentCode(), step) instanceof EditResult.Refused no) {
                        return "Not applied: " + no.reason();
                    }
                } else {
                    ProjectFile known = state.getFile(turn.file()).orElse(null);
                    if (known == null) return "Not applied: " + name + " is gone.";
                    if (!original.equals(known.getContent())) {
                        return "Not applied: The file changed meanwhile. Read the tree again.";
                    }
                    try {
                        Files.writeString(turn.file(), turn.source());
                    } catch (IOException e) {
                        return "Not applied: " + name + " could not be saved (" + e.getMessage() + ").";
                    }
                    known.setContent(turn.source());
                    known.setAst(null);
                    editor.recordRewrite(step, List.of(new FileEdit(turn.file(), original, turn.source())));
                    tell(new CoreEvent.SourcesChanged(List.of(named(turn.file()))));
                }
                tell(new CoreEvent.Status("An MCP client changed " + name + "."));
                return "Applied to " + name + " and saved; Undo takes it back.";
            });
        }

        @Override
        public List<String> files() {
            return onOwner(() -> paths().stream().filter(LiveBot::isJava)
                    .map(p -> LiveBot.relative(config.sourceRoot(), p)).toList());
        }

        @Override
        public Optional<String> breaksElsewhere(AssistTurn turn) {
            // The sources are read on the project's thread; the whole bot is compiled here, on the caller's.
            BotIndex index = onOwner(() -> BotSources.prepareIndex(config, state)).get();
            Path file = turn.file().toAbsolutePath().normalize();
            return switch (Refactor.checked(index, new Refactor.Planned("", Map.of(file, turn.source())),
                    "That change")) {
                case Refactor.Refused refused -> Optional.of(refused.reason());
                case Refactor.Planned ignored -> Optional.empty();
            };
        }

        @Override
        public List<String> markParams() {
            return onOwner(() -> {
                readDiskAgain();
                List<String> marked = BotMarks.markAll(config, state, PluginHost.plugins());
                if (!marked.isEmpty()) {
                    // The buffers already hold the marks: the open file is drawn again, the params told by name.
                    Path params = config.parametersPackageDir().toAbsolutePath().normalize();
                    ProjectFile active = state.getActiveFile();
                    if (active != null && active.getPath().toAbsolutePath().normalize().startsWith(params)) {
                        openFileRead();
                    }
                    List<String> changed = paths().stream()
                            .filter(p -> p.toAbsolutePath().normalize().startsWith(params))
                            .filter(p -> active == null || !p.equals(active.getPath()))
                            .map(OpenProject.this::named).toList();
                    if (!changed.isEmpty()) tell(new CoreEvent.SourcesChanged(changed));
                    tell(new CoreEvent.Status("An MCP client marked the bot's parameters."));
                }
                return marked;
            });
        }

        @Override
        public String addEnum(String name, List<String> constants) {
            return onOwner(() -> {
                readDiskAgain();
                Path file = BotEnums.add(config, state, name, constants);
                tell(new CoreEvent.SourcesChanged(List.of(named(file))));
                tell(new CoreEvent.Status("An MCP client added the enum " + name + "."));
                return LiveBot.relative(config.sourceRoot(), file);
            });
        }

        private List<Path> paths() {
            return state.getAllFiles().stream().map(ProjectFile::getPath).toList();
        }
    }

    /**
     * What the editor announced, told to every client; a change of the open file is also parsed, so the next edit reads
     * the tree it left, and written to disk.
     */
    private void changed(CoreEvent event) {
        if (event instanceof CoreEvent.MethodsChanged change) {
            ProjectFile active = state.getActiveFile();
            if (active != null) {
                state.setCompilationUnit(parse(active.getPath(), change.source()));
                try {
                    Files.writeString(active.getPath(), change.source());
                } catch (IOException e) {
                    tell(new CoreEvent.Status("Couldn't save " + change.file() + ": " + e.getMessage()));
                }
            }
        }
        tell(event);
    }

    private CompilationUnit parse(Path file, String source) {
        return ProjectAnalyzer.createCompilationUnit(state.level(), state.getResolvedClasspath(), source,
                config.sourceRoot(), file.toString());
    }

    void tell(CoreEvent event) {
        if (event instanceof CoreEvent.Status status) lastStatus = status.message();
        String told = CoreJson.write(new Reply.Told(event));
        clients.forEach(channel -> channel.send(told));
        heardByPlugins(event);
        watcher.accept(event);
    }

    /** What this process's plugins hear of the project: the history's state and a run's start, end, frames and lines. */
    private void heardByPlugins(CoreEvent event) {
        switch (event) {
            case CoreEvent.HistoryChanged history -> PluginHost.in(plugins, () -> HostHistory.told(history));
            case CoreEvent.RunState run when run.phase() == CoreEvent.RunState.Phase.RUNNING -> {
                runs.ran(true);
                companions.started();
                views.started(this::viewedRun);
                recorder.started();
            }
            case CoreEvent.RunState run when run.phase() == CoreEvent.RunState.Phase.ENDED -> {
                runs.ran(false);
                companions.ended();
                recorder.ended();
                views.ended();
                // A run that ends takes its statuses back from every client, not just the desktop.
                for (Map.Entry<String, Set<String>> told : Map.copyOf(toldStatuses).entrySet()) {
                    for (String plugin : Set.copyOf(told.getValue())) {
                        tell(new CoreEvent.RunStatus(told.getKey(), plugin, CoreEvent.RunStatus.NONE));
                    }
                    notices.ended(told.getKey());
                }
                toldStatuses.clear();
                synchronized (openAsks) {
                    openAsks.clear();
                    answeredAsks.clear();
                }
            }
            case CoreEvent.InputAsked ask -> {
                synchronized (openAsks) {
                    openAsks.put(ask.id(), ask);
                }
            }
            case CoreEvent.InputAnswered answered -> {
                // A client's answer is kept so in steer already; this is the run's own window's (2026-12-18).
                synchronized (openAsks) {
                    answeredAsks.add(answered.id());
                    openAsks.remove(answered.id());
                }
            }
            case CoreEvent.RunStatus status -> {
                if (status.isNone()) {
                    Set<String> plugins = toldStatuses.get(status.runId());
                    if (plugins != null) plugins.remove(status.plugin());
                } else {
                    toldStatuses.computeIfAbsent(status.runId(), k -> ConcurrentHashMap.newKeySet())
                            .add(status.plugin());
                }
                notices.told(status);
            }
            case CoreEvent.RunFrame frame -> {
                runs.telemetry(frame.runId(), frame.lone(), frame.payload());
                // The bot's own run's views hear it too: they paint what it found on a video with its boxes.
                if (frame.lone() && frame.payload() != null) views.telemetry(frame.payload().clone());
            }
            case CoreEvent.RunTraced traced -> runs.trace(traced.traceLine());
            default -> {
            }
        }
    }

    /** The editor's own words go to every client as a status line; its writes are told as {@code MethodsChanged}. */
    private final class Said implements EditorOutput {
        @Override
        public void status(String message) {
            tell(new CoreEvent.Status(message));
        }

        @Override
        public void written(Write write) {
            // Announced by the editor as MethodsChanged, which changed() saves.
        }

        @Override
        public void blockAdded(BlockType type) {
            // The palette's recent blocks are a client's to keep.
        }
    }

    /** A debug session shown by telling every client where it stopped; each finds the block in what it draws. */
    private final class ToldDebug implements DebugView {
        @Override
        public void started() {
            tell(new CoreEvent.DebugSession(CoreEvent.DebugSession.Phase.STARTED));
        }

        @Override
        public void resumed() {
            tell(new CoreEvent.DebugSession(CoreEvent.DebugSession.Phase.RESUMED));
        }

        @Override
        public void finished() {
            tell(new CoreEvent.DebugSession(CoreEvent.DebugSession.Phase.FINISHED));
        }

        @Override
        public void paused(FollowPacer.Hit hit, int line, DebugSnapshot snapshot, BooleanSupplier live) {
            tell(new CoreEvent.DebugPaused(hit == null ? "" : named(hit.file()), line, snapshot));
        }

        @Override
        public void followed(FollowPacer.Frame frame, BooleanSupplier live) {
            tell(new CoreEvent.DebugFollowed(place(frame.latest()), frame.hits().stream().map(this::place).toList(),
                    frame.looping()));
        }

        private CoreEvent.DebugFollowed.Place place(FollowPacer.Hit hit) {
            return new CoreEvent.DebugFollowed.Place(named(hit.file()), hit.line());
        }
    }

    /**
     * Ends the project's thread once the asks already sent are done, so none runs after the plugins and the lock went,
     * ends the bot, a debuggee first since it may be suspended until its connection goes, then lets the plugins and
     * the lock go.
     */
    @Override
    public void close() throws IOException {
        owner.shutdown();
        try {
            if (!owner.awaitTermination(CLOSE_WAIT.toSeconds(), TimeUnit.SECONDS)) owner.shutdownNow();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        control.shutdown();
        companions.ended();
        recorder.close();
        views.close();
        notices.close();
        SideViews.ofThisCore().serve(plugins, null, null);
        // This project's only: another open project keeps its own.
        PluginHost.in(plugins, () -> {
            HostPluginValues.clear();
            HostRuns.clear();
            HostHistory.clear();
            DevReloads.clear();
        });
        try {
            debugger.stopDebugging();
            execution.close();
            PluginHost.in(plugins, libraries::unbind);
        } finally {
            lock.close();
        }
    }

    private static List<ProjectFile> readSources(Path root) throws IOException {
        if (!Files.isDirectory(root)) return List.of();
        // No link: one inside the sources would read, and a later save overwrite, a file outside them.
        try (Stream<Path> paths = Files.walk(root)) {
            List<Path> files = paths.filter(p -> p.toString().endsWith(".java"))
                    .filter(p -> Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS))
                    .map(p -> p.toAbsolutePath().normalize()).toList();
            List<ProjectFile> read = new ArrayList<>();
            for (Path file : files) read.add(new ProjectFile(file, Files.readString(file)));
            return read;
        }
    }
}
