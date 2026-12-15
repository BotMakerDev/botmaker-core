// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run;

import com.botmaker.core.calls.CallRunner;
import com.botmaker.core.calls.CalledInputs;
import com.botmaker.core.event.CoreEvent;
import com.botmaker.core.runtime.JavacRelease;
import com.botmaker.core.runtime.RunFolders;
import com.botmaker.java.edit.BotsWriter;
import com.botmaker.java.edit.guard.CompileGuard;
import com.botmaker.java.parse.BotParser;
import com.botmaker.core.project.SourceWriter;
import com.botmaker.shared.ipc.TelemetryServer;
import com.botmaker.core.project.ProjectConfig;
import com.botmaker.core.project.vcs.Checkpoints;
import com.botmaker.core.project.vcs.VersionOrigin;
import com.botmaker.core.project.ProjectState;
import com.botmaker.core.project.StudioProjectSettings;
import com.botmaker.java.index.BotIndex;
import com.botmaker.core.run.tryhost.TryHost;
import com.botmaker.core.project.params.JavaParameters;
import com.botmaker.core.plugin.HostFolders;
import com.botmaker.core.plugin.HostParamScope;
import com.botmaker.core.plugin.HostServices;
import com.botmaker.core.plugin.PluginHost;
import com.botmaker.bot.params.ParamKey;
import com.botmaker.core.project.params.BotMarks;
import com.botmaker.core.run.values.BotValues;
import com.botmaker.core.project.params.JavaParameter;
import com.botmaker.core.project.params.ParamDeclaration;
import com.botmaker.core.run.variant.Identities;
import com.botmaker.core.run.variant.RunVariants;
import com.botmaker.core.run.variant.VariantSource;
import com.botmaker.core.run.variant.Variants;
import com.botmaker.core.run.claims.BoundMethods;
import com.botmaker.core.run.claims.ClaimCalls;
import com.botmaker.core.run.claims.Dealer;
import com.botmaker.core.run.claims.HeldRun;
import com.botmaker.core.run.claims.PoolSources;
import com.botmaker.plugin.api.StudioServices;
import com.botmaker.plugin.api.run.PluginPool;
import com.botmaker.plugin.api.run.RunArguments;
import com.botmaker.plugin.host.LoadedPlugin;
import com.botmaker.core.run.claims.PooledRuns;
import com.botmaker.core.run.claims.RunRegistry;
import com.botmaker.core.run.claims.SeveralAsk;
import com.botmaker.core.run.claims.SeveralRuns;
import com.botmaker.core.services.BotSources;
import com.botmaker.core.run.trial.TrialCaller;
import com.botmaker.session.launch.BackgroundLauncher;
import com.botmaker.core.util.ClassPathManager;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Compiles, runs and tries the open bot, and says how it goes as {@link CoreEvent}s: {@code RunState},
 * {@code RunOutput}, {@code Status}, {@code RunLogged} and the bot's questions as {@code InputAsked} (plan phase 7). It
 * names nothing a client draws: what the bot's code may not run with is the {@link RunCheck}'s to say. Disk is where the
 * sources are: what a compile or a run wrote there is read back by whoever owns the {@link ProjectState}, which
 * {@code sourcesWritten} tells.
 */
public class CodeExecutionService {

    private final RunCheck check;
    private final ProjectConfig config;
    private final ProjectState state;
    private final Runnable sourcesWritten;
    private final Consumer<CoreEvent> events;
    private final RunTelemetry.Listener telemetry;

    private volatile Process currentRunningProcess;
    /** The processes of several runs ({@link #startSeveral}), each removed as it ends. */
    private final Set<Process> several = ConcurrentHashMap.newKeySet();
    private volatile ConsoleBatcher activeConsole;
    private volatile TelemetryServer telemetryServer;
    /** From the request to the process's end, the compile included. */
    private final AtomicBoolean isRunning = new AtomicBoolean(false);
    /** Stop was pressed while the run was still compiling: it ends before starting the bot. */
    private final AtomicBoolean cancelled = new AtomicBoolean(false);
    /** Held through a count of several runs, which compiles into its own folder: one count at a time. */
    private final Object counting = new Object();
    /** A try runs in {@link #tries}: a stop interrupts it there rather than killing a process. */
    private volatile boolean trying;
    private WarmTries tries;
    private ConsoleBatcher tryConsole;

    /**
     * Kills the bot when this JVM exits. The bot runs as its own OS process, so it outlives the Studio unless
     * something explicitly ends it — and {@code System.exit(0)} does not: closing the window left a bot still
     * clicking away with no UI to stop it from.
     *
     * <p>{@link #close()} is the ordinary path and unregisters this. The hook exists for the paths that skip
     * it — {@code File ▸ Exit}, a crash, a kill signal — where there is no orderly close to hang the cleanup on.
     */
    private final Thread shutdownHook = new Thread(this::killAll, "bot-process-reaper");

    /**
     * What a run's JVM starts: the bot's {@code main} (no {@code title}), or a plugin's declared run
     * ({@link #runEntry}) with the bot's value holders as {@code args} and its {@code arguments} as
     * {@code RunEntry.arguments} gave them ({@code ""}: none).
     */
    public record Launch(String title, String mainClass, List<String> args, String arguments) {

        public Launch {
            args = List.copyOf(args);
            arguments = arguments == null ? "" : arguments;
        }

        /** The bot's own {@code main}, or an entry started with no arguments. */
        public Launch(String title, String mainClass, List<String> args) {
            this(title, mainClass, args, "");
        }

        /**
         * The command line's end: {@code [-Dbotmaker.run.arguments=<text>] -cp <classpath> <mainClass> <args…>}, the
         * property only for a run given arguments ({@link RunArguments#PROPERTY}).
         */
        public List<String> tail(String classpath) {
            List<String> tail = new ArrayList<>();
            if (!arguments.isEmpty()) tail.add("-D" + RunArguments.PROPERTY + "=" + arguments);
            tail.addAll(List.of("-cp", classpath, mainClass));
            tail.addAll(args);
            return tail;
        }
    }

