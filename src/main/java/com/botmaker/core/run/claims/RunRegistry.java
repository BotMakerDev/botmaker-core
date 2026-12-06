// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run.claims;

import com.botmaker.core.run.locks.LockRegistry;
import com.botmaker.core.run.locks.ScopeKey;
import com.botmaker.core.run.locks.TakenLock;
import com.botmaker.shared.ipc.TelemetryEvent;
import com.botmaker.shared.tools.UserDirs;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * The live runs of this PC (spec {@code 2026-11-15-run-claims-design.md} §4): one file per run under
 * {@code UserDirs.data()/live-runs/}, naming its bot, its run id, the elements its row holds as the grammar writes
 * them, its run-time claims and its process. Every check and write happens under one lock, shared by every process
 * of this user, so two starters never deal one element twice. A run whose process is gone is dropped as it is read,
 * a crash included.
 *
 * <p>A plugin pool's element is held under the plugin and its parameter, for every bot on this PC; a bot pool's under
 * that bot (see {@link Hold}).
 */
public final class RunRegistry {

    /** Where every BotMaker process of this user keeps its live runs. */
    public static RunRegistry ofThisPc() {
        return new RunRegistry(UserDirs.data().resolve("live-runs"), Alive.PROCESSES);
    }

    /** Whether a run's process still runs. */
    @FunctionalInterface
    public interface Alive {
        /**
         * The operating system's answer: the pid is live and started when the run says. A process whose start this
         * user cannot read is not a run this user started, so the pid was reused and the run is gone.
         */
        Alive PROCESSES = (pid, started) -> ProcessHandle.of(pid)
                .filter(ProcessHandle::isAlive)
                .filter(process -> started == 0 || process.info().startInstant()
                        .map(instant -> Math.abs(instant.toEpochMilli() - started) < START_TOLERANCE_MILLIS)
                        .orElse(false))
                .isPresent();

        boolean alive(long pid, long startedMillis);
    }

    /**
     * One element a run's row holds. Equal {@code kind}, {@code owner}, {@code parameter} and {@code element} are one
     * element; {@code share} live runs may hold it at once ({@code Pool.each}).
     *
     * @param owner     the plugin's {@code groupId:artifactId}, or the bot
     * @param parameter the parameter the pool fills, {@code owner class#method}
     * @param element   the element as the grammar writes it
     */
    public record Hold(Kind kind, String owner, String parameter, String element, int share) {

        /** Who an element is held under. */
        public enum Kind { PLUGIN, BOT }

        public Hold {
            Objects.requireNonNull(kind, "kind");
            Objects.requireNonNull(owner, "owner");
            Objects.requireNonNull(parameter, "parameter");
            Objects.requireNonNull(element, "element");
            if (share < 1) throw new IllegalArgumentException("share " + share + " < 1");
        }

        /** An element of a plugin's pool: held for every bot on this PC. */
        public static Hold plugin(String coordinate, String parameter, String element) {
            return new Hold(Kind.PLUGIN, coordinate, parameter, element, 1);
        }

        /** An element of one bot's own pool: no other bot conflicts with it. */
        public static Hold bot(String bot, String parameter, String element) {
            return new Hold(Kind.BOT, bot, parameter, element, 1);
        }

        /** This hold, {@code n} live runs sharing its element. */
        public Hold sharedBy(int n) {
            return new Hold(kind, owner, parameter, element, n);
        }

        /** Whether {@code other} names the same element, whatever its share. */
        public boolean sameElement(Hold other) {
            return kind == other.kind && owner.equals(other.owner) && parameter.equals(other.parameter)
                    && element.equals(other.element);
        }
    }

