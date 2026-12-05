// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run;

import com.botmaker.core.calls.LinkedLibraries;
import com.botmaker.core.project.ProjectConfig;
import com.botmaker.core.run.agent.RunEnd;
import com.botmaker.core.run.claims.HeldRun;
import com.botmaker.core.run.claims.RunRegistry;
import com.botmaker.core.run.claims.SeveralRuns;
import com.botmaker.core.run.variant.RunVariants;
import com.botmaker.core.run.variant.Variants;
import com.botmaker.core.services.MavenService;
import com.botmaker.core.services.ProgressReporter;
import com.botmaker.core.sharing.CatalogCopies;
import com.botmaker.core.sharing.UnpackedBots;
import com.botmaker.plugin.api.run.SideRun;
import com.botmaker.plugin.api.run.SideRuns;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * The host's {@link SideRuns}: a bot that is not the open project's, started on its {@link Variants.Base} (compiled
 * once per source hash, below {@code target/botmaker-variants/}), as a run is ({@code CodeExecutionService}): the run
 * agent, so its log and report land in its own folder, and each run property as one {@code -D}. Its output goes to
 * {@link #OUTPUT} below its {@code target/}, not to a client: no Run tab shows a bot that is not open. Calls and runs of
 * a bot that is not open start here too ({@link #startCall}, {@link #startHome}), on the variant their caller built.
 *
 * <p>Every process started is killed when this JVM ends.
 */
public final class SideRunner implements SideRuns {

    /** Where a side run's standard output and error go, below the bot's {@code target/}. */
    public static final String OUTPUT = "botmaker-side-run.log";
    private static final Duration STOP_GRACE = Duration.ofSeconds(5);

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
        MavenService.Resolution resolved = MavenService.resolve(dir, ProgressReporter.NONE);
        if (!resolved.problems().isEmpty()) {
            throw new IOException("Its libraries did not resolve: " + resolved.problems().getFirst());
        }
        // The library-bots it links too (plan params-variants phase 5h).
        List<String> jars = new ArrayList<>(resolved.jars());
        jars.addAll(LinkedLibraries.classpath(dir, resolved.jars()));
        Variants.Base base = Variants.base(dir, any -> jars);
        ProjectConfig config = base.config();
        Variants.Variant build = RunVariants.forRun(base, RunVariants.Values.ofClosed(config));
        List<String> command = new ArrayList<>(List.of(config.javaExecutable()));
        command.addAll(BotJvm.options(properties));
        // Live in the registry while it runs, holding nothing: the host that started it for an instance holds that
        // instance, and what the run plays on otherwise it claims itself, against every other run.
        Optional<HeldRun> held = HeldRun.open(RunRegistry.ofThisPc(), SeveralRuns.bot(dir));
        command.addAll(BotJvm.sideAgent(config, base.classes(), held));
        command.addAll(List.of("-cp", String.join(File.pathSeparator, RunWriterJar.after(build.classpath())),
                config.entryClassName()));
        Files.createDirectories(config.compiledOutputPath().getParent());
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
        Variants.use(build, process.onExit());
        process.onExit().thenRun(() -> {
            LIVE.remove(process);
            held.ifPresent(HeldRun::close);
        });
        return new Running(process);
    }

    /**
     * Starts {@code build} as a called run held as {@code held}: the bot's end words go to {@code endWords} when its
     * {@code main} throws. Its output is appended to the bot's {@link #OUTPUT}.
     */
    public static Process startCall(Variants.Variant build, HeldRun held, Path endWords,
                                    Map<String, String> environment) throws IOException {
        ProjectConfig config = build.base().config();
        List<String> command = new ArrayList<>(List.of(config.javaExecutable()));
        command.addAll(BotJvm.options(Map.of(RunEnd.PROPERTY, endWords.toString())));
        command.addAll(BotJvm.callAgent(config, build.base().classes(), held));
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
        Variants.use(build, process.onExit());
        return process;
    }

    /**
     * Starts {@code build} as the run {@code runId} of a bot that is not open (plan
     * {@code 2026-11-29-run-page-and-open-bots.md} phase 3): its output goes to that run's log of
     * {@link SeveralRuns#log}. This core's end ends it, as it ends a call.
     *
     * @param afterEnd what the run's end does once its process is gone (its plan forgotten, its values committed)
     */
    public static Process startHome(Variants.Variant build, String runId, Path registry, Runnable afterEnd)
            throws IOException {
        ProjectConfig config = build.base().config();
        BotJvm.Agent agent = BotJvm.homeAgent(config, build.base().classes(), runId, registry);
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
        Variants.use(build, process.onExit());
        return process;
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
