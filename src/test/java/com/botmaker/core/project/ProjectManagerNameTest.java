// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.project;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** An archived project is named by one path segment; a name that climbs out of the archive is refused. */
class ProjectManagerNameTest {

    @TempDir
    Path root;

    private Path live() throws IOException {
        Path live = Files.createDirectories(root.resolve("Live"));
        Files.writeString(live.resolve("keep.txt"), "mine");
        return live;
    }

    private ProjectManager manager() throws IOException {
        Files.createDirectories(root.resolve(".archive"));
        return new ProjectManager(root, root.resolve(".archive"));
    }

    @Test
    void deleteProjectRefusesAParentSegment() throws IOException {
        Path live = live();
        ProjectManager manager = manager();
        assertThrows(IOException.class, () -> manager.deleteProject("../Live"));
        assertTrue(Files.exists(live.resolve("keep.txt")), "a live project is never deleted by an archive name");
    }

    @Test
    void restoreProjectRefusesAParentSegment() throws IOException {
        Path live = live();
        ProjectManager manager = manager();
        assertThrows(IOException.class, () -> manager.restoreProject("../Live"));
        assertTrue(Files.exists(live.resolve("keep.txt")), "a live project is not moved by an archive name");
    }

    @Test
    void deleteProjectRefusesAnEmptyAndANestedName() throws IOException {
        ProjectManager manager = manager();
        Files.createDirectories(root.resolve(".archive/A/B"));
        assertThrows(IOException.class, () -> manager.deleteProject(""));
        assertThrows(IOException.class, () -> manager.deleteProject("A/B"));
        assertTrue(Files.exists(root.resolve(".archive/A/B")));
    }
}
