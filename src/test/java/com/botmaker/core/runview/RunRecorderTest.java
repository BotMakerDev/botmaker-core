// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.runview;

import com.botmaker.core.event.CoreEvent.Recording;
import com.botmaker.plugin.api.run.ViewTarget;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** A run recorded as a video: its switch, for one run, and the file it leaves. */
class RunRecorderTest {

    @TempDir
    Path dir;

    /** What the run shows; null while it shows nothing. An odd size, which H.264 does not take as it is. */
    private volatile BufferedImage screen = new BufferedImage(65, 99, BufferedImage.TYPE_INT_RGB);
    private final List<Recording> told = new CopyOnWriteArrayList<>();
    private RunRecorder recorder;

    @BeforeEach
    void setUp() {
        assumeTrue(VideoFile.ffmpeg().isPresent(), "no ffmpeg on this PC");
        TargetCapture fake = new TargetCapture(null) {
            @Override
            public Resolved resolve(RunRoute route) {
                BufferedImage now = screen;
                return now == null ? null : new Resolved(route, new Capture(now, 0, 0, now.getWidth(), now.getHeight()));
            }
        };
        recorder = new RunRecorder(new RunCapture(fake, 50), () -> new RunRoutes(() -> null,
                () -> new RunViews.Shown(Optional.of(ViewTarget.window("w", "a")), Optional.empty()), serial -> null),
                dir.resolve("Farm"), told::add);
    }

    @AfterEach
    void tearDown() {
        if (recorder != null) recorder.close();
    }

    @Test
    void theSwitchRecordsOneRunFromItsStartToItsEnd() throws Exception {
        assertEquals(Optional.empty(), recorder.record(true));
        assertEquals(Recording.State.ARMED, told.getLast().state());
        recorder.started();
        assertEquals(Recording.State.GOING, told.getLast().state());
        Thread.sleep(700);
        recorder.ended();
        waitFor(() -> told.getLast().state() == Recording.State.OFF);
        assertEquals("", told.getLast().why());
        Path video = Path.of(told.getLast().file());
        assertEquals(dir.resolve("Farm"), video.getParent());
        assertTrue(Files.size(video) > 0);

        recorder.started();
        recorder.ended();
        assertEquals(1, videos(), "the switch is for one run");
        assertEquals(video.toString(), recorder.last().file());
    }

    @Test
    void theSwitchRecordsARunThatGoesAndStopsBeforeItsEnd() throws Exception {
        recorder.started();
        recorder.record(true);
        assertEquals(Recording.State.GOING, told.getLast().state());
        Thread.sleep(300);
        // A rotation: fitted into the video's size.
        screen = new BufferedImage(99, 65, BufferedImage.TYPE_INT_RGB);
        Thread.sleep(300);
        recorder.record(false);
        waitFor(() -> !told.getLast().file().isEmpty());
        assertEquals(1, videos());
    }

    @Test
    void aRunThatShowsNothingLeavesNoFileAndSaysWhy() throws Exception {
        screen = null;
        recorder.record(true);
        recorder.started();
        Thread.sleep(200);
        recorder.ended();
        waitFor(() -> told.getLast().state() == Recording.State.OFF);
        assertTrue(told.getLast().why().startsWith("Nothing was recorded: "), told.getLast().why());
        assertEquals(0, videos());
    }

    @Test
    void turnedOffBeforeTheRunNothingIsRecorded() throws Exception {
        recorder.record(true);
        recorder.record(false);
        assertEquals(Recording.State.OFF, told.getLast().state());
        recorder.started();
        recorder.ended();
        assertEquals(0, videos());
    }

    @Test
    void aRunThatNeverStartedTurnsTheSwitchOff() throws Exception {
        recorder.record(true);
        // A build that failed: the run ends with no start.
        recorder.ended();
        assertEquals(Recording.State.OFF, told.getLast().state());
        recorder.started();
        recorder.ended();
        assertEquals(0, videos());
    }

    @Test
    void twoVideosInOneSecondAreBothKept() throws Exception {
        recorder.started();
        recorder.record(true);
        Thread.sleep(200);
        recorder.record(false);
        recorder.record(true);
        Thread.sleep(200);
        recorder.ended();
        waitFor(() -> told.stream().filter(said -> !said.file().isEmpty()).count() == 2);
        assertEquals(2, videos());
        assertTrue(told.stream().allMatch(said -> said.why().isEmpty()), told.toString());
    }

    private long videos() throws IOException {
        if (!Files.isDirectory(dir.resolve("Farm"))) return 0;
        try (Stream<Path> files = Files.list(dir.resolve("Farm"))) {
            return files.count();
        }
    }

    private static void waitFor(BooleanSupplier done) throws InterruptedException {
        long end = System.nanoTime() + 20_000_000_000L;
        while (!done.getAsBoolean() && System.nanoTime() < end) Thread.sleep(20);
        assertTrue(done.getAsBoolean(), "timed out");
    }
}
