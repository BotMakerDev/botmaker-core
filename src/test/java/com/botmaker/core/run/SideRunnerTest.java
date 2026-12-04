// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SideRunnerTest {

    @TempDir
    Path dir;

    @Test
    void aFolderWithNoBotIsRefused() {
        IOException refused = assertThrows(IOException.class, () -> new SideRunner().start(dir, Map.of(), Map.of()));
        assertTrue(refused.getMessage().startsWith("There is no bot in"), refused.getMessage());
    }
}
