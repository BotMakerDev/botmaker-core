// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run.agent.run;

import com.botmaker.plugin.api.ask.Answer;
import com.botmaker.plugin.api.ask.AskWindow;
import com.botmaker.plugin.api.ask.Question;
import com.botmaker.runlog.RunFacts;
import com.botmaker.runlog.RunLog;
import com.botmaker.runlog.api.Level;
import com.botmaker.runlog.api.LogLine;
import com.botmaker.shared.ipc.TelemetryClient;
import com.botmaker.shared.ipc.TelemetryEvent;
import com.botmaker.core.run.agent.RunLines;
import com.botmaker.core.run.agent.RunPlan;
import com.botmaker.core.run.agent.TracePlan;
import com.botmaker.core.run.claims.RunRegistry;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.io.UncheckedIOException;
import java.net.URL;
import java.nio.file.Path;
import java.security.CodeSource;
import java.time.Clock;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * The run agent's inner half: the host in the bot's JVM (spec {@code
 * docs/superpowers/specs/2026-11-03-run-reports-design.md} §2, §7). Every line of the run comes through here —
 * each plugin's channel ({@link PluginChannel}), the call trace ({@link RunLines}) and shared's {@code Diag}
 * ({@link DiagBridge}) — and is attributed to the bot's own line by one stack walk, printed, sent to Studio and
 * kept in the run's {@code run.jsonl}.
 *
 * <p><b>One debug switch per run</b>, seeded from {@code -Dbotmaker.debug} (on when unset) and mirrored to the
 * bot's {@code Diag}. With it on every line is shown and written as it comes. With it off a debug line is neither
 * shown nor sent: the last {@value #RING} are held, with the info lines, and written before the next warning or
 * error, so the log keeps the calls leading to a problem whatever the switch said.
 *
 * <p><b>The log opens late</b>, when the facts are known: at the first plugin's {@code details}, the first problem,
 * {@value #PENDING} lines in, or the run's end. Lines before it wait in memory. Details a plugin gives once the log
 * is open are written as an info line, since the facts line is already written.
 *
 * <p>Nothing here throws into the bot: a log that cannot be written says so once on standard error.
 */
public final class AgentRun implements RunLines {

    /** Debug lines held while debugging is off, written before the next problem. */
    static final int RING = 50;
    /** Lines held before the log opens; the next one opens it. */
    static final int PENDING = 500;

    private static final StackWalker WALKER = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);

    private final Path folder;
    private final Path botFolder;
    private final TelemetryClient client;
    private final long started;
    private final ClassValue<Boolean> botClass;
    /** The facts any host knows (git, the bot's pom, the jars), read off the bot's threads as the run starts. */
    private final CompletableFuture<RunFacts> facts;
    private volatile boolean debug;
    private volatile DiagBridge diag = DiagBridge.NONE;
    /** The run's registry entry when it is one of several runs, where it keeps its statuses with no host. */
    private volatile Held held;
    /** Each plugin's last status, which an ask's card replaces until the answer. */
    private final Map<String, TelemetryEvent.Status> statuses = new ConcurrentHashMap<>();
    /** The waiting words last printed for each plugin, with no host and no registry. */
    private final Map<String, String> printed = new ConcurrentHashMap<>();

    /** A run held in the registry at {@code registry}, under {@code runId}. */
    private record Held(RunRegistry registry, String runId) {
    }

    // Guarded by this.
    private final Deque<LogLine> ring = new ArrayDeque<>();
    private final List<LogLine> pending = new ArrayList<>();
    private final Map<String, Map<String, String>> details = new LinkedHashMap<>();
    private RunLog log;
    private boolean opened;

    AgentRun(TracePlan trace, Path folder, Path botFolder, TelemetryClient client, boolean debug, long started) {
        this.folder = folder;
        this.botFolder = botFolder;
        this.client = client;
        this.debug = debug;
        this.started = started;
        this.botClass = new ClassValue<>() {
            @Override
            protected Boolean computeValue(Class<?> type) {
                CodeSource source = type.getProtectionDomain().getCodeSource();
                URL location = source == null ? null : source.getLocation();
                return trace.isBotClass(location);
            }
        };
        this.facts = folder == null ? CompletableFuture.completedFuture(null)
                : CompletableFuture.supplyAsync(() -> BotFacts.of(botFolder, Map.of(), started));
    }

    /**
     * Starts the run: its folder under the plan's runs root, the wire to Studio when Studio listens, shared's
     * lines, and each declared plugin's channel. Called by {@code RunAgent.premain}, reflectively, before
     * {@code main}.
     */
    public static RunLines start(RunPlan plan) {
        Held held = null;
        if (plan.runId().isPresent()) {
            // Before anything else: a run that cannot have its claims checked must not start (RunAgent stops it).
            Path live = plan.registry().orElseThrow(
                    () -> new IllegalStateException("one of several runs was given no live runs to check"));
            RunRegistry registry = new RunRegistry(live, RunRegistry.Alive.PROCESSES);
            // A bot without bot-api can claim nothing: naming Claims.Service would fail the run's whole start.
            if (botHas(ClassLoader.getSystemClassLoader(), CLAIMS_SERVICE)) RunClaims.serve(registry, plan.runId().get());
            // A bot-api older than rests has none to serve.
            if (botHas(ClassLoader.getSystemClassLoader(), RESTS_SERVICE)) RunRests.serve(registry, plan.runId().get(), plan.parameters());
            // Likewise a bot without the contract takes no plugin's lock.
            if (botHas(ClassLoader.getSystemClassLoader(), LOCKS_SERVICE)) {
                RunLocksService.serve(registry, plan.runId().get());
            }
            held = new Held(registry, plan.runId().get());
        }
        plan.hostValues().ifPresent(AgentRun::serveHostValues);
        Path folder = null;
        Path botFolder = Path.of(System.getProperty("user.dir", ".")).toAbsolutePath();
        if (plan.runs().isPresent()) {
            Path runs = plan.runs().get().toAbsolutePath();
            if (runs.endsWith(RunLog.FOLDER)) botFolder = runs.getParent().getParent();
            try {
                folder = RunLog.newFolder(runs, Clock.systemDefaultZone());
            } catch (IOException | RuntimeException e) {
                System.err.println("[BotMaker] this run keeps no log: " + e.getMessage());
            }
        }
        TelemetryClient client = TelemetryClient.fromEnvironment();
        AgentRun run = new AgentRun(plan.trace(), folder, botFolder, client, debugAtStart(), System.currentTimeMillis());
        run.held = held;
        // Only a run with a channel to BotMaker can call: the core runs every call.
        if (client != null && botHas(ClassLoader.getSystemClassLoader(), CALLS_SERVICE)) {
            RunCalls.serve(client);
        }
        // A change during the run is the core's to keep for the next runs.
        if (client != null && botHas(ClassLoader.getSystemClassLoader(), KEPT_SERVICE)) {
            RunKept.serve(client);
            // And another run's reading of a shared fact is this run's to hear.
            RunPushed.serve(client);
        }
        run.diag = DiagBridge.attach(run);
        BotPlugins.start(run);
        return run;
    }

    static final String CLAIMS_SERVICE = "com.botmaker.bot.pools.Claims$Service";
    static final String RESTS_SERVICE = "com.botmaker.bot.pools.Rests$Service";
    static final String LOCKS_SERVICE = "com.botmaker.plugin.api.run.RunLocks$Service";
    static final String CALLS_SERVICE = "com.botmaker.bot.calls.Calls$Service";
    static final String KEPT_SERVICE = "com.botmaker.bot.params.ParamsMemory$Kept";

    /** Whether the bot's own classpath has {@code type}: bot-api is the bot's, and a bot may name none of it. */
    static boolean botHas(ClassLoader bot, String type) {
        try {
            Class.forName(type, false, bot);
            return true;
        } catch (ClassNotFoundException | LinkageError e) {
            return false;
        }
    }

    /** plugin-host's run half of the values of this PC, by name: the bot's own copy, beside the bot's grammar. */
    static final String HOST_VALUES = "com.botmaker.plugin.host.RunHostFolders";

    /**
     * Serves the plugins' values of this PC under {@code root} ({@code RunHostValues}) from plugin-host as the bot's
     * own loader has it, never this agent's inner copy: its grammar must be the one the bot's plugins were built
     * against. A bot with no plugin-host, or an older one, keeps none, and its plugins' writes are refused with why.
     */
    private static void serveHostValues(Path root) {
        try {
            Class.forName(HOST_VALUES, true, ClassLoader.getSystemClassLoader()).getMethod("serve", Path.class)
                    .invoke(null, root);
        } catch (ClassNotFoundException | NoSuchMethodException | LinkageError older) {
            // No such half in the bot's plugin-host: nothing to serve.
        } catch (ReflectiveOperationException | RuntimeException e) {
            System.err.println("[BotMaker] this run keeps no values of this PC: " + e);
        }
    }

    /** What {@code -Dbotmaker.debug} says, on when it says nothing else. */
    static boolean debugAtStart() {
        String value = System.getProperty("botmaker.debug");
        return value == null || !value.strip().toLowerCase(Locale.ROOT).equals("false");
    }

    // ---- RunLines: the call trace ----

    @Override
    public boolean recorded() {
        return debug || folder != null;
    }

    @Override
    public void call(String source, String text, int count, String writerClass, String writerMethod) {
        accept(new LogLine(System.currentTimeMillis(), Level.DEBUG, source, text, count, null, writerClass,
                writerMethod, "", -1), null, true);
    }

    @Override
    public synchronized void ended() {
        if (folder == null) return;
        // Opened, never closed: each line is flushed as written, and a plugin's own shutdown hook (the SDK's time on
        // each screen) may say its last lines after this one ran; the JVM's exit closes the file.
        open();
    }

    // ---- what the channels ask ----

    boolean debug() {
        return debug;
    }

    void debug(boolean on) {
        debug = on;
        diag.set(on);
        if (on) {
            synchronized (this) {
                drainRing();
            }
        }
    }

    Optional<Path> folder() {
        return Optional.ofNullable(folder);
    }

    void frame(byte[] frame) {
        if (client != null) client.sendFrame(frame);
    }

    /**
     * A plugin's status of the run, replacing its last: told to the host; with no host, kept in the run's registry
     * entry when it is one of several runs (the core reads it there); else its waiting words printed, once per change.
     */
    void status(TelemetryEvent.Status status) {
        // The same status again changes nothing: no frame, no registry write, however often a plugin tells it.
        TelemetryEvent.Status last = status.isNone() ? statuses.remove(status.plugin())
                : statuses.put(status.plugin(), status);
        if (status.isNone() ? last == null : status.equals(last)) return;
        if (client != null) {
            client.send(status);
            return;
        }
        Held own = held;
        if (own != null) {
            try {
                own.registry().status(own.runId(), status.plugin(), status);
                return;
            } catch (UncheckedIOException | IllegalStateException e) {
                System.err.println("[BotMaker] this run's status is not kept: " + e.getMessage());
            }
        }
        String words = status.waits() ? status.words() : "";
        String before = printed.put(status.plugin(), words);
        if (!words.isEmpty() && !words.equals(before)) System.out.println(words);
    }

    /**
     * Asks through Studio's dialog showing {@code card}, the plugin's status while it asks; its last status comes back
     * after the answer, unless the plugin told a newer one meanwhile. Empty when no host listens.
     */
    Optional<String> ask(TelemetryEvent.Status card, String kind, List<String> choices) {
        return carded(card, () -> ask(kind, card.headline(), choices, card.plugin(), "", ""));
    }

    /**
     * Asks {@code question} (2026-12-18) through the host, showing {@code card} while it asks when it says anything;
     * empty when no host listens. Only its labels, its type's name and its spelled start cross; an answer whose
     * positions do not read comes back as no pick, which the asker asks again.
     *
     * @throws CancellationException when they cancelled, the wire dropped, or the run stopped while asking
     */
    Optional<Answer> ask(TelemetryEvent.Status card, Question question) {
        return ask(card, question, null);
    }

    /**
     * {@link #ask(TelemetryEvent.Status, Question)}, shown in {@code window} on this PC too when it is not null
     * (2026-12-18): the first answer wins, the window's or the host's, and the window closes either way. A window
     * that cannot show leaves the question to the host.
     */
    Optional<Answer> ask(TelemetryEvent.Status card, Question question, AskWindow window) {
        Function<CompletableFuture<String>, Runnable> shown = window == null || client == null ? null
                : future -> shown(window, question, future);
        Supplier<Optional<String>> asked = () -> ask(question.kind().id(), question.prompt(), question.labels(),
                card == null ? "" : card.plugin(), question.type(), question.start().orElse(""), shown);
        Optional<String> raw = card == null || card.headline().isEmpty() ? asked.get() : carded(card, asked);
        return raw.map(wire -> Answer.fromWire(question.kind(), wire).orElse(Answer.picks(List.of())));
    }

    /**
     * Shows {@code question} in {@code window} for the ask {@code future} waits on; what the window answers is told to
     * the host as answered here, an answer that does not fit is dropped and the window stays. Gives what closes it.
     */
    private Runnable shown(AskWindow window, Question question, CompletableFuture<String> future) {
        try {
            window.show(question, given -> {
                try {
                    if (given == null || given.isEmpty()) {
                        client.answered(future, null);
                    } else {
                        question.checked(given.get()).ifPresent(answer -> client.answered(future, answer.wire()));
                    }
                } catch (RuntimeException failed) {
                    // the window's answer is lost, never the question: the host's answer still reaches the run
                    System.err.println("[BotMaker] the window's answer could not be taken: " + failed);
                }
            });
        } catch (RuntimeException | LinkageError cannot) {
            System.err.println("[BotMaker] the question is asked elsewhere only: " + cannot);
            return () -> { };
        }
        return () -> {
            try {
                window.close();
            } catch (RuntimeException | LinkageError ignored) {
                // a window that fails to close leaves the run to go on
            }
        };
    }

    private Optional<String> carded(TelemetryEvent.Status card, Supplier<Optional<String>> asked) {
        if (client == null) return Optional.empty();
        TelemetryEvent.Status before = statuses.get(card.plugin());
        status(card);
        try {
            return asked.get();
        } finally {
            if (card.equals(statuses.get(card.plugin()))) {
                status(before == null ? TelemetryEvent.Status.none(card.plugin()) : before);
            }
        }
    }

    /** {@code plugin}'s facts of the run, replacing what it said before; opens the log when it is not yet. */
    synchronized void details(String plugin, Map<String, String> given) {
        if (folder == null || given == null) return;
        Map<String, String> copy = new LinkedHashMap<>(given);
        if (!opened) {
            details.put(plugin, copy);
            open();
        } else {
            write(new LogLine(System.currentTimeMillis(), Level.INFO, "RunLog", plugin + " " + copy, 1, null, "",
                    "", "", -1));
        }
    }

    /**
     * Asks the person running the bot through Studio's dialog; empty when Studio does not listen.
     *
     * @throws CancellationException when they cancelled, the wire dropped, or the run stopped while asking
     */
    Optional<String> ask(String kind, String prompt, List<String> choices) {
        return ask(kind, prompt, choices, "", "", "");
    }

    private Optional<String> ask(String kind, String prompt, List<String> choices, String plugin, String type,
                                 String start) {
        return ask(kind, prompt, choices, plugin, type, start, null);
    }

    /** The ask itself; {@code shown}, when not null, shows it here too and gives what closes that window. */
    private Optional<String> ask(String kind, String prompt, List<String> choices, String plugin, String type,
                                 String start, Function<CompletableFuture<String>, Runnable> shown) {
        if (client == null) return Optional.empty();
        int line = botFrame().map(StackWalker.StackFrame::getLineNumber).orElse(-1);
        CompletableFuture<String> future = client.ask(kind, prompt, choices, line, plugin, type, start);
        // An ask the channel refused is done already: no window for it.
        Runnable close = shown == null || future.isDone() ? () -> { } : shown.apply(future);
        String answer;
        try {
            answer = future.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CancellationException("the run stopped while asking");
        } catch (ExecutionException e) {
            throw new CancellationException(String.valueOf(e.getCause()));
        } finally {
            close.run();
        }
        if (answer == null) throw new CancellationException("cancelled");
        return Optional.of(answer);
    }

    // ---- every line ----

    /**
     * One line from anywhere: attributed, then printed when {@code print} (a {@code Diag} line was printed by
     * {@code Diag}), sent and kept when shown, and kept for the log either way.
     */
    void accept(LogLine given, Throwable cause, boolean print) {
        boolean shown = given.level() != Level.DEBUG || debug;
        // A quiet run's debug line only waits in the ring, mostly to be dropped: no stack walk for it, as Diag.
        LogLine line = attributed(given, cause, shown);
        if (shown) {
            if (print) print(given, cause);
            send(line);
        }
        keep(line);
    }

    private synchronized void keep(LogLine line) {
        if (folder == null) return;
        if (line.level().problem()) {
            drainRing();
            write(line);
            open();
        } else if (debug || line.level() == Level.INFO && !line.values().isEmpty()) {
            // An info a plugin gave values is what its report views count (a local run's Report.lines): kept.
            write(line);
        } else {
            ring.addLast(line);
            if (ring.size() > RING) ring.removeFirst();
        }
    }

    /** Writes the held lines, oldest first. Guarded by this. */
    private void drainRing() {
        while (!ring.isEmpty()) write(ring.removeFirst());
    }

    /** Writes {@code line} to the log, or holds it until the log opens. Guarded by this. */
    private void write(LogLine line) {
        if (log != null) {
            log.write(line);
        } else if (!opened) {
            pending.add(line);
            if (pending.size() >= PENDING) open();
        }
    }

    /** Opens the log with the facts known now, and writes what waited. Guarded by this. */
    private void open() {
        if (opened) return;
        opened = true;
        Map<String, String> merged = new LinkedHashMap<>();
        details.values().forEach(merged::putAll);
        try {
            RunFacts base = facts.join();
            log = RunLog.in(folder, new RunFacts(base.bot(), base.tag(), base.commit(), base.dirty(), base.versions(),
                    base.os(), base.startMillis(), merged));
        } catch (IOException | RuntimeException e) {
            System.err.println("[BotMaker] this run keeps no log: " + e.getMessage());
        }
        if (log != null) pending.forEach(log::write);
        pending.clear();
    }

    /**
     * {@code line} with the bot's own class and line when it names none and {@code walk}, and the cause's trace after
     * its text.
     */
    private LogLine attributed(LogLine line, Throwable cause, boolean walk) {
        String className = line.className();
        int at = line.line();
        if (walk && className.isEmpty()) {
            Optional<StackWalker.StackFrame> frame = botFrame();
            if (frame.isPresent()) {
                className = frame.get().getClassName();
                at = frame.get().getLineNumber();
            }
        }
        String text = cause == null ? line.text() : line.text() + "\n" + trace(cause);
        return new LogLine(line.atMillis(), line.level(), line.source(), text, line.count(), line.rect(),
                line.writerClass(), line.writerMethod(), className, at, line.values());
    }

    /** The innermost frame of the bot's own classes on this thread. */
    private Optional<StackWalker.StackFrame> botFrame() {
        return WALKER.walk(frames -> frames.filter(f -> botClass.get(f.getDeclaringClass())).findFirst());
    }

    private static String trace(Throwable cause) {
        StringWriter out = new StringWriter();
        cause.printStackTrace(new PrintWriter(out));
        return out.toString().stripTrailing();
    }

    /** As a run with no host prints it ({@code RunChannel.console()}): errors to stderr, the rest to stdout. */
    private static void print(LogLine line, Throwable cause) {
        String printed = line.source().isEmpty() ? line.text() : "[" + line.source() + "] " + line.text();
        if (line.count() > 1) printed = printed + "  (×" + line.count() + ")";
        (line.level() == Level.ERROR ? System.err : System.out).println(printed);
        if (cause != null) cause.printStackTrace(System.err);
    }

    private void send(LogLine line) {
        if (client == null) return;
        LogLine.Rect r = line.rect();
        client.send(new TelemetryEvent.Log(line.level().id(), line.source(), line.text(), line.count(),
                line.atMillis(), r == null ? null : new TelemetryEvent.Rect(r.x(), r.y(), r.width(), r.height()),
                line.writerClass(), line.writerMethod(), line.className(), line.line()));
    }
}
