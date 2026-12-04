// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run;

import com.botmaker.bot.params.RunValues;
import com.botmaker.core.project.ProjectConfig;
import com.botmaker.core.run.agent.RunEnd;
import com.botmaker.core.run.agent.RunPlan;
import com.botmaker.core.run.claims.HeldRun;
import com.botmaker.core.run.claims.RunRegistry;
import com.botmaker.core.run.claims.SeveralRuns;
import com.botmaker.core.runtime.JavacRelease;
import com.botmaker.core.services.MavenService;
import com.botmaker.core.services.ProgressReporter;
import com.botmaker.core.sharing.CatalogCopies;
import com.botmaker.core.sharing.UnpackedBots;
import com.botmaker.core.util.ClassPathManager;
import com.botmaker.java.grammar.ParamsFitter;
import com.botmaker.plugin.api.run.SideRun;
import com.botmaker.plugin.api.run.SideRuns;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Stream;

/**
 * The host's {@link SideRuns}: a bot that is not the open project's, compiled into its own {@code target/classes} when
 * its sources changed since the last start, then started as a run is ({@code CodeExecutionService}): the run agent,
 * so its log and report land in its own folder, and each run property as one {@code -D}. Its output goes to
 * {@link #OUTPUT} beside its classes, not to a client: no Run tab shows a bot that is not open.
 *
 * <p>The sources compiled are the runner's: each private parameter file, else its starting copy when the runner has
 * none yet. Every process started is killed when this JVM ends.
 */
public final class SideRunner implements SideRuns {

    /** Where a side run's standard output and error go, below the bot's {@code target/}. */
    public static final String OUTPUT = "botmaker-side-run.log";
    /** What the last compile was of, below the bot's {@code target/}: a start with the same sources compiles nothing. */
    static final String STAMP = "botmaker-side-run.stamp";
    private static final Duration STOP_GRACE = Duration.ofSeconds(5);
    /** Where a fit copies a parameter file before it changes it, as the open bot's run does. */
    private static final String VALUES_BACKUPS = ".botmaker/values-removed";

    /** Told of each run started, once its process exists, so the Remote Pilot can show it. */
    public interface Told {

        /** Nobody is told. */
        Told NOBODY = (runId, bot, properties, ended) -> { };

        /**
         * A run started.
         *
         * @param runId      the run's id in the live runs
         * @param bot        what the registry lists it as
         * @param properties the run properties it was started with, never its environment
         * @param ended      completes when its process ends
         */
        void started(String runId, String bot, Map<String, String> properties, CompletionStage<?> ended);
    }

    private static final Set<Process> LIVE = ConcurrentHashMap.newKeySet();

    private final Told told;

    public SideRunner() {
        this(Told.NOBODY);
    }

    /** A runner that tells {@code told} of each run it starts. */
    public SideRunner(Told told) {
        this.told = told;
    }

    static {
        Runtime.getRuntime().addShutdownHook(new Thread(() -> LIVE.forEach(Process::destroyForcibly),
                "side-run-reaper"));
    }

