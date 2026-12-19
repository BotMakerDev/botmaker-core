// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
package com.botmaker.core.server;

import com.botmaker.cli.PluginEngine;
import com.botmaker.core.edit.EditResult;
import com.botmaker.core.event.CoreEvent;
import com.botmaker.core.project.StudioProjectSettings;
import com.botmaker.core.services.MavenService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A plugin project tried in a bot (plan {@code 2026-12-19-plugin-project.md} phase 8). */
class PluginTryTest {

    private static final String PLUGIN = "com.example:greeter-plugin";

    /** A library and its plugin at {@code 1.1.0-SNAPSHOT}. */
    private static Path repository(Path parent) throws IOException {
        Path repo = Files.createDirectories(parent.resolve("greeter-repo"));
        Files.writeString(repo.resolve("pom.xml"), pom("greeter-parent", "pom",
                "<modules><module>greeter</module><module>greeter-plugin</module></modules>"));
        Files.createDirectories(repo.resolve("greeter"));
        Files.writeString(repo.resolve("greeter/pom.xml"), pom("greeter", "jar", ""));
        Files.createDirectories(repo.resolve("greeter-plugin/src/main/java"));
        Files.writeString(repo.resolve("greeter-plugin/pom.xml"), pom("greeter-plugin", "jar",
                "<properties><botmaker.plugin>example.GreeterPlugin</botmaker.plugin></properties>"));
        return repo;
    }

    /** A bot pinning the released plugin {@code 1.0.0} through a property, dev mode off. */
    private static Path bot(Path parent) throws IOException {
        Path bot = Files.createDirectories(parent.resolve("Farm"));
        Files.writeString(bot.resolve("pom.xml"), "<project xmlns=\"http://maven.apache.org/POM/4.0.0\">"
                + "<modelVersion>4.0.0</modelVersion><groupId>me</groupId><artifactId>farm</artifactId>"
                + "<version>0.1.0</version><properties><greeter.version>1.0.0</greeter.version></properties>"
                + "<dependencies><dependency><groupId>com.example</groupId><artifactId>greeter-plugin</artifactId>"
                + "<version>${greeter.version}</version></dependency></dependencies></project>");
        return bot;
    }

    private static String pom(String artifactId, String packaging, String more) {
        return "<project xmlns=\"http://maven.apache.org/POM/4.0.0\"><modelVersion>4.0.0</modelVersion>"
                + "<groupId>com.example</groupId><artifactId>" + artifactId + "</artifactId>"
                + "<version>1.1.0-SNAPSHOT</version><packaging>" + packaging + "</packaging>" + more + "</project>";
    }

    private static Optional<String> pin(Path bot) {
        return MavenService.readDependencyVersion(bot, "com.example", "greeter-plugin");
    }

    @Test
    void aTryOnAReleasedPinTurnsDevModeOnWithTheLocalPinThenPutsBothBack(@TempDir Path dir) throws IOException {
        Path repo = repository(dir);
        Path bot = bot(dir);
        List<Path> installed = new CopyOnWriteArrayList<>();
        PluginTry trying = PluginTry.begin(repo, bot, r -> {
            installed.add(r);
            return Optional.empty();
        });
        assertEquals(List.of(repo), installed, "the repository installed first");
        assertEquals("1.1.0-SNAPSHOT", pin(bot).orElseThrow(), "the local build pinned");
        assertTrue(StudioProjectSettings.devModeIn(bot), "dev mode on");
        assertTrue(Files.readString(bot.resolve("pom.xml")).contains("${greeter.version}"), "the property moved");
        assertTrue(trying.said().contains("it pinned 1.0.0 with dev mode off"), trying::said);

        trying.end();
        assertEquals("1.0.0", pin(bot).orElseThrow(), "the pin put back");
        assertFalse(StudioProjectSettings.devModeIn(bot), "dev mode off again");
    }

    @Test
    void aPinTheUserMovedDuringTheTryStaysTheirs(@TempDir Path dir) throws IOException {
        Path repo = repository(dir);
        Path bot = bot(dir);
        PluginTry trying = PluginTry.begin(repo, bot, r -> Optional.empty());
        MavenService.setDependencyVersions(bot, Map.of(PLUGIN, "1.2.0"));
        trying.end();
        assertEquals("1.2.0", pin(bot).orElseThrow(), "the user's move kept");
        assertFalse(StudioProjectSettings.devModeIn(bot), "dev mode put back all the same");
    }

