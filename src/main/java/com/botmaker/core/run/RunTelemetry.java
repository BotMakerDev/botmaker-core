// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run;

import com.botmaker.plugin.api.TraceLine;
import com.botmaker.shared.ipc.IpcEnv;
import com.botmaker.shared.ipc.TelemetryEvent;
import com.botmaker.shared.ipc.TelemetryFrame;
import com.botmaker.shared.ipc.TelemetryServer;
import com.botmaker.core.event.CoreEvent;
import com.botmaker.core.run.agent.run.CallAsk;
import com.botmaker.bot.params.ParamKey;
import com.botmaker.core.run.agent.run.RunKept;
import com.botmaker.core.run.agent.run.RunPushed;
import com.botmaker.core.run.claims.HeldRun;
import com.botmaker.core.run.claims.StoredStatus;
import com.botmaker.core.run.values.FactScope;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.OptionalInt;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * A run's telemetry channel, as Studio listens to it: the one place a Run and a Debug start the loopback server
 * and decide what each frame is ({@code docs/refactor/40-run-trace.md}).
 *
 * <p><b>Studio reads the debug lines and the bot's questions, and nothing else.</b> A line is a capability every
 * host has (it shows a log), so it becomes a contract {@link TraceLine}; a question ({@code Ask}) is answered by
 * Studio's own dialog and its {@link #answer} goes back on the same socket; every other frame is a match, a click or whatever a newer
 * runtime sends, which is the runtime's vocabulary, and crosses to plugins as the bytes it arrived as. Until
 * 2026-09-29 Studio decoded every frame, so it knew what a match was, and a frame from a newer SDK than
 * Studio's own shared build was dropped here before the plugin that could read it saw it.
 */
public final class RunTelemetry {

    private RunTelemetry() {}

    /**
     * Who hears the run's trace lines and the frames relayed to plugins, both in-process (plan phase 7: the Trace tab
     * and plugins' {@code Runs} listeners). A question is no frame for it: it is the protocol's
     * {@link CoreEvent.InputAsked}, which any client answers.
     */
    public interface Listener {
        Listener NONE = new Listener() {
            @Override
            public void trace(TraceLine line) {
            }

            @Override
            public void frame(String runId, boolean lone, byte[] payload) {
            }
        };

        void trace(TraceLine line);

        /**
         * A frame the host does not read, without the wire's length prefix, from the run {@code runId} (empty when
         * it is held in no registry); {@code lone} as {@link CoreEvent.RunFrame#lone()}.
         */
        void frame(String runId, boolean lone, byte[] payload);
    }

    /**
     * {@code to} for one of several runs started at once: its frames go on, marked not lone, so only a watch of its
     * id shows them; its trace stays in its log, out of the one run's view.
     */
    public static Listener pooled(Listener to) {
        return new Listener() {
            @Override
            public void trace(TraceLine line) {
            }

            @Override
            public void frame(String runId, boolean lone, byte[] payload) {
                to.frame(runId, false, payload);
            }
        };
    }

    /**
     * Keeps a run's change of a parameter for the next runs ({@link RunKept#KIND}): the bot's values on this PC. Called
     * on the server's thread, in the order the run made them.
     */
    @FunctionalInterface
    public interface Keeper {
        /** Changes nothing: the change lasts the run, and the core's error stream says so. */
        Keeper NONE = change -> Optional.of("this run keeps no change for the next runs");

        /** Keeps {@code change}, an empty {@code java} its forget; empty when kept, else why not. */
        Optional<String> keep(RunKept.Change change);

        /** The run's channel closed ({@link #close}): called once, after every change it kept. */
        default void ended() {}

        /** The shared fact scopes the run reads in: a reading another live run keeps there is pushed to it. */
        default Set<FactScope> hears() {
            return Set.of();
        }

        /** The shared fact scope a change of {@code key} is kept in; empty when it is no shared fact. */
        default Optional<FactScope> sharedOf(ParamKey key) {
            return Optional.empty();
        }