    @Override
    public SideRun start(Path bot, Map<String, String> properties, Map<String, String> environment)
            throws IOException {
        if (bot == null) throw new IOException("No bot was named to run.");
        Path dir = bot.toAbsolutePath().normalize();
        if (!Files.isRegularFile(dir.resolve("pom.xml")) && UnpackedBots.at(dir).isEmpty()) {
            throw new IOException("There is no bot in " + ProjectConfig.displayDirectory(dir) + ".");
        }
        ProjectConfig config = ProjectConfig.forDirectory(dir);
        MavenService.Resolution resolved = MavenService.resolve(dir, ProgressReporter.NONE);
        if (!resolved.problems().isEmpty()) {
            throw new IOException("Its libraries did not resolve: " + resolved.problems().getFirst());
        }
        List<String> classpath = classpath(config, resolved.jars());
        try {
            compile(config, classpath);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Stopped while it compiled.");
        }
        List<String> command = new ArrayList<>(List.of(config.javaExecutable()));
        command.addAll(BotJvm.options(properties));
        // Live in the registry while it runs, holding nothing: the host that started it for an instance holds that
        // instance, and what the run plays on otherwise it claims itself, against every other run.
        Optional<HeldRun> held = HeldRun.open(RunRegistry.ofThisPc(), SeveralRuns.bot(dir));
        command.addAll(BotJvm.runAgent(config, null, held));
        command.addAll(List.of("-cp", String.join(File.pathSeparator, RunWriterJar.after(classpath)),
                config.entryClassName()));
        ProcessBuilder builder = new ProcessBuilder(command).directory(dir.toFile()).redirectErrorStream(true)
                // appended: the next account's run must not wipe the output of the one that failed
                .redirectOutput(ProcessBuilder.Redirect.appendTo(config.compiledOutputPath().resolveSibling(OUTPUT)
                        .toFile()));
        if (environment != null) environment.forEach((name, value) -> {
            if (name != null && !name.isBlank() && value != null) builder.environment().put(name, value);
        });
        Process process = started(builder, held);
        held.ifPresent(run -> run.movedTo(process.toHandle()));
        held.ifPresent(run -> told.started(run.runId(), SeveralRuns.bot(dir),
                properties == null ? Map.of() : properties, process.onExit()));
        LIVE.add(process);
        process.onExit().thenRun(() -> {
            LIVE.remove(process);
            held.ifPresent(HeldRun::close);
        });
        return new Running(process);
    }

    /** Where a called bot's jars come from: Maven's resolve, or a test's own. */
    @FunctionalInterface
    public interface Libraries {

        /** Maven's resolve of the bot's pom. */
        Libraries MAVEN = dir -> {
            MavenService.Resolution resolved = MavenService.resolve(dir, ProgressReporter.NONE);
            if (!resolved.problems().isEmpty()) {
                throw new IOException("Its libraries did not resolve: " + resolved.problems().getFirst());
            }
            return resolved.jars();
        };

        List<String> jars(Path dir) throws IOException;
    }

    /**
     * A called bot compiled for calls (spec {@code 2026-11-29-bot-contract-design.md} §5.5): its classes, a folder of
     * their own below {@code target/botmaker-calls/}, named by what they were compiled from, and the class path to run
     * them on. {@code target/classes} and the bot's {@code params/} are never touched: a folder open in Studio keeps
     * its own compile and its runner's values.
     */
    public record CallBuild(ProjectConfig config, Path classes, List<String> classpath) {

        public CallBuild {
            classpath = List.copyOf(classpath);
        }
    }

    /** Where calls are compiled to, below a bot's {@code target/}. */
    static final String CALL_BUILDS = "botmaker-calls";
    private static final String BUILT = "built";
    private static final Map<Path, ReentrantLock> CALL_LOCKS = new ConcurrentHashMap<>();
    /** How many call compiles ran in this JVM: what a test reads to see two calls compile once. */
    static final AtomicInteger CALL_COMPILES = new AtomicInteger();
    /** A build of a bot's calls nothing used for this long is removed at its next compile. */
    private static final Duration CALL_BUILD_KEPT = Duration.ofDays(1);
    /** Each build a live call runs on, and how many: never pruned, however old its last start. */
    private static final Map<Path, Integer> CALL_BUILDS_IN_USE = new ConcurrentHashMap<>();

    /**
     * {@code bot} compiled for a call: its sources without its {@code params} package, with its whole
     * {@code starting-params/} (the caller's values reach it by the agent, never by a file). Two calls of one folder
     * compile once, one at a time.
     *
     * @throws IOException with {@code "The bot does not compile: <first error>"} when javac refuses it
     */
    public static CallBuild buildForCall(Path bot, Libraries libraries) throws IOException {
        Path dir = bot.toAbsolutePath().normalize();
        if (!Files.isRegularFile(dir.resolve("pom.xml")) && UnpackedBots.at(dir).isEmpty()) {
            throw new IOException("There is no bot in " + ProjectConfig.displayDirectory(dir) + ".");
        }
        ProjectConfig config = ProjectConfig.forDirectory(dir);
        ReentrantLock lock = CALL_LOCKS.computeIfAbsent(dir, any -> new ReentrantLock());
        lock.lock();
        try {
            List<String> jars = libraries.jars(dir);
            List<String> sources = callSources(config);
            if (sources.isEmpty()) throw new IOException("The bot has no sources.");
            List<String> deps = new ArrayList<>(List.of(config.resourcesRoot().toString()));
            deps.addAll(jars);
            String stamped = config.javacExecutable() + ' ' + JavacRelease.args(config.projectPath()) + '\n'
                    + stamp(sources, deps);
            Path builds = config.compiledOutputPath().resolveSibling(CALL_BUILDS);
            Path build = builds.resolve(hash(stamped));
            Path classes = build.resolve("classes");
            Path built = build.resolve(BUILT);
            if (!Files.isRegularFile(built)) {
                clear(build);
                Files.createDirectories(classes);
                javac(config, deps, classes, sources);
                CALL_COMPILES.incrementAndGet();
                Files.writeString(built, stamped);
                prune(builds, build);
            } else {
                Files.setLastModifiedTime(built, FileTime.from(Instant.now()));
            }
            List<String> classpath = new ArrayList<>(List.of(classes.toString()));
            classpath.addAll(deps);
            return new CallBuild(config, classes, classpath);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Stopped while it compiled.");
        } finally {
            lock.unlock();
        }
    }