    /**
     * @param events         what every client hears of a compile, a run or a try, told from the thread doing it
     * @param telemetry      who hears the run's trace lines and the frames relayed to plugins
     * @param sourcesWritten told, from the thread doing it, that a fit, a reset or a run changed sources on disk
     */
    public CodeExecutionService(ProjectConfig config, ProjectState state, RunCheck check, Consumer<CoreEvent> events,
                                RunTelemetry.Listener telemetry, Runnable sourcesWritten) {
        this.check = check;
        this.config = config;
        this.state = state;
        this.sourcesWritten = sourcesWritten;
        this.events = events;
        this.telemetry = telemetry;
        Runtime.getRuntime().addShutdownHook(shutdownHook);
    }

    /**
     * Sends the user's answer to the running bot's question {@code id} on the run's telemetry socket; false when no
     * bot is connected. A debug session answers its own ({@code DebuggingService}), so at most one of the two holds
     * a server.
     */
    public boolean answer(long id, String value) {
        return RunTelemetry.answer(trying ? tries().telemetry() : telemetryServer, id, value);
    }

    private void status(String message) {
        events.accept(new CoreEvent.Status(message));
    }

    private void phase(CoreEvent.RunState.Phase phase) {
        events.accept(new CoreEvent.RunState(phase, ""));
    }

    /**
     * Compiles and runs the project as {@code snapshot} describes it.
     *
     * <p>Takes a {@link ProjectState.Snapshot} rather than reading {@link ProjectState} itself, because
     * everything below the {@code new Thread} runs off the FX thread: see that class's note, and bugs.md B10.
     * The caller takes the snapshot on the FX thread; the run is then pinned to one revision of the project
     * for its whole life, which is also what makes "the console shows what this run compiled" true.
     */
    public void runCode(ProjectState.Snapshot snapshot) {
        runCode(snapshot, List.of());
    }

    /**
     * {@link #runCode(ProjectState.Snapshot)}, its row dealt with {@code pins} ({@code pool=value}, as {@code run_bot}
     * writes them).
     */
    public void runCode(ProjectState.Snapshot snapshot, List<String> pins) {
        // entryClassName(), not mainClassName(): the entry class is named after the project only in a
        // project Studio created and the user has not renamed. One made from a published template
        // keeps its author's class name, which is the whole point of a template arriving as shipped.
        launch(snapshot, null, null, pins, () -> new Launch(null, config.entryClassName(), List.of()));
    }

    /**
     * Runs a plugin's declared run {@code title} as {@link #runCode} runs the bot — compile, version, run folder,
     * telemetry, the end-of-run dialog, a dealt row with {@code pins} — with {@code mainClass} as the JVM's main and
     * the bot's value holders ({@link TrialCaller#holderBinaryNames}) as its arguments, and {@code arguments}, as
     * {@code RunEntry.arguments} gave them, its {@code RunArguments}. Call it on the FX thread: the sources are read now.
     */
    public void runEntry(ProjectState.Snapshot snapshot, String title, String mainClass, String arguments,
                         List<String> pins) {
        Supplier<BotIndex> index = BotSources.prepareIndex(config, state);
        launch(snapshot, null, null, pins, () -> new Launch(title, mainClass,
                TrialCaller.holderBinaryNames(index.get()), arguments));
    }

    /**
     * ▶ Try: compiles the project as {@link #runCode} does, then {@code caller} beside it in
     * {@code target/botmaker-trial/} — never in the project's sources — and runs the caller as a run, with its
     * console, its trace, Stop and the run bar. No version is taken: a try is not the bot running.
     *
     * @param label what is tried, for the status line
     */
    public void tryCode(ProjectState.Snapshot snapshot, TrialCaller.Source caller, String label) {
        launch(snapshot, caller, label, List.of(), null);
    }

