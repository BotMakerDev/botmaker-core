// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run.variant;

import com.botmaker.core.project.ProjectConfig;
import com.botmaker.core.project.params.GroupName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A bot's base, compiled once per source hash, and its variants over it (plan {@code 2026-12-04-params-variants.md} phase 2). */
class VariantsTest {

    private static final GroupName GROUP = new GroupName(List.of("com", "bot", "params", "bot"), "Choices");
    private static final Variants.Libraries NONE = folder -> List.of();

    @TempDir
    Path dir;

    @Test
    void variantShadowsDefault() throws Exception {
        bot("one");
        Variants.Base base = Variants.base(dir, NONE);

        Variants.Variant variant = Variants.variant(base, Map.of(GROUP, choices("9")));

        assertEquals("5", run(base.classpath()));
        assertEquals("9", run(variant.classpath()));
        assertFalse(Files.exists(variant.classes().resolve("com/bot/Main.class")), "only the groups are compiled");
    }

    @Test
    void sameValuesCompileOnce() throws Exception {
        bot("one");
        Variants.Base base = Variants.base(dir, NONE);
        int before = Variants.COMPILES.get();

        Path first = Variants.variant(base, Map.of(GROUP, choices("9"))).classes();
        Path second = Variants.variant(base, Map.of(GROUP, choices("9"))).classes();
        Path other = Variants.variant(base, Map.of(GROUP, choices("8"))).classes();

        assertEquals(first, second);
        assertNotEquals(first, other);
        assertEquals(2, Variants.COMPILES.get() - before);
    }

    @Test
    void concurrentSameValuesCompileOnce() throws Exception {
        bot("one");
        Variants.Base base = Variants.base(dir, NONE);
        int before = Variants.COMPILES.get();
        Callable<Variants.Variant> start = () -> Variants.variant(base, Map.of(GROUP, choices("9")));
        List<Future<Variants.Variant>> started;
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            started = pool.invokeAll(List.of(start, start));
        }
        assertEquals(started.get(0).get().classes(), started.get(1).get().classes());
        assertEquals(1, Variants.COMPILES.get() - before);
    }

    @Test
    void noValuesIsTheBase() throws Exception {
        bot("one");
        Variants.Base base = Variants.base(dir, NONE);

        Variants.Variant variant = Variants.variant(base, Map.of());

        assertEquals(base.classes(), variant.classes());
        assertEquals(base.classpath(), variant.classpath());
    }

    @Test
    void baseCompiledOncePerSourceHash() throws Exception {
        bot("one");
        int before = Variants.COMPILES.get();
        Callable<Variants.Base> build = () -> Variants.base(dir, NONE);
        List<Future<Variants.Base>> builds;
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            builds = pool.invokeAll(List.of(build, build));
        }
        assertEquals(builds.get(0).get().classes(), builds.get(1).get().classes());
        assertEquals(1, Variants.COMPILES.get() - before);
        assertTrue(Files.isRegularFile(builds.get(0).get().classes().resolve("com/bot/Main.class")));
    }

    @Test
    void aBaseNeverTouchesTheFoldersOwnCompileOrItsDeclarations() throws Exception {
        bot("one");
        Path params = dir.resolve("src/main/java/com/bot/params/bot/Choices.java");
        String declaration = Files.readString(params);
        Variants.Base base = Variants.base(dir, NONE);
        assertFalse(Files.exists(dir.resolve("target/classes")), "target/classes is the folder's own");
        assertEquals(declaration, Files.readString(params));
        assertTrue(Files.isRegularFile(base.classes().resolve("com/bot/params/bot/Choices.class")));
        assertTrue(base.classes().startsWith(dir.resolve("target").resolve(Variants.FOLDER)));
    }

    @Test
    void anEditedSourceIsCompiledAgainBesideTheOldBase() throws Exception {
        bot("one");
        Path first = Variants.base(dir, NONE).classes();
        bot("two");
        Path second = Variants.base(dir, NONE).classes();
        assertNotEquals(first, second);
        assertTrue(Files.isDirectory(first), "a run on the old base keeps its classes");
    }

    @Test
    void pruneKeepsLiveVariant() throws Exception {
        bot("one");
        Variants.Variant live = Variants.variant(Variants.base(dir, NONE), Map.of(GROUP, choices("9")));
        CompletableFuture<Void> runEnds = new CompletableFuture<>();
        Variants.use(live, runEnds);
        for (Path folder : List.of(live.folder(), live.base().folder())) {
            Files.setLastModifiedTime(folder.resolve("built"), FileTime.from(Instant.now().minus(Duration.ofDays(2))));
        }
        bot("two");
        Variants.base(dir, NONE);
        assertTrue(Files.isDirectory(live.folder()), "a run two days long still loads its variant");
        assertTrue(Files.isDirectory(live.base().folder()), "and its base");

        runEnds.complete(null);
        bot("three");
        Variants.base(dir, NONE);
        assertFalse(Files.exists(live.folder()), "once it ended, an old variant goes");
        assertFalse(Files.exists(live.base().folder()));
    }

    @Test
    void badBodyNamesParameter() throws Exception {
        bot("one");
        Variants.Base base = Variants.base(dir, NONE);

        IOException refused = assertThrows(IOException.class,
                () -> Variants.variant(base, Map.of(GROUP, choices("\"many\""))));

        assertTrue(refused.getMessage().contains("Choices.java"), refused.getMessage());
        assertTrue(refused.getMessage().contains(dir.getFileName().toString()), refused.getMessage());
    }

    @Test
    void theSourcesAreEveryFileOfTheBotDeclarationsIncluded() throws IOException {
        bot("one");
        List<Path> sources = Variants.sources(ProjectConfig.forDirectory(dir)).stream()
                .map(source -> Path.of(source).getFileName()).sorted().toList();
        assertEquals(List.of(Path.of("Choices.java"), Path.of("Main.java")), sources);
    }

    /** What {@code com.bot.Main} prints on {@code classpath}. */
    private String run(List<String> classpath) throws IOException, InterruptedException {
        Process java = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", String.join(File.pathSeparator, classpath), "com.bot.Main").redirectErrorStream(true).start();
        String said = new String(java.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
        assertTrue(java.waitFor(30, TimeUnit.SECONDS));
        return said;
    }

    private static String choices(String tries) {
        return """
                package com.bot.params.bot;

                public class Choices {
                    public int tries() { return %s; }
                }
                """.formatted(tries);
    }

    /** A bot whose {@code Main} prints {@code Choices.tries()}, 5 by default, after {@code word}. */
    private void bot(String word) throws IOException {
        Files.writeString(dir.resolve("pom.xml"), """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>g</groupId>
                  <artifactId>bot</artifactId>
                  <version>1.0.0-SNAPSHOT</version>
                </project>
                """);
        Path main = dir.resolve("src/main/java/com/bot/Main.java");
        Files.createDirectories(main.getParent());
        Files.writeString(main, """
                package com.bot;

                import com.bot.params.bot.Choices;

                public class Main {
                    public static void main(String[] args) {
                        // %s
                        System.out.println(new Choices().tries());
                    }
                }
                """.formatted(word));
        Path params = dir.resolve("src/main/java/com/bot/params/bot/Choices.java");
        Files.createDirectories(params.getParent());
        Files.writeString(params, choices("5"));
    }
}
