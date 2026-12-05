// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.project.params;

import com.botmaker.bot.Coordinate;
import com.botmaker.bot.params.ParamKey;
import com.botmaker.core.calls.LinkedLibraries;
import com.botmaker.core.project.BotIdentity;
import com.botmaker.core.project.ProjectConfig;
import com.botmaker.core.project.ProjectFile;
import com.botmaker.core.project.ProjectState;
import com.botmaker.core.project.ProjectWrites;
import com.botmaker.core.services.MavenService;
import com.botmaker.java.grammar.BotAnnotation;
import com.botmaker.java.grammar.ParamDeclarations;
import com.botmaker.java.parse.BotParser;
import com.botmaker.plugin.host.LoadedPlugin;
import org.eclipse.jdt.core.dom.Annotation;
import org.eclipse.jdt.core.dom.CompilationUnit;
import org.eclipse.jdt.core.dom.MethodDeclaration;
import org.eclipse.jdt.core.dom.TypeDeclaration;

import javax.lang.model.SourceVersion;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.stream.Stream;

/**
 * The bot's parameter ids on disk (spec {@code 2026-12-04-params-variants-design.md} §2): its marker in
 * {@code params/bot/}, written with its first parameter, each new parameter of the bot's own marked with a constant of
 * its own, and {@link ParamIds#check} over the bot's {@code params/}: an older bot's unmarked parameter is refused,
 * never marked for it. {@link BotMarker} is the pure half.
 */
public final class BotMarks {

    private BotMarks() {}

    /** The bot's marker: its file, simple name and canonical name. */
    public record Marker(Path file, String name, String canonical) {}

    /** The marker the bot declares in {@code params/bot/}, if any. */
    public static Optional<Marker> find(ProjectConfig config, ProjectState state) {
        for (Path file : files(ownFolder(config))) {
            Optional<String> source = source(state, file);
            if (source.isEmpty()) continue;
            Optional<String> name = BotMarker.declaredIn(BotParser.syntax(source.get()));
            if (name.isPresent()) return Optional.of(marker(config, file, name.get()));
        }
        return Optional.empty();
    }

    /**
     * Marks the bot's own parameter {@code method} of {@code group} in {@code file} with a constant of its own, the
     * marker written first when the bot has none. Answers whether it is marked now; one already marked is left alone.
     */
    public static boolean mark(ProjectConfig config, ProjectState state, Path file, String group, String method) {
        Optional<String> source = source(state, file);
        if (source.isEmpty()) return false;
        MethodDeclaration declared = methodOf(BotParser.syntax(source.get()), group, method);
        if (declared == null) return false;
        if (ParamIds.carriesMark(declared)) return true;
        Optional<Marker> marker = find(config, state).or(() -> create(config, state));
        if (marker.isEmpty()) return false;
        Optional<String> markerSource = source(state, marker.get().file());
        if (markerSource.isEmpty()) return false;
        String constant = BotMarker.constantFor(method, BotMarker.taken(markerSource.get(), marker.get().name()));
        // The constant first: a mark naming one the marker lacks does not compile.
        if (!JavaParameters.rewrite(config, state, marker.get().file(),
                text -> BotMarker.withConstants(text, marker.get().name(), List.of(constant)))) {
            return false;
        }
        return JavaParameters.rewrite(config, state, file,
                text -> BotMarker.marked(text, group, method, marker.get().canonical(), constant));
    }