    /**
     * {@code run} is what a run (not a try) starts, asked for off the FX thread once the compile passed; a run is dealt
     * a row with {@code pins}, a try nothing.
     */
    private void launch(ProjectState.Snapshot snapshot, TrialCaller.Source trial, String label, List<String> pins,
                        Supplier<Launch> run) {
        // Claimed before the check and the compile: a second request meanwhile (a double click, an assistant's second
        // call) would otherwise check again and compile beside the first, putting two bots on the game.
        if (!isRunning.compareAndSet(false, true)) {
            status("Program is already running. Stop it first.");
            return;
        }
        if (!several.isEmpty()) {
            // A compile now would change the classes their JVMs still load, and this run would hold nothing.
            isRunning.set(false);
            status("Several runs are going. Stop them first.");
            return;
        }
        RunCheck.Verdict verdict;
        try {
            verdict = check.check();
        } catch (RuntimeException e) {
            isRunning.set(false);
            throw e;
        }
        verdict.shown().ifPresent(events);
        Optional<String> refused = verdict.refusal();
        if (refused.isPresent()) {
            isRunning.set(false);
            status(refused.get());
            return;
        }
        cancelled.set(false);

        new Thread(() -> {
            boolean ran = false;
            Optional<HeldRun> held = Optional.empty();
            try {
                status("Compiling...");
                phase(CoreEvent.RunState.Phase.COMPILING);

                if (!compileAndWait(snapshot, config.compiledOutputPath())) {
                    status((trial == null ? "Run" : "Try") + " aborted due to build failure.");
                    return;
                }
                if (cancelled.get()) {
                    status("Stopped before it started.");
                    return;
                }
                RunVariants.Start start;
                CallHost calls;
                try {
                    if (trial == null) {
                        // Dealt one row as runs:1 is (spec 2026-12-06-tool-walks-and-rests-design.md): live in the
                        // registry holding its row's candidates and what its plugins say it starts as (its world's
                        // session) before it starts, so the fact scopes those locks cover are its own.
                        Variants.Base base = base(snapshot);
                        RunVariants.Values values = values();
                        PoolSources.Read read = pools(HostServices.forProject(config), declaredPools(),
                                config.compiledOutputPath());
                        // A pin of a parameter no pool fills is that parameter's value for this run, over the row.
                        RunVariants.Pinned pinned = RunVariants.split(pins == null ? List.of() : pins, read,
                                values.declared());
                        PooledRuns.Dealt dealt = PooledRuns.dealOne(bot(), config.projectPath(), read,
                                pinned.written(), RunRegistry.ofThisPc(), row -> RunVariants.keys(base, values,
                                        List.of(RunVariants.row(row, read, values.declared()), pinned.set())));
                        held = Optional.of(dealt.held());
                        dealt.warnings().forEach(warning -> status("Warning: " + warning));
                        VariantSource.Layer layer = RunVariants.row(dealt.row(), read, values.declared());
                        start = RunVariants.start(base, values, List.of(layer),
                                RunVariants.Facts.held(read.start(dealt.row().picks())), List.of(pinned.set()));
                        // Every bot it may call is built before it starts, the row the whole tree's: a value that does
                        // not compile refuses it.
                        calls = CallRunner.of(config.projectPath(), List.of(layer), RunVariants.byType(dealt.row()),
                                RunVariants.lent(dealt.row(), read, values.declared())).prepare();
                    } else {
                        start = start(snapshot);
                        calls = CallHost.NONE;
                    }
                } catch (IOException e) {
                    status((trial == null ? "Run" : "Try") + " refused: " + e.getMessage());
                    return;
                } catch (PooledRuns.Refused | Dealer.Failed | IllegalArgumentException unread) {
                    status("Run refused: " + unread.getMessage());
                    return;
                }
                Variants.Variant variant = start.variant();
                if (trial != null) {
                    Path classes = compileTrial(snapshot, trial);
                    if (classes == null) {
                        status("Try aborted: Studio's caller for it did not compile — see the Run tab.");
                        return;
                    }
                    if (cancelled.get()) {
                        status("Stopped before it started.");
                        return;
                    }
                    status("Trying " + label + "… (Press Stop to end it)");
                    trying = true;
                    phase(CoreEvent.RunState.Phase.RUNNING);
                    // The bot's classes load per try, beside the caller, the values on this PC first; the warm JVM
                    // holds the dependencies.
                    List<Path> loaded = new ArrayList<>(List.of(classes));
                    if (!variant.classes().equals(config.compiledOutputPath())) loaded.add(variant.classes());
                    loaded.add(config.compiledOutputPath());
                    CompletableFuture<Void> tried = new CompletableFuture<>();
                    Variants.use(variant, tried);
                    int code;
                    try {
                        code = tries().run(tryHostCommand(snapshot), tracePlanText(), config.projectPath(), loaded,
                                trial.className());
                    } finally {
                        tried.complete(null);
                    }
                    status(switch (code) {
                        case 0 -> "Tried " + label + ".";
                        case 130, -1 -> "Try stopped.";
                        default -> "Try failed — see the Run tab.";
                    });
                    return;
                }
                String classpath = String.join(java.io.File.pathSeparator, variant.classpath());
                // Before the version is taken: a launch that cannot be read is a run that never started.
                Launch launch = run.get();
                // The version that ran, so "go back to when it worked" has somewhere to go.
                Checkpoints.take(config.projectPath(), VersionOrigin.AUTO, "Run");
                status((launch.title() == null ? "Running" : "Running " + launch.title())
                        + "... (Press Stop to terminate)");
                if (cancelled.get()) {
                    status("Stopped before it started.");
                    return;
                }

                // Tell UI the program has started so the Stop button becomes clickable.
                phase(CoreEvent.RunState.Phase.RUNNING);

                // Run the compiled main class directly:
                // java [bot options] [session hand-off] -cp <classes:deps> <mainClass> [args]
                List<String> command = new ArrayList<>(List.of(config.javaExecutable()));
                command.addAll(BotJvm.options(state.getSettings()));
                command.addAll(BotJvm.keepingRunAgent(config, state.getSettings(), held));
                command.addAll(sessionHandoffArguments());
                command.addAll(launch.tail(RunWriterJar.after(classpath)));
                ProcessBuilder pb = new ProcessBuilder(command)
                        .directory(config.projectPath().toFile());

                startTelemetry(pb, held, start, calls);
                readyHostValues();
                currentRunningProcess = pb.start();
                Variants.use(variant, currentRunningProcess.onExit());
                ProcessHandle started = currentRunningProcess.toHandle();
                held.ifPresent(live -> live.movedTo(started));
                ran = true;
                events.accept(new CoreEvent.RunProcess(currentRunningProcess.pid()));
                // A stop that landed between the last check and the start found no process to kill.
                if (cancelled.get()) killRunningProcess();

                ConsoleBatcher console = console();
                activeConsole = console;
                console.pump(currentRunningProcess.getInputStream(), "bot-stdout");
                console.pump(currentRunningProcess.getErrorStream(), "bot-stderr");

                int exitCode = currentRunningProcess.waitFor();

                // Drain the readers and flush anything still buffered, otherwise short-lived programs lose all
                // output that arrived in the last <100ms.
                console.finish();

                if (exitCode == 0) status("Program completed successfully.");
                else if (exitCode == 143 || exitCode == 130 || exitCode == 1 || exitCode == -1)
                    status("Program stopped.");
                else status("Program exited with code: " + exitCode);

            } catch (InterruptedException e) {
                status("Program stopped by user.");
            } catch (Exception e) {
                e.printStackTrace();
                status("Error: " + e.getMessage());
            } finally {
                trying = false;
                // This run's folder, read while no next run can have made its own.
                String endedRun = ran ? RunFolders.latest(config.projectPath()).map(Path::toString).orElse("") : "";
                // What the run wrote to its parameters is on disk: read back, so the next edit lands on it.
                if (ran) sourcesWritten.run();
                if (ran) commitHostValues("Run of " + config.projectPath().getFileName());
                isRunning.set(false);
                currentRunningProcess = null;
                closeConsole();
                // Its facts are committed (the keeper's end) before its locks go: no next run of its scope writes first.
                stopTelemetry();
                held.ifPresent(HeldRun::close);
                // Tell UI the program has finished so the Stop button disables.
                phase(CoreEvent.RunState.Phase.ENDED);
                if (ran) events.accept(new CoreEvent.RunLogged(endedRun));
            }
        }, "CodeRunner").start();
    }

    /** The project's warm try JVM, made at the first try. */
    private synchronized WarmTries tries() {
        if (tries == null) {
            // One console for the JVM's life: its pipes stay open between tries.
            ConsoleBatcher console = console();
            tryConsole = console;
            tries = new WarmTries(console::append, console::flushNow, pb -> RunTelemetry.start(events, telemetry, pb));
            tries.onProcess = pid -> events.accept(new CoreEvent.RunProcess(pid));
        }
        return tries;
    }