        /**
         * {@code keep} for each change, then {@code ended} once the run's channel closed; the run hears the shared
         * scopes {@code hears}, and {@code sharedOf} says where a change of a shared fact went.
         */
        static Keeper of(Function<RunKept.Change, Optional<String>> keep, Runnable ended, Set<FactScope> hears,
                         Function<ParamKey, Optional<FactScope>> sharedOf) {
            Set<FactScope> heard = Set.copyOf(hears);
            return new Keeper() {
                @Override
                public Optional<String> keep(RunKept.Change change) {
                    return keep.apply(change);
                }

                @Override
                public void ended() {
                    ended.run();
                }

                @Override
                public Set<FactScope> hears() {
                    return heard;
                }

                @Override
                public Optional<FactScope> sharedOf(ParamKey key) {
                    return sharedOf.apply(key);
                }
            };
        }
    }

    /** Each open channel whose run keeps its changes, to its relay: what {@link #close} tells the end. */
    private static final Map<TelemetryServer, Relay> KEEPING = new ConcurrentHashMap<>();
    /** The live runs that read in each shared fact scope, by their relays: whom a reading kept there is pushed to. */
    private static final Map<FactScope, Set<Relay>> HEARING = new ConcurrentHashMap<>();

    /** {@code relay}'s run hears each shared scope its keeper reads in, until {@link #unheard}. */
    static void heard(Relay relay) {
        for (FactScope scope : relay.kept.hears()) {
            HEARING.computeIfAbsent(scope, key -> ConcurrentHashMap.newKeySet()).add(relay);
        }
    }

    /** {@code relay}'s run ended: it hears nothing more. */
    static void unheard(Relay relay) {
        for (FactScope scope : relay.kept.hears()) {
            HEARING.computeIfPresent(scope, (key, relays) -> {
                relays.remove(relay);
                return relays.isEmpty() ? null : relays;
            });
        }
    }

    /**
     * Pushes {@code change}, a reading {@code from}'s run kept in the shared {@code scope}, to every other live run of
     * that scope (spec {@code 2026-12-04-params-variants-design.md} § Live runs): each holds it only when newer than
     * its own. Never to its writer, which holds it already.
     */
    static void push(FactScope scope, Relay from, RunKept.Change change) {
        for (Relay to : HEARING.getOrDefault(scope, Set.of())) {
            if (to == from) continue;
            try {
                to.push(change);
            } catch (RuntimeException e) {
                System.err.println("[BotMaker] A reading could not be pushed to a live run: " + e.getMessage());
            }
        }
    }

    /**
     * Closes {@code server}, a run's channel {@link #start} opened, and tells its keeper the run ended once the changes
     * already heard are kept. Every run with a keeper closes its channel here; nothing when {@code server} is null.
     */
    public static void close(TelemetryServer server) {
        if (server == null) return;
        server.close();
        Relay relay = KEEPING.remove(server);
        if (relay != null) {
            unheard(relay);
            relay.end();
        }
    }

    /** A listener that tells each line and frame as the protocol's event, what the core's clients hear. */
    public static Listener told(Consumer<CoreEvent> events) {
        return new Listener() {
            @Override
            public void trace(TraceLine line) {
                events.accept(CoreEvent.RunTraced.of(line));
            }

            @Override
            public void frame(String runId, boolean lone, byte[] payload) {
                events.accept(new CoreEvent.RunFrame(runId, lone, payload));
            }
        };
    }

    /**
     * Starts the server and tells the bot where it is through {@code pb}'s environment; null when it could not
     * bind, in which case the bot runs without telemetry (the SDK opens no socket when the variables are absent).
     * Both are told from the server's own thread; one that draws hops to its UI thread.
     */
    public static TelemetryServer start(Consumer<CoreEvent> events, Listener listener, ProcessBuilder pb) {
        return start(events, listener, pb, Optional.empty());
    }

    /**
     * {@link #start(Consumer, Listener, ProcessBuilder)} for a run {@code held} in the run registry: each plugin's
     * status is kept in its entry, pictures as files, and told stamped with its run id (2026-11-29).
     */
    public static TelemetryServer start(Consumer<CoreEvent> events, Listener listener, ProcessBuilder pb,
                                        Optional<HeldRun> held) {
        return start(events, listener, pb, held, CallHost.NONE);
    }

