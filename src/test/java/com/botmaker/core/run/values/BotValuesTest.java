// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run.values;

import com.botmaker.bot.Coordinate;
import com.botmaker.core.TestSources;
import com.botmaker.java.index.BotIndex;
import com.botmaker.bot.params.Param;
import com.botmaker.bot.params.ParamKey;
import com.botmaker.core.project.ProjectConfig;
import com.botmaker.core.project.params.BotMarks;
import com.botmaker.core.project.params.GroupName;
import com.botmaker.core.project.params.JavaParameter;
import com.botmaker.core.project.params.JavaParameterSource;
import com.botmaker.core.project.params.JavaParameters;
import com.botmaker.core.project.params.ParamDeclaration;
import com.botmaker.core.project.params.TestValues;
import com.botmaker.core.project.vcs.ProjectVcs;
import com.botmaker.java.grammar.JavaValue;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A bot's values on this PC: only what the user changed, by id, each change a commit, refitted without loss. */
class BotValuesTest {

    private static final ParamKey TRIES = new ParamKey(Coordinate.of("com.example", "refbot"), "TRIES");

    @TempDir
    Path root;

    @Test
    void untouchedHasNoBody() throws IOException {
        project("tries");
        BotValues values = values();

        assertEquals(Optional.empty(), values.body(TRIES));
        assertFalse(Files.exists(values.folder()), "reading makes nothing");
    }

    @Test
    void writeIsOneCommit() throws IOException {
        ProjectConfig config = project("tries");
        BotValues values = values();
        values.write(declared(config, TRIES), "7", "Set tries").ifPresent(why -> {
            throw new AssertionError(why);
        });
        int before = new ProjectVcs(values.folder()).history().size();

        assertEquals(Optional.empty(), values.write(declared(config, TRIES), "9", "Set tries"));

        assertEquals(Optional.of("9"), values.body(TRIES));
        assertEquals(before + 1, new ProjectVcs(values.folder()).history().size());
        assertTrue(Files.readString(values.folder().resolve("src/main/java/com/refbot/params/bot/RunChoices.java"))
                .contains("@RefbotParam(RefbotParam.Id.TRIES)"));
    }

    /** A window showing the values asks this to see a change another client made, an identity's too. */
    @Test
    void aWriteFromElsewhereShowsInWrittenAt() throws IOException {
        ProjectConfig config = project("tries");
        BotValues values = values();
        assertEquals(Map.of(), values.writtenAt(), "no value given yet");

        assertEquals(Optional.empty(), values().write(declared(config, TRIES), "9", "Set tries"));
        var once = values.writtenAt();
        assertFalse(once.isEmpty());
        assertEquals(once, values.writtenAt(), "nothing written in between");

        assertEquals(Optional.empty(),
                values().identity("a".repeat(24)).write(declared(config, TRIES), "7", "Set tries for alice"));
        assertFalse(once.equals(values.writtenAt()));
    }

    /** A picker on a phone writes over the value it was drawn from, never over one the computer set meanwhile. */
    @Test
    void replaceWritesOverWhatWasSeenOnly() throws IOException {
        ProjectConfig config = project("tries");
        BotValues values = values();
        ParamDeclaration tries = declared(config, TRIES);
        JavaValue nine = JavaValue.parse("9").orElseThrow();

        assertEquals(replaced(Optional.empty(), "9"),
                values.replace(tries, Optional.empty(), nine, "Set tries from the phone"));
        assertEquals(Optional.of("9"), values.body(TRIES), "seen following the default, and it still did");
        assertTrue(Files.exists(values.folder().resolve(".lock")), "the first value is under the file lock too");
        assertEquals(replaced(Optional.empty(), "10"), values.replace(tries, Optional.of("9"),
                JavaValue.parse("10").orElseThrow(), "Set tries from the phone"));
        assertEquals(Optional.of("10"), values.body(TRIES));

        assertEquals(Optional.empty(), values().write(tries, "7", "Set tries"));
        var last = new ProjectVcs(values.folder()).history().getFirst();
        for (Optional<String> seen : List.of(Optional.<String>empty(), Optional.of("10"))) {
            assertEquals(new BotValues.Replaced(Optional.of(BotValues.CHANGED_MEANWHILE), seen),
                    values.replace(tries, seen, nine, "Set tries from the phone"));
        }
        assertEquals("It was changed on the computer meanwhile.", BotValues.CHANGED_MEANWHILE);
        assertEquals(Optional.of("7"), values.body(TRIES));
        assertEquals(last, new ProjectVcs(values.folder()).history().getFirst(), "a refusal commits nothing");

        values.forget(TRIES, "Reset tries");
        assertEquals(replaced(Optional.of(BotValues.CHANGED_MEANWHILE), "7"),
                values.replace(tries, Optional.of("7"), nine, "Set tries from the phone"), "put back meanwhile");
        assertEquals(Optional.empty(), values.body(TRIES));
    }