    @Test
    void aBotOnDevModeAlreadyKeepsIt(@TempDir Path dir) throws IOException {
        Path repo = repository(dir);
        Path bot = bot(dir);
        Path studio = bot.resolve(".botmaker");
        StudioProjectSettings.read(studio).withDevMode(true).write(studio);
        PluginTry.begin(repo, bot, r -> Optional.empty()).end();
        assertTrue(StudioProjectSettings.devModeIn(bot), "dev mode as it was");
    }

    @Test
    void aBotThatDoesNotUseThePluginOrAFailedInstallChangesNothing(@TempDir Path dir) throws IOException {
        Path repo = repository(dir);
        Path bot = bot(dir);
        String before = Files.readString(bot.resolve("pom.xml"));
        IllegalArgumentException failed = assertThrows(IllegalArgumentException.class,
                () -> PluginTry.begin(repo, bot, r -> Optional.of("the plugin did not build")));
        assertTrue(failed.getMessage().contains("did not build"), failed::getMessage);
        assertEquals(before, Files.readString(bot.resolve("pom.xml")), "the pom untouched");
        assertFalse(StudioProjectSettings.devModeIn(bot), "dev mode untouched");

        Path other = Files.createDirectories(dir.resolve("Other"));
        Files.writeString(other.resolve("pom.xml"), "<project xmlns=\"http://maven.apache.org/POM/4.0.0\">"
                + "<modelVersion>4.0.0</modelVersion><groupId>me</groupId><artifactId>other</artifactId>"
                + "<version>0.1.0</version></project>");
        IllegalArgumentException unused = assertThrows(IllegalArgumentException.class,
                () -> PluginTry.begin(repo, other, r -> Optional.empty()));
        assertTrue(unused.getMessage().contains("does not use " + PLUGIN), unused::getMessage);
        assertThrows(IllegalArgumentException.class, () -> PluginTry.begin(repo, repo, r -> Optional.empty()),
                "a plugin is no bot to try in");
    }

    @Test
    void theOpenPluginTellsItsTryAndPutsItBackWhenClosed(@TempDir Path dir) throws Exception {
        Path repo = repository(dir);
        Path bot = bot(dir);
        PluginEngine engine = new PluginEngine(folder -> {
            throw new IOException("the plugin does not compile:\n[ERROR] nothing here");
        });
        List<CoreEvent.PluginViewed> told = new CopyOnWriteArrayList<>();
        List<Path> reloaded = new CopyOnWriteArrayList<>();
        try (OpenPlugin open = OpenPlugin.open(repo, engine)) {
            open.watch("c1", event -> told.add((CoreEvent.PluginViewed) event));
            assertEquals("", told.getLast().trying());

            EditResult started = open.tryIn(Optional.of(bot), r -> Optional.empty(), reloaded::add);
            assertTrue(started instanceof EditResult.Accepted, started::toString);
            assertEquals(bot.toString(), told.getLast().trying(), "the window hears the try's bot");
            assertTrue(told.getLast().said().getFirst().startsWith("Farm loads " + PLUGIN), () -> told.getLast().said().toString());
            assertEquals(List.of(bot), reloaded, "the bot reloaded on its new pin");
            assertEquals("1.1.0-SNAPSHOT", pin(bot).orElseThrow());
        }
        assertEquals("1.0.0", pin(bot).orElseThrow(), "closing the plugin put the pin back");
        assertFalse(StudioProjectSettings.devModeIn(bot));
        assertEquals(List.of(bot, bot), reloaded, "and reloaded the bot");
    }

    @Test
    void leavingTheTryPutsItBack(@TempDir Path dir) throws Exception {
        Path repo = repository(dir);
        Path bot = bot(dir);
        PluginEngine engine = new PluginEngine(folder -> {
            throw new IOException("the plugin does not compile:\n[ERROR] nothing here");
        });
        try (OpenPlugin open = OpenPlugin.open(repo, engine)) {
            open.tryIn(Optional.of(bot), r -> Optional.empty(), b -> { });
            EditResult left = open.tryIn(Optional.empty(), r -> Optional.empty(), b -> { });
            assertTrue(left instanceof EditResult.Accepted, left::toString);
            assertEquals("1.0.0", pin(bot).orElseThrow());
            EditResult refused = open.tryIn(Optional.of(repo), r -> Optional.empty(), b -> { });
            assertTrue(refused instanceof EditResult.Refused r && r.reason().contains("no bot"), refused::toString);
        }
    }
}
