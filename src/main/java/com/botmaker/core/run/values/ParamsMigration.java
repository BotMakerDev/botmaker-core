// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run.values;

import com.botmaker.bot.params.ParamKey;
import com.botmaker.bot.params.RunValues;
import com.botmaker.core.project.ProjectConfig;
import com.botmaker.core.run.claims.Canonical;
import com.botmaker.java.grammar.BotAnnotation;
import com.botmaker.java.grammar.JavaValue;
import com.botmaker.java.grammar.ParamsFitter;
import com.botmaker.java.grammar.SourceParser;
import com.botmaker.java.parse.JavaLevel;
import org.eclipse.jdt.core.dom.CompilationUnit;
import org.eclipse.jdt.core.dom.ImportDeclaration;
import org.eclipse.jdt.core.dom.MethodDeclaration;
import org.eclipse.jdt.core.dom.ReturnStatement;
import org.eclipse.jdt.core.dom.TypeDeclaration;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * The one-time move of a bot from two copies of every value ({@code params/}, private, and {@code starting-params/},
 * committed) to a declaration and data (spec {@code 2026-12-04-per-run-values-design.md}, phase 6): the declaration of
 * each group is the starting copy, in the {@code params/} package of the source, committed with its default; a value
 * the user changed is a line of {@link StoredValues}, private and uncommitted. Nothing is deleted: both folders are
 * copied under {@code .botmaker/old-params/} first, so the move can be undone by hand.
 *
 * <p>A changed value that {@link Canonical} cannot write (a constant, a call) is not folded: its group keeps the
 * user's file as its declaration, so the value stays in the source, and the result says so.
 */
public final class ParamsMigration {

    /** The folder, under {@code .botmaker}, the old copies are kept in. */
    public static final String BACKUP = "old-params";

    private ParamsMigration() {}

    /**
     * What a migration did.
     *
     * @param groups    the groups whose declaration was written, by their path under the params package
     * @param folded    how many values went into the stored file
     * @param unwritten each changed value left in its group's source, {@code pkg.Group#method}
     */
    public record Result(List<String> groups, int folded, List<String> unwritten) {

        static final Result NOTHING = new Result(List.of(), 0, List.of());

        public Result {
            groups = List.copyOf(groups);
            unwritten = List.copyOf(unwritten);
        }

        /** Whether the bot was already moved, or had nothing to move. */
        public boolean none() {
            return groups.isEmpty();
        }
    }

    /** Whether {@code bot} still holds the old two-copy layout: a {@code starting-params/} folder. */
    public static boolean pending(Path bot) {
        return Files.isDirectory(bot.resolve(ParamsFitter.STARTING));
    }

    /**
     * Moves {@code config}'s bot, once: nothing when it has no {@code starting-params/}. Idempotent, because that
     * folder is what it removes.
     *
     * @throws IOException a file did not read or write; the bot's sources are then as they were, but for copies in the
     *                     backup folder
     */
    public static Result run(JavaLevel level, ProjectConfig config) throws IOException {
        Path bot = config.projectPath();
        Path starting = bot.resolve(ParamsFitter.STARTING);
        Path params = config.parametersPackageDir();
        if (!Files.isDirectory(starting)) {
            return Result.NOTHING;
        }
        Path backup = bot.resolve(".botmaker").resolve(BACKUP).resolve(String.valueOf(System.currentTimeMillis()));
        copy(starting, backup.resolve(ParamsFitter.STARTING));
        if (Files.isDirectory(params)) {
            copy(params, backup.resolve("params"));
        }

        Map<ParamKey, RunValues.Entry> folded = new LinkedHashMap<>();
        List<String> groups = new ArrayList<>();
        List<String> unwritten = new ArrayList<>();
        long now = System.currentTimeMillis();
        Map<Path, String> declarations = new LinkedHashMap<>();
        for (Path file : javaFiles(starting)) {
            Path relative = starting.relativize(file);
            Path mine = params.resolve(relative.toString());
            String startingText = Files.readString(file, StandardCharsets.UTF_8);
            String declaration = startingText;
            if (Files.isRegularFile(mine)) {
                String mineText = Files.readString(mine, StandardCharsets.UTF_8);
                Map<String, String> was = values(level, startingText);
                Map<String, String> is = values(level, mineText);
                Map<ParamKey, String> java = new LinkedHashMap<>();
                boolean keepsFile = false;
                for (Map.Entry<String, String> value : is.entrySet()) {
                    String key = value.getKey();
                    if (value.getValue() == null) {
                        if (!was.containsKey(key) || was.get(key) != null) {
                            unwritten.add(key);
                            keepsFile = true;
                        }
                        continue;
                    }
                    if (!value.getValue().equals(was.get(key))) {
                        java.put(ParamKey.parse(key), value.getValue());
                    }
                }
                if (keepsFile) {
                    declaration = mineText;
                } else {
                    java.forEach((key, text) -> folded.put(key, new RunValues.Entry(text, now)));
                }
            }
            declarations.put(mine, declaration);
            groups.add(relative.toString().replace(java.io.File.separatorChar, '/'));
        }
        // A file of params/ with no starting copy stays as the user has it: it is its own declaration.
        for (Map.Entry<Path, String> declaration : declarations.entrySet()) {
            Files.createDirectories(declaration.getKey().getParent());
            Files.writeString(declaration.getKey(), declaration.getValue(), StandardCharsets.UTF_8);
        }
        if (!folded.isEmpty()) {
            RunValues kept = StoredValues.read(bot);
            StoredValues.write(bot, RunValues.of(Map.of(RunValues.BOT, folded)).over(kept));
        }
        deleteTree(starting);
        stopExcludingParams(bot);
        return new Result(groups, folded.size(), unwritten);
    }

