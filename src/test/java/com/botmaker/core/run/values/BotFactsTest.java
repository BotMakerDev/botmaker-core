// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run.values;

import com.botmaker.bot.Coordinate;
import com.botmaker.bot.params.Param;
import com.botmaker.bot.params.ParamKey;
import com.botmaker.core.plugin.HostFolders;
import com.botmaker.core.project.ProjectConfig;
import com.botmaker.core.project.params.BotMarks;
import com.botmaker.core.project.params.GroupName;
import com.botmaker.core.project.params.JavaParameters;
import com.botmaker.core.project.params.ParamDeclaration;
import com.botmaker.core.project.params.TestValues;
import com.botmaker.core.run.variant.RunVariants;
import com.botmaker.core.run.variant.Variants;
import com.botmaker.java.grammar.JavaValue;
import org.eclipse.jgit.api.Git;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Facts kept on this PC (plan {@code 2026-12-04-params-variants.md} phase 4): a fact a run read is in the private
 * project under its account's key, with its read time, and the next run with that account starts knowing it.
 */
class BotFactsTest {

    private static final List<String> PARAMS = List.of("com", "refbot", "params", "bot");
    private static final GroupName SEEN = new GroupName(PARAMS, "Seen");
    private static final GroupName CHOICES = new GroupName(PARAMS, "Choices");
    private static final Instant READ = Instant.parse("2026-12-04T10:15:30Z");

    @TempDir
    Path root;

    /** A groupId of this test's own: the values folder is under the fork's config, shared by every test of it. */
    private final String groupId = "com.example.f" + System.nanoTime();

    @Test
    void factSurvivesToNextRunSameAccount() throws Exception {
        ProjectConfig config = project();
        login(config, "\"ann\"");
        Variants.Base base = base(config);
        RunVariants.Start first = RunVariants.start(base, RunVariants.Values.ofClosed(config), List.of());
        assertEquals("0@", run(first.variant().classpath()), "nothing read yet");

        RunVariants.Kept r1 = RunVariants.Kept.all(config, first.facts());
        keepGold(config, r1, "42");
        r1.ended("Facts of run r1");

        RunVariants.Start next = RunVariants.start(base, RunVariants.Values.ofClosed(config), List.of());
        assertEquals("42@" + READ, run(next.variant().classpath()));
    }

    @Test
    void otherAccountDoesNotSeeIt() throws Exception {
        ProjectConfig config = project();
        login(config, "\"ann\"");
        Variants.Base base = base(config);
        RunVariants.Start ann = RunVariants.start(base, RunVariants.Values.ofClosed(config), List.of());
        keepGold(config, ann, "42");

        login(config, "\"bob\"");
        RunVariants.Start bob = RunVariants.start(base, RunVariants.Values.ofClosed(config), List.of());

        assertNotEquals(ann.facts().get(SEEN), bob.facts().get(SEEN));
        assertEquals("0@", run(bob.variant().classpath()));
    }

    @Test
    void keptAtCarriesReadTime() throws Exception {
        ProjectConfig config = project();
        RunVariants.Start first = RunVariants.start(base(config), RunVariants.Values.ofClosed(config), List.of());
        assertEquals(FactKey.DEFAULT, first.facts().get(SEEN), "no account: the default key");
        keepGold(config, first, "7");

        BotMarks.Declared declared = RunVariants.Values.ofClosed(config).declared();
        BotValues.Fact fact = values().facts(FactKey.DEFAULT, declared).values().iterator().next();

        assertEquals(new BotValues.Fact("7", READ), fact);
    }

    @Test
    void oneCommitPerRun() throws Exception {
        ProjectConfig config = project();
        login(config, "\"ann\"");
        RunVariants.Start first = RunVariants.start(base(config), RunVariants.Values.ofClosed(config), List.of());
        int before = commits();

        RunVariants.Kept r1 = RunVariants.Kept.all(config, first.facts());
        for (int gold = 1; gold <= 10; gold++) keepGold(config, r1, String.valueOf(gold));
        assertEquals(before, commits(), "a fact is written, not committed");
        r1.ended("Facts of run r1");

        assertEquals(before + 1, commits());
    }