    /**
     * {@link #start(Consumer, Listener, ProcessBuilder, Optional)} whose calls of another bot {@code calls} runs
     * (2026-11-29): a {@link CallAsk#KIND} ask is answered by the call's end, never shown to a client.
     */
    public static TelemetryServer start(Consumer<CoreEvent> events, Listener listener, ProcessBuilder pb,
                                        Optional<HeldRun> held, CallHost calls) {
        return start(events, listener, pb, held, calls, Keeper.NONE);
    }

    /** {@link #start(Consumer, Listener, ProcessBuilder, Optional, CallHost)} whose changes {@code kept} keeps. */
    public static TelemetryServer start(Consumer<CoreEvent> events, Listener listener, ProcessBuilder pb,
                                        Optional<HeldRun> held, CallHost calls, Keeper kept) {
        Relay relay = new Relay(held, calls, kept);
        try {
            String token = UUID.randomUUID().toString();
            TelemetryServer server = TelemetryServer.relaying(token, frame -> publish(events, listener, relay, frame),
                    null);
            relay.server.set(server);
            if (kept != Keeper.NONE) {
                KEEPING.put(server, relay);
                heard(relay);
            }
            pb.environment().put(IpcEnv.PORT, String.valueOf(server.port()));
            pb.environment().put(IpcEnv.TOKEN, token);
            return server;
        } catch (IOException e) {
            System.err.println("Telemetry server failed to start: " + e.getMessage());
            return null;
        }
    }

    /**
     * A debug line becomes a {@link Listener#trace} and stops there: a plugin reads it
     * through {@code onTrace}, so relaying it as bytes as well would hand every telemetry listener a frame it
     * only has to skip. A line this Studio cannot read is dropped, which costs one row of the trace.
     */
    static void publish(Consumer<CoreEvent> events, Listener listener, Relay relay, byte[] frame) {
        if (TelemetryFrame.isLog(frame)) {
            traceLine(frame).ifPresent(listener::trace);
            return;
        }
        Optional<TelemetryEvent.Ask> ask = TelemetryFrame.ask(frame);
        if (ask.isPresent()) {
            // A question is a client's to answer (it draws the dialog), so it is read here and never relayed.
            TelemetryEvent.Ask question = ask.get();
            if (CallAsk.KIND.equals(question.kind())) {
                relay.call(question, events, listener);
                return;
            }
            if (RunKept.KIND.equals(question.kind())) {
                relay.kept(question);
                return;
            }
            if (RunPushed.KIND.equals(question.kind())) {
                relay.waits(question);
                return;
            }
            events.accept(new CoreEvent.InputAsked(question.id(), question.kind(), question.prompt(),
                    question.choices(), question.line(), relay.runId(), question.plugin(),
                    relay.card(question.plugin()), question.type(), question.start()));
            return;
        }
        Optional<TelemetryEvent.Answer> here = TelemetryFrame.answer(frame);
        if (here.isPresent()) {
            // The run answered in its own window (2026-12-18): every client drops the question.
            events.accept(new CoreEvent.InputAnswered(here.get().id()));
            return;
        }
        Optional<TelemetryEvent.Status> status = TelemetryFrame.status(frame);
        if (status.isPresent()) {
            // How the run goes is a client's to show, so it is read here, kept and never relayed.
            events.accept(relay.told(status.get()));
        } else {
            listener.frame(relay.runId(), true, payload(frame));
        }
    }

    /**
     * One run's statuses as its frames tell them: kept in its registry entry when it is held in one (pictures as
     * files), and the last of each plugin remembered for the card an ask of that plugin shows. Frames arrive on the
     * server's one thread, in order.
     */
    static final class Relay {
        private final Optional<HeldRun> held;
        private final CallHost calls;
        private final Keeper kept;
        /** One keeping thread at most, gone once idle: the changes are kept in the order the run made them. */
        private final ExecutorService keeping = new ThreadPoolExecutor(0, 1, 30, TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(), Thread.ofVirtual().name("run-kept").factory());
        private final Map<String, StoredStatus> last = new ConcurrentHashMap<>();
        /** Readings of other runs waiting for the run's next {@link RunPushed#KIND} ask; its lock guards {@link #waiting}. */
        private final List<RunKept.Change> pushes = new ArrayList<>();
        /** The run's {@link RunPushed#KIND} ask held open, if any. */
        private OptionalLong waiting = OptionalLong.empty();
        /** The run's server, to answer a call on; set once it is bound. */
        final AtomicReference<TelemetryServer> server = new AtomicReference<>();