    /**
     * Starts {@code build} as a called run held as {@code held}: the agent rewrites each of {@code pooled} to return
     * the caller's value, and the bot's end words go to {@code endWords} when its {@code main} throws. Its output is
     * appended to the bot's {@link #OUTPUT}.
     */
    public static Process startCall(CallBuild build, HeldRun held, List<RunPlan.Pooled> pooled, Path endWords,
                                    Map<String, String> environment) throws IOException {
        return startCall(build, held, pooled, RunValues.none(), endWords, environment);
    }

    /** {@link #startCall(CallBuild, HeldRun, List, Path, Map)} whose parameters answer from {@code values} too. */
    public static Process startCall(CallBuild build, HeldRun held, List<RunPlan.Pooled> pooled, RunValues values,
                                    Path endWords, Map<String, String> environment) throws IOException {
        ProjectConfig config = build.config();
        List<String> command = new ArrayList<>(List.of(config.javaExecutable()));
        command.addAll(BotJvm.options(Map.of(RunEnd.PROPERTY, endWords.toString())));
        command.addAll(BotJvm.callAgent(config, build.classes(), held, pooled, values));
        command.addAll(List.of("-cp", String.join(File.pathSeparator, RunWriterJar.after(build.classpath())),
                config.entryClassName()));
        ProcessBuilder builder = new ProcessBuilder(command).directory(config.projectPath().toFile())
                .redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.appendTo(config.compiledOutputPath().resolveSibling(OUTPUT)
                        .toFile()));
        Files.createDirectories(config.compiledOutputPath().getParent());
        environment.forEach((name, value) -> {
            if (name != null && !name.isBlank() && value != null) builder.environment().put(name, value);
        });
        Process process = builder.start();
        held.movedTo(process.toHandle());
        LIVE.add(process);
        process.onExit().thenRun(() -> LIVE.remove(process));
        keep(build.classes().getParent(), process.onExit());
        return process;
    }

    /**
     * Starts {@code build} as the run {@code runId} of a bot that is not open (plan
     * {@code 2026-11-29-run-page-and-open-bots.md} phase 3): the agent rewrites each of {@code pooled}, and its output
     * goes to that run's log of {@link SeveralRuns#log}. This core's end ends it, as it ends a call.
     *
     * @param afterEnd what the run's end does once its process is gone (its plan forgotten, its values committed)
     */
    public static Process startHome(CallBuild build, String runId, List<RunPlan.Pooled> pooled, Path registry,
                                    Runnable afterEnd) throws IOException {
        ProjectConfig config = build.config();
        BotJvm.Agent agent = BotJvm.homeAgent(config, build.classes(), runId, pooled, registry);
        List<String> command = new ArrayList<>(List.of(config.javaExecutable()));
        command.addAll(BotJvm.options(Map.of()));
        command.addAll(agent.arguments());
        command.addAll(List.of("-cp", String.join(File.pathSeparator, RunWriterJar.after(build.classpath())),
                config.entryClassName()));
        Path log = SeveralRuns.log(config.projectPath(), runId);
        Process process;
        try {
            Files.createDirectories(log.getParent());
            process = new ProcessBuilder(command).directory(config.projectPath().toFile())
                    .redirectErrorStream(true).redirectOutput(log.toFile()).start();
        } catch (IOException notStarted) {
            Files.deleteIfExists(agent.plan());
            throw notStarted;
        }
        LIVE.add(process);
        process.onExit().thenRun(() -> {
            LIVE.remove(process);
            try {
                Files.deleteIfExists(agent.plan());
            } catch (IOException left) {
                // A plan left beside the classes is read by no later run: each names its own.
            }
            afterEnd.run();
        });
        keep(build.classes().getParent(), process.onExit());
        return process;
    }

    /** Keeps {@code build} from {@link #prune} until {@code until} completes: a live call loads its classes lazily. */
    static void keep(Path build, CompletableFuture<?> until) {
        CALL_BUILDS_IN_USE.merge(build, 1, Integer::sum);
        until.whenComplete((any, error) -> CALL_BUILDS_IN_USE.computeIfPresent(build,
                (path, count) -> count > 1 ? count - 1 : null));
    }

    /** The bot's sources for a call: every source but its {@code params} package's, then its starting copies. */
    static List<String> callSources(ProjectConfig config) {
        Path params = config.parametersPackageDir().toAbsolutePath().normalize();
        List<String> out = new ArrayList<>();
        for (String file : ClassPathManager.findJavaFiles(config.sourceRoot())) {
            if (!Path.of(file).toAbsolutePath().normalize().startsWith(params)) out.add(file);
        }
        Path starting = config.projectPath().resolve(ParamsFitter.STARTING);
        if (Files.isDirectory(starting)) out.addAll(ClassPathManager.findJavaFiles(starting));
        return out;
    }

    private static void javac(ProjectConfig config, List<String> classpath, Path classes, List<String> sources)
            throws IOException, InterruptedException {
        List<String> command = new ArrayList<>(List.of(config.javacExecutable(),
                "-cp", String.join(File.pathSeparator, classpath),
                "-d", classes.toString(), "-encoding", "UTF-8", "-nowarn"));
        command.addAll(JavacRelease.args(config.projectPath()));
        command.addAll(sources);
        Process javac = new ProcessBuilder(command).directory(config.projectPath().toFile())
                .redirectErrorStream(true).start();
        String output = new String(javac.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        if (javac.waitFor() != 0) {
            List<String> errors = TreeCompile.errorLines(output, config.projectPath());
            throw new IOException("The bot does not compile: "
                    + (errors.isEmpty() ? output.strip() : errors.getFirst()));
        }
    }

    /**
     * Removes each build of {@code builds} but {@code kept} that no call started on for {@link #CALL_BUILD_KEPT} and
     * no live call runs on.
     */
    private static void prune(Path builds, Path kept) {
        try (Stream<Path> each = Files.list(builds)) {
            Instant before = Instant.now().minus(CALL_BUILD_KEPT);
            for (Path build : each.filter(path -> !path.equals(kept) && !CALL_BUILDS_IN_USE.containsKey(path))
                    .toList()) {
                Path built = build.resolve(BUILT);
                if (!Files.isRegularFile(built) || Files.getLastModifiedTime(built).toInstant().isBefore(before)) {
                    clear(build);
                }
            }
        } catch (IOException e) {
            // an old build stays; the next compile tries again
        }
    }

    private static String hash(String text) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest, 0, 12);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Through {@link CatalogCopies#live()}: the bot list's own copies, an official bot only. */
    @Override
    public Path catalogCopy(String repo) throws IOException {
        return CatalogCopies.live().copyOf(repo);
    }

    /** {@code builder} started; {@code held} freed when it cannot start. */
    private static Process started(ProcessBuilder builder, Optional<HeldRun> held) throws IOException {
        try {
            return builder.start();
        } catch (IOException | RuntimeException e) {
            held.ifPresent(HeldRun::close);
            throw e;
        }
    }

    /** The compiled classes, the resources, then the bot's jars. */
    private static List<String> classpath(ProjectConfig config, List<String> jars) {
        List<String> out = new ArrayList<>(List.of(config.compiledOutputPath().toString(),
                config.resourcesRoot().toString()));
        out.addAll(jars);
        return out;
    }

    /** Compiles the bot into its classes, unless its sources are those of the last compile. */
    private static void compile(ProjectConfig config, List<String> classpath) throws IOException, InterruptedException {
        fitParams(config);
        List<String> sources = sources(config);
        if (sources.isEmpty()) throw new IOException("The bot has no sources.");
        Path stamp = config.compiledOutputPath().resolveSibling(STAMP);
        String stamped = config.javacExecutable() + ' ' + JavacRelease.args(config.projectPath()) + '\n'
                + stamp(sources, classpath);
        if (Files.isDirectory(config.compiledOutputPath()) && Files.isRegularFile(stamp)
                && Files.readString(stamp).equals(stamped)) {
            return;
        }
        // a class whose source is gone must not stay on the run's classpath
        clear(config.compiledOutputPath());
        Files.createDirectories(config.compiledOutputPath());
        javac(config, classpath, config.compiledOutputPath(), sources);
        Files.writeString(stamp, stamped);
    }

    /**
     * Fits the runner's {@code params/} to the bot's {@code starting-params/} ({@link ParamsFitter#onDisk}), as each of
     * the open bot's compiles does: a parameter a newer tag added is filled, one it dropped is removed, the runner's
     * values kept. A fit that fails leaves the files as they were, and javac says the rest.
     */
    private static void fitParams(ProjectConfig config) {
        Path params = config.parametersPackageDir().toAbsolutePath().normalize();
        Path starting = config.projectPath().resolve(ParamsFitter.STARTING);
        if (!Files.isDirectory(params) || !Files.isDirectory(starting)) return;
        try {
            ParamsFitter.onDisk(JavacRelease.level(config.projectPath()), params, starting,
                    config.projectPath().resolve(VALUES_BACKUPS));
        } catch (IOException | UncheckedIOException e) {
            // the files are as they were
        }
    }

    /** Deletes the classes of the last compile, which only this runner writes. */
    private static void clear(Path classes) throws IOException {
        if (!Files.isDirectory(classes)) return;
        try (Stream<Path> walk = Files.walk(classes)) {
            for (Path each : walk.sorted(Comparator.reverseOrder()).toList()) Files.delete(each);
        }
    }

    /**
     * The bot's sources: each private parameter file the runner has, else its starting copy ({@code starting-params/}),
     * so a run copy never opened still compiles with its author's values.
     */
    static List<String> sources(ProjectConfig config) {
        Path params = config.parametersPackageDir().toAbsolutePath().normalize();
        Path starting = config.projectPath().resolve(ParamsFitter.STARTING).toAbsolutePath().normalize();
        List<String> out = new ArrayList<>(ClassPathManager.findJavaFiles(config.sourceRoot()));
        if (Files.isDirectory(starting)) {
            for (String file : ClassPathManager.findJavaFiles(starting)) {
                Path relative = starting.relativize(Path.of(file).toAbsolutePath().normalize());
                if (!Files.isRegularFile(params.resolve(relative))) out.add(file);
            }
        }
        return out;
    }

    /** Each source's path, size and time, and the classpath: what a compile's classes follow from. */
    private static String stamp(List<String> sources, List<String> classpath) throws IOException {
        StringBuilder out = new StringBuilder(String.join(File.pathSeparator, classpath)).append('\n');
        for (String source : sources.stream().sorted().toList()) {
            Path file = Path.of(source);
            out.append(source).append(' ').append(Files.size(file)).append(' ')
                    .append(Files.getLastModifiedTime(file).toMillis()).append('\n');
        }
        return out.toString();
    }

    /** One started run. */
    private record Running(Process process) implements SideRun {

        @Override
        public boolean isRunning() {
            return process.isAlive();
        }

        @Override
        public OptionalInt await(Duration limit) throws InterruptedException {
            long millis = limit == null ? 0 : Math.max(0, limit.toMillis());
            return process.waitFor(millis, TimeUnit.MILLISECONDS) ? OptionalInt.of(process.exitValue())
                    : OptionalInt.empty();
        }

        @Override
        public void stop() {
            if (!process.isAlive()) return;
            process.destroy();
            try {
                if (!process.waitFor(STOP_GRACE.toMillis(), TimeUnit.MILLISECONDS)) process.destroyForcibly();
            } catch (InterruptedException e) {
                process.destroyForcibly();
                Thread.currentThread().interrupt();
            }
        }
    }
}
