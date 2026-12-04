// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.plugin;

import com.botmaker.core.project.vcs.ProjectVcs;
import com.botmaker.core.project.vcs.VersionOrigin;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * A folder of this PC that only the host reads and writes, kept as a project: a {@code pom.xml}, {@code src/main/java}
 * and a git repository, each write a commit. A plugin's values of this PC ({@link HostProject}) and a bot's private
 * values ({@code run.values.BotValues}) are such projects; Studio never opens one.
 *
 * @param folder the project's root
 * @param whose  what the folder holds, as a sentence says it: "this PC's values of botmaker-sdk"
 */
public record ValueProject(Path folder, String whose) {

    /** The pom: what the folder is, written once. */
    public static final String POM = "pom.xml";

    /**
     * The repository's own attributes, versioned by nothing, so no restore takes them away: the folder is the host's,
     * and a restore puts back the bytes it wrote whatever this PC's {@code core.autocrlf} says.
     */
    private static final String ATTRIBUTES = ".git/info/attributes";

    /** The source root, {@code src/main/java}. */
    public Path sourceRoot() {
        return folder.resolve("src").resolve("main").resolve("java");
    }

    /** The project's history. */
    public ProjectVcs vcs() {
        return new ProjectVcs(folder);
    }

    /** Whether the folder is a project already: a pom and a repository. */
    public boolean isProject() {
        return Files.isRegularFile(folder.resolve(POM)) && vcs().isRepo();
    }

    /**
     * Commits what changed in the folder as one version labelled {@code label}: empty when committed or nothing
     * changed, else why not. A folder that is not a project commits nothing.
     */
    public Optional<String> commit(VersionOrigin origin, String label) {
        if (!isProject()) return Optional.empty();
        try {
            vcs().checkpoint(origin, label);
            return Optional.empty();
        } catch (IOException | RuntimeException e) {
            return Optional.of("Could not record \"" + label + "\" in the history of " + whose + ": " + e.getMessage());
        }
    }

    /** What makes a new folder's pom. */
    @FunctionalInterface
    public interface PomWriter {
        void write(Path pom) throws IOException;
    }

    /**
     * Makes the folder a project when it is not one: {@code src/main/java}, the pom {@code pom} writes, a
     * {@code .gitignore} of {@code ignored} and a repository with its first commit; one left half made is finished.
     * Empty when it is one, else why not, a repository made without its first commit taken back.
     */
    public Optional<String> ready(PomWriter pom, List<String> ignored) {
        if (isProject()) return keepBytes();
        Path git = folder.resolve(".git");
        boolean hadGit = Files.exists(git);
        try {
            Files.createDirectories(sourceRoot());
            if (!Files.isRegularFile(folder.resolve(POM))) pom.write(folder.resolve(POM));
            writeIgnored(ignored);
            vcs().init();
            return keepBytes();
        } catch (IOException | UncheckedIOException e) {
            // A repository made without its first commit would pass for a project next time: taken back.
            if (!hadGit) deleteTree(git);
            return Optional.of("Could not make " + whose + " a project in " + folder + ": " + e.getMessage());
        }
    }

    /** Writes the folder's {@code .gitignore} of {@code ignored} when it has none. */
    void writeIgnored(List<String> ignored) throws IOException {
        Path ignore = folder.resolve(".gitignore");
        if (!Files.exists(ignore)) Files.writeString(ignore, String.join("\n", ignored) + "\n");
    }

    /** Writes {@link #ATTRIBUTES} into the repository when it lacks them: empty, else why not. */
    Optional<String> keepBytes() {
        Path attributes = folder.resolve(ATTRIBUTES);
        try {
            if (Files.exists(attributes)) return Optional.empty();
            Files.createDirectories(attributes.getParent());
            Files.writeString(attributes, "* -text\n");
            return Optional.empty();
        } catch (IOException | UncheckedIOException e) {
            return Optional.of("Could not write " + attributes + ", so an undo may change line endings: " + e.getMessage());
        }
    }

    /** Deletes {@code path} and what is under it, read-only files included (git's packs on Windows); quietly. */
    public static void deleteTree(Path path) {
        if (path == null || !Files.exists(path)) return;
        try (Stream<Path> files = Files.walk(path)) {
            files.sorted(Comparator.reverseOrder()).forEach(each -> {
                each.toFile().setWritable(true);
                each.toFile().delete();
            });
        } catch (IOException | UncheckedIOException ignored) {
            // What is left is said by the caller, which looks again.
        }
    }
}
