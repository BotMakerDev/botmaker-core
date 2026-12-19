// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.sharing;

import com.botmaker.cli.catalog.BotChecks;
import com.botmaker.cli.catalog.EntryGate;
import com.botmaker.cli.catalog.EntryPath;
import com.botmaker.cli.catalog.Finding;
import com.botmaker.cli.publish.CatalogPr;
import com.botmaker.cli.publish.Checks;
import com.botmaker.cli.publish.Listener;
import com.botmaker.cli.publish.PublishTarget;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;

/**
 * The checks Studio's Publish runs on the saved version before it is tagged (2026-10-24): the catalog's rule 6 on the
 * pom (a catalog plugin, each at a released version), and rule 8 (a class holds {@code main}) on Studio's own build in
 * {@code target/classes}. Rule 7, the compile, is Studio's own and the catalog's: Studio resolves with Maven Resolver,
 * not a {@code mvn} it could shell to, and the catalog's check compiles the tag anyway. A plugin project's checks are
 * the cli's {@code plugin publish}'s, on its folder and on its published jar.
 */
final class StudioChecks implements Checks {

    private final CatalogPr.Reader catalog;
    private final Consumer<PublishPlan.Step> begin;

    private final Checks plugin;

    /**
     * @param plugin a plugin project's checks, the cli's {@code plugin publish}'s ({@code PluginChecks}): a plugin
     *               project publishes from Studio since plan {@code 2026-12-19-plugin-project.md} phase 9
     */
    StudioChecks(CatalogPr.Reader catalog, Consumer<PublishPlan.Step> begin, Checks plugin) {
        this.catalog = catalog;
        this.begin = begin;
        this.plugin = plugin;
    }

    @Override
    public Result folder(PublishTarget target, Listener listener) {
        begin.accept(PublishPlan.Step.CHECK);
        if (target.kind() == EntryPath.Kind.PLUGIN) return plugin.folder(target, listener);
        String path = EntryPath.bot(target.repo());
        try {
            List<Finding> findings = BotChecks.checkPom(target.dir().resolve("pom.xml"), path,
                    EntryGate.pluginRepos(catalog.catalog()));
            if (!Finding.refused(findings)) findings = BotChecks.checkIcon(target.dir(), path);
            if (!Finding.refused(findings)) {
                Path classes = target.dir().resolve("target").resolve("classes");
                if (Files.isDirectory(classes)) {
                    findings = BotChecks.checkClasses(classes, path);
                } else {
                    listener.warn("Not built on this computer yet, so the class holding main was not looked for; the"
                            + " catalog's check builds it.");
                }
            }
            findings.stream().filter(f -> f.severity() != Finding.Severity.ERROR).forEach(f -> listener.warn(f.message()));
            List<String> errors = findings.stream().filter(f -> f.severity() == Finding.Severity.ERROR)
                    .map(Finding::message).toList();
            return errors.isEmpty() ? Result.passed() : Result.refused(String.join("\n", errors));
        } catch (IOException e) {
            return Result.refused(e.getMessage());
        }
    }

    @Override
    public Result published(String coordinate, Listener listener) {
        return plugin.published(coordinate, listener);
    }
}
