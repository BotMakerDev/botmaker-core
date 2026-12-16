// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.services.upgrade;

import com.botmaker.plugin.api.source.ManagedValue;
import com.botmaker.plugin.host.LoadedPlugin;
import com.botmaker.plugin.host.PluginCoordinate;
import com.botmaker.core.migrate.Broken;
import com.botmaker.core.migrate.Migration;
import com.botmaker.core.migrate.PluginRules;
import com.botmaker.core.migrate.Retypes;
import com.botmaker.core.migrate.Rewrite;
import com.botmaker.core.migrate.Walk;
import com.botmaker.shared.github.SemVer;
import com.botmaker.java.index.nav.Refactor;
import com.botmaker.core.parser.refactor.ReviewMarker;
import com.botmaker.core.plugin.PluginHost;
import com.botmaker.core.project.PluginFiles;
import com.botmaker.core.project.ProjectConfig;
import com.botmaker.core.project.ProjectState;
import com.botmaker.core.project.UserLibrary;
import com.botmaker.core.project.managed.ManagedRepairs;
import com.botmaker.core.project.managed.MigrationSteps;
import com.botmaker.core.project.params.JavaParameters;
import com.botmaker.java.index.BotIndex;
import com.botmaker.core.project.vcs.ProjectVcs;
import com.botmaker.core.project.vcs.VersionOrigin;
import com.botmaker.core.services.BotSources;
import com.botmaker.core.services.JitPackSearch;
import com.botmaker.core.services.MavenService;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/**
 * What changing one installed plugin's version — or taking it out — does to <em>this bot</em>, and the pass that
 * carries the bot over.
 *
 * <p>The report is asked before anything is written. The target version's jar is resolved (the project pom's
 * repositories, so a version never on this machine downloads on demand), the bot is parsed against the classpath
 * it would compile with, and the <b>author's migration engine</b> ({@code migrate.Migration}, 2026-10-16) lists
 * every element of the old API the bot uses that the new one breaks ({@link Report#broken()}), each with its uses
 * and whether a {@code @Migrate} rule in the bot covers it. Nothing is guessed: javac, over the bot against both
 * classpaths, is what says a use broke. Beside it the report carries the target release's own changelog
 * ({@link WhatsNew}), what is new ({@link ApiModel}), and what the move does to the bot's managed values
 * ({@link ManagedRepairs}).
 *
 * <p><b>The pass is never blocked (2026-09-29).</b> The bot's rules are applied; every broken element no rule names
 * gets a default rule seeded into its {@code Migrations} class and applied too — a value standing for nothing, or a
 * call deleted — marked {@code @Refactor} for the author to write over (2026-10-16, the user's last resort). A use
 * no rule can stand at is left as written, its function marked, and said back. Until 2026-10-16 the plugin said
 * where its members went ({@code @ReplacedBy}) and this class diffed the two jars by simple name and arity; the
 * plugin now says nothing about its own changes, and the author decides what replaces what.
 *
 * <p><b>It was {@code SdkUpgradeService} until 2026-09-15</b>; the coordinate is a constructor argument,
 * {@link #artifact}, and plugin #1 goes through the path every other plugin goes through.
 */
public final class PluginUpgradeService {

    private final ProjectConfig config;
    private final ProjectState state;
    private final Removal removal;
    private final JitPackSearch jitpack;

    /**
     * How a plugin leaves the pom: {@code LibraryService::removePlugin} live, which removes its editor dependencies too
     * and re-binds the plugins.
     */
    @FunctionalInterface
    public interface Removal {
        CompletableFuture<Void> remove(String groupId, String artifactId, List<UserLibrary> editorDependencies);
    }

    /**
     * Which plugin this service is about — the coordinate its jars are resolved at and whose pin the pom
     * carries. Its {@link UserLibrary#version()} is ignored: what the project currently pins is read from
     * the pom on every call, because the window may have written it since.
     */
    private final UserLibrary artifact;

    /** The SDK coordinate, which is what every caller passed implicitly until 2026-09-15. */
    public static final UserLibrary SDK =
            new UserLibrary(MavenService.SDK_GROUP_ID, MavenService.SDK_ARTIFACT_ID, "");

    public PluginUpgradeService(ProjectConfig config, ProjectState state,
                                Removal removal, JitPackSearch jitpack,
                                UserLibrary artifact) {
        this.config = config;
        this.state = state;
        this.removal = removal;
        this.jitpack = jitpack;
        this.artifact = artifact;
    }

    // =========================================================================
    // THE REPORT
    // =========================================================================

