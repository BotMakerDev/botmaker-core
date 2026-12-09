// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.calls;

import com.botmaker.bot.calls.CalledBot;
import com.botmaker.core.project.UserLibrary;
import com.botmaker.core.services.MavenService;
import org.apache.maven.model.Model;
import org.apache.maven.model.io.xpp3.MavenXpp3Reader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CallLinksTest {

    private static final String SNAPSHOT = "1.0.0-SNAPSHOT";
    private static final CalledBot B = CalledBot.from("com.github.x:B:" + SNAPSHOT);

    @Test
    void aLinkIsAProperty(@TempDir Path root) throws Exception {
        Path a = BotFolders.folder(root, "com.github.x", "A", "a");
        BotFolders.folder(root, "com.github.x", "B", "b");

        assertEquals(new CallLinks.Outcome.Linked(true), link(a, root, B, Optional.empty()));

        Model pom = pom(a);
        assertEquals("com.github.x:B:" + SNAPSHOT, pom.getProperties().getProperty("botmaker.call.B"));
        assertEquals(List.of(), pom.getDependencies(), "nothing of B reaches the classpath");
        assertEquals(List.of(), MavenService.readUserLibraries(a), "a called bot is no library");
        MavenService.writeUserLibraries(a, List.of(new UserLibrary("org.example", "lib", "1.0")));
        assertEquals(List.of("B"), names(a), "Manage Libraries keeps the bots it calls");
        assertEquals(new CallLinks.Outcome.Linked(false), link(a, root, B, Optional.empty()));
    }

    @Test
    void secondCopyLinks(@TempDir Path root) throws Exception {
        Path a = BotFolders.folder(root, "com.github.x", "A", "a");
        BotFolders.folder(root, "com.github.x", "B", "b");
        BotFolders.bmk(root, "com.github.x", "B", "0.1.0", "b");

        assertEquals(new CallLinks.Outcome.Linked(true), link(a, root, B, Optional.empty()));
        assertEquals(new CallLinks.Outcome.Linked(true),
                link(a, root, CalledBot.from("com.github.x:B:0.1.0"), Optional.empty()));

        assertEquals(Map.of("B", B, "B_0_1_0", CalledBot.from("com.github.x:B:0.1.0")),
                Map.ofEntries(CalledBots.links(a).stream().map(l -> Map.entry(l.name(), l.bot()))
                        .toArray(Map.Entry[]::new)));
    }

    @Test
    void sameCopyRefused(@TempDir Path root) throws Exception {
        Path a = BotFolders.folder(root, "com.github.x", "A", "a");
        BotFolders.folder(root, "com.github.x", "B", "b");
        link(a, root, B, Optional.empty());

        assertRefused("already linked as B", link(a, root, B, Optional.of("OTHER")));
        assertEquals(List.of("B"), names(a));
    }

    @Test
    void nameTakenRefused(@TempDir Path root) throws Exception {
        Path a = BotFolders.folder(root, "com.github.x", "A", "a");
        BotFolders.folder(root, "com.github.x", "B", "b");
        BotFolders.bmk(root, "com.github.x", "B", "0.1.0", "b");
        link(a, root, B, Optional.empty());

        assertRefused("B already names another linked bot",
                link(a, root, CalledBot.from("com.github.x:B:0.1.0"), Optional.of("B")));
        assertRefused("no link name", link(a, root, CalledBot.from("com.github.x:B:0.1.0"), Optional.of("b")));
    }

    @Test
    void explicitName(@TempDir Path root) throws Exception {
        Path a = BotFolders.folder(root, "com.github.x", "A", "a");
        BotFolders.folder(root, "com.github.x", "B", "b");

        link(a, root, B, Optional.of("SIGN_IN_DEV"));

        assertEquals(List.of("SIGN_IN_DEV"), names(a));
    }

    @Test
    void unlinkByName(@TempDir Path root) throws Exception {
        Path a = BotFolders.folder(root, "com.github.x", "A", "a");
        BotFolders.folder(root, "com.github.x", "B", "b");
        BotFolders.bmk(root, "com.github.x", "B", "0.1.0", "b");
        link(a, root, B, Optional.empty());
        link(a, root, CalledBot.from("com.github.x:B:0.1.0"), Optional.empty());

        assertTrue(CallLinks.unlink(a, "B"));
        assertFalse(CallLinks.unlink(a, "B"));

        assertEquals(List.of("B_0_1_0"), names(a), "the other copy stays");
    }

    @Test
    void unlinkUsedConstant(@TempDir Path root) throws Exception {
        Path a = BotFolders.folder(root, "com.github.x", "A", "a");
        BotFolders.folder(root, "com.github.x", "B", "b");
        link(a, root, B, Optional.empty());
        Path uses = a.resolve("src/main/java/com/a/Uses.java");
        Files.writeString(uses, "package com.a;\n\nclass Uses { Object b = com.a.calls.Bots.B; }\n");

        assertTrue(CallLinks.unlink(a, "B"));

        assertEquals(List.of(), names(a), "the pom loses the link; the compile says what still names it");
        assertEquals(null, pom(a).getProperties().getProperty("botmaker.call.B"));
    }

    @Test
    void oldDependencyDropped(@TempDir Path root) throws Exception {
        Path a = BotFolders.folder(root, "com.github.x", "A", "a");
        BotFolders.folder(root, "com.github.x", "B", "b");
        MavenService.linkLibraryBot(a, new UserLibrary("com.github.x", "B", "0.9"));

        link(a, root, B, Optional.empty());

        assertEquals(List.of(), pom(a).getDependencies(), "the old link shape's leftover goes");
        assertEquals(List.of("B"), names(a));
    }

    @Test
    void updateMovesTheVersion(@TempDir Path root) throws Exception {
        Path a = BotFolders.folder(root, "com.github.x", "A", "a");
        BotFolders.bmk(root, "com.github.x", "B", "0.1.0", "b");
        BotFolders.bmk(root, "com.github.x", "B", "0.2.0", "b");
        link(a, root, CalledBot.from("com.github.x:B:0.1.0"), Optional.empty());

        assertEquals(new CallLinks.Outcome.Linked(true),
                CallLinks.update(a, "B", "0.2.0", false, BotFolders.places(root)));

        assertEquals(List.of(CalledBot.from("com.github.x:B:0.2.0")),
                CalledBots.links(a).stream().map(CalledBots.Link::bot).toList());
        assertRefused("no link of this bot", CallLinks.update(a, "GONE", "0.2.0", false, BotFolders.places(root)));
    }

    @Test
    void updateKeepsTheLinksChecks(@TempDir Path root) throws Exception {
        Path a = BotFolders.folder(root, "com.github.x", "A", "a");
        BotFolders.bmk(root, "com.github.x", "B", "0.1.0", "b");
        BotFolders.bmk(root, "com.github.x", "B", "0.2.0", "a");
        link(a, root, CalledBot.from("com.github.x:B:0.1.0"), Optional.empty());

        assertRefused("same base package", CallLinks.update(a, "B", "0.2.0", false, BotFolders.places(root)));
        assertEquals(List.of(CalledBot.from("com.github.x:B:0.1.0")),
                CalledBots.links(a).stream().map(CalledBots.Link::bot).toList());
    }

    @Test
    void aLibraryLinksNameIsTaken(@TempDir Path root) throws Exception {
        Path a = BotFolders.folder(root, "com.github.x", "A", "a");
        BotFolders.folder(root, "com.github.x", "B", "b");
        MavenService.linkLibraryBot(a, new UserLibrary("com.github.y", "B", "0.9"));

        link(a, root, B, Optional.empty());

        assertEquals(List.of("B_DEV"), names(a), "B names the library-bot's link");
    }

    @Test
    void selfCycleSamePackageRefused(@TempDir Path root) throws Exception {
        Path a = BotFolders.folder(root, "com.github.x", "A", "a");
        BotFolders.folder(root, "com.github.x", "B", "b", "com.github.x:A:1.0.0-SNAPSHOT");
        BotFolders.folder(root, "com.github.x", "Twin", "a");
        String pom = Files.readString(a.resolve("pom.xml"));

        assertRefused("cannot call itself", link(a, root, CalledBot.from("com.github.x:A:0.5"), Optional.empty()));
        assertRefused("B already calls A", link(a, root, B, Optional.empty()));
        assertRefused("same base package", link(a, root, CalledBot.from("com.github.x:Twin:" + SNAPSHOT),
                Optional.empty()));
        assertEquals(pom, Files.readString(a.resolve("pom.xml")), "a refusal writes nothing");
    }

    @Test
    void aLinkNobodyServesIsRefused(@TempDir Path root) throws Exception {
        Path a = BotFolders.folder(root, "com.github.x", "A", "a");

        assertRefused("nobody serves com.github.x:Gone 1.0.0", CallLinks.link(a,
                CalledBot.from("com.github.x:Gone:1.0.0"), Optional.empty(), false, BotFolders.places(root)));
        assertEquals(List.of(), CalledBots.links(a));
    }

    @Test
    void linkingAddsNothingToTheCaller(@TempDir Path root) throws Exception {
        Path a = BotFolders.folder(root, "com.github.x", "A", "a");
        group(a, "src/main/java/com/a/params/bot/Google.java", "public int tries() { return 3; }");
        called(root, "public String account() { return \"theirs\"; }", "public String other() { return \"\"; }");

        assertEquals(new CallLinks.Outcome.Linked(true), link(a, root, B, Optional.empty()));

        String mine = Files.readString(a.resolve("src/main/java/com/a/params/bot/Google.java"));
        assertTrue(mine.contains("tries") && !mine.contains("account"), mine);
    }

    private static CallLinks.Outcome link(Path caller, Path root, CalledBot bot, Optional<String> name)
            throws IOException {
        return CallLinks.link(caller, bot, name, true, BotFolders.places(root));
    }

    private static List<String> names(Path project) {
        return CalledBots.links(project).stream().map(CalledBots.Link::name).toList();
    }

    private static Model pom(Path project) throws Exception {
        try (Reader in = Files.newBufferedReader(project.resolve("pom.xml"))) {
            return new MavenXpp3Reader().read(in);
        }
    }

    /** The called bot B, its group {@code Google} holding {@code methods}. */
    private static void called(Path root, String... methods) throws IOException {
        Path b = BotFolders.folder(root, "com.github.x", "B", "b");
        Path file = b.resolve("src/main/java/com/b/params/bot/Google.java");
        Files.createDirectories(file.getParent());
        Files.writeString(file, source("b", "Google", methods));
    }

    private static void group(Path project, String relative, String... methods) throws IOException {
        Path file = project.resolve(relative);
        Files.createDirectories(file.getParent());
        String name = file.getFileName().toString().replace(".java", "");
        Files.writeString(file, source("a", name, methods));
    }

    private static String source(String pkg, String group, String... methods) {
        return """
                package com.%s.params.bot;

                import com.botmaker.bot.params.Param;

                @Param
                public class %s {
                    %s
                }
                """.formatted(pkg, group, String.join("\n    ", methods));
    }

    private static void assertRefused(String words, CallLinks.Outcome outcome) {
        CallLinks.Outcome.Refused refused = assertInstanceOf(CallLinks.Outcome.Refused.class, outcome);
        assertTrue(refused.why().contains(words), refused.why());
    }
}