    /**
     * One live run.
     *
     * @param startedMillis when its process started, epoch millis, 0 when unknown: a reused pid is not the run's
     * @param claims        the bot's own run-time claims, each key as the bot gave it to {@code Claims.claim}
     * @param locks         the plugins' locks it holds (2026-12-04): what its row's candidates bring, what its plugins'
     *                      start steps gave, and what its plugins took while it ran ({@code RunLocks})
     * @param scope         whose data its facts are, as its plugins' start steps said; none for most
     * @param statuses      how it goes, one status per plugin coordinate, in the order first told (2026-11-29); an
     *                      entry an older BotMaker wrote has none
     * @param parent        the run that called it, its run id (2026-11-29): its claims and locks are lent to this one;
     *                      empty for a run nobody called
     */
    public record LiveRun(String runId, String bot, long pid, long startedMillis, List<Hold> holds,
                          List<String> claims, List<TakenLock> locks, ScopeKey scope,
                          Map<String, StoredStatus> statuses, String parent) {

        public LiveRun {
            Objects.requireNonNull(bot, "bot");
            if (!RUN_ID.matcher(Objects.requireNonNull(runId, "runId")).matches()) {
                throw new IllegalArgumentException("A run id is letters, digits and dashes: " + runId);
            }
            holds = List.copyOf(holds);
            claims = List.copyOf(claims);
            locks = locks == null ? List.of() : List.copyOf(locks);
            scope = scope == null ? ScopeKey.NONE : scope;
            statuses = statuses == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(statuses));
            parent = parent == null ? "" : parent;
        }

        /** A run nobody called, holding no lock. */
        public LiveRun(String runId, String bot, long pid, long startedMillis, List<Hold> holds, List<String> claims,
                       Map<String, StoredStatus> statuses) {
            this(runId, bot, pid, startedMillis, holds, claims, List.of(), ScopeKey.NONE, statuses, "");
        }

        /** This run with {@code claims}, {@code locks} and {@code statuses}, the rest kept. */
        LiveRun with(List<String> claims, List<TakenLock> locks, Map<String, StoredStatus> statuses) {
            return new LiveRun(runId, bot, pid, startedMillis, holds, claims, locks, scope, statuses, parent);
        }

        /** What it holds beside its row's elements, in words to show: the bot's claims, then each lock. */
        public List<String> heldWords() {
            List<String> out = new ArrayList<>(claims);
            locks.forEach(lock -> out.add(lock.words()));
            return List.copyOf(out);
        }

        /** This run of {@code scope}, holding {@code more} locks beside its own: what its plugins' starts gave. */
        public LiveRun starting(ScopeKey scope, List<TakenLock> more) {
            List<TakenLock> all = new ArrayList<>(locks);
            all.addAll(more);
            return new LiveRun(runId, bot, pid, startedMillis, holds, claims, all, scope, statuses, parent);
        }

        /** Whether one of its plugins' statuses waits on its user. */
        public boolean waits() {
            return statuses.values().stream().anyMatch(StoredStatus::waits);
        }

        /** A run held by this process until {@link Locked#moveTo} gives it the run's own. */
        public static LiveRun ofThisProcess(String runId, String bot, List<Hold> holds) {
            return ofThisProcess(runId, bot, holds, List.of());
        }

        /** {@link #ofThisProcess(String, String, List)}, holding {@code locks} from its start. */
        public static LiveRun ofThisProcess(String runId, String bot, List<Hold> holds, List<TakenLock> locks) {
            return calledBy(runId, bot, holds, locks, "");
        }

