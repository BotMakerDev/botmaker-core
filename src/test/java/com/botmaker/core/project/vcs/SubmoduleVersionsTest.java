// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.project.vcs;

import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.ObjectId;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A project that is a submodule of another repository (a plugin opened in place in the umbrella, plugin-project plan
 * phase 2): its {@code .git} is a file naming the umbrella's {@code .git/modules/<name>}, and save, list, revert and
 * push work on it as on a project of its own, the umbrella's history untouched.
 */
class SubmoduleVersionsTest {

    private record Umbrella(Path dir, Path sub, Path remote, ObjectId head) {}

    /** An umbrella with one commit holding the submodule {@code greeter}, cloned from a bare remote. */
    private static Umbrella umbrella(Path root) throws Exception {
        Path remote = root.resolve("greeter.git");
        Git.init().setBare(true).setDirectory(remote.toFile()).setInitialBranch("main").call().close();
        Path seed = root.resolve("seed");
        try (Git git = Git.cloneRepository().setURI(remote.toUri().toString()).setDirectory(seed.toFile()).call()) {
            Files.writeString(seed.resolve("Greeter.java"), "class Greeter {}");
            git.add().addFilepattern(".").call();
            git.commit().setMessage("seed").call();
            git.push().setRemote("origin").add("HEAD:refs/heads/main").call();
        }
        Path dir = root.resolve("umbrella");
        try (Git git = Git.init().setDirectory(dir.toFile()).setInitialBranch("main").call()) {
            Files.writeString(dir.resolve("README"), "umbrella");
            git.add().addFilepattern("README").call();
            git.commit().setMessage("umbrella").call();
            git.submoduleAdd().setPath("greeter").setURI(remote.toUri().toString()).call().close();
            git.commit().setMessage("add greeter").call();
            return new Umbrella(dir, dir.resolve("greeter"), remote, git.getRepository().resolve(Constants.HEAD));
        }
    }

    @Test
    void savesListsAndRevertsInASubmodule(@TempDir Path root) throws Exception {
        Umbrella umbrella = umbrella(root);
        assertTrue(Files.isRegularFile(umbrella.sub().resolve(".git")), "a submodule's .git is a file");
        ProjectVcs vcs = new ProjectVcs(umbrella.sub());
        assertTrue(vcs.isRepo());
        assertTrue(vcs.sharedRepository());
        String seed = vcs.head();

        Files.writeString(umbrella.sub().resolve("Greeter.java"), "class Greeter { int a; }");
        assertEquals(List.of("Greeter.java"), List.copyOf(vcs.status().modified()));
        assertTrue(vcs.checkpoint(VersionOrigin.SAVE, "one") != null);
        List<ProjectVcs.CommitInfo> history = vcs.history();
        assertEquals("one", history.getFirst().message());
        assertEquals(List.of("one", "seed"), history.stream().map(ProjectVcs.CommitInfo::message).toList(),
                "the submodule's own history, none of the umbrella's commits");

        vcs.restoreTo(seed);
        assertEquals("class Greeter {}", Files.readString(umbrella.sub().resolve("Greeter.java")));
        assertEquals(3, vcs.history().size(), "a revert is a new version on top");

        try (Git git = Git.open(umbrella.dir().toFile())) {
            // A version written through a misread work tree would land here, moving the umbrella's HEAD.
            assertEquals(umbrella.head(), git.getRepository().resolve(Constants.HEAD), "the umbrella's history untouched");
            assertEquals(List.of("greeter"), List.copyOf(git.status().call().getModified()),
                    "the umbrella sees only its submodule moved");
        }
        assertFalse(Files.exists(umbrella.dir().resolve(".botmaker")), "nothing written beside the umbrella");
    }

    @Test
    void keepsStudioStateOutInTheModulesDirectory(@TempDir Path root) throws Exception {
        Umbrella umbrella = umbrella(root);
        new ProjectVcs(umbrella.sub()).keepStudioStateOut();
        Path exclude = umbrella.dir().resolve(".git/modules/greeter/info/exclude");
        assertTrue(Files.readString(exclude).lines().anyMatch("/.botmaker/"::equals));
        Files.createDirectories(umbrella.sub().resolve(".botmaker"));
        Files.writeString(umbrella.sub().resolve(".botmaker/core.lock"), "1");
        assertTrue(new ProjectVcs(umbrella.sub()).status().untracked().isEmpty(), "the lock is no change");
    }

    @Test
    void pushesASubmodulesVersionToItsRemote(@TempDir Path root) throws Exception {
        Umbrella umbrella = umbrella(root);
        ProjectVcs vcs = new ProjectVcs(umbrella.sub());
        try (Git git = vcs.open()) {
            git.checkout().setName("main").call(); // a submodule is checked out detached
        }
        Files.writeString(umbrella.sub().resolve("Greeter.java"), "class Greeter { int b; }");
        vcs.checkpoint(VersionOrigin.SAVE, "pushed");
        vcs.push("origin", "main", null, false);
        try (Git bare = Git.open(umbrella.remote().toFile())) {
            assertEquals(vcs.head(), bare.getRepository().resolve("refs/heads/main").name());
        }
    }
}
