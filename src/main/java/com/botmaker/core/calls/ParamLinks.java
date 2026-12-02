// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.calls;

import com.botmaker.bot.params.Param;
import com.botmaker.core.project.ProjectConfig;
import com.botmaker.core.project.RunWritten;
import com.botmaker.java.edit.BotsWriter;
import com.botmaker.java.edit.LinksFile;
import com.botmaker.java.edit.LinksFile.Entry;
import com.botmaker.java.edit.LinksFile.Ref;
import com.botmaker.java.grammar.BotAnnotation;
import com.botmaker.java.grammar.ParamValues;
import com.botmaker.java.grammar.ParamsFitter;
import com.botmaker.java.grammar.SourceParser;
import com.botmaker.java.grammar.TypeNodes;
import com.botmaker.java.parse.JavaLevel;
import org.eclipse.jdt.core.dom.CompilationUnit;
import org.eclipse.jdt.core.dom.ImportDeclaration;
import org.eclipse.jdt.core.dom.MethodDeclaration;
import org.eclipse.jdt.core.dom.TypeDeclaration;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * The bot's {@code calls/Links.java} (spec {@code 2026-11-30-linked-parameters-design.md}): which called bots'
 * parameters take one of the bot's own. A link needs all four: the same Java type, both changing outside a run and in
 * no group a run writes, the type crossing to the caller (its copy holds it), and the bot maker ticking it. A called
 * parameter takes one value only, so it is linked under one of the bot's parameters at most.
 *
 * <p>The parameters are read from {@code starting-params/}: the bot's own under {@code bot/} (or directly), each
 * called bot's copy in its marked folder. The file is written whole through {@code SourceWriter}, and deleted with
 * its last link.
 */
public final class ParamLinks {

    /** A parameter as a link sees it: where it is, its type as the file names it, and whether a link may take it. */
    record Parameter(Ref ref, String type, boolean linkable, boolean own) {}

    private ParamLinks() {}

    /** The links {@code project}'s {@code Links.java} holds; none without one. */
    public static List<Entry> read(Path project) throws IOException {
        Path file = file(project);
        if (!Files.isRegularFile(file)) return List.of();
        return LinksFile.read(JavaLevel.LATEST, Files.readString(file));
    }

    /**
     * The called bots' parameters {@code mine} may be linked to, in their order: the same type, both outside a run, in
     * no run-written group, and none linked yet. {@code plugins} answers whether a group's annotation marks values a
     * run writes; null knows none.
     */
    public static List<Ref> candidates(Path project, Ref mine, ClassLoader plugins) throws IOException {
        return candidates(project, List.of(mine), plugins).get(mine);
    }

    /**
     * {@link #candidates(Path, Ref, ClassLoader)} of each of {@code mine}, the sources read once (the Parameters
     * window asks for every card of the bot's on each reload).
     */
    public static Map<Ref, List<Ref>> candidates(Path project, Collection<Ref> mine, ClassLoader plugins)
            throws IOException {
        Map<Ref, Parameter> all = parameters(project, plugins);
        Set<Ref> taken = read(project).stream().flatMap(entry -> entry.theirs().stream()).collect(Collectors.toSet());
        Map<Ref, List<Ref>> out = new LinkedHashMap<>();
        for (Ref each : mine) out.put(each, candidates(all, taken, each));
        return out;
    }

    private static List<Ref> candidates(Map<Ref, Parameter> all, Set<Ref> taken, Ref mine) {
        Parameter own = all.get(mine);
        if (own == null || !own.own() || !own.linkable()) return List.of();
        return all.values().stream()
                .filter(each -> !each.own() && each.linkable() && each.type().equals(own.type())
                        && !taken.contains(each.ref()))
                .map(Parameter::ref).toList();
    }

    /**
     * Links {@code theirs} to {@code mine}; the files it wrote, relative to the project.
     *
     * @throws IOException with a sentence for the bot maker when the link is refused or cannot be written
     */
    public static List<Path> link(Path project, Ref mine, Ref theirs, ClassLoader plugins) throws IOException {
        List<Entry> entries = read(project);
        for (Entry entry : entries) {
            if (entry.theirs().contains(theirs)) {
                throw new IOException(name(theirs) + " already takes " + name(entry.mine()) + "'s value.");
            }
        }
        Map<Ref, Parameter> all = parameters(project, plugins);
        Parameter own = all.get(mine);
        if (own == null || !own.own()) throw new IOException(name(mine) + " is not one of this bot's parameters.");
        if (!own.linkable()) {
            throw new IOException(name(mine) + " changes during a run, so no called bot can take its value.");
        }
        Parameter called = all.get(theirs);
        if (called == null || called.own()) {
            throw new IOException(name(theirs) + " is no parameter of a bot this bot calls.");
        }
        if (!called.linkable()) throw new IOException(name(theirs) + " changes during a run, so it takes no value.");
        if (!called.type().equals(own.type())) {
            throw new IOException(name(theirs) + " holds " + called.type() + ", " + name(mine) + " "
                    + own.type() + ": a link needs one type.");
        }
        List<Entry> after = new ArrayList<>();
        boolean added = false;
        for (Entry entry : entries) {
            if (entry.mine().equals(mine)) {
                List<Ref> theirsNow = new ArrayList<>(entry.theirs());
                theirsNow.add(theirs);
                after.add(new Entry(mine, theirsNow));
                added = true;
            } else {
                after.add(entry);
            }
        }
        if (!added) after.add(new Entry(mine, List.of(theirs)));
        return write(project, after);
    }