        Relay(Optional<HeldRun> held) {
            this(held, CallHost.NONE, Keeper.NONE);
        }

        Relay(Optional<HeldRun> held, CallHost calls, Keeper kept) {
            this.held = held;
            this.calls = calls;
            this.kept = kept;
        }

        /**
         * Keeps the change {@code ask} carries, then answers it, so the run holds no open ask. On a thread of its own,
         * one change at a time in the run's order: a keep is a commit, and the run's frames go on meanwhile.
         */
        void kept(TelemetryEvent.Ask ask) {
            keeping.execute(() -> {
                String why;
                try {
                    RunKept.Change change = RunKept.Change.read(ask.prompt());
                    why = kept.keep(change).orElse("");
                    if (why.isEmpty() && !change.java().isEmpty()) {
                        kept.sharedOf(change.key()).ifPresent(scope -> RunTelemetry.push(scope, this, change));
                    }
                } catch (IOException | RuntimeException e) {
                    why = "it could not be read: " + e.getMessage();
                }
                if (!why.isEmpty()) System.err.println("[BotMaker] A change of the run is not kept: " + why);
                TelemetryServer to = server.get();
                if (to != null) to.reply(new TelemetryEvent.Answer(ask.id(), why));
            });
        }

        /**
         * The run waits for pushed readings by {@code ask} ({@link RunPushed#KIND}): answered at once with those
         * waiting, else held open until the next {@link #push}.
         */
        void waits(TelemetryEvent.Ask ask) {
            List<RunKept.Change> now;
            synchronized (pushes) {
                if (pushes.isEmpty()) {
                    waiting = OptionalLong.of(ask.id());
                    return;
                }
                now = List.copyOf(pushes);
                pushes.clear();
            }
            answer(ask.id(), now);
        }

        /** Pushes {@code change} to the run: answers its waiting ask, else keeps it for the next one. */
        void push(RunKept.Change change) {
            long id;
            synchronized (pushes) {
                if (waiting.isEmpty()) {
                    // Newest wins in the run, so only the newest waiting reading of a fact is kept for it.
                    boolean newer = pushes.stream().noneMatch(earlier -> earlier.key().equals(change.key())
                            && earlier.atMillis() >= change.atMillis());
                    if (newer) {
                        pushes.removeIf(earlier -> earlier.key().equals(change.key()));
                        pushes.add(change);
                    }
                    return;
                }
                id = waiting.getAsLong();
                waiting = OptionalLong.empty();
            }
            // A socket write to this run, off the writer's keeping thread: a stalled run delays no other.
            Thread.ofVirtual().name("run-push").start(() -> answer(id, List.of(change)));
        }

        /** The readings pushed and not yet answered to the run, oldest first. */
        List<RunKept.Change> pushed() {
            synchronized (pushes) {
                return List.copyOf(pushes);
            }
        }

        private void answer(long id, List<RunKept.Change> changes) {
            TelemetryServer to = server.get();
            if (to == null || !to.reply(new TelemetryEvent.Answer(id, RunPushed.json(changes)))) {
                // The run is not connected: its next ask gets them, unless a newer reading came meanwhile.
                for (RunKept.Change change : changes) push(change);
            }
        }

        /** Tells the keeper the run ended, after the changes queued before it. */
        void end() {
            keeping.execute(() -> {
                try {
                    kept.ended();
                } catch (RuntimeException e) {
                    System.err.println("[BotMaker] The run's end could not be kept: " + e.getMessage());
                }
            });
        }

