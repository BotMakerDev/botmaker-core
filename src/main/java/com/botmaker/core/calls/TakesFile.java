// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.calls;

import com.botmaker.java.edit.BotsWriter;
import com.botmaker.java.edit.TakesWriter;
import com.botmaker.java.edit.TakesWriter.Parameter;
import com.botmaker.java.grammar.ParamsFitter;
import com.botmaker.java.parse.JavaLevel;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * A bot's {@code calls/Takes.java}, kept current by the host (spec {@code 2026-12-03-called-bot-takes-design.md}):
 * one setter for each parameter of its {@code starting-params/} whose type a call can carry. The parameters it
 * leaves out are named in the file, with why.
 */
public final class TakesFile {

    /** What crosses a call besides the primitives below and the enums ({@code CallAsk.Type}). */
    private static final Set<String> CROSSING = Set.of("java.lang.String", "java.time.Duration",
            "com.botmaker.bot.secrets.Secret");

    private static final Set<String> PRIMITIVES = Set.of("boolean", "char", "int", "long", "double", "float");

    private TakesFile() {}

    /** Every parameter under {@code project}'s {@code starting-params/}, each settable or said why not. */
    public static List<Parameter> parameters(JavaLevel level, Path project) throws IOException {
        List<Parameter> out = new ArrayList<>();
        for (CallInputs.Input input : CallInputs.in(level, project.resolve(ParamsFitter.STARTING))) {
            String type = input.typeNames().getFirst();
            if (crosses(type)) out.add(Parameter.settable(input.owner(), input.method(), type));
            else out.add(Parameter.fixed(input.owner(), input.method(), type, "its type, " + type
                    + ", does not cross a call"));
        }
        return out;
    }

    /** The file's text, or a write of it when it differs. Returns whether the file changed. */
    public static boolean write(JavaLevel level, String basePackage, Path file, List<Parameter> parameters)
            throws IOException {
        if (parameters.isEmpty() && !Files.exists(file)) return false;
        String source = TakesWriter.source(level, basePackage, parameters);
        if (Files.isRegularFile(file) && Files.readString(file).equals(source)) return false;
        Files.createDirectories(file.getParent());
        Files.writeString(file, source);
        return true;
    }

    /**
     * Each bot {@code project}'s pom links, with what its {@code Takes.java} lets a caller set, for the builders of
     * {@code Bots.java}. Looks on this PC only, never the network; a bot not found, or with no Takes, has no setters.
     */
    public static List<BotsWriter.Pinned> linked(JavaLevel level, Path project, boolean devMode) {
        List<BotsWriter.Pinned> out = new ArrayList<>();
        for (CalledBots.Link link : CalledBots.links(project)) {
            List<TakesWriter.Setter> setters;
            try {
                setters = TakesRead.of(level, CalledBots.find(project, link.bot(), link.version(), devMode,
                        CalledBots.Places.ofThisPcOffline()));
            } catch (IOException | RuntimeException e) {
                setters = List.of();
            }
            out.add(new BotsWriter.Pinned(link.bot(), link.version(), setters));
        }
        return out;
    }

    static boolean crosses(String type) {
        if (PRIMITIVES.contains(type) || CROSSING.contains(type)) return true;
        if (!type.startsWith("java.") && !type.startsWith("com.botmaker.bot.")) return false;
        try {
            return Class.forName(type, false, TakesFile.class.getClassLoader()).isEnum();
        } catch (ClassNotFoundException | LinkageError e) {
            return false;
        }
    }
}
