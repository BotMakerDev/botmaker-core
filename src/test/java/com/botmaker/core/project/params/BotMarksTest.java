// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.project.params;

import com.botmaker.bot.params.Param;
import com.botmaker.core.project.ProjectConfig;
import com.botmaker.java.grammar.JavaValue;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Parameter ids on disk: written with a new parameter, given at open to what is unmarked, checked before a run. */
class BotMarksTest {

    @TempDir
    Path root;

    @Test
    void addWritesConstantAndMark() throws IOException {
        ProjectConfig config = project();

        JavaParameters.add(config, null, "RunChoices", "maxTries", TestValues.WHOLE_NUMBER,
                JavaValue.parse("5").orElseThrow(), "", Param.Changes.OUTSIDE_RUN, TestValues.GRAMMAR).orElseThrow();
        JavaParameters.add(config, null, "RunChoices", "rest", TestValues.WHOLE_NUMBER,
                JavaValue.parse("1").orElseThrow(), "", Param.Changes.OUTSIDE_RUN, TestValues.GRAMMAR).orElseThrow();

        String marker = Files.readString(own(config, "RefbotParam"));
        assertEquals(List.of("MAX_TRIES", "REST"), List.copyOf(BotMarker.constants(marker, "RefbotParam")), marker);
        String group = Files.readString(own(config, "RunChoices"));
        assertTrue(group.contains("@RefbotParam(RefbotParam.Id.MAX_TRIES)\n    public int maxTries()"), group);
        assertTrue(group.contains("@RefbotParam(RefbotParam.Id.REST)"), group);
        assertEquals(List.of(), BotMarks.check(config, null, List.of()));
    }

    @Test
    void methodRenameKeepsId() throws IOException {
        ProjectConfig config = project();
        JavaParameters.add(config, null, "RunChoices", "tries", TestValues.WHOLE_NUMBER,
                JavaValue.parse("5").orElseThrow(), "", Param.Changes.OUTSIDE_RUN, TestValues.GRAMMAR).orElseThrow();
        JavaParameter tries = JavaParameters.scan(config, null, TestValues.GRAMMAR).getFirst();

        JavaParameters.Outcome outcome = JavaParameters.declare(config, null, tries,
                ParameterRow.named("attempts", tries.row().typeName()).value(tries.row().value())
                        .category(tries.row().category()).build(),
                tries.form(), TestValues.GRAMMAR);

        String group = Files.readString(own(config, "RunChoices"));
        assertTrue(group.contains("@RefbotParam(RefbotParam.Id.TRIES)\n    public int attempts()"),
                outcome + "\n" + group);
        assertTrue(!group.contains("Migrate"), "a method rename writes no rule: " + group);
    }

    @Test
    void constantRenameMovesEveryMarkAndWritesRule() throws IOException {
        ProjectConfig config = project();
        JavaParameters.add(config, null, "RunChoices", "tries", TestValues.WHOLE_NUMBER,
                JavaValue.parse("5").orElseThrow(), "", Param.Changes.OUTSIDE_RUN, TestValues.GRAMMAR).orElseThrow();
        JavaParameter tries = JavaParameters.scan(config, null, TestValues.GRAMMAR).getFirst();

        assertEquals(Optional.empty(),BotMarks.renameId(config, null, tries, "ATTEMPTS"));

        assertTrue(Files.readString(own(config, "RunChoices")).contains("@RefbotParam(RefbotParam.Id.ATTEMPTS)"));
        String marker = Files.readString(own(config, "RefbotParam")).replaceAll("\\s+", " ");
        assertTrue(marker.contains("static Id TRIES() { return Id.ATTEMPTS; }"), marker);
        assertEquals(List.of(), BotMarks.check(config, null, List.of()));
    }

    @Test
    void marksEveryParameterOnce() throws IOException {
        ProjectConfig config = project();
        Path group = own(config, "RunChoices");
        Files.createDirectories(group.getParent());
        Files.writeString(group, """
                package com.refbot.params.bot;

                import com.botmaker.bot.params.Param;

                @Param
                public class RunChoices {
                    public int tries() { return 5; }
                    public String name() { return ""; }
                }
                """);
        assertEquals(ParamIds.Kind.UNMARKED, BotMarks.check(config, null, List.of()).getFirst().kind());

        assertEquals(List.of("Gave 2 parameters an id of RefbotParam."), BotMarks.markUnmarked(config, null));
        String once = Files.readString(group);
        assertTrue(once.contains("@RefbotParam(RefbotParam.Id.TRIES)") && once.contains("RefbotParam.Id.NAME"), once);
        assertEquals(List.of(), BotMarks.check(config, null, List.of()));

        assertEquals(List.of(), BotMarks.markUnmarked(config, null), "a second open changes nothing");
        assertEquals(once, Files.readString(group));
    }

