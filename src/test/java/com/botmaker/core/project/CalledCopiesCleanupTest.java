// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.project;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What the copies of called bots' parameters left behind goes when the bot opens. */
class CalledCopiesCleanupTest {

    @Test
    void aLeftoverCopyAndLinksFileAreRemovedOnOpen(@TempDir Path bot) throws IOException {
        write(bot, "pom.xml", """
                <project><modelVersion>4.0.0</modelVersion><groupId>com.github.x</groupId><artifactId>A</artifactId>
                <version>1.0.0-SNAPSHOT</version></project>
                """);
        ProjectConfig config = ProjectConfig.forDirectory(bot);
        Path params = config.parametersPackageDir();
        Path links = config.mainPackageDir().resolve("calls/Links.java");
        write(bot, "starting-params/com_github_x/b/.called-bot", "com.github.x:B\n");
        write(bot, "starting-params/com_github_x/b/Google.java", "package p.params.com_github_x.b;\n");
        write(params, "com_github_x/b/Google.java", "package p.params.com_github_x.b;\n// mine\n");
        write(bot, "starting-params/com_github_p/q/Running.java", "package p.params.com_github_p.q;\n");
        write(links.getParent(), "Links.java", "package p.calls;\n\npublic final class Links {}\n");

        List<String> said = CalledCopies.clean(config);

        assertFalse(Files.exists(bot.resolve("starting-params/com_github_x")), said.toString());
        assertFalse(Files.exists(params.resolve("com_github_x")), "the private copy is gone");
        assertFalse(Files.exists(links), "Links.java is gone");
        assertTrue(Files.exists(bot.resolve("starting-params/com_github_p/q/Running.java")), "a plugin's group stays");
        List<Path> backed;
        try (Stream<Path> walk = Files.walk(bot.resolve(".botmaker/values-removed"))) {
            backed = walk.filter(Files::isRegularFile).toList();
        }
        // Both copies are backed up: a fresh clone has no params/, and its starting copy is all there is.
        assertTrue(backed.stream().anyMatch(p -> p.endsWith("starting-params/com_github_x/b/Google.java")),
                backed.toString());
        assertTrue(backed.stream().anyMatch(p -> p.endsWith("Links.java")), backed.toString());
        assertTrue(Files.readString(backed.stream().filter(p -> p.endsWith("params/com_github_x/b/Google.java")
                && !p.toString().contains("starting-params")).findFirst().orElseThrow()).contains("// mine"));
        assertEquals(2, said.size(), said.toString());
        assertEquals(List.of(), CalledCopies.clean(config), "a second open does nothing");
    }

    private static void write(Path bot, String relative, String text) throws IOException {
        Path file = bot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, text);
    }
}
