// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.calls;

import com.botmaker.java.edit.BotsWriter;
import com.botmaker.java.edit.DeclaredInputs;
import com.botmaker.java.edit.DeclaredInputs.Input;
import com.botmaker.java.grammar.ParamsFitter;
import com.botmaker.java.grammar.ValueGrammar;
import com.botmaker.java.parse.JavaLevel;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.Predicate;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * What a called bot lets a caller give, read straight off its declarations (spec
 * {@code 2026-12-04-per-run-values-design.md}): the {@code @Param} groups of its {@code starting-params/}, in its
 * folder or in its {@code .bmk}. Nothing is written into the called bot; a caller's {@code Bots.java} writes a builder
 * from them.
 */
public final class CalledInputs {

    private CalledInputs() {}

    /** Every parameter {@code source} declares, each settable or said why not. */
    public static List<Input> of(JavaLevel level, CalledBots.Source source, ValueGrammar grammar) throws IOException {
        List<String> texts = switch (source) {
            case CalledBots.Source.Folder folder -> inFolder(folder.dir());
            case CalledBots.Source.RunCopy copy -> inZip(copy.bmk());
            case CalledBots.Source.Bmk bmk -> inZip(bmk.bmk());
            case CalledBots.Source.Missing ignored -> List.of();
        };
        Predicate<String> known = name -> grammar.named(name).isPresent() || ofThisProcess(name);
        return DeclaredInputs.read(level, texts, known);
    }

    /** Every parameter of the groups under {@code project}'s own {@code starting-params/}. */
    public static List<Input> ofFolder(JavaLevel level, Path project, ValueGrammar grammar) throws IOException {
        return of(level, new CalledBots.Source.Folder(project), grammar);
    }

    /**
     * Each bot {@code project}'s pom links, with what its declarations let a caller set, for the builders of
     * {@code Bots.java}. Looks on this PC only, never the network; a bot not found has no setters.
     */
    public static List<BotsWriter.Pinned> linked(JavaLevel level, Path project, boolean devMode, ValueGrammar grammar) {
        List<BotsWriter.Pinned> out = new ArrayList<>();
        for (CalledBots.Link link : CalledBots.links(project)) {
            List<DeclaredInputs.Setter> setters;
            try {
                setters = DeclaredInputs.setters(of(level, CalledBots.find(project, link.bot(), link.version(), devMode,
                        CalledBots.Places.ofThisPcOffline()), grammar));
            } catch (IOException | RuntimeException e) {
                setters = List.of();
            }
            out.add(new BotsWriter.Pinned(link.bot(), link.version(), setters));
        }
        return out;
    }

    private static List<String> inFolder(Path dir) throws IOException {
        // A bot not yet moved keeps its declarations in starting-params/; a moved one, in its params package.
        Path root = dir.resolve(ParamsFitter.STARTING);
        Path src = dir.resolve("src").resolve("main").resolve("java");
        boolean moved = !Files.isDirectory(root);
        if (moved && !Files.isDirectory(src)) return List.of();
        List<Path> files;
        try (Stream<Path> each = Files.walk(moved ? src : root)) {
            files = each.filter(path -> path.toString().endsWith(".java"))
                    .filter(path -> !moved || inParamsPackage(src.relativize(path).toString()))
                    .sorted().toList();
        }
        List<String> out = new ArrayList<>();
        for (Path file : files) out.add(Files.readString(file));
        return out;
    }

    private static List<String> inZip(Path bmk) throws IOException {
        List<String> out = new ArrayList<>();
        try (ZipFile zip = new ZipFile(bmk.toFile())) {
            boolean moved = zip.stream().noneMatch(e -> e.getName().startsWith(ParamsFitter.STARTING + "/"));
            String prefix = "src/main/java/";
            List<? extends ZipEntry> entries = zip.stream()
                    .filter(e -> e.getName().endsWith(".java") && (moved
                            ? e.getName().startsWith(prefix) && inParamsPackage(e.getName().substring(prefix.length()))
                            : e.getName().startsWith(ParamsFitter.STARTING + "/")))
                    .sorted(Comparator.comparing(ZipEntry::getName)).toList();
            for (ZipEntry entry : entries) {
                try (InputStream in = zip.getInputStream(entry)) {
                    out.add(new String(in.readAllBytes(), StandardCharsets.UTF_8));
                }
            }
        }
        return out;
    }

    /** Whether a path under the source root, {@code com/pkg/params/bot/Farm.java}, is in a bot's params package. */
    private static boolean inParamsPackage(String relative) {
        return ("/" + relative.replace('\\', '/')).contains("/params/");
    }

    private static boolean ofThisProcess(String name) {
        try {
            Class.forName(name, false, CalledInputs.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError e) {
            return false;
        }
    }
}
