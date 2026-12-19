// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
package com.botmaker.core.server;

import com.botmaker.cli.project.Poms;
import com.botmaker.core.project.ProjectConfig;
import com.botmaker.core.project.StudioProjectSettings;
import com.botmaker.core.project.UserLibrary;
import com.botmaker.core.project.vcs.ProjectVcs;
import com.botmaker.core.project.vcs.VersionOrigin;
import com.botmaker.core.plugin.PluginHost;
import com.botmaker.core.services.MavenService;
import com.botmaker.plugin.api.Showcase;
import com.botmaker.plugin.host.LoadedPlugin;
import com.botmaker.plugin.host.PluginCoordinate;
import com.botmaker.plugin.host.PluginLoader;
import com.botmaker.shared.tools.UserDirs;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The showcase bots of this PC (plan {@code 2026-12-19-plugin-window-guidance.md} phase 7; spec
 * {@code 2026-12-19-plugin-project-design.md} § The showcase bot): one per plugin, {@code <config>/showcases/<g>/<a>/},
 * made on first use and never published. It is a blank bot on the plugin's local build, dev mode on, whose class
 * {@value ShowcaseFill#CLASS} holds a sample of each of the plugin's types; the plugin window's <i>Looks like</i> tab
 * draws it. A git project of this PC, each fill a commit, as a plugin's host project is.
 */
public final class Showcases {

    /** The folder under {@link UserDirs#config()} that holds them. */
    static final String FOLDER = "showcases";

    private final Path root;

    Showcases(Path root) {
        this.root = root;
    }

    /** The showcases of this PC, under its config folder. */
    public static Showcases ofThisPc() {
        return new Showcases(UserDirs.config().resolve(FOLDER));
    }

    /** Where {@code plugin}'s showcase lives, made or not. */
    public Path folder(Poms.Dependency plugin) {
        return root.resolve(plugin.groupId()).resolve(plugin.artifactId());
    }

    /**
     * {@code plugin}'s showcase, ready to bind: made when it is not, else its pin of the plugin moved to
     * {@code plugin}'s version and dev mode on, as a try moves a bot.
     */
    public Ready ready(Poms.Dependency plugin) throws IOException {
        Path dir = folder(plugin);
        // Each part made when it is missing, so a make that stopped halfway is finished by the next.
        if (!Files.isRegularFile(dir.resolve("pom.xml"))) {
            // Its class first: the package is read off its main, the folder's own name being no Java package.
            Path looks = ShowcaseFill.looksFile(dir);
            Files.createDirectories(looks.getParent());
            if (!Files.exists(looks)) Files.writeString(looks, ShowcaseFill.emptyLooks());
            ProjectConfig config = ProjectConfig.forDirectory(dir);
            Files.writeString(dir.resolve("pom.xml"), MavenService.blankPomXml(config, Optional.empty()));
        }
        Optional<String> pinned = MavenService.readDependencyVersion(dir, plugin.groupId(), plugin.artifactId());
        if (pinned.isEmpty()) {
            MavenService.installPlugin(dir, new UserLibrary(plugin.groupId(), plugin.artifactId(), plugin.version()),
                    List.of());
        } else if (!pinned.get().equals(plugin.version())) {
            MavenService.setDependencyVersions(dir, Map.of(plugin.coordinate(), plugin.version()));
        }
        devMode(dir);
        if (!Files.exists(dir.resolve(".git"))) new ProjectVcs(dir).init();
        return new Ready(dir, plugin, !Files.exists(filledMark(dir)));
    }

    /**
     * A showcase ready to bind: its folder, the plugin it shows, and whether it is new (no fill has written its declared
     * values yet).
     */
    public record Ready(Path folder, Poms.Dependency plugin, boolean made) {
    }

    /** The file whose presence says a fill wrote the showcase's declared values. */
    private static Path filledMark(Path dir) {
        return dir.resolve(ProjectConfig.STUDIO_DIR).resolve(FILLED);
    }

    /** The showcase in {@code dir} marked as filled: from now on {@link #ready} finds it made. */
    static void markFilled(Path dir) throws IOException {
        Path mark = filledMark(dir);
        Files.createDirectories(mark.getParent());
        Files.writeString(mark, "");
    }

    /** {@link #filledMark}'s name. */
    private static final String FILLED = "showcase-filled";

    /**
     * {@code project}, the showcase {@code ready} names open with the plugin's build bound, filled ({@link
     * ShowcaseFill}) and committed: what was left out, a line each.
     */
    static List<String> fill(OpenProject project, Ready ready) throws IOException {
        PluginCoordinate coordinate = new PluginCoordinate(ready.plugin().groupId(), ready.plugin().artifactId());
        List<String> said = project.filled((values, services) -> {
            LoadedPlugin loaded = PluginHost.plugin(coordinate).orElseThrow(() -> new IllegalArgumentException(
                    coordinate + " did not load in its showcase" + failures()));
            Showcase showcase = loaded.plugin().showcase();
            return new ShowcaseFill(project.config(), loaded, values::written)
                    .fill(showcase, ready.made(), values, services).said();
        });
        if (ready.made()) markFilled(ready.folder());
        new ProjectVcs(ready.folder()).checkpoint(VersionOrigin.CREATE,
                ready.made() ? "The showcase made" : "The showcase bound again");
        return said;
    }

    /** The bind's failures, said after a colon; empty with none. */
    private static String failures() {
        List<String> failed = PluginHost.failures().stream().map(PluginLoader.PluginFailure::toString).toList();
        return failed.isEmpty() ? "." : ": " + String.join("; ", failed);
    }

    private static void devMode(Path dir) throws IOException {
        Path studio = dir.resolve(ProjectConfig.STUDIO_DIR);
        StudioProjectSettings settings = StudioProjectSettings.read(studio);
        if (!settings.devMode()) settings.withDevMode(true).write(studio);
    }
}