    /**
     * Renames the id of the bot's own parameter {@code parameter} to {@code to}: the constant, each mark naming it, and
     * the {@code @Migrate} rule that moves its values on this computer. Answers why nothing was renamed, or empty.
     */
    public static Optional<String> renameId(ProjectConfig config, ProjectState state, JavaParameter parameter,
                                            String to) {
        if (!SourceVersion.isIdentifier(to) || SourceVersion.isKeyword(to)) return Optional.of("“" + to + "” is not a name Java accepts.");
        Optional<Marker> marker = find(config, state);
        if (marker.isEmpty()) return Optional.of("The bot has no parameter marker.");
        Optional<String> from = source(state, parameter.file())
                .map(text -> methodOf(BotParser.syntax(text), parameter.className(), parameter.name()))
                .flatMap(method -> constantOf(method, marker.get().name()));
        if (from.isEmpty()) return Optional.of(parameter.qualified() + " carries no mark of the bot's.");
        if (from.get().equals(to)) return Optional.empty();
        Optional<String> markerSource = source(state, marker.get().file());
        if (markerSource.isEmpty() || BotMarker.taken(markerSource.get(), marker.get().name()).contains(to)) {
            return Optional.of("The bot already has a parameter id " + to + ", or a rule of that name.");
        }
        if (!JavaParameters.rewrite(config, state, marker.get().file(),
                text -> BotMarker.renamedConstant(text, marker.get().name(), from.get(), to))) {
            return Optional.of("The id " + from.get() + " could not be renamed in " + marker.get().name() + ".");
        }
        for (Path file : files(config.parametersPackageDir())) {
            JavaParameters.rewrite(config, state, file,
                    text -> BotMarker.remarked(text, marker.get().name(), from.get(), to));
        }
        return Optional.empty();
    }

    /**
     * What keeps the bot's parameters from running ({@link ParamIds#check}), read off {@code params/}, the plugins'
     * marks known from {@code plugins}.
     */
    public static List<ParamIds.Refusal> check(ProjectConfig config, ProjectState state,
                                               Collection<LoadedPlugin> plugins) {
        List<CompilationUnit> units = new ArrayList<>();
        for (Path file : files(config.parametersPackageDir())) {
            source(state, file).ifPresent(text -> units.add(BotParser.syntax(text)));
        }
        if (units.isEmpty()) return List.of();
        Optional<Coordinate> bot = bot(config);
        if (bot.isEmpty()) {
            return List.of(new ParamIds.Refusal(ParamIds.Kind.NO_COORDINATE, "", "",
                    "The bot's pom names no groupId:artifactId, which owns its parameters' ids."));
        }
        return ParamIds.check(units, ParamIds.Owners.of(bot.get(), units, plugins));
    }

    /**
     * Marks every parameter of {@code params/} that carries no mark ({@link ParamIds.Kind#UNMARKED}) with a constant
     * of the bot's own marker, as {@link #mark} does one: what a bot made before ids needs to run or be called
     * (2026-12-05, the user's call; asked through the MCP's {@code mark_params}, never on open). Answers each
     * parameter marked, {@code Group#method}; one it could not mark is left out.
     */
    public static List<String> markAll(ProjectConfig config, ProjectState state, Collection<LoadedPlugin> plugins) {
        List<String> marked = new ArrayList<>();
        for (ParamIds.Refusal refusal : check(config, state, plugins)) {
            if (refusal.kind() != ParamIds.Kind.UNMARKED) continue;
            // Two groups may share a simple name in two files: the one whose method carries no mark is the refused one.
            // A method carrying a mark no loaded plugin declares is refused too, and left: marking it would give it two.
            for (Path file : files(config.parametersPackageDir())) {
                Optional<String> source = source(state, file);
                if (source.isEmpty()) continue;
                MethodDeclaration method = methodOf(BotParser.syntax(source.get()), refusal.group(), refusal.method());
                if (method == null || ParamIds.carriesMark(method)) continue;
                if (mark(config, state, file, refusal.group(), refusal.method())) {
                    marked.add(refusal.group() + "#" + refusal.method());
                }
                break;
            }
        }
        return marked;
    }

    /**
     * The bot's parameters by id, what a private edit is refitted to ({@code BotValues.refit}).
     *
     * @param parameters each parameter carrying exactly one mark, in file order
     * @param renamed    each id a rename rule of the bot's marker moved, to the id it is now
     */
    public record Declared(List<ParamDeclaration> parameters, Map<ParamKey, ParamKey> renamed) {

        public Declared {
            parameters = List.copyOf(parameters);
            renamed = Map.copyOf(renamed);
        }

