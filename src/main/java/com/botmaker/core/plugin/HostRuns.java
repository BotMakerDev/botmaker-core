// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.plugin;

import com.botmaker.plugin.api.Runs;
import com.botmaker.plugin.api.StudioPlugin;
import com.botmaker.plugin.api.TraceLine;
import com.botmaker.core.run.claims.Canonical;
import com.botmaker.core.run.claims.RunRegistry.LiveRun;
import com.botmaker.core.runview.RunCapture;
import com.botmaker.core.runview.RunRoutes;
import com.botmaker.core.runview.RunViews;
import com.botmaker.java.grammar.ValueGrammar;
import com.botmaker.plugin.api.run.Pin;
import com.botmaker.plugin.api.run.RunEntry;
import com.botmaker.plugin.api.run.RunProperty;
import com.botmaker.plugin.api.run.RunWatcher;
import com.botmaker.plugin.api.run.ViewedRun;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * Studio's side of {@link Runs} — the open project's bot, as a plugin is allowed to see it.
 *
 * <p>Nothing here is new capability. Starting and stopping are what the Run and Stop buttons already ask
 * ({@link Requests}), the pid is what the run's owner says it is, and the listener channels are told
 * what the run tells ({@link #ran}, {@link #telemetry}, {@link #trace}): Studio fills both from its bus
 * ({@code services.PluginsOnBus}, 2026-11-05). What the class adds is the shape: a plugin gets the
 * bot's process without seeing a Studio type, which is what lets the Remote Pilot be a plugin's feature
 * rather than the host's.
 *
 * <p><b>Installed per project, in its {@link PluginSet}</b> (2026-11-29; one static before), reached through
 * {@link PluginHost#current()}: {@code HostServices} is built ad hoc from a {@code ProjectConfig} at three call sites
 * that have no event bus in scope. {@link #install} is called from the composition root and {@link #clear} from the
 * project's close, each inside the project's set, so between projects a plugin asking gets {@link Runs#NONE} rather
 * than a channel into the project the user just left, and closing one bot leaves another's channel.
 *
 * <h2>Two things about the listeners that are not incidental</h2>
 *
 * <p><b>What a plugin registers goes in a list of the host's own</b>, and the handle it gets back removes it from
 * <em>that</em>, so a window closed over a run stops hearing it without the run's source knowing plugins exist.
 *
 * <p><b>Telemetry crosses as the bytes it arrived as</b> (2026-09-29; decoded and re-encoded before). Studio
 * does not read a match or a click — that is the runtime's vocabulary — so {@link
 * com.botmaker.core.run.RunTelemetry} relays each frame whole and the plugin decodes it with its own
 * copy of the format. A debug line is the exception, because showing a log is a capability of any host: it
 * arrives as a {@link TraceLine} and goes to {@link #onTrace} listeners only ({@code
 * docs/refactor/40-run-trace.md}).
 */
public final class HostRuns implements Runs {

    /** What a plugin's start, stop and status line ask of the host. */
    public interface Requests {
        void start();

        /**
         * Runs the declared entry titled {@code title} with main class {@code mainClass}, as its toolbar button does,
         * handed {@code arguments}, {@link RunEntry#arguments}' text ({@code ""}: none), its row dealt with
         * {@code pins} (empty: the dealer's pick).
         */
        void startEntry(String title, String mainClass, String arguments, List<String> pins);

        void stop();

        void status(String message);
    }

    /** Where the run properties live — the checkout's own {@code .botmaker/settings.json}. */
    public interface Properties {
        String get(String name);

        void set(String name, String value);
    }

    private final Requests requests;
    private final Supplier<OptionalLong> pid;
    private final Properties settings;
    private final Predicate<RunEntry> declared;

    /** Plugin listeners, held here rather than on the bus, which cannot unsubscribe. */
    private final List<Consumer<Boolean>> stateListeners = new CopyOnWriteArrayList<>();
    private final List<Consumer<byte[]>> telemetryListeners = new CopyOnWriteArrayList<>();
    private final List<Consumer<TraceLine>> traceListeners = new CopyOnWriteArrayList<>();
    private final List<Runnable> goingListeners = new CopyOnWriteArrayList<>();

    /** The open bot's live runs, oldest first ({@link #serveGoing}); none until a client serves them. */
    private volatile Supplier<List<ViewedRun>> going = List::of;
    /** A run's views, built for a watch; null where no picture is taken. */
    private volatile Function<ViewedRun, RunViews> viewsOf;
    /** The pictures of the watched runs; null on a host with no screen. */
    private volatile RunCapture capture;
    /** The watched runs, by id. Guarded by {@code this}. */
    private final Map<String, Watched> watched = new HashMap<>();
    /** The thread that reads {@link #going} once a second while anyone listens or watches. Guarded by {@code this}. */
    private Thread poller;
    private static final long POLL_MILLIS = 1000;

    /** One watched run: its watchers and, when pictures are taken, its views. */
    private record Watched(List<RunWatcher> watchers, RunViews views) {}

    private volatile boolean running;
    private volatile boolean paused;

    private HostRuns(Requests requests, Supplier<OptionalLong> pid, Properties settings, Predicate<RunEntry> declared) {
        this.requests = requests;
        this.pid = pid;
        this.settings = settings;
        this.declared = declared;
    }

    /**
     * Makes this project's bot the one a plugin reaches, replacing whatever was installed before; the instance, which
     * is told the run's start and end ({@link #ran}), its frames ({@link #telemetry}) and its debug lines
     * ({@link #trace}) on the thread they happen on. A plugin is told in the contract that the thread is not promised
     * and that it must hop for UI itself, and a pilot pushing a frame has no business queueing behind the editor's
     * rendering.
     */
    public static HostRuns install(Requests requests, Supplier<OptionalLong> pid, Properties settings) {
        // Asked from whichever thread a plugin starts an entry on: the set installing it is the one that declares.
        PluginSet set = PluginHost.current();
        return install(requests, pid, settings, entry -> PluginHost.in(set, () -> declaredByAPlugin(entry)));
    }

    /** {@link #install}, with {@code declared} saying which entries a loaded plugin declares (a test's own list). */
    static synchronized HostRuns install(Requests requests, Supplier<OptionalLong> pid, Properties settings,
                                         Predicate<RunEntry> declared) {
        if (requests == null || pid == null) {
            clear();
            return null;
        }
        HostRuns runs = new HostRuns(requests, pid, settings, declared);
        HostRuns before = PluginHost.current().runs;
        if (before != null) before.endWatches();
        PluginHost.current().runs = runs;
        return runs;
    }

    /**
     * Whether a bound plugin declares {@code entry}. The channel is shared by every plugin, so the host cannot tell
     * which one asks: any loaded plugin's declared entry may be started, and nothing else. The same walk as
     * {@code run.RunEntries.all()}, which this package cannot name ({@code run} imports it).
     */
    private static boolean declaredByAPlugin(RunEntry entry) {
        for (StudioPlugin plugin : PluginHost.instances()) {
            try {
                List<RunEntry> entries = plugin.runEntries();
                if (entries != null && entries.contains(entry)) return true;
            } catch (RuntimeException | LinkageError e) {
                // A plugin that cannot list its runs declares none.
                System.err.println("Warning: a plugin could not offer its runs: " + e);
            }
        }
        return false;
    }

    /** No project: a plugin asking now gets {@link Runs#NONE}. */
    public static synchronized void clear() {
        HostRuns before = PluginHost.current().runs;
        if (before != null) before.endWatches();
        PluginHost.current().runs = null;
    }

    /** The live channel, or {@link Runs#NONE} when no project is open. Never null. */
    public static Runs live() {
        HostRuns live = PluginHost.current().runs;
        return live == null ? Runs.NONE : live;
    }

    /** Says one line in the status bar, or does nothing when no project is open. */
    public static void status(String message) {
        HostRuns live = PluginHost.current().runs;
        if (live == null || message == null) return;
        live.requests.status(message);
    }

    @Override
    public void start() {
        requests.start();
    }

    /** Runs {@code entry} as its button does; refused, with a status line, while a run goes or when none declares it. */
    @Override
    public void start(RunEntry entry) {
        start(entry, Map.of());
    }

    /** As {@link #start(RunEntry)}, handed {@code arguments}; refused, with a status line, when one does not fit. */
    @Override
    public void start(RunEntry entry, Map<String, ?> arguments) {
        start(entry, arguments, List.of());
    }

    /** As {@link #start(RunEntry, Map)}, its row dealt with {@code pins}; the core refuses one that does not read. */
    @Override
    public void start(RunEntry entry, Map<String, ?> arguments, List<Pin> pins) {
        if (entry == null) return;
        List<String> written = new ArrayList<>();
        for (Pin pin : pins == null ? List.<Pin>of() : pins) {
            Optional<String> text = written(pin, PluginHost.grammar());
            if (text.isEmpty()) {
                requests.status("Can't start " + entry.title() + ": its pin of " + pin.pool() + " does not write.");
                return;
            }
            written.add(text.get());
        }
        if (running) {
            requests.status("Can't start " + entry.title() + ": a run is going.");
            return;
        }
        if (!declared.test(entry)) {
            requests.status("Can't start " + entry.title() + ": no loaded plugin declares it.");
            return;
        }
        String text;
        try {
            text = entry.arguments(arguments);
        } catch (IllegalArgumentException misfit) {
            requests.status("Can't start " + entry.title() + ": " + misfit.getMessage());
            return;
        }
        if (text.isEmpty() && entry.needsArguments()) {
            // A button gives none, nor does the shell's botmaker tool; the assistant's run_bot gives them.
            requests.status("Can't start " + entry.title() + " without its arguments: run_bot with args starts it.");
        } else {
            requests.startEntry(entry.title(), entry.mainClass(), text, List.copyOf(written));
        }
    }

    /**
     * {@code pin} as the dealing reads one, {@code pool=value}: a written pin as its user wrote it, a value written by
     * {@code grammar} as the dealing writes an element ({@link Canonical}); empty when the value does not write.
     */
    static Optional<String> written(Pin pin, ValueGrammar grammar) {
        if (pin.written().isPresent()) return pin.written();
        if (grammar == null) return Optional.empty();
        try {
            return grammar.spellAny(pin.value()).map(value -> pin.pool() + "=" + Canonical.of(value));
        } catch (Canonical.Unwritten unwritten) {
            return Optional.empty();
        }
    }

    @Override
    public void stop() {
        requests.stop();
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    @Override
    public OptionalLong pid() {
        return pid.get();
    }

    /**
     * A run's process is frozen with {@code SIGSTOP} and thawed with {@code SIGCONT}, so only where there are
     * signals, and only for a plain run: a debug session already pauses through its debugger. Stopping a paused
     * run needs no thaw first, since Stop kills the process outright.
     */
    @Override
    public boolean canPause() {
        return running && PAUSABLE && pid().isPresent();
    }

    @Override
    public void pause() {
        if (!paused && canPause() && signal("-STOP")) paused = true;
    }

    @Override
    public void resume() {
        if (paused && signal("-CONT")) paused = false;
    }

    @Override
    public boolean isPaused() {
        return paused;
    }

    /** Whether this OS has the signals {@link #pause} sends. */
    private static final boolean PAUSABLE = !System.getProperty("os.name", "").toLowerCase().startsWith("win");

    /** Sends {@code signal} to the bot's process; false when there is none or {@code kill} failed. */
    private boolean signal(String signal) {
        OptionalLong pid = pid();
        if (pid.isEmpty()) return false;
        try {
            Process kill = new ProcessBuilder("kill", signal, Long.toString(pid.getAsLong()))
                    .redirectErrorStream(true).start();
            return kill.waitFor(2, java.util.concurrent.TimeUnit.SECONDS) && kill.exitValue() == 0;
        } catch (java.io.IOException e) {
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** This checkout's {@code property}, kept in {@code .botmaker/settings.json}, read as its type. */
    @Override
    public <T> Optional<T> get(RunProperty<T> property) {
        return property == null ? Optional.empty() : property.read(property(property.name()));
    }

    /** Writes {@code property} as its text; see {@link #setProperty}. {@code null} clears it. */
    @Override
    public <T> void set(RunProperty<T> property, T value) {
        if (property != null) setProperty(property.name(), property.write(value));
    }

    /** This checkout's run property {@code name}, kept in {@code .botmaker/settings.json}; null when unset. */
    public String property(String name) {
        if (settings == null || name == null) return null;
        return settings.get(name);
    }

    /**
     * Sets it for every later run — {@code BotJvm.options} passes each as {@code -D}. Written at once rather than
     * through the asynchronous update, so a plugin that sets a property and reads it back in the same breath (the
     * emulator picker, then the setup checklist) sees what it wrote. Then announced, so a toolbar label that
     * reads the property (the SDK's game button) is refreshed.
     */
    public void setProperty(String name, String value) {
        if (settings == null || name == null || name.isBlank()) return;
        settings.set(name.trim(), value);
    }

    @Override
    public AutoCloseable onStateChanged(Consumer<Boolean> listener) {
        if (listener == null) return () -> { };
        stateListeners.add(listener);
        return () -> stateListeners.remove(listener);
    }

    @Override
    public AutoCloseable onTelemetry(Consumer<byte[]> listener) {
        if (listener == null) return () -> { };
        telemetryListeners.add(listener);
        return () -> telemetryListeners.remove(listener);
    }

    @Override
    public AutoCloseable onTrace(Consumer<TraceLine> listener) {
        if (listener == null) return () -> { };
        traceListeners.add(listener);
        return () -> traceListeners.remove(listener);
    }

    /**
     * Serves {@link #going()} and {@link #watch}: {@code going} lists the open bot's live runs, oldest first
     * ({@link #going(List, String)} over the run registry); {@code viewsOf} builds a watched run's views and
     * {@code capture} takes its pictures, both null on a host with no screen, whose watches get telemetry only.
     */
    public void serveGoing(Supplier<List<ViewedRun>> going, Function<ViewedRun, RunViews> viewsOf,
                           RunCapture capture) {
        this.going = going == null ? List::of : going;
        this.viewsOf = viewsOf;
        this.capture = viewsOf == null ? null : capture;
    }

    /** {@code bot}'s runs of {@code live} (the registry's, {@code bot} its project folder), oldest first. */
    public static List<ViewedRun> going(List<LiveRun> live, String bot) {
        String name = Path.of(bot).getFileName() == null ? bot : Path.of(bot).getFileName().toString();
        return live.stream().filter(run -> run.bot().equals(bot))
                .sorted(Comparator.comparingLong(LiveRun::startedMillis).thenComparing(LiveRun::runId))
                .map(run -> new ViewedRun(run.runId(), name))
                .toList();
    }

    @Override
    public List<ViewedRun> going() {
        return read().orElse(List.of());
    }

    /** The going runs, or empty when the registry could not be read just now (a file half written). */
    private Optional<List<ViewedRun>> read() {
        try {
            return Optional.of(List.copyOf(going.get()));
        } catch (RuntimeException unreadable) {
            return Optional.empty();
        }
    }

    @Override
    public AutoCloseable onGoing(Runnable changed) {
        if (changed == null) return () -> { };
        goingListeners.add(changed);
        polling();
        return () -> goingListeners.remove(changed);
    }

    /**
     * Hands {@code watcher} the telemetry of run {@code runId} and, on a host with a screen, the pictures of what its
     * views show, until the handle closes or the run ends. A run that is not going is told ended at once.
     */
    @Override
    public AutoCloseable watch(String runId, RunWatcher watcher) {
        if (runId == null || watcher == null) return () -> { };
        Optional<ViewedRun> run = going().stream().filter(one -> one.id().equals(runId)).findFirst();
        if (run.isEmpty()) {
            deliver(watcher::ended);
            return () -> { };
        }
        RunCapture pictures = capture;
        Function<ViewedRun, RunViews> views = viewsOf;
        Watched one;
        synchronized (this) {
            one = watched.get(runId);
        }
        if (one == null) {
            // Built outside the lock: building starts the plugins' views, which may call back into this channel.
            Watched fresh = new Watched(new CopyOnWriteArrayList<>(),
                    pictures == null || views == null ? null : views.apply(run.get()));
            synchronized (this) {
                one = watched.putIfAbsent(runId, fresh);
                if (one == null) one = fresh;
            }
            if (one != fresh && fresh.views() != null) fresh.views().close();
        }
        synchronized (this) {
            one.watchers().add(watcher);
        }
        Watched mine = one;
        AutoCloseable picture = pictures == null || mine.views() == null ? () -> { }
                : pictures.watch(runId, () -> RunRoutes.sideOf(mine.views()), watcher);
        boolean endedMeanwhile;
        synchronized (this) {
            endedMeanwhile = watched.get(runId) != mine;
        }
        if (endedMeanwhile) {
            // The run ended between the two: its end told nobody this picture, so it is told here.
            closeQuietly(picture);
            mine.watchers().remove(watcher);
            deliver(watcher::ended);
            return () -> { };
        }
        polling();
        return () -> {
            closeQuietly(picture);
            synchronized (this) {
                mine.watchers().remove(watcher);
                if (!mine.watchers().isEmpty() || !watched.remove(runId, mine)) return;
            }
            if (mine.views() != null) mine.views().close();
        };
    }

    /**
     * One telemetry frame of run {@code runId}: the lone run's reach {@link #onTelemetry} as before ({@code lone}),
     * and every run's reach its watchers and its views.
     */
    public void telemetry(String runId, boolean lone, byte[] frame) {
        if (frame == null) return;
        if (lone) telemetry(frame);
        Watched one;
        synchronized (this) {
            one = runId == null ? null : watched.get(runId);
        }
        if (one == null) return;
        if (one.views() != null) one.views().telemetry(frame.clone());
        for (RunWatcher watcher : one.watchers()) {
            deliver(() -> watcher.telemetry(frame.clone()));
        }
    }

    /** Starts the poller unless it goes. */
    private synchronized void polling() {
        if (poller != null) return;
        poller = Thread.ofPlatform().daemon().name("host-runs-going").start(this::poll);
    }

    /** Reads the going runs once a second, telling a change and ending the watches of runs that ended. */
    private void poll() {
        try {
            List<ViewedRun> last = going();
            while (true) {
                synchronized (this) {
                    // Cleared in the same breath as the check, so a listener added right after starts a new poller.
                    if (goingListeners.isEmpty() && watched.isEmpty()) {
                        poller = null;
                        return;
                    }
                }
                Thread.sleep(POLL_MILLIS);
                // A read that failed changes nothing: a half-written registry file must not end every watch.
                Optional<List<ViewedRun>> read = read();
                if (read.isEmpty()) continue;
                List<ViewedRun> now = read.get();
                if (!now.equals(last)) goingListeners.forEach(HostRuns::deliver);
                last = now;
                Set<String> ids = new HashSet<>();
                now.forEach(run -> ids.add(run.id()));
                List<String> ended;
                synchronized (this) {
                    ended = watched.keySet().stream().filter(id -> !ids.contains(id)).toList();
                }
                ended.forEach(this::ended);
            }
        } catch (InterruptedException stopped) {
            // This channel went.
        } catch (RuntimeException | Error e) {
            System.err.println("Warning: the live runs' poll stopped: " + e);
        } finally {
            synchronized (this) {
                if (poller == Thread.currentThread()) poller = null;
            }
        }
    }

    /** Run {@code runId} ended: its watchers are told and its views closed. */
    private void ended(String runId) {
        Watched one;
        synchronized (this) {
            one = watched.remove(runId);
        }
        if (one == null) return;
        RunCapture pictures = capture;
        // The capture tells the watchers it took pictures for; the rest are told here.
        if (pictures != null && one.views() != null) deliver(() -> pictures.ended(runId));
        else one.watchers().forEach(watcher -> deliver(watcher::ended));
        if (one.views() != null) deliver(one.views()::close);
    }

    /** This channel goes: every watch ends. */
    private void endWatches() {
        List<String> ids;
        synchronized (this) {
            ids = List.copyOf(watched.keySet());
        }
        ids.forEach(this::ended);
        goingListeners.clear();
        RunCapture pictures = capture;
        if (pictures != null) pictures.close();
        synchronized (this) {
            if (poller != null) poller.interrupt();
        }
    }

    private static void closeQuietly(AutoCloseable handle) {
        try {
            handle.close();
        } catch (Exception e) {
            System.err.println("Warning: a run's capture did not close: " + e);
        }
    }

    /** The bot started ({@code true}) or ended. */
    public void ran(boolean nowRunning) {
        running = nowRunning;
        paused = false;
        for (Consumer<Boolean> listener : stateListeners) {
            deliver(() -> listener.accept(nowRunning));
        }
    }

    /** Each listener gets its own copy: a byte array is mutable, and one plugin must not edit another's frame. */
    /** One telemetry frame the bot wrote, as its bytes. */
    public void telemetry(byte[] frame) {
        if (frame == null) return;
        for (Consumer<byte[]> listener : telemetryListeners) {
            deliver(() -> listener.accept(frame.clone()));
        }
    }

    /** One debug line of the run. */
    public void trace(TraceLine line) {
        if (line == null) return;
        for (Consumer<TraceLine> listener : traceListeners) {
            deliver(() -> listener.accept(line));
        }
    }

    /**
     * Runs one listener, total.
     *
     * <p>The same rule the event bus keeps for its own handlers, for the same reason: a plugin that
     * throws while being told a bot started must not stop the next plugin being told, and must not surface as
     * the Run button appearing to fail.
     */
    private static void deliver(Runnable delivery) {
        try {
            delivery.run();
        } catch (RuntimeException | Error e) {
            System.err.println("Warning: a plugin's run listener threw: " + e);
        }
    }
}
