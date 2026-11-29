// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.calls;

import com.botmaker.bot.calls.CalledBot;
import com.botmaker.core.calls.ChainUpdate.Change;
import com.botmaker.core.calls.ChainUpdate.Choice;
import com.botmaker.java.grammar.ParamsFitter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static com.botmaker.java.parse.JavaLevel.LATEST;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Updating a called bot: its parameters refit, renames carried, a gone one asked (spec 2026-11-29 §5.6). */
class ChainUpdateTest {

    @TempDir
    Path root;

    private static final CalledBot B = CalledBot.from("com.github.x:b");

    private static final String V1 = """
            package com.b.params.bot;

            import com.botmaker.bot.params.Param;
            import java.time.Duration;

            @Param
            public class Choosing {
                public Duration giveUpAfter() {
                    return Duration.ofMinutes(2);
                }

                public int tries() {
                    return 3;
                }
            }
            """;

    /** {@code giveUpAfter} renamed {@code waitFor}, with its rule. */
    private static final String V2_RULE = """
            package com.b.params.bot;

            import com.botmaker.bot.params.Param;
            import com.botmaker.plugin.api.meta.Migrate;
            import java.time.Duration;

            @Param
            public class Choosing {
                public Duration waitFor() {
                    return Duration.ofMinutes(2);
                }

                public int tries() {
                    return 3;
                }

                @Migrate(Choosing.class)
                static Duration giveUpAfter(@Migrate.Self Choosing self) {
                    return self.waitFor();
                }
            }
            """;

    /** {@code giveUpAfter} gone, {@code waitFor} new, no rule. */
    private static final String V2_GONE = """
            package com.b.params.bot;

            import com.botmaker.bot.params.Param;
            import java.time.Duration;

            @Param
            public class Choosing {
                public Duration waitFor() {
                    return Duration.ofMinutes(2);
                }

                public int tries() {
                    return 3;
                }
            }
            """;

    private static final String USES = """
            package com.a;

            import com.a.params.com_github_x.b.Choosing;
            import java.time.Duration;
            import java.util.function.Function;

            public class Uses {
                static final Function<Choosing, Duration> GIVE_UP = Choosing::giveUpAfter;
            }
            """;

    private Path caller;

    /** A caller linking b's folder at 1.0.0-SNAPSHOT, fitted, its value of giveUpAfter 9 minutes; b 2.0.0 is {@code v2}. */
    private void linkedAt(String v2) throws IOException {
        caller = BotFolders.folder(root, "com.github.x", "a", "a", "com.github.x:b:1.0.0-SNAPSHOT");
        Path called = BotFolders.folder(root, "com.github.x", "b", "b");
        Files.createDirectories(called.resolve("starting-params/bot"));
        Files.writeString(called.resolve("starting-params/bot/Choosing.java"), V1);
        BotFolders.bmk(root, "com.github.x", "b", "2.0.0", "b", Map.of("starting-params/bot/Choosing.java", v2));
        compileFit();
        Path mine = myCopy();
        Files.writeString(mine, Files.readString(mine).replace("Duration.ofMinutes(2)", "Duration.ofMinutes(9)"));
    }

    private void compileFit() throws IOException {
        ChainParams.fit(LATEST, caller, params(), "com.a", CalledBots.resolve(caller, true, BotFolders.places(root)));
        ParamsFitter.onDisk(LATEST, params(), caller.resolve(ParamsFitter.STARTING),
                caller.resolve(".botmaker/values-removed"));
    }

    private Path params() {
        return caller.resolve("src/main/java/com/a/params");
    }

    private Path myCopy() {
        return params().resolve("com_github_x/b/Choosing.java");
    }

    private Path startingCopy() {
        return caller.resolve("starting-params/com_github_x/b/Choosing.java");
    }

    private ChainUpdate.Update plan() throws IOException {
        return ChainUpdate.plan(caller, B, "2.0.0", true, BotFolders.places(root));
    }

