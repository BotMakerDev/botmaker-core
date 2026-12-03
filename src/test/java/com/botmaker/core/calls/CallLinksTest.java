// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.calls;

import com.botmaker.bot.calls.CalledBot;
import com.botmaker.core.project.UserLibrary;
import com.botmaker.core.project.params.TestValues;
import com.botmaker.core.services.MavenService;
import org.apache.maven.model.Dependency;
import org.apache.maven.model.Model;
import org.apache.maven.model.io.xpp3.MavenXpp3Reader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CallLinksTest {

    private static final CalledBot B = CalledBot.from("com.github.x:B");
    private static final String SNAPSHOT = "1.0.0-SNAPSHOT";

    @Test
    void aLinkExcludesEverything(@TempDir Path root) throws Exception {
        Path a = BotFolders.folder(root, "com.github.x", "A", "a");
        BotFolders.folder(root, "com.github.x", "B", "b");

        CallLinks.Outcome outcome = link(a, root);

        assertEquals(new CallLinks.Outcome.Linked(true, List.of()), outcome);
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
        assertEquals(new CallLinks.Outcome.Linked(false, List.of()), link(a, root));
        assertTrue(CallLinks.unlink(a, B));
        assertEquals(List.of(), MavenService.readBotLinks(a));
    }

    @Test
    void selfCycleSamePackageRefused(@TempDir Path root) throws Exception {
        Path a = BotFolders.folder(root, "com.github.x", "A", "a");
        BotFolders.folder(root, "com.github.x", "B", "b", "com.github.x:A:1.0.0-SNAPSHOT");
        BotFolders.folder(root, "com.github.x", "Twin", "a");
        String pom = Files.readString(a.resolve("pom.xml"));

        assertRefused("cannot call itself", CallLinks.link(a, CalledBot.from("com.github.x:A"), SNAPSHOT,
                true, BotFolders.places(root)));
        assertRefused("B already calls A", link(a, root));
        assertRefused("same base package", CallLinks.link(a, CalledBot.from("com.github.x:Twin"), SNAPSHOT,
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

    @Test
    void linkingAddsAParameterOfAMissingType(@TempDir Path root) throws Exception {
        Path a = BotFolders.folder(root, "com.github.x", "A", "a");
        called(root, "@Param.FromCaller public String account() { return \"theirs\"; }");

        assertEquals(new CallLinks.Outcome.Linked(true, List.of("Google.account")), link(a, root));

        for (String copy : List.of("starting-params/bot/Google.java", "src/main/java/com/a/params/bot/Google.java")) {
            String text = Files.readString(a.resolve(copy));
            assertTrue(text.contains("public String account()") && text.contains("return \"\";"), copy + ":\n" + text);
            assertFalse(text.contains("FromCaller"), "the caller's own parameter carries no mark: " + text);
        }
    }

    @Test
    void linkingAddsToAnExistingClassOfThatName(@TempDir Path root) throws Exception {
        Path a = BotFolders.folder(root, "com.github.x", "A", "a");
        group(a, "starting-params/bot/Google.java", "public int tries() { return 3; }");
        group(a, "src/main/java/com/a/params/bot/Google.java", "public int tries() { return 5; }");
        called(root, "@Param.FromCaller public String account() { return \"theirs\"; }");

        assertEquals(new CallLinks.Outcome.Linked(true, List.of("Google.account")), link(a, root));

        String mine = Files.readString(a.resolve("src/main/java/com/a/params/bot/Google.java"));
        assertTrue(mine.contains("return 5;") && mine.contains("public String account()"), mine);
    }

    @Test
    void linkingAddsNothingWhenTheTypeIsThere(@TempDir Path root) throws Exception {
        Path a = BotFolders.folder(root, "com.github.x", "A", "a");
        group(a, "starting-params/bot/Settings.java", "public String name() { return \"\"; }");
        called(root, "@Param.FromCaller public String account() { return \"theirs\"; }");

        assertEquals(new CallLinks.Outcome.Linked(true, List.of()), link(a, root));
        assertFalse(Files.exists(a.resolve("starting-params/bot/Google.java")));
    }

    @Test
    void twoMarkedOfOneTypeAreRefused(@TempDir Path root) throws Exception {
        Path a = BotFolders.folder(root, "com.github.x", "A", "a");
        called(root, "@Param.FromCaller public String account() { return \"\"; }",
                "@Param.FromCaller public String other() { return \"\"; }");

        assertRefused("give them distinct types", link(a, root));
        assertEquals(List.of(), MavenService.readBotLinks(a), "a refusal writes nothing");
    }

    @Test
    void aMarkedDuringRunParameterIsRefused(@TempDir Path root) throws Exception {
        Path a = BotFolders.folder(root, "com.github.x", "A", "a");
        called(root, "@Param.FromCaller @Param.Shown(changes = Param.Changes.DURING_RUN)"
                + " public String account() { return \"\"; }");

        assertRefused("Google.account", link(a, root));
        assertEquals(List.of(), MavenService.readBotLinks(a));
    }

    @Test
    void aNameTakenOnlyInTheCallersPrivateCopyRefusesBeforeTheLink(@TempDir Path root) throws Exception {
        Path a = BotFolders.folder(root, "com.github.x", "A", "a");
        group(a, "src/main/java/com/a/params/bot/Google.java", "public int account() { return 5; }");
        called(root, "@Param.FromCaller public String account() { return \"theirs\"; }");

        assertRefused("Google.account", link(a, root));
        assertEquals(List.of(), MavenService.readBotLinks(a), "a refusal writes nothing");
    }

    private static CallLinks.Outcome link(Path caller, Path root) throws IOException {
        return CallLinks.link(caller, B, SNAPSHOT, true, BotFolders.places(root), TestValues.GRAMMAR);
    }

    /** The called bot B, its group {@code Google} holding {@code methods}. */
    private static void called(Path root, String... methods) throws IOException {
        Path b = BotFolders.folder(root, "com.github.x", "B", "b");
        Path file = b.resolve("starting-params/bot/Google.java");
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
