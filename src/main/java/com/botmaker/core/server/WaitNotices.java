// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.server;

import com.botmaker.core.event.CoreEvent;
import com.botmaker.core.run.claims.RunRegistry.LiveRun;
import com.botmaker.core.run.claims.StoredStatus;
import com.botmaker.shared.platform.DesktopNotice;

import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * One desktop notice per run that waits on its user (spec {@code 2026-11-29-run-waits-on-you-design.md}): its first
 * waiting status's words, its first picture the icon, closed once no status of the run waits or the run ends. What it
 * shows is every live run's statuses in the registry, read every {@link #POLL} (a run of several, or a side run, keeps
 * its own there), overlaid by what this core's own run told it ({@link #told}), which also holds a run the registry
 * could not hold.
 */
final class WaitNotices implements AutoCloseable {

    /** How often the registry is read again. */
    static final Duration POLL = Duration.ofSeconds(2);
    /** The notice key of a run told with no registry id. */
    static final String THIS_RUN = "this-run";

    /** Where a notice goes: the desktop, or a test's record. */
    interface Desk {
        void show(String key, String words, Path icon);

        void close(String key);

        static Desk of(DesktopNotice notice) {
            return new Desk() {
                @Override
                public void show(String key, String words, Path icon) {
                    notice.show(key, words, icon);
                }

                @Override
                public void close(String key) {
                    notice.close(key);
                }
            };
        }
    }

    private final Desk desk;
    private final Supplier<List<LiveRun>> live;
    private final Path folder;
    // Guarded by this.
    private final Map<String, Map<String, StoredStatus>> told = new HashMap<>();
    private final Map<String, String> shown = new HashMap<>();
    private ScheduledExecutorService poll;

    /**
     * @param live   the registry's live runs, read on each refresh
     * @param folder the registry's folder, where a status's pictures are
     */
    WaitNotices(Desk desk, Supplier<List<LiveRun>> live, Path folder) {
        this.desk = desk;
        this.live = live;
        this.folder = folder;
    }

    /** Reads the registry every {@link #POLL} from now on, on a thread of its own; once. */
    synchronized WaitNotices polling() {
        if (poll == null) {
            poll = Executors.newSingleThreadScheduledExecutor(task -> {
                Thread thread = new Thread(task, "botmaker-wait-notices");
                thread.setDaemon(true);
                return thread;
            });
            poll.scheduleWithFixedDelay(this::refresh, POLL.toMillis(), POLL.toMillis(), TimeUnit.MILLISECONDS);
        }
        return this;
    }

    /** What this core's own run told: kept until it says none or the run ends. */
    synchronized void told(CoreEvent.RunStatus status) {
        String run = key(status.runId());
        if (status.isNone()) {
            Map<String, StoredStatus> of = told.get(run);
            if (of != null) {
                of.remove(status.plugin());
                if (of.isEmpty()) told.remove(run);
            }
        } else {
            told.computeIfAbsent(run, k -> new LinkedHashMap<>()).put(status.plugin(), status.status());
        }
        refresh();
    }

    /** Forgets what run {@code runId} told and closes its notice unless the registry says it still waits. */
    synchronized void ended(String runId) {
        told.remove(key(runId));
        refresh();
    }

    /** Shows each run that waits, changed words only, and closes each that waits no more. */
    synchronized void refresh() {
        Map<String, Map<String, StoredStatus>> statuses = new LinkedHashMap<>();
        try {
            for (LiveRun run : live.get()) statuses.put(run.runId(), new LinkedHashMap<>(run.statuses()));
        } catch (UncheckedIOException | IllegalStateException e) {
            // The registry unread this time: what the core's own run told still shows.
        }
        told.forEach((run, of) -> statuses.computeIfAbsent(run, k -> new LinkedHashMap<>()).putAll(of));
        Set<String> waiting = new HashSet<>();
        statuses.forEach((run, of) -> firstWaiting(of).ifPresent(status -> {
            waiting.add(run);
            String words = status.words();
            if (words.equals(shown.get(run))) return;
            shown.put(run, words);
            Path icon = status.pictures().isEmpty() ? null : status.pictures().getFirst().in(folder).orElse(null);
            desk.show(run, words, icon);
        }));
        for (String run : Set.copyOf(shown.keySet())) {
            if (waiting.contains(run)) continue;
            shown.remove(run);
            desk.close(run);
        }
    }

    /** Stops reading and closes every notice it shows. */
    @Override
    public synchronized void close() {
        if (poll != null) poll.shutdownNow();
        told.clear();
        for (String run : shown.keySet()) desk.close(run);
        shown.clear();
    }

    private static Optional<StoredStatus> firstWaiting(Map<String, StoredStatus> statuses) {
        return statuses.values().stream().filter(StoredStatus::waits).findFirst();
    }

    private static String key(String runId) {
        return runId == null || runId.isEmpty() ? THIS_RUN : runId;
    }
}
