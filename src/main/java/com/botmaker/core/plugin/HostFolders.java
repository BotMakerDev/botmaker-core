// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.plugin;

import com.botmaker.plugin.api.History;
import com.botmaker.plugin.api.source.ManagedValue;
import com.botmaker.plugin.api.source.PluginValues;
import com.botmaker.java.grammar.ValueGrammar;
import com.botmaker.plugin.host.LoadedPlugin;
import com.botmaker.plugin.host.PluginCoordinate;
import com.botmaker.shared.tools.UserDirs;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/**
 * Which {@link HostValues} serves each plugin's {@code StudioServices.hostValues()} (2026-11-12, the user's call): the
 * newest version of the plugin this process has bound, home or a project's, serves the folder alone. A project that
 * pins an older version gets that copy, never one of its own, so an older version never writes the folder; one
 * {@code HostValues} per coordinate, so two bindings never write it at once.
 *
 * <p>What a version declares and the jars it compiles against are kept from the bind that brought it, so the newest
 * version still serves after a project's older one replaced it on the loader.
 */
public final class HostFolders {

    /** The served copy per plugin, by its coordinate with BotMaker's two groupIds as one. */
    private static final Map<String, Served> SERVED = new ConcurrentHashMap<>();

    /** The root the folders are under: {@code UserDirs.config()}, a test's own folder while it runs. */
    private static volatile Path root;

    private HostFolders() {}

    /**
     * The copy that serves one plugin, the version it is, and when its jar was built, which tells two builds of one
     * {@code -SNAPSHOT} apart ({@link #builtAt}).
     */
    record Served(String version, long builtAt, HostValues values, AtomicReference<ValueGrammar> grammar) {

        /**
         * Whether a build at {@code version}, its jar written at {@code builtAt}, leaves this copy serving. Any other
         * build of one dev version takes over, not only a later one: the home's copy of a jar carries the time it was
         * copied.
         */
        boolean staysOver(String version, long builtAt) {
            int newer = HostValues.compare(version, this.version);
            return newer < 0
                    || newer == 0 && (builtAt == this.builtAt || !ReleasedPlugins.isDevVersion(version));
        }
    }

    /**
     * Takes in what a bind brought: each plugin newer than the copy serving it, by version or as another build of the
     * same dev version, now serves instead, its declared values and {@code classpath} with it. A build whose
     * declaration fails leaves the copy serving now as it is.
     */
    static void bound(List<LoadedPlugin> plugins, List<String> classpath) {
        List<Path> compiled = classpath.stream().map(Path::of).toList();
        for (LoadedPlugin plugin : plugins) {
            String version = ReleasedPlugins.versionOf(plugin.jar());
            List<ManagedValue<?>> declared;
            try {
                declared = plugin.plugin().managedValues();
            } catch (RuntimeException | LinkageError e) {
                continue;
            }
            boolean keeps = declared.stream().anyMatch(ManagedValue::onHost);
            PluginCoordinate folder = canonical(plugin.coordinate());
            long builtAt = builtAt(plugin.jar());
            // The copy serving now stays for the same build: a plugin that kept its PluginValues keeps the one that
            // serves. A build made again under its version (a -SNAPSHOT) may declare other values, so it serves.
            // The grammar a copy reads with is its build's of the latest bind that loaded that build (2026-11-28): a
            // rebind's class loader makes objects the first bind's grammar refuses, and the grammar bound now may be
            // no project's or a project's without this plugin, while the copy serves on with or without a bot.
            ValueGrammar grammar = PluginHost.grammar();
            SERVED.compute(key(folder), (key, now) -> {
                if (now != null && now.staysOver(version, builtAt)) {
                    if (now.version().equals(version) && now.builtAt() == builtAt) now.grammar().set(grammar);
                    return now;
                }
                if (!keeps) return null; // a newer version that keeps nothing of this PC ends the older copy's serving
                // A plugin under a new coordinate starts from what its former one kept (2026-12-19, decision 6).
                HostFolderRename.adopt(root(), folder, plugin.formerly().stream().map(HostFolders::canonical).toList())
                        .ifPresent(why -> HomeServices.BARE.log().warn(why));
                AtomicReference<ValueGrammar> reads = new AtomicReference<>(grammar);
                Supplier<ValueGrammar> asked = () -> PluginHost.working()
                        .map(set -> asking(folder, version, builtAt, set.plugins(), set.grammar(), reads::get))
                        .orElseGet(reads::get);
                Supplier<ValueGrammar> opened = () -> PluginHost.working()
                        .map(set -> opening(folder, set.plugins(), set.grammar(), reads::get))
                        .orElseGet(reads::get);
                return new Served(version, builtAt, new HostValues(root(), folder, version, declared, asked, opened,
                        HomeServices.BARE, () -> compiled), reads);
            });
        }
    }

