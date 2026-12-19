// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
package com.botmaker.core.project;

import com.botmaker.cli.project.PluginModules;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Optional;

/**
 * What a project folder is (plan {@code 2026-12-19-plugin-project.md} phase 1): a bot, or a plugin's repository (a
 * library and its {@code -plugin} module, or a plugin alone), read from its poms as data, never built.
 */
public enum ProjectKind {
    BOT("bot", "Bot"),
    PLUGIN("plugin", "Plugin"),
    UNKNOWN("unknown", "Unknown");

    private final String id;
    private final String displayName;

    ProjectKind(String id, String displayName) {
        this.id = id;
        this.displayName = displayName;
    }

    public String id() {
        return id;
    }

    public String displayName() {
        return displayName;
    }

    public static ProjectKind fromId(String id) {
        return Arrays.stream(values()).filter(kind -> kind.id.equals(id)).findFirst().orElse(UNKNOWN);
    }

    /**
     * The kind of {@code dir}: {@link #PLUGIN} when it, or the repository it is a module of, holds a plugin
     * ({@link PluginModules}); {@link #BOT} for another folder with a pom; {@link #UNKNOWN} without one.
     */
    public static ProjectKind of(Path dir) {
        Path folder = dir.toAbsolutePath().normalize();
        if (!Files.isRegularFile(folder.resolve("pom.xml"))) return UNKNOWN;
        return pluginRepository(folder).isPresent() ? PLUGIN : BOT;
    }

    /**
     * The plugin repository {@code dir} is: itself when it holds a plugin, its parent when {@code dir} is that
     * parent's plugin module; empty when neither.
     */
    public static Optional<Path> pluginRepository(Path dir) {
        Path folder = dir.toAbsolutePath().normalize();
        Optional<PluginModules.Found> own = found(folder);
        Path parent = folder.getParent();
        if (own.isPresent() && own.get().root() && parent != null) {
            // A -plugin module declares the plugin itself: its repository is the aggregator that lists it.
            Optional<PluginModules.Found> above = found(parent);
            if (above.isPresent() && !above.get().root() && parent.resolve(above.get().module()).normalize()
                    .equals(folder)) {
                return Optional.of(parent);
            }
        }
        return own.map(found -> folder);
    }

    private static Optional<PluginModules.Found> found(Path dir) {
        try {
            return PluginModules.find(module -> {
                Path pom = (module.isEmpty() ? dir : dir.resolve(module)).resolve("pom.xml");
                return Files.isRegularFile(pom) ? Optional.of(Files.readString(pom)) : Optional.empty();
            });
        } catch (IOException | RuntimeException unreadable) {
            return Optional.empty();
        }
    }
}