        /** The parameter with id {@code key}, its first declaration when two share it. */
        public Optional<ParamDeclaration> of(ParamKey key) {
            return parameters.stream().filter(each -> each.key().equals(key)).findFirst();
        }

        /** The parameter declared as {@code method} of {@code group}. */
        public Optional<ParamDeclaration> at(GroupName group, String method) {
            return parameters.stream()
                    .filter(each -> each.group().equals(group) && each.name().equals(method)).findFirst();
        }

        /** Every id the bot declares. */
        public Set<ParamKey> keys() {
            Set<ParamKey> keys = new LinkedHashSet<>();
            for (ParamDeclaration each : parameters) keys.add(each.key());
            return keys;
        }
    }

    /**
     * The parameters of the bot's {@code params/} with their ids, the plugins' marks known from {@code plugins}; empty
     * when the pom names no coordinate. A parameter with no mark or two is left out: {@link #check} refuses it.
     */
    public static Declared declared(ProjectConfig config, ProjectState state, Collection<LoadedPlugin> plugins) {
        return declared(config, state, (bot, units) -> ParamIds.Owners.of(bot, units, plugins));
    }

    /**
     * {@link #declared(ProjectConfig, ProjectState, Collection)} of a bot whose plugins are not loaded, read from its
     * files: a plugin's mark is known by {@code pluginMarkers} (marker's canonical name to its plugin's coordinate),
     * what the bot's values of this PC keep beside them ({@code BotValues.owners}).
     */
    public static Declared declared(ProjectConfig config, Map<String, Coordinate> pluginMarkers) {
        return declared(config, null, (bot, units) -> {
            Set<String> own = ParamIds.botMarkers(units);
            Map<String, Coordinate> plugins = new LinkedHashMap<>(pluginMarkers);
            // The values keep the bot's own marker too: as a plugin's it would mark each parameter twice.
            plugins.keySet().removeAll(own);
            return new ParamIds.Owners(bot, own, plugins);
        });
    }

    /** The bot's coordinate, as its pom names it; empty when it names none. */
    private static Optional<Coordinate> bot(ProjectConfig config) {
        return MavenService.readIdentity(config.projectPath()).flatMap(BotIdentity::toCoordinate);
    }

    private static Declared declared(ProjectConfig config, ProjectState state,
                                     BiFunction<Coordinate, List<CompilationUnit>, ParamIds.Owners> ownersOf) {
        Optional<Coordinate> bot = bot(config);
        if (bot.isEmpty()) return new Declared(List.of(), Map.of());
        List<CompilationUnit> units = new ArrayList<>();
        for (Path file : files(config.parametersPackageDir())) {
            source(state, file).ifPresent(text -> units.add(BotParser.syntax(text)));
        }
        ParamIds.Owners owners = ownersOf.apply(bot.get(), units);
        // The library-bots' own groups, owned by each library (plan params-variants phase 5h); never the bot's.
        List<CompilationUnit> all = new ArrayList<>(units);
        for (LinkedLibraries.Library library : LinkedLibraries.of(config.projectPath())) {
            List<CompilationUnit> own = library.paramsUnits();
            owners = owners.withLibrary(library.owner(), own);
            all.addAll(own);
        }
        List<ParamDeclaration> out = new ArrayList<>();
        for (CompilationUnit unit : all) {
            for (Object each : unit.types()) {
                if (!(each instanceof TypeDeclaration type) || BotAnnotation.PARAM.on(type) == null) continue;
                GroupName group = GroupName.of(type);
                for (MethodDeclaration method : type.getMethods()) {
                    if (!ParamDeclarations.isParameter(method)) continue;
                    List<ParamIds.Mark> marks = ParamIds.marks(method, owners);
                    if (marks.size() != 1) continue;
                    out.add(new ParamDeclaration(marks.getFirst().key(), marks.getFirst().marker(), group, method));
                }
            }
        }
        Map<ParamKey, ParamKey> renamed = new LinkedHashMap<>();
        find(config, state).ifPresent(marker -> source(state, marker.file()).ifPresent(text ->
                BotMarker.renames(text, marker.name()).forEach((from, to) -> renamed.put(
                        new ParamKey(bot.get(), from), new ParamKey(bot.get(), to)))));
        return new Declared(out, renamed);
    }

