// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run;

import com.botmaker.core.config.AppPaths;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JavaCommandTest {

    private static final String MODULES = "jdk.module.path";
    private final Map<String, String> before = new HashMap<>();

    @BeforeEach
    void keep() {
        for (String each : List.of(MODULES, AppPaths.HOME_PROPERTY)) before.put(each, System.getProperty(each));
    }

    @AfterEach
    void putBack() {
        before.forEach(JavaCommandTest::set);
    }

    private static void set(String property, String value) {
        if (value == null) System.clearProperty(property);
        else System.setProperty(property, value);
    }

    @Test
    void theClassAndItsArgumentsComeLastOnThisProcesssClasspath() {
        set(MODULES, null);
        set(AppPaths.HOME_PROPERTY, null);
        List<String> command = JavaCommand.of(List.of("-Xmx64m"), "a.Main", List.of("--dir", "with space"));
        assertTrue(command.getFirst().startsWith(System.getProperty("java.home")), command.getFirst());
        assertEquals(List.of("--enable-native-access=ALL-UNNAMED", "-Xmx64m", "-cp",
                System.getProperty("java.class.path"), "a.Main", "--dir", "with space"),
                command.subList(1, command.size()));
    }

    @Test
    void theModulePathAndTheSandboxAreHandedOn() {
        set(MODULES, "/fx");
        set(AppPaths.HOME_PROPERTY, "/box");
        List<String> command = JavaCommand.of(List.of(), "a.Main", List.of());
        assertEquals(List.of("--module-path", "/fx", "--add-modules", "ALL-MODULE-PATH",
                "-D" + AppPaths.HOME_PROPERTY + "=/box"), command.subList(2, 7));
        assertEquals("a.Main", command.getLast());
    }
}
