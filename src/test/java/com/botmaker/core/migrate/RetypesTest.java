// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.migrate;

import com.botmaker.java.index.BotIndex;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A jar's call stands in for a plugin method that kept its name but returns another class: the JDK's. */
class RetypesTest {

    private static final Path ROOT = Path.of("/bot");
    private static final Path BOT = ROOT.resolve("bot/Bot.java");

    private static BotIndex index(String bot) {
        Map<Path, String> files = new LinkedHashMap<>();
        files.put(ROOT.resolve("bot/Own.java"), "package bot; public class Own { public Integer twice() { return 2; } }");
        files.put(BOT, bot);
        return BotIndex.over(files, List.of(), ROOT);
    }

    @Test
    void aDeclarationWhoseCallNowGivesAnotherClassTakesIt() {
        BotIndex now = index("""
                package bot;

                public class Bot {
                    public final StringBuilder search = "x".chars();

                    void go() {
                        StringBuilder name = "y".chars();
                    }
                }
                """);
        Map<Path, String> rewrites = Retypes.of(now);
        String text = rewrites.get(BOT);
        assertTrue(text.contains("public final IntStream search = \"x\".chars();")
                && text.contains("IntStream name = \"y\".chars();")
                && text.contains("import java.util.stream.IntStream;"), text);
        assertEquals(List.of(), now.with(rewrites).errors().getOrDefault(BOT, List.of()), text);
    }

    @Test
    void aRetypeThatBreaksAUseIsNotMade() {
        BotIndex now = index("""
                package bot;

                public class Bot {
                    StringBuilder search = "x".chars();
                    StringBuilder again = search;
                }
                """);
        assertEquals(Map.of(), Retypes.of(now));
    }

    @Test
    void aMisfitOfTheBotsOwnMakingIsLeft() {
        BotIndex now = index("""
                package bot;

                public class Bot {
                    String count = new Own().twice();
                }
                """);
        assertEquals(Map.of(), Retypes.of(now));
    }
}
