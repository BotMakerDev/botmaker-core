// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.calls;

import com.botmaker.bot.Coordinate;
import com.botmaker.bot.calls.CalledBot;
import com.botmaker.bot.params.ParamKey;
import com.botmaker.java.edit.BotsWriter;
import com.botmaker.java.edit.DeclaredInputs.Input;
import com.botmaker.java.grammar.ValueGrammar;
import com.botmaker.java.parse.JavaLevel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CalledInputsTest {

    private static final Coordinate BOT = Coordinate.of("com.demo", "callee");

    private static final String GROUP = """
            package com.demo.params.bot;
            import com.botmaker.bot.params.Param;
            import com.demo.Shape;
            import java.util.*;
            @Param
            public final class Run {
                @CalleeParam(CalleeParam.Id.TIMES)
                public int times() { return 3; }
                @CalleeParam(CalleeParam.Id.DAY)
                public java.time.DayOfWeek day() { return java.time.DayOfWeek.MONDAY; }
                @CalleeParam(CalleeParam.Id.NAMES)
                public List<String[]> names() { return List.of(); }
                @CalleeParam(CalleeParam.Id.SHAPES)
                public List<Shape> shapes() { return List.of(); }
                public int unmarked() { return 1; }
            }
            """;

    private static final String[] IDS = {"TIMES", "DAY", "NAMES", "SHAPES"};

    @TempDir
    Path project;

    private static void check(List<Input> found) {
        assertEquals(5, found.size(), found.toString());
        assertEquals(Optional.of(new ParamKey(BOT, "TIMES")), found.getFirst().key());
        assertTrue(found.get(0).settable());
        assertEquals("java.time.DayOfWeek", found.get(1).type());
        assertEquals("java.util.List<java.lang.String[]>", found.get(2).type());
        assertFalse(found.get(3).settable(), "Shape is the bot's own type");
        assertFalse(found.get(4).settable(), "a parameter with no id has no key to send");
    }

    @Test
    void aFoldersDeclarationsAreRead() throws IOException {
        Path file = project.resolve("src/main/java/com/demo/params/bot/Run.java");
        BotFolders.marker(file, IDS);
        Files.writeString(file, GROUP);
        check(CalledInputs.ofFolder(JavaLevel.LATEST, BOT, project, ValueGrammar.empty()));
    }

    @Test
    void aBmksDeclarationsAreRead() throws IOException {
        Path folder = project.resolve("src/main/java/com/demo/params/bot/Run.java");
        BotFolders.marker(folder, IDS);
        Path bmk = project.resolve("bot.bmk");
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(bmk))) {
            zip.putNextEntry(new ZipEntry("src/main/java/com/demo/params/bot/CalleeParam.java"));
            zip.write(Files.readAllBytes(folder.resolveSibling("CalleeParam.java")));
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry("src/main/java/com/demo/params/bot/Run.java"));
            zip.write(GROUP.getBytes());
            zip.closeEntry();
        }
        check(CalledInputs.of(JavaLevel.LATEST, BOT, new CalledBots.Source.Bmk(bmk), ValueGrammar.empty()));
    }

    @Test
    void aCallerSetsOnlyTheCalledBotsOwnParameters() {
        Input own = new Input(Optional.of(new ParamKey(BOT, "TIMES")), "Run", "times", "int", "");
        Input plugins = new Input(Optional.of(new ParamKey(Coordinate.of("com.sdk", "sdk"), "CONFIDENCE")),
                "Matching", "confidence", "double", "");
        Input unkeyed = new Input(Optional.empty(), "Run", "unmarked", "int", "a parameter with no id");
        assertEquals(List.of(own, unkeyed), CalledInputs.own(BOT, List.of(own, plugins, unkeyed)));
    }

    @Test
    void oneConstantPerLink(@TempDir Path root) throws IOException {
        BotFolders.folder(root, "com.github.x", "callee", "callee");
        BotFolders.bmk(root, "com.github.x", "callee", "0.2.0", "callee");
        Path caller = BotFolders.folder(root, "com.github.x", "caller", "caller",
                "com.github.x:callee:0.1.0-SNAPSHOT", "com.github.x:callee:0.2.0");

        List<BotsWriter.Pinned> pinned = CalledInputs.linked(JavaLevel.LATEST, caller, false, ValueGrammar.empty());

        assertEquals(List.of("CALLEE", "CALLEE_0_2_0"), pinned.stream().map(BotsWriter.Pinned::name).toList());
        assertEquals(List.of(CalledBot.from("com.github.x:callee:0.1.0-SNAPSHOT"),
                CalledBot.from("com.github.x:callee:0.2.0")), pinned.stream().map(BotsWriter.Pinned::bot).toList());
    }

    @Test
    void aBotWithNoDeclarationsTakesNothing() throws IOException {
        assertEquals(List.of(), CalledInputs.ofFolder(JavaLevel.LATEST, BOT, project, ValueGrammar.empty()));
    }
}