    /** Unlinks {@code theirs} from {@code mine}; the files it changed, none when they were not linked. */
    public static List<Path> unlink(Path project, Ref mine, Ref theirs) throws IOException {
        List<Entry> entries = read(project);
        List<Entry> after = entries.stream()
                .map(entry -> entry.mine().equals(mine)
                        ? new Entry(mine, entry.theirs().stream().filter(ref -> !ref.equals(theirs)).toList())
                        : entry)
                .toList();
        return after.equals(entries) ? List.of() : write(project, after);
    }

    /**
     * Removes every line naming a parameter {@code project} no longer has, a called bot's gone with an unlink or an
     * update, or one of its own renamed; each line removed is said in {@code said}. The files it changed.
     */
    public static List<Path> prune(Path project, List<String> said) throws IOException {
        List<Entry> entries = read(project);
        if (entries.isEmpty()) return List.of();
        List<Path> unreadable = new ArrayList<>();
        Map<Ref, Parameter> all = parameters(project, null, unreadable);
        // A group half typed says nothing of what it holds: its links wait for it to read again.
        if (!unreadable.isEmpty()) return List.of();
        List<Entry> after = new ArrayList<>();
        for (Entry entry : entries) {
            if (!all.containsKey(entry.mine())) {
                said.add("The links of " + name(entry.mine()) + " are removed: this bot has no such parameter.");
                continue;
            }
            List<Ref> kept = new ArrayList<>();
            for (Ref ref : entry.theirs()) {
                if (all.containsKey(ref)) kept.add(ref);
                else said.add(name(ref) + " no longer takes " + name(entry.mine()) + "'s value: it is gone.");
            }
            after.add(new Entry(entry.mine(), kept));
        }
        return after.equals(entries) ? List.of() : write(project, after);
    }

    /** Every parameter of {@code project}'s groups and of its called bots' copies, by where it is. */
    static Map<Ref, Parameter> parameters(Path project, ClassLoader plugins) throws IOException {
        return parameters(project, plugins, new ArrayList<>());
    }

    /** {@link #parameters(Path, ClassLoader)}, each file that does not parse added to {@code unreadable}. */
    private static Map<Ref, Parameter> parameters(Path project, ClassLoader plugins, List<Path> unreadable)
            throws IOException {
        Path starting = project.resolve(ParamsFitter.STARTING);
        Map<Ref, Parameter> out = new LinkedHashMap<>();
        List<Path> own = new ArrayList<>(ChainParams.javaFiles(starting));
        own.addAll(ChainParams.javaFiles(starting.resolve("bot")));
        for (Path file : own) {
            if (!read(file, true, plugins, out)) unreadable.add(file);
        }
        for (Path folder : ChainParams.markedFolders(starting)) {
            for (Path file : ChainParams.javaFiles(starting.resolve(folder))) {
                if (!read(file, false, plugins, out)) unreadable.add(file);
            }
        }
        return out;
    }

    /** Reads {@code file}'s parameters into {@code out}; false when it does not parse. */
    private static boolean read(Path file, boolean own, ClassLoader plugins, Map<Ref, Parameter> out)
            throws IOException {
        CompilationUnit unit = SourceParser.parse(JavaLevel.LATEST, Files.readString(file));
        if (SourceParser.hasSyntaxErrors(unit) || unit.getPackage() == null) return false;
        String pkg = unit.getPackage().getName().getFullyQualifiedName();
        Map<String, String> imported = new LinkedHashMap<>();
        for (Object each : unit.imports()) {
            ImportDeclaration imp = (ImportDeclaration) each;
            String name = imp.getName().getFullyQualifiedName();
            if (!imp.isOnDemand() && !imp.isStatic()) imported.put(name.substring(name.lastIndexOf('.') + 1), name);
        }
        for (Object each : unit.types()) {
            if (!(each instanceof TypeDeclaration group) || group.isInterface()
                    || BotAnnotation.PARAM.on(group) == null) {
                continue;
            }
            boolean byRun = RunWritten.marks(group, plugins);
            String owner = pkg + "." + group.getName().getIdentifier();
            for (MethodDeclaration method : group.getMethods()) {
                if (!ParamsFitter.isParameter(method)) continue;
                String type = TypeNodes.resolvedName(method.getReturnType2(),
                        bare -> imported.getOrDefault(bare, javaLang(bare).orElse(pkg + "." + bare)));
                boolean linkable = !byRun && ParamValues.changesOf(method) != Param.Changes.DURING_RUN;
                Ref ref = new Ref(owner, method.getName().getIdentifier());
                out.put(ref, new Parameter(ref, type, linkable, own));
            }
        }
        return true;
    }

    private static Optional<String> javaLang(String simple) {
        try {
            Class.forName("java.lang." + simple, false, ParamLinks.class.getClassLoader());
            return Optional.of("java.lang." + simple);
        } catch (ClassNotFoundException | LinkageError e) {
            return Optional.empty();
        }
    }

    /** Writes {@code entries}, those with no line left dropped, or deletes the file when none is left. */
    private static List<Path> write(Path project, List<Entry> entries) throws IOException {
        List<Entry> kept = entries.stream().filter(entry -> !entry.theirs().isEmpty()).toList();
        Path file = file(project);
        if (kept.isEmpty()) {
            if (!Files.isRegularFile(file)) return List.of();
            ChainParams.deleteHeard(file);
            return List.of(project.relativize(file));
        }
        ProjectConfig config = ProjectConfig.forDirectory(project);
        return ChainParams.writeIfDiffers(project, file, LinksFile.source(JavaLevel.LATEST, config.mainPackage(), kept));
    }

    static Path file(Path project) {
        return ProjectConfig.forDirectory(project).mainPackageDir().resolve(BotsWriter.PACKAGE)
                .resolve(LinksFile.CLASS + ".java");
    }

    /** {@code Group.method}, as the Parameters window names a parameter. */
    private static String name(Ref ref) {
        return ref.group() + "." + ref.method();
    }
}
