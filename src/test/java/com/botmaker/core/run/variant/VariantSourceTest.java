// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run.variant;

import com.botmaker.bot.Coordinate;
import com.botmaker.bot.params.Param;
import com.botmaker.bot.params.ParamKey;
import com.botmaker.core.project.ProjectConfig;
import com.botmaker.core.project.params.BotMarks;
import com.botmaker.core.project.params.GroupName;
import com.botmaker.core.project.params.JavaParameters;
import com.botmaker.core.project.params.TestValues;
import com.botmaker.java.grammar.JavaValue;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A variant's sources: each changed group as declared, its bodies replaced, the last layer winning. */
class VariantSourceTest {

    private static final ParamKey TRIES = new ParamKey(Coordinate.of("com.example", "refbot"), "TRIES");
    private static final ParamKey REST = new ParamKey(Coordinate.of("com.example", "refbot"), "REST");
    private static final GroupName GROUP = new GroupName(List.of("com", "refbot", "params", "bot"), "RunChoices");

    @TempDir
    Path root;

    @Test
    void lastLayerWins() throws IOException {
        ProjectConfig config = project("tries");

        Map<GroupName, String> sources = VariantSource.merge(config, declared(config), List.of(
                new VariantSource.Layer("this PC", Map.of(TRIES, "7")),
                new VariantSource.Layer("pool row 1", Map.of(TRIES, "9"))));

        assertEquals(List.of(GROUP), List.copyOf(sources.keySet()));
        assertTrue(sources.get(GROUP).contains("return 9;"), sources.get(GROUP));
    }

    @Test
    void unknownKeyNamed() throws IOException {
        ProjectConfig config = project("tries");

        IllegalArgumentException refused = assertThrows(IllegalArgumentException.class, () -> VariantSource.merge(
                config, declared(config), List.of(new VariantSource.Layer("call from Farm", Map.of(REST, "1")))));

        assertTrue(refused.getMessage().contains("call from Farm"), refused.getMessage());
        assertTrue(refused.getMessage().contains("REST"), refused.getMessage());
    }

    @Test
    void untouchedKeepsDefault() throws IOException {
        ProjectConfig config = project("tries", "rest");

        Map<GroupName, String> sources = VariantSource.merge(config, declared(config),
                List.of(new VariantSource.Layer("this PC", Map.of(TRIES, "7"))));

        String group = sources.get(GROUP);
        assertTrue(group.contains("return 7;"), group);
        assertTrue(group.contains("return 5;"), "rest keeps the author's default: " + group);
        assertTrue(VariantSource.merge(config, declared(config), List.of()).isEmpty(), "no layer, no variant");
    }

    @Test
    void notAValueIsRefusedNamingTheParameter() throws IOException {
        ProjectConfig config = project("tries");

        IllegalArgumentException refused = assertThrows(IllegalArgumentException.class, () -> VariantSource.merge(
                config, declared(config), List.of(new VariantSource.Layer("this PC", Map.of(TRIES, "1 +")))));

        assertTrue(refused.getMessage().contains("RunChoices.tries()"), refused.getMessage());
        assertFalse(refused.getMessage().contains("RunChoices.java"), refused.getMessage());
    }

    private static BotMarks.Declared declared(ProjectConfig config) {
        return BotMarks.declared(config, null, List.of());
    }

    /** A bot {@code refbot} whose group {@code RunChoices} declares {@code methods}, each an int, 5 by default. */
    private ProjectConfig project(String... methods) throws IOException {
        ProjectConfig config = ProjectConfig.forProject("refbot", root.resolve("bot"));
        Files.createDirectories(config.mainPackageDir());
        Files.writeString(config.projectPath().resolve("pom.xml"), """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                    <modelVersion>4.0.0</modelVersion>
                    <groupId>com.example</groupId>
                    <artifactId>refbot</artifactId>
                    <version>1.0.0</version>
                </project>
                """);
        for (String method : methods) {
            JavaParameters.add(config, null, "RunChoices", method, TestValues.WHOLE_NUMBER,
                    JavaValue.parse("5").orElseThrow(), "", Param.Changes.OUTSIDE_RUN, TestValues.GRAMMAR)
                    .orElseThrow();
        }
        return config;
    }
}