    /** An older bot's rename rule in its group goes: a renamed parameter keeps its id. */
    @Test
    void anOlderGroupsRenameRuleIsRemoved() throws IOException {
        ProjectConfig config = project();
        Path group = own(config, "RunChoices");
        Files.createDirectories(group.getParent());
        Files.writeString(group, """
                package com.refbot.params.bot;

                import com.botmaker.bot.params.Param;
                import com.botmaker.plugin.api.meta.Migrate;

                @Param
                public class RunChoices {
                    public int attempts() { return 5; }

                    @Migrate(RunChoices.class)
                    static int tries(@Migrate.Self RunChoices self) { return self.attempts(); }
                }
                """);

        assertEquals(List.of("Removed the parameter rename rules of 1 group: a renamed parameter keeps its id.",
                "Gave 1 parameter an id of RefbotParam."), BotMarks.markUnmarked(config, null));

        String now = Files.readString(group);
        assertTrue(!now.contains("Migrate") && now.contains("RefbotParam.Id.ATTEMPTS"), now);
    }

    /** A rule's name is taken: a value stored under it follows the rule, so a new parameter gets another. */
    @Test
    void aNewIdAvoidsARenameRulesName() throws IOException {
        ProjectConfig config = project();
        JavaParameters.add(config, null, "RunChoices", "gold", TestValues.WHOLE_NUMBER,
                JavaValue.parse("5").orElseThrow(), "", Param.Changes.OUTSIDE_RUN, TestValues.GRAMMAR).orElseThrow();
        JavaParameter gold = JavaParameters.scan(config, null, TestValues.GRAMMAR).getFirst();
        assertEquals(Optional.empty(), BotMarks.renameId(config, null, gold, "COINS"));
        assertTrue(BotMarks.renameId(config, null, gold, "A.B").orElseThrow().contains("not a name"));

        JavaParameters.add(config, null, "Other", "gold", TestValues.WHOLE_NUMBER,
                JavaValue.parse("1").orElseThrow(), "", Param.Changes.OUTSIDE_RUN, TestValues.GRAMMAR).orElseThrow();

        assertTrue(Files.readString(own(config, "Other")).contains("RefbotParam.Id.GOLD_2"));
        assertEquals(List.of(), BotMarks.check(config, null, List.of()));
    }

    @Test
    void aRepeatedIdRefusesTheRun() throws IOException {
        ProjectConfig config = project();
        JavaParameters.add(config, null, "RunChoices", "tries", TestValues.WHOLE_NUMBER,
                JavaValue.parse("5").orElseThrow(), "", Param.Changes.OUTSIDE_RUN, TestValues.GRAMMAR).orElseThrow();
        JavaParameters.add(config, null, "RunChoices", "rest", TestValues.WHOLE_NUMBER,
                JavaValue.parse("1").orElseThrow(), "", Param.Changes.OUTSIDE_RUN, TestValues.GRAMMAR).orElseThrow();
        Path group = own(config, "RunChoices");
        Files.writeString(group, Files.readString(group).replace("Id.REST", "Id.TRIES"));

        List<ParamIds.Refusal> refused = BotMarks.check(config, null, List.of());

        assertEquals(List.of(ParamIds.Kind.SAME_ID), refused.stream().map(ParamIds.Refusal::kind).toList());
        assertTrue(BotMarks.refusal(refused).orElseThrow().startsWith("The bot's parameters cannot run: "));
    }

    private static Path own(ProjectConfig config, String name) {
        return config.parametersPackageDir().resolve(JavaParameterSource.BOT).resolve(name + ".java");
    }

    /** A bot {@code refbot} with a pom naming its coordinate, the owner of its ids. */
    private ProjectConfig project() throws IOException {
        ProjectConfig config = ProjectConfig.forProject("refbot", root);
        Files.createDirectories(config.mainPackageDir());
        Files.writeString(config.projectPath().resolve("pom.xml"), """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                    <modelVersion>4.0.0</modelVersion>
                    <groupId>com.example</groupId>
                    <artifactId>refbot</artifactId>
                    <version>1.0.0</version>
                </project>
                """);
        return config;
    }
}
