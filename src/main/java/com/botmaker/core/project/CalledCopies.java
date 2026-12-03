// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.project;

import com.botmaker.java.grammar.ParamsFitter;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/**
 * What the copies of called bots' parameters left in a bot, removed on open (spec
 * {@code 2026-12-03-called-bot-inputs-design.md}): each folder of {@code starting-params/} marked {@code .called-bot},
 * with its {@code params/} twin, and the generated {@code calls/Links.java}. A called bot takes what it marks from its
 * caller now, so no copy of its parameters lives in the caller. Every file of {@code params/} and {@code Links.java} is
 * backed up first, to {@code .botmaker/values-removed/called-copies-<time>/}.
 */
public final class CalledCopies {

    /** The file that marked a folder of {@code starting-params/} as a called bot's copy. */
    static final String MARK = ".called-bot";

    /** Where removed values are backed up, as the fit's own resets are. */
    private static final String BACKUPS = ".botmaker/values-removed";

    private CalledCopies() {}

    /** Removes what is left; one line per thing removed, none when nothing was. Never throws. */
    public static List<String> clean(ProjectConfig config) {
        List<String> said = new ArrayList<>();
        Path project = config.projectPath();
        Path startingRoot = project.resolve(ParamsFitter.STARTING);
        Path paramsRoot = config.parametersPackageDir().toAbsolutePath().normalize();
        Path pass = project.resolve(BACKUPS).resolve("called-copies-" + System.currentTimeMillis());
        try {
            for (Path folder : markedFolders(startingRoot)) {
                backUp(paramsRoot.resolve(folder), pass.resolve("params").resolve(folder));
                backUp(startingRoot.resolve(folder), pass.resolve(ParamsFitter.STARTING).resolve(folder));
                deleteTree(paramsRoot.resolve(folder), paramsRoot);
                deleteTree(startingRoot.resolve(folder), startingRoot);
                said.add("Removed the copy of a called bot's parameters in " + folder + ": a called bot takes from"
                        + " its caller what it marks. Its values are in " + project.relativize(pass) + ".");
            }
            Path links = config.mainPackageDir().resolve("calls").resolve("Links.java");
            if (Files.isRegularFile(links)) {
                backUp(links, pass.resolve("Links.java"));
                FileJournal.heard(links, Files.readString(links), false);
                Files.delete(links);
                said.add("Removed calls/Links.java: a called bot is handed its caller's value of each type it takes.");
            }
        } catch (IOException | RuntimeException e) {
            said.add("The copies of called bots' parameters could not be removed: " + e.getMessage());
        }
        return said;
    }

    /** The folders of {@code startingRoot}, {@code <group>/<artifact>}, that hold a {@link #MARK}. */
    private static List<Path> markedFolders(Path startingRoot) throws IOException {
        if (!Files.isDirectory(startingRoot)) return List.of();
        try (Stream<Path> walk = Files.walk(startingRoot, 3)) {
            return walk.filter(p -> p.getFileName().toString().equals(MARK) && Files.isRegularFile(p))
                    .map(p -> startingRoot.relativize(p.getParent()))
                    .filter(p -> p.getNameCount() == 2)
                    .sorted().toList();
        }
    }

    /** Copies {@code from}, a file or a folder's files, to {@code to}. */
    private static void backUp(Path from, Path to) throws IOException {
        if (!Files.exists(from)) return;
        try (Stream<Path> walk = Files.walk(from)) {
            for (Path file : walk.filter(Files::isRegularFile).toList()) {
                Path target = Files.isDirectory(from) ? to.resolve(from.relativize(file)) : to;
                Files.createDirectories(target.getParent());
                Files.copy(file, target, StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }

    /** Deletes {@code dir}, then each parent up to {@code root}, excluded, left empty. */
    private static void deleteTree(Path dir, Path root) throws IOException {
        if (Files.isDirectory(dir)) {
            try (Stream<Path> walk = Files.walk(dir)) {
                for (Path each : walk.sorted(Comparator.reverseOrder()).toList()) {
                    if (Files.isRegularFile(each)) FileJournal.heard(each, Files.readString(each), false);
                    Files.delete(each);
                }
            }
        }
        for (Path at = dir.getParent(); at != null && !at.equals(root) && at.startsWith(root); at = at.getParent()) {
            if (!Files.isDirectory(at)) continue;
            try (Stream<Path> inside = Files.list(at)) {
                if (inside.findAny().isPresent()) return;
            }
            Files.delete(at);
        }
    }
}
