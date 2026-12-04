// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run.values;

import com.botmaker.bot.params.ParamKey;
import com.botmaker.bot.params.RunValues;
import com.botmaker.core.project.ProjectConfig;
import com.botmaker.java.parse.JavaLevel;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ParamsMigrationTest {

    private static String group(String battles, String name) {
        return """
                package com.demo.params.bot;
                import com.botmaker.bot.params.Param;
                @Param
                public final class Farm {
                    public int battles() { return %s; }
                    public String name() { return %s; }
                }
                """.formatted(battles, name);
    }

    @TempDir
    Path bot;

    private ProjectConfig config;

    @BeforeEach
    void bot() throws IOException {
        Path main = bot.resolve("src/main/java/com/demo/Demo.java");
        Files.createDirectories(main.getParent());
        Files.writeString(main, "package com.demo; public class Demo { public static void main(String[] a) {} }");
        write(bot.resolve("starting-params/bot/Farm.java"), group("5", "\"none\""));
        write(bot.resolve("src/main/java/com/demo/params/bot/Farm.java"), group("9", "\"none\""));
        Files.createDirectories(bot.resolve(".git/info"));
        Files.writeString(bot.resolve(".git/info/exclude"), "*.bmk\n/src/main/java/**/params/\n");
        config = ProjectConfig.forDirectory(bot);
    }

    private static void write(Path file, String text) throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, text);
    }

    @Test
    void aChangedValueMovesToTheStoredFileAndTheDeclarationKeepsItsDefault() throws IOException {
        ParamsMigration.Result result = ParamsMigration.run(JavaLevel.LATEST, config);

        assertEquals(1, result.folded());
        assertEquals(List.of("bot/Farm.java"), result.groups());
        assertEquals("9", StoredValues.read(bot).get(RunValues.BOT, new ParamKey("com.demo.params.bot.Farm", "battles"))
                .orElseThrow().java());
        assertTrue(StoredValues.read(bot).get(RunValues.BOT, new ParamKey("com.demo.params.bot.Farm", "name")).isEmpty(),
                "an unchanged value stays the default");
        String declaration = Files.readString(bot.resolve("src/main/java/com/demo/params/bot/Farm.java"));
        assertTrue(declaration.contains("return 5;"), declaration);
    }

    @Test
    void nothingIsLostTheOldCopiesAreKept() throws IOException {
        ParamsMigration.run(JavaLevel.LATEST, config);

        assertFalse(Files.exists(bot.resolve("starting-params")));
        try (var kept = Files.walk(bot.resolve(".botmaker").resolve(ParamsMigration.BACKUP))) {
            assertEquals(2, kept.filter(path -> path.toString().endsWith("Farm.java")).count());
        }
    }

    @Test
    void theDeclarationsAreCommittedFromNowOn() throws IOException {
        ParamsMigration.run(JavaLevel.LATEST, config);

        assertEquals("*.bmk\n", Files.readString(bot.resolve(".git/info/exclude")));
    }

    @Test
    void aSecondRunDoesNothing() throws IOException {
        ParamsMigration.run(JavaLevel.LATEST, config);

        assertTrue(ParamsMigration.run(JavaLevel.LATEST, config).none());
        assertFalse(ParamsMigration.pending(bot));
    }

    @Test
    void aValueTheStoredFileCannotWriteStaysInItsGroupsSource() throws IOException {
        write(bot.resolve("src/main/java/com/demo/params/bot/Farm.java"), group("1 + 2", "\"none\""));

        ParamsMigration.Result result = ParamsMigration.run(JavaLevel.LATEST, config);

        assertEquals(List.of("com.demo.params.bot.Farm#battles"), result.unwritten());
        assertEquals(0, result.folded());
        assertTrue(Files.readString(bot.resolve("src/main/java/com/demo/params/bot/Farm.java")).contains("1 + 2"));
    }
}