    /**
     * What starts the warm try JVM: a run's options, trace agent and session hand-off, with the dependencies and
     * the resources on its classpath but not the bot's classes, which each try loads afresh.
     */
    private List<String> tryHostCommand(ProjectState.Snapshot snapshot) throws IOException {
        StringBuilder cp = new StringBuilder(TryHostJar.path().toString());
        cp.append(java.io.File.pathSeparator).append(config.resourcesRoot().toString());
        for (String jar : snapshot.resolvedClasspath()) cp.append(java.io.File.pathSeparator).append(jar);
        List<String> command = new ArrayList<>(List.of(config.javaExecutable()));
        command.addAll(BotJvm.options(state.getSettings()));
        command.addAll(BotJvm.runAgent(config, state.getSettings()));
        command.addAll(sessionHandoffArguments());
        command.addAll(List.of("-cp", RunWriterJar.after(cp.toString()), TryHost.class.getName()));
        return command;
    }

    /** The run plan the agent read at the JVM's start: a JVM started with another one is started again. */
    private String tracePlanText() {
        try {
            Path plan = BotJvm.runPlan(config);
            return Files.isRegularFile(plan) ? Files.readString(plan) : "";
        } catch (IOException e) {
            return "";
        }
    }

    /**
     * The {@code -D} arguments that offer this project's live background session to the bot, or empty when none is
     * running.
     *
     * <p>Why the bot needs telling at all: it decides on its own whether to isolate, and left to itself it would
     * bring up a *second* private display and launch the game into it. Every store launcher is single-instance, so
     * that launch gets handed to the copy already running in the session Studio is showing, and the game ends up on
     * a display nobody is watching. Offered rather than imposed — the bot still declines if its own isolation
     * setting says {@code :0}, and {@code Sessions.offered()} declines if the display has gone since.
     */
    private List<String> sessionHandoffArguments() {
        try {
            return BackgroundLauncher.forProject(config.resourcesRoot()).handoffArguments();
        } catch (Exception e) {
            // Never block a run over the hand-off: without it the bot just brings up its own session, which is the
            // behaviour that existed before this existed.
            return List.of();
        }
    }

    /**
     * What a run of the compiled project that holds no lock starts on (a debug run, a try): its compile with the values
     * on this PC and its facts over it, filed by what its plugins say it starts as, owning none.
     *
     * @throws IOException naming the parameter when a value does not compile
     */
    public RunVariants.Start start(ProjectState.Snapshot snapshot) throws IOException {
        PoolSources.Start run;
        try {
            // What the plugins say of the run (its world, its session): what files its facts.
            run = aloneStart();
        } catch (PooledRuns.Refused | Dealer.Failed e) {
            throw new IOException(e.getMessage(), e);
        }
        return RunVariants.start(base(snapshot), values(), List.of(), RunVariants.Facts.unheld(run));
    }

    /** The project's compile as the base its runs' variants go over. */
    private Variants.Base base(ProjectState.Snapshot snapshot) throws IOException {
        return Variants.over(config, config.compiledOutputPath(), snapshot.resolvedClasspath());
    }

    /** The open bot's parameters and its values on this PC, refitted to them. */
    private RunVariants.Values values() {
        return RunVariants.Values.of(config, BotMarks.declared(config, state, PluginHost.plugins()));
    }

    /** Builds {@code <compiledOutput><sep><resources><sep><dep jars...>} for compiling the project. */
    private String buildRuntimeClasspath(ProjectState.Snapshot snapshot) {
        StringBuilder cp = new StringBuilder(config.compiledOutputPath().toString());
        // Put src/main/resources on the classpath, mirroring Maven's resource-on-classpath semantics: it is
        // where a plugin's own data and the bot's image templates live, and a bot reading one of its own
        // resources at runtime must find it the same way it will once it is built by Maven.
        cp.append(java.io.File.pathSeparator).append(config.resourcesRoot().toString());
        for (String jar : snapshot.resolvedClasspath()) {
            cp.append(java.io.File.pathSeparator).append(jar);
        }
        return cp.toString();
    }

    /**
     * Writes {@code trial}'s caller under {@code target/botmaker-trial/src} and compiles it against the bot into
     * {@code target/botmaker-trial/classes}, javac's output in the Run tab; the classes folder, or null when it did
     * not compile. Both folders are emptied first, so nothing from an earlier try is left to run.
     */
    private Path compileTrial(ProjectState.Snapshot snapshot, TrialCaller.Source trial)
            throws IOException, InterruptedException {
        Path root = config.compiledOutputPath().resolveSibling("botmaker-trial");
        deleteTree(root);
        Path source = root.resolve("src").resolve(trial.path());
        Path classes = root.resolve("classes");
        Files.createDirectories(source.getParent());
        Files.createDirectories(classes);
        Files.writeString(source, trial.text());
        List<String> command = new ArrayList<>(List.of(config.javacExecutable(), "-encoding", "UTF-8",
                "-cp", buildRuntimeClasspath(snapshot), "-d", classes.toString()));
        command.addAll(JavacRelease.args(config.projectPath()));
        command.add(source.toString());
        ProcessBuilder pb = new ProcessBuilder(command)
                .directory(config.projectPath().toFile())
                .redirectErrorStream(true);
        Process process = pb.start();
        try (ConsoleBatcher console = console()) {
            console.pump(process.getInputStream(), "javac-trial-output");
            int exitCode = process.waitFor();
            console.finish();
            return exitCode == 0 ? classes : null;
        }
    }

    private static void deleteTree(Path root) throws IOException {
        if (!Files.exists(root)) return;
        try (var walk = Files.walk(root)) {
            for (Path p : walk.sorted(java.util.Comparator.reverseOrder()).toList()) Files.delete(p);
        }
    }

    /** As {@link #runCode}, minus the run: the snapshot is taken by the caller, on the FX thread. */
    public void compileCode(ProjectState.Snapshot snapshot) {
        new Thread(() -> {
            try {
                phase(CoreEvent.RunState.Phase.COMPILING);
                status("Compiling...");
                if (compileAndWait(snapshot, config.compiledOutputPath())) {
                    status("Compilation successful.");
                }
            } catch (IOException | InterruptedException e) {
                status("Compilation Error: " + e.getMessage());
            }
        }).start();
    }

