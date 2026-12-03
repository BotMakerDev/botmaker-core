// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.calls;

import com.botmaker.java.edit.BotsWriter;
import com.botmaker.java.edit.TakesWriter;
import com.botmaker.java.edit.TakesWriter.Parameter;
import com.botmaker.java.grammar.ParamsFitter;
import com.botmaker.java.grammar.ValueGrammar;
import com.botmaker.java.parse.JavaLevel;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * A bot's {@code calls/Takes.java}, kept current by the host (spec {@code 2026-12-03-called-bot-takes-design.md}):
 * one setter for each parameter of its {@code starting-params/}, whatever its type. The one a caller cannot have a
 * setter for, of a type the bot declares itself, is named in the file, with why. Whether a value can be written is
 * the call's to say: one that cannot fails it.
 */
public final class TakesFile {

    /** Everything between the class names of a written type: {@code <}, {@code ,}, {@code ? extends}, {@code []}. */
    private static final Pattern BETWEEN_NAMES = Pattern.compile("[^\\w.$]+");

    private TakesFile() {}

    /**
     * Every parameter under {@code project}'s {@code starting-params/}, each settable or said why not. {@code grammar}
     * says which package an on-demand import takes a plugin's type from.
     */
    public static List<Parameter> parameters(JavaLevel level, Path project, ValueGrammar grammar) throws IOException {
        List<Parameter> out = new ArrayList<>();
        for (CallInputs.Input input : CallInputs.in(level, project.resolve(ParamsFitter.STARTING))) {
            String type = input.wholeName(name -> grammar.named(name).isPresent() || ofThisProcess(name));
            int params = input.owner().indexOf(".params.");
            String own = params < 0 ? null : input.owner().substring(0, params + 1);
            if (own != null && Stream.of(BETWEEN_NAMES.split(type)).anyMatch(name -> name.startsWith(own))) {
                out.add(Parameter.fixed(input.owner(), input.method(), type, "its type, " + type
                        + ", is this bot's own, which a caller has no name for"));
            } else {
                out.add(Parameter.settable(input.owner(), input.method(), type));
            }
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

    private static boolean ofThisProcess(String name) {
        try {
            Class.forName(name, false, TakesFile.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError e) {
            return false;
        }
    }
}
