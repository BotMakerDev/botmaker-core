// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.calls;

import com.botmaker.bot.calls.CallResult;
import com.botmaker.bot.calls.CalledBot;
import com.botmaker.bot.params.RunValues;
import com.botmaker.core.event.CoreEvent;
import com.botmaker.core.project.StudioProjectSettings;
import com.botmaker.core.run.CallHost;
import com.botmaker.core.run.RunTelemetry;
import com.botmaker.core.run.SideRunner;
import com.botmaker.core.run.agent.RunAgent;
import com.botmaker.core.run.agent.RunPlan;
import com.botmaker.core.run.agent.run.CallAsk;
import com.botmaker.core.plugin.PluginHost;
import com.botmaker.core.run.claims.DealtValues;
import com.botmaker.core.run.claims.HeldRun;
import com.botmaker.core.run.claims.RunRegistry;
import com.botmaker.core.run.claims.SeveralRuns;
import com.botmaker.core.runtime.JavacRelease;
import com.botmaker.core.services.MavenService;
import com.botmaker.core.services.ProgressReporter;
import com.botmaker.core.sharing.BmkOpen;
import com.botmaker.core.sharing.CatalogIndex;
import com.botmaker.core.sharing.UnpackedBots;
import com.botmaker.java.parse.JavaLevel;
import com.botmaker.plugin.api.TraceLine;
import com.botmaker.plugin.api.source.ManagedParam;
import com.botmaker.plugin.api.source.ManagedValue;
import com.botmaker.shared.ipc.IpcEnv;
import com.botmaker.shared.ipc.TelemetryEvent;
import com.botmaker.shared.ipc.TelemetryServer;
import com.fasterxml.jackson.core.JsonProcessingException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Runs a call of another bot (spec {@code 2026-11-29-bot-contract-design.md} §5.5): always its own process, built from
 * the linked bot's folder or {@code .bmk} ({@link SideRunner#buildForCall}), on the caller's values ({@link CallValues}),
 * live in the registry under its caller, whose claims it is lent. It ends with its caller: a caller's process that ends
 * stops it. Its own calls are served the same way, from its folder.
 *
 * <p>Its end is the call's {@link CallResult}: {@code 0} done, {@code Ending.fail}'s words (or any exception's) failed,
 * a stop stopped, a bot that does not compile failed with its first error.
 */
public final class CallRunner implements CallHost {

    /** The key the call's card is kept under on its caller, as a plugin's status is. */
    public static final String CARD = "botmaker:calls";
    private static final Set<Integer> SIGNALLED = Set.of(130, 137, 143);

    private final Path caller;
    private final Supplier<Boolean> devMode;
    private final CalledBots.Places places;
    private final SideRunner.Libraries libraries;
    private final RunRegistry registry;

    /**
     * Calls of the bot in {@code caller}, each found by {@link CalledBots#resolve} in {@code places} (dev mode read at
     * each call), its libraries by {@code libraries}, and held in {@code registry}.
     */
    public CallRunner(Path caller, Supplier<Boolean> devMode, CalledBots.Places places,
                      SideRunner.Libraries libraries, RunRegistry registry) {
        this.caller = caller.toAbsolutePath().normalize();
        this.devMode = devMode;
        this.places = places;
        this.libraries = libraries;
        this.registry = registry;
    }

    /** The open bot's calls, as this PC finds and runs them. */
    public static CallRunner of(Path caller) {
        return new CallRunner(caller, () -> StudioProjectSettings.devModeIn(caller), CalledBots.Places.ofThisPc(),
                SideRunner.Libraries.MAVEN, RunRegistry.ofThisPc());
    }

    @Override
    public CallAsk.Answer call(String ask, Optional<HeldRun> callerRun, Consumer<TelemetryEvent.Status> card,
                               Consumer<CoreEvent> events) {
        return call(ask, callerRun, card, events, RunTelemetry.Listener.NONE);
    }

    @Override
    public CallAsk.Answer call(String ask, Optional<HeldRun> callerRun, Consumer<TelemetryEvent.Status> card,
                               Consumer<CoreEvent> events, RunTelemetry.Listener trace) {
        CallAsk read;
        CalledBot bot;
        try {
            read = CallAsk.read(ask);
            bot = CalledBot.from(read.bot());
        } catch (JsonProcessingException | RuntimeException e) {
            return CallAsk.Answer.of(new CallResult.Failed("the call could not be read: " + e.getMessage()));
        }
        card.accept(waiting(bot));
        try {
            return CallAsk.Answer.of(run(bot, read, callerRun.map(HeldRun::runId).orElse(""), events,
                    tracedAs(bot, trace)));
        } finally {
            card.accept(TelemetryEvent.Status.none(CARD));
        }
    }

    /** The plugin parameters a called bot takes from its caller ({@code followsCaller}); none when no plugin loads. */
    private static List<ManagedValue<?>> followed() {
        try {
            return PluginHost.managedValues().stream()
                    .filter(value -> value instanceof ManagedParam<?> param && param.followsCaller())
                    .toList();
        } catch (RuntimeException | LinkageError e) {
            return List.of();
        }
    }

    /** The card a caller shows while its call goes. */
    static TelemetryEvent.Status waiting(CalledBot bot) {
        return new TelemetryEvent.Status(CARD, "waiting on " + bot.artifactId(), 0, 0, List.of(), List.of(), false);
    }

    /**
     * {@code to}, each line of {@code bot}'s run its source named by the bot's artifact id first, so its caller's
     * console says whose it is: {@code GoogleSignOut · Emulator}. Its frames are its own run's, never shown there.
     */
    static RunTelemetry.Listener tracedAs(CalledBot bot, RunTelemetry.Listener to) {
        return new RunTelemetry.Listener() {
            @Override
            public void trace(TraceLine line) {
                to.trace(new TraceLine(line.at(), line.level(), bot.artifactId() + " · " + line.source(), line.text(),
                        line.count(), line.writerClass(), line.writerMethod(), line.className(), line.line(),
                        line.where(), line.values()));
            }

            @Override
            public void frame(byte[] payload) {
            }
        };
    }

    private CallResult run(CalledBot bot, CallAsk ask, String parent, Consumer<CoreEvent> events,
                           RunTelemetry.Listener trace) {
        Path dir;
        try {
            Optional<Path> found = folderOf(bot);
            if (found.isEmpty()) return new CallResult.Failed(bot + " is not a bot this one links");
            dir = found.get();
        } catch (IOException e) {
            return new CallResult.Failed(e.getMessage());
        }
        SideRunner.CallBuild build;
        try {
            build = SideRunner.buildForCall(dir, libraries);
        } catch (IOException e) {
            String message = String.valueOf(e.getMessage());
            String compile = "The bot does not compile: ";
            return new CallResult.Failed(message.startsWith(compile)
                    ? bot.artifactId() + " doesn't compile: " + message.substring(compile.length())
                    : bot.artifactId() + " could not be built: " + message);
        }
        List<RunPlan.Pooled> pooled;
        RunValues values;
        try {
            values = CallValues.sets(bot, build, ask);
            JavaLevel level = JavacRelease.level(caller);
            CallValues.CallerRun callerRun = new CallValues.CallerRun(DealtValues.of(parent),
                    CallValues.following(level, caller, dir, build.classes(), followed()));
            pooled = CallValues.pooled(level, caller, dir, bot, build, ask, callerRun);
        } catch (CallValues.Refusal e) {
            return new CallResult.Failed(bot.artifactId() + " was not called: " + e.getMessage());
        } catch (IOException e) {
            return new CallResult.Failed("the caller's values for " + bot.artifactId() + " could not be read: "
                    + e.getMessage());
        }
        Optional<HeldRun> opened = HeldRun.open(registry, SeveralRuns.bot(dir), parent);
        if (opened.isEmpty()) return new CallResult.Failed(bot.artifactId() + " could not be held with the runs");
        try (HeldRun held = opened.get()) {
            // What it was handed is its run's values, not rewrites; its own calls still read it as handed.
            DealtValues.keep(held.runId(), pooled);
            return started(bot, dir, build, held, List.of(), CallValues.followed(pooled).over(values), parent, events,
                    trace, new AtomicReference<>(), new AtomicBoolean());
        }
    }

    /**
     * Runs {@code bot}'s {@code build} as {@code held} until it ends: its process in {@code live} while it lives, and
     * {@code stopped} set by whoever stops it (its caller's end, a plugin's stop), which then ends it {@code Stopped}.
     * Its lines go to {@code trace}, its calls' lines too.
     */
    CallResult started(CalledBot bot, Path dir, SideRunner.CallBuild build, HeldRun held,
                       List<RunPlan.Pooled> pooled, String parent, Consumer<CoreEvent> events,
                       RunTelemetry.Listener trace, AtomicReference<Process> live, AtomicBoolean stopped) {
        return started(bot, dir, build, held, pooled, RunValues.none(), parent, events, trace, live, stopped);
    }

    /** {@link #started} whose run's parameters answer from {@code values} too (the call's sets). */
    CallResult started(CalledBot bot, Path dir, SideRunner.CallBuild build, HeldRun held,
                       List<RunPlan.Pooled> pooled, RunValues values, String parent, Consumer<CoreEvent> events,
                       RunTelemetry.Listener trace, AtomicReference<Process> live, AtomicBoolean stopped) {
        Path endWords = held.forgetsAtEnd(build.classes().resolveSibling("end-" + held.runId() + ".txt"));
        CallRunner itsCalls = new CallRunner(dir, devMode, places, libraries, registry);
        ProcessBuilder channel = new ProcessBuilder();
        TelemetryServer server = RunTelemetry.start(event -> forwarded(event, parent).ifPresent(events),
                trace, channel, Optional.of(held), itsCalls);
        Map<String, String> environment = new HashMap<>();
        for (String name : List.of(IpcEnv.PORT, IpcEnv.TOKEN)) {
            String value = channel.environment().get(name);
            if (value != null) environment.put(name, value);
        }
        // The caller's end hook stays on its process until that ends: it holds the call only while the call lives.
        // Its own calls read what it was handed (linked parameters, 2026-11-30).
        DealtValues.keep(held.runId(), pooled);
        try {
            Files.deleteIfExists(endWords);
            Process process = SideRunner.startCall(build, held, pooled, values, endWords, environment);
            live.set(process);
            // A stop asked while it was starting found no process to end.
            if (stopped.get() && live.getAndSet(null) != null) stop(process);
            // A caller already gone (its entry dropped with its process) ends the call at once.
            CompletableFuture<?> callerEnd = parent.isEmpty() ? new CompletableFuture<>()
                    : parentProcess(parent).<CompletableFuture<?>>map(ProcessHandle::onExit)
                            .orElse(CompletableFuture.completedFuture(null));
            callerEnd.thenRun(() -> {
                Process call = live.getAndSet(null);
                if (call == null || !call.isAlive()) return;
                stopped.set(true);
                stop(call);
            });
            int exit = process.waitFor();
            live.set(null);
            // A bot that ended done before a stop reached it is done.
            return ended(bot, exit, stopped.get() && exit != 0, words(endWords));
        } catch (IOException e) {
            return new CallResult.Failed(bot.artifactId() + " could not start: " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            // Its entry and claims go with this call: its process must not outlive them.
            Process call = live.getAndSet(null);
            if (call != null) stop(call);
            return new CallResult.Stopped();
        } finally {
            DealtValues.forget(held.runId());
            if (server != null) server.close();
        }
    }

    /** How a called run that exited with {@code exit} ended. */
    static CallResult ended(CalledBot bot, int exit, boolean stoppedByCaller, Optional<String> words) {
        if (stoppedByCaller) return new CallResult.Stopped();
        if (exit == 0) return new CallResult.Done();
        if (words.isPresent()) return new CallResult.Failed(words.get());
        if (SIGNALLED.contains(exit)) return new CallResult.Stopped();
        if (exit == RunAgent.STOPPED) {
            return new CallResult.Failed(bot.artifactId() + " did not start on its caller's values: see its log");
        }
        return new CallResult.Failed(bot.artifactId() + " ended with exit code " + exit);
    }

    /**
     * What a called run tells, as its caller's clients hear it: each status stamped with the caller's run id, so the
     * caller's card shows it; nothing else, as the call is no run a client shows.
     */
    static Optional<CoreEvent> forwarded(CoreEvent event, String parent) {
        if (event instanceof CoreEvent.RunStatus status && !parent.isEmpty()) {
            return Optional.of(new CoreEvent.RunStatus(parent, status.plugin(), status.status()));
        }
        return Optional.empty();
    }

    /** Where {@code bot}'s sources are: its linked folder, or its {@code .bmk} unpacked. */
    private Optional<Path> folderOf(CalledBot bot) throws IOException {
        return folderIn(CalledBots.resolve(caller, devMode.get(), places), bot);
    }

    /** Where {@code bot}'s sources are, a bot of {@code chain}: empty when the chain has none. */
    static Optional<Path> folderIn(CalledBots.Chain chain, CalledBot bot) throws IOException {
        Optional<CalledBots.Linked> linked = chain.bots().stream()
                .filter(each -> each.bot().equals(bot)).findFirst();
        if (linked.isEmpty()) return Optional.empty();
        return Optional.of(switch (linked.get().source()) {
            case CalledBots.Source.Folder folder -> folder.dir();
            case CalledBots.Source.RunCopy copy -> unpacked(copy.bmk());
            case CalledBots.Source.Bmk bmk -> unpacked(bmk.bmk());
            case CalledBots.Source.Missing missing -> throw new IOException(missing.why());
        });
    }

    /** {@code bmk} unpacked once under {@link UnpackedBots#root()}: the caller's pom linked it, which is its yes. */
    private static Path unpacked(Path bmk) throws IOException {
        BmkOpen.Result result = BmkOpen.open(bmk, CatalogIndex.EMPTY, Set.of(), true, UnpackedBots.root(),
                coordinates -> MavenService.fetch(coordinates, ProgressReporter.NONE));
        return switch (result) {
            case BmkOpen.Opened opened -> opened.dir();
            case BmkOpen.Refused refused -> throw new IOException(refused.why());
            case BmkOpen.NeedsTrust ignored -> throw new IOException(bmk.getFileName() + " was not trusted");
        };
    }

    /** The process of the caller's run, while it is live; empty once it ended. */
    private Optional<ProcessHandle> parentProcess(String parent) {
        if (parent.isEmpty()) return Optional.empty();
        return registry.live().stream().filter(run -> run.runId().equals(parent)).findFirst()
                .flatMap(run -> ProcessHandle.of(run.pid()));
    }

    private static Optional<String> words(Path endWords) {
        try {
            if (!Files.isRegularFile(endWords)) return Optional.empty();
            String words = Files.readString(endWords, StandardCharsets.UTF_8).strip();
            return Optional.of(words.isEmpty() ? "it failed" : words);
        } catch (IOException e) {
            return Optional.of("it failed");
        }
    }

    static void stop(Process process) {
        process.destroy();
        process.onExit().orTimeout(5, TimeUnit.SECONDS)
                .exceptionally(late -> {
                    process.destroyForcibly();
                    return process;
                });
    }
}