    /**
     * Each parameter of {@code source}'s {@code @Param} groups, {@code pkg.Group#method}, as {@link Canonical} writes
     * its value; null for one it cannot write.
     */
    private static Map<String, String> values(JavaLevel level, String source) {
        Map<String, String> out = new LinkedHashMap<>();
        CompilationUnit unit = SourceParser.parse(level, source);
        if (SourceParser.hasSyntaxErrors(unit)) {
            return out;
        }
        List<String> imports = new ArrayList<>();
        for (Object each : unit.imports()) {
            ImportDeclaration imp = (ImportDeclaration) each;
            if (!imp.isStatic() && !imp.isOnDemand()) {
                imports.add(imp.getName().getFullyQualifiedName());
            }
        }
        String pkg = unit.getPackage() == null ? "" : unit.getPackage().getName().getFullyQualifiedName() + ".";
        for (Object each : unit.types()) {
            if (!(each instanceof TypeDeclaration group) || group.isInterface()
                    || BotAnnotation.PARAM.on(group) == null) {
                continue;
            }
            for (MethodDeclaration method : group.getMethods()) {
                if (!ParamsFitter.isParameter(method) || method.getBody() == null
                        || method.getBody().statements().size() != 1
                        || !(method.getBody().statements().getFirst() instanceof ReturnStatement returned)
                        || returned.getExpression() == null) {
                    continue;
                }
                String key = pkg + group.getName().getIdentifier() + "#" + method.getName().getIdentifier();
                try {
                    out.put(key, Canonical.of(new JavaValue(returned.getExpression(), imports, "")));
                } catch (Canonical.Unwritten unwritable) {
                    out.put(key, null);
                }
            }
        }
        return out;
    }

    private static List<Path> javaFiles(Path root) throws IOException {
        if (!Files.isDirectory(root)) {
            return List.of();
        }
        try (Stream<Path> each = Files.walk(root)) {
            return each.filter(path -> path.toString().endsWith(".java")).sorted().toList();
        }
    }

    private static void copy(Path from, Path to) throws IOException {
        for (Path file : javaFiles(from)) {
            Path target = to.resolve(from.relativize(file).toString());
            Files.createDirectories(target.getParent());
            Files.copy(file, target);
        }
    }

    private static void deleteTree(Path root) throws IOException {
        try (Stream<Path> each = Files.walk(root)) {
            for (Path path : each.sorted(java.util.Comparator.reverseOrder()).toList()) {
                Files.delete(path);
            }
        }
    }

    /** Drops {@code /src/main/java/**&#47;params/} from the bot's own git exclude: the declarations are committed now. */
    private static void stopExcludingParams(Path bot) throws IOException {
        Path exclude = bot.resolve(".git").resolve("info").resolve("exclude");
        if (!Files.isRegularFile(exclude)) {
            return;
        }
        List<String> kept = Files.readAllLines(exclude, StandardCharsets.UTF_8).stream()
                .filter(line -> !line.trim().equals("/src/main/java/**/params/")).toList();
        Files.write(exclude, kept, StandardCharsets.UTF_8);
    }
}
