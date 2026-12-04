// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.project.params;

import com.botmaker.core.project.ProjectConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A pool made in the Parameters window lives in its group's one file (2026-12-04; two copies until then). */
class JavaPoolsTest {

    @Test
    void aPoolIsWrittenInItsGroupAndARemoveTakesItOut(@TempDir Path root) throws IOException {
        ProjectConfig config = ProjectConfig.forProject("refbot", root);
        Files.createDirectories(config.mainPackageDir());
        PoolEdits.Shape guilds = new PoolEdits.Shape(JavaPools.groupFor("Farm"), "guild", "Farm", "guild",
                String.class, String.class, false, List.of("\"Night Owls\"", "\"Dawn Riders\""), List.of(), 0, 3,
                false);

        assertTrue(JavaPools.put(config, null, guilds));

        Path file = config.parametersPackageDir().resolve("bot/FarmPools.java");
        String written = Files.readString(file);
        assertTrue(written.contains("@Pools") && written.contains("\"Dawn Riders\"") && written.contains(".each(3)"),
                written);
        assertFalse(Files.exists(config.projectPath().resolve("starting-params")), "no starting copy is made");

        assertTrue(JavaPools.remove(config, null, "FarmPools", "guild"));
        assertFalse(PoolEdits.has(Files.readString(file), "FarmPools", "guild"));
    }
}
