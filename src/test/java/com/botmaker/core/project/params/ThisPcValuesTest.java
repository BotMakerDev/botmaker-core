// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.project.params;

import com.botmaker.bot.Coordinate;
import com.botmaker.bot.params.Param;
import com.botmaker.bot.params.ParamKey;
import com.botmaker.core.plugin.HostFolders;
import com.botmaker.core.project.ProjectConfig;
import com.botmaker.core.run.values.BotValues;
import com.botmaker.java.grammar.JavaValue;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The Parameters window over a bot's values on this PC (plan {@code 2026-12-04-params-variants.md} phase 2): an edit
 * goes to {@link BotValues}, never into the declaration's body, which stays the author's default.
 */
class ThisPcValuesTest {

    @TempDir
    Path root;

    /** A groupId of this test's own: the values folder is under the fork's config, shared by every test of it. */
    private final String groupId = "com.example.t" + System.nanoTime();

    @Test
    void anEditGoesToThisPcNotTheDeclaration() throws IOException {
        ProjectConfig config = project();
        JavaParameter tries = only(config);

        assertInstanceOf(JavaParameters.Outcome.Stored.class, JavaParameters.declare(config, null, tries,
                tries.row().withValue(JavaValue.parse("7").orElseThrow()), tries.form(), TestValues.GRAMMAR));

        assertEquals("7", only(config).row().valueText());
        assertTrue(Files.readString(tries.file()).contains("return 5;"), "the default stays the author's");
        assertEquals(Optional.of("7"), values().body(key()));
    }

    @Test
    void forgetFollowsTheDefaultAgain() throws IOException {
        ProjectConfig config = project();
        JavaParameter tries = only(config);
        JavaParameters.declare(config, null, tries, tries.row().withValue(JavaValue.parse("7").orElseThrow()),
                tries.form(), TestValues.GRAMMAR);

        Optional<ParameterRow> row = JavaParameters.forget(config, null, only(config), TestValues.GRAMMAR);

        assertEquals("5", row.orElseThrow().valueText());
        assertEquals(Optional.empty(), values().body(key()));
    }

    @Test
    void makeStartingMovesTheValueIntoTheDeclaration() throws IOException {
        ProjectConfig config = project();
        JavaParameter tries = only(config);
        JavaParameters.declare(config, null, tries, tries.row().withValue(JavaValue.parse("7").orElseThrow()),
                tries.form(), TestValues.GRAMMAR);

        assertTrue(JavaParameters.makeStarting(config, null, only(config)));

        assertTrue(Files.readString(tries.file()).contains("return 7;"));
        assertEquals(Optional.empty(), values().body(key()), "the parameter follows its new default");
        assertEquals("7", only(config).row().valueText());
    }

    private ParamKey key() {
        return new ParamKey(Coordinate.of(groupId, "refbot"), "TRIES");
    }

    private BotValues values() {
        return BotValues.of(HostFolders.root(), Coordinate.of(groupId, "refbot"));
    }

    private static JavaParameter only(ProjectConfig config) {
        List<JavaParameter> all = JavaParameters.scan(config, null, TestValues.GRAMMAR);
        assertEquals(1, all.size(), all.toString());
        return all.getFirst();
    }

    /** A bot {@code refbot} whose group {@code RunChoices} declares {@code tries}, an int, 5 by default. */
    private ProjectConfig project() throws IOException {
        ProjectConfig config = ProjectConfig.forProject("refbot", root.resolve("bot"));
        Files.createDirectories(config.mainPackageDir());
        Files.writeString(config.projectPath().resolve("pom.xml"), """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                    <modelVersion>4.0.0</modelVersion>
                    <groupId>%s</groupId>
                    <artifactId>refbot</artifactId>
                    <version>1.0.0</version>
                </project>
                """.formatted(groupId));
        JavaParameters.add(config, null, "RunChoices", "tries", TestValues.WHOLE_NUMBER,
                JavaValue.parse("5").orElseThrow(), "", Param.Changes.OUTSIDE_RUN, TestValues.GRAMMAR).orElseThrow();
        return config;
    }
}
