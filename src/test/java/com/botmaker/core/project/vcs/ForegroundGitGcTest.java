// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.project.vcs;

import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.lib.ConfigConstants;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;

/** {@link ForegroundGitGc} reaches a repository no test configured, one the core opens itself included. */
class ForegroundGitGcTest {

    @Test
    void aRepositoryCollectsInTheCallingThread(@TempDir Path root) throws Exception {
        ProjectVcs vcs = new ProjectVcs(root, "alice", "alice@users.noreply.github.com");
        vcs.init();

        try (Git git = Git.open(root.toFile())) {
            assertFalse(git.getRepository().getConfig().getBoolean(ConfigConstants.CONFIG_GC_SECTION,
                    ConfigConstants.CONFIG_KEY_AUTODETACH, true));
        }
    }
}
