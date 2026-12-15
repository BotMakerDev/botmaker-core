// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.runview;

import com.botmaker.plugin.api.run.RunWatcher;

import javax.imageio.ImageIO;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Supplier;

/**
 * The host's pictures of live runs for whoever watches one (2026-12-15, plan {@code 2026-12-15-explore-live-runs.md}):
 * one grab thread per watched run, named {@code run-capture-<runId>}, at most {@code fps} frames a second, each frame
 * of what the run's views show ({@link RunRoutes}, {@link TargetCapture}), handed only to that run's watchers. The
 * thread starts with a run's first watcher and stops with its last, so a run nobody watches costs nothing.
 *
 * <p>Nothing crosses from one run to another: a grab holds its own routes and watchers, and a frame is grabbed and
 * handed out on the run's own thread.
 */
public final class RunCapture {

    /** The frame rate a plugin window is given. */
    public static final int FPS = 12;

    private final TargetCapture capture;
    private final long periodMillis;
    private final Map<String, Grab> grabs = new HashMap<>();

    /** Grabs with {@code capture}, at most {@code fps} frames a second per run. */
    public RunCapture(TargetCapture capture, int fps) {
        this.capture = Objects.requireNonNull(capture, "capture");
        this.periodMillis = 1000L / Math.max(1, fps);
    }

    /** The production wiring: no background session, {@link #FPS}. */
    public static RunCapture of() {
        return new RunCapture(new TargetCapture(() -> 0L), FPS);
    }

    /**
     * Hands {@code watcher} the pictures of run {@code runId} until the returned handle closes or {@link #ended} is
     * told. {@code routes} is asked only when the run has no watcher yet: the run's routes, which the grab closes when
     * it stops.
     */
    public synchronized AutoCloseable watch(String runId, Supplier<RunRoutes> routes, RunWatcher watcher) {
        Objects.requireNonNull(runId, "runId");
        Objects.requireNonNull(watcher, "watcher");
        Grab grab = grabs.computeIfAbsent(runId, id -> new Grab(id, routes.get()));
        grab.watchers.add(watcher);
        String reason = grab.told;
        if (reason != null) deliver(() -> watcher.unavailable(reason));
        grab.startOnce();
        return () -> unwatch(runId, grab, watcher);
    }

    /** Run {@code runId} ended: each of its watchers is told, and its grab stops. */
    public void ended(String runId) {
        Grab grab;
        synchronized (this) {
            grab = grabs.remove(runId);
        }
        if (grab == null) return;
        grab.stop();
        grab.watchers.forEach(watcher -> deliver(watcher::ended));
        grab.watchers.clear();
    }

    /**
     * The one thread a watched run's views are asked on ({@link RunViews}' {@code asks}), never a grab thread: a view
     * reads the project's values.
     */
    public Executor asks() {
        return asks;
    }

    private final ExecutorService asks = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().daemon().name("run-capture-views").factory());

    /** The host goes: every grab stops, its watchers told the run ended, and the views' thread ends. */
    public void close() {
        List<String> ids;
        synchronized (this) {
            ids = List.copyOf(grabs.keySet());
        }
        ids.forEach(this::ended);
        asks.shutdownNow();
    }

    /** Whether a grab of {@code runId} goes now. */
    synchronized boolean grabbing(String runId) {
        return grabs.containsKey(runId);
    }

    private synchronized void unwatch(String runId, Grab grab, RunWatcher watcher) {
        grab.watchers.remove(watcher);
        if (grab.watchers.isEmpty() && grabs.remove(runId, grab)) grab.stop();
    }

    /** Tells one watcher, total: a watcher that throws stops neither the grab nor the next watcher. */
    private static void deliver(Runnable delivery) {
        try {
            delivery.run();
        } catch (RuntimeException | Error e) {
            System.err.println("Warning: a run watcher threw: " + e);
        }
    }

    /** One run's grab: its routes, its watchers, its thread. */
    private final class Grab implements Runnable {

        final String runId;
        final RunRoutes routes;
        final List<RunWatcher> watchers = new CopyOnWriteArrayList<>();
        private Thread thread;
        private volatile boolean stopped;
        /** The last reason told, so a missing picture is said once, not every tick; a watcher joining hears it. */
        volatile String told;

        Grab(String runId, RunRoutes routes) {
            this.runId = runId;
            this.routes = routes;
        }

        synchronized void startOnce() {
            if (thread != null || stopped) return;
            thread = Thread.ofPlatform().daemon().name("run-capture-" + runId).start(this);
        }

        void stop() {
            stopped = true;
            Thread running;
            synchronized (this) {
                running = thread;
            }
            if (running != null) running.interrupt();
        }

        @Override
        public void run() {
            try {
                while (!stopped) {
                    long start = System.nanoTime();
                    tick();
                    long left = periodMillis - (System.nanoTime() - start) / 1_000_000;
                    if (left > 0) Thread.sleep(left);
                }
            } catch (InterruptedException ended) {
                // Stopped: its last watcher left or the run ended.
            } catch (RuntimeException | Error e) {
                System.err.println("Warning: the capture of run " + runId + " stopped: " + e);
            } finally {
                routes.close();
            }
        }

        private void tick() {
            RunRoute route = routes.current();
            if (route instanceof RunRoute.Missing(String reason)) {
                unavailable(reason);
                return;
            }
            TargetCapture.Resolved resolved = capture.resolve(route);
            BufferedImage image = resolved == null ? null : image(resolved);
            if (image == null) {
                unavailable(route instanceof RunRoute.Screen(var shown) ? TargetCapture.whyNothing(shown)
                        : "The run's screen could not be captured just now.");
                return;
            }
            told = null;
            List<RunWatcher> now = List.copyOf(watchers);
            for (int i = 0; i < now.size() && !stopped; i++) {
                RunWatcher watcher = now.get(i);
                // The image is each watcher's own: copies are taken before the last watcher is handed the grab.
                BufferedImage own = i == now.size() - 1 ? image : copy(image);
                deliver(() -> watcher.frame(own));
            }
        }

        private void unavailable(String reason) {
            if (reason.equals(told)) return;
            told = reason;
            watchers.forEach(watcher -> deliver(() -> watcher.unavailable(reason)));
        }
    }

    /** The resolved frame as pixels: the grab's own, else its JPEG decoded; null when neither reads. */
    private static BufferedImage image(TargetCapture.Resolved resolved) {
        if (resolved.cap() != null && resolved.cap().img() != null) return resolved.cap().img();
        if (resolved.jpeg() == null) return null;
        try {
            return ImageIO.read(new ByteArrayInputStream(resolved.jpeg()));
        } catch (IOException e) {
            return null;
        }
    }

    private static BufferedImage copy(BufferedImage image) {
        BufferedImage copy = new BufferedImage(image.getWidth(), image.getHeight(),
                image.getType() == BufferedImage.TYPE_CUSTOM ? BufferedImage.TYPE_INT_ARGB : image.getType());
        Graphics2D pen = copy.createGraphics();
        pen.drawImage(image, 0, 0, null);
        pen.dispose();
        return copy;
    }
}