    /**
     * The grammar one value of {@code folder} is opened with for its asker: {@code grammar}, the asking set's, when that
     * set binds the plugin at any version, else {@code latest}. The asker reads the value as its own class, so an object
     * of another version's loader reads as nothing: the home plugins on a newer SDK left GoogleSignIn, on an older one,
     * with no account to deal (2026-12-22). A shape the older version does not know still reads as nothing. What the
     * folder is written and repaired by stays the serving version's ({@link #asking}).
     */
    static ValueGrammar opening(PluginCoordinate folder, List<LoadedPlugin> bound, ValueGrammar grammar,
                                Supplier<ValueGrammar> latest) {
        boolean binds = grammar != null
                && bound.stream().anyMatch(plugin -> canonical(plugin.coordinate()).equals(folder));
        return binds ? grammar : latest.get();
    }

    /**
     * The grammar {@code folder}'s holders are created and repaired with: {@code grammar}, the asking set's, when that
     * set binds the very build serving them ({@code version}, its jar written at {@code builtAt}; two open bots each
     * load the plugin in a loader of their own, 2026-12-09); else {@code latest}, the grammar of the latest bind that
     * loaded the serving build: an older version's grammar would repair the serving version's shape wrong.
     */
    static ValueGrammar asking(PluginCoordinate folder, String version, long builtAt, List<LoadedPlugin> bound,
                               ValueGrammar grammar, Supplier<ValueGrammar> latest) {
        boolean binds = grammar != null && bound.stream().anyMatch(plugin ->
                canonical(plugin.coordinate()).equals(folder)
                        && version.equals(ReleasedPlugins.versionOf(plugin.jar()))
                        && builtAt == builtAt(plugin.jar()));
        return binds ? grammar : latest.get();
    }

    /**
     * The values of this PC {@code plugin} reads and writes: the newest version's copy, or {@link PluginValues#NONE}
     * for a plugin that declares none.
     */
    public static PluginValues of(LoadedPlugin plugin) {
        Served served = plugin == null ? null : SERVED.get(key(canonical(plugin.coordinate())));
        return served == null ? PluginValues.NONE : served.values();
    }

    /** The undo of {@code plugin}'s values of this PC, the serving copy's, or {@link History#NONE} when it keeps none. */
    public static History historyOf(LoadedPlugin plugin) {
        Served served = plugin == null ? null : SERVED.get(key(canonical(plugin.coordinate())));
        return served == null ? History.NONE : served.values().history();
    }

    /** The version serving {@code coordinate}'s values of this PC, or empty for none. */
    static String servingVersion(PluginCoordinate coordinate) {
        Served served = SERVED.get(key(canonical(coordinate)));
        return served == null ? "" : served.version();
    }

    /**
     * Why {@code dir} is never opened as a project, when it lies under the plugins' folders of this PC (2026-11-13, the
     * user's call: only the plugin's own windows show and change one); empty for any other folder.
     */
    public static Optional<String> ownedByAPlugin(Path dir) {
        Path wanted = dir.toAbsolutePath().normalize();
        // Real paths both: a short name or a link spells the same folder another way.
        if (!real(wanted).startsWith(real(HostValues.plugins(root())))) {
            return Optional.empty();
        }
        return Optional.of(wanted + " keeps a plugin's values of this PC: that plugin's own windows show and change "
                + "them, so it is not opened as a project.");
    }

    /** {@code path}'s real path, or its absolute normal form when it is not there to resolve. */
    private static Path real(Path path) {
        Path absolute = path.toAbsolutePath().normalize();
        try {
            return absolute.toRealPath();
        } catch (IOException | RuntimeException e) {
            return absolute;
        }
    }

    /** Puts the folders under {@code folder}, forgetting every served copy; null puts them back. For tests. */
    static void rootAt(Path folder) {
        root = folder;
        SERVED.clear();
    }

    /** The folder the plugins' folders are under, which a run's plan names for its plugins' values of this PC. */
    public static Path root() {
        Path at = root;
        return at != null ? at : UserDirs.config();
    }

    /**
     * Readies every served folder for a run (2026-11-15, {@code HostValues.readyForRun}): what cannot be readied is
     * said, never refused, and the run's plugins are refused that write with why.
     */
    public static List<String> readyForRun() {
        List<String> said = new ArrayList<>();
        for (Served served : SERVED.values()) served.values().readyForRun().ifPresent(said::add);
        return said;
    }

    /** Commits what a run that ended wrote into each served folder, one version each labelled {@code label}. */
    public static List<String> afterRun(String label) {
        List<String> said = new ArrayList<>();
        for (Served served : SERVED.values()) served.values().commitRun(label).ifPresent(said::add);
        return said;
    }

    /** When {@code jar} was last written, or 0 when that cannot be read. */
    private static long builtAt(Path jar) {
        try {
            return Files.getLastModifiedTime(jar).toMillis();
        } catch (IOException unreadable) {
            return 0;
        }
    }

    /**
     * The coordinate a plugin's folder is named by: BotMaker's two groupIds are one plugin (DuplicatePlugins), so both
     * keep their values under the current one, whichever copy a bind brought.
     */
    static PluginCoordinate canonical(PluginCoordinate coordinate) {
        return DuplicatePlugins.isBotMakerGroup(coordinate.groupId())
                ? new PluginCoordinate(BOTMAKER_GROUP, coordinate.artifactId()) : coordinate;
    }

    private static final String BOTMAKER_GROUP = "com.github.BotMakerDev";

    private static String key(PluginCoordinate coordinate) {
        return coordinate.groupId() + ":" + coordinate.artifactId();
    }
}
