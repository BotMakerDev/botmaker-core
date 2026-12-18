// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run.values;

import com.botmaker.bot.Coordinate;
import com.botmaker.core.plugin.HostFolders;
import com.botmaker.core.project.BotIdentity;
import com.botmaker.core.project.ProjectConfig;
import com.botmaker.core.project.ProjectState;
import com.botmaker.core.project.params.BotMarks;
import com.botmaker.core.services.MavenService;
import com.botmaker.plugin.host.LoadedPlugin;

import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * What an open and a rebind do to the bot's values on this PC ({@link BotValues}), once the plugins are bound and their
 * marks known: the values are refitted to the parameters as they are now.
 */
public final class BotValuesFit {

    private BotValuesFit() {}

    /** Refits; answers what it did, a line each, or nothing. */
    public static List<String> fit(ProjectConfig config, ProjectState state, Collection<LoadedPlugin> plugins) {
        Optional<Coordinate> bot = MavenService.readIdentity(config.projectPath()).flatMap(BotIdentity::toCoordinate);
        if (bot.isEmpty()) return List.of();
        BotValues values = BotValues.of(HostFolders.root(), bot.get());
        List<String> said = new ArrayList<>();
        try {
            Map<Coordinate, Coordinate> renamed = renamed(plugins);
            if (!renamed.isEmpty()) {
                values.followRenamed(renamed, "Followed " + names(renamed) + " to " + renamed.values().stream()
                        .distinct().map(Coordinate::toString).collect(Collectors.joining(", ")))
                        .ifPresent(why -> said.add("The values on this PC did not follow a renamed plugin: " + why));
            }
            BotValues.Refit refit = values.refit(BotMarks.declared(config, state, plugins));
            if (!refit.moved().isEmpty()) {
                said.add("Moved " + count(refit.moved().size()) + " on this PC after their parameters.");
            }
            if (!refit.orphaned().isEmpty()) {
                said.add(count(refit.orphaned().size()) + " on this PC match no parameter now; the Parameters"
                        + " window keeps them until each is matched or discarded.");
            }
        } catch (UncheckedIOException e) {
            said.add("The values on this PC could not be fitted to the parameters: " + e.getCause().getMessage());
        } catch (RuntimeException | LinkageError e) {
            // A stored file someone edited, or a group JDT refuses: say so, never stop the open.
            said.add("The values on this PC could not be fitted to the parameters: " + e);
        }
        return List.copyOf(said);
    }

    /** Each bound plugin's former coordinates ({@link LoadedPlugin#formerly}) to its coordinate now. */
    static Map<Coordinate, Coordinate> renamed(Collection<LoadedPlugin> plugins) {
        Map<Coordinate, Coordinate> out = new LinkedHashMap<>();
        for (LoadedPlugin plugin : plugins) {
            if (plugin.formerly().isEmpty()) continue;
            Coordinate now = Coordinate.of(plugin.coordinate().groupId(), plugin.coordinate().artifactId());
            plugin.formerly().forEach(former -> out.putIfAbsent(Coordinate.of(former.groupId(), former.artifactId()),
                    now));
        }
        return out;
    }

    private static String names(Map<Coordinate, Coordinate> renamed) {
        return renamed.keySet().stream().map(Coordinate::toString).collect(Collectors.joining(", "));
    }

    private static String count(int n) {
        return n + " value" + (n == 1 ? "" : "s");
    }
}
