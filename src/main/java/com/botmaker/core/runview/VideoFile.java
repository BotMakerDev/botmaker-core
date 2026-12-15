// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.runview;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferByte;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Stream;

/**
 * An MP4 being written, one picture at a time at {@link #FPS} a second, through an {@code ffmpeg} on the {@code PATH}
 * (spec {@code 2026-12-15-record-a-run-design.md}). Its size is the first picture's, made even as H.264 wants it; a
 * later picture of another size is fitted inside, the rest black. Used by one thread.
 */
final class VideoFile implements AutoCloseable {

    /** The pictures a second of every video. */
    static final int FPS = 12;

    /** How long {@code ffmpeg} is given to finish the file once the last picture is in. */
    private static final long FINISH_SECONDS = 60;

    private final Path file;
    private final Process ffmpeg;
    private final OutputStream pictures;
    private final CompletableFuture<String> said;
    private final int width;
    private final int height;

    private VideoFile(Path file, Process ffmpeg, int width, int height) {
        this.file = file;
        this.ffmpeg = ffmpeg;
        this.pictures = ffmpeg.getOutputStream();
        this.width = width;
        this.height = height;
        // Read all along: a full pipe would stop the encoder.
        this.said = new CompletableFuture<>();
        Thread.ofVirtual().name("video-ffmpeg-says").start(() -> {
            try (var errors = ffmpeg.getInputStream()) {
                said.complete(new String(errors.readAllBytes(), StandardCharsets.UTF_8).strip());
            } catch (IOException gone) {
                said.complete("");
            }
        });
    }

    /** The first {@code ffmpeg} on the {@code PATH}. */
    static Optional<Path> ffmpeg() {
        String path = System.getenv("PATH");
        if (path == null) return Optional.empty();
        return Stream.of(path.split(File.pathSeparator)).filter(dir -> !dir.isBlank())
                .flatMap(dir -> Stream.of(Path.of(dir, "ffmpeg"), Path.of(dir, "ffmpeg.exe")))
                .filter(binary -> Files.isRegularFile(binary) && Files.isExecutable(binary)).findFirst();
    }

    /** Starts {@code file}, its folder made, sized as {@code first}, which is not written yet. */
    static VideoFile start(Path file, BufferedImage first) throws IOException {
        Path binary = ffmpeg().orElseThrow(() -> new IOException("ffmpeg is not installed"));
        int width = Math.max(2, first.getWidth() & ~1);
        int height = Math.max(2, first.getHeight() & ~1);
        Files.createDirectories(file.getParent());
        // No encoder named, nor its options: an ffmpeg without libx264 picks the H.264 encoder it has.
        Process process = new ProcessBuilder(List.of(binary.toString(), "-hide_banner", "-loglevel", "error", "-n",
                "-f", "rawvideo", "-pix_fmt", "bgr24", "-s", width + "x" + height, "-r", String.valueOf(FPS),
                "-i", "pipe:0", "-pix_fmt", "yuv420p", "-movflags", "+faststart", file.toString()))
                .redirectErrorStream(true).start();
        return new VideoFile(file, process, width, height);
    }

    Path file() {
        return file;
    }

    /** {@code image} as this video's pixels, for {@link #write}: made once, written as often as it is shown. */
    byte[] pixels(BufferedImage image) {
        BufferedImage picture = new BufferedImage(width, height, BufferedImage.TYPE_3BYTE_BGR);
        Graphics2D pen = picture.createGraphics();
        // One column or row less, for an odd size, is cut rather than scaled.
        double scale = image.getWidth() - width <= 1 && image.getWidth() >= width
                && image.getHeight() - height <= 1 && image.getHeight() >= height ? 1
                : Math.min((double) width / image.getWidth(), (double) height / image.getHeight());
        int w = (int) Math.round(image.getWidth() * scale);
        int h = (int) Math.round(image.getHeight() * scale);
        pen.setColor(Color.BLACK);
        pen.fillRect(0, 0, width, height);
        pen.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        pen.drawImage(image, scale == 1 ? 0 : (width - w) / 2, scale == 1 ? 0 : (height - h) / 2, w, h, null);
        pen.dispose();
        return ((DataBufferByte) picture.getRaster().getDataBuffer()).getData();
    }

    /** The next picture, {@link #pixels}' of it. */
    void write(byte[] pixels) throws IOException {
        pictures.write(pixels);
    }

    /** Ends the file and waits until it is whole; thrown with what {@code ffmpeg} said when it is not. */
    @Override
    public void close() throws IOException {
        try {
            pictures.close();
        } catch (IOException gone) {
            // ffmpeg went first: its exit says why, below.
        }
        try {
            if (!ffmpeg.waitFor(FINISH_SECONDS, TimeUnit.SECONDS)) {
                ffmpeg.destroyForcibly();
                throw new IOException("ffmpeg did not finish the file");
            }
            if (ffmpeg.exitValue() == 0) return;
            String why = said.get(1, TimeUnit.SECONDS);
            throw new IOException(why.isBlank() ? "ffmpeg ended with " + ffmpeg.exitValue()
                    : why.lines().reduce((before, last) -> last).orElse(why));
        } catch (InterruptedException e) {
            ffmpeg.destroyForcibly();
            Thread.currentThread().interrupt();
            throw new IOException("the recording was interrupted");
        } catch (ExecutionException | TimeoutException e) {
            throw new IOException("ffmpeg ended with " + ffmpeg.exitValue());
        }
    }
}