    /**
     * One section of the target's changelog, newest first — the only list a report carries that states a
     * reason to move rather than a cost.
     */
    public record Highlight(String version, String date, List<String> lines) {}

    /** Which question a report answers; the sentence above its lists differs, the engine does not. */
    public enum Operation {

        /** The target is newer than what the pom pins. */
        UPGRADE,

        /** The target is older. */
        DOWNGRADE,

        /** The plugin goes. */
        REMOVAL
    }

    /**
     * The whole answer to "what happens if I move to this version".
     *
     * @param highlights   the target release's own changelog for the span crossed, newest first ({@link WhatsNew})
     * @param addedBySince the new API grouped by the release it arrived in, newest first ({@link ApiModel#additions})
     * @param broken       each old element the bot uses that the move breaks, with its uses and its rule's state
     * @param problems     what could not be read — separate on purpose: an empty {@code broken} means something
     *                     else when this is not empty too
     * @param values       what the move does to the bot's managed values, one sentence each ({@link ManagedRepairs})
     * @param stranded     the open sets the bot holds values of that the target no longer declares
     *                     ({@link MigrationSteps#stranded}): the window offers to migrate them first
     */
    public record Report(String from, String to,
                         Operation operation,
                         List<Highlight> highlights,
                         Map<String, List<String>> addedBySince,
                         List<Broken> broken,
                         List<String> problems,
                         List<String> values,
                         List<MigrationSteps.Stranded> stranded) {

        public Report {
            broken = List.copyOf(broken);
            problems = List.copyOf(problems);
            values = List.copyOf(values);
            stranded = List.copyOf(stranded);
        }

        /** This report, with what {@link ValuesPlan} says about the bot's managed values. */
        Report with(ValuesPlan plan) {
            List<String> problems = new ArrayList<>(this.problems);
            problems.addAll(plan.problems());
            return new Report(from, to, operation, highlights, addedBySince, broken, problems, plan.sentences(),
                    plan.stranded());
        }

        /** Everything new, as one list. */
        public List<String> added() {
            return addedBySince.values().stream().flatMap(List::stream).toList();
        }

        /** The broken elements a rule the author wrote covers. */
        public List<Broken> covered() {
            return broken.stream().filter(b -> b.state() == Broken.State.WRITTEN).toList();
        }

        /** The broken elements no written rule covers: the pass seeds a default rule for each it can. */
        public List<Broken> open() {
            return broken.stream().filter(b -> b.state() != Broken.State.WRITTEN).toList();
        }

        /** How many uses of a broken element the bot has. */
        public int uses() {
            return broken.stream().mapToInt(b -> b.sites().size()).sum();
        }

        /** True when the scan ran cleanly and found nothing that would stop this bot compiling. */
        public boolean nothingBreaks() {
            return broken.isEmpty() && problems.isEmpty();
        }

        /** True when the scan could not answer the question, whatever the other lists say. */
        public boolean isIncomplete() {
            return !problems.isEmpty();
        }

        static Report unavailable(String from, String to, Operation operation, String problem) {
            return new Report(from, to, operation, List.of(), Map.of(), List.of(), List.of(problem), List.of(),
                    List.of());
        }

        /** Which way this pair of versions goes; {@link Operation#REMOVAL} is never derived. */
        static Operation operationFor(String from, String to) {
            if (from.isBlank() || to.isBlank()) return Operation.UPGRADE;
            return ApiModel.compareVersions(ApiModel.strip(to), ApiModel.strip(from)) < 0
                    ? Operation.DOWNGRADE
                    : Operation.UPGRADE;
        }
    }

    // =========================================================================
    // ENTRY POINTS
    // =========================================================================

    /**
     * The version of {@link #artifact} the project pom pins right now, {@code ""} when it pins none — read from
     * the pom on every call, since a stale answer would offer an upgrade the project has already had.
     */
    public String currentVersion() {
        return MavenService.readDependencyVersion(
                config.projectPath(), artifact.groupId(), artifact.artifactId()).orElse("");
    }

    /** The bot's folder. */
    public Path projectPath() {
        return config.projectPath();
    }

    /** {@code groupId:artifactId} — what this service is pointed at, and the key its pom write is made by. */
    public String coordinate() {
        return artifact.groupId() + ":" + artifact.artifactId();
    }

    /** What to call this plugin in a sentence — "SDK" for plugin #1, the artifact id for everybody else. */
    public String displayName() {
        return name();
    }