    public boolean compileAndWait(ProjectState.Snapshot snapshot, Path compiledOutputPath)
            throws IOException, InterruptedException {
        // Edited source reaches disk here and when a version is taken (Checkpoints) — the editor keeps every
        // change in memory (ProjectFile.setContent) and never writes as you type.
        //
        // It used to compare each file's locked parts against what was on disk and refuse a write that
        // changed one. Nothing generates a project's Java any more, so a project file has no locked parts:
        // every one of them is the user's, and what they typed is what gets written.
        snapshot.writeSources();
        // A parameter's declaration is the bot's own committed Java now (2026-12-04): nothing is fitted or reset.
        fitBots(Optional.empty());

        Files.createDirectories(compiledOutputPath);
        StringBuilder output = new StringBuilder();
        boolean compiled = compileSources(snapshot, compiledOutputPath, output);
        // Only if the disk still holds what javac read: a write since would make a state nobody compiled the good one.
        if (compiled && snapshot.onDisk()) Checkpoints.recordCompiled(config.projectPath());
        return compiled;
    }

    /**
     * Writes the generated {@code Bots.java} the pom's links call for: run on open and after a link changes. Never
     * throws; answers why it was not written, or empty.
     */
    public Optional<String> fitParams() {
        return fitBots(Optional.empty());
    }

    /**
     * As {@link #fitParams()}, judged against {@code before} (the {@code Bots.java} the links made before a change,
     * {@link #botsSource()}) rather than the file on disk: a link's change is refused only for what it breaks, never
     * for an earlier link that already did.
     */
    public Optional<String> fitParams(Optional<String> before) {
        return fitBots(before);
    }

    /** The {@code Bots.java} the pom's links make now; empty when it cannot be made. Never throws. */
    public Optional<String> botsSource() {
        try {
            return Optional.of(BotsWriter.source(state.level(), config.mainPackage(), links()));
        } catch (RuntimeException e) {
            return Optional.empty();
        }
    }

    private List<BotsWriter.Pinned> links() {
        return CalledInputs.linked(state.level(), config.projectPath(),
                StudioProjectSettings.devModeIn(config.projectPath()), PluginHost.grammar());
    }

    /**
     * Writes {@code <base>.calls.Bots} from the pom's bot links when it differs (spec 2026-11-29 §5.3): one constant
     * per linked bot. A bot that links none and has no such file gets none. Through {@link SourceWriter}, compiled
     * against the bot when its classpath is resolved (plan {@code 2026-12-04-params-variants.md} phase 9): a linked
     * bot whose declarations would break it leaves the file as it was, and the refusal is said and answered. Never
     * throws.
     */
    private Optional<String> fitBots(Optional<String> baseline) {
        Path file = config.mainPackageDir().resolve(BotsWriter.PACKAGE).resolve(BotsWriter.CLASS + ".java");
        String source;
        try {
            List<BotsWriter.Pinned> links = links();
            if (links.isEmpty() && !Files.exists(file)) return Optional.empty();
            source = BotsWriter.source(state.level(), config.mainPackage(), links);
            if (Files.isRegularFile(file) && Files.readString(file).equals(source)) return Optional.empty();
        } catch (IOException | RuntimeException e) {
            // As before the compile check: a link whose declarations cannot be read is said, never refused.
            warn("WARN the names of the bots this bot calls could not be written: " + e.getMessage());
            return Optional.empty();
        }
        boolean resolved = !state.getResolvedClasspath().isEmpty();
        // No safety snapshot (null config): the file is generated, and a version of the user's tree is not its to take.
        SourceWriter.Result result = new SourceWriter(null, after -> introducedErrors(after, baseline))
                .write("Bots this bot calls", List.of(new SourceWriter.Change(file, source)),
                        resolved ? SourceWriter.Check.COMPILE : SourceWriter.Check.PARSE);
        if (!result.written()) {
            String why = "calls/Bots.java was not written: " + String.join("; ", result.failed());
            warn("WARN " + why);
            return Optional.of(why);
        }
        sourcesWritten.run();
        return Optional.empty();
    }

    /**
     * {@link SourceWriter.Compile} by the bot's parser: the first error a file gains over {@code baseline}, or over
     * what the disk holds when there is none.
     */
    private Optional<String> introducedErrors(Map<Path, String> after, Optional<String> baseline) {
        for (Map.Entry<Path, String> entry : after.entrySet()) {
            Path file = entry.getKey();
            CompileGuard guard = new CompileGuard(BotParser.of(state), file);
            String before = baseline.orElse(null);
            if (before == null) {
                try {
                    before = Files.isRegularFile(file) ? Files.readString(file) : null;
                } catch (IOException e) {
                    before = null;
                }
            }
            List<CompileGuard.Problem> problems = before == null ? guard.errorsOf(entry.getValue())
                    : guard.introduced(before, entry.getValue());
            if (!problems.isEmpty()) {
                return Optional.of(file.getFileName() + ": "
                        + CompileGuard.describe(problems, entry.getValue()).getFirst());
            }
        }
        return Optional.empty();
    }

    private void warn(String line) {
        print(line + "\n");
    }

    private void print(String text) {
        events.accept(new CoreEvent.RunOutput(CoreEvent.RunOutput.Stream.OUT, text));
    }

    private boolean compileSources(ProjectState.Snapshot snapshot, Path compiledOutputPath, StringBuilder output)
            throws IOException, InterruptedException {

        List<String> sourceFiles = ClassPathManager.findJavaFiles(config.sourceRoot());
        if (sourceFiles.isEmpty()) {
            print("No source files to compile.\n");
            return false;
        }

        List<String> command = new ArrayList<>(List.of(
                config.javacExecutable(),
                "-cp", buildRuntimeClasspath(snapshot),
                "-d", compiledOutputPath.toString()));
        command.addAll(JavacRelease.args(config.projectPath()));
        command.addAll(sourceFiles);

        ProcessBuilder pb = new ProcessBuilder(command)
                .directory(config.projectPath().toFile());
        pb.redirectErrorStream(true);

        Process process = pb.start();

        try (ConsoleBatcher console = new ConsoleBatcher(text -> {
            synchronized (output) {
                output.append(text);
            }
            print(text);
        })) {
            console.pump(process.getInputStream(), "javac-output");
            int exitCode = process.waitFor();
            console.finish();
            return exitCode == 0;
        }
    }

    /**
     * A batcher that hands its text to the Run tab — shared by a run, a compile and a debug session, so all
     * three reach the console the same way.
     */
    public ConsoleBatcher console() {
        return new ConsoleBatcher(this::print);
    }

