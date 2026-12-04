// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run.locks;

import com.botmaker.core.run.claims.RunRegistry;
import com.botmaker.core.run.claims.RunRegistry.LiveRun;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * The locks of this PC's live runs (spec {@code 2026-12-04-params-variants-design.md} § Worlds, locks and fact
 * scopes): every bot's runs counted together, a lock's scope value by value, so a run on {@code (WORLD=w1,
 * ACCOUNT=alice)} leaves {@code (WORLD=w1, ACCOUNT=bob)} free and a capacity of two admits two. Kept in each run's
 * entry of the {@link RunRegistry}, so a run's locks go with it when its process ends, a crash included; taken under the
 * registry's lock, the same for every process of this user.
 */
public final class LockRegistry {

    /** What a take answers. */
    public sealed interface Outcome permits Taken, Busy {
    }

    /** Every lock asked for is the run's now. */
    public record Taken() implements Outcome {
    }

    /**
     * A lock is full: as many live runs hold it as it allows.
     *
     * @param holder one of them; empty when the asking run's own locks fill it
     */
    public record Busy(TakenLock lock, Optional<LiveRun> holder) implements Outcome {

        /** In words, naming the lock and a run that holds it. */
        public String words() {
            return holder.map(run -> lock.words() + " is held by a run of " + run.bot() + " (" + run.runId() + ")")
                    .orElseGet(() -> lock.words() + " is asked for more often than it may be held");
        }
    }

    private final RunRegistry registry;

    public LockRegistry(RunRegistry registry) {
        this.registry = registry;
    }

    /** Over this PC's registry. */
    public static LockRegistry ofThisPc() {
        return new LockRegistry(RunRegistry.ofThisPc());
    }

    /** Takes {@code locks} for the live run {@code runId}, all or none: {@link RunRegistry.Locked#take}. */
    public Outcome take(String runId, List<TakenLock> locks) {
        return registry.locked(locked -> locked.take(runId, locks));
    }

    /** Frees {@code lock} of {@code runId}, if it holds it. */
    public void release(String runId, TakenLock lock) {
        registry.locked(locked -> {
            locked.free(runId, lock);
            return null;
        });
    }

    /**
     * The first of {@code wanted} that has no room among {@code live}, skipping the runs {@code skip} names (the
     * asking run, and those that lend it theirs); {@code wanted} itself counts each scope once.
     */
    public static Optional<Busy> busy(List<LiveRun> live, List<TakenLock> wanted, Set<String> skip) {
        List<TakenLock> asked = new ArrayList<>();
        for (TakenLock lock : wanted) {
            if (asked.stream().noneMatch(lock::sameScope)) asked.add(lock);
        }
        for (TakenLock lock : asked) {
            List<LiveRun> holders = holders(live, lock, skip);
            if (holders.size() >= capacity(live, lock)) {
                return Optional.of(new Busy(lock, holders.stream().findFirst()));
            }
        }
        return Optional.empty();
    }

    /** The live runs not in {@code skip} that hold a lock of {@code lock}'s scope. */
    public static List<LiveRun> holders(List<LiveRun> live, TakenLock lock, Set<String> skip) {
        return live.stream().filter(run -> !skip.contains(run.runId()))
                .filter(run -> run.locks().stream().anyMatch(lock::sameScope)).toList();
    }

    /** How many live runs may hold {@code lock}'s scope: the least its holders and {@code lock} itself allow. */
    public static int capacity(List<LiveRun> live, TakenLock lock) {
        return live.stream().flatMap(run -> run.locks().stream()).filter(lock::sameScope)
                .mapToInt(TakenLock::capacity).reduce(lock.capacity(), Math::min);
    }
}
