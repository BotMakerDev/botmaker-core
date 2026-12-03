// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.calls;

import com.botmaker.java.grammar.BotAnnotation;
import com.botmaker.java.grammar.ParamsFitter;
import com.botmaker.java.grammar.SourceParser;
import com.botmaker.java.grammar.TypeNodes;
import com.botmaker.java.parse.JavaLevel;
import org.eclipse.jdt.core.dom.CompilationUnit;
import org.eclipse.jdt.core.dom.MethodDeclaration;
import org.eclipse.jdt.core.dom.Type;
import org.eclipse.jdt.core.dom.TypeDeclaration;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * What a called bot takes from its caller (spec {@code 2026-12-03-called-bot-inputs-design.md}): each parameter it
 * marks {@code @Param.FromCaller}, matched by its type to one parameter of the caller. A call's {@code with} names the
 * caller's parameter for a type it has several of. Both read off each bot's {@code starting-params/}, never run.
 */
final class CallInputs {

    /** The folder of a bot's own groups below {@code starting-params/} (and its {@code params} package). */
    private static final String OWN = "bot";

    private CallInputs() {}

    /**
     * One parameter of a bot.
     *
     * @param owner  its group, {@code pkg.Group}
     * @param method its method's name
     * @param type   its method's return type as written, compared only by {@link TypeNodes#same}
     */
    record Input(String owner, String method, Type type) {

        /** {@code Group.method}, as words name it. */
        String words() {
            return owner.substring(owner.lastIndexOf('.') + 1) + "." + method;
        }

        /** {@code pkg.Group#method}, as a call's {@code with} names it. */
        String key() {
            return owner + "#" + method;
        }

        String typeWords() {
            return TypeNodes.written(type);
        }
    }

    /** How a called bot's inputs meet its caller's parameters. */
    sealed interface Match permits Matched, Refused {}

    /** Each parameter the called bot takes, to the caller's that it is handed. */
    record Matched(Map<Input, Input> theirsToMine) implements Match {}

    /** The call cannot go, and why, in words. */
    record Refused(String why) implements Match {}

    /** The parameters {@code calledBot} marks {@code @Param.FromCaller}, in its {@code starting-params/bot/}. */
    static List<Input> taken(JavaLevel level, Path calledBot) throws IOException {
        return inputs(level, calledBot, true);
    }

    /** Every parameter of {@code caller}'s own groups, in its {@code starting-params/bot/}. */
    static List<Input> own(JavaLevel level, Path caller) throws IOException {
        return inputs(level, caller, false);
    }

    /**
     * Matches each of {@code theirs} to the one of {@code mine} of its type: the one {@code with} names when it names
     * one of that type, else the only one. Several and none named, none of that type, or a {@code with} that names a
     * parameter the caller lacks or of a type the called bot takes none of, refuse the call.
     */
    static Match match(List<Input> theirs, List<Input> mine, List<String> with) {
        List<Input> named = new ArrayList<>();
        for (String key : with) {
            Optional<Input> found = mine.stream().filter(input -> input.key().equals(key)).findFirst();
            if (found.isEmpty()) return new Refused("the call names " + spoken(key) + ", which this bot has no more");
            Input input = found.get();
            if (theirs.stream().noneMatch(taken -> TypeNodes.same(taken.type(), input.type()))) {
                return new Refused("the call names " + input.words() + ", a " + input.typeWords()
                        + ", but the called bot takes no " + input.typeWords() + " from its caller");
            }
            Optional<Input> twin = named.stream().filter(other -> TypeNodes.same(other.type(), input.type()))
                    .findFirst();
            if (twin.isPresent()) {
                return new Refused("the call names " + twin.get().words() + " and " + input.words() + ", both a "
                        + input.typeWords() + ": name one");
            }
            named.add(input);
        }
        Map<Input, Input> out = new LinkedHashMap<>();
        for (Input taken : theirs) {
            List<Input> ofType = mine.stream().filter(input -> TypeNodes.same(taken.type(), input.type())).toList();
            Optional<Input> chosen = named.stream().filter(ofType::contains).findFirst();
            if (chosen.isPresent()) {
                out.put(taken, chosen.get());
            } else if (ofType.size() == 1) {
                out.put(taken, ofType.getFirst());
            } else if (ofType.isEmpty()) {
                return new Refused("the called bot's " + taken.words() + " takes a " + taken.typeWords()
                        + " from its caller, and this bot has none: add a parameter of that type");
            } else {
                return new Refused("the called bot's " + taken.words() + " takes a " + taken.typeWords()
                        + ", and this bot has several: " + ofType.stream().map(Input::words)
                        .collect(Collectors.joining(", ")) + "; name one with .with(…)");
            }
        }
        return new Matched(out);
    }

    private static String spoken(String key) {
        int hash = key.indexOf('#');
        String owner = hash < 0 ? key : key.substring(0, hash);
        return owner.substring(owner.lastIndexOf('.') + 1) + (hash < 0 ? "" : "." + key.substring(hash + 1));
    }

    private static List<Input> inputs(JavaLevel level, Path project, boolean markedOnly) throws IOException {
        // The bot's own groups only: a plugin's parameter crosses by its followsCaller(), never by its type.
        Path root = project.resolve(ParamsFitter.STARTING).resolve(OWN);
        if (!Files.isDirectory(root)) return List.of();
        List<Path> files;
        try (Stream<Path> each = Files.walk(root)) {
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
                    if (markedOnly && BotAnnotation.PARAM_FROM_CALLER.on(method) == null) continue;
                    out.add(new Input(pack + "." + group.getName().getIdentifier(),
                            method.getName().getIdentifier(), method.getReturnType2()));
                }
            }
        }
        return out;
    }
}
