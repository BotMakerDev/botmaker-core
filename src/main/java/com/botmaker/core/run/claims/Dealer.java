// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run.claims;

import com.botmaker.core.run.claims.RunRegistry.Hold;
import com.botmaker.core.run.claims.RunRegistry.LiveRun;
import com.botmaker.core.run.claims.RunRegistry.Rest;
import com.botmaker.core.run.locks.LockRegistry;
import com.botmaker.core.run.locks.ScopeKey;
import com.botmaker.core.run.locks.TakenLock;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Deals several runs their rows (spec {@code 2026-11-15-run-claims-design.md} §4, §5): one pick from every pool, no
 * element in more live runs than it allows. Pure: it reads the pools, the live runs and what each row held last, and
 * holds nothing. Its caller deals and holds under {@link RunRegistry#locked}, so two starters never deal one element
 * twice.
 *
 * <p>A row is dealt pool by pool, in the pools' order: each takes its first free element its narrowing leaves, and a
 * pool with none sends the row back to the pool before it for its next element. Rows are dealt one after the other,
 * so what the dealing counts is the rows it found, which is the capacity the window shows, with why it stopped.
 */
public final class Dealer {

    private Dealer() {}

    /** What a pool's owner leaves of its free elements, given the row's picks before it. */
    @FunctionalInterface
    public interface Narrowing {

        /** Every free element goes with any row. */
        Narrowing NONE = (free, picks) -> free;

        /**
         * Those of {@code free} that can join a row holding {@code picks}, in the order to try them. Anything else
         * answered is dropped, and {@code null} reads as none. Asked once for each free set and row so far.
         *
         * @param picks the row so far, by each pool's {@link Source#parameter}
         */
        List<String> left(List<String> free, Map<String, List<String>> picks);
    }

    /** What a pool's owner says about a row dealt one of its elements: words shown on the row, never a choice. */
    @FunctionalInterface
    public interface Noting {

        /** No row is noted. */
        Noting NONE = (element, picks) -> Optional.empty();

        /**
         * The words for a row dealt {@code element}, if any. Asked once for each element a dealt row holds.
         *
         * @param picks the row before this pool, by each pool's {@link Source#parameter}
         */
        Optional<String> note(String element, Map<String, List<String>> picks);
    }

    /**
     * One pool as the dealing reads it, a bot's or a plugin's.
     *
     * @param owner     who its elements are held under: the plugin's {@code groupId:artifactId}, or the bot
     * @param parameter the parameter it fills, which names the pool: a plugin's parameter id, or the bot's
     *                  {@code owner class#method}
     * @param name      what its elements are called in a reason, {@code accounts}
     * @param elements  every element, as the grammar writes it, in the order to deal
     * @param take      how many elements a run takes; {@code 0} for one
     * @param each      how many live runs may hold one element at once, unless {@code shares} says otherwise for it
     * @param rotates   whether the element used least recently is dealt first, rather than the row's last one
     * @param shares    by element, how many live runs may hold that one at once, in place of {@code each}: what a
     *                  plugin's {@code PluginPool.sharing} answered (2026-11-27)
     * @param locks     by element, the locks a run dealt it holds: no more live runs and rows of a dealing hold one
     *                  than its capacity; what a plugin's {@code PluginPool.claiming} answered (2026-11-27, typed
     *                  2026-12-04)
     * @param noting    what a dealt row is told about its element: a plugin's {@code PluginPool.noting} (2026-11-27)
     */
    public record Source(Hold.Kind kind, String owner, String parameter, String name, List<String> elements, int take,
                         int each, boolean rotates, Narrowing narrowing, Map<String, Integer> shares,
                         Map<String, List<TakenLock>> locks, Noting noting) {

        public Source {
            Objects.requireNonNull(kind, "kind");
            Objects.requireNonNull(owner, "owner");
            Objects.requireNonNull(parameter, "parameter");
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(narrowing, "narrowing");
            Objects.requireNonNull(noting, "noting");
            elements = List.copyOf(new LinkedHashSet<>(elements));
            if (take < 0) throw new IllegalArgumentException("take " + take + " < 0");
            if (each < 1) throw new IllegalArgumentException("each " + each + " < 1");
            shares = Map.copyOf(Objects.requireNonNull(shares, "shares"));
            shares.forEach((element, n) -> {
                if (n < 1) throw new IllegalArgumentException("share of " + element + " " + n + " < 1");
            });
            Map<String, List<TakenLock>> byElement = new HashMap<>();
            Objects.requireNonNull(locks, "locks").forEach((element, held) -> {
                if (!held.isEmpty()) byElement.put(element, List.copyOf(new LinkedHashSet<>(held)));
            });
            locks = Map.copyOf(byElement);
        }

        /** A bot's own pool: one element a run, held by one run, sticky. */
        public static Source bot(String bot, String parameter, String name, List<String> elements) {
            return new Source(Hold.Kind.BOT, bot, parameter, name, elements, 0, 1, false, Narrowing.NONE, Map.of(),
                    Map.of(), Noting.NONE);
        }

        /** A plugin's pool, held for every bot on this PC. */
        public static Source plugin(String coordinate, String parameter, String name, List<String> elements) {
            return new Source(Hold.Kind.PLUGIN, coordinate, parameter, name, elements, 0, 1, false, Narrowing.NONE,
                    Map.of(), Map.of(), Noting.NONE);
        }

        /** This pool, each run taking {@code k} elements. */
        public Source taking(int k) {
            return new Source(kind, owner, parameter, name, elements, k, each, rotates, narrowing, shares, locks,
                    noting);
        }

        /** This pool, {@code n} live runs sharing an element. */
        public Source sharedBy(int n) {
            return new Source(kind, owner, parameter, name, elements, take, n, rotates, narrowing, shares, locks,
                    noting);
        }

        /** This pool, {@code byElement} live runs sharing each element it names, the others as {@link #each}. */
        public Source sharedBy(Map<String, Integer> byElement) {
            return new Source(kind, owner, parameter, name, elements, take, each, rotates, narrowing, byElement,
                    locks, noting);
        }

        /** This pool, a run dealt an element {@code byElement} names holding those locks beside it. */
        public Source locking(Map<String, List<TakenLock>> byElement) {
            return new Source(kind, owner, parameter, name, elements, take, each, rotates, narrowing, shares,
                    byElement, noting);
        }

        /** This pool, its least recently used element dealt first. */
        public Source rotating() {
            return new Source(kind, owner, parameter, name, elements, take, each, true, narrowing, shares, locks,
                    noting);
        }

        /** This pool, its free elements narrowed by the row's earlier picks. */
        public Source narrowedBy(Narrowing by) {
            return new Source(kind, owner, parameter, name, elements, take, each, rotates, by, shares, locks, noting);
        }

        /** This pool, a dealt row told what {@code by} says about its element. */
        public Source noting(Noting by) {
            return new Source(kind, owner, parameter, name, elements, take, each, rotates, narrowing, shares, locks,
                    by);
        }

        /** The locks a run dealt {@code element} holds; none for most. */
        public List<TakenLock> locks(String element) {
            return locks.getOrDefault(element, List.of());
        }

        /** How many elements one run takes. */
        public int perRun() {
            return Math.max(1, take);
        }

        /** How many live runs may hold {@code element} at once. */
        public int each(String element) {
            return shares.getOrDefault(element, each);
        }

        /** {@code element} as the registry holds it for a run. */
        public Hold hold(String element) {
            return new Hold(kind, owner, parameter, element, each(element));
        }
    }

    /**
     * One run's picks.
     *
     * @param index which of the runs asked for it is, from 0: what its pins and its last picks are kept under
     * @param picks each pool's pick by its {@link Source#parameter}, in the pools' order: one element, or as many
     *              as the pool takes
     * @param notes what the pools' owners say about the row, shown on it with ⚠ ({@link Source#noting}), each once
     */
    public record Row(int index, Map<String, List<String>> picks, List<String> notes) {

        public Row {
            Map<String, List<String>> copy = new LinkedHashMap<>();
            picks.forEach((parameter, pick) -> copy.put(parameter, List.copyOf(pick)));
            picks = Collections.unmodifiableMap(copy);
            notes = List.copyOf(new LinkedHashSet<>(notes));
        }

        /** A row with no note. */
        public Row(int index, Map<String, List<String>> picks) {
            this(index, picks, List.of());
        }

        /** What the registry holds for this row, over the {@code pools} it was dealt from. */
        public List<Hold> holds(List<Source> pools) {
            List<Hold> out = new ArrayList<>();
            for (Source pool : pools) {
                for (String element : picks.getOrDefault(pool.parameter(), List.of())) out.add(pool.hold(element));
            }
            return List.copyOf(out);
        }

        /** The locks this row holds beside its elements, each once ({@link Source#locks}). */
        public List<TakenLock> locks(List<Source> pools) {
            Set<TakenLock> out = new LinkedHashSet<>();
            for (Source pool : pools) {
                for (String element : picks.getOrDefault(pool.parameter(), List.of())) out.addAll(pool.locks(element));
            }
            return List.copyOf(out);
        }
    }

    /**
     * Why fewer rows were dealt than asked for.
     *
     * @param pool     the pool's {@link Source#parameter}
     * @param elements the elements it is about; none for {@link Kind#TOO_FEW}
     * @param count    how many: elements missing, elements with nothing to go with, or one
     */
    public record Reason(Kind kind, String pool, List<String> elements, int count, String words) {

        /** What kind of reason it is. */
        public enum Kind {
            /** The pool has fewer elements than the runs asked for need. */
            TOO_FEW,
            /** Free elements of the pool make no complete row: a later pool leaves nothing to go with them. */
            INCOMPLETE,
            /** An element is held by another live run, in a pool that falls short. */
            HELD,
            /** A row's pin could not be dealt as given. */
            PIN,
            /** An element rests ({@link Request#rests}), in a pool that falls short. */
            RESTING
        }

        public Reason {
            elements = List.copyOf(elements);
        }
    }

    /**
     * What to deal.
     *
     * @param pools the pools in the order a row is dealt: the plugins' first, then the bot's
     * @param runs  how many rows are asked for
     * @param live  the live runs of this PC, as the registry reads them
     * @param pins  the picks the user fixed, by row index then by pool: dealt as given, or the row is not dealt
     * @param last   what each row held last time, and when each element was last used
     * @param starts the session locks the start step gives a whole row: a row whose lock has no room is not dealt,
     *               and the row goes on to its next candidate
     * @param rests  the rests not past their time: a resting element is dealt to no row, a pin's included
     */
    public record Request(List<Source> pools, int runs, List<LiveRun> live,
                          Map<Integer, Map<String, List<String>>> pins, DealHistory last, StartLocks starts,
                          List<Rest> rests) {

        public Request {
            pools = List.copyOf(pools);
            live = List.copyOf(live);
            pins = Map.copyOf(pins);
            rests = List.copyOf(rests);
            Objects.requireNonNull(last, "last");
            Objects.requireNonNull(starts, "starts");
            if (runs < 0) throw new IllegalArgumentException("runs " + runs + " < 0");
            Set<String> named = new LinkedHashSet<>();
            for (Source pool : pools) {
                if (!named.add(pool.parameter())) {
                    throw new IllegalArgumentException("Two pools fill " + pool.parameter());
                }
            }
        }

        /** {@code runs} rows from {@code pools}, with no pin and no memory of an earlier dealing. */
        public static Request of(List<Source> pools, int runs, List<LiveRun> live) {
            return new Request(pools, runs, live, Map.of(), DealHistory.NONE, StartLocks.NONE, List.of());
        }

        /** This request, with {@code pins}. */
        public Request pinned(Map<Integer, Map<String, List<String>>> pins) {
            return new Request(pools, runs, live, pins, last, starts, rests);
        }

        /** This request, remembering {@code last}. */
        public Request after(DealHistory last) {
            return new Request(pools, runs, live, pins, last, starts, rests);
        }

        /** This request, each row asking {@code starts} its session locks. */
        public Request starting(StartLocks starts) {
            return new Request(pools, runs, live, pins, last, starts, rests);
        }

        /** This request, leaving out what {@code rests} name. */
        public Request resting(List<Rest> rests) {
            return new Request(pools, runs, live, pins, last, starts, rests);
        }
    }

    /** The session locks a complete row would take when it starts: the start step's, filled with the row's keys. */
    @FunctionalInterface
    public interface StartLocks {

        /** No start step: a row takes no lock beside its elements'. */
        StartLocks NONE = row -> List.of();

        /** {@code row}'s locks; asked for each complete candidate, so an answer is best kept by the asker. */
        List<TakenLock> of(Row row);
    }

    /**
     * What was dealt.
     *
     * @param asked   how many rows were asked for
     * @param rows    the complete, free rows found, by index
     * @param reasons why there are fewer than asked; none when every row was dealt
     * @param resting the rests of the pools' elements that no reason tells, in words: what a count lists beside them
     */
    public record Dealing(int asked, List<Row> rows, List<Reason> reasons, List<String> resting) {

        public Dealing {
            rows = List.copyOf(rows);
            reasons = List.copyOf(reasons);
            resting = List.copyOf(resting);
        }

        /** A dealing touching no rest. */
        public Dealing(int asked, List<Row> rows, List<Reason> reasons) {
            this(asked, rows, reasons, List.of());
        }

        /** How many runs can start: the number of complete, free rows. */
        public int capacity() {
            return rows.size();
        }

        /** Whether every run asked for got its row. */
        public boolean complete() {
            return rows.size() == asked;
        }

        /** The capacity in one line, {@code 7 of 11 can run: …}. */
        public String words() {
            if (complete()) return asked + " of " + asked + " can run";
            StringBuilder out = new StringBuilder(capacity() + " of " + asked + " can run");
            String sep = ": ";
            for (Reason reason : reasons) {
                out.append(sep).append(reason.words());
                sep = "; ";
            }
            return out.toString();
        }
    }

    /** A pool's owner threw while the host dealt: nothing is dealt, and no run starts. */
    public static final class Failed extends RuntimeException {

        private final String owner;

        public Failed(String owner, String what, Throwable cause) {
            super(owner + " " + what + (cause == null || cause.getMessage() == null ? "" : ": " + cause.getMessage()),
                    cause);
            this.owner = owner;
        }

        /** Whose pool failed: the plugin's {@code groupId:artifactId}. */
        public String owner() {
            return owner;
        }
    }

    /**
     * Deals {@code request}.
     *
     * @throws Failed when a pool's narrowing or noting throws
     */
    public static Dealing deal(Request request) {
        return new Table(request).deal();
    }

    /** One dealing's state: what each row took so far. */
    private static final class Table {

        private final Request request;
        private final List<Source> pools;
        /** By pool then element: how many rows of this dealing hold it. */
        private final Map<String, Map<String, Integer>> taken = new HashMap<>();
        /** By pool then element: how many rows not dealt yet pin it. */
        private final Map<String, Map<String, Integer>> reserved = new HashMap<>();
        private final List<Reason> reasons = new ArrayList<>();
        /** By pool where a row found nothing: the first pool's picks that led there, what makes no complete row. */
        private final Map<String, Set<String>> stuck = new LinkedHashMap<>();
        /** A narrowing's answer, by pool, free elements and row so far: a plugin is asked each once. */
        private final Map<List<Object>, List<String>> narrowed = new HashMap<>();
        /** The rows whose pins can be dealt at all: only those keep their elements from the rows before them. */
        private final Set<Integer> fitting = new LinkedHashSet<>();
        /** Why the row being dealt could not take its pin, the first time it was found. */
        private Reason pinMissed;
        /** By lock scope: how many rows of this dealing hold it ({@link Source#locks}). */
        private final Map<ScopeKey, Integer> locksTaken = new HashMap<>();
        /** By lock scope: how many rows not dealt yet pin an element that holds it. */
        private final Map<ScopeKey, Integer> locksReserved = new HashMap<>();
        /** By lock scope: the least capacity a dealt row asked of it; a scope holds no more rows than that. */
        private final Map<ScopeKey, Integer> leastTaken = new HashMap<>();
        /** The first session lock that left a row undealt ({@link Request#starts}). */
        private TakenLock sessionFull;
        /** The first session lock a candidate of the row being dealt found with no room. */
        private TakenLock rowFull;

        Table(Request request) {
            this.request = request;
            this.pools = request.pools();
            for (int row = 0; row < request.runs(); row++) {
                Optional<Reason> unfit = unfit(row, pinsOf(row));
                if (unfit.isPresent()) {
                    reasons.add(unfit.get());
                } else {
                    fitting.add(row);
                    reserve(row, 1);
                }
            }
        }

        Dealing deal() {
            List<Row> rows = new ArrayList<>();
            // Whether an unpinned row found nothing since the free elements last grew: the next finds nothing too,
            // since each row tries every option its pools leave.
            boolean dry = false;
            for (int index = 0; index < request.runs(); index++) {
                Map<String, List<String>> pins = pinsOf(index);
                if (!fitting.contains(index)) continue;
                reserve(index, -1);
                if (!pins.isEmpty()) {
                    pinMissed = null;
                    Map<String, List<String>> picks = new LinkedHashMap<>();
                    if (row(index, pins, picks)) {
                        take(rows, index, picks);
                    } else {
                        reasons.add(pinMissed != null ? pinMissed : new Reason(Reason.Kind.PIN, "", List.of(), 1,
                                "Run " + (index + 1) + "'s pins do not go with the rest of its row"));
                        // Its pins are free again: the rows after it may take them.
                        dry = false;
                    }
                    continue;
                }
                if (dry) continue;
                Map<String, List<String>> picks = new LinkedHashMap<>();
                if (row(index, pins, picks)) take(rows, index, picks);
                else dry = true;
            }
            if (rows.size() < request.runs()) explain(rows.size());
            return new Dealing(request.runs(), rows, reasons, restingWords());
        }

        /**
         * Fills row {@code index}'s {@code picks}; a session lock found full says why only when the row found none,
         * not when a later candidate of the same row was dealt.
         */
        private boolean row(int index, Map<String, List<String>> pins, Map<String, List<String>> picks) {
            rowFull = null;
            boolean dealt = fill(index, 0, pins, picks);
            if (!dealt && sessionFull == null) sessionFull = rowFull;
            return dealt;
        }

        private void take(List<Row> rows, int index, Map<String, List<String>> picks) {
            picks.forEach((pool, pick) -> pick.forEach(element -> count(taken, pool, element, 1)));
            Row dealt = new Row(index, picks);
            // Each scope once, the row's elements' locks and its session locks alike, at the least capacity it asked.
            Map<ScopeKey, Integer> asked = new LinkedHashMap<>();
            for (TakenLock lock : dealt.locks(pools)) asked.merge(lock.scope(), lock.capacity(), Math::min);
            for (TakenLock lock : request.starts().of(dealt)) asked.merge(lock.scope(), lock.capacity(), Math::min);
            asked.forEach((scope, capacity) -> {
                locksTaken.merge(scope, 1, Integer::sum);
                leastTaken.merge(scope, capacity, Math::min);
            });
            rows.add(new Row(index, picks, notesOf(picks)));
        }

        /** What each pool's owner says about the row {@code picks} dealt, each pool asked with the picks before it. */
        private List<String> notesOf(Map<String, List<String>> picks) {
            List<String> notes = new ArrayList<>();
            Map<String, List<String>> before = new LinkedHashMap<>();
            for (Source pool : pools) {
                List<String> pick = picks.getOrDefault(pool.parameter(), List.of());
                if (pool.noting() != Noting.NONE) {
                    Map<String, List<String>> seen = Collections.unmodifiableMap(new LinkedHashMap<>(before));
                    for (String element : pick) {
                        Optional<String> note;
                        try {
                            note = pool.noting().note(element, seen);
                        } catch (Failed failed) {
                            throw failed;
                        } catch (RuntimeException | LinkageError e) {
                            throw new Failed(pool.owner(), "failed while noting " + pool.name(), e);
                        }
                        if (note != null) note.filter(words -> !words.isBlank()).ifPresent(notes::add);
                    }
                }
                if (!pick.isEmpty()) before.put(pool.parameter(), pick);
            }
            return notes;
        }

        /** The locks the elements of {@code pick} in the pool filling {@code parameter} hold; none for no pool. */
        private List<TakenLock> locksOf(String parameter, List<String> pick) {
            return pools.stream().filter(pool -> pool.parameter().equals(parameter)).findFirst()
                    .map(pool -> pick.stream().flatMap(element -> pool.locks(element).stream()).distinct().toList())
                    .orElse(List.of());
        }

        /** A live run that holds {@code lock}, if one does. */
        private Optional<LiveRun> lockHolder(TakenLock lock) {
            return LockRegistry.holders(request.live(), lock, Set.of()).stream().findFirst();
        }

        /** Whether live runs alone fill {@code lock}, whatever this dealing does (its rows' least capacity aside). */
        private boolean fullLive(TakenLock lock) {
            return LockRegistry.holders(request.live(), lock, Set.of()).size()
                    >= LockRegistry.capacity(request.live(), lock);
        }

        /**
         * Whether a row may take {@code lock}: the live runs holding it, the dealt rows and (unless pinned) the rows
         * that pin it leave room under its capacity.
         */
        private boolean lockFree(TakenLock lock, boolean pinned) {
            int held = LockRegistry.holders(request.live(), lock, Set.of()).size()
                    + locksTaken.getOrDefault(lock.scope(), 0)
                    + (pinned ? 0 : locksReserved.getOrDefault(lock.scope(), 0));
            return held < capacity(lock);
        }

        /** How many runs may hold {@code lock}'s scope: the least the live runs, the dealt rows and {@code lock} ask. */
        private int capacity(TakenLock lock) {
            return Math.min(LockRegistry.capacity(request.live(), lock),
                    leastTaken.getOrDefault(lock.scope(), Integer.MAX_VALUE));
        }

        private Map<String, List<String>> pinsOf(int row) {
            Map<String, List<String>> pins = request.pins().get(row);
            return pins == null ? Map.of() : pins;
        }

        private void reserve(int row, int by) {
            pinsOf(row).forEach((pool, pick) -> {
                pick.forEach(element -> count(reserved, pool, element, by));
                locksOf(pool, pick).forEach(lock -> locksReserved.merge(lock.scope(), by, Integer::sum));
            });
        }

        private static void count(Map<String, Map<String, Integer>> counts, String pool, String element, int by) {
            counts.computeIfAbsent(pool, any -> new HashMap<>()).merge(element, by, Integer::sum);
        }

        private static int counted(Map<String, Map<String, Integer>> counts, String pool, String element) {
            return counts.getOrDefault(pool, Map.of()).getOrDefault(element, 0);
        }

        /**
         * Why a row's pins can never be dealt, whatever the rows before it take: a pool none fills, a pick of the
         * wrong size or not in its pool, an element live runs hold as often as it may be held.
         */
        private Optional<Reason> unfit(int row, Map<String, List<String>> pins) {
            for (Map.Entry<String, List<String>> pin : pins.entrySet()) {
                Optional<Source> pool = pools.stream().filter(one -> one.parameter().equals(pin.getKey())).findFirst();
                List<String> pick = pin.getValue() == null ? List.of() : pin.getValue();
                String why = pool.isEmpty() ? "no pool fills " + pin.getKey()
                        : pick.size() != pool.get().perRun() || new LinkedHashSet<>(pick).size() != pick.size()
                                ? pool.get().name() + " takes " + pool.get().perRun() + " different elements"
                                : pick.stream().filter(element -> !pool.get().elements().contains(element)).findFirst()
                                        .map(element -> element + " is not in " + pool.get().name())
                                        .or(() -> pick.stream()
                                                .flatMap(element -> restOf(pool.get(), element).stream())
                                                .findFirst().map(Rest::words))
                                        .orElseGet(() -> pick.stream()
                                                .filter(element -> held(pool.get(), element)
                                                        >= share(pool.get(), element))
                                                .findFirst()
                                                .map(element -> element + " is held by a run of " + holder(pool.get(),
                                                        element).map(LiveRun::bot).orElse("another bot"))
                                                .orElseGet(() -> locksOf(pin.getKey(), pick).stream()
                                                        .filter(this::fullLive)
                                                        .flatMap(lock -> lockHolder(lock).stream()
                                                                .map(run -> lock.words() + " is held by a run of "
                                                                        + run.bot()))
                                                        .findFirst().orElse(null)));
                if (why != null) {
                    return Optional.of(new Reason(Reason.Kind.PIN, pin.getKey(), pick, 1,
                            "Run " + (row + 1) + "'s pin: " + why));
                }
            }
            return Optional.empty();
        }

        /** Fills {@code picks} from pool {@code at} on, going back on a dead end. */
        private boolean fill(int row, int at, Map<String, List<String>> pins, Map<String, List<String>> picks) {
            if (at == pools.size()) return sessionFree(row, picks, !pins.isEmpty());
            Source pool = pools.get(at);
            List<String> pinned = pins.get(pool.parameter());
            List<String> free = pool.elements().stream().filter(element -> slots(pool, element, pinned != null) > 0)
                    .toList();
            if (pinned != null) {
                boolean fits = free.containsAll(pinned) && narrowed(pool, free, picks).containsAll(pinned);
                if (!fits) {
                    if (pinMissed == null) pinMissed = pinReason(row, pool, pinned, free);
                    return false;
                }
                picks.put(pool.parameter(), pinned);
                if (fill(row, at + 1, pins, picks)) return true;
                picks.remove(pool.parameter());
                return false;
            }
            List<String> left = narrowed(pool, ordered(pool, row, free), picks);
            if (choose(left, pool.perRun(), 0, new ArrayList<>(),
                    option -> {
                        picks.put(pool.parameter(), option);
                        if (fill(row, at + 1, pins, picks)) return true;
                        picks.remove(pool.parameter());
                        return false;
                    })) {
                return true;
            }
            // Free elements the owner leaves too few of: what the row's first pick was goes with none of them.
            if (left.size() < pool.perRun() && free.size() >= pool.perRun()) {
                Set<String> without = stuck.computeIfAbsent(pool.parameter(), any -> new LinkedHashSet<>());
                if (at == 0) without.addAll(free);
                else without.addAll(picks.get(pools.getFirst().parameter()));
            }
            return false;
        }

        /**
         * Whether the complete row {@code picks} may take every session lock the start step gives it; the first lock
         * found full is kept to say why. A pinned row ignores what later rows pin, as its elements' locks do.
         */
        private boolean sessionFree(int row, Map<String, List<String>> picks, boolean pinned) {
            for (TakenLock lock : request.starts().of(new Row(row, picks))) {
                if (lockFree(lock, pinned)) continue;
                if (rowFull == null) rowFull = lock;
                return false;
            }
            return true;
        }

        /** Tries each choice of {@code k} of {@code left} in order, until {@code then} takes one. */
        private static boolean choose(List<String> left, int k, int from, List<String> chosen,
                                      Predicate<List<String>> then) {
            if (chosen.size() == k) return then.test(List.copyOf(chosen));
            for (int i = from; i <= left.size() - (k - chosen.size()); i++) {
                chosen.add(left.get(i));
                if (choose(left, k, i + 1, chosen, then)) return true;
                chosen.removeLast();
            }
            return false;
        }

        private Reason pinReason(int row, Source pool, List<String> pinned, List<String> free) {
            String run = "Run " + (row + 1) + "'s pin: ";
            for (String element : pinned) {
                if (free.contains(element)) continue;
                return new Reason(Reason.Kind.PIN, pool.parameter(), pinned, 1, run + element
                        + " is dealt to another run");
            }
            return new Reason(Reason.Kind.PIN, pool.parameter(), pinned, 1,
                    run + String.join(", ", pinned) + " does not go with the rest of its row");
        }

        /**
         * How many more rows may take {@code element}: none while a lock it brings has no room; a pin ignores what
         * later rows pin.
         */
        private int slots(Source pool, String element, boolean pinned) {
            if (restOf(pool, element).isPresent()) return 0;
            if (!pool.locks(element).stream().allMatch(lock -> lockFree(lock, pinned))) return 0;
            return roomFor(pool, element, pinned);
        }

        /** {@link #slots} as the element's own holds count it, its locks aside. */
        private int roomFor(Source pool, String element, boolean pinned) {
            return share(pool, element) - held(pool, element) - counted(taken, pool.parameter(), element)
                    - (pinned ? 0 : counted(reserved, pool.parameter(), element));
        }

        /** The rest of {@code element}, if it rests. */
        private Optional<Rest> restOf(Source pool, String element) {
            Hold asked = pool.hold(element);
            return request.rests().stream().filter(rest -> rest.rests(asked)).findFirst();
        }

        /** The words of each rest of the pools' elements that no {@link Reason.Kind#RESTING} reason tells. */
        private List<String> restingWords() {
            Set<String> told = new HashSet<>();
            for (Reason reason : reasons) if (reason.kind() == Reason.Kind.RESTING) told.add(reason.words());
            List<String> out = new ArrayList<>();
            for (Source pool : pools) {
                for (String element : pool.elements()) {
                    restOf(pool, element).map(Rest::words).filter(words -> !told.contains(words)).ifPresent(out::add);
                }
            }
            return out;
        }

        /** How many live runs hold {@code element}. */
        private int held(Source pool, String element) {
            Hold asked = pool.hold(element);
            return (int) request.live().stream().flatMap(run -> run.holds().stream()).filter(asked::sameElement)
                    .count();
        }

        /** How many runs may hold {@code element} at once: the least any hold of it allows, as the registry counts. */
        private int share(Source pool, String element) {
            Hold asked = pool.hold(element);
            return request.live().stream().flatMap(run -> run.holds().stream()).filter(asked::sameElement)
                    .mapToInt(Hold::share).reduce(pool.each(element), Math::min);
        }

        private Optional<LiveRun> holder(Source pool, String element) {
            Hold asked = pool.hold(element);
            return request.live().stream().filter(run -> run.holds().stream().anyMatch(asked::sameElement))
                    .findFirst();
        }

        /**
         * {@code free} in the order to try for {@code row}: its last pick first, or the least recently used. A shared
         * pool then deals the elements with the most room left first, so rows that take several spread over them.
         */
        private List<String> ordered(Source pool, int row, List<String> free) {
            DealHistory last = request.last();
            List<String> out = new ArrayList<>(free);
            if (pool.rotates()) {
                out.sort(Comparator.comparingLong(element -> last.usedAt(pool.parameter(), element)));
            } else {
                List<String> mine = last.held(row, pool.parameter());
                Set<String> others = new LinkedHashSet<>();
                for (int other = 0; other < request.runs(); other++) {
                    if (other != row) others.addAll(last.held(other, pool.parameter()));
                }
                // The row's own last pick, then what no other row asked for held, then the rest: each stable.
                out.sort(Comparator.comparingInt(
                        element -> mine.contains(element) ? 0 : others.contains(element) ? 2 : 1));
            }
            // A pool shared whole spreads its rows; a plugin's per-element shares keep its own order, so an element no
            // run limits (a desktop) does not crowd out those it listed first.
            if (pool.each() > 1) {
                out.sort(Comparator.comparingInt((String element) -> slots(pool, element, false)).reversed());
            }
            return out;
        }

        private List<String> narrowed(Source pool, List<String> free, Map<String, List<String>> picks) {
            if (pool.narrowing() == Narrowing.NONE) return free;
            List<Object> key = List.of(pool.parameter(), List.copyOf(free), Map.copyOf(picks));
            List<String> known = narrowed.get(key);
            if (known != null) return known;
            List<String> answered;
            try {
                answered = pool.narrowing().left(List.copyOf(free), Collections.unmodifiableMap(picks));
            } catch (Failed failed) {
                throw failed;
            } catch (RuntimeException | LinkageError e) {
                throw new Failed(pool.owner(), "failed while narrowing " + pool.name(), e);
            }
            Set<String> among = Set.copyOf(free);
            List<String> left = answered == null ? List.of()
                    : new LinkedHashSet<>(answered).stream().filter(Objects::nonNull).filter(among::contains).toList();
            narrowed.put(key, left);
            return left;
        }

        /** Why rows are missing, counted over the pools as the dealing left them. */
        private void explain(int dealt) {
            int before = reasons.size();
            for (Source pool : pools) {
                // As longs: an element any number of runs share counts Integer.MAX_VALUE.
                long all = pool.elements().stream().mapToLong(element -> share(pool, element)).sum();
                long room = pool.elements().stream().filter(element -> restOf(pool, element).isEmpty())
                        .mapToLong(element -> Math.max(0, share(pool, element) - held(pool, element))).sum();
                long needed = (long) request.runs() * pool.perRun();
                // Another run's hold, or a rest, is a reason only where the pool falls short.
                if (needed > room) {
                    for (String element : pool.elements()) {
                        restOf(pool, element).ifPresent(rest -> reasons.add(new Reason(Reason.Kind.RESTING,
                                pool.parameter(), List.of(element), 1, rest.words())));
                    }
                    for (String element : pool.elements()) {
                        if (held(pool, element) >= share(pool, element)) {
                            String by = holder(pool, element).map(LiveRun::bot).orElse("another bot");
                            reasons.add(new Reason(Reason.Kind.HELD, pool.parameter(), List.of(element), 1,
                                    element + " is held by a run of " + by));
                        }
                    }
                }
                if (needed > all) {
                    int missing = (int) Math.ceilDiv(needed - all, (long) pool.each());
                    reasons.add(new Reason(Reason.Kind.TOO_FEW, pool.parameter(), List.of(), missing,
                            missing + " more of " + pool.name() + (missing == 1 ? " is" : " are") + " needed"));
                }
            }
            explainLocks();
            Source first = pools.isEmpty() ? null : pools.getFirst();
            stuck.forEach((parameter, without) -> {
                Source pool = pools.stream().filter(one -> one.parameter().equals(parameter)).findFirst()
                        .orElseThrow();
                // Only what is still free: an element a dealt row took found its row after all.
                List<String> still = without.stream()
                        .filter(element -> counted(taken, first.parameter(), element) == 0).toList();
                if (still.isEmpty()) return;
                String words = pool == first ? "Nothing free in " + pool.name() + " can be dealt"
                        : still.size() + " of " + first.name() + " " + (still.size() == 1 ? "has" : "have")
                          + " nothing free in " + pool.name();
                reasons.add(new Reason(Reason.Kind.INCOMPLETE, first.parameter(), still, still.size(),
                        words + ": " + String.join(", ", still)));
            });
            if (reasons.size() == before && reasons.stream().noneMatch(reason -> reason.kind() == Reason.Kind.PIN)) {
                reasons.add(new Reason(Reason.Kind.INCOMPLETE, "", List.of(), request.runs() - dealt,
                        "the free elements make no more complete rows"));
            }
        }

        /**
         * Each lock that closes an element with room left ({@link Source#locks}), once: full with live runs, or with
         * them and the rows of this dealing.
         */
        private void explainLocks() {
            Set<ScopeKey> told = new HashSet<>();
            for (Source pool : pools) {
                for (String element : pool.elements()) {
                    if (roomFor(pool, element, false) <= 0) continue;
                    for (TakenLock lock : pool.locks(element)) {
                        if (lockFree(lock, true) || !told.add(lock.scope())) continue;
                        reasons.add(lockReason(pool.parameter(), List.of(element), lock));
                    }
                }
            }
            if (sessionFull != null && told.add(sessionFull.scope())) {
                reasons.add(lockReason("", List.of(), sessionFull));
            }
        }

        /** Why {@code lock} closed a row: a live run holds it, or the dealing filled it. */
        private Reason lockReason(String pool, List<String> elements, TakenLock lock) {
            Optional<LiveRun> by = lockHolder(lock);
            if (fullLive(lock) && by.isPresent()) {
                return new Reason(Reason.Kind.HELD, pool, elements, 1,
                        lock.words() + " is held by a run of " + by.get().bot());
            }
            int capacity = capacity(lock);
            return new Reason(Reason.Kind.INCOMPLETE, pool, elements, 1,
                    lock.words() + " is held by " + (capacity == 1 ? "one run" : capacity + " runs") + " at a time");
        }
    }
}
