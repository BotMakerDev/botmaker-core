// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.project.managed;

import com.botmaker.core.plugin.PluginHost;
import com.botmaker.java.edit.ImportManager;
import com.botmaker.java.edit.helpers.AstRewriteHelper;
import com.botmaker.java.grammar.SourceFormatter;
import com.botmaker.java.grammar.ValueTypes;
import com.botmaker.java.index.BotIndex;
import com.botmaker.java.index.nav.Refactor;
import com.botmaker.java.parse.BotParser;
import com.botmaker.java.parse.JavaLevel;
import com.botmaker.plugin.api.source.PluginValues;
import org.eclipse.jdt.core.dom.AST;
import org.eclipse.jdt.core.dom.ASTNode;
import org.eclipse.jdt.core.dom.AbstractTypeDeclaration;
import org.eclipse.jdt.core.dom.CompilationUnit;
import org.eclipse.jdt.core.dom.ImportDeclaration;
import org.eclipse.jdt.core.dom.Modifier;
import org.eclipse.jdt.core.dom.PackageDeclaration;
import org.eclipse.jdt.core.dom.ParameterizedType;
import org.eclipse.jdt.core.dom.RecordDeclaration;
import org.eclipse.jdt.core.dom.SimpleType;
import org.eclipse.jdt.core.dom.SingleVariableDeclaration;
import org.eclipse.jdt.core.dom.Type;
import org.eclipse.jdt.core.dom.rewrite.ASTRewrite;
import org.eclipse.jdt.core.dom.rewrite.ListRewrite;

