// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.plugin;

import com.botmaker.plugin.host.LoadedPlugin;
import com.botmaker.plugin.host.PluginCoordinate;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/**
 * A bot's files of a plugin published under a new coordinate (2026-12-21): its folder of the resources
 * ({@link PluginOwners#folder}, the SDK's pictures) and its state folder ({@link PluginOwners#stateFolder}) are named by
 * the coordinate, so a renamed plugin found neither. Each file moves to the new coordinate's folder at the bind; the
 * plugin's paths are written under its folder, so no Java changes. This PC's values are {@link HostFolderRename}'s.
 *
 * <p>A file whose name the new folder has already stays where it is, and nothing moves while the former plugin is
 * bound too.
 */
final class BotFolderRename {

    private BotFolderRename() {}

    /**
     * Moves what each of {@code plugins} kept under a former coordinate in the bot at {@code projectDir}; answers a
     * line per folder moved, or why one was not.
     */
    static List<String> follow(Path projectDir, Path resourcesRoot, List<LoadedPlugin> plugins) {
        List<PluginCoordinate> bound = plugins.stream().map(LoadedPlugin::coordinate).toList();
        List<String> said = new ArrayList<>();
        for (LoadedPlugin plugin : plugins) {
            for (PluginCoordinate former : plugin.formerly()) {
                if (bound.contains(former)) continue;
                move(PluginOwners.folder(resourcesRoot, former), PluginOwners.folder(resourcesRoot, plugin.coordinate()),
                        resourcesRoot, projectDir, said);
                move(PluginOwners.stateFolder(projectDir, former),
                        PluginOwners.stateFolder(projectDir, plugin.coordinate()), projectDir, projectDir, said);
            }
        }
        return List.copyOf(said);
    }

    /** {@code from}'s files into {@code to}, then the folders left empty below {@code root} gone. */
    private static void move(Path from, Path to, Path root, Path projectDir, List<String> said) {
        // A coordinate that names no folder is the resources' root, which holds everyone's files.
        if (from.equals(root) || to.equals(root) || from.equals(to) || !Files.isDirectory(from)) return;
        try {
            // A bot may be a stranger's clone: a link it carries would move files out of the bot, or into it.
            if (throughLink(from, root) || throughLink(to, root)) {
                said.add("A renamed plugin's files in " + projectDir.relativize(from)
                        + " were not moved: a folder on the way is a link.");
                return;
            }
            int moved = 0;
            for (Path file : files(from)) {
                Path target = to.resolve(from.relativize(file).toString());
                if (Files.exists(target, LinkOption.NOFOLLOW_LINKS) || throughLink(target.getParent(), root)) continue;
                Files.createDirectories(target.getParent());
                Files.move(file, target);
                moved++;
            }
            prune(from, root);
            if (moved > 0) {
                said.add("Moved " + moved + (moved == 1 ? " file" : " files") + " of a renamed plugin to "
                        + projectDir.relativize(to));
            }
        } catch (IOException | UncheckedIOException e) {
            said.add("A renamed plugin's files in " + projectDir.relativize(from) + " did not all move: "
                    + e.getMessage());
        }
    }

    /** The files below {@code dir}, links left out. */
    private static List<Path> files(Path dir) throws IOException {
        try (Stream<Path> walk = Files.walk(dir)) {
            return walk.filter(each -> Files.isRegularFile(each, LinkOption.NOFOLLOW_LINKS)).toList();
        }
    }

    /** Whether {@code dir} or a folder between it and {@code root} is a link. */
    private static boolean throughLink(Path dir, Path root) {
        for (Path each = dir; each != null && !each.equals(root); each = each.getParent()) {
            if (Files.isSymbolicLink(each)) return true;
        }
        return false;
    }

    /** Deletes the empty folders in {@code dir}, deepest first, then its parents left empty below {@code root}. */
    private static void prune(Path dir, Path root) throws IOException {
        List<Path> folders;
        try (Stream<Path> walk = Files.walk(dir)) {
            folders = walk.filter(Files::isDirectory).toList();
        }
        for (Path folder : folders.reversed()) {
            if (isEmpty(folder)) Files.delete(folder);
        }
        if (Files.exists(dir)) return;
        for (Path up = dir.getParent(); !up.equals(root) && up.startsWith(root) && isEmpty(up); up = up.getParent()) {
            Files.delete(up);
        }
    }

    private static boolean isEmpty(Path dir) throws IOException {
        try (Stream<Path> inside = Files.list(dir)) {
            return inside.findAny().isEmpty();
        }
    }
}