    @Test
    void liveRunsFactsCommittedByTheLastEnd() throws Exception {
        ProjectConfig config = project();
        login(config, "\"ann\"");
        Variants.Base base = base(config);
        RunVariants.Kept r1 = RunVariants.Kept.all(config,
                RunVariants.start(base, RunVariants.Values.ofClosed(config), List.of()).facts());
        keepGold(config, r1, "42");
        int before = commits();

        RunVariants.Kept r2 = RunVariants.Kept.all(config,
                RunVariants.start(base, RunVariants.Values.ofClosed(config), List.of()).facts());
        assertEquals(before, commits(), "a start leaves a live run's facts alone");
        keepGold(config, r2, "43");
        r1.ended("Facts of run r1");
        assertEquals(before, commits(), "r2 still keeps facts");
        r2.ended("Facts of run r2");

        assertEquals(before + 1, commits());
    }

    @Test
    void valueAtItsDefaultKeysAsNone() throws Exception {
        ProjectConfig config = project();
        login(config, "\"\"");

        RunVariants.Start start = RunVariants.start(base(config), RunVariants.Values.ofClosed(config), List.of());

        assertEquals(FactKey.DEFAULT, start.facts().get(SEEN));
    }

    @Test
    void calledRunKeepsOnlyFacts() throws Exception {
        ProjectConfig config = project();
        RunVariants.Kept called = RunVariants.Kept.factsOnly(config,
                RunVariants.start(base(config), RunVariants.Values.ofClosed(config), List.of()).facts());
        BotMarks.Declared declared = RunVariants.Values.ofClosed(config).declared();

        keepGold(config, called, "5");
        assertTrue(called.keep(declared, Map.of(), key(declared, CHOICES, "login"), "\"eve\"", READ, "unused")
                .isPresent());
    }

    @Test
    void uncommittedFactCommittedNextRun() throws Exception {
        ProjectConfig config = project();
        login(config, "\"ann\"");
        Variants.Base base = base(config);
        RunVariants.Start first = RunVariants.start(base, RunVariants.Values.ofClosed(config), List.of());
        keepGold(config, first, "42");
        int before = commits();

        // The core stopped before the run's end: the next run's start commits what is on disk.
        RunVariants.Start next = RunVariants.start(base, RunVariants.Values.ofClosed(config), List.of());

        assertEquals(before + 1, commits());
        assertEquals("42@" + READ, run(next.variant().classpath()));
    }

    @Test
    void keyHasNoClaimValue() throws Exception {
        ProjectConfig config = project();
        login(config, "\"secret-ann\"");
        RunVariants.Start first = RunVariants.start(base(config), RunVariants.Values.ofClosed(config), List.of());
        keepGold(config, first, "42");

        FactKey key = first.facts().get(SEEN);
        assertNotEquals(FactKey.DEFAULT, key);
        assertTrue(Files.isDirectory(values().folder().resolve("facts").resolve(key.folderName())));
        try (Stream<Path> all = Files.walk(values().folder())) {
            all.forEach(path -> assertFalse(path.toString().contains("secret-ann"), path.toString()));
        }
    }

    private void keepGold(ProjectConfig config, RunVariants.Kept run, String gold) {
        BotMarks.Declared declared = RunVariants.Values.ofClosed(config).declared();
        assertEquals(Optional.empty(), run.keep(declared, Map.of(), key(declared, SEEN, "gold"), gold, READ, "unused"));
    }

    private static ParamKey key(BotMarks.Declared declared, GroupName group, String method) {
        return declared.at(group, method).orElseThrow().key();
    }

    /** A fact kept by a run this core does not know: one a core that stopped mid-run left. */
    private void keepGold(ProjectConfig config, RunVariants.Start start, String gold) {
        BotMarks.Declared declared = RunVariants.Values.ofClosed(config).declared();
        assertEquals(Optional.empty(), RunVariants.keep(config, declared, Map.of(), start.facts(),
                key(declared, SEEN, "gold"), gold, READ, "unused"));
    }

    private void login(ProjectConfig config, String java) {
        BotMarks.Declared declared = RunVariants.Values.ofClosed(config).declared();
        ParamDeclaration login = declared.parameters().stream().filter(each -> each.name().equals("login"))
                .findFirst().orElseThrow();
        assertEquals(Optional.empty(), values().write(login, java, "edit"), "the login is written");
    }