import javax.lang.model.SourceVersion;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * A set of records (the contract's {@code ManagedOpenSet.OfRecords}, 2026-11-27): a holder of records nested in it,
 * data only, each a member by its simple name.
 *
 * <pre>{@code
 * public final class Shapes {
 *     public record RecentApp(String name, List<Badge> badges) {}
 *     public record Badge(String label) {}
 * }
 * }</pre>
 *
 * <p>A component holds a JDK class or another record of the holder, alone or as a {@code java.util.List}. Pure, as
 * {@link NestedClasses} is: a reading or a plan out, every plan compiled as the whole bot, nothing written.
 */
public final class NestedRecords {

    private NestedRecords() {}

    /**
     * The records of the set {@code id}, in the order they are written, each with the components it holds as the
     * contract says them; a component whose type is none of those is left out. Empty when no class carries the id.
     */
    public static List<PluginValues.RecordOf> all(BotIndex index, String id) {
        if (id == null || id.isBlank()) return List.of();
        return index.read(units -> {
            for (Map.Entry<Path, CompilationUnit> entry : units.entrySet()) {
                for (Object each : entry.getValue().types()) {
                    if (each instanceof AbstractTypeDeclaration type && ManagedSets.carries(type, id)) {
                        return of(entry.getValue(), type);
                    }
                }
            }
            return List.<PluginValues.RecordOf>of();
        });
    }

    /**
     * The qualified name of the record {@code record} of the set {@code id}, {@code com.mybot.Shapes.Visit}, as a
     * parameter's type names it (2026-12-01); empty when no one class carries the id or it nests no such record.
     */
    public static Optional<String> qualifiedName(BotIndex index, String id, String record) {
        return holder(index, id, record).map(found -> found.qualified() + "." + record);
    }

    /**
     * The simple name of the one class carrying the set {@code id} that nests the record {@code record}, {@code Shapes}:
     * what a reference to one of its components names (2026-12-14); empty as {@link #qualifiedName} is.
     */
    public static Optional<String> holderName(BotIndex index, String id, String record) {
        return holder(index, id, record).map(Holding::simple);
    }

    private record Holding(String qualified, String simple) {}

    private static Optional<Holding> holder(BotIndex index, String id, String record) {
        if (id == null || id.isBlank() || record == null) return Optional.empty();
        return index.read(units -> {
            for (CompilationUnit unit : units.values()) {
                for (Object each : unit.types()) {
                    if (!(each instanceof AbstractTypeDeclaration type) || !ManagedSets.carries(type, id)) continue;
                    if (records(type).stream().noneMatch(r -> r.getName().getIdentifier().equals(record))) {
                        return Optional.<Holding>empty();
                    }
                    String holder = type.getName().getIdentifier();
                    PackageDeclaration in = unit.getPackage();
                    return Optional.of(new Holding((in == null ? "" : in.getName().getFullyQualifiedName() + ".")
                            + holder, holder));
                }
            }
            return Optional.<Holding>empty();
        });
    }

    /** The records nested in {@code holder}, read off {@code unit}. */
    static List<PluginValues.RecordOf> of(CompilationUnit unit, AbstractTypeDeclaration holder) {
        List<RecordDeclaration> records = records(holder);
        Set<String> names = new HashSet<>();
        for (RecordDeclaration record : records) names.add(record.getName().getIdentifier());
        List<PluginValues.RecordOf> out = new ArrayList<>();
        for (RecordDeclaration record : records) {
            List<PluginValues.Component> components = new ArrayList<>();
            for (Object each : record.recordComponents()) {
                SingleVariableDeclaration component = (SingleVariableDeclaration) each;
                component(unit, names, component.getName().getIdentifier(), component.getType())
                        .ifPresent(components::add);
            }
            // A record with a component the contract cannot say is left out whole: a part of it would read as
            // another record, and be reused as one.
            if (components.size() != record.recordComponents().size()) continue;
            out.add(PluginValues.RecordOf.of(record.getName().getIdentifier(), components));
        }
        return List.copyOf(out);
    }

    /** {@code type} as a component, or empty when it holds none the contract says. */
    private static Optional<PluginValues.Component> component(CompilationUnit unit, Set<String> records, String name,
                                                              Type type) {
        if (type instanceof ParameterizedType generic && generic.typeArguments().size() == 1
                && "java.util.List".equals(jdkClass(unit, generic.getType()).map(Class::getName).orElse(null))) {
            return component(unit, records, name, (Type) generic.typeArguments().getFirst())
                    .filter(inner -> !inner.isList()).map(PluginValues.Component::listed);
        }
        if (!(type instanceof SimpleType simple)) return Optional.empty();
        String spelled = simple.getName().getFullyQualifiedName();
        if (records.contains(spelled)) return Optional.of(PluginValues.Component.ofRecord(name, spelled));
        // A raw generic (List, Map) is no component: its element is lost.
        return jdkClass(unit, type).filter(jdk -> jdk.getTypeParameters().length == 0)
                .map(jdk -> PluginValues.Component.of(name, jdk));
    }

    /**
     * The JDK class {@code type} names: written whole, imported by name, in {@code java.lang}, or imported on demand —
     * in Java's order, a single-type import shadowing the rest.
     */
    private static Optional<Class<?>> jdkClass(CompilationUnit unit, Type type) {
        if (!(type instanceof SimpleType simple)) return Optional.empty();
        String spelled = simple.getName().getFullyQualifiedName();
        List<String> candidates = new ArrayList<>();
        if (spelled.startsWith("java.")) candidates.add(spelled);
        List<String> onDemand = new ArrayList<>();
        for (Object each : unit.imports()) {
            ImportDeclaration imported = (ImportDeclaration) each;
            String name = imported.getName().getFullyQualifiedName();
            if (imported.isStatic()) continue;
            if (imported.isOnDemand()) onDemand.add(name + "." + spelled);
            else if (name.endsWith("." + spelled)) {
                // Imported by name: that class or none, never one an on-demand import finds.
                if (!name.startsWith("java.")) return Optional.empty();
                candidates.add(name);
            }
        }
        candidates.add("java.lang." + spelled);
        candidates.addAll(onDemand);
        for (String candidate : candidates) {
            if (!candidate.startsWith("java.")) continue;
            try {
                return Optional.of(Class.forName(candidate, false, ClassLoader.getPlatformClassLoader()));
            } catch (ClassNotFoundException | LinkageError notThere) {
                // the next candidate
            }
        }
        return Optional.empty();
    }

    /**
     * {@code public record <name>(<components>) {}} after the set's last record, else last in the holder — refused
     * when a name is not a Java name or is taken, there is no component or two share a name, one names a record the
     * holder lacks or a class that is not the JDK's, or the bot would not compile.
     */
    public static Refactor.Outcome add(BotIndex index, String id, String name,
                                       List<PluginValues.Component> components) {
        if (!isJavaName(name)) return new Refactor.Refused("“" + name + "” is not a name Java accepts.");
        if (components == null || components.isEmpty()) {
            return new Refactor.Refused(name + " needs at least one component.");
        }
        Set<String> seen = new HashSet<>();
        for (PluginValues.Component component : components) {
            if (!isJavaName(component.name())) {
                return new Refactor.Refused("“" + component.name() + "” is not a name Java accepts.");
            }
            if (!seen.add(component.name())) return new Refactor.Refused(name + " has two components "
                    + component.name() + ".");
        }
        List<ManagedSets.Holder> holders = ManagedSets.holders(index, id);
        String mark = ManagedIds.spelled(id, PluginHost.managedValues());
        if (holders.size() != 1) {
            return new Refactor.Refused(holders.isEmpty() ? "The project has no class marked " + mark + "."
                    : "More than one class is marked " + mark + ", so which one gets " + name + " is not clear.");
        }
        ManagedSets.Holder holder = holders.getFirst();
        String source = index.sources().get(holder.file());
        Written written = added(source, holder.className(), name, components);
        if (written.refusal() != null) return new Refactor.Refused(written.refusal());
        return Refactor.checked(index, new Refactor.Planned("Added " + holder.className() + "." + name,
                Map.of(holder.file(), written.source())), "Adding " + holder.className() + "." + name);
    }

    /** A source with the record added, or why not. */
    record Written(String source, String refusal) {}

    /** {@code source} with the record added to {@code holderName}, or why it is not. */
    static Written added(String source, String holderName, String name, List<PluginValues.Component> components) {
        CompilationUnit unit = BotParser.syntax(source);
        AST ast = unit.getAST();
        if (!(ManagedSets.topLevel(unit, holderName) instanceof AbstractTypeDeclaration holder)) {
            return new Written(null, "No class " + holderName + " to add " + name + " to.");
        }
        Set<String> records = new HashSet<>();
        for (RecordDeclaration record : records(holder)) records.add(record.getName().getIdentifier());
        for (Object each : holder.bodyDeclarations()) {
            if (each instanceof AbstractTypeDeclaration type && type.getName().getIdentifier().equals(name)) {
                return new Written(null, holderName + " already has " + name + ".");
            }
        }
        Set<String> imports = new LinkedHashSet<>();
        RecordDeclaration record = ast.newRecordDeclaration();
        record.setName(ast.newSimpleName(name));
        @SuppressWarnings("unchecked")
        List<Object> modifiers = record.modifiers();
        modifiers.addAll(ast.newModifiers(Modifier.PUBLIC));
        @SuppressWarnings("unchecked")
        List<Object> declared = record.recordComponents();
        for (PluginValues.Component component : components) {
            Type type;
            if (component.isRecord()) {
                // A record of the set, or the one being added: Badge, or RecentApp holding a RecentApp.
                if (!records.contains(component.type()) && !component.type().equals(name)) {
                    return new Written(null, holderName + " has no record " + component.type() + " for "
                            + name + "." + component.name() + ".");
                }
                type = ast.newSimpleType(ast.newSimpleName(component.type()));
            } else {
                Class<?> jdk;
                try {
                    jdk = Class.forName(component.type(), false, ClassLoader.getPlatformClassLoader());
                } catch (ClassNotFoundException | LinkageError notThere) {
                    return new Written(null, component.type() + " is no class of the JDK.");
                }
                Optional<Type> node = ValueTypes.node(ast, jdk, imports);
                if (node.isEmpty()) return new Written(null, component.type() + " cannot be written.");
                type = node.get();
            }
            if (component.isList()) {
                Optional<Type> list = ValueTypes.node(ast, List.class, imports);
                if (!(list.orElse(null) instanceof SimpleType raw)) {
                    return new Written(null, "A List cannot be written.");
                }
                ParameterizedType generic = ast.newParameterizedType(raw);
                @SuppressWarnings("unchecked")
                List<Object> arguments = generic.typeArguments();
                arguments.add(type);
                type = generic;
            }
            SingleVariableDeclaration variable = ast.newSingleVariableDeclaration();
            variable.setType(type);
            variable.setName(ast.newSimpleName(component.name()));
            declared.add(variable);
        }
        ASTRewrite rewrite = ASTRewrite.create(ast);
        ListRewrite list = rewrite.getListRewrite(holder, holder.getBodyDeclarationsProperty());
        List<RecordDeclaration> existing = records(holder);
        ASTNode last = existing.isEmpty() ? null : existing.getLast();
        if (last == null) list.insertLast(record, null);
        else list.insertAfter(record, last, null);
        for (String each : imports) ImportManager.addImport(unit, rewrite, each);
        String added = SourceFormatter.formatValue(JavaLevel.of(rewrite.getAST()), source,
                AstRewriteHelper.applyRewrite(rewrite, source));
        return added.equals(source) ? new Written(null, holderName + "." + name + " could not be written.")
                : new Written(added, null);
    }

    private static List<RecordDeclaration> records(AbstractTypeDeclaration holder) {
        List<RecordDeclaration> out = new ArrayList<>();
        for (Object each : holder.bodyDeclarations()) if (each instanceof RecordDeclaration record) out.add(record);
        return out;
    }

    private static boolean isJavaName(String name) {
        return name != null && SourceVersion.isIdentifier(name) && !SourceVersion.isKeyword(name);
    }
}
