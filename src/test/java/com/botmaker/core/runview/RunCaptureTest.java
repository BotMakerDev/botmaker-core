// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.runview;

import com.botmaker.plugin.api.run.RunWatcher;
import com.botmaker.plugin.api.run.ViewTarget;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** One grab per watched run, shared by its watchers, stopped with the last of them, never crossing runs. */
class RunCaptureTest {

    /** The window each run shows, by run id: a run's window title is its id, so a frame says whose it is. */
    private final Map<String, Integer> grabs = new ConcurrentHashMap<>();
    private final TargetCapture fake = new TargetCapture(null) {
        @Override
        public Resolved resolve(RunRoute route) {
            String title = ((ViewTarget.Window) ((RunRoute.Screen) route).shown()).title();
            grabs.merge(title, 1, Integer::sum);
            BufferedImage image = new BufferedImage(4, 4, BufferedImage.TYPE_INT_RGB);
            image.setRGB(0, 0, title.hashCode() & 0xFFFFFF);
            return new Resolved(route, new Capture(image, 0, 0, 4, 4));
        }
    };
    private final RunCapture capture = new RunCapture(fake, 50);
    private final List<AutoCloseable> open = new ArrayList<>();

    @AfterEach
    void close() throws Exception {
        for (AutoCloseable handle : open) handle.close();
    }

    @Test
    void twoWatchersOneGrab() throws Exception {
        Heard first = new Heard();
        Heard second = new Heard();
        AtomicInteger routesAsked = new AtomicInteger();
        Supplier<RunRoutes> routes = () -> {
            routesAsked.incrementAndGet();
            return showing(ViewTarget.window("w", "a"));
        };
        open.add(capture.watch("a", routes, first));
        open.add(capture.watch("a", routes, second));
        waitFor(() -> first.frames.size() >= 3 && second.frames.size() >= 3);
        assertEquals(1, routesAsked.get());
        assertEquals(1, threads("a"));
    }

    @Test
    void lastCloseStopsGrabbing() throws Exception {
        Heard first = new Heard();
        Heard second = new Heard();
        AutoCloseable one = capture.watch("a", () -> showing(ViewTarget.window("w", "a")), first);
        AutoCloseable two = capture.watch("a", () -> showing(ViewTarget.window("w", "a")), second);
        waitFor(() -> second.frames.size() >= 2);
        one.close();
        assertTrue(capture.grabbing("a"));
        two.close();
        assertFalse(capture.grabbing("a"));
        waitFor(() -> threads("a") == 0);
        int seen = second.frames.size();
        Thread.sleep(150);
        assertEquals(seen, second.frames.size());
    }

    @Test
    void framesNeverCrossRuns() throws Exception {
        Heard onA = new Heard();
        Heard onB = new Heard();
        open.add(capture.watch("a", () -> showing(ViewTarget.window("w", "a")), onA));
        open.add(capture.watch("b", () -> showing(ViewTarget.window("w", "b")), onB));
        waitFor(() -> onA.frames.size() >= 3 && onB.frames.size() >= 3);
        assertTrue(onA.frames.stream().allMatch(image -> image.getRGB(0, 0) == mark("a")));
        assertTrue(onB.frames.stream().allMatch(image -> image.getRGB(0, 0) == mark("b")));
    }

    @Test
    void noTargetGivesReasonNoFrames() throws Exception {
        Heard heard = new Heard();
        open.add(capture.watch("a", () -> new RunRoutes(() -> null,
                () -> new RunViews.Shown(Optional.empty(), Optional.of("No game window yet.")), serial -> null),
                heard));
        waitFor(() -> !heard.unavailable.isEmpty());
        Thread.sleep(150);
        assertEquals(List.of("No game window yet."), heard.unavailable);
        assertTrue(heard.frames.isEmpty());
    }

    @Test
    void lateWatcherHearsTheReason() throws Exception {
        Supplier<RunRoutes> none = () -> new RunRoutes(() -> null,
                () -> new RunViews.Shown(Optional.empty(), Optional.of("No game window yet.")), serial -> null);
        Heard first = new Heard();
        open.add(capture.watch("a", none, first));
        waitFor(() -> !first.unavailable.isEmpty());
        Heard late = new Heard();
        open.add(capture.watch("a", none, late));
        assertEquals(List.of("No game window yet."), late.unavailable);
    }

    @Test
    void closeEndsEveryWatch() throws Exception {
        Heard heard = new Heard();
        open.add(capture.watch("a", () -> showing(ViewTarget.window("w", "a")), heard));
        capture.close();
        assertEquals(1, heard.ended.get());
        waitFor(() -> threads("a") == 0);
    }

    @Test
    void endedRunTellsEnded() throws Exception {
        Heard heard = new Heard();
        open.add(capture.watch("a", () -> showing(ViewTarget.window("w", "a")), heard));
        waitFor(() -> !heard.frames.isEmpty());
        capture.ended("a");
        assertEquals(1, heard.ended.get());
        assertFalse(capture.grabbing("a"));
        waitFor(() -> threads("a") == 0);
    }

    private static int mark(String title) {
        return 0xFF000000 | (title.hashCode() & 0xFFFFFF);
    }

    private static RunRoutes showing(ViewTarget target) {
        return new RunRoutes(() -> null, () -> new RunViews.Shown(Optional.of(target), Optional.empty()),
                serial -> null);
    }

    private static long threads(String runId) {
        return Thread.getAllStackTraces().keySet().stream()
                .filter(thread -> thread.getName().equals("run-capture-" + runId) && thread.isAlive()).count();
    }

    private static void waitFor(BooleanSupplier done) throws InterruptedException {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!done.getAsBoolean()) {
            if (System.nanoTime() > until) throw new AssertionError("timed out");
            Thread.sleep(10);
        }
    }

    /** What one watcher heard. */
    private static final class Heard implements RunWatcher {
        final List<BufferedImage> frames = new CopyOnWriteArrayList<>();
        final List<String> unavailable = new CopyOnWriteArrayList<>();
        final AtomicInteger ended = new AtomicInteger();

        @Override
        public void frame(BufferedImage image) {
            frames.add(image);
        }

        @Override
        public void unavailable(String reason) {
            unavailable.add(reason);
        }

        @Override
        public void ended() {
            ended.incrementAndGet();
        }
    }
}
