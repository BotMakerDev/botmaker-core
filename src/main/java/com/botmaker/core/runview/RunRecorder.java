// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.runview;

import com.botmaker.core.event.CoreEvent;
import com.botmaker.plugin.api.run.RunWatcher;

import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Records an open project's run as a video of what its views show (spec {@code 2026-12-15-record-a-run-design.md}),
 * boxed, each picture painted by the run's views with what the run found and did, or plain. Its switch is for one run: on before it, the run is recorded from its
 * start; on during it, from there; off again once the video is saved. The video stays on this PC.
 *
 * <p>The pictures are {@link RunCapture}'s and come unevenly, so a thread of the recording's own writes the newest one
 * {@link VideoFile#FPS} times a second: a video lasts as long as what it shows. While no picture comes, the last stands.
 */
public final class RunRecorder {

    /** How long a closing project waits for its video to be whole. */
    private static final Duration CLOSE_WAIT = Duration.ofSeconds(20);

    private static final DateTimeFormatter NAME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH-mm-ss");

    /** Draws over one picture of the run what it found and did lately: the run's views ({@link RunViews#paint}). */
    @FunctionalInterface
    public interface Painter {
        /** Draws with {@code on} on a picture {@code width}×{@code height} pixels. */
        void paint(Graphics2D on, int width, int height);
    }

    private final RunCapture capture;
    private final Supplier<RunRoutes> routes;
    private final Painter painter;
    private final Path folder;
    private final Consumer<CoreEvent.Recording> told;

    private boolean going;
    private boolean armed;
    /** What the next video shows. */
    private CoreEvent.Recording.Look look = CoreEvent.Recording.Look.BOXED;
    private Tape tape;
    /** The last video's file, which a tape may still be finishing. */
    private Path lastFile;
    private CoreEvent.Recording last = new CoreEvent.Recording(CoreEvent.Recording.State.OFF, "", "");

    /**
     * Records with {@code capture}, over the run's {@code routes} asked once for each video, each picture of a boxed
     * video painted by {@code painter}, into {@code folder}; {@code told} hears each change of the switch.
     */
    public RunRecorder(RunCapture capture, Supplier<RunRoutes> routes, Painter painter, Path folder,
                       Consumer<CoreEvent.Recording> told) {
        this.capture = Objects.requireNonNull(capture, "capture");
        this.routes = Objects.requireNonNull(routes, "routes");
        this.painter = Objects.requireNonNull(painter, "painter");
        this.folder = Objects.requireNonNull(folder, "folder");
        this.told = Objects.requireNonNull(told, "told");
    }

    /**
     * Turns the switch, the video to come showing what {@code look} says (a video already going keeps its own);
     * refused, saying why, when nothing here can write a video.
     */
    public synchronized Optional<String> record(boolean on, CoreEvent.Recording.Look look) {
        if (on && unavailable().isPresent()) return unavailable();
        if (on && look != null) this.look = look;
        if (on && tape == null) {
            armed = true;
            if (going) {
                start();
                if (tape == null) return Optional.of(last.why());
            }
        } else if (!on) {
            armed = false;
            if (tape != null) {
                stop();
                return Optional.empty();
            }
        }
        tell("", "");
        return Optional.empty();
    }

    /** The run started: it is recorded when the switch is on. */
    public synchronized void started() {
        going = true;
        if (!armed || tape != null) return;
        start();
        tell("", "");
    }

    /** The run ended, and its video with it; a switch turned on for a run that never started goes off too. */
    public synchronized void ended() {
        going = false;
        if (tape == null && armed) {
            armed = false;
            tell("", "");
        }
        stop();
    }

    /** Why nothing here can record a run; empty when it can. */
    public static Optional<String> unavailable() {
        return VideoFile.ffmpeg().isPresent() ? Optional.empty()
                : Optional.of("Recording a run needs ffmpeg: install it, then start BotMaker again.");
    }

    /** The project closes: what is recorded is saved first. */
    public void close() {
        Tape saving;
        synchronized (this) {
            saving = tape;
            armed = false;
            ended();
        }
        try {
            if (saving != null) saving.thread.join(CLOSE_WAIT);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        capture.close();
    }

    /** The switch as last told, with the last video saved. */
    public synchronized CoreEvent.Recording last() {
        return last;
    }

    private void start() {
        armed = false;
        Tape starting = new Tape(nextFile(), look == CoreEvent.Recording.Look.BOXED);
        try {
            starting.start();
            tape = starting;
        } catch (RuntimeException e) {
            tell("", "The run was not recorded: " + e.getMessage());
        }
    }

    /**
     * A file no video has: named by the time, to the second, and numbered after one of the same second, which a tape
     * still finishing may not have created yet.
     */
    private Path nextFile() {
        String name = NAME.format(LocalDateTime.now());
        Path file = folder.resolve(name + ".mp4");
        for (int n = 2; Files.exists(file) || file.equals(lastFile); n++) file = folder.resolve(name + " (" + n + ").mp4");
        lastFile = file;
        return file;
    }

    private void stop() {
        if (tape == null) return;
        tape.stop();
        tape = null;
    }

    private void tell(String file, String why) {
        CoreEvent.Recording.State state = tape != null ? CoreEvent.Recording.State.GOING
                : armed ? CoreEvent.Recording.State.ARMED : CoreEvent.Recording.State.OFF;
        last = new CoreEvent.Recording(state, file.isEmpty() && why.isEmpty() ? last.file() : file, why);
        // A change of the switch names no file: only a video just saved does.
        told.accept(new CoreEvent.Recording(state, file, why));
    }

    /** {@code ended} is done: its video is at {@code file}, or {@code why} there is none. */
    private synchronized void done(Tape ended, String file, String why) {
        // Its encoder failed while the run goes: the switch goes off with it.
        if (tape == ended) tape = null;
        tell(file, why);
    }

    /** One video: the watch of the run, the newest picture, and the thread that writes it. */
    private final class Tape implements RunWatcher, Runnable {

        private final Path file;
        private final boolean boxed;
        private final Thread thread;
        private volatile BufferedImage newest;
        private volatile String noPicture = "";
        private volatile boolean stopped;
        private AutoCloseable watch = () -> { };

        /** Whether a paint failed in this tape already, so the warning is written once. */
        private boolean paintFailed;

        Tape(Path file, boolean boxed) {
            this.file = file;
            this.boxed = boxed;
            this.thread = Thread.ofPlatform().daemon().name("run-recording").unstarted(this);
        }

        void start() {
            watch = capture.watch(file.toString(), routes, this);
            thread.start();
        }

        void stop() {
            stopped = true;
        }

        @Override
        public void frame(BufferedImage image) {
            newest = image;
        }

        @Override
        public void unavailable(String reason) {
            noPicture = reason;
        }

        @Override
        public void run() {
            String saved = "";
            String why = "";
            try {
                saved = write();
                if (saved.isEmpty()) {
                    why = "Nothing was recorded: " + (noPicture.isEmpty() ? "the run showed no picture." : noPicture);
                }
            } catch (IOException | RuntimeException | Error e) {
                // An Error too (a view's paint out of memory): the switch must still turn off and say why.
                why = "The run was not recorded: " + e;
                deletePart();
            } catch (InterruptedException e) {
                why = "The run was not recorded: it was interrupted.";
            }
            try {
                watch.close();
            } catch (Exception e) {
                System.err.println("Warning: a recording's watch did not close: " + e);
            }
            done(this, saved, why);
        }

        /** Writes until stopped; the file, or empty when no picture ever came. */
        private String write() throws IOException, InterruptedException {
            while (newest == null) {
                if (stopped) return "";
                Thread.sleep(50);
            }
            BufferedImage shown = newest;
            try (VideoFile video = VideoFile.start(file, shown)) {
                byte[] pixels = video.pixels(painted(shown));
                long start = System.nanoTime();
                long written = 0;
                while (!stopped) {
                    // As many as the clock is ahead: a slow encoder repeats a picture, and the video keeps the time.
                    long due = (System.nanoTime() - start) * VideoFile.FPS / 1_000_000_000L + 1;
                    BufferedImage now = newest;
                    // A boxed picture is painted again when due, its marks fading while the picture stands.
                    if (now != shown || boxed && written < due) {
                        shown = now;
                        pixels = video.pixels(painted(shown));
                    }
                    for (; written < due && !stopped; written++) video.write(pixels);
                    Thread.sleep(1000 / VideoFile.FPS / 2);
                }
                if (written == 0) video.write(pixels);
            }
            return file.toString();
        }

        /** {@code picture} as the video shows it: a copy the run's views painted on when boxed, else itself. */
        private BufferedImage painted(BufferedImage picture) {
            if (!boxed) return picture;
            BufferedImage copy = new BufferedImage(picture.getWidth(), picture.getHeight(), BufferedImage.TYPE_INT_RGB);
            Graphics2D g = copy.createGraphics();
            try {
                g.drawImage(picture, 0, 0, null);
                painter.paint(g, copy.getWidth(), copy.getHeight());
            } catch (RuntimeException e) {
                // A view that fails to paint leaves the picture as captured: the video goes on, said once.
                if (!paintFailed) System.err.println("Warning: a recorded picture was not painted: " + e);
                paintFailed = true;
            } finally {
                g.dispose();
            }
            return copy;
        }

        private void deletePart() {
            try {
                Files.deleteIfExists(file);
            } catch (IOException e) {
                System.err.println("Warning: a broken recording stays at " + file + ": " + e);
            }
        }
    }
}
