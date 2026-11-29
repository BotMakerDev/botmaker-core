// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.calls;

import com.botmaker.bot.calls.CallResult;
import com.botmaker.bot.calls.CalledBot;
import com.botmaker.bot.calls.Calls;
import com.botmaker.core.run.claims.HeldRun;
import com.botmaker.core.run.claims.RunRegistry;
import com.botmaker.plugin.api.run.CallHandle;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.OutputStream;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A plugin's call of a bot (plan {@code 2026-11-29-bot-calls-local.md} phase 8), in real JVMs. */
class HostCallsTest {

    private static final String GROUP = "com.github.x";
    private static final CalledBot CALLEE = CalledBot.from(GROUP + ":callee");

    @TempDir
    Path root;

    @Test
    void aPluginCallsALinkedBot() throws Exception {
        Path callee = callee("java.nio.file.Files.writeString(java.nio.file.Path.of(\"seen.txt\"), "
                + "new Login().name() + \" \" + new Login().tries());\n");
        RunRegistry registry = registry();
        CallHandle call = calls(plugin(GROUP + ":callee:1.0.0-SNAPSHOT"), registry)
                .start(CALLEE, Map.of("name", "from-plugin", "Login.tries", 3), List.of());
        CallResult result = call.ended().toCompletableFuture().get(60, TimeUnit.SECONDS);
        assertInstanceOf(CallResult.Done.class, result, result.words());
        assertEquals("from-plugin 3", Files.readString(callee.resolve("seen.txt")));
        assertTrue(registry.live().isEmpty(), "the call does not stay live");
    }

    @Test
    void anUnlinkedBotIsRefused() throws Exception {
        callee("");
        IOException refused = assertThrows(IOException.class,
                () -> calls(plugin(), registry()).start(CALLEE, Map.of(), List.of()));
        assertTrue(refused.getMessage().contains("not a bot this plugin links"), refused.getMessage());
    }

    @Test
    void anUnknownValueIsRefused() throws Exception {
        callee("");
        HostCalls calls = calls(plugin(GROUP + ":callee:1.0.0-SNAPSHOT"), registry());
        IOException unknown = assertThrows(IOException.class,
                () -> calls.start(CALLEE, Map.of("nope", "x"), List.of()));
        assertEquals("callee has no parameter nope", unknown.getMessage());
        IOException wrongType = assertThrows(IOException.class,
                () -> calls.start(CALLEE, Map.of("name", 3), List.of()));
        assertEquals("name of callee does not take a Integer", wrongType.getMessage());
        IOException twice = assertThrows(IOException.class,
                () -> calls.start(CALLEE, Map.of("name", "a", "Login.name", "b"), List.of()));
        assertEquals("Login.name of callee is given twice", twice.getMessage());
        Map<String, Object> nothing = new HashMap<>();
        nothing.put("name", null);
        assertThrows(IOException.class, () -> calls.start(CALLEE, nothing, List.of()));
    }

    @Test
    void aTakenClaimLeavesNothingLive() throws Exception {
        callee("");
        RunRegistry registry = registry();
        try (HeldRun other = HeldRun.open(registry, "other").orElseThrow()) {
            assertTrue(registry.claim(other.runId(), "desk:1"));
            IOException taken = assertThrows(IOException.class,
                    () -> calls(plugin(GROUP + ":callee:1.0.0-SNAPSHOT"), registry)
                            .start(CALLEE, Map.of(), List.of("desk:1")));
            assertEquals("desk:1 is held by another run", taken.getMessage());
            assertEquals(List.of(other.runId()), registry.live().stream().map(RunRegistry.LiveRun::runId).toList(),
                    "the refused call left no entry");
        }
    }

    @Test
    void thePluginDoesNotWait() throws Exception {
        callee("Thread.sleep(60_000);\n");
        RunRegistry registry = registry();
        CallHandle call = calls(plugin(GROUP + ":callee:1.0.0-SNAPSHOT"), registry)
                .start(CALLEE, Map.of(), List.of("desk:1"));
        assertFalse(call.ended().toCompletableFuture().isDone(), "start answers before the call ends");
        assertTrue(registry.live().stream().anyMatch(run -> run.runId().equals(call.runId())
                && run.parent().isEmpty() && run.claims().contains("desk:1")), registry.live().toString());
        try (HeldRun other = HeldRun.open(registry, "other").orElseThrow()) {
            assertFalse(registry.claim(other.runId(), "desk:1"), "the call holds its claim alone");
        }
        call.stop();
        CallResult result = call.ended().toCompletableFuture().get(30, TimeUnit.SECONDS);
        assertInstanceOf(CallResult.Stopped.class, result, result.words());
        assertTrue(registry.live().isEmpty(), "a stopped call frees its claims");
    }

    private Path callee(String body) throws IOException {
        Path dir = BotFolders.folder(root, GROUP, "callee", "callee");
        Files.writeString(dir.resolve("src/main/java/com/callee/Main.java"), """
                package com.callee;

                import com.callee.params.bot.Login;

                public class Main {
                    public static void main(String[] args) throws Exception {
                        %s
                    }
                }
                """.formatted(body));
        Path group = dir.resolve("starting-params/bot/Login.java");
        Files.createDirectories(group.getParent());
        Files.writeString(group, """
                package com.callee.params.bot;

                import com.botmaker.bot.params.Param;

                @Param
                public class Login {
                    public String name() {
                        return "starter";
                    }

                    public int tries() {
                        return 1;
                    }
                }
                """);
        return dir;
    }

    /** A plugin jar whose declaring pom links each {@code groupId:artifactId:version}. */
    private Path plugin(String... links) throws IOException {
        StringBuilder deps = new StringBuilder();
        for (String link : links) {
            String[] p = link.split(":");
            deps.append("<dependency><groupId>%s</groupId><artifactId>%s</artifactId><version>%s</version>"
                    .formatted(p[0], p[1], p[2])).append("<type>bmk</type></dependency>");
        }
        String pom = """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>com.github.x</groupId>
                  <artifactId>plugin</artifactId>
                  <version>1.0.0-SNAPSHOT</version>
                  <properties><botmaker.plugin>com.x.ThePlugin</botmaker.plugin></properties>
                  <dependencies>%s</dependencies>
                </project>
                """.formatted(deps);
        Path jar = root.resolve("plugin.jar");
        try (OutputStream out = Files.newOutputStream(jar); ZipOutputStream zip = new ZipOutputStream(out)) {
            zip.putNextEntry(new ZipEntry("META-INF/maven/com.github.x/plugin/pom.xml"));
            zip.write(pom.getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        return jar;
    }

    private HostCalls calls(Path jar, RunRegistry registry) {
        return new HostCalls(() -> Optional.of(jar), BotFolders.places(root), this::libraries, registry);
    }

    private RunRegistry registry() {
        return new RunRegistry(root.resolve("live"), RunRegistry.Alive.PROCESSES);
    }

    private List<String> libraries(Path dir) {
        try {
            return List.of(Path.of(Calls.class.getProtectionDomain().getCodeSource().getLocation().toURI())
                    .toString());
        } catch (URISyntaxException e) {
            throw new IllegalStateException(e);
        }
    }
}
