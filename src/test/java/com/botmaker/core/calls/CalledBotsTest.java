// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.calls;

import com.botmaker.bot.calls.CalledBot;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CalledBotsTest {

    private static final CalledBot B = CalledBot.from("com.github.x:B:1.0.0-SNAPSHOT");

    @Test
    void devModeFindsTheFolder(@TempDir Path root) throws Exception {
        Path a = BotFolders.folder(root, "com.github.x", "A", "a", "com.github.x:B:1.0.0-SNAPSHOT");
        Path b = BotFolders.folder(root, "com.github.x", "B", "b");

        CalledBots.Chain chain = CalledBots.resolve(a, true, BotFolders.places(root));

        assertEquals(List.of(new CalledBots.Linked(B, new CalledBots.Source.Folder(b), List.of())), chain.links());
    }

    @Test
    void readsCallProperties(@TempDir Path root) throws Exception {
        Path a = BotFolders.folder(root, "com.github.x", "A", "a",
                "com.github.x:Sign-In:0.1.0-SNAPSHOT", "com.github.x:Sign-In:0.2.0", "com.github.x:Farm:1.0");

        List<CalledBots.Link> links = CalledBots.links(a);

        assertEquals(List.of("FARM", "SIGN_IN", "SIGN_IN_0_2_0"), links.stream().map(CalledBots.Link::name).toList(),
                "by name");
        assertEquals(List.of("1.0", "0.1.0-SNAPSHOT", "0.2.0"), links.stream().map(CalledBots.Link::version).toList());
    }

    @Test
    void badPropertyIsSkipped(@TempDir Path root) throws Exception {
        Path a = BotFolders.folder(root, "com.github.x", "A", "a", "com.github.x:Farm:1.0");
        String pom = Files.readString(a.resolve("pom.xml")).replace("</properties>",
                "<botmaker.call.BROKEN>foo</botmaker.call.BROKEN>\n<botmaker.call.BLANK></botmaker.call.BLANK>\n"
                        + "<botmaker.call.lower>com.github.x:Farm:2.0</botmaker.call.lower>\n</properties>");
        Files.writeString(a.resolve("pom.xml"), pom);
        PrintStream err = System.err;
        ByteArrayOutputStream said = new ByteArrayOutputStream();
        System.setErr(new PrintStream(said, true, StandardCharsets.UTF_8));
        List<CalledBots.Link> links;
        try {
            links = CalledBots.links(a);
        } finally {
            System.setErr(err);
        }

        assertEquals(List.of("FARM"), links.stream().map(CalledBots.Link::name).toList());
        String words = said.toString(StandardCharsets.UTF_8);
        assertTrue(words.contains("botmaker.call.BROKEN is not groupId:artifactId:version"), words);
        assertTrue(words.contains("botmaker.call.BLANK"), words);
        assertTrue(words.contains("botmaker.call.lower"), words);
    }

    @Test
    void dependencyIsNoCallLink(@TempDir Path root) throws Exception {
        Path a = BotFolders.folder(root, "com.github.x", "A", "a");
        Files.writeString(a.resolve("pom.xml"), Files.readString(a.resolve("pom.xml")).replace("</project>", """
                  <dependencies>
                    <dependency>
                      <groupId>com.github.x</groupId>
                      <artifactId>B</artifactId>
                      <version>1.0</version>
                      <type>bmk</type>
                    </dependency>
                  </dependencies>
                </project>"""));

        assertEquals(List.of(), CalledBots.links(a));
        assertEquals(List.of(CalledBot.from("com.github.x:B:1.0")),
                CalledBots.libraryLinks(a).stream().map(CalledBots.Link::bot).toList(),
                "a library-bot's link is the dependency");
    }

    @Test
    void twoVersionsAreTwoCopies(@TempDir Path root) throws Exception {
        Path a = BotFolders.folder(root, "com.github.x", "A", "a", "com.github.x:B:1.0", "com.github.x:C:1.0");
        Path b1 = BotFolders.bmk(root, "com.github.x", "B", "1.0", "b");
        Path b2 = BotFolders.bmk(root, "com.github.x", "B", "2.0", "b");
        BotFolders.bmk(root, "com.github.x", "C", "1.0", "c", "com.github.x:B:2.0");

        CalledBots.Chain chain = CalledBots.resolve(a, false, BotFolders.places(root));

        List<CalledBots.Linked> bots = chain.bots();
        assertEquals(List.of("com.github.x:B:1.0", "com.github.x:C:1.0", "com.github.x:B:2.0"),
                bots.stream().map(l -> l.bot().toString()).toList(), "no nearest-wins: each version is a copy");
        assertEquals(new CalledBots.Source.Bmk(b1), bots.getFirst().source());
        assertEquals(new CalledBots.Source.Bmk(b2), bots.get(2).source());
        CalledBots.Linked c = chain.links().get(1);
        assertEquals(List.of("2.0"), c.calls().stream().map(CalledBots.Linked::version).toList(),
                "C's link to B keeps its own version");
    }

    @Test
    void outsideDevModeASnapshotIsNotAFolder(@TempDir Path root) throws Exception {
        Path a = BotFolders.folder(root, "com.github.x", "A", "a", "com.github.x:B:1.0.0-SNAPSHOT");
        BotFolders.folder(root, "com.github.x", "B", "b");

        CalledBots.Source source = CalledBots.resolve(a, false, BotFolders.places(root)).links().getFirst().source();

        CalledBots.Source.Missing missing = assertInstanceOf(CalledBots.Source.Missing.class, source);
        assertTrue(missing.why().contains("dev mode"), missing.why());
    }

    @Test
    void aCycleEndsTheWalk(@TempDir Path root) throws Exception {
        Path a = BotFolders.folder(root, "com.github.x", "A", "a", "com.github.x:B:1.0.0-SNAPSHOT");
        BotFolders.folder(root, "com.github.x", "B", "b", "com.github.x:A:1.0.0-SNAPSHOT", "com.github.x:C:1.0");
        BotFolders.bmk(root, "com.github.x", "C", "1.0", "c", "com.github.x:B:1.0.0-SNAPSHOT");

        CalledBots.Chain chain = CalledBots.resolve(a, true, BotFolders.places(root));

        assertEquals(List.of("com.github.x:B:1.0.0-SNAPSHOT", "com.github.x:C:1.0"),
                chain.bots().stream().map(l -> l.bot().toString()).toList());
    }
}
