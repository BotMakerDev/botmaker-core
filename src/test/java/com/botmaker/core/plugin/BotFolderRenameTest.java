// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.plugin;

import com.botmaker.plugin.host.LoadedPlugin;
import com.botmaker.plugin.host.PluginCoordinate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A plugin under a new coordinate finds the files its former one kept in the bot. */
class BotFolderRenameTest {

    private static final PluginCoordinate FORMER = new PluginCoordinate("com.github.BotMakerDev", "botmaker-sdk");
    private static final PluginCoordinate NOW =
            new PluginCoordinate("com.github.BotMakerDev.botmaker-sdk", "sdk-plugin");
    private static final LoadedPlugin RENAMED = new LoadedPlugin(NOW, "SDK", Path.of("sdk.jar"), null, List.of(FORMER));

    @TempDir
    Path bot;
    private Path resources;
    private Path was;
    private Path now;

    @BeforeEach
    void aBotWithAPicture() throws IOException {
        resources = bot.resolve("src/main/resources");
        was = PluginOwners.folder(resources, FORMER);
        now = PluginOwners.folder(resources, NOW);
        write(was.resolve("images/play.png"), "play");
        write(PluginOwners.stateFolder(bot, FORMER).resolve("seen.json"), "{}");
    }

    @Test
    void theFilesAreInTheNewFoldersAndTheFormerAreGone() throws IOException {
        Path other = write(resources.resolve("plugins/com_github_botmakerdev/other/a.json"), "{}");

        List<String> said = BotFolderRename.follow(bot, resources, List.of(RENAMED));

        assertEquals("play", Files.readString(now.resolve("images/play.png")));
        assertTrue(Files.isRegularFile(PluginOwners.stateFolder(bot, NOW).resolve("seen.json")));
        assertFalse(Files.exists(was));
        assertFalse(Files.exists(PluginOwners.stateFolder(bot, FORMER).getParent()), "an author's empty folder goes");
        assertTrue(Files.isRegularFile(other), "another plugin of the same author keeps its folder");
        assertEquals(2, said.size(), said.toString());
        assertEquals(List.of(), BotFolderRename.follow(bot, resources, List.of(RENAMED)), "the next bind moves nothing");
    }

    @Test
    void aFileTheNewFolderHasStays() throws IOException {
        write(now.resolve("images/play.png"), "newer");

        BotFolderRename.follow(bot, resources, List.of(RENAMED));

        assertEquals("newer", Files.readString(now.resolve("images/play.png")));
        assertEquals("play", Files.readString(was.resolve("images/play.png")));
    }

    @Test
    void nothingMovesWhileTheFormerPluginIsBound() {
        LoadedPlugin former = new LoadedPlugin(FORMER, "SDK", Path.of("old.jar"), null);

        assertEquals(List.of(), BotFolderRename.follow(bot, resources, List.of(RENAMED, former)));

        assertTrue(Files.isRegularFile(was.resolve("images/play.png")));
    }

    @Test
    void nothingMovesThroughALinkOutOfTheBot(@TempDir Path outside) throws IOException {
        Path theirs = write(outside.resolve("botmaker_sdk/private.txt"), "theirs");
        Path author = was.getParent();
        Files.delete(was.resolve("images/play.png"));
        Files.delete(was.resolve("images"));
        Files.delete(was);
        Files.delete(author);
        Files.createSymbolicLink(author, outside);

        BotFolderRename.follow(bot, resources, List.of(RENAMED));

        assertTrue(Files.isRegularFile(theirs), "a file outside the bot stays");
        assertFalse(Files.exists(now));
    }

    @Test
    void nothingMovesIntoALinkedFolder(@TempDir Path outside) throws IOException {
        Files.createDirectories(now.getParent());
        Files.createSymbolicLink(now, outside);

        BotFolderRename.follow(bot, resources, List.of(RENAMED));

        assertTrue(Files.isRegularFile(was.resolve("images/play.png")));
        assertFalse(Files.exists(outside.resolve("images")));
    }

    private static Path write(Path file, String text) throws IOException {
        Files.createDirectories(file.getParent());
        return Files.writeString(file, text);
    }
}