    private static BotValues.Replaced replaced(Optional<String> refused, String seen) {
        return new BotValues.Replaced(refused, Optional.of(seen));
    }

    @Test
    void notAValueIsRefused() throws IOException {
        ProjectConfig config = project("tries");

        assertTrue(values().write(declared(config, TRIES), "1 +", "Set tries").isPresent());
    }

    @Test
    void identityValuesAreApartAndInTheBotsHistory() throws IOException {
        ProjectConfig config = project("tries");
        BotValues values = values();
        BotValues alice = values.identity("a".repeat(24));

        assertEquals(Optional.empty(), alice.write(declared(config, TRIES), "9", "Set tries for alice"));

        assertEquals(Optional.of("9"), alice.body(TRIES));
        assertEquals(Optional.empty(), values.body(TRIES), "this PC's values do not see an identity's");
        assertEquals(Optional.empty(), values.identity("b".repeat(24)).body(TRIES));
        assertEquals(values.folder().resolve(BotValues.IDENTITY).resolve("a".repeat(24)), alice.folder());
        assertTrue(new ProjectVcs(values.folder()).history().stream()
                        .anyMatch(each -> each.message().contains("alice")),
                "an identity's edit is a commit of the bot's values");
    }

    /** A plugin published under a new coordinate keeps the values its marks hold (2026-12-19, decision 6). */
    @Test
    void marksOfARenamedOwnerReadAsItsCoordinateNowOnceAndForAll() throws IOException {
        ProjectConfig config = project("tries");
        BotValues values = values();
        BotValues alice = values.identity("a".repeat(24));
        assertEquals(Optional.empty(), values.write(declared(config, TRIES), "7", "Set tries"));
        assertEquals(Optional.empty(), alice.write(declared(config, TRIES), "9", "Set tries for alice"));
        Coordinate now = Coordinate.of("com.example.refbot", "refbot-plugin");
        ParamKey moved = new ParamKey(now, "TRIES");

        assertEquals(Optional.empty(), values.followRenamed(Map.of(TRIES.owner(), now), "Followed"));

        assertEquals(Optional.empty(), values.body(TRIES));
        assertEquals(Optional.of("7"), values.body(moved));
        assertEquals(Optional.of("9"), alice.body(moved), "an identity's marks follow too");
        int after = new ProjectVcs(values.folder()).history().size();
        assertEquals(Optional.empty(), values.followRenamed(Map.of(TRIES.owner(), now), "Followed"));
        assertEquals(after, new ProjectVcs(values.folder()).history().size(), "a second follow writes nothing");
    }

    @Test
    void anIdentityIsAHashNeverAName() {
        BotValues values = values();

        assertThrows(IllegalArgumentException.class, () -> values.identity("alice"));
        assertThrows(IllegalArgumentException.class, () -> values.identity("../" + "a".repeat(21)));
        assertThrows(IllegalStateException.class, () -> values.identity("a".repeat(24)).identity("b".repeat(24)));
    }

