// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.calls;

import com.botmaker.bot.calls.CallResult;
import com.botmaker.bot.calls.CalledBot;
import com.botmaker.bot.params.ParamKey;
import com.botmaker.core.event.CoreEvent;
import com.botmaker.core.project.ProjectConfig;
import com.botmaker.core.project.StudioProjectSettings;
import com.botmaker.core.project.params.BotMarks;
import com.botmaker.core.run.CallHost;
import com.botmaker.core.run.RunTelemetry;
import com.botmaker.core.run.SideRunner;
import com.botmaker.core.run.agent.RunAgent;
import com.botmaker.core.run.agent.run.CallAsk;
import com.botmaker.core.run.claims.HeldRun;
import com.botmaker.core.run.claims.RunRegistry;
import com.botmaker.core.run.claims.SeveralRuns;
import com.botmaker.core.run.variant.RunVariants;
import com.botmaker.core.run.variant.VariantSource;
import com.botmaker.core.run.variant.Variants;
import com.botmaker.plugin.api.TraceLine;
import com.botmaker.shared.ipc.IpcEnv;
import com.botmaker.shared.ipc.TelemetryEvent;
import com.botmaker.shared.ipc.TelemetryServer;
import com.fasterxml.jackson.core.JsonProcessingException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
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
 * Runs a call of another bot (spec {@code 2026-11-29-bot-contract-design.md} §5.5): always its own process, on the
 * variant its tree built for it ({@link TreeVariants}: the values the top bot keeps for it, the call's sets over them),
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

    private final TreeVariants tree;
    private final RunRegistry registry;

    /** Calls of the bots of {@code tree}, held in {@code registry}: a top run's, and its calls' own calls. */
    public CallRunner(TreeVariants tree, RunRegistry registry) {
        this.tree = tree;
        this.registry = registry;
    }

    /**
     * Calls of the bot in {@code caller} as the top of its tree, each found by {@link CalledBots#resolve} in
     * {@code places} (dev mode read at the first call), its libraries by {@code libraries}, and held in
     * {@code registry}.
     */
    public CallRunner(Path caller, Supplier<Boolean> devMode, CalledBots.Places places,
                      Variants.Libraries libraries, RunRegistry registry) {
        this(TreeVariants.of(caller, devMode, places, libraries, List.of(), Map.of()), registry);
    }

    /**
     * The calls of a run of the open bot in {@code caller}, as this PC finds and runs them, each called bot's variant
     * over {@code shared} too (the run's pool row), and its own parameters of a type a pool dealt over {@code byType}
     * ({@link RunVariants#byType}), then the picks lent to calls over them ({@link RunVariants#lent}). {@link #prepare}
     * it before the run starts.
     */
    public static CallRunner of(Path caller, List<VariantSource.Layer> shared, Map<String, List<String>> byType,
                                VariantSource.Layer lent) {
        return new CallRunner(TreeVariants.of(caller, () -> StudioProjectSettings.devModeIn(caller),
                CalledBots.Places.ofThisPc(), Variants.Libraries.MAVEN, shared, byType, lent), RunRegistry.ofThisPc());
    }

    /**
     * Builds every bot the run may call, before it starts.
     *
     * @throws IOException naming the bot and the parameter whose value does not compile
     */
    public CallRunner prepare() throws IOException {
        tree.prepare();
        return this;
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
            bot = read.called();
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
            public void frame(String runId, boolean lone, byte[] payload) {
            }
        };
    }

    private CallResult run(CalledBot bot, CallAsk ask, String parent, Consumer<CoreEvent> events,
                           RunTelemetry.Listener trace) {
        Map<ParamKey, String> sets = new LinkedHashMap<>();
        for (CallAsk.Value set : ask.sets()) sets.put(set.key(), set.java());
        TreeVariants.Called called;
        try {
            called = tree.forCall(bot, sets);
        } catch (IOException e) {
            return new CallResult.Failed(e.getMessage());
        }
        Path dir = called.dir();
        Optional<HeldRun> opened = HeldRun.open(registry, SeveralRuns.bot(dir), parent);
        if (opened.isEmpty()) return new CallResult.Failed(bot.artifactId() + " could not be held with the runs");
        try (HeldRun held = opened.get()) {
            return started(bot, dir, called.start(), held, parent, events, trace, new AtomicReference<>(),
                    new AtomicBoolean());
        }
    }

    /**
     * Runs {@code bot}'s {@code build} as {@code held} until it ends: its process in {@code live} while it lives, and
     * {@code stopped} set by whoever stops it (its caller's end, a plugin's stop), which then ends it {@code Stopped}.
     * Its lines go to {@code trace}, its calls' lines too. It keeps its facts, committed at its end; any other change
     * lasts the run.
     */
    CallResult started(CalledBot bot, Path dir, RunVariants.Start start, HeldRun held, String parent,
                       Consumer<CoreEvent> events, RunTelemetry.Listener trace, AtomicReference<Process> live,
                       AtomicBoolean stopped) {
        Variants.Variant build = start.variant();
        Path endWords = held.forgetsAtEnd(build.classes().resolveSibling("end-" + held.runId() + ".txt"));
        CallRunner itsCalls = new CallRunner(tree, registry);
        ProcessBuilder channel = new ProcessBuilder();
        ProjectConfig config = build.base().config();
        RunVariants.Kept kept = RunVariants.Kept.factsOnly(config, start.facts());
        String label = "Changed during called run " + held.runId();
        // Its plugins' parameters as its variant knew them: by the markers on its class path too.
        BotMarks.Declared declared = RunVariants.Values.ofClosed(build.base()).declared();
        TelemetryServer server = RunTelemetry.start(event -> forwarded(event, parent).ifPresent(events),
                trace, channel, Optional.of(held), itsCalls, RunTelemetry.Keeper.of(
                        change -> kept.keep(declared, Map.of(), change.key(),
                                change.java(), Instant.ofEpochMilli(change.atMillis()), label),
                        () -> kept.ended("Facts of called run " + held.runId()), kept.shared(),
                        kept::sharedOf));
        Map<String, String> environment = new HashMap<>();
        for (String name : List.of(IpcEnv.PORT, IpcEnv.TOKEN)) {
            String value = channel.environment().get(name);
            if (value != null) environment.put(name, value);
        }
        // The caller's end hook stays on its process until that ends: it holds the call only while the call lives.
        try {
            Files.deleteIfExists(endWords);
            Process process = SideRunner.startCall(build, held, endWords, environment);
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
            RunTelemetry.close(server);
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
