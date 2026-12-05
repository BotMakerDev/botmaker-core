// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run.values;

import com.botmaker.bot.Coordinate;
import com.botmaker.bot.params.Param;
import com.botmaker.core.plugin.HostFolders;
import com.botmaker.core.project.ProjectConfig;
import com.botmaker.core.project.params.BotMarks;
import com.botmaker.core.project.params.GroupName;
import com.botmaker.core.project.params.JavaParameters;
import com.botmaker.core.project.params.ParamDeclaration;
import com.botmaker.core.project.params.TestValues;
import com.botmaker.core.run.claims.PoolSources;
import com.botmaker.core.run.locks.ScopeKey;
import com.botmaker.core.run.locks.TakenLock;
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
 * Facts kept by scope (plan {@code 2026-12-04-params-variants.md} phase 5e): a run files what it read in the folder of
 * its group's scope, owned when the run holds that scope alone, shared otherwise, and the next run of that scope starts
 * knowing it.
 */
class FactScopesTest {

    private static final List<String> PARAMS = List.of("com", "refbot", "params", "bot");
    private static final GroupName SEEN = new GroupName(PARAMS, "Seen");
    private static final GroupName CHOICES = new GroupName(PARAMS, "Choices");
    private static final Instant READ = Instant.parse("2026-12-04T10:15:30Z");
    private static final String AXIS = "com.refbot.Axis";

    @TempDir
    Path root;

    /** A groupId of this test's own: the facts folder is under the fork's config, shared by every test of it. */
    private final String groupId = "com.example.f" + System.nanoTime();

    @Test
    void factSurvivesToNextRunOfItsWorld() throws Exception {
        ProjectConfig config = project();
        Variants.Base base = base(config);
        RunVariants.Start first = start(config, base, shared("w1"));
        assertEquals("0@", run(first.variant().classpath()), "nothing read yet");
        assertFalse(first.facts().get(SEEN).owned());

        RunVariants.Kept r1 = RunVariants.Kept.all(config, first.facts());
        keepGold(config, r1, "42");
        r1.ended("Facts of run r1");

        assertEquals("42@" + READ, run(start(config, base, shared("w1")).variant().classpath()));
        RunVariants.Start other = start(config, base, shared("w2"));
        assertNotEquals(first.facts().get(SEEN), other.facts().get(SEEN));
        assertEquals("0@", run(other.variant().classpath()), "another world knows nothing of it");
    }

    @Test
    void ownedCommitsOnlyItsScope() throws Exception {
        ProjectConfig config = project();
        Variants.Base base = base(config);
        RunVariants.Start one = start(config, base, owned("w1"));
        RunVariants.Start two = start(config, base, owned("w2"));
        assertTrue(one.facts().get(SEEN).owned());
        RunVariants.Kept r1 = RunVariants.Kept.all(config, one.facts());
        RunVariants.Kept r2 = RunVariants.Kept.all(config, two.facts());
        keepGold(config, r1, "1");
        keepGold(config, r2, "2");
        int before = commits();

        r1.ended("Facts of run r1");
        assertEquals(before + 1, commits());
        assertFalse(clean(), "r2's facts wait for r2's end");
        r2.ended("Facts of run r2");

        assertEquals(before + 2, commits());
        assertTrue(clean());
    }

    @Test
    void oneCommitPerRun() throws Exception {
        ProjectConfig config = project();
        RunVariants.Kept r1 = RunVariants.Kept.all(config, start(config, base(config), owned("w1")).facts());
        keepGold(config, r1, "0");
        int before = commits();
        for (int gold = 1; gold <= 10; gold++) keepGold(config, r1, String.valueOf(gold));
        assertEquals(before, commits(), "a fact is written, not committed");

        r1.ended("Facts of run r1");

        assertEquals(before + 1, commits());
    }

    @Test
    void sharedNewestReadingWins() throws Exception {
        ProjectConfig config = project();
        FactScope scope = start(config, base(config), shared("w1")).facts().get(SEEN);
        BotMarks.Declared declared = RunVariants.Values.ofClosed(config).declared();
        FactStore store = FactStore.of(HostFolders.root(), bot());

        assertEquals(Optional.empty(), store.keep(scope, gold(declared), "42", READ.plusSeconds(60)));
        assertEquals(Optional.empty(), store.keep(scope, gold(declared), "41", READ), "an older reading is dropped");

        assertEquals(new FactStore.Fact("42", READ.plusSeconds(60)),
                store.facts(scope.folder(), declared).get(gold(declared).key()));
        assertEquals(Optional.empty(), store.keep(scope, gold(declared), "43", READ.plusSeconds(120)));
        assertEquals("43", store.facts(scope.folder(), declared).get(gold(declared).key()).java());
    }

    @Test
    void ownedLeftoverCommittedByNextStartOfItsScope() throws Exception {
        ProjectConfig config = project();
        Variants.Base base = base(config);
        RunVariants.Start first = start(config, base, owned("w1"));
        BotMarks.Declared declared = RunVariants.Values.ofClosed(config).declared();
        // The core stopped before the run's end: what it wrote is on disk, uncommitted.
        assertEquals(Optional.empty(), RunVariants.keep(config, declared, Map.of(), first.facts(),
                gold(declared).key(), "42", READ, "unused"));
        int before = commits();

        RunVariants.Start next = start(config, base, owned("w1"));

        assertEquals(before + 1, commits());
        assertTrue(clean());
        assertEquals("42@" + READ, run(next.variant().classpath()));
    }

