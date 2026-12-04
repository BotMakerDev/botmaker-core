// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A called bot's compile for calls (plan {@code 2026-11-29-bot-calls-local.md} phase 7). */
class SideRunnerLockTest {

    @TempDir
    Path dir;

    @Test
    void twoCallsCompileOnce() throws Exception {
        bot("one");
        int before = SideRunner.CALL_COMPILES.get();
        Callable<SideRunner.CallBuild> build = () -> SideRunner.buildForCall(dir, folder -> List.of());
        List<Future<SideRunner.CallBuild>> builds;
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            builds = pool.invokeAll(List.of(build, build));
        }
        assertEquals(builds.get(0).get().classes(), builds.get(1).get().classes());
        assertEquals(1, SideRunner.CALL_COMPILES.get() - before);
        assertTrue(Files.isRegularFile(builds.get(0).get().classes().resolve("com/bot/Main.class")));
    }

    @Test
    void aCallNeverTouchesTheFoldersOwnCompileOrItsDeclarations() throws Exception {
        bot("one");
        Path params = dir.resolve("src/main/java/com/bot/params/bot/Login.java");
        Files.createDirectories(params.getParent());
        // A declaration is the bot's own Java: compiled with it, and left as it is.
        String declaration = "package com.bot.params.bot;\nclass Login { }\n";
        Files.writeString(params, declaration);
        SideRunner.CallBuild build = SideRunner.buildForCall(dir, folder -> List.of());
        assertFalse(Files.exists(dir.resolve("target/classes")), "target/classes is the folder's own");
        assertEquals(declaration, Files.readString(params));
        assertTrue(Files.isRegularFile(build.classes().resolve("com/bot/params/bot/Login.class")));
        assertTrue(build.classes().startsWith(dir.resolve("target").resolve(SideRunner.CALL_BUILDS)));
    }

    @Test
    void anEditedSourceIsCompiledAgainBesideTheOldBuild() throws Exception {
        bot("one");
        Path first = SideRunner.buildForCall(dir, folder -> List.of()).classes();
        bot("two");
        Path second = SideRunner.buildForCall(dir, folder -> List.of()).classes();
        assertNotEquals(first, second);
        assertTrue(Files.isDirectory(first), "a run on the old build keeps its classes");
    }

    @Test
    void aBuildALiveCallRunsOnIsNeverPruned() throws Exception {
        bot("one");
        Path first = SideRunner.buildForCall(dir, folder -> List.of()).classes().getParent();
        CompletableFuture<Void> callEnds = new CompletableFuture<>();
        SideRunner.keep(first, callEnds);
        Files.setLastModifiedTime(first.resolve("built"), FileTime.from(Instant.now().minus(Duration.ofDays(2))));
        bot("two");
        SideRunner.buildForCall(dir, folder -> List.of());
        assertTrue(Files.isDirectory(first), "a call two days long still loads its classes");

        callEnds.complete(null);
        bot("three");
        SideRunner.buildForCall(dir, folder -> List.of());
        assertFalse(Files.exists(first), "once it ended, an old build goes");
    }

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

                public class Main {
                    public static void main(String[] args) {
                        System.out.println("%s");
                    }
                }
                """.formatted(word));
    }
}
