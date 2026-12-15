// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.project.managed;

import com.botmaker.core.project.ProjectConfig;
import com.botmaker.java.edit.helpers.AstRewriteHelper;
import com.botmaker.java.index.BotIndex;
import com.botmaker.java.parse.BotParser;
import com.botmaker.plugin.api.source.ManagedMethod;
import com.botmaker.plugin.api.source.ManagedParam;
import com.botmaker.plugin.api.source.ManagedValue;
import com.botmaker.plugin.host.PluginCoordinate;
import org.eclipse.jdt.core.dom.AST;
import org.eclipse.jdt.core.dom.ASTNode;
import org.eclipse.jdt.core.dom.ASTVisitor;
import org.eclipse.jdt.core.dom.Annotation;
import org.eclipse.jdt.core.dom.CompilationUnit;
import org.eclipse.jdt.core.dom.ImportDeclaration;
import org.eclipse.jdt.core.dom.MethodDeclaration;
import org.eclipse.jdt.core.dom.Modifier;
import org.eclipse.jdt.core.dom.SimpleName;
import org.eclipse.jdt.core.dom.TypeDeclaration;
import org.eclipse.jdt.core.dom.rewrite.ASTRewrite;
import org.eclipse.jdt.core.dom.rewrite.ListRewrite;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * A plugin's parameter written in another group than its holder's, moved there whole (2026-11-05): the plugin
 * moved it, say the SDK's {@code capture} from {@code Sdk} to {@code Game}, and a bind found it in the old group.
 * The method goes as the user has it, comments and value included. A group the move leaves empty goes; the group
 * it goes to is written when the bot lacks it.
 *
 * <p>A parameter whose id the plugin now declares as a method value (2026-12-15: the SDK's tuning values, made
 * values of the bot on 2026-12-03, stayed in bots' {@code params/}) goes to the holder class, {@code static} and
 * without its {@code @Param.Shown}, its body kept; when the holder has it already, the group's copy is removed.
 *
 * <p>The group the parameter sits in is found by the plugin's mark on its method, wherever under {@code params/}
 * it is. A move is skipped, and said in {@link Moves#left()}, when the target group has a method of that name
 * already, or when the bot would no longer compile.
 *
 * <p>Pure, over the bot's one parse: nothing is written.
 */
public final class MisplacedParams {

    private MisplacedParams() {}

    /**
     * The bot after the moves.
     *
     * @param rewrites each file under {@code params/} written or created, with its whole new text
     * @param deleted  each group file the moves emptied
     * @param moved    what was moved, one sentence each
     * @param left     what was not, and why, one sentence each
     */
    public record Moves(Map<Path, String> rewrites, Set<Path> deleted, List<String> moved, List<String> left) {

        public Moves {
            rewrites = Map.copyOf(rewrites);
            deleted = Set.copyOf(deleted);
            moved = List.copyOf(moved);
            left = List.copyOf(left);
        }

        /** Whether the moves change nothing. */
        public boolean isEmpty() {
            return rewrites.isEmpty() && deleted.isEmpty();
        }
    }

    /**
     * Where one value belongs: its plugin and its holder's file, a parameter's group in {@code params/} or, for a
     * {@code value} a method value, the holder class the plugin reads it off ({@code plugins/…/Sdk.java}).
     */
    private record Home(PluginCoordinate plugin, String holder, Path file, boolean value) {}

    /** A plugin's parameter method in the bot. */
    private record Found(String id, Path file, String className, String method) {}

    /** One file's text after a move out ({@code null} when nothing is left in it) and the target's after. */
    private record Moved(String from, String to) {}

    /**
     * The moves that put each parameter of {@code byPlugin} in its holder's group.
     *
     * @param byPlugin each plugin's coordinate and the values it declares
     */
    public static Moves plan(ProjectConfig config, BotIndex index,
                             Map<PluginCoordinate, List<ManagedValue<?>>> byPlugin) {
        List<ManagedValue<?>> known = new ArrayList<>();
        Map<String, Home> homes = new LinkedHashMap<>();
        byPlugin.forEach((plugin, declared) -> {
            for (ManagedValue<?> value : declared) {
                if (value == null) continue;
                known.add(value);
                Path file = ManagedHolders.groupFile(config, plugin, value.holder());
                if (value instanceof ManagedParam<?> && file != null) {
                    homes.putIfAbsent(value.id(), new Home(plugin, value.holder(), normal(file), false));
                }
                // A parameter the plugin made a value of its own (the SDK's tuning values, 2026-12-03) leaves
                // params/ for the holder class, so no user tweaks it and the map's tools and runs read one value.
                String segment = ManagedHolders.segment(plugin);
                if (value instanceof ManagedMethod<?> && !value.onHost() && segment != null && value.holder() != null) {
                    Path holderFile = config.mainPackageDir().resolve("plugins").resolve(segment.replace('.', '/'))
                            .resolve(value.holder() + ".java");
                    homes.putIfAbsent(value.id(), new Home(plugin, value.holder(), normal(holderFile), true));
                }
            }
        });
        Path paramsDir = normal(config.parametersPackageDir());
        List<Found> found = index.read(units -> {
            List<Found> out = new ArrayList<>();
            units.forEach((file, unit) -> {
                if (!file.startsWith(paramsDir)) return;
                for (Object each : unit.types()) {
                    if (!(each instanceof TypeDeclaration type)) continue;
                    for (MethodDeclaration method : type.getMethods()) {
                        String id = ManagedIds.idOf(ManagedIds.on(method, known), known);
                        if (!id.isEmpty()) {
                            out.add(new Found(id, file, type.getName().getIdentifier(),
                                    method.getName().getIdentifier()));
                        }
                    }
                }
            });
            return List.copyOf(out);
        });

        Map<Path, String> sources = new LinkedHashMap<>(index.sources());
        BotIndex current = index;
        List<String> moved = new ArrayList<>();
        List<String> left = new ArrayList<>();
        for (Found each : found) {
            Home home = homes.get(each.id());
            if (home == null || home.file().equals(each.file()) || !sources.containsKey(each.file())) continue;
            String name = each.className() + "." + each.method() + "()";
            if (home.value()) {
                Optional<Moved> out = toHolder(sources, home, each);
                if (out.isEmpty()) {
                    left.add(name + " is a value of the bot now, not a parameter, but the bot has no "
                            + home.holder() + " class to move it to, so it was kept.");
                    continue;
                }
                Map<Path, String> tried = new LinkedHashMap<>(sources);
                if (out.get().to() != null) tried.put(home.file(), out.get().to());
                if (out.get().from() == null) tried.remove(each.file());
                else tried.put(each.file(), out.get().from());
                BotIndex after = current.replacing(tried);
                Optional<String> broken = current.firstNewError(after);
                if (broken.isPresent()) {
                    left.add(name + " is a value of the bot now, not a parameter, but the bot would no longer"
                            + " compile without it (" + broken.get() + "), so it was kept.");
                    continue;
                }
                sources = tried;
                current = after;
                moved.add(out.get().to() == null
                        ? name + " is a value of the bot now, which " + home.holder() + " holds already, so the"
                                + " parameter was removed."
                        : name + " is a value of the bot now, not a parameter, so it was moved to " + home.holder()
                                + " with its value.");
                continue;
            }
            String why = name + " belongs in the group " + home.holder();
            String toText = sources.getOrDefault(home.file(),
                    ManagedHolders.emptyGroup(config, home.plugin(), home.holder()));
            Optional<Moved> inParams = move(sources.get(each.file()), toText, each.className(), each.method(),
                    home.holder());
            if (inParams.isEmpty()) {
                left.add(why + ", which has a method of that name already, so it was not moved; merge the two by"
                        + " hand.");
                continue;
            }
            Map<Path, String> tried = new LinkedHashMap<>(sources);
            tried.put(home.file(), inParams.get().to());
            if (inParams.get().from() == null) tried.remove(each.file());
            else tried.put(each.file(), inParams.get().from());
            BotIndex after = current.replacing(tried);
            Optional<String> broken = current.firstNewError(after);
            if (broken.isPresent()) {
                left.add(why + ", but the bot would no longer compile there (" + broken.get()
                        + "), so it was not moved.");
                continue;
            }
            sources = tried;
            current = after;
            moved.add(name + " was moved to the group " + home.holder() + ", where its plugin declares it now.");
        }

        Map<Path, String> rewrites = new LinkedHashMap<>();
        sources.forEach((file, text) -> {
            if (!text.equals(index.sources().get(file))) rewrites.put(file, text);
        });
        Set<Path> deleted = new LinkedHashSet<>(index.sources().keySet());
        deleted.removeAll(sources.keySet());
        return new Moves(rewrites, deleted, moved, left);
    }

    /**
     * {@code className.method} moved from {@code from} into {@code toClass} of {@code to}, as the text it is
     * written as, its leading comments and the imports its names need with it; empty when {@code from} lacks it or
     * {@code to} has a method of its name already.
     *
     * <p>The method crosses as a string placeholder of its own source, from its extended start, so the author's
     * method lands in the other file exactly as written: its comments, javadoc and layout. A copied tree would be
     * printed again by JDT. Both files are still edited as trees: the removal, the imports and the member list.
     */
    private static Optional<Moved> move(String from, String to, String className, String method, String toClass) {
        CompilationUnit source = BotParser.syntax(from);
        MethodDeclaration moving = method(source, className, method);
        CompilationUnit target = BotParser.syntax(to);
        TypeDeclaration into = type(target, toClass);
        if (moving == null || into == null || method(target, toClass, method) != null) return Optional.empty();
        int start = source.getExtendedStartPosition(moving);
        String text = dedented(from.substring(start, start + source.getExtendedLength(moving)),
                start - (from.lastIndexOf('\n', start - 1) + 1));
        String fromAfter = without(from, source, moving);

        ASTRewrite in = ASTRewrite.create(target.getAST());
        ListRewrite members = in.getListRewrite(into, TypeDeclaration.BODY_DECLARATIONS_PROPERTY);
        members.insertLast(in.createStringPlaceholder(text, ASTNode.METHOD_DECLARATION), null);
        addImports(in, target, source, moving);
        return Optional.of(new Moved(fromAfter, AstRewriteHelper.applyRewrite(in, to)));
    }

    /**
     * The group method {@code found} moved into its holder class as a static method of the same body; its group
     * without it, and a null target when the holder has that method already. Empty when the bot lacks the holder.
     */
    private static Optional<Moved> toHolder(Map<Path, String> sources, Home home, Found found) {
        String to = sources.get(home.file());
        String from = sources.get(found.file());
        if (to == null || from == null) return Optional.empty();
        Optional<Moved> moved = move(asHolderMethod(from, found.className(), found.method()), to,
                found.className(), found.method(), home.holder());
        if (moved.isPresent()) {
            // The group's text is the original's, its own method removed: the static form lands only in the holder.
            CompilationUnit source = BotParser.syntax(from);
            MethodDeclaration leaving = method(source, found.className(), found.method());
            return Optional.of(new Moved(without(from, source, leaving), moved.get().to()));
        }
        CompilationUnit source = BotParser.syntax(from);
        MethodDeclaration leaving = method(source, found.className(), found.method());
        CompilationUnit target = BotParser.syntax(to);
        if (leaving == null || method(target, home.holder(), found.method()) == null) return Optional.empty();
        return Optional.of(new Moved(without(from, source, leaving), null));
    }

    /**
     * {@code text}, a member copied from column {@code column}, its lines after the first moved left by that column:
     * the placeholder indents each line after the first to the target's member column, so the copy lands as written.
     */
    private static String dedented(String text, int column) {
        if (column <= 0) return text;
        String[] lines = text.split("\n", -1);
        StringBuilder out = new StringBuilder(lines[0]);
        for (int i = 1; i < lines.length; i++) {
            String line = lines[i];
            int cut = 0;
            while (cut < column && cut < line.length() && (line.charAt(cut) == ' ' || line.charAt(cut) == '\t')) cut++;
            out.append('\n').append(line.substring(cut));
        }
        return out.toString();
    }

    /** {@code from} without {@code moving} and the imports only it named; null when nothing would be left. */
    private static String without(String from, CompilationUnit source, MethodDeclaration moving) {
        TypeDeclaration owner = (TypeDeclaration) moving.getParent();
        if (owner.bodyDeclarations().size() == 1 && source.types().size() == 1) return null;
        ASTRewrite out = ASTRewrite.create(source.getAST());
        out.remove(moving, null);
        dropImportsOnlyIn(out, source, moving);
        return AstRewriteHelper.applyRewrite(out, from);
    }

    /**
     * {@code from} with the group method {@code className.method} shaped as its holder's method: {@code static}, and
     * without the {@code @Param.Shown} a parameter carries. Its body, the author's value, is kept as written.
     */
    private static String asHolderMethod(String from, String className, String method) {
        CompilationUnit source = BotParser.syntax(from);
        MethodDeclaration moving = method(source, className, method);
        if (moving == null) return from;
        AST ast = source.getAST();
        ASTRewrite rewrite = ASTRewrite.create(ast);
        ListRewrite modifiers = rewrite.getListRewrite(moving, MethodDeclaration.MODIFIERS2_PROPERTY);
        Modifier access = null;
        for (Object each : moving.modifiers()) {
            if (each instanceof Annotation annotation && isShown(annotation)) modifiers.remove(annotation, null);
            if (each instanceof Modifier modifier && modifier.isPublic()) access = modifier;
        }
        if (!Modifier.isStatic(moving.getModifiers())) {
            Modifier added = ast.newModifier(Modifier.ModifierKeyword.STATIC_KEYWORD);
            if (access == null) modifiers.insertLast(added, null);
            else modifiers.insertAfter(added, access, null);
        }
        return AstRewriteHelper.applyRewrite(rewrite, from);
    }

    /** Whether {@code annotation} is {@code @Param.Shown}, spelled through its outer class or imported alone. */
    private static boolean isShown(Annotation annotation) {
        String name = annotation.getTypeName().getFullyQualifiedName();
        return name.equals("Shown") || name.endsWith("Param.Shown");
    }

    private static MethodDeclaration method(CompilationUnit unit, String className, String name) {
        TypeDeclaration type = type(unit, className);
        if (type == null) return null;
        for (MethodDeclaration method : type.getMethods()) {
            if (method.getName().getIdentifier().equals(name)) return method;
        }
        return null;
    }

    private static TypeDeclaration type(CompilationUnit unit, String className) {
        for (Object each : unit.types()) {
            if (each instanceof TypeDeclaration type && type.getName().getIdentifier().equals(className)) return type;
        }
        return null;
    }

    /**
     * The single-type imports of {@code old} that {@code moving} names and {@code unit} lacks, added to it. An
     * on-demand import is not copied: two of them may declare one name, and a name only one gives fails the
     * compile check, so the move is skipped.
     */
    private static void addImports(ASTRewrite rewrite, CompilationUnit unit, CompilationUnit old,
                                   MethodDeclaration moving) {
        Set<String> used = names(moving, null);
        Set<String> have = new HashSet<>();
        for (Object each : unit.imports()) have.add(key((ImportDeclaration) each));
        AST ast = unit.getAST();
        ListRewrite imports = rewrite.getListRewrite(unit, CompilationUnit.IMPORTS_PROPERTY);
        for (Object each : old.imports()) {
            ImportDeclaration imported = (ImportDeclaration) each;
            if (imported.isOnDemand() || have.contains(key(imported))) continue;
            String name = imported.getName().getFullyQualifiedName();
            if (!used.contains(simple(name))) continue;
            ImportDeclaration added = ast.newImportDeclaration();
            added.setName(ast.newName(name));
            added.setStatic(imported.isStatic());
            imports.insertLast(added, null);
        }
    }

    /** The single-type imports of {@code unit} that {@code moving} names and nothing else in the unit does, removed. */
    private static void dropImportsOnlyIn(ASTRewrite rewrite, CompilationUnit unit, MethodDeclaration moving) {
        Set<String> inMoving = names(moving, null);
        Set<String> elsewhere = new HashSet<>();
        for (Object each : unit.types()) elsewhere.addAll(names((ASTNode) each, moving));
        for (Object each : unit.imports()) {
            ImportDeclaration imported = (ImportDeclaration) each;
            if (imported.isOnDemand()) continue;
            String name = simple(imported.getName().getFullyQualifiedName());
            if (inMoving.contains(name) && !elsewhere.contains(name)) rewrite.remove(imported, null);
        }
    }

    /** Every simple name written in {@code node}, but those inside {@code skipped}. */
    private static Set<String> names(ASTNode node, ASTNode skipped) {
        Set<String> out = new HashSet<>();
        node.accept(new ASTVisitor() {
            @Override
            public boolean preVisit2(ASTNode visited) {
                return visited != skipped;
            }

            @Override
            public boolean visit(SimpleName name) {
                out.add(name.getIdentifier());
                return true;
            }
        });
        return out;
    }

    private static String simple(String name) {
        return name.substring(name.lastIndexOf('.') + 1);
    }

    private static String key(ImportDeclaration imported) {
        return (imported.isStatic() ? "static " : "") + imported.getName().getFullyQualifiedName()
                + (imported.isOnDemand() ? ".*" : "");
    }

    /** {@code file}'s text, or null when it is not there. */
    private static Path normal(Path path) {
        return path.toAbsolutePath().normalize();
    }
}