    /**
     * The version a row starts on and <i>Update all</i> moves to: the newest build only when it is newer than
     * what the pom pins, the installed one otherwise. A newest behind the installed one (a pin JitPack has not
     * built yet) is still offered, never preselected — that would make opening the window propose a downgrade
     * (2026-10-01: gamebot on 1.2.3 opened on the registry's 1.1.7).
     */
    public static String recommended(String installed, String newest) {
        if (newest.isBlank()) return installed;
        if (installed.isBlank()) return newest;
        return ApiModel.compareVersions(ApiModel.strip(newest), ApiModel.strip(installed)) > 0 ? newest : installed;
    }

    /** Every version JitPack can build of it, newest first. Best-effort: an empty list on any failure. */
    public CompletableFuture<List<String>> availableVersions() {
        return jitpack.fetchVersions(artifact.groupId(), artifact.artifactId());
    }

    /**
     * The report for moving this project to {@code targetVersion}.
     *
     * <p><b>Blocking</b> — resolves (and possibly downloads) the target's classpath and parses the bot against
     * both. Call it off the FX thread.
     */
    public Report compare(String targetVersion) {
        return compare(targetVersion, true);
    }

    /** The same report; {@code strand} false leaves {@link Report#stranded} empty, for the pass that writes. */
    Report compare(String targetVersion, boolean strand) {
        String from = currentVersion();
        String to = targetVersion == null ? "" : targetVersion.trim();
        Operation operation = Report.operationFor(from, to);
        if (to.isEmpty()) return Report.unavailable(from, to, operation, "No target version was chosen.");

        Optional<Path> oldJar = resolve(from);
        Optional<Path> newJar = resolve(to);
        if (newJar.isEmpty()) {
            return Report.unavailable(from, to, operation, name() + " " + to + " could not be resolved. It may not"
                    + " be published yet, or you are offline.");
        }
        if (oldJar.isEmpty()) {
            return Report.unavailable(from, to, operation, "The " + name() + " this project currently pins (" + from
                    + ") could not be resolved, so there is nothing to compare the target against.");
        }
        List<String> problems = new ArrayList<>();
        List<Broken> broken = broken(movedTo(Map.of(coordinate(), to)), problems);
        Report report = new Report(from, to, operation,
                // Read from the target jar, not diffed out of the two: a release's reason for existing is not a
                // property of its API surface.
                WhatsNew.between(newJar.get(), from, to),
                ApiModel.additions(ApiModel.snapshot(oldJar.get()), ApiModel.snapshot(newJar.get())),
                broken, problems, List.of(), List.of());
        return report.with(values(newJar.get(), to, strand));
    }

    /**
     * What taking this plugin <b>out</b> of the project would do — the same question, the bot parsed against its
     * classpath with the plugin and {@code editorDependencies} gone. A plugin another one brings in still
     * resolves, and then nothing breaks.
     *
     * <p><b>Blocking</b>, for the same reasons {@link #compare(String)} is.
     */
    public Report removal(List<UserLibrary> editorDependencies) {
        String version = currentVersion();
        List<String> problems = new ArrayList<>();
        List<Broken> broken = broken(without(editorDependencies), problems);
        return new Report(version, "", Operation.REMOVAL, List.of(), Map.of(), broken, problems, List.of(),
                List.of());
    }

    /**
     * This plugin's files in the bot and the lines naming them — what a removal offers to delete. Only the
     * plugins loaded from this coordinate's own jar count, so a second plugin's {@code plugins/} folder is never
     * offered. Empty when the jar cannot be resolved or no plugin was loaded from it.
     */
    public PluginHolders holders() {
        Optional<Path> jar = resolve(currentVersion());
        if (jar.isEmpty()) return PluginHolders.NONE;
        List<LoadedPlugin> fromJar = PluginHost.plugins().stream().filter(p -> loadedFrom(p, jar.get())).toList();
        return PluginHolders.of(config, state, PluginFiles.holdersOf(fromJar));
    }