    private int commits() throws Exception {
        try (Git git = Git.open(values().folder().toFile())) {
            int count = 0;
            for (var ignored : git.log().call()) count++;
            return count;
        }
    }

    private BotValues values() {
        return BotValues.of(HostFolders.root(), Coordinate.of(groupId, "refbot"));
    }

    private static Variants.Base base(ProjectConfig config) throws IOException {
        return Variants.base(config.projectPath(), BotFactsTest::botApi);
    }

    /** bot-api's jar or classes: what the groups' marks compile against. */
    private static List<String> botApi(Path dir) throws IOException {
        try {
            return List.of(Path.of(Param.class.getProtectionDomain().getCodeSource().getLocation().toURI())
                    .toString());
        } catch (URISyntaxException e) {
            throw new IOException(e);
        }
    }

    /** What {@code com.refbot.Main} prints on {@code classpath}: the gold fact, {@code @}, and its read time. */
    private static String run(List<String> classpath) throws IOException, InterruptedException {
        Process java = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", String.join(File.pathSeparator, classpath), "com.refbot.Main").redirectErrorStream(true)
                .start();
        String said = new String(java.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
        assertTrue(java.waitFor(30, TimeUnit.SECONDS));
        return said;
    }

    /**
     * A bot {@code refbot} whose group {@code Choices} declares {@code login}, a String, and whose facts group
     * {@code Seen}, keyed by the String parameters, declares {@code gold}, an int.
     */
    private ProjectConfig project() throws IOException {
        ProjectConfig config = ProjectConfig.forProject("refbot", root.resolve("bot"));
        Path dir = config.projectPath();
        Files.createDirectories(config.mainPackageDir());
        Files.writeString(dir.resolve("pom.xml"), """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                    <modelVersion>4.0.0</modelVersion>
                    <groupId>%s</groupId>
                    <artifactId>refbot</artifactId>
                    <version>1.0.0</version>
                </project>
                """.formatted(groupId));
        Files.writeString(config.mainPackageDir().resolve("SeenFacts.java"), """
                package com.refbot;

                import com.botmaker.bot.params.Param;
                import java.lang.annotation.ElementType;
                import java.lang.annotation.Retention;
                import java.lang.annotation.RetentionPolicy;
                import java.lang.annotation.Target;

                @Retention(RetentionPolicy.RUNTIME)
                @Target(ElementType.TYPE)
                @Param.WrittenByRun
                @Param.KeyedBy(String.class)
                public @interface SeenFacts {}
                """);
        Files.writeString(config.mainPackageDir().resolve("Main.java"), """
                package com.refbot;

                import com.botmaker.bot.params.Param;
                import com.refbot.params.bot.Seen;
                import java.lang.reflect.Method;

                public class Main {
                    public static void main(String[] args) throws Exception {
                        Method gold = Seen.class.getDeclaredMethod("gold");
                        gold.setAccessible(true);
                        Param.Kept kept = gold.getAnnotation(Param.Kept.class);
                        System.out.println(gold.invoke(Seen.class.getDeclaredConstructor().newInstance()) + "@"
                                + (kept == null ? "" : kept.at()));
                    }
                }
                """);
        JavaParameters.add(config, null, "Choices", "login", TestValues.TEXT, JavaValue.parse("\"\"").orElseThrow(),
                "", Param.Changes.OUTSIDE_RUN, TestValues.GRAMMAR).orElseThrow();
        JavaParameters.add(config, null, "Seen", "gold", TestValues.WHOLE_NUMBER, JavaValue.parse("0").orElseThrow(),
                "", Param.Changes.DURING_RUN, TestValues.GRAMMAR).orElseThrow();
        Path seen = config.mainPackageDir().resolve("params").resolve("bot").resolve("Seen.java");
        String source = Files.readString(seen);
        // The fixture's facts mark, put on by hand: Studio writes a group's annotation, not this test's tools.
        Files.writeString(seen, source.replace("public class Seen", "@com.refbot.SeenFacts\npublic class Seen"));
        return ProjectConfig.forDirectory(dir);
    }
}
