// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.project;

import com.botmaker.core.project.ProjectState.Snapshot;
import com.botmaker.core.project.ProjectState.SourceFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Project writes go through {@link SourceWriter}: Java that does not parse is refused, a save is one journaled batch. */
class ProjectWritesBatchTest {

    @TempDir
    Path root;

    @Test
    void replaceWithBrokenSyntaxWritesNothing() throws IOException {
        Path file = root.resolve("A.java");
        Files.writeString(file, "class A {}");

        assertThrows(UncheckedIOException.class,
                () -> ProjectWrites.replace(null, file, "class A { void f( {} ", "t"));
        assertEquals("class A {}", Files.readString(file));
    }

    @Test
    void createWithBrokenSyntaxWritesNothing() {
        Path file = root.resolve("B.java");

        assertThrows(UncheckedIOException.class, () -> ProjectWrites.create(null, file, "class B {", "t"));
        assertFalse(Files.exists(file));
    }

    @Test
    void writeSourcesIsOneJournaledBatchAndKeepsHalfTypedText() throws IOException {
        Path first = root.resolve("A.java");
        Path second = root.resolve("sub/B.java");
        Files.writeString(first, "class A {}");
        Snapshot snapshot = new Snapshot(null, null, List.of(),
                List.of(new SourceFile(first, "class A { int x; }"), new SourceFile(second, "class B { void f( {")),
                null, false);
        FileJournal journal = new FileJournal();

        journal.keeping(() -> {
            try {
                snapshot.writeSources();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            return null;
        });

        assertEquals("class A { int x; }", Files.readString(first));
        assertEquals("class B { void f( {", Files.readString(second), "the user's own text is theirs to save");
        assertEquals(2, journal.before().size());
        assertEquals("class A {}", journal.before().get(first.toAbsolutePath().normalize()));
        assertTrue(journal.before().containsKey(second.toAbsolutePath().normalize()));
    }
}
