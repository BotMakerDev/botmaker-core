// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
package com.botmaker.core.server;

import com.botmaker.cli.Console;
import com.botmaker.cli.Mvn;
import com.botmaker.cli.project.PluginModules;
import com.botmaker.cli.project.Poms;
import com.botmaker.core.project.ProjectConfig;
import com.botmaker.core.project.ProjectKind;
import com.botmaker.core.project.StudioProjectSettings;
import com.botmaker.core.services.MavenService;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;

/**
 * A plugin project tried in one of the user's bots (plan {@code 2026-12-19-plugin-project.md} phase 8): the plugin
 * repository installed into {@code ~/.m2}, as {@code botmaker plugin run} does, and the bot moved onto it, its dev mode
 * on and its pin of the plugin module at the local {@code -SNAPSHOT}. What the bot had before is kept, and {@link #end}
 * puts it back: the pin as it was (a {@code ${property}} pin moves its property) and dev mode on or off as it was.
 *
 * <p>A try only moves a pin the bot has: a bot that does not use the plugin is refused, adding a plugin being the
 * bot's own Plugins &amp; Libraries' act.
 */
public final class PluginTry {

    /** Puts a plugin repository into {@code ~/.m2}: empty once installed, else why not. */
    @FunctionalInterface
    public interface Installer {
        Optional<String> install(Path repository);

        /** {@code mvn install -DskipTests} in the repository, quiet. */
        static Installer maven() {
            return repository -> {
                Console console = new Console(true);
                try {
                    Mvn.Result result = new Mvn(console).run(repository, "install", "-DskipTests");
                    return result.ok() ? Optional.empty()
                            : Optional.of("the plugin did not build:\n" + result.tail(8));
                } catch (IOException e) {
                    return Optional.of("Maven could not run: " + e.getMessage());
                }
            };
        }
    }

    private final Path repository;
    private final Path bot;
    private final Poms.Dependency plugin;
    private final String pinned;
    private final boolean devModeBefore;

    private PluginTry(Path repository, Path bot, Poms.Dependency plugin, String pinned, boolean devModeBefore) {
        this.repository = repository;
        this.bot = bot;
        this.plugin = plugin;
        this.pinned = pinned;
        this.devModeBefore = devModeBefore;
    }

    /**
     * The plugin repository {@code repository} installed by {@code installer} and the bot in {@code bot} moved onto it.
     * Nothing of the bot is changed when the install fails.
     *
     * @throws IllegalArgumentException with the words to show, when the bot is no bot, does not use the plugin, the
     *                                  plugin is at no {@code -SNAPSHOT}, or it did not install
     */
    public static PluginTry begin(Path repository, Path bot, Installer installer) throws IOException {
        if (!Files.isRegularFile(bot.resolve("pom.xml")) || ProjectKind.pluginRepository(bot).isPresent()) {
            throw new IllegalArgumentException(bot.getFileName() + " is no bot to try the plugin in.");
        }
        Poms.Dependency plugin = Poms.coordinate(PluginModules.local(repository).resolve("pom.xml"));
        if (!plugin.version().endsWith("-SNAPSHOT")) {
            throw new IllegalArgumentException(plugin.coordinate() + " is at " + plugin.version()
                    + ", no -SNAPSHOT: dev mode loads a local build at a -SNAPSHOT version only.");
        }
        String pinned = MavenService.readDependencyVersion(bot, plugin.groupId(), plugin.artifactId())
                .orElseThrow(() -> new IllegalArgumentException(bot.getFileName() + " does not use "
                        + plugin.coordinate() + ": add it in its Plugins & Libraries first."));
        Optional<String> failed = installer.install(repository);
        if (failed.isPresent()) {
            throw new IllegalArgumentException(repository.getFileName() + " was not installed: " + failed.get());
        }
        boolean devModeBefore = StudioProjectSettings.devModeIn(bot);
        PluginTry trying = new PluginTry(repository, bot, plugin, pinned, devModeBefore);
        try {
            trying.move(plugin.version(), true);
        } catch (IOException | RuntimeException e) {
            // Half moved (the pin written, the settings not): put back what was written before saying why.
            try {
                trying.move(pinned, devModeBefore);
            } catch (IOException | RuntimeException again) {
                e.addSuppressed(again);
            }
            throw e;
        }
        return trying;
    }

    /** The bot tried in. */
    public Path bot() {
        return bot;
    }

    /** Installs the plugin again, after an edit: empty once installed, else why not. */
    public Optional<String> again(Installer installer) {
        return installer.install(repository);
    }

    /**
     * Puts back the bot's pin and dev mode as they were before the try. A pin the user moved or removed during the try
     * is theirs and stays as it is now.
     */
    public void end() throws IOException {
        boolean stillOurs = MavenService.readDependencyVersion(bot, plugin.groupId(), plugin.artifactId())
                .filter(plugin.version()::equals).isPresent();
        if (stillOurs) MavenService.setDependencyVersions(bot, Map.of(plugin.coordinate(), pinned));
        Path studio = bot.resolve(ProjectConfig.STUDIO_DIR);
        StudioProjectSettings settings = StudioProjectSettings.read(studio);
        if (settings.devMode() != devModeBefore) settings.withDevMode(devModeBefore).write(studio);
    }

    /** What the try did to the bot, in a line. */
    public String said() {
        return bot.getFileName() + " loads " + plugin.coordinate() + ":" + plugin.version() + " in dev mode; it pinned "
                + pinned + (devModeBefore ? "" : " with dev mode off") + ", put back when the try ends.";
    }

    private void move(String version, boolean devMode) throws IOException {
        MavenService.setDependencyVersions(bot, Map.of(plugin.coordinate(), version));
        Path studio = bot.resolve(ProjectConfig.STUDIO_DIR);
        StudioProjectSettings settings = StudioProjectSettings.read(studio);
        if (settings.devMode() != devMode) settings.withDevMode(devMode).write(studio);
    }
}
