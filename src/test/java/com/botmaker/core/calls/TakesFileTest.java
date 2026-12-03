// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.calls;

import com.botmaker.java.edit.TakesWriter.Parameter;
import com.botmaker.java.parse.JavaLevel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TakesFileTest {

    @TempDir
    Path project;

    private void group(String text) throws IOException {
        Path file = project.resolve("starting-params/bot/Run.java");
        Files.createDirectories(file.getParent());
        Files.writeString(file, text);
    }

    @Test
    void aParameterWhoseTypeCrossesIsSettableAndOthersSaySoWhy() throws IOException {
        group("""
                package com.demo.params.bot;
                import com.botmaker.bot.params.Param;
                @Param
                public final class Run {
                    public int times() { return 3; }
                    public java.time.DayOfWeek day() { return java.time.DayOfWeek.MONDAY; }
                    public java.util.List<String> names() { return java.util.List.of(); }
                }
                """);
        List<Parameter> found = TakesFile.parameters(JavaLevel.LATEST, project);
        assertEquals(3, found.size(), found.toString());
        assertTrue(found.stream().filter(p -> p.method().equals("times")).findFirst().orElseThrow().key()
                .equals("com.demo.params.bot.Run#times"));
        String source = com.botmaker.java.edit.TakesWriter.source(JavaLevel.LATEST, "com.demo", found);
        assertTrue(source.contains("Takes times(int v)"), source);
        assertTrue(source.contains("Takes day(java.time.DayOfWeek v)"), source);
        assertFalse(source.contains("Takes names("), source);
        assertTrue(source.contains("Run#names"), source);
    }

    @Test
    void theFileIsWrittenOnceAndLeftAloneWhileItIsCurrent() throws IOException {
        Path file = project.resolve("src/com/demo/calls/Takes.java");
        List<Parameter> one = List.of(Parameter.settable("com.demo.params.bot.Run", "times", "int"));
        assertTrue(TakesFile.write(JavaLevel.LATEST, "com.demo", file, one));
        assertFalse(TakesFile.write(JavaLevel.LATEST, "com.demo", file, one));
        assertFalse(TakesFile.write(JavaLevel.LATEST, "com.demo", project.resolve("none/Takes.java"), List.of()));
    }
}