    @Test
    void folderIsAKeyedHashOfTheScope() throws Exception {
        ProjectConfig config = project();
        RunVariants.Start first = start(config, base(config), shared("secret-world"));
        keepGold(config, RunVariants.Kept.all(config, first.facts()), "42");

        String folder = first.facts().get(SEEN).folder();
        assertTrue(Files.isDirectory(FactStore.folder(HostFolders.root(), bot()).resolve(folder)));
        try (Stream<Path> all = Files.walk(FactStore.folder(HostFolders.root(), bot()))) {
            all.forEach(path -> assertFalse(path.toString().contains("secret-world"), path.toString()));
        }
        ScopeKey scope = new ScopeKey(List.of(new ScopeKey.Part(AXIS, "WORLD", "secret-world")));
        assertEquals(folder, ScopeHash.of(HostFolders.root()).of(scope));
        assertNotEquals(folder, ScopeHash.of(root.resolve("another-pc")).of(scope), "another PC's secret");
    }

    @Test
    void calledRunKeepsOnlyFacts() throws Exception {
        ProjectConfig config = project();
        RunVariants.Kept called = RunVariants.Kept.factsOnly(config,
                start(config, base(config), shared("w1")).facts());
        BotMarks.Declared declared = RunVariants.Values.ofClosed(config).declared();

        keepGold(config, called, "5");
        assertTrue(called.keep(declared, Map.of(), declared.at(CHOICES, "login").orElseThrow().key(), "\"eve\"",
                READ, "unused").isPresent());
    }

    @Test
    void aRunHoldingNoLockOwnsNothingAndCommitsNoOthersFacts() throws Exception {
        ProjectConfig config = project();
        Variants.Base base = base(config);
        RunVariants.Kept live = RunVariants.Kept.all(config, start(config, base, owned("w1")).facts());
        keepGold(config, live, "42");
        int before = commits();

        // A debug run or a try of the same world while the owner runs: it holds no lock.
        RunVariants.Start debug = start(config, base, RunVariants.Facts.unheld(session("w1")));

        assertFalse(debug.facts().get(SEEN).owned());
        assertEquals(before, commits(), "the live run's facts wait for its end");
        live.ended("Facts of the live run");
        assertEquals(before + 1, commits());
    }

    @Test
    void aStaleForgetLeavesANewerSharedReading() throws Exception {
        ProjectConfig config = project();
        FactScope scope = start(config, base(config), shared("w1")).facts().get(SEEN);
        BotMarks.Declared declared = RunVariants.Values.ofClosed(config).declared();
        FactStore store = FactStore.of(HostFolders.root(), bot());
        assertEquals(Optional.empty(), store.keep(scope, gold(declared), "42", READ.plusSeconds(60)));

        assertEquals(Optional.empty(), store.forget(scope, gold(declared).key(), READ));
        assertEquals("42", store.facts(scope.folder(), declared).get(gold(declared).key()).java());
        assertEquals(Optional.empty(), store.forget(scope, gold(declared).key(), READ.plusSeconds(120)));
        assertTrue(store.facts(scope.folder(), declared).isEmpty());
    }

    @Test
    void aBotWithNoPluginKeepsFactsToo() throws Exception {
        ProjectConfig config = project();
        Variants.Base base = base(config);
        RunVariants.Start first = RunVariants.start(base, RunVariants.Values.ofClosed(config), List.of());
        RunVariants.Kept run = RunVariants.Kept.all(config, first.facts());
        keepGold(config, run, "9");
        run.ended("Facts of a plain run");

        assertEquals("9@" + READ,
                run(RunVariants.start(base, RunVariants.Values.ofClosed(config), List.of()).variant().classpath()));
    }

    /** A run of {@code world} holding nothing: its facts there are shared. */
    private static RunVariants.Facts shared(String world) {
        return RunVariants.Facts.held(new PoolSources.Start(world(world), List.of()));
    }

    /** A run of {@code world} holding its session alone: its facts there are its own. */
    private static RunVariants.Facts owned(String world) {
        return RunVariants.Facts.held(session(world));
    }

    private static PoolSources.Start session(String world) {
        return new PoolSources.Start(world(world), List.of(new TakenLock(world(world), 1)));
    }

    private static ScopeKey world(String world) {
        return new ScopeKey(List.of(new ScopeKey.Part(AXIS, "WORLD", world)));
    }

    private static RunVariants.Start start(ProjectConfig config, Variants.Base base, RunVariants.Facts facts)
            throws IOException {
        return RunVariants.start(base, RunVariants.Values.ofClosed(config), List.of(), facts);
    }

    private static void keepGold(ProjectConfig config, RunVariants.Kept run, String gold) {
        BotMarks.Declared declared = RunVariants.Values.ofClosed(config).declared();
        assertEquals(Optional.empty(), run.keep(declared, Map.of(), gold(declared).key(), gold, READ, "unused"));
    }

    private static ParamDeclaration gold(BotMarks.Declared declared) {
        return declared.at(SEEN, "gold").orElseThrow();
    }

    private Coordinate bot() {
        return Coordinate.of(groupId, "refbot");
    }

    private int commits() throws Exception {
        try (Git git = Git.open(FactStore.folder(HostFolders.root(), bot()).toFile())) {
            int count = 0;
            for (var ignored : git.log().call()) count++;
            return count;
        }
    }

    private boolean clean() throws Exception {
        try (Git git = Git.open(FactStore.folder(HostFolders.root(), bot()).toFile())) {
            return git.status().call().isClean();
        }
    }

    private static Variants.Base base(ProjectConfig config) throws IOException {
        return Variants.base(config.projectPath(), FactScopesTest::botApi);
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
     * {@code Seen}, marked bot-api's {@code @Facts} naming no key type, declares {@code gold}, an int.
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
        Files.writeString(seen, source.replace("public class Seen",
                "@com.botmaker.bot.params.Facts(scope = {})\npublic class Seen"));
        return ProjectConfig.forDirectory(dir);
    }
}
