// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.calls;

import com.botmaker.java.grammar.BotAnnotation;
import com.botmaker.java.grammar.ParamsFitter;
import com.botmaker.java.grammar.SourceParser;
import com.botmaker.java.grammar.TypeNodes;
import com.botmaker.java.parse.JavaLevel;
import org.eclipse.jdt.core.dom.CompilationUnit;
import org.eclipse.jdt.core.dom.ImportDeclaration;
import org.eclipse.jdt.core.dom.MethodDeclaration;
import org.eclipse.jdt.core.dom.Type;
import org.eclipse.jdt.core.dom.TypeDeclaration;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Predicate;
import java.util.stream.Stream;

/**
 * The parameters of a bot's groups, read off its files, never run: what {@link TakesFile} writes a setter for. Since
 * 2026-12-03 (spec {@code 2026-12-03-called-bot-takes-design.md}) nothing is matched by type between two bots.
 */
final class CallInputs {

    private CallInputs() {}

    /**
     * One parameter of a bot.
     *
     * @param owner  its group, {@code pkg.Group}
     * @param method its method's name
     * @param type   its method's return type as written, compared only by {@link TypeNodes#same}
     */
    record Input(String owner, String method, Type type) {

        /**
         * Its type as another file writes it, every class whole. A name its file did not make whole is
         * {@code java.lang}'s, else an on-demand import's when {@code known} has it there, else its package's.
         */
        String wholeName(Predicate<String> known) {
            CompilationUnit unit = (CompilationUnit) type.getRoot();
            String pkg = unit.getPackage() == null ? "" : unit.getPackage().getName().getFullyQualifiedName();
            return TypeNodes.wholeName(type, bare -> {
                // A nested name, Map.Entry, is made whole by its first segment.
                int dot = bare.indexOf('.');
                String first = dot < 0 ? bare : bare.substring(0, dot);
                String rest = bare.substring(first.length());
                return javaLang(first).orElseGet(() -> {
                    for (Object each : unit.imports()) {
                        ImportDeclaration imp = (ImportDeclaration) each;
                        if (!imp.isOnDemand() || imp.isStatic()) continue;
                        String candidate = qualified(imp.getName().getFullyQualifiedName(), first);
                        if (known.test(candidate)) return candidate;
                    }
                    return qualified(pkg, first);
                }) + rest;
            });
        }

        private static String qualified(String pkg, String bare) {
            return pkg.isEmpty() ? bare : pkg + "." + bare;
        }
    }

    /** Every parameter of the groups in {@code folder} and below. */
    static List<Input> in(JavaLevel level, Path folder) throws IOException {
        if (!Files.isDirectory(folder)) return List.of();
        List<Path> files;
        try (Stream<Path> each = Files.walk(folder)) {
            files = each.filter(path -> path.toString().endsWith(".java")).sorted().toList();
        }
        List<Input> out = new ArrayList<>();
        for (Path file : files) {
            CompilationUnit unit = SourceParser.parse(level, Files.readString(file));
            if (SourceParser.hasSyntaxErrors(unit) || unit.getPackage() == null) continue;
            String pack = unit.getPackage().getName().getFullyQualifiedName();
            for (Object each : unit.types()) {
                if (!(each instanceof TypeDeclaration group) || group.isInterface()
                        || BotAnnotation.PARAM.on(group) == null) {
                    continue;
                }
                for (MethodDeclaration method : group.getMethods()) {
                    if (!ParamsFitter.isParameter(method) || method.getReturnType2() == null) continue;
                    out.add(new Input(pack + "." + group.getName().getIdentifier(),
                            method.getName().getIdentifier(), method.getReturnType2()));
                }
            }
        }
        return out;
    }

    private static Optional<String> javaLang(String simple) {
        try {
            Class.forName("java.lang." + simple, false, CallInputs.class.getClassLoader());
            return Optional.of("java.lang." + simple);
        } catch (ClassNotFoundException | LinkageError e) {
            return Optional.empty();
        }
    }
}