    @Test
    void undoRestores() throws IOException {
        ProjectConfig config = project("tries");
        BotValues values = values();
        values.write(declared(config, TRIES), "7", "Set tries");
        values.write(declared(config, TRIES), "9", "Set tries");

        values.history().undo();

        assertEquals(Optional.of("7"), values.body(TRIES));
    }

    @Test
    void forgetFollowsTheDefault() throws IOException {
        ProjectConfig config = project("tries");
        BotValues values = values();
        values.write(declared(config, TRIES), "7", "Set tries");

        values.forget(TRIES, "Reset tries");

        assertEquals(Optional.empty(), values.body(TRIES));
    }

    @Test
    void refitKeepsGoneIdAsOrphan() throws IOException {
        ProjectConfig config = project("tries", "rest");
        BotValues values = values();
        values.write(declared(config, TRIES), "7", "Set tries");
        dropTries(config);

        BotValues.Refit refit = values.refit(BotMarks.declared(config, null, List.of()));

        assertEquals(List.of(TRIES), refit.orphaned());
        assertEquals(Optional.empty(), values.body(TRIES));
        assertEquals(List.of(new BotValues.Orphan(TRIES,
                new GroupName(List.of("com", "refbot", "params", "bot"), "RunChoices"), "tries", "7",
                BotValues.Reason.NO_KEY)), values.orphans());
    }

    @Test
    void refitRetypedBecomesOrphan() throws IOException {
        ProjectConfig config = project("tries");
        BotValues values = values();
        values.write(declared(config, TRIES), "7", "Set tries");
        Path group = own(config, "RunChoices");
        Files.writeString(group, Files.readString(group).replace("public int tries()", "public String tries()")
                .replace("return 5;", "return \"5\";"));

        values.refit(BotMarks.declared(config, null, List.of()));

        assertEquals(BotValues.Reason.SHAPE, values.orphans().getFirst().reason());
        assertEquals(Optional.empty(), values.body(TRIES));
    }

    @Test
    void methodMovedToOtherGroupFollows() throws IOException {
        ProjectConfig config = project("tries");
        BotValues values = values();
        values.write(declared(config, TRIES), "7", "Set tries");
        Path group = own(config, "RunChoices");
        String moved = Files.readString(group).replace("class RunChoices", "class Other")
                .replace("int tries()", "int attempts()");
        Files.delete(group);
        Files.writeString(own(config, "Other"), moved);

        BotValues.Refit refit = values.refit(BotMarks.declared(config, null, List.of()));

        assertEquals(List.of(TRIES), refit.moved());
        assertEquals(Optional.of("7"), values.body(TRIES));
        Path stored = values.folder().resolve("src/main/java/com/refbot/params/bot");
        assertTrue(Files.readString(stored.resolve("Other.java")).contains("int attempts()"));
        assertFalse(Files.exists(stored.resolve("RunChoices.java")));
    }

    @Test
    void renamedParameterKeepsEdit() throws IOException {
        ProjectConfig config = project("tries");
        BotValues values = values();
        values.write(declared(config, TRIES), "7", "Set tries");
        JavaParameter tries = JavaParameters.scan(config, null, TestValues.GRAMMAR).getFirst();
        assertEquals(Optional.empty(), BotMarks.renameId(config, null, tries, "ATTEMPTS"));

        values.refit(BotMarks.declared(config, null, List.of()));

        ParamKey attempts = new ParamKey(TRIES.owner(), "ATTEMPTS");
        assertEquals(Optional.of("7"), values.body(attempts));
        assertEquals(List.of(), values.orphans());
    }

    @Test
    void matchOrphanWritesTarget() throws IOException {
        ProjectConfig config = project("tries", "rest");
        BotValues values = values();
        values.write(declared(config, TRIES), "7", "Set tries");
        dropTries(config);
        values.refit(BotMarks.declared(config, null, List.of()));
        ParamKey rest = new ParamKey(TRIES.owner(), "REST");

        assertEquals(Optional.empty(), values.match(values.orphans().getFirst(), declared(config, rest), "Matched"));

        assertEquals(Optional.of("7"), values.body(rest));
        assertEquals(List.of(), values.orphans());
    }

