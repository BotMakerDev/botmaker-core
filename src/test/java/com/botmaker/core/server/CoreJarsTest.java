// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.server;

import com.botmaker.plugin.host.ClasspathSnapshot;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The core's jars rebuilt under it, named by file. */
class CoreJarsTest {

    @Test
    void aJarRewrittenOrAClassFolderTouchedIsNamed(@TempDir Path dir) throws Exception {
        Path jar = Files.writeString(dir.resolve("botmaker-shared.jar"), "a");
        Path classes = Files.createDirectories(dir.resolve("classes"));
        Path one = Files.writeString(classes.resolve("A.class"), "a");
        Path kept = Files.writeString(dir.resolve("kept.jar"), "k");
        Map<Path, Long> before = CoreJars.stamps(List.of(jar, classes, kept));

        Files.setLastModifiedTime(jar, FileTime.fromMillis(before.get(jar) + 60_000));
        Files.setLastModifiedTime(one, FileTime.fromMillis(before.get(classes) + 60_000));
        assertEquals(List.of("botmaker-shared.jar", "classes"),
                CoreJars.changed(before, CoreJars.stamps(List.of(jar, classes, kept))));
    }

    @Test
    void aCoreRunningFromCopiesNamesTheOriginalRebuilt(@TempDir Path dir) throws Exception {
        Path jar = Files.writeString(dir.resolve("botmaker-shared-1.0-SNAPSHOT.jar"), "a");
        Path classes = Files.createDirectories(dir.resolve("classes"));
        Files.writeString(classes.resolve("A.class"), "a");
        List<Path> running = ClasspathSnapshot.of(List.of(jar, classes), dir.resolve("cp"));

        Map<Path, Long> before = CoreJars.started(running);
        assertEquals(List.of(), CoreJars.changed(before, CoreJars.stamps(List.copyOf(before.keySet()))),
                "nothing was built since the copy");

        Files.setLastModifiedTime(jar, FileTime.fromMillis(before.get(jar) + 60_000));
        assertEquals(List.of("botmaker-shared-1.0-SNAPSHOT.jar"),
                CoreJars.changed(before, CoreJars.stamps(List.copyOf(before.keySet()))));
    }

    @Test
    void aJarStillBeingWrittenIsNotStaleYet(@TempDir Path dir) throws Exception {
        Path jar = Files.writeString(dir.resolve("botmaker-shared-1.0-SNAPSHOT.jar"), "a");
        Map<Path, Long> before = CoreJars.stamps(List.of(jar));
        long built = before.get(jar) + 60_000;
        Files.setLastModifiedTime(jar, FileTime.fromMillis(built));
        Map<Path, Long> now = CoreJars.stamps(List.of(jar));

        assertEquals(List.of(), CoreJars.settled(before, now, built + CoreJars.SETTLE_MILLIS - 1),
                "a build under 5 s ago may be half written");
        assertEquals(List.of("botmaker-shared-1.0-SNAPSHOT.jar"),
                CoreJars.settled(before, now, built + CoreJars.SETTLE_MILLIS + 1));
        assertEquals(List.of(), CoreJars.settled(before, Map.of(jar, -1L), built + 60_000),
                "a jar missing mid-install is not settled either");
    }
}