        /** {@link #ofThisProcess(String, String, List, List)} for a run {@code parent} called. */
        public static LiveRun calledBy(String runId, String bot, List<Hold> holds, List<TakenLock> locks,
                                       String parent) {
            ProcessHandle self = ProcessHandle.current();
            return new LiveRun(runId, bot, self.pid(), startOf(self), holds, List.of(), locks, ScopeKey.NONE, Map.of(),
                    parent);
        }
    }

    /**
     * A candidate no run of any bot on this PC is dealt until {@code untilMillis} (2026-12-06, spec
     * {@code 2026-12-06-tool-walks-and-rests-design.md} § Rests): what bot-api's {@code Rests.rest} named, the hold of
     * the run that rested it.
     *
     * @param id   short, for the user to clear it by
     * @param hold the element rested, as the run held it; its share plays no part
     * @param bot  the bot whose run rested it
     * @param why  the run's words
     */
    public record Rest(String id, Hold hold, long untilMillis, String bot, String why) {

        private static final DateTimeFormatter TODAY = DateTimeFormatter.ofPattern("HH:mm");
        private static final DateTimeFormatter LATER = DateTimeFormatter.ofPattern("MMM d HH:mm", Locale.ENGLISH);
        /** An e-mail address's name part, all but its first character masked. */
        private static final Pattern EMAIL = Pattern.compile("([A-Za-z0-9])[A-Za-z0-9._%+-]*@");

        public Rest {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(hold, "hold");
            Objects.requireNonNull(bot, "bot");
            why = why == null ? "" : why;
        }

        /** Whether it still rests at {@code nowMillis}. */
        public boolean restsAt(long nowMillis) {
            return untilMillis > nowMillis;
        }

        /** Whether {@code other} names its element. */
        public boolean rests(Hold other) {
            return hold.sameElement(other);
        }

        /**
         * {@code "<element> rests until 21:40: <why>"}, the day too when it is not within a day, each e-mail address's
         * name masked ({@code j…@example.com}): these words reach traces, refusals and the assistant.
         */
        public String words() {
            ZonedDateTime until = Instant.ofEpochMilli(untilMillis).atZone(ZoneId.systemDefault());
            boolean soon = untilMillis - System.currentTimeMillis() < Duration.ofDays(1).toMillis();
            return EMAIL.matcher(hold.element() + " rests until " + (soon ? TODAY : LATER).format(until)
                    + (why.isBlank() ? "" : ": " + why)).replaceAll("$1…@");
        }
    }

    /**
     * Why a run was not held: {@code element} (an element as the grammar writes it, or a lock in words) is already
     * held by as many live runs as it allows, {@code by} among them.
     */
    public record Conflict(String element, Optional<LiveRun> by) {

        /** In words, naming the element and the run that holds it; no run when the row itself asks for it too often. */
        public String words() {
            return by.map(run -> element + " is held by a run of " + run.bot() + " (" + run.runId() + ")")
                    .orElseGet(() -> "The row asks for " + element + " more often than it may be held");
        }
    }

    /** The registry under its lock: what one starter reads and writes before another may. */
    public interface Locked {

        /** Every live run, the dead dropped. */
        List<LiveRun> live();

        /** Holds {@code run}'s row, or says the first element that is not free; a run id already live is refused. */
        Optional<Conflict> hold(LiveRun run);

        /** Gives {@code runId}'s row to the run's own process; false when it is not live. */
        boolean moveTo(String runId, ProcessHandle process);

        /** Frees {@code runId}'s row and claims; nothing when it is not live. */
        void release(String runId);

        /** {@link RunRegistry#claim}. */
        boolean claim(String runId, String key);

        /** {@link RunRegistry#unclaim}. */
        void unclaim(String runId, String key);

        /**
         * Takes {@code locks} for the live run {@code runId}, all or none: a lock it or a run that called it holds
         * already is granted, one with no room is {@link LockRegistry.Busy}. A run that is not live takes nothing.
         */
        LockRegistry.Outcome take(String runId, List<TakenLock> locks);

        /** Frees {@code runId}'s {@code lock}, if it holds it. */
        void free(String runId, TakenLock lock);

        /** {@link RunRegistry#status}. */
        Optional<StoredStatus> status(String runId, String plugin, TelemetryEvent.Status status);

        /** The rests not past their time, oldest first; a past one is dropped from the file as it is read. */
        List<Rest> rests();

        /**
         * Rests every element {@code runId}, or a run that called it, holds under the first of {@code parameters} it
         * holds any under, until {@code until}, each in place of an earlier rest of it. Empty when the run is not live
         * or holds none of them.
         *
         * @param parameters pool parameters as a hold names them, tried in order
         */
        List<Rest> rest(String runId, List<String> parameters, Instant until, String why);

        /** Ends the rest {@code id}, or every rest for none; what it ended. */
        List<Rest> clear(Optional<String> id);
    }

    /** A new run id. */
    public static String newRunId() {
        return UUID.randomUUID().toString();
    }

    private static final Pattern RUN_ID = Pattern.compile("[A-Za-z0-9-]{1,64}");
    /** Between a picture file's run id and the rest of its name: no run id has one. */
    private static final String PICTURE = "~";
    /** A picture's whole name: {@code <run id>~<8 hex>.png|.jpg}. */
    private static final Pattern PICTURE_NAME = Pattern.compile("[^~]+~[0-9a-f]{8}\\.(png|jpg)");
    private static final long START_TOLERANCE_MILLIS = 1000;
    private static final String SUFFIX = ".json";
    private static final String LOCK_FILE = ".lock";
    /** The rests, one JSON list; not a {@link #SUFFIX} name, which a run's entry has. */
    private static final String RESTS_FILE = ".rests";
    /** Lenient on what it does not know: another BotMaker version's run is still a live run. */
    private static final ObjectMapper JSON = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
    /** One lock per folder in this process, beside the file lock for the others: a JVM cannot file-lock twice. */
    private static final Map<Path, ReentrantLock> LOCKS = new ConcurrentHashMap<>();

    private final Path folder;
    private final Alive alive;
    private final Clock clock;

    public RunRegistry(Path folder, Alive alive) {
        this(folder, alive, Clock.systemUTC());
    }

    /** A registry whose rests end by {@code clock}. */
    public RunRegistry(Path folder, Alive alive, Clock clock) {
        this.folder = folder.toAbsolutePath().normalize();
        this.alive = alive;
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /** The folder of the live runs: what a run's agent opens to check its claims. */
    public Path folder() {
        return folder;
    }

    /** Every live run, the dead dropped. */
    public List<LiveRun> live() {
        return locked(Locked::live);
    }

    /** {@link Locked#hold}, under the lock. */
    public Optional<Conflict> hold(LiveRun run) {
        return locked(registry -> registry.hold(run));
    }

    /** {@link Locked#release}, under the lock. */
    public void release(String runId) {
        locked(registry -> {
            registry.release(runId);
            return null;
        });
    }

    /**
     * Claims the bot's own {@code key} for {@code runId} while it runs: false when another live run claims it, or
     * {@code runId} is not live. Claiming a key the run holds already answers true. A plugin takes a typed lock instead
     * ({@link Locked#take}).
     */
    public boolean claim(String runId, String key) {
        return locked(registry -> registry.claim(runId, key));
    }

    /** Frees {@code runId}'s claim on {@code key}, if it holds one. */
    public void unclaim(String runId, String key) {
        locked(registry -> {
            registry.unclaim(runId, key);
            return null;
        });
    }

    /**
     * Keeps {@code status} as {@code plugin}'s status of {@code runId}, in place of the plugin's last, its pictures
     * written as files beside the entry and the last's deleted; a status that is none takes the last back. Empty when it
     * was none or the run is not live (nothing kept); otherwise what was kept, with its files' names.
     */
    public Optional<StoredStatus> status(String runId, String plugin, TelemetryEvent.Status status) {
        return locked(registry -> registry.status(runId, plugin, status));
    }

    /** {@link Locked#rests}, under the lock. */
    public List<Rest> rests() {
        return locked(Locked::rests);
    }

    /** {@link Locked#rest}, under the lock. */
    public List<Rest> rest(String runId, List<String> parameters, Instant until, String why) {
        return locked(registry -> registry.rest(runId, parameters, until, why));
    }

    /** {@link Locked#clear}, under the lock. */
    public List<Rest> clear(Optional<String> id) {
        return locked(registry -> registry.clear(id));
    }

    /** {@code work} under the registry's lock, for a starter that reads, deals and holds in one step. */
    public <T> T locked(Function<Locked, T> work) {
        ReentrantLock lock;
        try {
            Files.createDirectories(folder);
            // The real path: a link or a Windows short name is the same folder, and must be the same lock.
            lock = LOCKS.computeIfAbsent(folder.toRealPath(), any -> new ReentrantLock());
        } catch (IOException e) {
            throw new UncheckedIOException("Could not open the live runs in " + folder, e);
        }
        lock.lock();
        try {
            if (lock.getHoldCount() > 1) return work.apply(new Opened());
            try (FileChannel channel = FileChannel.open(folder.resolve(LOCK_FILE), StandardOpenOption.CREATE,
                    StandardOpenOption.WRITE);
                 FileLock ignored = channel.lock()) {
                return work.apply(new Opened());
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Could not lock the live runs in " + folder, e);
        } catch (OverlappingFileLockException e) {
            throw new IllegalStateException("The live runs in " + folder + " are locked by this process already.", e);
        } finally {
            lock.unlock();
        }
    }

    private static void deleteQuietly(Path file) {
        try {
            Files.deleteIfExists(file);
        } catch (IOException e) {
            // Left for the next sweep.
        }
    }

    private static long startOf(ProcessHandle process) {
        return process.info().startInstant().map(Instant::toEpochMilli).orElse(0L);
    }

    /** The registry's files, read and written only under {@link #locked}. */
    private final class Opened implements Locked {

        @Override
        public List<LiveRun> live() {
            List<LiveRun> runs = new ArrayList<>();
            try (DirectoryStream<Path> files = Files.newDirectoryStream(folder, "*" + SUFFIX)) {
                for (Path file : files) {
                    Optional<LiveRun> run = read(file);
                    if (run.isPresent() && alive.alive(run.get().pid(), run.get().startedMillis())) {
                        runs.add(run.get());
                    } else {
                        Files.deleteIfExists(file);
                    }
                }
            } catch (IOException e) {
                // A file that cannot be opened may be a live run's: nothing is dealt over it.
                throw new UncheckedIOException("Could not read the live runs in " + folder, e);
            }
            runs.sort(Comparator.comparing(LiveRun::runId));
            sweepPictures(runs);
            return runs;
        }

        /** Deletes each picture whose run is not live: a crash's, or one whose entry was dropped above. */
        private void sweepPictures(List<LiveRun> live) {
            Set<String> ids = new HashSet<>();
            for (LiveRun run : live) ids.add(run.runId());
            try (DirectoryStream<Path> files = Files.newDirectoryStream(folder, "*" + PICTURE + "*")) {
                for (Path file : files) {
                    String name = file.getFileName().toString();
                    // Only a name this registry gives a picture: another tool's file with a ~ in it stays.
                    if (!PICTURE_NAME.matcher(name).matches()) continue;
                    if (!ids.contains(name.substring(0, name.indexOf(PICTURE)))) deleteQuietly(file);
                }
            } catch (IOException e) {
                // Pictures left over cost disk, not a deal: the next read sweeps them.
            }
        }

        @Override
        public Optional<StoredStatus> status(String runId, String plugin, TelemetryEvent.Status status) {
            Optional<LiveRun> found = find(runId);
            if (found.isEmpty()) return Optional.empty();
            LiveRun run = found.get();
            Map<String, StoredStatus> statuses = new LinkedHashMap<>(run.statuses());
            // A later status keeps its plugin's place, so a run's first plugin to tell stays first.
            StoredStatus last = status.isNone() ? statuses.remove(plugin) : statuses.get(plugin);
            StoredStatus kept = null;
            List<Path> written = new ArrayList<>();
            try {
                if (!status.isNone()) {
                    List<StoredStatus.Shot> shots = new ArrayList<>();
                    for (TelemetryEvent.Status.Picture picture : status.pictures()) {
                        String name = runId + PICTURE + UUID.randomUUID().toString().substring(0, 8)
                                + (picture.isPng() ? ".png" : ".jpg");
                        Path file = folder.resolve(name);
                        Files.write(file, picture.bytes());
                        written.add(file);
                        shots.add(new StoredStatus.Shot(name, picture.caption()));
                    }
                    kept = StoredStatus.of(status, shots);
                    statuses.put(plugin, kept);
                }
                write(run.with(run.claims(), run.locks(), statuses));
            } catch (IOException | UncheckedIOException e) {
                written.forEach(RunRegistry::deleteQuietly);
                throw e instanceof UncheckedIOException unchecked ? unchecked
                        : new UncheckedIOException("Could not keep run " + runId + "'s status", (IOException) e);
            }
            if (last != null) last.pictures().forEach(shot -> shot.in(folder).ifPresent(RunRegistry::deleteQuietly));
            return Optional.ofNullable(kept);
        }

        @Override
        public Optional<Conflict> hold(LiveRun run) {
            List<LiveRun> live = live();
            if (live.stream().anyMatch(other -> other.runId().equals(run.runId()))) {
                throw new IllegalStateException("Run " + run.runId() + " is live already.");
            }
            List<Hold> mine = new ArrayList<>();
            for (Hold hold : run.holds()) {
                // Every hold of the element counts, and the smallest share any of them allows is the limit.
                List<Hold> same = Stream.concat(live.stream().flatMap(other -> other.holds().stream()), mine.stream())
                        .filter(hold::sameElement).toList();
                int share = Stream.concat(same.stream(), Stream.of(hold)).mapToInt(Hold::share).min().orElseThrow();
                if (same.size() >= share) {
                    return Optional.of(new Conflict(hold.element(), live.stream()
                            .filter(other -> other.holds().stream().anyMatch(hold::sameElement)).findFirst()));
                }
                mine.add(hold);
            }
            // What the row holds beside its elements (a taken-over mouse, a world's session): room in every lock.
            Set<String> lenders = callers(run, live);
            List<TakenLock> own = run.locks().stream().filter(lock -> !lent(lock, lenders, live)).toList();
            Optional<LockRegistry.Busy> busy = LockRegistry.busy(live, own, lenders);
            if (busy.isPresent()) return Optional.of(new Conflict(busy.get().lock().words(), busy.get().holder()));
            for (String key : run.claims()) {
                Optional<LiveRun> by = live.stream().filter(other -> other.claims().contains(key)).findFirst();
                if (by.isPresent()) return Optional.of(new Conflict(key, by));
            }
            // A lent lock stays its caller's alone, as take keeps it, or the scope would count two holders.
            write(own.size() == run.locks().size() ? run : run.with(run.claims(), own, run.statuses()));
            return Optional.empty();
        }

        @Override
        public boolean moveTo(String runId, ProcessHandle process) {
            Optional<LiveRun> run = find(runId);
            run.ifPresent(found -> write(new LiveRun(found.runId(), found.bot(), process.pid(), startOf(process),
                    found.holds(), found.claims(), found.locks(), found.scope(), found.statuses(), found.parent())));
            return run.isPresent();
        }

        @Override
        public LockRegistry.Outcome take(String runId, List<TakenLock> locks) {
            List<LiveRun> live = live();
            Optional<LiveRun> run = live.stream().filter(other -> other.runId().equals(runId)).findFirst();
            if (locks.isEmpty()) return new LockRegistry.Taken();
            // Not live: nothing to hold it for, so nothing is granted.
            if (run.isEmpty()) return new LockRegistry.Busy(locks.getFirst(), Optional.empty());
            Set<String> lenders = callers(run.get(), live);
            // Held already, or lent (2026-11-29): what a run's callers hold is its own for the call, and stays theirs.
            List<TakenLock> more = locks.stream()
                    .filter(lock -> run.get().locks().stream().noneMatch(lock::sameScope))
                    .filter(lock -> !lent(lock, lenders, live)).toList();
            if (more.isEmpty()) return new LockRegistry.Taken();
            Set<String> skip = new HashSet<>(lenders);
            skip.add(runId);
            Optional<LockRegistry.Busy> busy = LockRegistry.busy(live, more, skip);
            if (busy.isPresent()) return busy.get();
            List<TakenLock> all = new ArrayList<>(run.get().locks());
            all.addAll(more);
            write(run.get().with(run.get().claims(), all, run.get().statuses()));
            return new LockRegistry.Taken();
        }

        @Override
        public void free(String runId, TakenLock lock) {
            find(runId).filter(run -> run.locks().stream().anyMatch(lock::sameScope)).ifPresent(run -> write(
                    run.with(run.claims(), run.locks().stream().filter(held -> !held.sameScope(lock)).toList(),
                            run.statuses())));
        }

        /** Whether one of the runs {@code lenders} names holds {@code lock}'s scope. */
        private static boolean lent(TakenLock lock, Set<String> lenders, List<LiveRun> live) {
            return !LockRegistry.holders(live.stream().filter(run -> lenders.contains(run.runId())).toList(), lock,
                    Set.of()).isEmpty();
        }

        @Override
        public void release(String runId) {
            if (!RUN_ID.matcher(runId).matches()) return;
            try {
                Files.deleteIfExists(fileOf(runId));
            } catch (IOException e) {
                throw new UncheckedIOException("Could not free run " + runId, e);
            }
            // Its pictures go with it, so a run that ends while it waits leaves no still behind.
            try (DirectoryStream<Path> files = Files.newDirectoryStream(folder, runId + PICTURE + "*")) {
                files.forEach(RunRegistry::deleteQuietly);
            } catch (IOException e) {
                // The next read sweeps what is left.
            }
        }

        @Override
        public boolean claim(String runId, String key) {
            List<LiveRun> live = live();
            Optional<LiveRun> run = live.stream().filter(other -> other.runId().equals(runId)).findFirst();
            if (run.isEmpty()) return false;
            if (run.get().claims().contains(key)) return true;
            // Lent (2026-11-29): what a run's callers hold is its own for the call, and stays theirs, never dealt.
            Set<String> callers = callers(run.get(), live);
            List<LiveRun> lenders = live.stream().filter(other -> callers.contains(other.runId())).toList();
            if (lenders.stream().anyMatch(other -> other.claims().contains(key))) return true;
            if (live.stream().anyMatch(other -> other.claims().contains(key))) return false;
            List<String> claims = new ArrayList<>(run.get().claims());
            claims.add(key);
            write(withClaims(run.get(), claims));
            return true;
        }

        @Override
        public void unclaim(String runId, String key) {
            find(runId).filter(run -> run.claims().contains(key)).ifPresent(run -> {
                List<String> claims = new ArrayList<>(run.claims());
                claims.remove(key);
                write(withClaims(run, claims));
            });
        }

        @Override
        public List<Rest> rests() {
            List<Rest> all = readRests();
            long now = clock.millis();
            List<Rest> active = all.stream().filter(rest -> rest.restsAt(now)).toList();
            if (active.size() != all.size()) writeRests(active);
            return active;
        }

        @Override
        public List<Rest> rest(String runId, List<String> parameters, Instant until, String why) {
            List<LiveRun> live = live();
            Optional<LiveRun> run = live.stream().filter(other -> other.runId().equals(runId)).findFirst();
            if (run.isEmpty()) return List.of();
            // Its own holds first, then each caller's: a called run's row is its caller's, lent.
            List<LiveRun> holders = new ArrayList<>(List.of(run.get()));
            for (String caller : callers(run.get(), live)) {
                live.stream().filter(other -> other.runId().equals(caller)).findFirst().ifPresent(holders::add);
            }
            for (String parameter : parameters) {
                for (LiveRun holder : holders) {
                    // Every element held under it: a pool taking several, or a type's pool filling several parameters.
                    List<Rest> rested = holder.holds().stream().filter(one -> one.parameter().equals(parameter))
                            .map(hold -> new Rest(UUID.randomUUID().toString().substring(0, 8), hold.sharedBy(1),
                                    until.toEpochMilli(), run.get().bot(), why))
                            .toList();
                    if (rested.isEmpty()) continue;
                    List<Rest> kept = new ArrayList<>(rests().stream()
                            .filter(other -> rested.stream().noneMatch(rest -> other.rests(rest.hold()))).toList());
                    kept.addAll(rested);
                    writeRests(kept);
                    return rested;
                }
            }
            return List.of();
        }

        @Override
        public List<Rest> clear(Optional<String> id) {
            List<Rest> all = rests();
            List<Rest> ended = all.stream().filter(rest -> id.map(rest.id()::equals).orElse(true)).toList();
            if (!ended.isEmpty()) writeRests(all.stream().filter(rest -> !ended.contains(rest)).toList());
            return ended;
        }

        /** Every rest in the file, past ones too; none for no file, or one this registry did not write whole. */
        private List<Rest> readRests() {
            Path file = folder.resolve(RESTS_FILE);
            if (!Files.exists(file)) return List.of();
            byte[] bytes;
            try {
                bytes = Files.readAllBytes(file);
            } catch (IOException e) {
                // A rest that cannot be read could be dealt over: nothing is dealt.
                throw new UncheckedIOException("Could not read the rests in " + folder, e);
            }
            try {
                return List.of(JSON.readValue(bytes, Rest[].class));
            } catch (IOException | RuntimeException e) {
                return List.of();
            }
        }

        /** The rests, written whole then moved over the old file, as a run's entry is. */
        private void writeRests(List<Rest> rests) {
            Path file = folder.resolve(RESTS_FILE);
            Path partial = folder.resolve(RESTS_FILE + ".partial");
            try {
                Files.write(partial, JSON.writeValueAsBytes(rests));
                Files.move(partial, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException e) {
                deleteQuietly(partial);
                throw new UncheckedIOException("Could not keep the rests in " + folder, e);
            }
        }

        private Optional<LiveRun> find(String runId) {
            return live().stream().filter(run -> run.runId().equals(runId)).findFirst();
        }

        private LiveRun withClaims(LiveRun run, List<String> claims) {
            return run.with(claims, run.locks(), run.statuses());
        }

        /** The runs above {@code run}: who called it, who called that one, and so on; a loop ends it. */
        private Set<String> callers(LiveRun run, List<LiveRun> live) {
            Set<String> out = new HashSet<>();
            for (String parent = run.parent(); !parent.isEmpty() && out.add(parent); ) {
                String above = parent;
                parent = live.stream().filter(other -> other.runId().equals(above)).findFirst()
                        .map(LiveRun::parent).orElse("");
            }
            return out;
        }

        /** The run's file, written whole then moved over the old one, so no reader sees half of it. */
        private void write(LiveRun run) {
            Path file = fileOf(run.runId());
            Path partial = file.resolveSibling(run.runId() + ".partial");
            try {
                Files.write(partial, JSON.writeValueAsBytes(run));
                Files.move(partial, file, StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException e) {
                try {
                    Files.deleteIfExists(partial);
                } catch (IOException left) {
                    e.addSuppressed(left);
                }
                throw new UncheckedIOException("Could not hold run " + run.runId(), e);
            }
        }

        /**
         * The run a file names; empty for one whose text is not a run, which no live run wrote: each is written
         * whole. A file that cannot be opened throws instead, since it may be a live run's.
         */
        private Optional<LiveRun> read(Path file) throws IOException {
            byte[] bytes = Files.readAllBytes(file);
            try {
                return Optional.of(JSON.readValue(bytes, LiveRun.class));
            } catch (IOException | RuntimeException e) {
                return Optional.empty();
            }
        }

        private Path fileOf(String runId) {
            return folder.resolve(runId + SUFFIX);
        }
    }
}