    /** Two orphans of one id (retyped, then gone): discarding one keeps the other. */
    @Test
    void discardTakesOneOrphanOfAnId() throws IOException {
        ProjectConfig config = project("tries");
        BotValues values = values();
        values.write(declared(config, TRIES), "7", "Set tries");
        Path group = own(config, "RunChoices");
        Files.writeString(group, Files.readString(group).replace("public int tries()", "public String tries()")
                .replace("return 5;", "return \"5\";"));
        values.refit(BotMarks.declared(config, null, List.of()));
        values.write(declared(config, TRIES), "\"x\"", "Set tries");
        dropTries(config);
        values.refit(BotMarks.declared(config, null, List.of()));
        assertEquals(2, values.orphans().size(), values.orphans().toString());

        BotValues.Orphan shape = values.orphans().stream()
                .filter(each -> each.reason() == BotValues.Reason.SHAPE).findFirst().orElseThrow();
        assertEquals(Optional.empty(), values.discard(shape, "Discarded"));

        assertEquals(List.of(BotValues.Reason.NO_KEY), values.orphans().stream().map(BotValues.Orphan::reason).toList());
    }

    @Test
    void aRenameInTheBotReachesTheValuesThatSpellIt() throws IOException {
        ProjectConfig config = project("tries");
        Path sourceRoot = config.projectPath().resolve("src/main/java");
        Path way = config.parametersPackageDir().resolve(JavaParameterSource.BOT).resolve("Way.java");
        Files.writeString(way, "package com.refbot.params.bot;\n\npublic enum Way { TAP, AUTH }\n");
        BotValues values = values();
        assertEquals(Optional.empty(), values.write(declared(config, TRIES), "Way.AUTH.ordinal()", "Set tries"));
        Map<Path, String> sources = new LinkedHashMap<>();
        try (Stream<Path> walk = Files.walk(sourceRoot)) {
            for (Path file : walk.filter(path -> path.toString().endsWith(".java")).toList()) {
                sources.put(file, Files.readString(file));
            }
        }
        BotIndex index = BotIndex.uncached(sources, TestSources.contractAndBotApi(), sourceRoot);
        int before = new ProjectVcs(values.folder()).history().size();

        assertTrue(ValueRenames.plan(values, index, way, sources.get(way).indexOf("TAP"), "YES").rewrites().isEmpty(),
                "a name the values never use owes them nothing");
        ValueRenames.Pending pending = ValueRenames.plan(values, index, way, sources.get(way).indexOf("AUTH"), "PHONE");

        assertEquals(Optional.empty(), pending.apply());
        assertEquals(Optional.of("Way.PHONE.ordinal()"), values.body(TRIES));
        assertEquals(before + 1, new ProjectVcs(values.folder()).history().size());
    }

    private BotValues values() {
        return BotValues.of(root.resolve("config"), TRIES.owner());
    }

    private static ParamDeclaration declared(ProjectConfig config, ParamKey key) {
        return BotMarks.declared(config, null, List.of()).parameters().stream()
                .filter(each -> each.key().equals(key)).findFirst().orElseThrow();
    }

    /** The id TRIES gone from the bot: {@code tries} loses its mark. */
    private static void dropTries(ProjectConfig config) throws IOException {
        Path group = own(config, "RunChoices");
        Files.writeString(group, Files.readString(group).replace("@RefbotParam(RefbotParam.Id.TRIES)", ""));
    }

    private static Path own(ProjectConfig config, String name) {
        return config.parametersPackageDir().resolve(JavaParameterSource.BOT).resolve(name + ".java");
    }

    /** A bot {@code refbot} whose group {@code RunChoices} declares {@code methods}, each an int marked by the bot. */
    private ProjectConfig project(String... methods) throws IOException {
        Path bot = root.resolve("bot");
        ProjectConfig config = ProjectConfig.forProject("refbot", bot);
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
