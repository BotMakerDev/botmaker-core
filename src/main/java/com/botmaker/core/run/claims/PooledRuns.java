// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run.claims;

import com.botmaker.core.run.claims.RunRegistry.LiveRun;
import com.botmaker.core.run.locks.RunKeys;
import com.botmaker.core.run.locks.TakenLock;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Starts several runs of one bot from one compile (spec {@code 2026-11-15-run-claims-design.md} §5): deals the rows
 * against the live runs of this PC and holds them, under one lock, so no other starter deals an element twice; then
 * starts each run's JVM with its row and run id, gives the row to that process, and frees it when the process ends,
 * or at once when it never starts.
 *
 * <p>Until a run's process has its row, the row is the core's own ({@link LiveRun#ofThisProcess}): it lives as long as
 * the core does, so a core that dies between the hold and the start leaves nothing held.
 */
public final class PooledRuns {

    private PooledRuns() {}

    /** No run was started: the words say why. */
    public static final class Refused extends Exception {
        public Refused(String message) {
            super(message);
        }
    }

    /** Starts one run's JVM: the agent given {@code runId} in its plan, the classes compiled with {@code row}'s picks. */
    @FunctionalInterface
    public interface Launcher {
        Process launch(String runId, Dealer.Row row) throws IOException;
    }

    /** A row's keys: the run's value of each key type its parameters return, with the row's picks over its values. */
    @FunctionalInterface
    public interface Keys {

        /** A bot of no key. */
        Keys NONE = row -> RunKeys.NONE;

        RunKeys of(Dealer.Row row) throws IOException;
    }

    /**
     * One run started.
     *
     * @param row   its row's index
     * @param runId its id in the live runs
     * @param picks what it was dealt, by each pool's parameter
     * @param notes what the pools' owners said about its row ({@link Dealer.Row#notes})
     */
    public record Started(int row, String runId, Process process, Map<String, List<String>> picks,
                          List<String> notes) {

        public Started {
            picks = Map.copyOf(picks);
            notes = List.copyOf(notes);
        }
    }

    /**
     * What a start did.
     *
     * @param dealing  how many could run, and why not more
     * @param started  the runs started, in row order
     * @param warnings what the runs should be told (a pool that did not read)
     * @param failed   each row that was dealt but did not start, in words; its elements are free again
     * @param claims   each method of the bot that claims a value while it runs ({@link ClaimCalls}): those keys are
     *                 decided while running, and counted into no capacity
     * @param offers   the plugins' ways to raise capacity when fewer started than asked, by title; listed, never run
     *                 by the start
     * @param how      what the start was asked to do: for {@link SeveralAsk.How#COUNT}, nothing started and the
     *                 dealing's rows are what could
     */
    public record Outcome(Dealer.Dealing dealing, List<Started> started, List<String> warnings, List<String> failed,
                          List<String> claims, List<String> offers, SeveralAsk.How how) {

        public Outcome {
            started = List.copyOf(started);
            warnings = List.copyOf(warnings);
            failed = List.copyOf(failed);
            claims = List.copyOf(claims);
            offers = List.copyOf(offers);
            if (how == null) how = SeveralAsk.How.START;
        }

        /** This outcome, saying the keys {@code sites} claim are decided while running. */
        public Outcome claiming(List<String> sites) {
            return new Outcome(dealing, started, warnings, failed, sites, offers, how);
        }

        /** This outcome, listing {@code titles} as the ways to raise capacity. */
        public Outcome offering(List<String> titles) {
            return new Outcome(dealing, started, warnings, failed, claims, titles, how);
        }

        /**
         * {@code "2 of 3 started: …"}, or {@code "2 of 3 can run: …"} for a count, the dealing's reasons, the failures,
         * then what is decided while running.
         */
        public String words() {
            // A count's line is the dealing's own, its reasons included.
            String head = how == SeveralAsk.How.COUNT ? dealing.words()
                    : started.size() + " of " + dealing.asked() + " started";
            List<String> why = new ArrayList<>();
            if (how != SeveralAsk.How.COUNT) why.addAll(dealing.reasons().stream().map(Dealer.Reason::words).toList());
            // A count lists every rest touching the bot's pools, even one that cost no run.
            else why.addAll(dealing.resting());
            why.addAll(failed);
            if (how == SeveralAsk.How.ALL_OR_NONE && started.isEmpty()) why.add("all or none was asked, so none started");
            if (!claims.isEmpty()) {
                why.add("decided while running: the keys claimed in " + String.join(", ", claims));
            }
            if (why.isEmpty()) return head;
            return head + (head.contains(": ") ? "; " : ": ") + String.join("; ", why);
        }

        /** The rows to tell: each run started, or for a count each row that could, with no run id. */
        public List<Listed> listed() {
            if (how == SeveralAsk.How.COUNT) {
                return dealing.rows().stream().map(row -> new Listed(row.index(), "", row.picks(), row.notes()))
                        .toList();
            }
            return started.stream().map(run -> new Listed(run.row(), run.runId(), run.picks(), run.notes())).toList();
        }
    }

    /**
     * One row an outcome tells.
     *
     * @param row   its index
     * @param runId the run's id; empty for a count's row, which started nothing
     * @param picks what it was dealt, by each pool's parameter
     * @param notes what the pools' owners said about it, shown with ⚠
     */
    public record Listed(int row, String runId, Map<String, List<String>> picks, List<String> notes) {
    }

    /**
     * Deals {@code ask}'s rows of {@code read}'s pools for {@code bot}, holds them, keeps what was dealt in the bot's
     * {@code .botmaker/}, and starts a run per row. A count deals under the same lock and holds, keeps and starts
     * nothing; all or none starts none unless every run asked for is dealt, held and launched, and stops those it
     * launched when one fails.
     *
     * @param project the bot's folder, where {@link DealHistory} is kept
     */
    public static Outcome start(String bot, Path project, PoolSources.Read read, SeveralAsk ask,
                                RunRegistry registry, Launcher launcher) {
        return start(bot, project, read, ask, registry, Keys.NONE, launcher);
    }

    /** {@link #start(String, Path, PoolSources.Read, SeveralAsk, RunRegistry, Launcher)} for a bot of {@code keys}. */
    public static Outcome start(String bot, Path project, PoolSources.Read read, SeveralAsk ask,
                                RunRegistry registry, Keys keys, Launcher launcher) {
        DealHistory history = DealHistory.of(project);
        boolean allOrNone = ask.how() == SeveralAsk.How.ALL_OR_NONE;
        List<String> failed = new ArrayList<>();
        List<Held> held = new ArrayList<>();
        Dealer.Dealing dealing = dealAndHold(bot, read, ask, registry, history, new Starts(read, keys), held, failed);
        if (held.isEmpty() && ask.how() != SeveralAsk.How.START) {
            // Nothing held: a count, or all or none that fell short. Nothing is kept as the last dealing either.
            return new Outcome(dealing, List.of(), read.warnings(), failed, List.of(), List.of(), ask.how());
        }
        List<Started> started = new ArrayList<>();
        int next = 0;
        try {
            history.after(held.stream().map(Held::row).toList()).keep(project);
            for (; next < held.size(); next++) {
                Held one = held.get(next);
                Process process;
                try {
                    process = launcher.launch(one.runId(), one.row());
                } catch (IOException | RuntimeException e) {
                    registry.release(one.runId());
                    failed.add("run " + (one.row().index() + 1) + " did not start: " + e.getMessage());
                    if (allOrNone) {
                        // One did not start: the ones that did are stopped, and the rest freed below.
                        for (Started run : started) {
                            run.process().destroy();
                            registry.release(run.runId());
                        }
                        started.clear();
                        next++;
                        break;
                    }
                    continue;
                }
                // Given to the run's own process: freed when it ends, even when this core has gone.
                registry.locked(locked -> locked.moveTo(one.runId(), process.toHandle()));
                process.onExit().thenRun(() -> registry.release(one.runId()));
                started.add(new Started(one.row().index(), one.runId(), process, one.row().picks(),
                        one.row().notes()));
            }
        } finally {
            // What threw left the rest the core's own, held as long as it lives: freed now.
            for (int i = next; i < held.size(); i++) registry.release(held.get(i).runId());
        }
        return new Outcome(dealing, started, read.warnings(), failed, List.of(), List.of(), ask.how());
    }

    /**
     * A lone run's row (spec {@code 2026-12-06-tool-walks-and-rests-design.md} § Lone runs dealt): dealt as {@code
     * runs:1} deals it, against the live runs, honouring the pools' sharing, claiming and locks and the deal history,
     * held as the core's own until the run's process has it ({@link HeldRun#movedTo}), and kept as the bot's last
     * dealing. Closing the {@link Dealt#held} run frees it.
     *
     * @param pins as {@code run_bot} writes them: {@code pool=value}, or {@code 1:pool=value}
     * @throws Refused with the dealer's words when no row is free, or with why a pin does not read
     */
    public static Dealt dealOne(String bot, Path project, PoolSources.Read read, List<String> pins,
                                RunRegistry registry, Keys keys) throws Refused {
        SeveralAsk ask;
        try {
            ask = SeveralAsk.pinned(1, SeveralAsk.How.START, pins == null ? List.of() : pins);
        } catch (IllegalArgumentException e) {
            throw new Refused(e.getMessage());
        }
        DealHistory history = DealHistory.of(project);
        List<String> failed = new ArrayList<>();
        List<Held> held = new ArrayList<>();
        Dealer.Dealing dealing;
        try {
            dealing = dealAndHold(bot, read, ask, registry, history, new Starts(read, keys), held, failed);
        } catch (UncheckedIOException | IllegalStateException e) {
            // A hold made before the lock's release failed is this core's own: freed now, not at its end.
            for (Held one : held) {
                try {
                    registry.release(one.runId());
                } catch (RuntimeException left) {
                    System.err.println("Run " + one.runId() + " stays held until BotMaker ends: " + left);
                }
            }
            throw new Refused("the live runs could not be read: " + e.getMessage());
        }
        if (held.isEmpty()) {
            // Dealt but not held (a lock full at the hold, a start step that threw): the failure is the whole why.
            if (dealing.complete() && !failed.isEmpty()) throw new Refused(String.join("; ", failed));
            List<String> why = new ArrayList<>(dealing.reasons().stream().map(Dealer.Reason::words).toList());
            why.addAll(failed);
            throw new Refused(dealing.words().split(": ", 2)[0]
                    + (why.isEmpty() ? "" : ": " + String.join("; ", why)));
        }
        Held one = held.getFirst();
        history.after(List.of(one.row())).keep(project);
        return new Dealt(one.row(), HeldRun.owning(registry, one.runId()), read.warnings());
    }

    /**
     * A lone run's dealt row.
     *
     * @param held     the run that holds it, live in the registry: close it at the run's end
     * @param warnings what the run should be told (a pool that did not read)
     */
    public record Dealt(Dealer.Row row, HeldRun held, List<String> warnings) {

        public Dealt {
            warnings = List.copyOf(warnings);
        }
    }

    private record Held(Dealer.Row row, String runId) {}

    /**
     * Deals {@code ask} under the registry's lock and holds each row dealt, adding it to {@code held}, or the reason it
     * was not to {@code failed}; all or none holds none unless every row is.
     */
    private static Dealer.Dealing dealAndHold(String bot, PoolSources.Read read, SeveralAsk ask, RunRegistry registry,
                                              DealHistory history, Starts starts, List<Held> held,
                                              List<String> failed) {
        boolean allOrNone = ask.how() == SeveralAsk.How.ALL_OR_NONE;
        return registry.locked(locked -> {
            Dealer.Dealing dealt = Dealer.deal(Dealer.Request.of(read.pools(), ask.runs(), locked.live())
                    .pinned(ask.pins()).after(history).starting(row -> starts.of(row).locks())
                    .resting(locked.rests()));
            if (ask.how() == SeveralAsk.How.COUNT) return dealt;
            if (allOrNone && !dealt.complete()) return dealt;
            for (Dealer.Row row : dealt.rows()) {
                String runId = RunRegistry.newRunId();
                // What the plugins say the run is (its scope, its world's session lock): taken with its row.
                PoolSources.Start start;
                try {
                    start = starts.of(row).start();
                } catch (Dealer.Failed | IOException e) {
                    failed.add("run " + (row.index() + 1) + ": " + e.getMessage());
                    continue;
                }
                Optional<RunRegistry.Conflict> conflict = locked.hold(LiveRun.ofThisProcess(runId, bot,
                        row.holds(read.pools()), row.locks(read.pools())).starting(start.scope(), start.locks()));
                if (conflict.isPresent()) failed.add("run " + (row.index() + 1) + ": " + conflict.get().words());
                else held.add(new Held(row, runId));
            }
            if (allOrNone && !failed.isEmpty()) {
                for (Held one : held) locked.release(one.runId());
                held.clear();
            }
            return dealt;
        });
    }

    /**
     * Each candidate row's start, asked once: the dealer asks it of every complete candidate, and the hold of each row
     * dealt asks it again. A start that failed gives the dealer no lock, and fails the row at its hold.
     */
    private static final class Starts {

        private final PoolSources.Read read;
        private final Keys keys;
        private final Map<Dealer.Row, Asked> asked = new HashMap<>();

        Starts(PoolSources.Read read, Keys keys) {
            this.read = read;
            this.keys = keys;
        }

        /** {@code row}'s start; its notes play no part. */
        Asked of(Dealer.Row row) {
            return asked.computeIfAbsent(new Dealer.Row(row.index(), row.picks()), this::ask);
        }

        private Asked ask(Dealer.Row row) {
            try {
                return new Asked(read.start(row.picks()).filled(keys.of(row)), null);
            } catch (IOException | RuntimeException | LinkageError e) {
                // Whatever a plugin's step throws fails this row at its hold, never the whole dealing.
                return new Asked(null, e);
            }
        }

        /** A start, or why it failed. */
        record Asked(PoolSources.Start answer, Throwable failure) {

            /** The start's locks; none when it failed. */
            List<TakenLock> locks() {
                return answer == null ? List.of() : answer.locks();
            }

            PoolSources.Start start() throws IOException {
                if (failure == null) return answer;
                if (failure instanceof IOException io) throw io;
                if (failure instanceof Dealer.Failed thrown) throw thrown;
                throw new IOException("the start step failed: " + failure, failure);
            }
        }
    }
}