    public void stopRunningProgram() {
        if (trying) {
            // The try's thread ends it, its events with it; the warm JVM stays unless the try ignores the stop.
            tries().stop();
            status("Stopping the try…");
            return;
        }
        // While it still compiles there is no process to kill: the run ends itself before starting one, and its
        // own finally says it stopped — resetting the claim here would let a second run start beside it.
        if (isRunning.get() && currentRunningProcess == null) {
            cancelled.set(true);
            status("Stopping before it starts…");
            return;
        }
        // The run's thread sees its process gone and says the run ended, once per run: a client counts on that.
        killRunningProcess();
        // Several runs and one run never go at once: with none, a stop ends the several.
        if (currentRunningProcess == null && !several.isEmpty()) {
            status("Stopping " + several.size() + " runs…");
            several.forEach(process -> SeveralRuns.killTree(process.toHandle()));
        }
    }

    /** Whether runs started by {@link #startSeveral} are still going. */
    public boolean severalGoing() {
        return !several.isEmpty();
    }
    /**
     * Force-kills the bot process and everything it spawned. Deliberately process-only — no event publishing,
     * no UI teardown — so it is also safe to call from {@link #shutdownHook}, where the FX toolkit may already
     * be gone.
     *
     * <p>Descendants are collected <em>before</em> the parent dies: once it does, its children are reparented
     * to init and are no longer reachable through {@code descendants()}. The old order (parent first, then
     * descendants) therefore missed anything the bot had launched.
     */
    private void killRunningProcess() {
        Process process = currentRunningProcess;
        if (process == null || !process.isAlive()) {
            return;
        }
        List<ProcessHandle> descendants = process.descendants().toList();
        process.destroyForcibly();
        descendants.forEach(ProcessHandle::destroyForcibly);
    }

    /**
     * Releases the shutdown hook and kills the bot. Called by {@code BotProject.close()} when the project is
     * closed or the Studio quits — see {@link #shutdownHook} for why both paths exist.
     */
    public void close() {
        // A run still compiling has no process to kill: told here, it starts none, with nobody left to stop it.
        cancelled.set(true);
        try {
            Runtime.getRuntime().removeShutdownHook(shutdownHook);
        } catch (IllegalStateException alreadyShuttingDown) {
            // The hook is running (or about to); it does the same work, so there is nothing left to do here.
        }
        killAll();
        synchronized (this) {
            if (tryConsole != null) tryConsole.close();
        }
    }

    /** The bot's process and the warm try JVM: what a closing project or a quitting Studio leaves nothing of. */
    private void killAll() {
        WarmTries warm;
        synchronized (this) {
            warm = tries;
        }
        if (warm != null) warm.close();
        killRunningProcess();
        several.forEach(process -> SeveralRuns.killTree(process.toHandle()));
    }

    /**
     * Compiles once and starts {@code runs} runs of the bot, each dealt a row of its pools (spec
     * {@code 2026-11-15-run-claims-design.md} §5), on the calling thread. Each run goes on in its own process, its
     * output in {@code target/botmaker-several/<run id>.log}; this core's end ends them, as it does one run.
     *
     * <p>The plugins' pools are dealt first, each where the bot binds its parameter, then the bot's own.
     *
     * @param ask      how many, how they start (a count starts none), and the picks fixed by hand
     * @param services the project's services: what a plugin's pool reads this PC's data through, and the bot's values
     *                 a conditional parameter's condition reads
     * @throws PooledRuns.Refused when the bot does not compile, a pooled method no longer fits the compile, a plugin's
     *                            pool fails, or one run already runs
     */
    public PooledRuns.Outcome startSeveral(ProjectState.Snapshot snapshot, SeveralAsk ask, StudioServices services)
            throws PooledRuns.Refused, InterruptedException {
        if (ask.how() == SeveralAsk.How.COUNT) return countSeveral(snapshot, ask, services);
        // Held through the compile, as one run holds it: no run or second start compiles beside this one.
        if (!isRunning.compareAndSet(false, true)) {
            throw new PooledRuns.Refused("A run is going: stop it before starting several.");
        }
        cancelled.set(false);
        try {
            if (!several.isEmpty()) {
                // Their JVMs still load classes from the compile a new one would overwrite.
                throw new PooledRuns.Refused("Several runs are going: stop them before starting more.");
            }
            return startSeveralCompiled(snapshot, ask, services);
        } finally {
            isRunning.set(false);
        }
    }

    /**
     * The pools a dealing reads after a compile: each plugin's whose parameter the bot binds and that applies to it
     * now (a conditional one whose condition does not hold is left out), then the bot's own.
     */
    private PoolSources.Read pools(StudioServices services, List<PoolSources.Declared> plugins, Path classes)
            throws PooledRuns.Refused {
        return pools(config, state, services, plugins, classes);
    }

    /**
     * {@link #pools(StudioServices, List, Path)} of the bot at {@code config}: also what the Parameters window's identity
     * picker reads ({@link #identities}).
     */
    private static PoolSources.Read pools(ProjectConfig config, ProjectState state, StudioServices services,
                                          List<PoolSources.Declared> plugins, Path classes)
            throws PooledRuns.Refused {
        String bot = SeveralRuns.bot(config.projectPath());
        // With no host services a plugin's pool has nothing to read its candidates from: the bot's own only.
        if (services == null) return PoolSources.ofBot(bot, JavaParameters.pools(config, state));
        HostParamScope scope = HostParamScope.over(services.pluginValues());
        try {
            List<JavaParameter> applying = JavaParameters.scan(config, state).stream().filter(scope::shown).toList();
            return PoolSources.of(plugins, BoundMethods.of(applying, config.sourceRoot(), classes),
                    BoundMethods.ofType(applying, config.sourceRoot(), classes), PluginHost.grammar(), services, bot, JavaParameters.pools(config, state));
        } catch (Dealer.Failed e) {
            throw new PooledRuns.Refused(e.getMessage());
        } catch (RuntimeException | LinkageError e) {
            throw new PooledRuns.Refused("The pools could not be read: " + e);
        }
    }

    /**
     * What the loaded plugins say a lone run starts as, dealt nothing (2026-12-04, plan
     * {@code 2026-12-04-params-variants.md} phase 5d): its scope and its world's session lock.
     *
     * @throws PooledRuns.Refused when the plugins cannot be read
     * @throws Dealer.Failed      when a plugin's start step throws
     */
    private PoolSources.Start aloneStart() throws PooledRuns.Refused {
        List<PoolSources.Declared> plugins = declaredPools();
        if (plugins.isEmpty()) return PoolSources.Start.NONE;
        return PoolSources.alone(plugins, HostServices.forProject(config));
    }

