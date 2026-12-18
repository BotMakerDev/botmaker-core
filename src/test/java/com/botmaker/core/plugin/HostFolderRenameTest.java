// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.plugin;

import com.botmaker.core.project.vcs.VersionOrigin;
import com.botmaker.plugin.host.PluginCoordinate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A plugin under a new coordinate starts this PC's values from its former one's, which stays (decision 6). */
class HostFolderRenameTest {

    private static final PluginCoordinate FORMER = new PluginCoordinate("com.github.BotMakerDev", "botmaker-sdk");
    private static final PluginCoordinate NOW =
            new PluginCoordinate("com.github.BotMakerDev.botmaker-sdk", "sdk-plugin");

    @TempDir
    Path root;

    @Test
    void theNewFolderIsACopyInTheNewPackageAndTheFormerStays() throws IOException {
        Path former = HostValues.folder(root, FORMER);
        HostProject old = new HostProject(former, FORMER);
        assertEquals(Optional.empty(), old.ready("1.14.0"));
        Files.writeString(old.sources().resolve("Accounts.java"), "package " + HostValues.packageOf(FORMER)
                + ";\n\npublic final class Accounts {\n    public static int count() { return 3; }\n}\n");
        assertEquals(Optional.empty(), old.commit(VersionOrigin.SAVE, "Added an account"));

        assertEquals(Optional.empty(), HostFolderRename.adopt(root, NOW, List.of(FORMER)));

        HostProject copy = new HostProject(HostValues.folder(root, NOW), NOW);
        assertTrue(copy.isProject());
        assertEquals(HostFolderRename.BEFORE_ANY_RELEASE, copy.version(),
                "its pom names the new coordinate as written before any release, so the first bind repairs it");
        assertTrue(HostValues.compare(copy.version(), "0.1.0") < 0, "the new plugin's first release is newer");
        String moved = Files.readString(copy.sources().resolve("Accounts.java"));
        assertTrue(moved.startsWith("package " + HostValues.packageOf(NOW) + ";"), moved);
        assertTrue(moved.contains("return 3;"), "the values are the former's");
        assertFalse(Files.exists(copy.sourceRoot().resolve("com_github_botmakerdev").resolve("botmaker_sdk")),
                "nothing is left in the former package");
        assertTrue(copy.vcs().history().stream().anyMatch(each -> each.message().contains("Added an account")),
                "the former history comes along");
        assertTrue(Files.isRegularFile(old.sources().resolve("Accounts.java")), "the former folder stays as it was");

        int commits = copy.vcs().history().size();
        assertEquals(Optional.empty(), HostFolderRename.adopt(root, NOW, List.of(FORMER)));
        assertEquals(commits, copy.vcs().history().size(), "a second bind adopts nothing");
    }

    @Test
    void noFormerFolderMakesNothing() {
        assertEquals(Optional.empty(), HostFolderRename.adopt(root, NOW, List.of(FORMER)));
        assertFalse(Files.exists(HostValues.folder(root, NOW)));
    }
}
