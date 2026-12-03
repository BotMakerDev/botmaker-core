// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.calls;

import com.botmaker.bot.calls.CalledBot;
import com.botmaker.core.project.params.TestValues;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Updating a called bot: the pin moves, and what the new version takes the caller lacks is added (spec 2026-12-03). */
class ChainUpdateTest {

    @TempDir
    Path root;

    private static final CalledBot B = CalledBot.from("com.github.x:b");

    private Path caller;

    /** A caller linking b's folder at 1.0.0-SNAPSHOT, which takes nothing; b 2.0.0's group {@code Choosing} is {@code v2}. */
    private void linkedAt(String... v2) throws IOException {
        caller = BotFolders.folder(root, "com.github.x", "a", "a", "com.github.x:b:1.0.0-SNAPSHOT");
        Path called = BotFolders.folder(root, "com.github.x", "b", "b");
        Files.createDirectories(called.resolve("starting-params/bot"));
        Files.writeString(called.resolve("starting-params/bot/Choosing.java"), group("public int tries() { return 3; }"));
        BotFolders.bmk(root, "com.github.x", "b", "2.0.0", "b", Map.of("starting-params/bot/Choosing.java", group(v2)));
    }

    private static String group(String... methods) {
        return """
                package com.b.params.bot;

                import com.botmaker.bot.params.Param;

                @Param
                public class Choosing {
                    %s
                }
                """.formatted(String.join("\n    ", methods));
    }

    private ChainUpdate.Update plan() throws IOException {
        return ChainUpdate.plan(caller, B, "2.0.0", true, BotFolders.places(root), TestValues.GRAMMAR);
    }

    private CallLinks.Outcome apply(ChainUpdate.Update update) throws IOException {
        return ChainUpdate.apply(caller, update, true, BotFolders.places(root), TestValues.GRAMMAR);
    }

    @Test
    void anUpdateTakingANewTypeAddsItToTheCaller() throws IOException {
        linkedAt("public int tries() { return 3; }", "@Param.FromCaller public String account() { return \"\"; }");

        ChainUpdate.Update update = plan();
        assertEquals("1.0.0-SNAPSHOT", update.fromVersion());
        assertEquals(List.of("Choosing.account"), update.adds());

        assertEquals(new CallLinks.Outcome.Linked(true, List.of("Choosing.account")), apply(update));
        assertTrue(Files.readString(caller.resolve("pom.xml")).contains("<version>2.0.0</version>"));
        String starting = Files.readString(caller.resolve("starting-params/bot/Choosing.java"));
        assertTrue(starting.contains("public String account()"), starting);
    }

    @Test
    void anUpdateTakingNothingNewOnlyMovesThePin() throws IOException {
        linkedAt("public int tries() { return 4; }");

        ChainUpdate.Update update = plan();
        assertEquals(List.of(), update.adds());
        assertEquals(new CallLinks.Outcome.Linked(true, List.of()), apply(update));
        assertFalse(Files.exists(caller.resolve("starting-params/bot/Choosing.java")));
    }

    @Test
    void aVersionTakingTwoOfOneTypeCannotBePlanned() throws IOException {
        linkedAt("@Param.FromCaller public String account() { return \"\"; }",
                "@Param.FromCaller public String other() { return \"\"; }");

        IOException refused = assertThrows(IOException.class, this::plan);
        assertTrue(refused.getMessage().contains("give them distinct types"), refused.getMessage());
    }
}