    /**
     * Each loaded plugin's pools and start step, a plugin after those it depends on as the host loaded them: one with
     * neither deals nothing, but its start step may still say a run's scope and session locks.
     */
    private static List<PoolSources.Declared> declaredPools() throws PooledRuns.Refused {
        List<PoolSources.Declared> plugins = new ArrayList<>();
        try {
            for (LoadedPlugin plugin : PluginHost.plugins()) {
                List<PluginPool<?>> pools = plugin.plugin().pools();
                plugins.add(new PoolSources.Declared(plugin.coordinate().toString(),
                        pools == null ? List.of() : pools, plugin.plugin()::runStarts));
            }
        } catch (RuntimeException | LinkageError e) {
            throw new PooledRuns.Refused("The plugins' pools could not be read: " + e);
        }
        return plugins;
    }

    /**
     * The Parameters window's identity picker for the bot at {@code config} (spec § Values per account): its parameter
     * whose type is a {@code Key.Identity}, and the identities it can be, its value now then every candidate of the pools
     * that fill it. Read off the bot's last compile ({@link ProjectConfig#compiledOutputPath}) and its files, never an
     * editor's state, so any thread may ask: empty when there is no compile, or the bot has no identity parameter. A
     * pool that cannot be read offers nothing.
     *
     * @param jars the bot's resolved classpath, read where the editor's state is
     */
    public static Optional<Identities.Picker> identities(ProjectConfig config, List<String> jars) {
        ProjectState state = null;
        Path classes = config.compiledOutputPath();
        if (!Files.isDirectory(classes)) return Optional.empty();
        List<String> classpath = new ArrayList<>(List.of(classes.toString()));
        classpath.addAll(jars);
        BotMarks.Declared declared = BotMarks.declared(config, state, PluginHost.plugins());
        Optional<ParamDeclaration> parameter;
        try {
            parameter = Identities.parameter(classpath, declared).flatMap(declared::of);
        } catch (IOException e) {
            return Optional.empty();
        }
        if (parameter.isEmpty()) return Optional.empty();
        Optional<PoolSources.Read> read;
        try {
            read = Optional.of(pools(config, state, HostServices.forProject(config), declaredPools(), classes));
        } catch (PooledRuns.Refused e) {
            read = Optional.empty();
        }
        return Optional.of(Identities.picker(parameter.get(),
                Identities.current(RunVariants.values(config), parameter.get()), read));
    }

    private PooledRuns.Outcome startSeveralCompiled(ProjectState.Snapshot snapshot, SeveralAsk ask,
                                                    StudioServices services)
            throws PooledRuns.Refused, InterruptedException {
        try {
            if (!compileAndWait(snapshot, config.compiledOutputPath())) {
                throw new PooledRuns.Refused("The bot did not compile: see the Run tab.");
            }
        } catch (IOException e) {
            throw new PooledRuns.Refused("The bot could not be compiled: " + e.getMessage());
        }
        List<PoolSources.Declared> plugins = services == null ? List.of() : declaredPools();
        PoolSources.Read read = pools(services, plugins, config.compiledOutputPath());
        Variants.Base base;
        try {
            base = base(snapshot);
        } catch (IOException e) {
            throw new PooledRuns.Refused("The bot's compile could not be read: " + e.getMessage());
        }
        RunVariants.Values values = values();
        // A stop during the compile ends the start here, before any run: as one run's does.
        if (cancelled.get()) throw new PooledRuns.Refused("The runs were stopped before they started.");
        Path outputs = SeveralRuns.outputs(config.projectPath());
        RunRegistry registry = RunRegistry.ofThisPc();
        readyHostValues();
        // A pin of a parameter no pool fills is that row's value of it, over the row.
        RunVariants.SeveralPinned pinned = pinned(ask, read, values);
        PooledRuns.Outcome outcome = PooledRuns.start(bot(), config.projectPath(), read, pinned.ask(), registry,
                row -> RunVariants.keys(base, values, List.of(RunVariants.row(row, read, values.declared()),
                        pinned.set(row.index()))),
                (runId, row) -> {
                    // Each run's row is its own variant: two runs dealt one row share it.
                    VariantSource.Layer dealt = RunVariants.row(row, read, values.declared());
                    RunVariants.Start start = RunVariants.start(base, values, List.of(dealt),
                            // Its row's locks are held already (PooledRuns holds them before it launches).
                            RunVariants.Facts.held(read.start(row.picks())), List.of(pinned.set(row.index())));
                    Variants.Variant variant = start.variant();
                    // The row is the whole tree's: each bot it calls gets the plugin parameters it shares, and a
                    // type's pick into its own parameters of that type.
                    CallRunner calls = CallRunner.of(config.projectPath(), List.of(dealt), RunVariants.byType(row),
                            RunVariants.lent(row, read, values.declared())).prepare();
                    String classpath = String.join(java.io.File.pathSeparator, variant.classpath());
                    BotJvm.Agent agent = BotJvm.pooledAgent(config, state.getSettings(), runId, registry.folder());
                    List<String> command = new ArrayList<>(List.of(config.javaExecutable()));
                    command.addAll(BotJvm.options(state.getSettings()));
                    command.addAll(agent.arguments());
                    // No session hand-off: the project's one live session would put every run on one window.
                    command.addAll(new Launch(null, config.entryClassName(), List.of()).tail(RunWriterJar.after(classpath)));
                    Files.createDirectories(outputs);
                    ProcessBuilder builder = new ProcessBuilder(command).directory(config.projectPath().toFile())
                            .redirectErrorStream(true)
                            .redirectOutput(outputs.resolve(runId + ".log").toFile());
                    // Its own channel, so it calls bots with what it was dealt and its cards are kept (2026-12-03);
                    // its trace stays in its log, out of the one run's view; its frames go out by its id (2026-12-15).
                    TelemetryServer channel = RunTelemetry.start(events, RunTelemetry.pooled(telemetry), builder,
                            Optional.of(HeldRun.dealt(registry, runId)), calls,
                            keeper(runId, start));
                    Process process;
                    try {
                        process = builder.start();
                    } catch (IOException | RuntimeException notStarted) {
                        RunTelemetry.close(channel);
                        throw notStarted;
                    }
                    several.add(process);
                    Variants.use(variant, process.onExit());
                    process.onExit().thenRun(() -> {
                        // Its facts are committed once the changes it sent before its end are kept.
                        RunTelemetry.close(channel);
                        several.remove(process);
                        commitHostValues("Run " + runId + " of " + config.projectPath().getFileName());
                        try {
                            Files.deleteIfExists(agent.plan());
                        } catch (IOException left) {
                            // A plan left beside the classes is read by no later run: each names its own.
                        }
                    });
                    return process;
                });
        return told(outcome, plugins, services, config.compiledOutputPath());
    }

