// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.calls;

import com.botmaker.bot.calls.CalledBot;
import com.botmaker.java.grammar.ParamsFitter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static com.botmaker.java.parse.JavaLevel.LATEST;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A called bot's {@code params/bot/} groups copied into its caller (spec 2026-11-29 §5.4). */
class ChainParamsTest {

    @TempDir
    Path root;

    private static final String CHOOSING = """
            package com.b.params.bot;

            import com.botmaker.bot.params.Param;
            import java.time.Duration;

            @Param
            public class Choosing {
                @Param.Shown(description = "How long the picker waits")
                public Duration giveUpAfter() {
                    return Duration.ofMinutes(2);
                }
            }
            """;

    private Path caller;
    private Path called;

    private void twoBots() throws IOException {
        caller = BotFolders.folder(root, "com.github.x", "a", "a", "com.github.x:b:1.0.0-SNAPSHOT");
        called = BotFolders.folder(root, "com.github.x", "b", "b");
        write(called, "starting-params/bot/Choosing.java", CHOOSING);
    }

    private ChainParams.Fitted fit() throws IOException {
        return ChainParams.fit(LATEST, caller, params(), "com.a", CalledBots.resolve(caller, true, BotFolders.places(root)));
    }

    /** {@link #fit} then {@code params/} fitted to its starting copy, as the pre-compile fit runs them. */
    private void compileFit() throws IOException {
        fit();
        ParamsFitter.onDisk(LATEST, params(), caller.resolve(ParamsFitter.STARTING), backups());
    }

    private Path params() {
        return caller.resolve("src/main/java/com/a/params");
    }

    private Path backups() {
        return caller.resolve(".botmaker/values-removed");
    }

    @Test
    void aCalledBotsGroupIsCopied() throws IOException {
        twoBots();
        compileFit();
        Path starting = caller.resolve("starting-params/com_github_x/b/Choosing.java");
        assertTrue(Files.isRegularFile(starting));
        String copied = Files.readString(params().resolve("com_github_x/b/Choosing.java"));
        assertTrue(copied.startsWith("package com.a.params.com_github_x.b;"), copied);
        assertTrue(copied.contains("giveUpAfter()"), copied);
    }

    /**
     * A group a plugin's annotation marks ({@code @Facts}, the SDK's: values the run writes) is not copied, each of its
     * parameters noted: the copy once kept the annotation without its import and never compiled (2026-12-02).
     */
    @Test
    void aGroupAPluginsAnnotationMarksIsNotCopied() {
        List<ChainParams.CopyNote> notes = new ArrayList<>();
        assertTrue(ChainParams.copy(LATEST, """
                package com.b.params.bot;

                import com.botmaker.bot.params.Param;
                import com.botmaker.sdk.api.params.Facts;

                @Param
                @Facts
                public class Switches {
                    @Param.Shown(changes = Param.Changes.DURING_RUN)
                    public boolean contacts() {
                        return false;
                    }
                }
                """, "com.a.params.com_github_x.b", CalledBot.from("com.github.x:b"), notes).isEmpty());
        assertEquals(List.of(new ChainParams.CopyNote(CalledBot.from("com.github.x:b"), "Switches.contacts",
                ChainParams.CANNOT_SET)), notes);
    }

