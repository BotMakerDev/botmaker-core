// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.project.params;

import com.botmaker.bot.params.ParamKey;
import com.botmaker.bot.params.RunValues;
import com.botmaker.core.project.ProjectConfig;
import com.botmaker.core.run.values.StoredValues;
import com.botmaker.java.grammar.JavaValue;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The Parameters window of a migrated bot, the one with no {@code starting-params/}: a value is a stored line. */
class StoredParametersTest {

    private static final ParamKey TRIES = new ParamKey("com.refbot.params.bot.RunChoices", "tries");

    private static ProjectConfig migrated(Path root) throws IOException {
        ProjectConfig config = ProjectConfig.forProject("refbot", root);
        Files.createDirectories(config.mainPackageDir());
        Path file = config.parametersPackageDir().resolve("bot").resolve("RunChoices.java");
        Files.createDirectories(file.getParent());
        Files.writeString(file, """
                package com.refbot.params.bot;

                import com.botmaker.bot.params.Param;

                @Param
                public class RunChoices {
                    public int tries() { return 10; }
                }
                """);
        return config;
    }

    private static JavaParameter tries(ProjectConfig config) {
        return JavaParameters.scan(config, null, TestValues.GRAMMAR).getFirst();
    }

    private static JavaValue java(String source) {
        return JavaValue.parse(source).orElseThrow();
    }

    @Test
    void aValueIsStoredAndTheDeclarationKeepsItsDefault(@TempDir Path root) throws IOException {
        ProjectConfig config = migrated(root);
        assertTrue(tries(config).editable(), tries(config).note());

        assertEquals("3", JavaParameters.setValue(config, null, tries(config), java("3"), TestValues.GRAMMAR)
                .orElseThrow().valueText());

        assertEquals("3", StoredValues.read(config.projectPath()).get(RunValues.BOT, TRIES).orElseThrow().java());
        assertTrue(Files.readString(config.parametersPackageDir().resolve("bot/RunChoices.java"))
                .contains("return 10;"));
        assertEquals("3", tries(config).row().valueText());
    }

    @Test
    void forgetAnswersTheDefaultAgain(@TempDir Path root) throws IOException {
        ProjectConfig config = migrated(root);
        JavaParameters.setValue(config, null, tries(config), java("3"), TestValues.GRAMMAR);

        assertEquals("10", JavaParameters.forget(config, null, tries(config), TestValues.GRAMMAR).orElseThrow()
                .valueText());
        assertTrue(StoredValues.read(config.projectPath()).get(RunValues.BOT, TRIES).isEmpty());
    }

    @Test
    void makeStartingMovesTheValueIntoTheDeclaration(@TempDir Path root) throws IOException {
        ProjectConfig config = migrated(root);
        JavaParameters.setValue(config, null, tries(config), java("3"), TestValues.GRAMMAR);

        assertTrue(JavaParameters.makeStarting(config, null, tries(config)));

        assertTrue(Files.readString(config.parametersPackageDir().resolve("bot/RunChoices.java"))
                .contains("return 3;"));
        assertTrue(StoredValues.read(config.projectPath()).get(RunValues.BOT, TRIES).isEmpty(), "the stored line is spent");
    }

    @Test
    void aBotNotMigratedKeepsTheOldBodyEdit(@TempDir Path root) throws IOException {
        ProjectConfig config = migrated(root);
        Files.createDirectories(config.projectPath().resolve("starting-params"));

        JavaParameters.setValue(config, null, tries(config), java("3"), TestValues.GRAMMAR);

        assertFalse(Files.exists(StoredValues.file(config.projectPath())));
        String body = Files.readString(config.parametersPackageDir().resolve("bot/RunChoices.java"));
        assertTrue(body.contains("return 3;"), body);
    }
}
