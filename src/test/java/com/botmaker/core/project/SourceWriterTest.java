// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.project;

import com.botmaker.core.project.SourceWriter.Change;
import com.botmaker.core.project.SourceWriter.Check;
import com.botmaker.core.project.SourceWriter.Result;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A batch of source writes is parsed first, written atomically, journaled, and put back whole when one fails. */
class SourceWriterTest {

    private static final String OK = "class A { void f() {} }";
    private static final String BROKEN = "class A { void f( {} ";

    @TempDir
    Path root;

    private SourceWriter writer() {
        return new SourceWriter(null, after -> Optional.empty());
    }

    private Path file(String name, String text) throws IOException {
        Path file = root.resolve(name);
        Files.writeString(file, text);
        return file;
    }

    @Test
    void secondWriteFailsFirstIsRestored() throws IOException {
        Path first = file("A.java", "class A {}");
        Files.writeString(root.resolve("blocker"), "a file where a folder is needed");
        Path second = root.resolve("blocker/B.java");

        Result result = writer().write("t", List.of(new Change(first, OK), new Change(second, "class B {}")), Check.PARSE);

        assertFalse(result.written());
        assertEquals(1, result.failed().size(), result.failed().toString());
        assertTrue(result.failed().getFirst().contains("B.java"), result.failed().toString());
        assertEquals("class A {}", Files.readString(first), "the first file is back as it was");
    }

    @Test
    void unparsableFileWritesNothing() throws IOException {
        Path first = file("A.java", "class A {}");
        Path second = file("B.java", "class B {}");

        Result result = writer().write("t", List.of(new Change(first, OK), new Change(second, BROKEN)), Check.PARSE);

        assertFalse(result.written());
        assertTrue(result.failed().getFirst().contains("B.java"), result.failed().toString());
        assertEquals("class A {}", Files.readString(first));
        assertEquals("class B {}", Files.readString(second));
    }

    @Test
    void absentFileIsDeletedOnRollback() throws IOException {
        Path created = root.resolve("New.java");
        Files.writeString(root.resolve("blocker"), "x");
        Path failing = root.resolve("blocker/B.java");

        Result result = writer().write("t", List.of(new Change(created, OK), new Change(failing, OK)), Check.PARSE);

        assertFalse(result.written());
        assertFalse(Files.exists(created), "a file the batch created goes with the rollback");
    }

    @Test
    void identicalContentIsNotAWrite() throws IOException {
        Path same = file("A.java", OK);
        FileJournal journal = new FileJournal();

        Result result = journal.keeping(() -> writer().write("t", List.of(new Change(same, OK)), Check.PARSE));

        assertTrue(result.written());
        assertTrue(journal.before().isEmpty(), "nothing changed, nothing heard");
    }

    @Test
    void everyChangedFileIsJournaled() throws IOException {
        Path existing = file("A.java", "class A {}");
        Path created = root.resolve("B.java");
        FileJournal journal = new FileJournal();

        Result result = journal.keeping(() ->
                writer().write("t", List.of(new Change(existing, OK), new Change(created, "class B {}")), Check.PARSE));

        assertTrue(result.written());
        Map<Path, String> before = journal.before();
        assertEquals("class A {}", before.get(existing.toAbsolutePath().normalize()));
        assertTrue(before.containsKey(created.toAbsolutePath().normalize()));
        assertEquals(null, before.get(created.toAbsolutePath().normalize()), "a created file is kept as absent");
    }

    @Test
    void compileCheckRefusesAndWritesNothing() throws IOException {
        Path file = file("A.java", "class A {}");
        AtomicReference<Map<Path, String>> asked = new AtomicReference<>();
        SourceWriter compiling = new SourceWriter(null, after -> {
            asked.set(after);
            return Optional.of("cannot find symbol Foo");
        });

        Result result = compiling.write("t", List.of(new Change(file, OK)), Check.COMPILE);

        assertFalse(result.written());
        assertEquals(List.of("cannot find symbol Foo"), result.failed());
        assertEquals("class A {}", Files.readString(file));
        assertEquals(OK, asked.get().get(file.toAbsolutePath().normalize()), "the compile sees the batch applied");
    }

    @Test
    void parseCheckDoesNotCompile() throws IOException {
        Path file = file("A.java", "class A {}");
        SourceWriter compiling = new SourceWriter(null, after -> Optional.of("would refuse"));

        assertTrue(compiling.write("t", List.of(new Change(file, OK)), Check.PARSE).written());
        assertEquals(OK, Files.readString(file));
    }

    @Test
    void compileCheckWithNoCompilerIsAnError() throws IOException {
        Path file = file("A.java", "class A {}");
        assertThrows(IllegalStateException.class,
                () -> new SourceWriter(null, null).write("t", List.of(new Change(file, OK)), Check.COMPILE));
    }

    @Test
    void replacesAtomicallyThroughATempFile() throws IOException {
        Path file = file("A.java", "class A {}");

        assertTrue(writer().write("t", List.of(new Change(file, OK)), Check.PARSE).written());

        assertEquals(OK, Files.readString(file));
        try (var left = Files.list(root)) {
            assertEquals(List.of("A.java"), left.map(p -> p.getFileName().toString()).toList(), "no temp file is left");
        }
    }

    @Test
    void noneCheckWritesTheUsersHalfTypedText() throws IOException {
        Path file = file("A.java", "class A {}");

        assertTrue(writer().write("t", List.of(new Change(file, BROKEN)), Check.NONE).written());
        assertEquals(BROKEN, Files.readString(file));
    }

    @Test
    void aNonJavaFileIsNotParsed() throws IOException {
        Path properties = file("x.properties", "a=1");

        assertTrue(writer().write("t", List.of(new Change(properties, "this is { not java")), Check.PARSE).written());
        assertEquals("this is { not java", Files.readString(properties));
    }
}
