// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
package com.botmaker.core.server;

import com.botmaker.cli.PluginEngine;
import com.botmaker.cli.project.Poms;
import com.botmaker.core.edit.EditResult;
import com.botmaker.core.event.CoreEvent;
import com.botmaker.core.project.ProjectConfig;
import com.botmaker.core.project.StudioProjectSettings;
import com.botmaker.core.services.MavenService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A plugin's showcase bot (plan {@code 2026-12-19-plugin-window-guidance.md} phase 7). */
class ShowcasesTest {

    private static final Poms.Dependency GREETER =
            new Poms.Dependency("com.example", "greeter-plugin", "1.1.0-SNAPSHOT", null);

    @Test
    void aShowcaseIsMadeOnceThenReusedAtThePluginsNewVersion(@TempDir Path dir) throws IOException {
        Showcases showcases = new Showcases(dir.resolve("showcases"));
        Showcases.Ready made = showcases.ready(GREETER);
        Path folder = dir.resolve("showcases/com.example/greeter-plugin");
        assertEquals(folder, made.folder());
        assertTrue(made.made(), "made on first use");
        assertEquals("1.1.0-SNAPSHOT", MavenService.readDependencyVersion(folder, "com.example", "greeter-plugin")
                .orElseThrow(), "the plugin's local build pinned");
        assertTrue(StudioProjectSettings.devModeIn(folder), "dev mode on");
        assertTrue(Files.isDirectory(folder.resolve(".git")), "a git project of this PC");
        String looks = Files.readString(ShowcaseFill.looksFile(folder));
        assertTrue(looks.contains("package com.showcase;") && looks.contains("public static void main"), looks);
        assertEquals("com.showcase", ProjectConfig.forDirectory(folder).mainPackage(), "the package read off main");

        assertTrue(showcases.ready(GREETER).made(), "new until a fill wrote its declared values");
        Showcases.markFilled(folder);
        Showcases.Ready again = showcases.ready(new Poms.Dependency("com.example", "greeter-plugin", "1.2.0-SNAPSHOT", null));
        assertFalse(again.made(), "a second use reuses it");
        assertEquals("1.2.0-SNAPSHOT", MavenService.readDependencyVersion(folder, "com.example", "greeter-plugin")
                .orElseThrow(), "its pin follows the plugin's version");
    }

    /** The open plugin installs, makes and binds its showcase, and tells the view with its folder. */
    @Test
    void theOpenPluginTellsItsShowcaseAndRefusesAReleasedVersion(@TempDir Path dir) throws Exception {
        Path repo = repository(dir, "1.1.0-SNAPSHOT");
        PluginEngine engine = new PluginEngine(folder -> {
            throw new IOException("not built in this test");
        });
        List<CoreEvent.PluginViewed> told = new CopyOnWriteArrayList<>();
        List<Showcases.Ready> bound = new CopyOnWriteArrayList<>();
        List<Path> installed = new CopyOnWriteArrayList<>();
        PluginTry.Installer installer = r -> {
            installed.add(r);
            return Optional.empty();
        };
        Showcases showcases = new Showcases(dir.resolve("showcases"));
        try (OpenPlugin open = OpenPlugin.open(repo, engine)) {
            AutoCloseable watching = open.watch("c1", event -> {
                if (event instanceof CoreEvent.PluginViewed viewed) told.add(viewed);
            });
            assertEquals("", told.getLast().showcase(), "no showcase before the tab asks");
            EditResult first = open.showcase(showcases, installer, ready -> {
                bound.add(ready);
                Showcases.markFilled(ready.folder());
                return List.of("Left out of the showcase: a step: why");
            });
            assertTrue(first instanceof EditResult.Accepted, first::toString);
            Path folder = dir.resolve("showcases/com.example/greeter-plugin");
            assertEquals(folder.toString(), told.getLast().showcase());
            assertEquals(List.of("Left out of the showcase: a step: why"), told.getLast().said());
            assertEquals(List.of(repo), installed, "installed first");
            assertTrue(bound.getFirst().made());

            open.showcase(showcases, installer, ready -> {
                bound.add(ready);
                return List.of();
            });
            assertFalse(bound.getLast().made(), "the second ask reuses it");
            watching.close();
        }

        Path released = repository(Files.createDirectories(dir.resolve("released")), "1.0.0");
        try (OpenPlugin open = OpenPlugin.open(released, engine)) {
            EditResult refused = open.showcase(showcases, installer, ready -> List.of());
            assertTrue(refused instanceof EditResult.Refused r && r.reason().contains("no -SNAPSHOT"),
                    refused::toString);
        }
    }

    /** A library and its plugin at {@code version}. */
    private static Path repository(Path parent, String version) throws IOException {
        Path repo = Files.createDirectories(parent.resolve("greeter-repo"));
        Files.writeString(repo.resolve("pom.xml"), pom("greeter-parent", version, "pom",
                "<modules><module>greeter</module><module>greeter-plugin</module></modules>"));
        Files.createDirectories(repo.resolve("greeter"));
        Files.writeString(repo.resolve("greeter/pom.xml"), pom("greeter", version, "jar", ""));
        Files.createDirectories(repo.resolve("greeter-plugin/src/main/java"));
        Files.writeString(repo.resolve("greeter-plugin/pom.xml"), pom("greeter-plugin", version, "jar",
                "<properties><botmaker.plugin>example.GreeterPlugin</botmaker.plugin></properties>"));
        return repo;
    }

    private static String pom(String artifactId, String version, String packaging, String more) {
        return "<project xmlns=\"http://maven.apache.org/POM/4.0.0\"><modelVersion>4.0.0</modelVersion>"
                + "<groupId>com.example</groupId><artifactId>" + artifactId + "</artifactId>"
                + "<version>" + version + "</version><packaging>" + packaging + "</packaging>" + more + "</project>";
    }
}