    private void apply(ChainUpdate.Update update, Map<String, Choice> choices) throws IOException {
        assertInstanceOf(CallLinks.Outcome.Linked.class,
                ChainUpdate.apply(caller, update, choices, true, BotFolders.places(root)));
        compileFit();
    }

    @Test
    void aRenameWithARuleCarriesTheValue() throws IOException {
        linkedAt(V2_RULE);
        ChainUpdate.Update update = plan();
        assertEquals("1.0.0-SNAPSHOT", update.fromVersion());
        assertEquals(List.of(new Change.Carried("Choosing.giveUpAfter", "Choosing.waitFor")), update.changes());
        apply(update, Map.of());
        String mine = Files.readString(myCopy());
        assertTrue(mine.contains("ofMinutes(9)"), mine);
        assertFalse(mine.contains("public Duration giveUpAfter()"), mine);
        assertTrue(Files.readString(caller.resolve("pom.xml")).contains("<version>2.0.0</version>"));
    }

    @Test
    void aGoneParameterIsAsked() throws IOException {
        linkedAt(V2_GONE);
        ChainUpdate.Update update = plan();
        assertEquals(List.of(new Change.Added("Choosing.waitFor"),
                new Change.Gone("Choosing.giveUpAfter", List.of("Choosing.waitFor"))), update.changes());
        assertEquals(List.of(new Change.Gone("Choosing.giveUpAfter", List.of("Choosing.waitFor"))), update.gone());
    }

    @Test
    void becomesWritesTheCallersRule() throws IOException {
        linkedAt(V2_GONE);
        apply(plan(), Map.of("Choosing.giveUpAfter", new Choice.Becomes("Choosing.waitFor")));
        String starting = Files.readString(startingCopy());
        assertTrue(starting.contains("@Migrate(Choosing.class)"), starting);
        assertTrue(starting.contains("giveUpAfter(@Migrate.Self Choosing self)"), starting);
        assertTrue(starting.contains("return self.waitFor();"), starting);
        String mine = Files.readString(myCopy());
        assertTrue(mine.contains("ofMinutes(9)") && !mine.contains("public Duration giveUpAfter()"), mine);
        // kept through the next fit: the caller's rule is a decision, not a copy
        compileFit();
        assertTrue(Files.readString(startingCopy()).contains("return self.waitFor();"));
    }

    @Test
    void unansweredKeepsTheMethodWhileNamed() throws IOException {
        linkedAt(V2_GONE);
        Files.writeString(caller.resolve("src/main/java/com/a/Uses.java"), USES);
        apply(plan(), Map.of());
        assertTrue(Files.readString(startingCopy()).contains("public Duration giveUpAfter()"));
        assertTrue(Files.readString(myCopy()).contains("return Duration.ofMinutes(9);"));
        assertTrue(Files.readString(myCopy()).contains("public Duration waitFor()"));
        assertEquals(List.of(new ChainParams.CopyNote(B, "Choosing.giveUpAfter", "no longer used by b 2.0.0")),
                ChainParams.notes(caller));

        Files.delete(caller.resolve("src/main/java/com/a/Uses.java"));
        compileFit();
        assertFalse(Files.readString(startingCopy()).contains("giveUpAfter"));
        assertFalse(Files.readString(myCopy()).contains("giveUpAfter"));
        assertEquals(List.of(), ChainParams.notes(caller));
    }

    @Test
    void dropRemovesItWithItsValue() throws IOException {
        linkedAt(V2_GONE);
        Files.writeString(caller.resolve("src/main/java/com/a/Uses.java"), USES);
        apply(plan(), Map.of("Choosing.giveUpAfter", new Choice.Drop()));
        assertFalse(Files.readString(startingCopy()).contains("giveUpAfter"));
        String mine = Files.readString(myCopy());
        assertFalse(mine.contains("giveUpAfter"), mine);
        assertFalse(mine.contains("ofMinutes(9)"), mine);
        assertEquals(List.of(), ChainParams.notes(caller));
    }
}
