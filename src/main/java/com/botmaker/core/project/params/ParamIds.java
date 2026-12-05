// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.project.params;

import com.botmaker.bot.Coordinate;
import com.botmaker.bot.params.Param;
import com.botmaker.bot.params.ParamKey;
import com.botmaker.core.project.managed.ManagedIds;
import com.botmaker.java.grammar.BotAnnotation;
import com.botmaker.java.grammar.ParamDeclarations;
import com.botmaker.java.grammar.SourceNames;
import com.botmaker.plugin.api.source.ManagedValue;
import com.botmaker.plugin.host.LoadedPlugin;
import org.eclipse.jdt.core.dom.ASTVisitor;
import org.eclipse.jdt.core.dom.AbstractTypeDeclaration;
import org.eclipse.jdt.core.dom.Annotation;
import org.eclipse.jdt.core.dom.AnnotationTypeDeclaration;
import org.eclipse.jdt.core.dom.CompilationUnit;
import org.eclipse.jdt.core.dom.Expression;
import org.eclipse.jdt.core.dom.FieldAccess;
import org.eclipse.jdt.core.dom.MemberValuePair;
import org.eclipse.jdt.core.dom.MethodDeclaration;
import org.eclipse.jdt.core.dom.NormalAnnotation;
import org.eclipse.jdt.core.dom.QualifiedName;
import org.eclipse.jdt.core.dom.SimpleName;
import org.eclipse.jdt.core.dom.SingleMemberAnnotation;
import org.eclipse.jdt.core.dom.TypeDeclaration;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Every parameter's id as the bot's source spells it (spec {@code 2026-12-04-params-variants-design.md} §2): a
 * {@link ParamKey} of its owner's coordinate and the constant its one mark holds. The bot's own mark is an annotation
 * the bot declares, meta-annotated {@link Param.Marker}, owned by the bot's coordinate; a plugin's is its marker, owned
 * by the plugin. Read off JDT trees, with or without bindings: {@link ParamKey#of} reads the same at run time.
 */
public final class ParamIds {

    /** The canonical name of the meta-annotation a bot's marker carries. */
    public static final String MARKER = Param.Marker.class.getCanonicalName();

    private ParamIds() {}

    /**
     * Who owns which mark.
     *
     * @param bot           the bot's coordinate
     * @param botMarkers    the canonical names of the bot's own markers ({@link #botMarkers})
     * @param pluginMarkers  each plugin marker's canonical name, to its plugin's coordinate
     * @param libraryMarkers each marker a library-bot the bot links declares, to the library's coordinate (plan phase
     *                       5h): the library owns its ids in every bot that links it
     */
    public record Owners(Coordinate bot, Set<String> botMarkers, Map<String, Coordinate> pluginMarkers,
                         Map<String, Coordinate> libraryMarkers) {

        public Owners {
            Objects.requireNonNull(bot, "bot");
            botMarkers = Set.copyOf(botMarkers);
            pluginMarkers = Map.copyOf(pluginMarkers);
            libraryMarkers = Map.copyOf(libraryMarkers);
        }

        /** The owners of a bot that links no library. */
        public Owners(Coordinate bot, Set<String> botMarkers, Map<String, Coordinate> pluginMarkers) {
            this(bot, botMarkers, pluginMarkers, Map.of());
        }

        /** These owners and the markers of {@code library}'s own {@code units}, owned by {@code library}. */
        public Owners withLibrary(Coordinate library, Collection<CompilationUnit> units) {
            Map<String, Coordinate> libraries = new LinkedHashMap<>(libraryMarkers);
            for (String marker : ParamIds.botMarkers(units)) {
                if (!botMarkers.contains(marker)) libraries.putIfAbsent(marker, library);
            }
            return new Owners(bot, botMarkers, pluginMarkers, libraries);
        }

        /** The owners of {@code units}' marks: the bot's markers found in them, the plugins' from {@code plugins}. */
        public static Owners of(Coordinate bot, Collection<CompilationUnit> units, Collection<LoadedPlugin> plugins) {
            return new Owners(bot, ParamIds.botMarkers(units), pluginMarkers(plugins));
        }

        /** Each marker of {@code plugins}' managed values, to the plugin that declares it; the first plugin wins. */
        public static Map<String, Coordinate> pluginMarkers(Collection<LoadedPlugin> plugins) {
            Map<String, Coordinate> markers = new LinkedHashMap<>();
            for (LoadedPlugin plugin : plugins) {
                Coordinate owner = Coordinate.of(plugin.coordinate().groupId(), plugin.coordinate().artifactId());
                for (ManagedValue<?> value : plugin.plugin().managedValues()) {
                    markers.putIfAbsent(ManagedIds.Typed.of(value).markerCanonical(), owner);
                }
            }
            return markers;
        }
    }

    /** One mark on a parameter: its owner's coordinate, the marker's canonical name, and the constant it holds. */
    public record Mark(Coordinate owner, String marker, String constant) {

        public ParamKey key() {
            return new ParamKey(owner, constant);
        }
    }

    /** Why the bot's parameters cannot be run as they are. */
    public enum Kind {
        /** A parameter carries no mark: it has no id. */
        UNMARKED,
        /** A parameter carries two marks: it has two ids. */
        TWO_MARKS,
        /** Two parameters carry one id. */
        SAME_ID,
        /** The bot's coordinate is a plugin's: their ids would mix. */
        PLUGIN_COORDINATE,
        /** The bot's pom names no coordinate: its ids have no owner. */
        NO_COORDINATE
    }

    /**
     * One refusal.
     *
     * @param group  the group class's simple name; empty for {@link Kind#PLUGIN_COORDINATE} and
     *               {@link Kind#NO_COORDINATE}
     * @param method the parameter's method; empty for both too
     */
    public record Refusal(Kind kind, String group, String method, String words) {}

    /** The canonical names of the annotation types in {@code units} meta-annotated {@link Param.Marker}. */
    public static Set<String> botMarkers(Collection<CompilationUnit> units) {
        Set<String> out = new LinkedHashSet<>();
        for (CompilationUnit unit : units) {
            unit.accept(new ASTVisitor() {
                @Override
                public boolean visit(AnnotationTypeDeclaration type) {
                    for (Object modifier : type.modifiers()) {
                        if (modifier instanceof Annotation annotation
                                && SourceNames.refersTo(annotation.getTypeName(), MARKER)) {
                            out.add(canonicalOf(type));
                        }
                    }
                    return true;
                }
            });
        }
        return out;
    }

    /** Every mark on {@code method} that {@code owners} know, in the order written. */
    public static List<Mark> marks(MethodDeclaration method, Owners owners) {
        List<Mark> out = new ArrayList<>();
        for (Object modifier : method.modifiers()) {
            if (!(modifier instanceof Annotation annotation)) continue;
            Optional<String> constant = constantOf(annotation);
            if (constant.isEmpty()) continue;
            for (String marker : owners.botMarkers()) {
                if (SourceNames.refersTo(annotation.getTypeName(), marker)) {
                    out.add(new Mark(owners.bot(), marker, constant.get()));
                }
            }
            owners.pluginMarkers().forEach((marker, plugin) -> {
                if (SourceNames.refersTo(annotation.getTypeName(), marker)) {
                    out.add(new Mark(plugin, marker, constant.get()));
                }
            });
            owners.libraryMarkers().forEach((marker, library) -> {
                if (SourceNames.refersTo(annotation.getTypeName(), marker)) {
                    out.add(new Mark(library, marker, constant.get()));
                }
            });
        }
        return out;
    }

    /** {@code method}'s id: its one mark's key; empty with none or several. */
    public static Optional<ParamKey> keyOf(MethodDeclaration method, Owners owners) {
        List<Mark> marks = marks(method, owners);
        return marks.size() == 1 ? Optional.of(marks.getFirst().key()) : Optional.empty();
    }

    /**
     * What keeps the parameters of {@code units} from running: each parameter method of a {@code @Param} group
     * ({@link ParamDeclarations#isParameter}) needs exactly one mark, no two one id, and the bot's coordinate is no plugin's.
     * Empty when they all can run.
     */
    public static List<Refusal> check(Collection<CompilationUnit> units, Owners owners) {
        List<Refusal> out = new ArrayList<>();
        if (owners.pluginMarkers().containsValue(owners.bot())) {
            out.add(new Refusal(Kind.PLUGIN_COORDINATE, "", "", "The bot's coordinate " + owners.bot()
                    + " is a plugin's: give the bot its own groupId:artifactId."));
        }
        Map<ParamKey, String> seen = new LinkedHashMap<>();
        for (CompilationUnit unit : units) {
            for (Object each : unit.types()) {
                if (!(each instanceof TypeDeclaration type) || type.isInterface()) continue;
                if (BotAnnotation.PARAM.on(type) == null) continue;
                String group = type.getName().getIdentifier();
                for (MethodDeclaration method : type.getMethods()) {
                    if (!ParamDeclarations.isParameter(method)) continue;
                    String name = method.getName().getIdentifier();
                    String said = group + "." + name + "()";
                    List<Mark> marks = marks(method, owners);
                    if (marks.isEmpty()) {
                        out.add(new Refusal(Kind.UNMARKED, group, name, carriesMark(method)
                                ? said + " is marked by an annotation no loaded plugin declares: add its plugin, or"
                                        + " remove the mark so it is given the bot's."
                                : said + " has no id: mark it with the bot's parameter marker."));
                    } else if (marks.size() > 1) {
                        out.add(new Refusal(Kind.TWO_MARKS, group, name, said + " has " + marks.size()
                                + " ids: keep one mark."));
                    } else {
                        ParamKey key = marks.getFirst().key();
                        String before = seen.putIfAbsent(key, said);
                        if (before != null) {
                            out.add(new Refusal(Kind.SAME_ID, group, name, said + " and " + before + " are both "
                                    + key + ": give each its own constant."));
                        }
                    }
                }
            }
        }
        return out;
    }

    /**
     * Whether {@code method} carries some mark, known or not: an annotation naming an enum constant as its value,
     * other than {@code @Param}'s own. A plugin's mark counts without the plugin loaded, so no pass marks it twice.
     */
    public static boolean carriesMark(MethodDeclaration method) {
        for (Object modifier : method.modifiers()) {
            if (modifier instanceof Annotation annotation
                    && !SourceNames.refersTo(annotation.getTypeName(), Param.Shown.class.getCanonicalName())
                    && !SourceNames.refersTo(annotation.getTypeName(), Param.Kept.class.getCanonicalName())
                    && constantOf(annotation).isPresent()) {
                return true;
            }
        }
        return false;
    }

    /** The enum constant {@code annotation}'s {@code value} names; empty when it names none. */
    static Optional<String> constantOf(Annotation annotation) {
        Expression value = null;
        if (annotation instanceof SingleMemberAnnotation single) value = single.getValue();
        if (annotation instanceof NormalAnnotation normal) {
            for (Object each : normal.values()) {
                MemberValuePair pair = (MemberValuePair) each;
                if (pair.getName().getIdentifier().equals("value")) value = pair.getValue();
            }
        }
        return switch (value) {
            case QualifiedName qualified -> Optional.of(qualified.getName().getIdentifier());
            case SimpleName simple -> Optional.of(simple.getIdentifier());
            case FieldAccess access -> Optional.of(access.getName().getIdentifier());
            case null, default -> Optional.empty();
        };
    }

    private static String canonicalOf(AbstractTypeDeclaration type) {
        StringBuilder name = new StringBuilder(type.getName().getIdentifier());
        for (var parent = type.getParent(); parent != null; parent = parent.getParent()) {
            if (parent instanceof AbstractTypeDeclaration outer) name.insert(0, outer.getName().getIdentifier() + ".");
            if (parent instanceof CompilationUnit unit && unit.getPackage() != null) {
                name.insert(0, unit.getPackage().getName().getFullyQualifiedName() + ".");
            }
        }
        return name.toString();
    }
}
