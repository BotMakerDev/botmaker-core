// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.calls;

import com.botmaker.bot.calls.CalledBot;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** A top bot's call tree (plan {@code 2026-12-04-params-variants.md} phase 5): its links flattened, one per bot. */
class CallTreeTest {

    private static final String GROUP = "com.github.x";

    @TempDir
    Path root;

    @Test
    void flattenedTreeHasOneEntryPerBot() throws Exception {
        Path c = BotFolders.folder(root, GROUP, "c", "c");
        Path a = BotFolders.folder(root, GROUP, "a", "a", GROUP + ":c:1.0.0-SNAPSHOT");
        BotFolders.folder(root, GROUP, "b", "b", GROUP + ":c:1.0.0-SNAPSHOT");
        Path farm = BotFolders.folder(root, GROUP, "farm", "farm", GROUP + ":a:1.0.0-SNAPSHOT",
                GROUP + ":b:1.0.0-SNAPSHOT");

        CallTree tree = CallTree.of(farm, true, BotFolders.places(root));

        assertEquals(List.of(bot("a"), bot("b"), bot("c")), tree.nodes().stream().map(CallTree.Node::bot).toList());
        assertEquals(c, tree.node(bot("c")).orElseThrow().folder());
        assertEquals(a, tree.node(bot("a")).orElseThrow().folder());
        assertEquals(Optional.empty(), tree.node(bot("farm")), "the top is not its own call");
    }

    @Test
    void twoCopiesTwoNodes() throws Exception {
        Path dev = BotFolders.folder(root, GROUP, "c", "c");
        Path release = BotFolders.bmk(root, GROUP, "c", "0.2.0", "c");
        Path farm = BotFolders.folder(root, GROUP, "farm", "farm", GROUP + ":c:1.0.0-SNAPSHOT", GROUP + ":c:0.2.0");

        CallTree tree = CallTree.of(farm, true, BotFolders.places(root));

        CalledBot second = CalledBot.from(GROUP + ":c:0.2.0");
        assertEquals(List.of(bot("c"), second), tree.nodes().stream().map(CallTree.Node::bot).toList());
        assertEquals(dev, tree.node(bot("c")).orElseThrow().folder());
        assertEquals(new CalledBots.Source.Bmk(release), tree.node(second).orElseThrow().source());
    }

    @Test
    void nestedOtherVersionIsItsOwnNode() throws Exception {
        BotFolders.bmk(root, GROUP, "c", "1.0", "c");
        BotFolders.bmk(root, GROUP, "c", "2.0", "c");
        BotFolders.bmk(root, GROUP, "b", "1.0", "b", GROUP + ":c:2.0");
        Path farm = BotFolders.folder(root, GROUP, "farm", "farm", GROUP + ":b:1.0", GROUP + ":c:1.0");

        CallTree tree = CallTree.of(farm, false, BotFolders.places(root));

        assertEquals(List.of(GROUP + ":b:1.0", GROUP + ":c:1.0", GROUP + ":c:2.0"),
                tree.nodes().stream().map(node -> node.bot().toString()).toList(), "b's call starts b's version");
    }

    private static CalledBot bot(String name) {
        return CalledBot.from(GROUP + ":" + name + ":1.0.0-SNAPSHOT");
    }
}