        /**
         * Runs the call {@code ask} carries on a thread of its own, the server's going on with the run's frames, and
         * answers the run with its end. The call's card is this run's own status, kept and told like a plugin's; the
         * called run's lines go to this run's {@code trace} (2026-12-03).
         */
        void call(TelemetryEvent.Ask ask, Consumer<CoreEvent> events, Listener trace) {
            Thread.ofVirtual().name("call-" + ask.id()).start(() -> {
                CallAsk.Answer answer;
                try {
                    answer = calls.call(ask.prompt(), held, status -> events.accept(told(status)), events, trace);
                } catch (RuntimeException e) {
                    answer = CallAsk.Answer.failed("BotMaker could not run the call: " + e.getMessage());
                }
                TelemetryServer to = server.get();
                if (to == null || !to.reply(new TelemetryEvent.Answer(ask.id(), answer.json()))) {
                    System.err.println("A call ended after its caller: " + answer.ending());
                }
            });
        }

        String runId() {
            return held.map(HeldRun::runId).orElse("");
        }

        /** The event telling {@code status}, kept first; a registry that cannot keep it leaves its pictures out. */
        CoreEvent.RunStatus told(TelemetryEvent.Status status) {
            Optional<StoredStatus> stored;
            try {
                stored = held.flatMap(run -> run.status(status.plugin(), status));
            } catch (UncheckedIOException | IllegalStateException e) {
                System.err.println("This run's status is shown without its pictures: " + e.getMessage());
                stored = Optional.empty();
            }
            StoredStatus kept = status.isNone() ? CoreEvent.RunStatus.NONE
                    : stored.orElseGet(() -> StoredStatus.of(status, List.of()));
            if (status.isNone()) last.remove(status.plugin());
            else last.put(status.plugin(), kept);
            return new CoreEvent.RunStatus(runId(), status.plugin(), kept);
        }

        /** The card an ask of {@code plugin} shows: its last status; none for an ask of no plugin. */
        StoredStatus card(String plugin) {
            return plugin.isEmpty() ? CoreEvent.RunStatus.NONE : last.getOrDefault(plugin, CoreEvent.RunStatus.NONE);
        }
    }

    /**
     * What a plugin's channel sent ({@code RunChannel.frame}), without the wire's length prefix: the run agent sends
     * a plugin's bytes as they are, and the plugin's window reads them back the same way.
     */
    static byte[] payload(byte[] frame) {
        return frame.length <= Integer.BYTES ? new byte[0] : Arrays.copyOfRange(frame, Integer.BYTES, frame.length);
    }

    /**
     * Sends the user's answer to question {@code id} back to the bot on {@code server}; false when there is no
     * run or no bot connected, so the answer is dropped.
     */
    public static boolean answer(TelemetryServer server, long id, String value) {
        return server != null && server.reply(new TelemetryEvent.Answer(id, value));
    }

    /** The trace line {@code frame} carries, or empty when it is not one this Studio can read. */
    static Optional<TraceLine> traceLine(byte[] frame) {
        return TelemetryFrame.log(frame).map(RunTelemetry::traceLine);
    }

    private static TraceLine traceLine(TelemetryEvent.Log log) {
        TelemetryEvent.Rect r = log.rect();
        return new TraceLine(Instant.ofEpochMilli(log.atMillis()), TraceLine.Level.fromId(log.level()),
                log.source(), log.text(), log.count(), log.writerClass(), log.writerMethod(), log.className(),
                log.line() > 0 ? OptionalInt.of(log.line()) : OptionalInt.empty(),
                r == null ? Optional.empty()
                        : Optional.of(new TraceLine.Region(r.x(), r.y(), r.width(), r.height())));
    }

    /**
     * The source file of {@code className} under {@code sourceRoot}, or empty when there is no such file. A
     * nested or anonymous class ({@code Collect$1}) is in its top-level class's file.
     */
    public static Optional<Path> sourceFile(Path sourceRoot, String className) {
        if (sourceRoot == null || className == null || className.isBlank()) return Optional.empty();
        int nested = className.indexOf('$');
        String topLevel = nested < 0 ? className : className.substring(0, nested);
        Path file = sourceRoot.resolve(topLevel.replace('.', '/') + ".java").normalize();
        // A class name read from a log or an issue is a runner's: an absolute one would resolve past the root.
        if (!file.startsWith(sourceRoot.normalize())) return Optional.empty();
        return java.nio.file.Files.isRegularFile(file) ? Optional.of(file) : Optional.empty();
    }
}
