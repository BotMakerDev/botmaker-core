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
         * The qualified names its type may have, likeliest first, as its file's imports and package make it whole: a
         * single-type import's, else {@code java.lang}'s when that has it, else each on-demand import's package's,
         * then the file's own package's. Type arguments stay as written.
         */
        List<String> typeNames() {
            CompilationUnit unit = (CompilationUnit) type.getRoot();
            String pkg = unit.getPackage() == null ? "" : unit.getPackage().getName().getFullyQualifiedName();
            List<String> onDemand = new ArrayList<>();
            for (Object each : unit.imports()) {
                ImportDeclaration imp = (ImportDeclaration) each;
                if (imp.isOnDemand() && !imp.isStatic()) onDemand.add(imp.getName().getFullyQualifiedName());
            }
            List<String> out = new ArrayList<>();
            out.add(TypeNodes.resolvedName(type, bare -> javaLang(bare).orElse(qualified(pkg, bare))));
            for (String each : onDemand) out.add(TypeNodes.resolvedName(type, bare -> qualified(each, bare)));
            out.add(TypeNodes.resolvedName(type, bare -> qualified(pkg, bare)));
            return out.stream().distinct().toList();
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