    static boolean loadedFrom(LoadedPlugin plugin, Path jar) {
        try {
            return plugin.jar().toRealPath().equals(jar.toRealPath());
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    // =========================================================================
    // WHAT BREAKS, AND THE REPAIR OF THE CODE
    // =========================================================================

    /** The bot's classpath with each coordinate of {@code versions} moved to its version; empty when it fails. */
    private Optional<List<String>> movedTo(Map<String, String> versions) {
        return StagedPlugin.classpath(config.projectPath(), String.join(", ", versions.entrySet().stream()
                .map(e -> e.getKey() + " " + e.getValue()).toList()),
                staging -> MavenService.setDependencyVersions(staging, versions));
    }

    /** The bot's classpath with this plugin and {@code editorDependencies} gone; empty when it fails. */
    private Optional<List<String>> without(List<UserLibrary> editorDependencies) {
        return StagedPlugin.classpath(config.projectPath(), coordinate() + " removed",
                staging -> MavenService.removePlugin(staging, artifact.groupId(), artifact.artifactId(),
                        editorDependencies));
    }

    /** The bot between its classpath now and {@code target}; empty, with why in {@code problems}, when it fails. */
    private Optional<Migration> migration(Optional<List<String>> target, List<String> problems) {
        return walk(target, Route.DIRECT, false, problems).map(Walk.Walked::last);
    }

    /**
     * The bot walked from its classpath now through {@code route} to {@code target} ({@link Walk}), nothing
     * written; empty, with why in {@code problems}, when it fails.
     */
    private Optional<Walk.Walked> walk(Optional<List<String>> target, Route route, boolean markable,
                                       List<String> problems) {
        if (target.isEmpty()) {
            problems.add("The classpath " + name() + " would leave this bot with could not be resolved, so what it"
                    + " breaks was not checked.");
            return Optional.empty();
        }
        try {
            return Optional.of(Walk.over(BotSources.index(config, state), route.leaving(), route.steps(),
                    target.get(), markable));
        } catch (RuntimeException e) {
            if (!route.steps().isEmpty()) {
                // A release between that cannot be walked costs its rules, never the move a direct upgrade makes.
                problems.add("The releases between could not be walked, so only the move itself was repaired: " + e
                        + ".");
                return walk(target, Route.DIRECT, markable, problems);
            }
            problems.add("This bot could not be checked against " + name() + "'s new classpath: " + e + ".");
            return Optional.empty();
        }
    }

    private List<Broken> broken(Optional<List<String>> target, List<String> problems) {
        return migration(target, problems).map(Migration::broken).orElse(List.of());
    }

    /**
     * What a repair of the code wrote, and what it left for the user: one sentence per use or element left.
     *
     * @param files         how many of the project's files were written
     * @param uses          how many uses of a broken element were rewritten
     * @param leftAsWritten what the repair could not do, each with its reason
     * @param deleted       the plugin's files a removal deleted, {@code "Sdk.java, Pictures.java"}, or blank
     */
    public record Repaired(int files, int uses, List<String> leftAsWritten, String deleted, List<String> carried) {

        public Repaired {
            leftAsWritten = List.copyOf(leftAsWritten);
            deleted = deleted == null ? "" : deleted;
            carried = List.copyOf(carried);
        }

        Repaired(int files, int uses, List<String> leftAsWritten, String deleted) {
            this(files, uses, leftAsWritten, deleted, List.of());
        }

        static final Repaired NOTHING = new Repaired(0, 0, List.of(), "");
    }

    /**
     * Carries the bot's code over to the classpath with each coordinate of {@code versions} at its version: its
     * rules applied, a default rule seeded and applied for each broken element none names, and a declaration a jar
     * method's new return type no longer fits retyped ({@link Retypes}). Writes buffers and
     * disk; no snapshot (the caller took it) and no pom write (the caller makes it, last). Never refuses: what it
     * cannot do is left as written and said back (2026-09-29).
     *
     * <p>An upgrade walks the releases between that ship a rule (2026-12-16, {@link Walk}): a bot that skips the
     * release beside whose deprecated element the rule was shipped still meets it. {@link Repaired#carried} says
     * what each carried over.
     */
    public Repaired repairCode(Map<String, String> versions) {
        List<String> left = new ArrayList<>();
        Route route;
        try {
            route = route(versions, left);
        } catch (RuntimeException e) {
            left.add("The releases between could not be read, so none was walked: " + e + ".");
            route = Route.DIRECT;
        }
        return repair(movedTo(versions), route, left, "the move to " + String.join(", ", versions.values()));
    }

    /**
     * The releases a move walks ({@link Walk}), and what the classpath it leaves is called: the first plugin that walks
     * at the version it leaves.
     */
    private record Route(String leaving, List<Walk.Step> steps) {

        static final Route DIRECT = new Route("", List.of());
    }

    /**
     * The releases an upgrade to {@code versions} walks, oldest first ({@link Walk}): for each coordinate in turn,
     * each released version between the one the pom pins and its target whose sources jar ships a rule, a deprecated
     * element's own body being one; the coordinates before it at their targets, those after at the versions they
     * leave. A downgrade walks nothing. What could not be listed, fetched or resolved is passed over and said in
     * {@code left}.
     */
    private Route route(Map<String, String> versions, List<String> left) {
        List<Walk.Step> steps = new ArrayList<>();
        String leaving = "";
        Map<String, String> held = new LinkedHashMap<>();
        for (Map.Entry<String, String> move : versions.entrySet()) {
            String[] parts = move.getKey().split(":", 2);
            String to = move.getValue();
            String from = parts.length < 2 ? "" : MavenService.readDependencyVersion(config.projectPath(), parts[0],
                    parts[1]).orElse("");
            if (parts.length == 2 && SemVer.isValid(ApiModel.strip(from)) && SemVer.isValid(ApiModel.strip(to))
                    && ApiModel.compareVersions(ApiModel.strip(to), ApiModel.strip(from)) > 0) {
                String name = nameOf(parts[1]);
                List<String> released = released(parts[0], parts[1]);
                if (released.isEmpty()) {
                    left.add("The releases of " + name + " between " + from + " and " + to + " could not be listed,"
                            + " so none was walked: a rule only a release between ships was not applied.");
                }
                String last = null;
                for (String version : released) {
                    String at = ApiModel.strip(version);
                    if (at.equals(last) || SemVer.compare(at, ApiModel.strip(from)) <= 0
                            || SemVer.compare(at, ApiModel.strip(to)) >= 0) {
                        continue;
                    }
                    last = at;
                    Optional<Path> jar = MavenService.resolveArtifact(config.projectPath(), parts[0], parts[1], "",
                            version);
                    if (jar.isEmpty()) {
                        left.add(name + " " + version + " could not be fetched, so its rules were not applied.");
                        continue;
                    }
                    if (!PluginRules.shared().ships(List.of(jar.get().toString()))) continue;
                    Map<String, String> moved = new LinkedHashMap<>(held);
                    moved.put(move.getKey(), version);
                    Optional<List<String>> classpath = movedTo(moved);
                    if (classpath.isEmpty()) {
                        left.add("The classpath with " + name + " " + version + " could not be resolved, so its"
                                + " rules were not applied.");
                        continue;
                    }
                    if (steps.isEmpty()) leaving = name + " " + from;
                    steps.add(new Walk.Step(name + " " + version, classpath.get()));
                }
            }
            held.put(move.getKey(), to);
        }
        return new Route(leaving, steps);
    }

    /** Every version JitPack lists of {@code groupId:artifactId}, oldest first; empty when it cannot say. */
    private List<String> released(String groupId, String artifactId) {
        try {
            return jitpack.fetchVersions(groupId, artifactId).join().stream()
                    .filter(version -> SemVer.isValid(ApiModel.strip(version)))
                    .sorted((a, b) -> SemVer.compare(ApiModel.strip(a), ApiModel.strip(b)))
                    .toList();
        } catch (RuntimeException e) {
            return List.of();
        }
    }

    /** {@link JavaParameters#stripRemovedMembers} over this project: one sentence per file it changed. */
    public List<String> stripRemovedParamMembers() {
        return JavaParameters.stripRemovedMembers(config, state);
    }

    /** The same for this plugin's departure, its {@code editorDependencies} going with it. */
    public Repaired repairRemoval(List<UserLibrary> editorDependencies) {
        return repair(without(editorDependencies), Route.DIRECT, new ArrayList<>(), "the removal of " + name());
    }

    private Repaired repair(Optional<List<String>> target, Route route, List<String> left, String what) {
        boolean markable = ReviewMarker.available(state);
        Optional<Walk.Walked> walked = walk(target, route, markable, left);
        if (walked.isEmpty()) return new Repaired(0, 0, left, "");
        Optional<Migration> migration = walked.map(Walk.Walked::last);
        Map<Path, String> rewrites = new LinkedHashMap<>(walked.get().rewrites());
        int uses = 0;
        List<String> carried = new ArrayList<>();
        // A use a step left that the last step leaves too is said once, by the last step.
        Map<String, String> walkLeft = new LinkedHashMap<>();
        for (Walk.Carried step : walked.get().carried()) {
            uses += step.uses();
            String by = step.own() ? "the bot's own rules" : step.release() + "'s rules";
            if (step.uses() > 0) {
                carried.add(Character.toUpperCase(by.charAt(0)) + by.substring(1) + " carried " + step.uses()
                        + (step.uses() == 1 ? " use" : " uses") + " over.");
            }
            if (step.refused() != null) left.add(by + " were not applied: " + step.refused());
            for (Rewrite.Left use : step.left()) {
                walkLeft.putIfAbsent(where(use), use.site().file().getFileName() + ":" + use.site().line() + " "
                        + use.site().element().display() + " was left as written by " + by + ": " + use.why() + ".");
            }
        }
        if (!migration.get().broken().isEmpty()) {
            // Spelled as the bot's sources are keyed, so an existing Migrations is found and never written over.
            Path file = config.mainPackageDir().resolve(Migration.CLASS + ".java").toAbsolutePath().normalize();
            Migration.Finished finished = migration.get().finished(file, config.mainPackage(), markable);
            Rewrite.Result result = finished.result();
            for (Rewrite.Left use : result.left()) {
                walkLeft.remove(where(use));
                left.add(use.site().file().getFileName() + ":" + use.site().line() + " "
                        + use.site().element().display() + " was left as written for " + what + ": " + use.why()
                        + ".");
            }
            if (result.outcome() instanceof Refactor.Planned planned) {
                rewrites.putAll(planned.rewrites());
                uses += result.applied().size();
            } else if (result.outcome() instanceof Refactor.Refused refused
                    && (!result.applied().isEmpty() || !result.left().isEmpty())) {
                // Nothing to apply is no failure: every element was left, and each says why above.
                left.add(refused.reason());
            }
        }
        left.addAll(walkLeft.values());
        // A method that kept its name but returns another class breaks no element; its declarations follow it.
        try {
            BotIndex now = migration.get().now();
            rewrites.putAll(Retypes.of(rewrites.isEmpty() ? now : now.with(rewrites)));
        } catch (RuntimeException e) {
            left.add("Declarations the new return types no longer fit were not checked for " + what + ": " + e
                    + ".");
        }
        if (rewrites.isEmpty()) return new Repaired(0, 0, left, "");
        write(rewrites, Set.of());
        return new Repaired(rewrites.size(), uses, left, "", carried);
    }

    /**
     * Takes this plugin out of the project: snapshot → repair the code → delete {@code holders}, the plugin's
     * files the user agreed to lose → drop it from the pom, its {@code editorDependencies} with it. The code is
     * repaired first because a pom that no longer declares the plugin no longer resolves the jar the old parse
     * reads. The caller drops the holders' buffers on the FX thread once this completes
     * ({@link PluginHolders#forget}).
     */
    public CompletableFuture<Repaired> remove(List<UserLibrary> editorDependencies, PluginHolders holders) {
        return CompletableFuture
                .supplyAsync(() -> {
                    snapshot("Before removing " + name());
                    Repaired repaired = repairRemoval(editorDependencies);
                    if (holders.isEmpty()) return repaired;
                    try {
                        PluginHolders.Deleted deleted = holders.delete(config, state, name());
                        List<String> left = new ArrayList<>(repaired.leftAsWritten());
                        left.addAll(deleted.left());
                        return new Repaired(repaired.files() + deleted.rewritten(), repaired.uses(), left,
                                holders.fileNames());
                    } catch (IOException e) {
                        throw new RuntimeException("The plugin's files could not be deleted: " + e.getMessage(), e);
                    }
                })
                .thenCompose(repaired -> removal
                        .remove(artifact.groupId(), artifact.artifactId(), editorDependencies)
                        .thenApply(v -> repaired));
    }

    /**
     * The one revert away everything here promises. Public because the project upgrade window takes <b>one</b>
     * snapshot across every row it is about to move.
     */
    public void snapshot(String message) {
        try {
            new ProjectVcs(config.projectPath()).checkpoint(VersionOrigin.SAFETY, message);
        } catch (IOException e) {
            throw new RuntimeException("Could not snapshot the project first: " + e.getMessage(), e);
        }
    }

    // =========================================================================
    // REPAIR OF THE BOT'S MANAGED VALUES (2026-10-11)
    // =========================================================================

    /**
     * What the move does to this bot's managed values: the repair, or why it could not be worked out. Never a
     * refusal: what is not checked is left as written and said back, like the rest of the upgrade.
     *
     * @param planned  the repair, null when there was nothing to plan
     * @param problems what could not be checked
     * @param stranded the open sets whose values the target leaves nowhere to live ({@link Report#stranded})
     */
    record ValuesPlan(ManagedRepairs.Planned planned, List<String> problems, List<MigrationSteps.Stranded> stranded) {

        static final ValuesPlan NONE = new ValuesPlan(null, List.of(), List.of());

        /** The sentences a report shows: what the repair removes or resets, then what it keeps. */
        List<String> sentences() {
            return planned == null ? List.of() : planned.sentences();
        }
    }

    /**
     * What a repair of the values wrote.
     *
     * @param repaired what it removed or reset, one sentence each
     * @param left     what it kept as written, one sentence each
     * @param deleted  the files it deleted — the caller drops their buffers on the FX thread
     */
    public record Values(int files, List<String> repaired, List<String> left, List<Path> deleted) {

        public Values {
            repaired = List.copyOf(repaired);
            left = List.copyOf(left);
            deleted = List.copyOf(deleted);
        }

        static final Values NOTHING = new Values(0, List.of(), List.of(), List.of());
    }

    /**
     * The repair of this bot's values for the move to {@code to}: the target jar loaded beside the bound one, the
     * bot parsed against the target classpath. <b>Blocking</b> — resolves the target classpath and parses the bot.
     *
     * @param strand also what the move strands ({@link Report#stranded}): asked before the move, not during it
     */
    ValuesPlan values(Path newJar, String to, boolean strand) {
        return values(newJar, to, strand, "Reset by the " + name() + " " + to + " upgrade: it no longer compiled.");
    }

    /** {@link #values(Path, String, boolean)}, a reset value marked for review with {@code reason}. */
    private ValuesPlan values(Path newJar, String to, boolean strand, String reason) {
        Optional<StagedPlugin> opened = StagedPlugin.open(config.projectPath(), coordinate(), to, newJar);
        if (opened.isEmpty()) {
            if (!holdsOwnValues()) return ValuesPlan.NONE;
            return new ValuesPlan(null, List.of("The " + name() + " " + to + " plugin could not be loaded, so this"
                    + " bot's values in its files were not checked; they are left as written."), List.of());
        }
        try (StagedPlugin staged = opened.get()) {
            if (staged.declared().isEmpty() && holdsOwnValues()) {
                return new ValuesPlan(null, List.of(name() + " " + to + " declares no values Studio could read, so"
                        + " this bot's values in its files are left as written."), List.of());
            }
            BotIndex index = BotSources.index(config, state).against(staged.classpath());
            String note = ReviewMarker.available(state) ? reason : null;
            return new ValuesPlan(ManagedRepairs.plan(index, staged.declared(), staged.grammar(), note), List.of(),
                    strand ? stranded(staged.declared()) : List.of());
        } catch (RuntimeException | LinkageError e) {
            // The plugin's declarations are in this pass; whatever they throw leaves the values as written.
            return new ValuesPlan(null, List.of(name() + " " + to + "'s values could not be read, so this bot's"
                    + " values in its files are left as written: " + e + "."), List.of());
        }
    }

    /** Whether the bot marks any value the plugins bound from this coordinate declare. */
    private boolean holdsOwnValues() {
        Set<String> own = new LinkedHashSet<>();
        ownDeclared().forEach(v -> own.add(v.id()));
        if (own.isEmpty()) return false;
        return ManagedRepairs.held(BotSources.index(config, state)).stream().anyMatch(own::contains);
    }

    /** Every value the plugins bound from this coordinate declare now; a plugin that throws declares nothing. */
    private List<ManagedValue<?>> ownDeclared() {
        List<ManagedValue<?>> own = new ArrayList<>();
        PluginCoordinate coordinate = new PluginCoordinate(artifact.groupId(), artifact.artifactId());
        for (LoadedPlugin plugin : PluginHost.plugins()) {
            if (!PluginHost.same(plugin.coordinate(), coordinate)) continue;
            try {
                List<ManagedValue<?>> values = plugin.plugin().managedValues();
                if (values != null) values.stream().filter(v -> v != null).forEach(own::add);
            } catch (RuntimeException | LinkageError e) {
                // Declares nothing it can say.
            }
        }
        return own;
    }

    /**
     * This coordinate's open sets the bot holds values of, as bound now, that {@code target}'s declarations drop —
     * read with the bound grammar on the bot as it compiles now, so the migration window opens on them as they
     * are. Never throws: what cannot be read strands nothing.
     */
    private List<MigrationSteps.Stranded> stranded(List<ManagedValue<?>> target) {
        try {
            return MigrationSteps.stranded(BotSources.index(config, state), PluginHost.grammar(),
                    PluginHost.managedValues(), ownDeclared(), target);
        } catch (RuntimeException | LinkageError e) {
            return List.of();
        }
    }

    /**
     * Repairs this bot's managed values for the move to {@code targetVersion} and writes the repair — buffers and
     * disk, no snapshot (the caller took it) and no pom write (the caller makes it, last). Never refuses: what
     * cannot be checked is left as written (2026-09-29). It runs after the code's repair, so a value a rule
     * rewrote is not reset.
     */
    public Values repairValues(String targetVersion) {
        String from = currentVersion();
        if (from.equals(targetVersion)) return Values.NOTHING;
        Optional<Path> newJar = resolve(targetVersion);
        if (newJar.isEmpty()) {
            return holdsOwnValues() ? new Values(0, List.of(), List.of(name() + " " + targetVersion + " could not be"
                    + " resolved again, so this bot's values in its files are left as written."), List.of())
                    : Values.NOTHING;
        }
        ValuesPlan plan = values(newJar.get(), targetVersion, false);
        if (plan.planned() == null) return new Values(0, List.of(), plan.problems(), List.of());
        ManagedRepairs.Planned planned = plan.planned();
        if (planned.isEmpty()) return new Values(0, planned.repaired(), planned.left(), List.of());
        write(planned.rewrites(), planned.deleted());
        return new Values(planned.rewrites().size() + planned.deleted().size(), planned.repaired(), planned.left(),
                List.copyOf(planned.deleted()));
    }

    /**
     * The repair of this bot's values against the jar it pins as it is now: a dev build rebuilt under the same
     * {@code -SNAPSHOT} (2026-11-09, the user's call), which no version change ever repairs. The same plan as an
     * upgrade's — an id that is gone removed, a value that no longer compiles reset and marked — offered on Reload
     * for the user to accept. <b>Blocking</b>: it resolves the jar and parses the bot.
     */
    public Rebuilt rebuiltRepair() {
        String version = currentVersion();
        Optional<Path> jar = pinnedJar();
        if (jar.isEmpty()) {
            return new Rebuilt(null, holdsOwnValues() ? List.of(name() + " " + version + " could not be resolved,"
                    + " so this bot's values were not checked.") : List.of());
        }
        ValuesPlan plan = values(jar.get(), version, false,
                "Reset after the " + name() + " " + version + " rebuild: it no longer compiled.");
        return new Rebuilt(plan.planned() == null || plan.planned().isEmpty() ? null : plan.planned(), plan.problems());
    }

    /**
     * What {@link #rebuiltRepair} found: the repair, null when nothing would change, and what could not be checked,
     * which a caller says — a plugin whose values would not load looks otherwise like one whose values all fit.
     */
    public record Rebuilt(ManagedRepairs.Planned planned, List<String> problems) {
        public Rebuilt {
            problems = List.copyOf(problems);
        }
    }

    /** The jar of the version the pom pins, resolved: what a dev build's rebuild changes in place. Blocking. */
    public Optional<Path> pinnedJar() {
        return resolve(currentVersion());
    }

    /** Writes {@code planned}, from {@link #rebuiltRepair} — buffers and disk, no snapshot (the caller took it). */
    public Values applyRepair(ManagedRepairs.Planned planned) {
        write(planned.rewrites(), planned.deleted());
        return new Values(planned.rewrites().size() + planned.deleted().size(), planned.repaired(), planned.left(),
                List.copyOf(planned.deleted()));
    }

    /** {@code rewrites} written — the editor's buffers and disk, a file the bot lacks created — and {@code deleted} gone. */
    private void write(Map<Path, String> rewrites, Set<Path> deleted) {
        Set<Path> written = new HashSet<>();
        BotSources.forEach(config, state, (file, source) -> {
            String after = rewrites.get(file);
            if (after == null || deleted.contains(file)) return null;
            written.add(file);
            return after;
        });
        try {
            for (Map.Entry<Path, String> created : rewrites.entrySet()) {
                if (written.contains(created.getKey())) continue;
                Files.createDirectories(created.getKey().getParent());
                Files.writeString(created.getKey(), created.getValue());
            }
            for (Path gone : deleted) Files.deleteIfExists(gone);
        } catch (IOException e) {
            throw new RuntimeException("Some files could not be written: " + e.getMessage(), e);
        }
    }

    /**
     * That jar, at one version — {@link #artifact}'s coordinate with the version filled in. The project's own pom
     * is consulted for its {@code <repositories>}, so a version never on this machine downloads on demand.
     */
    private Optional<Path> resolve(String version) {
        return MavenService.resolveArtifact(
                config.projectPath(), artifact.groupId(), artifact.artifactId(), "", version);
    }

    /** What this plugin is called in a sentence — its artifact id, except for the SDK, always "SDK". */
    private String name() {
        return nameOf(artifact.artifactId());
    }

    /** Which use {@code use} is, whichever step left it: its file, line and element. */
    private static String where(Rewrite.Left use) {
        return use.site().file() + ":" + use.site().line() + ":" + use.site().element().key();
    }

    private static String nameOf(String artifactId) {
        return MavenService.SDK_ARTIFACT_ID.equals(artifactId) ? "SDK" : artifactId;
    }
}
