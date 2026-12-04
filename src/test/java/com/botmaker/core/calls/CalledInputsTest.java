// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.calls;

import com.botmaker.java.edit.DeclaredInputs.Input;
import com.botmaker.java.grammar.ValueGrammar;
import com.botmaker.java.parse.JavaLevel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CalledInputsTest {

    private static final String GROUP = """
            package com.demo.params.bot;
            import com.botmaker.bot.params.Param;
            import com.demo.Shape;
            import java.util.*;
            @Param
            public final class Run {
                public int times() { return 3; }
                public java.time.DayOfWeek day() { return java.time.DayOfWeek.MONDAY; }
                public List<String[]> names() { return List.of(); }
                public List<Shape> shapes() { return List.of(); }
            }
            """;

    @TempDir
    Path project;

    private static void check(List<Input> found) {
        assertEquals(4, found.size(), found.toString());
        assertEquals("com.demo.params.bot.Run#times", found.getFirst().key());
        assertTrue(found.get(0).settable());
        assertEquals("java.time.DayOfWeek", found.get(1).type());
        assertEquals("java.util.List<java.lang.String[]>", found.get(2).type());
        assertFalse(found.get(3).settable(), "Shape is the bot's own type");
    }

    @Test
    void aFoldersDeclarationsAreRead() throws IOException {
        Path file = project.resolve("src/main/java/com/demo/params/bot/Run.java");
        Files.createDirectories(file.getParent());
        Files.writeString(file, GROUP);
        check(CalledInputs.ofFolder(JavaLevel.LATEST, project, ValueGrammar.empty()));
    }

    @Test
    void aBmksDeclarationsAreRead() throws IOException {
        Path bmk = project.resolve("bot.bmk");
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(bmk))) {
            zip.putNextEntry(new ZipEntry("src/main/java/com/demo/params/bot/Run.java"));
            zip.write(GROUP.getBytes());
            zip.closeEntry();
        }
        check(CalledInputs.of(JavaLevel.LATEST, new CalledBots.Source.Bmk(bmk), ValueGrammar.empty()));
    }

    @Test
    void aBotWithNoDeclarationsTakesNothing() throws IOException {
        assertEquals(List.of(), CalledInputs.ofFolder(JavaLevel.LATEST, project, ValueGrammar.empty()));
    }
}
