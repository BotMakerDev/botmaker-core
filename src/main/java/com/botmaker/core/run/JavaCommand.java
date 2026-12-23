// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run;

import com.botmaker.core.config.AppPaths;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Another program of BotMaker's as a command: this process's Java, classpath and module path (where
 * {@code javafx:run} puts JavaFX, which the plugin contract's signatures name), the native access the bot's capture
 * needs, and the sandbox when there is one.
 */
public final class JavaCommand {

    private JavaCommand() {}

    /** @param options the JVM's own, such as {@code -Xmx256m} */
    public static List<String> of(List<String> options, String mainClass, List<String> arguments) {
        List<String> command = new ArrayList<>();
        command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
        command.add("--enable-native-access=ALL-UNNAMED");
        String modules = System.getProperty("jdk.module.path");
        if (modules != null && !modules.isBlank()) {
            command.addAll(List.of("--module-path", modules, "--add-modules", "ALL-MODULE-PATH"));
        }
        String sandbox = System.getProperty(AppPaths.HOME_PROPERTY);
        if (sandbox != null && !sandbox.isBlank()) command.add("-D" + AppPaths.HOME_PROPERTY + "=" + sandbox);
        command.addAll(options);
        command.addAll(List.of("-cp", System.getProperty("java.class.path"), mainClass));
        command.addAll(arguments);
        return command;
    }
}