    /** What a run or an open says of {@code refusals}: the first, and how many more; empty when there is none. */
    public static Optional<String> refusal(List<ParamIds.Refusal> refusals) {
        if (refusals.isEmpty()) return Optional.empty();
        int more = refusals.size() - 1;
        return Optional.of("The bot's parameters cannot run: " + refusals.getFirst().words()
                + (more == 0 ? "" : " (and " + more + " more)"));
    }

    private static Optional<String> constantOf(MethodDeclaration method, String marker) {
        if (method == null) return Optional.empty();
        for (Object modifier : method.modifiers()) {
            if (modifier instanceof Annotation annotation && BotMarker.named(annotation, marker)) {
                return ParamIds.constantOf(annotation);
            }
        }
        return Optional.empty();
    }

    private static Optional<Marker> create(ProjectConfig config, ProjectState state) {
        List<CompilationUnit> units = new ArrayList<>();
        for (Path file : files(config.parametersPackageDir())) {
            source(state, file).ifPresent(text -> units.add(BotParser.syntax(text)));
        }
        Marker marker = newMarker(config, units);
        String source = BotMarker.source(ownPackage(config), marker.name());
        if (!ProjectWrites.create(config, marker.file(), source, "Create " + marker.name())) return Optional.empty();
        if (state != null && state.getFile(marker.file()).isEmpty()) state.addFile(new ProjectFile(marker.file(), source));
        return Optional.of(marker);
    }

    /** A marker not yet written, named clear of every type the bot's parameters name. */
    private static Marker newMarker(ProjectConfig config, Collection<CompilationUnit> units) {
        Set<String> taken = new LinkedHashSet<>();
        units.forEach(unit -> taken.addAll(BotMarker.namesIn(unit)));
        String entry = config.entryClassName();
        String name = BotMarker.nameFor(entry.substring(entry.lastIndexOf('.') + 1), taken);
        return marker(config, ownFolder(config).resolve(name + ".java"), name);
    }

    private static Marker marker(ProjectConfig config, Path file, String name) {
        return new Marker(file.toAbsolutePath().normalize(), name, ownPackage(config) + "." + name);
    }

    private static String ownPackage(ProjectConfig config) {
        return config.parametersPackage() + "." + JavaParameterSource.BOT;
    }

    private static Path ownFolder(ProjectConfig config) {
        return config.parametersPackageDir().resolve(JavaParameterSource.BOT);
    }

    private static MethodDeclaration methodOf(CompilationUnit unit, String group, String method) {
        for (Object each : unit.types()) {
            if (!(each instanceof TypeDeclaration type) || !type.getName().getIdentifier().equals(group)) continue;
            for (MethodDeclaration declared : type.getMethods()) {
                if (declared.getName().getIdentifier().equals(method) && ParamDeclarations.isParameter(declared)) {
                    return declared;
                }
            }
        }
        return null;
    }

    /** The {@code .java} files under {@code dir}, sorted; none when it is not there. */
    private static List<Path> files(Path dir) {
        if (!Files.isDirectory(dir)) return List.of();
        try (Stream<Path> walk = Files.walk(dir)) {
            return walk.filter(file -> file.toString().endsWith(".java"))
                    .map(file -> file.toAbsolutePath().normalize()).sorted().toList();
        } catch (IOException unreadable) {
            return List.of();
        }
    }

    /** {@code file} as the editor holds it, else as the disk does. */
    private static Optional<String> source(ProjectState state, Path file) {
        if (state != null) {
            Optional<ProjectFile> open = state.getFile(file);
            if (open.isPresent()) return Optional.of(open.get().getContent());
        }
        try {
            return Optional.of(Files.readString(file));
        } catch (IOException unreadable) {
            return Optional.empty();
        }
    }
}
