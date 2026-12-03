// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.calls;

import com.botmaker.core.calls.CalledBots.Source;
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

import javax.lang.model.SourceVersion;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * What a called bot takes from its caller (spec {@code 2026-12-03-called-bot-inputs-design.md}): each parameter it
 * marks {@code @Param.FromCaller}, matched by its type to one parameter of the caller. A call's {@code with} names the
 * caller's parameter for a type it has several of. Both read off each bot's {@code starting-params/}, never run.
 */
final class CallInputs {

    /** The folder of a bot's own groups below {@code starting-params/} (and its {@code params} package). */
    private static final String OWN = "bot";

    /** A bot's own groups' folder, as a {@code .bmk}'s entries name it. */
    private static final String BOT_GROUPS = ParamsFitter.STARTING + "/" + OWN + "/";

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
            return group() + "." + method;
        }

        /** The group's simple name. */
        String group() {
            return owner.substring(owner.lastIndexOf('.') + 1);
        }

        /** {@code pkg.Group#method}, as a call's {@code with} names it. */
        String key() {
            return owner + "#" + method;
        }

        String typeWords() {
            return TypeNodes.written(type);
        }

        /** The method declaring it, in its group's tree. */
        MethodDeclaration declaration() {
            return (MethodDeclaration) type.getParent();
        }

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

    /** How a called bot's inputs meet its caller's parameters. */
    sealed interface Match permits Matched, Refused {}

    /** Each parameter the called bot takes, to the caller's that it is handed. */
    record Matched(Map<Input, Input> theirsToMine) implements Match {}

    /** The call cannot go, and why, in words. */
    record Refused(String why) implements Match {}

    /** The parameters {@code calledBot} marks {@code @Param.FromCaller}, in its {@code starting-params/bot/}. */
    static List<Input> taken(JavaLevel level, Path calledBot) throws IOException {
        return inputs(level, texts(calledBot.resolve(ParamsFitter.STARTING).resolve(OWN)), true);
    }

    /** The same, of a called bot as found on this PC: its folder, or its {@code .bmk}. */
    static List<Input> taken(JavaLevel level, Source source) throws IOException {
        return inputs(level, List.copyOf(groupsOf(source).values()), true);
    }

    /** Every parameter of {@code caller}'s own groups, in its {@code starting-params/bot/}. */
    static List<Input> own(JavaLevel level, Path caller) throws IOException {
        return inputs(level, texts(caller.resolve(ParamsFitter.STARTING).resolve(OWN)), false);
    }

    /** Every parameter of the groups in {@code folder} and below: a bot's private {@code params/bot/}. */
    static List<Input> in(JavaLevel level, Path folder) throws IOException {
        return inputs(level, texts(folder), false);
    }

    /** {@code source}'s {@code starting-params/bot/} files by name: its folder's, or its {@code .bmk}'s entries. */
    static Map<String, String> groupsOf(Source source) throws IOException {
        Map<String, String> out = new TreeMap<>();
        switch (source) {
            case Source.Folder folder -> {
                Path dir = folder.dir().resolve(BOT_GROUPS);
                if (Files.isDirectory(dir)) {
                    try (Stream<Path> files = Files.list(dir)) {
                        for (Path file : files.filter(f -> f.toString().endsWith(".java")).sorted().toList()) {
                            out.put(file.getFileName().toString(), Files.readString(file));
                        }
                    }
                }
            }
            case Source.RunCopy copy -> readZip(copy.bmk(), out);
            case Source.Bmk bmk -> readZip(bmk.bmk(), out);
            case Source.Missing ignored -> { }
        }
        return out;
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

    /**
     * The texts of the groups in {@code root}, a bot's own folder: a plugin's parameter crosses by its followsCaller(),
     * never by type.
     */
    private static List<String> texts(Path root) throws IOException {
        if (!Files.isDirectory(root)) return List.of();
        List<Path> files;
        try (Stream<Path> each = Files.walk(root)) {
            files = each.filter(path -> path.toString().endsWith(".java")).sorted().toList();
        }
        List<String> out = new ArrayList<>();
        for (Path file : files) out.add(Files.readString(file));
        return out;
    }

    private static List<Input> inputs(JavaLevel level, List<String> texts, boolean markedOnly) {
        List<Input> out = new ArrayList<>();
        for (String text : texts) {
            CompilationUnit unit = SourceParser.parse(level, text);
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

    private static void readZip(Path bmk, Map<String, String> out) throws IOException {
        try (ZipFile zip = new ZipFile(bmk.toFile())) {
            for (ZipEntry entry : zip.stream().toList()) {
                String name = entry.getName();
                if (!name.startsWith(BOT_GROUPS) || !name.endsWith(".java")) continue;
                String file = name.substring(BOT_GROUPS.length());
                // a group's file name is its class's: anything else (a separator, "..") could leave the folder
                if (!SourceVersion.isIdentifier(file.substring(0, file.length() - ".java".length()))) continue;
                try (InputStream in = zip.getInputStream(entry)) {
                    out.put(file, new String(in.readAllBytes(), StandardCharsets.UTF_8));
                }
            }
        }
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
