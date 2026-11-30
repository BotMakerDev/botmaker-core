// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.server;

import com.botmaker.plugin.host.ClasspathSnapshot;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * The core's own classpath as it was when the core started, to say which part a build replaced since (2026-11-10).
 * {@code core_status} names them; {@code quit_core} restarts the core on the new ones. The core runs from a copy of
 * what a build rewrites ({@link ClasspathSnapshot}, 2026-11-30), so it stays whole meanwhile: a dev
 * {@code mvn install} under a core on the originals failed it on its first class not yet loaded
 * ({@code NoClassDefFoundError GitHubAuth} on opening a project). What is stamped and compared is the originals.
 */
final class CoreJars {

    /** How long a rebuilt jar must lie untouched before the core counts as stale: an {@code mvn install} writes for seconds. */
    static final long SETTLE_MILLIS = 5_000;

    private static final Map<Path, Long> AT_START = started(classpath());

    private CoreJars() {}

    /** Takes the start's stamps now, if nothing took them yet. */
    static void remember() {
        // Loading the class took them.
    }

    /** Holds the copies this process runs from, so no later start deletes them while it lives. */
    static void hold() {
        try {
            ClasspathSnapshot.hold(classpath());
        } catch (IOException e) {
            System.err.println("The copies this core runs from are not held: " + e.getMessage());
        }
    }

    /**
     * {@code running}'s stamps under the paths it was copied from: a copy keeps its original's times, so an original
     * rebuilt since the copy differs, one rebuilt before this call too.
     */
    static Map<Path, Long> started(List<Path> running) {
        Map<Path, Long> out = new LinkedHashMap<>();
        stamps(running).forEach((path, stamp) -> out.put(ClasspathSnapshot.origin(path), stamp));
        return out;
    }

    /** The jars and class folders changed since the core started, by file name. */
    static List<String> changed() {
        return changed(AT_START, stamps(AT_START.keySet().stream().toList()));
    }

    /**
     * The jars and class folders a build changed and left alone for {@link #SETTLE_MILLIS}: the ones a fresh core is
     * worth starting for. One written a moment ago may be half of an {@code mvn install}, and one missing is mid-copy.
     */
    static List<String> settledChanges() {
        return settled(AT_START, stamps(AT_START.keySet().stream().toList()), System.currentTimeMillis());
    }

    /** What {@code now} stamps differently from {@code before}, {@link #SETTLE_MILLIS} or more before {@code at}. Pure. */
    static List<String> settled(Map<Path, Long> before, Map<Path, Long> now, long at) {
        List<String> out = new ArrayList<>();
        before.forEach((path, stamp) -> {
            Long built = now.get(path);
            if (built != null && built >= 0 && built > stamp && at - built >= SETTLE_MILLIS) {
                out.add(String.valueOf(path.getFileName()));
            }
        });
        return out;
    }

    /** What {@code now} stamps differently from {@code before}. Pure. */
    static List<String> changed(Map<Path, Long> before, Map<Path, Long> now) {
        List<String> out = new ArrayList<>();
        before.forEach((path, stamp) -> {
            if (!stamp.equals(now.get(path))) out.add(String.valueOf(path.getFileName()));
        });
        return out;
    }

    private static List<Path> classpath() {
        List<Path> out = new ArrayList<>();
        for (String entry : System.getProperty("java.class.path", "").split(File.pathSeparator)) {
            if (!entry.isBlank()) out.add(Path.of(entry));
        }
        return out;
    }

    /** Each entry's last change: a jar's own time, a class folder's newest class, -1 when missing. */
    static Map<Path, Long> stamps(List<Path> entries) {
        Map<Path, Long> out = new LinkedHashMap<>();
        for (Path entry : entries) out.put(entry, stamp(entry));
        return out;
    }

    private static long stamp(Path entry) {
        try {
            if (Files.isRegularFile(entry)) return Files.getLastModifiedTime(entry).toMillis();
            if (!Files.isDirectory(entry)) return -1;
            try (Stream<Path> walk = Files.walk(entry)) {
                return walk.filter(Files::isRegularFile).mapToLong(file -> {
                    try {
                        return Files.getLastModifiedTime(file).toMillis();
                    } catch (IOException e) {
                        return -1;
                    }
                }).max().orElse(-1);
            }
        } catch (IOException | UncheckedIOException e) {
            return -1;
        }
    }
}
