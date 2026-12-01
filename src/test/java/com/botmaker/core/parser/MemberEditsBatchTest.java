// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.parser;

import com.botmaker.core.parser.refactor.CallMigrator.Rewritten;
import com.botmaker.core.project.SourceWriter.Result;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The files a refactor rewrites beside the open one are written as one batch, and put back whole. */
class MemberEditsBatchTest {

    @TempDir
    Path root;

    @Test
    void commitFailureRestoresTheOtherFiles() throws IOException {
        Path first = root.resolve("A.java");
        Path third = root.resolve("C.java");
        Files.writeString(first, "class A {}");
        Files.writeString(third, "class C {}");
        Files.writeString(root.resolve("blocker"), "a file where a folder is needed");
        List<Rewritten> others = List.of(
                new Rewritten(first, "class A {}", "class A { int x; }"),
                new Rewritten(root.resolve("blocker/B.java"), "", "class B {}"),
                new Rewritten(third, "class C {}", "class C { int y; }"));

        Result result = MemberEdits.writeOthers(others);

        assertFalse(result.written());
        assertEquals("class A {}", Files.readString(first), "the file written before the failure is back");
        assertEquals("class C {}", Files.readString(third), "the file after it was never touched");
    }

    @Test
    void aRefusedPublishPutsTheOthersBack() throws IOException {
        Path a = root.resolve("A.java");
        Files.writeString(a, "class A {}");
        List<Rewritten> others = List.of(new Rewritten(a, "class A {}", "class A { int x; }"));

        assertTrue(MemberEdits.writeOthers(others).written());
        assertEquals("class A { int x; }", Files.readString(a));
        assertTrue(MemberEdits.putBack(others).written());

        assertEquals("class A {}", Files.readString(a));
    }

    @Test
    void anUnparsableRewriteWritesNothing() throws IOException {
        Path a = root.resolve("A.java");
        Path b = root.resolve("B.java");
        Files.writeString(a, "class A {}");
        Files.writeString(b, "class B {}");

        Result result = MemberEdits.writeOthers(List.of(
                new Rewritten(a, "class A {}", "class A { int x; }"),
                new Rewritten(b, "class B {}", "class B { void f( {")));

        assertFalse(result.written());
        assertEquals("class A {}", Files.readString(a));
        assertEquals("class B {}", Files.readString(b));
    }
}
