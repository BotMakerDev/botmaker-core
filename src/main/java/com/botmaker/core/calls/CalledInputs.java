// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.calls;

import com.botmaker.bot.Coordinate;
import com.botmaker.core.plugin.PluginHost;
import com.botmaker.core.project.params.ParamIds;
import com.botmaker.java.edit.BotsWriter;
import com.botmaker.java.edit.DeclaredInputs;
import com.botmaker.java.edit.DeclaredInputs.Input;
import com.botmaker.java.grammar.ValueGrammar;
import com.botmaker.java.parse.JavaLevel;
import com.botmaker.java.grammar.SourceParser;
import org.eclipse.jdt.core.dom.CompilationUnit;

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
 * {@code 2026-12-04-params-variants-design.md}): the {@code @Param} groups of its params package, in its folder or in
 * its {@code .bmk}. Nothing is written into the called bot; a caller's {@code Bots.java} writes a builder
 * from them.
 */
public final class CalledInputs {

    private CalledInputs() {}

    /**
     * Every parameter {@code source} declares, each settable or said why not, keyed as {@code bot} owns its own marks
     * and the plugins bound now own theirs: a parameter with no key cannot be set.
     */
    public static List<Input> of(JavaLevel level, Coordinate bot, CalledBots.Source source, ValueGrammar grammar)
            throws IOException {
        List<String> texts = switch (source) {
            case CalledBots.Source.Folder folder -> inFolder(folder.dir());
            case CalledBots.Source.RunCopy copy -> inZip(copy.bmk());
            case CalledBots.Source.Bmk bmk -> inZip(bmk.bmk());
            case CalledBots.Source.Missing ignored -> List.of();
        };
        List<CompilationUnit> units = texts.stream().map(text -> SourceParser.parse(level, text)).toList();
        ParamIds.Owners owners = new ParamIds.Owners(bot, ParamIds.botMarkers(units),
                ParamIds.Owners.pluginMarkers(PluginHost.plugins()));
        Predicate<String> known = name -> grammar.named(name).isPresent() || ofThisProcess(name);
        return DeclaredInputs.read(level, texts, known, method -> ParamIds.keyOf(method, owners));
    }

    /** Every parameter of the groups in {@code project}'s own params package, {@code bot} its coordinate. */
    public static List<Input> ofFolder(JavaLevel level, Coordinate bot, Path project, ValueGrammar grammar)
            throws IOException {
        return of(level, bot, new CalledBots.Source.Folder(project), grammar);
    }

    /**
     * Each bot {@code project}'s pom links, with what its declarations let a caller set, for the builders of
     * {@code Bots.java}: only the bot's own parameters ({@code params/bot/}), never a plugin's, which the called bot
     * runs on as its top bot keeps them. Looks on this PC only, never the network; a bot not found has no setters.
     */
    public static List<BotsWriter.Pinned> linked(JavaLevel level, Path project, boolean devMode, ValueGrammar grammar) {
        List<BotsWriter.Pinned> out = new ArrayList<>();
        for (CalledBots.Link link : CalledBots.links(project)) {
            CalledBots.Source source = CalledBots.find(project, link.bot(), link.version(), devMode,
                    CalledBots.Places.ofThisPcOffline());
            // A library-bot is never called, so Bots.java writes it no builder.
            if (LinkedLibraries.isLibrary(source)) continue;
            List<DeclaredInputs.Setter> setters;
            try {
                Coordinate bot = link.bot().coordinate();
                setters = DeclaredInputs.setters(own(bot, of(level, bot, source, grammar)));
            } catch (IOException | RuntimeException e) {
                setters = List.of();
            }
            out.add(new BotsWriter.Pinned(link.bot(), link.version(), setters));
        }
        return out;
    }

    /** The inputs {@code bot} owns: a plugin's parameter is not a caller's to set. One with no key stays, said why. */
    static List<Input> own(Coordinate bot, List<Input> inputs) {
        return inputs.stream().filter(input -> input.key().map(key -> key.owner().equals(bot)).orElse(true)).toList();
    }

    private static List<String> inFolder(Path dir) throws IOException {
        Path src = dir.resolve("src").resolve("main").resolve("java");
        if (!Files.isDirectory(src)) return List.of();
        List<Path> files;
        try (Stream<Path> each = Files.walk(src)) {
            files = each.filter(path -> path.toString().endsWith(".java"))
                    .filter(path -> inParamsPackage(src.relativize(path).toString()))
                    .sorted().toList();
        }
        List<String> out = new ArrayList<>();
        for (Path file : files) out.add(Files.readString(file));
        return out;
    }

    private static List<String> inZip(Path bmk) throws IOException {
        List<String> out = new ArrayList<>();
        try (ZipFile zip = new ZipFile(bmk.toFile())) {
            String prefix = "src/main/java/";
            List<? extends ZipEntry> entries = zip.stream()
                    .filter(e -> e.getName().endsWith(".java") && e.getName().startsWith(prefix)
                            && inParamsPackage(e.getName().substring(prefix.length())))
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
