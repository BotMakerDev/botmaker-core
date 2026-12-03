// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run;

import com.botmaker.core.calls.CallRunner;
import com.botmaker.core.calls.CalledBots;
import com.botmaker.core.calls.TakesFile;
import com.botmaker.core.calls.CallChecks;
import com.botmaker.core.event.CoreEvent;
import com.botmaker.core.runtime.JavacRelease;
import com.botmaker.core.runtime.RunFolders;
import com.botmaker.java.edit.BotsWriter;
import com.botmaker.java.edit.TakesWriter;
import com.botmaker.java.grammar.ParamsFitter;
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
import com.botmaker.core.plugin.PluginHost;
import com.botmaker.core.project.params.JavaParameter;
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
import java.io.UncheckedIOException;
import java.nio.file.StandardCopyOption;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.Collectors;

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
    /** The files, below the source root, the last {@link #checkCalls} marked: the next clears those it no longer does. */
    private volatile Set<String> callMarked = Set.of();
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
        // entryClassName(), not mainClassName(): the entry class is named after the project only in a
        // project Studio created and the user has not renamed. One made from a published template
        // keeps its author's class name, which is the whole point of a template arriving as shipped.
        launch(snapshot, null, null, () -> new Launch(null, config.entryClassName(), List.of()));
    }

    /**
     * Runs a plugin's declared run {@code title} as {@link #runCode} runs the bot — compile, version, run folder,
     * telemetry, the end-of-run dialog — with {@code mainClass} as the JVM's main and the bot's value holders
     * ({@link TrialCaller#holderBinaryNames}) as its arguments, and {@code arguments}, as {@code RunEntry.arguments}
     * gave them, its {@code RunArguments}. Call it on the FX thread: the sources are read now.
     */
    public void runEntry(ProjectState.Snapshot snapshot, String title, String mainClass, String arguments) {
        Supplier<BotIndex> index = BotSources.prepareIndex(config, state);
        launch(snapshot, null, null, () -> new Launch(title, mainClass, TrialCaller.holderBinaryNames(index.get()),
                arguments));
    }

    /**
     * ▶ Try: compiles the project as {@link #runCode} does, then {@code caller} beside it in
     * {@code target/botmaker-trial/} — never in the project's sources — and runs the caller as a run, with its
     * console, its trace, Stop and the run bar. No version is taken: a try is not the bot running.
     *
     * @param label what is tried, for the status line
     */
    public void tryCode(ProjectState.Snapshot snapshot, TrialCaller.Source caller, String label) {
        launch(snapshot, caller, label, null);
    }

    /** {@code run} is what a run (not a try) starts, asked for off the FX thread once the compile passed. */
    private void launch(ProjectState.Snapshot snapshot, TrialCaller.Source trial, String label,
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
                    // The bot's classes load per try, beside the caller; the warm JVM holds the dependencies.
                    int code = tries().run(tryHostCommand(snapshot), tracePlanText(), config.projectPath(),
                            List.of(classes, config.compiledOutputPath()), trial.className());
                    status(switch (code) {
                        case 0 -> "Tried " + label + ".";
                        case 130, -1 -> "Try stopped.";
                        default -> "Try failed — see the Run tab.";
                    });
                    return;
                }
                String classpath = buildRuntimeClasspath(snapshot);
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
                // Live in the registry like a pooled run, holding nothing: what it plays on it claims, against them.
                held = HeldRun.open(RunRegistry.ofThisPc(), bot());
                List<String> command = new ArrayList<>(List.of(config.javaExecutable()));
                command.addAll(BotJvm.options(state.getSettings()));
                command.addAll(BotJvm.keepingRunAgent(config, state.getSettings(), held));
                command.addAll(sessionHandoffArguments());
                command.addAll(launch.tail(classpath));
                ProcessBuilder pb = new ProcessBuilder(command)
                        .directory(config.projectPath().toFile());

                startTelemetry(pb, held);
                readyHostValues();
                currentRunningProcess = pb.start();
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
                held.ifPresent(HeldRun::close);
                // This run's folder, read while no next run can have made its own.
                String endedRun = ran ? RunFolders.latest(config.projectPath()).map(Path::toString).orElse("") : "";
                // What the run wrote to its parameters is on disk: read back, so the next edit lands on it.
                if (ran) sourcesWritten.run();
                if (ran) commitHostValues("Run of " + config.projectPath().getFileName());
                isRunning.set(false);
                currentRunningProcess = null;
                closeConsole();
                stopTelemetry();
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
        command.addAll(List.of("-cp", cp.toString(), TryHost.class.getName()));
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

    /** Builds {@code <compiledOutput><sep><resources><sep><dep jars...>} for launching/compiling the project. */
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
        // A private parameter file never stops a build (2026-11-04): fitted to its starting copy first, reset from it
        // when javac still refuses the file alone.
        fitParams();

        if (!checkCalls()) return false;

        Files.createDirectories(compiledOutputPath);
        StringBuilder output = new StringBuilder();
        boolean compiled = compileSources(snapshot, compiledOutputPath, output);
        List<Path> refused = compiled ? List.of() : refusedParams(output.toString());
        if (!refused.isEmpty()) {
            Path pass = config.projectPath().resolve(VALUES_BACKUPS).resolve("refused-" + System.currentTimeMillis());
            Path params = config.parametersPackageDir().toAbsolutePath().normalize();
            for (Path file : refused) {
                Path relative = params.relativize(file);
                Path starting = config.projectPath().resolve(ParamsFitter.STARTING).resolve(relative);
                Files.createDirectories(pass.resolve(relative).getParent());
                Files.copy(file, pass.resolve(relative), StandardCopyOption.REPLACE_EXISTING);
                String reset = Files.readString(starting);
                Files.writeString(file, reset);
                warn("WARN " + config.projectPath().relativize(file) + " did not compile and was reset to its"
                        + " starting copy. A copy is in " + config.projectPath().relativize(pass) + ".");
            }
            sourcesWritten.run();
            compiled = compileSources(snapshot, compiledOutputPath, new StringBuilder());
        }
        // Only if the disk still holds what javac read: a write since would make a state nobody compiled the good one.
        if (compiled && snapshot.onDisk()) Checkpoints.recordCompiled(config.projectPath());
        return compiled;
    }

    /** Where a parameter file is copied before Studio fits or resets it: in no version, beside the plugins' state. */
    private static final String VALUES_BACKUPS = ".botmaker/values-removed";

    /**
     * Fits {@code params/} to {@code starting-params/} ({@link ParamsFitter#onDisk}), one WARN per file changed: run
     * before each compile and on open, which fills a fresh copy. Never throws: a fit that fails leaves the files as
     * they were.
     */
    public void fitParams() {
        fitBots();
        fitTakes();
        Path params = config.parametersPackageDir().toAbsolutePath().normalize();
        List<ParamsFitter.Fitted> fitted;
        try {
            fitted = ParamsFitter.onDisk(state.level(), params, config.projectPath().resolve(ParamsFitter.STARTING),
                    config.projectPath().resolve(VALUES_BACKUPS));
        } catch (IOException | UncheckedIOException e) {
            warn("WARN parameters could not be fitted to their starting copy: " + e.getMessage());
            return;
        }
        if (fitted.isEmpty()) return;
        fitted.forEach(each -> warn("WARN params/" + each.sentence() + " A copy is in " + VALUES_BACKUPS + "."));
        sourcesWritten.run();
    }

    /**
     * Writes {@code <base>.calls.Bots} from the pom's bot links when it differs (spec 2026-11-29 §5.3): one constant
     * per linked bot. A bot that links none and has no such file gets none. Never throws.
     */
    private void fitBots() {
        Path file = config.mainPackageDir().resolve(BotsWriter.PACKAGE).resolve(BotsWriter.CLASS + ".java");
        try {
            List<BotsWriter.Pinned> links = CalledBots.links(config.projectPath()).stream()
                    .map(link -> new BotsWriter.Pinned(link.bot(), link.version())).toList();
            if (links.isEmpty() && !Files.exists(file)) return;
            String source = BotsWriter.source(state.level(), config.mainPackage(), links);
            if (Files.isRegularFile(file) && Files.readString(file).equals(source)) return;
            Files.createDirectories(file.getParent());
            Files.writeString(file, source);
        } catch (IOException | RuntimeException e) {
            warn("WARN the names of the bots this bot calls could not be written: " + e.getMessage());
            return;
        }
        sourcesWritten.run();
    }

    /**
     * Writes {@code <base>.calls.Takes} from the bot's {@code starting-params/} when it differs (spec 2026-12-03):
     * what a caller can set of this bot. A bot with no parameters and no such file gets none. Never throws.
     */
    private void fitTakes() {
        Path file = config.mainPackageDir().resolve(TakesWriter.PACKAGE).resolve(TakesWriter.CLASS + ".java");
        try {
            if (!TakesFile.write(state.level(), config.mainPackage(), file,
                    TakesFile.parameters(state.level(), config.projectPath()))) return;
        } catch (IOException | RuntimeException e) {
            warn("WARN what a caller can set of this bot could not be written: " + e.getMessage());
            return;
        }
        sourcesWritten.run();
    }

    /**
     * Whether every call of a bot this bot calls can hand it what it takes (spec 2026-12-03, {@link CallChecks}): each
     * that cannot is an error at its line, printed as javac's are and told as {@code Diagnostics}, and the compile is
     * refused. A check that cannot read the bots passes, the call itself saying why at its run; never asks the network.
     */
    private boolean checkCalls() {
        Path project = config.projectPath();
        List<CallChecks.Problem> problems;
        try {
            problems = CallChecks.check(state.level(), project, StudioProjectSettings.devModeIn(project));
        } catch (IOException | RuntimeException e) {
            warn("WARN the calls of other bots could not be checked: " + e.getMessage());
            return true;
        }
        Path root = config.sourceRoot().toAbsolutePath().normalize();
        Map<String, List<CoreEvent.Diagnostics.Problem>> byFile = new LinkedHashMap<>();
        for (CallChecks.Problem problem : problems) {
            print(project.relativize(problem.file()) + ":" + problem.line() + ": error: " + problem.why() + "\n");
            byFile.computeIfAbsent(root.relativize(problem.file().toAbsolutePath().normalize()).toString(),
                    file -> new ArrayList<>()).add(new CoreEvent.Diagnostics.Problem(
                    "", CoreEvent.Diagnostics.Severity.ERROR, problem.line(), problem.why()));
        }
        // A file marked by the last check and fixed since is told an empty list, which clears its marks.
        for (String fixed : callMarked) byFile.putIfAbsent(fixed, List.of());
        byFile.forEach((file, each) -> events.accept(new CoreEvent.Diagnostics(file, each)));
        callMarked = byFile.entrySet().stream().filter(entry -> !entry.getValue().isEmpty()).map(Map.Entry::getKey)
                .collect(Collectors.toUnmodifiableSet());
        return problems.isEmpty();
    }

    /**
     * The params files to reset when javac's {@code output} names errors in params files alone, each with a starting
     * copy. An error anywhere else (a class mid-edit, a dependency that did not resolve) may be what the file trips
     * on, so then none is reset.
     */
    private List<Path> refusedParams(String output) {
        Path params = config.parametersPackageDir().toAbsolutePath().normalize();
        Path starting = config.projectPath().resolve(ParamsFitter.STARTING);
        List<Path> files = TreeCompile.errorFiles(output).stream()
                .map(file -> (file.isAbsolute() ? file : config.projectPath().resolve(file)).toAbsolutePath().normalize())
                .distinct().toList();
        boolean all = !files.isEmpty() && files.stream().allMatch(file -> file.startsWith(params)
                && Files.isRegularFile(starting.resolve(params.relativize(file))));
        return all ? files : List.of();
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
        // With no host services a plugin's pool has nothing to read its candidates from: the bot's own only.
        if (services == null) return PoolSources.ofBot(bot(), JavaParameters.pools(config, state));
        HostParamScope scope = HostParamScope.over(services.pluginValues());
        try {
            List<JavaParameter> applying = JavaParameters.scan(config, state).stream().filter(scope::shown).toList();
            return PoolSources.of(plugins, BoundMethods.of(applying, config.sourceRoot(), classes),
                    BoundMethods.ofType(applying, config.sourceRoot(), classes), PluginHost.grammar(), services, bot(), JavaParameters.pools(config, state));
        } catch (Dealer.Failed e) {
            throw new PooledRuns.Refused(e.getMessage());
        } catch (RuntimeException | LinkageError e) {
            throw new PooledRuns.Refused("The pools could not be read: " + e);
        }
    }

    /** Each loaded plugin's pools, a plugin after those it depends on as the host loaded them. */
    private static List<PoolSources.Declared> declaredPools() throws PooledRuns.Refused {
        List<PoolSources.Declared> plugins = new ArrayList<>();
        try {
            for (LoadedPlugin plugin : PluginHost.plugins()) {
                List<PluginPool<?>> pools = plugin.plugin().pools();
                if (pools != null && !pools.isEmpty()) {
                    plugins.add(new PoolSources.Declared(plugin.coordinate().toString(), pools));
                }
            }
        } catch (RuntimeException | LinkageError e) {
            throw new PooledRuns.Refused("The plugins' pools could not be read: " + e);
        }
        return plugins;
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
        Optional<String> unfit = PooledRuns.unfit(config.compiledOutputPath(), read);
        if (unfit.isPresent()) throw new PooledRuns.Refused(unfit.get());
        String classpath = buildRuntimeClasspath(snapshot);
        // A stop during the compile ends the start here, before any run: as one run's does.
        if (cancelled.get()) throw new PooledRuns.Refused("The runs were stopped before they started.");
        Path outputs = SeveralRuns.outputs(config.projectPath());
        RunRegistry registry = RunRegistry.ofThisPc();
        readyHostValues();
        PooledRuns.Outcome outcome = PooledRuns.start(bot(), config.projectPath(), read, ask, registry,
                (runId, pooled) -> {
                    BotJvm.Agent agent = BotJvm.pooledAgent(config, state.getSettings(), runId, pooled,
                            registry.folder());
                    List<String> command = new ArrayList<>(List.of(config.javaExecutable()));
                    command.addAll(BotJvm.options(state.getSettings()));
                    command.addAll(agent.arguments());
                    // No session hand-off: the project's one live session would put every run on one window.
                    command.addAll(new Launch(null, config.entryClassName(), List.of()).tail(classpath));
                    Files.createDirectories(outputs);
                    ProcessBuilder builder = new ProcessBuilder(command).directory(config.projectPath().toFile())
                            .redirectErrorStream(true)
                            .redirectOutput(outputs.resolve(runId + ".log").toFile());
                    // Its own channel, so it calls bots with what it was dealt and its cards are kept (2026-12-03);
                    // its trace stays in its log, out of the one run's view.
                    TelemetryServer channel = RunTelemetry.start(events, RunTelemetry.Listener.NONE, builder,
                            Optional.of(HeldRun.dealt(registry, runId)), CallRunner.of(config.projectPath()));
                    Process process;
                    try {
                        process = builder.start();
                    } catch (IOException | RuntimeException notStarted) {
                        if (channel != null) channel.close();
                        throw notStarted;
                    }
                    several.add(process);
                    process.onExit().thenRun(() -> {
                        if (channel != null) channel.close();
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
            Optional<String> unfit = PooledRuns.unfit(classes, read);
            if (unfit.isPresent()) throw new PooledRuns.Refused(unfit.get());
            PooledRuns.Outcome outcome = PooledRuns.start(bot(), config.projectPath(), read, ask,
                    RunRegistry.ofThisPc(), (runId, pooled) -> {
                        throw new IllegalStateException("a count starts no run");
                    });
            return told(outcome, plugins, services, classes);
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
    private void startTelemetry(ProcessBuilder pb, Optional<HeldRun> held) {
        stopTelemetry();
        this.telemetryServer = RunTelemetry.start(events, telemetry, pb, held, CallRunner.of(config.projectPath()));
    }

    private void stopTelemetry() {
        TelemetryServer server = telemetryServer;
        if (server != null) {
            server.close();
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