    /** A type of a library the caller resolves crosses; one only the called bot has is left out (2026-11-30). */
    @Test
    void aTypeTheCallersLibrariesHoldCrosses() throws IOException {
        Path jar = root.resolve("lib.jar");
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(jar))) {
            zip.putNextEntry(new ZipEntry("com/lib/signin/GoogleAccount.class"));
            zip.closeEntry();
        }
        List<ChainParams.CopyNote> notes = new ArrayList<>();
        String copied = ChainParams.copy(LATEST, """
                package com.b.params.bot;

                import com.botmaker.bot.params.Param;
                import com.lib.signin.GoogleAccount;
                import com.b.Own;

                @Param
                public class Google {
                    public GoogleAccount account() {
                        return GoogleAccount.of("");
                    }

                    public Own own() {
                        return Own.FIRST;
                    }
                }
                """, "com.a.params.com_github_x.b", CalledBot.from("com.github.x:b"), notes,
                ChainParams.crossing(List.of(jar.toString()))).orElseThrow();

        assertTrue(copied.contains("import com.lib.signin.GoogleAccount;"), copied);
        assertTrue(copied.contains("GoogleAccount account()"), copied);
        assertFalse(copied.contains("Own"), copied);
        assertEquals(List.of(new ChainParams.CopyNote(CalledBot.from("com.github.x:b"), "Google.own",
                ChainParams.CANNOT_SET)), notes);
    }

    @Test
    void aPluginGroupNeverCrosses() throws IOException {
        twoBots();
        write(called, "starting-params/com_github_botmakerdev/botmaker_sdk/Game.java", """
                package com.b.params.com_github_botmakerdev.botmaker_sdk;

                import com.botmaker.bot.params.Param;

                @Param
                public class Game {
                    public String plan() {
                        return "";
                    }
                }
                """);
        compileFit();
        assertFalse(Files.exists(caller.resolve("starting-params/com_github_x/b/Game.java")));
        assertFalse(Files.exists(caller.resolve("starting-params/com_github_botmakerdev")));
        assertFalse(Files.exists(params().resolve("com_github_x/b/Game.java")));
    }

    @Test
    void aSdkTypeIsLeftOutWithANote() throws IOException {
        twoBots();
        write(called, "starting-params/bot/Choosing.java", """
                package com.b.params.bot;

                import com.botmaker.bot.params.Param;
                import com.botmaker.sdk.api.signin.Account;
                import java.time.Duration;

                @Param
                public class Choosing {
                    public Duration giveUpAfter() {
                        return Duration.ofMinutes(2);
                    }

                    public Account account() {
                        return Account.none();
                    }
                }
                """);
        ChainParams.Fitted fitted = fit();
        String copied = Files.readString(caller.resolve("starting-params/com_github_x/b/Choosing.java"));
        assertTrue(copied.contains("giveUpAfter()"), copied);
        assertFalse(copied.contains("account()"), copied);
        assertFalse(copied.contains("com.botmaker.sdk"), copied);
        ChainParams.CopyNote note = new ChainParams.CopyNote(CalledBot.from("com.github.x:b"), "Choosing.account",
                ChainParams.CANNOT_SET);
        assertEquals(List.of(note), fitted.notes());
        assertEquals(List.of(note), ChainParams.notes(caller));
    }

    @Test
    void aKeptMethodWhoseBodyUsesARemovedImportIsRemovedToo() throws IOException {
        twoBots();
        write(called, "starting-params/bot/Choosing.java", """
                package com.b.params.bot;

                import com.botmaker.bot.params.Param;
                import com.botmaker.sdk.api.signin.Account;
                import java.time.Duration;

                @Param
                public class Choosing {
                    public Duration giveUpAfter() {
                        return Duration.ofMinutes(Account.none().minutes());
                    }

                    public Duration wait() {
                        return Duration.ofMinutes(2);
                    }
                }
                """);
        ChainParams.Fitted fitted = fit();
        String copied = Files.readString(caller.resolve("starting-params/com_github_x/b/Choosing.java"));
        assertFalse(copied.contains("Account"), copied);
        assertFalse(copied.contains("giveUpAfter"), copied);
        assertTrue(copied.contains("wait()"), copied);
        assertEquals(List.of(new ChainParams.CopyNote(CalledBot.from("com.github.x:b"), "Choosing.giveUpAfter",
                ChainParams.CANNOT_SET)), fitted.notes());
    }

    @Test
    void theCopiesAreJournaled() throws IOException {
        twoBots();
        com.botmaker.core.project.FileJournal journal = new com.botmaker.core.project.FileJournal();

        journal.keeping(() -> {
            try {
                return fit();
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        });

        Path copy = caller.resolve("starting-params/com_github_x/b/Choosing.java").toAbsolutePath().normalize();
        assertTrue(journal.before().containsKey(copy), journal.before().keySet().toString());
        assertEquals(null, journal.before().get(copy));
    }

    @Test
    void aSecretCrosses() throws IOException {
        twoBots();
        write(called, "starting-params/bot/Login.java", """
                package com.b.params.bot;

                import com.botmaker.bot.params.Param;
                import com.botmaker.bot.secrets.Secret;

                @Param
                public class Login {
                    public Secret password() {
                        return Secret.named("");
                    }
                }
                """);
        ChainParams.Fitted fitted = fit();
        String copied = Files.readString(caller.resolve("starting-params/com_github_x/b/Login.java"));
        assertTrue(copied.contains("public Secret password()"), copied);
        assertTrue(fitted.notes().isEmpty(), fitted.notes().toString());
    }

    @Test
    void devModeAddsANewParameterAtTheNextCompile() throws IOException {
        twoBots();
        compileFit();
        write(called, "starting-params/bot/Choosing.java", CHOOSING.replace("    }\n}", """
                    }

                    public int tries() {
                        return 3;
                    }
                }"""));
        compileFit();
        assertTrue(Files.readString(params().resolve("com_github_x/b/Choosing.java")).contains("tries()"));
    }

    @Test
    void unlinkRemovesTheGroupAndBacksUpTheValue() throws IOException {
        twoBots();
        compileFit();
        BotFolders.folder(root, "com.github.x", "a", "a");
        compileFit();
        assertFalse(Files.exists(caller.resolve("starting-params/com_github_x/b")));
        assertFalse(Files.exists(params().resolve("com_github_x/b/Choosing.java")));
        try (Stream<Path> kept = Files.walk(backups())) {
            assertTrue(kept.anyMatch(p -> p.endsWith("com_github_x/b/Choosing.java")));
        }
    }

    @Test
    void theCallersOwnValueSurvivesARefit() throws IOException {
        twoBots();
        compileFit();
        Path mine = params().resolve("com_github_x/b/Choosing.java");
        Files.writeString(mine, Files.readString(mine).replace("ofMinutes(2)", "ofMinutes(9)"));
        compileFit();
        assertTrue(Files.readString(mine).contains("ofMinutes(9)"), Files.readString(mine));
        assertTrue(Files.readString(caller.resolve("starting-params/com_github_x/b/Choosing.java"))
                .contains("ofMinutes(2)"));
    }

    @Test
    void aBotThatIsMissingKeepsItsGroup() throws IOException {
        twoBots();
        compileFit();
        ChainParams.fit(LATEST, caller, params(), "com.a", new CalledBots.Chain(List.of(new CalledBots.Linked(
                CalledBot.from("com.github.x:b"), "1.0.0-SNAPSHOT", new CalledBots.Source.Missing("gone"),
                List.of()))));
        assertTrue(Files.isRegularFile(caller.resolve("starting-params/com_github_x/b/Choosing.java")));
    }

    @Test
    void aMissingBotKeepsTheBotsItCalls() throws IOException {
        twoBots();
        BotFolders.folder(root, "com.github.x", "b", "b", "com.github.x:c:1.0.0-SNAPSHOT");
        Path third = BotFolders.folder(root, "com.github.x", "c", "c");
        write(third, "starting-params/bot/Choosing.java", CHOOSING.replace("com.b.", "com.c."));
        compileFit();
        assertTrue(Files.isRegularFile(caller.resolve("starting-params/com_github_x/c/Choosing.java")));
        ChainParams.fit(LATEST, caller, params(), "com.a", new CalledBots.Chain(List.of(new CalledBots.Linked(
                CalledBot.from("com.github.x:b"), "1.0.0-SNAPSHOT", new CalledBots.Source.Missing("gone"),
                List.of()))));
        assertTrue(Files.isRegularFile(caller.resolve("starting-params/com_github_x/c/Choosing.java")));
        assertTrue(Files.isRegularFile(params().resolve("com_github_x/c/Choosing.java")));
    }

    @Test
    void aPluginsFolderOfTheSameNameIsNeverWritten() throws IOException {
        twoBots();
        String plugins = "package com.a.params.com_github_x.b;\n\n@Param\npublic class Mine {\n}\n";
        write(caller, "starting-params/com_github_x/b/Mine.java", plugins);
        ChainParams.Fitted fitted = fit();
        assertEquals(plugins, Files.readString(caller.resolve("starting-params/com_github_x/b/Mine.java")));
        assertFalse(Files.exists(caller.resolve("starting-params/com_github_x/b/Choosing.java")));
        assertFalse(Files.exists(caller.resolve("starting-params/com_github_x/b/" + ChainParams.MARK)));
        assertEquals(List.of(new ChainParams.CopyNote(CalledBot.from("com.github.x:b"), "*", ChainParams.TAKEN)),
                fitted.notes());
    }

    @Test
    void aBmkEntryThatIsNotAClassNameIsSkipped() throws IOException {
        Path bmk = root.resolve("b.bmk");
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(bmk))) {
            for (String name : List.of("starting-params/bot/Choosing.java", "starting-params/bot/..\\..\\Evil.java",
                    "starting-params/bot/../Evil.java", "starting-params/bot/sub/Evil.java")) {
                zip.putNextEntry(new ZipEntry(name));
                zip.write(CHOOSING.getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        assertEquals(List.of("Choosing.java"),
                List.copyOf(ChainParams.groupsOf(new CalledBots.Source.Bmk(bmk)).keySet()));
    }

    private static void write(Path dir, String relative, String text) throws IOException {
        Path file = dir.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, text);
    }
}