    /**
     * How many runs could start, and what each would be dealt, starting none (plan run-claims, phase 12): compiled
     * into its own folder, so a count asked while runs go overwrites no class they load and waits for none of them.
     * One count at a time.
     */
    private PooledRuns.Outcome countSeveral(ProjectState.Snapshot snapshot, SeveralAsk ask, StudioServices services)
            throws PooledRuns.Refused, InterruptedException {
        synchronized (counting) {
            Path classes = config.projectPath().resolve("target").resolve("botmaker-count");
            try {
                if (!compileAndWait(snapshot, classes)) {
                    throw new PooledRuns.Refused("The bot did not compile: see the Run tab.");
                }
            } catch (IOException e) {
                throw new PooledRuns.Refused("The bot could not be compiled: " + e.getMessage());
            }
            List<PoolSources.Declared> plugins = services == null ? List.of() : declaredPools();
            PoolSources.Read read = pools(services, plugins, classes);
            PooledRuns.Outcome outcome = PooledRuns.start(bot(), config.projectPath(), read,
                    pinned(ask, read, values()).ask(), RunRegistry.ofThisPc(), (runId, row) -> {
                        throw new IllegalStateException("a count starts no run");
                    });
            return told(outcome, plugins, services, classes);
        }
    }

    /** {@code ask}'s pins split by {@link RunVariants#split(SeveralAsk, PoolSources.Read, BotMarks.Declared)}. */
    private static RunVariants.SeveralPinned pinned(SeveralAsk ask, PoolSources.Read read, RunVariants.Values values)
            throws PooledRuns.Refused {
        try {
            return RunVariants.split(ask, read, values.declared());
        } catch (IllegalArgumentException refused) {
            throw new PooledRuns.Refused(refused.getMessage());
        }
    }

    /** {@code outcome} with the plugins' offers when it fell short and the bot's claims, said in the status. */
    private PooledRuns.Outcome told(PooledRuns.Outcome outcome, List<PoolSources.Declared> plugins,
                                    StudioServices services, Path classes) {
        if (!outcome.dealing().complete()) {
            outcome = outcome.offering(PoolSources.offers(plugins, outcome.dealing(), services));
        }
        String unlisted = "";
        try {
            outcome = outcome.claiming(ClaimCalls.in(classes));
        } catch (RuntimeException e) {
            // Only words: the runs are going, and each one's claims are checked as it makes them.
            unlisted = "; the bot's claims could not be listed: " + e.getMessage();
        }
        status(outcome.words() + unlisted);
        return outcome;
    }

    /**
     * Readies the plugins' folders of this PC before a run starts (2026-11-15): each holder class a run's plugin
     * writes into is there. What cannot be readied is said, and the run goes; that plugin's writes are refused.
     */
    private void readyHostValues() {
        for (String said : HostFolders.readyForRun()) System.err.println("[BotMaker] " + said);
    }

    /** Commits what a run that ended wrote into the plugins' folders of this PC, one version per folder. */
    private void commitHostValues(String label) {
        for (String said : HostFolders.afterRun(label)) System.err.println("[BotMaker] " + said);
    }

    /** Who the bot's own elements are held under in the live runs: its folder, the same for every process. */
    private String bot() {
        return SeveralRuns.bot(config.projectPath());
    }

    /**
     * Starts the loopback telemetry server (the Trace tab, and plugins' {@code Runs} listeners) and passes its
     * port and a random token to the bot. Best-effort: if it fails to bind, the bot still runs, untraced.
     */
    private void startTelemetry(ProcessBuilder pb, Optional<HeldRun> held, RunVariants.Start start, CallHost calls) {
        stopTelemetry();
        this.telemetryServer = RunTelemetry.start(events, telemetry, pb, held, calls,
                keeper(held.map(HeldRun::runId).orElse(""), start));
    }

    /**
     * What keeps the changes the run {@code runId} makes during it: the values on this PC and of its identity
     * ({@link RunVariants.Start#identity}), for the next runs, read as they are when it starts (what a forget puts
     * back), and its facts under the keys it started with ({@link RunVariants.Start#facts}). The parameters are read at
     * each change, so one the user marks meanwhile is found.
     */
    RunTelemetry.Keeper keeper(String runId, RunVariants.Start start) {
        Optional<BotValues> values = RunVariants.values(config);
        Map<ParamKey, String> started = new LinkedHashMap<>(values.map(BotValues::bodies).orElse(Map.of()));
        start.identity().ifPresent(folder -> values.ifPresent(mine -> started.putAll(mine.identity(folder).bodies())));
        String label = runId.isEmpty() ? "Changed during a run" : "Changed during run " + runId;
        RunVariants.Kept kept = RunVariants.Kept.all(config, start.facts(), start.identity());
        return RunTelemetry.Keeper.of(
                change -> kept.keep(BotMarks.declared(config, state, PluginHost.plugins()), started, change.key(),
                        change.java(), Instant.ofEpochMilli(change.atMillis()), label),
                () -> kept.ended(runId.isEmpty() ? "Facts of a run" : "Facts of run " + runId), kept.shared(),
                kept::sharedOf);
    }

    private void stopTelemetry() {
        TelemetryServer server = telemetryServer;
        if (server != null) {
            RunTelemetry.close(server);
            telemetryServer = null;
        }
    }

    private void closeConsole() {
        ConsoleBatcher console = activeConsole;
        if (console != null) {
            console.close();
            activeConsole = null;
        }
    }

    public boolean isRunning() { return isRunning.get(); }

    /**
     * The OS pid of the running bot JVM, if one is alive. The bot is launched directly as
     * {@code java -cp … <mainClass>} (no wrapper process), so the launched process <em>is</em> the bot —
     * usable for out-of-band control such as the pilot's {@code SIGSTOP}/{@code SIGCONT} pause/resume.
     */
    public java.util.OptionalLong runningBotPid() {
        if (trying) return tries().runningPid();
        Process p = currentRunningProcess;
        return (p != null && p.isAlive()) ? java.util.OptionalLong.of(p.pid()) : java.util.OptionalLong.empty();
    }
}
