// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.calls;

import com.botmaker.bot.calls.CalledBot;
import com.botmaker.core.project.UserLibrary;
import com.botmaker.core.services.MavenService;
import org.apache.maven.model.Dependency;
import org.apache.maven.model.Model;
import org.apache.maven.model.io.xpp3.MavenXpp3Reader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CallLinksTest {

    @Test
    void aLinkExcludesEverything(@TempDir Path root) throws Exception {
        Path a = BotFolders.folder(root, "com.github.x", "A", "a");
        BotFolders.folder(root, "com.github.x", "B", "b");

        CallLinks.Outcome outcome = CallLinks.link(a, CalledBot.from("com.github.x:B"), "1.0.0-SNAPSHOT", true,
                BotFolders.places(root));

        assertEquals(new CallLinks.Outcome.Linked(true), outcome);
        Model pom;
        try (Reader in = Files.newBufferedReader(a.resolve("pom.xml"))) {
            pom = new MavenXpp3Reader().read(in);
        }
        Dependency link = pom.getDependencies().getFirst();
        assertEquals("bmk", link.getType());
        assertEquals(List.of("*:*"), link.getExclusions().stream()
                .map(x -> x.getGroupId() + ":" + x.getArtifactId()).toList());
        assertEquals(List.of(), MavenService.readUserLibraries(a), "a called bot is no library");
        assertEquals(List.of(), MavenService.readDeclaredLibraries(a), "nor a plugin");
        MavenService.writeUserLibraries(a, List.of(new UserLibrary("org.example", "lib", "1.0")));
        assertEquals(1, MavenService.readBotLinks(a).size(), "Manage Libraries keeps the bots it calls");
        assertEquals(new CallLinks.Outcome.Linked(false), CallLinks.link(a, CalledBot.from("com.github.x:B"),
                "1.0.0-SNAPSHOT", true, BotFolders.places(root)));
        assertTrue(CallLinks.unlink(a, CalledBot.from("com.github.x:B")));
        assertEquals(List.of(), MavenService.readBotLinks(a));
    }

    @Test
    void selfCycleSamePackageRefused(@TempDir Path root) throws Exception {
        Path a = BotFolders.folder(root, "com.github.x", "A", "a");
        BotFolders.folder(root, "com.github.x", "B", "b", "com.github.x:A:1.0.0-SNAPSHOT");
        BotFolders.folder(root, "com.github.x", "Twin", "a");
        String pom = Files.readString(a.resolve("pom.xml"));

        assertRefused("cannot call itself", CallLinks.link(a, CalledBot.from("com.github.x:A"), "1.0.0-SNAPSHOT",
                true, BotFolders.places(root)));
        assertRefused("B already calls A", CallLinks.link(a, CalledBot.from("com.github.x:B"), "1.0.0-SNAPSHOT",
                true, BotFolders.places(root)));
        assertRefused("same base package", CallLinks.link(a, CalledBot.from("com.github.x:Twin"), "1.0.0-SNAPSHOT",
                true, BotFolders.places(root)));
        assertEquals(pom, Files.readString(a.resolve("pom.xml")), "a refusal writes nothing");
    }

    @Test
    void aLinkNobodyServesIsRefused(@TempDir Path root) throws Exception {
        Path a = BotFolders.folder(root, "com.github.x", "A", "a");

        assertRefused("nobody serves com.github.x:Gone 1.0.0", CallLinks.link(a, CalledBot.from("com.github.x:Gone"),
                "1.0.0", false, BotFolders.places(root)));
        assertEquals(List.of(), MavenService.readBotLinks(a));
    }

    private static void assertRefused(String words, CallLinks.Outcome outcome) {
        CallLinks.Outcome.Refused refused = assertInstanceOf(CallLinks.Outcome.Refused.class, outcome);
        assertTrue(refused.why().contains(words), refused.why());
    }
}
