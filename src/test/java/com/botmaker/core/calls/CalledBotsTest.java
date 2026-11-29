// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.calls;

import com.botmaker.bot.calls.CalledBot;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CalledBotsTest {

    private static final CalledBot B = CalledBot.from("com.github.x:B");

    @Test
    void devModeFindsTheFolder(@TempDir Path root) throws Exception {
        Path a = BotFolders.folder(root, "com.github.x", "A", "a", "com.github.x:B:1.0.0-SNAPSHOT");
        Path b = BotFolders.folder(root, "com.github.x", "B", "b");

        CalledBots.Chain chain = CalledBots.resolve(a, true, BotFolders.places(root));

        assertEquals(List.of(new CalledBots.Linked(B, "1.0.0-SNAPSHOT", new CalledBots.Source.Folder(b), List.of())),
                chain.links());
    }

    @Test
    void nearestWins(@TempDir Path root) throws Exception {
        Path a = BotFolders.folder(root, "com.github.x", "A", "a", "com.github.x:B:1.0", "com.github.x:C:1.0");
        Path b1 = BotFolders.bmk(root, "com.github.x", "B", "1.0", "b");
        BotFolders.bmk(root, "com.github.x", "B", "2.0", "b");
        BotFolders.bmk(root, "com.github.x", "C", "1.0", "c", "com.github.x:B:2.0");

        CalledBots.Chain chain = CalledBots.resolve(a, false, BotFolders.places(root));

        List<CalledBots.Linked> bots = chain.bots();
        assertEquals(List.of("com.github.x:B", "com.github.x:C"), bots.stream().map(l -> l.bot().coordinate()).toList());
        assertEquals("1.0", bots.getFirst().version());
        assertEquals(new CalledBots.Source.Bmk(b1), bots.getFirst().source());
        CalledBots.Linked c = chain.links().get(1);
        assertEquals(List.of("1.0"), c.calls().stream().map(CalledBots.Linked::version).toList(),
                "C's link to B takes the nearest version");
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

        assertEquals(List.of("com.github.x:B", "com.github.x:C"),
                chain.bots().stream().map(l -> l.bot().coordinate()).toList());
    }
}
