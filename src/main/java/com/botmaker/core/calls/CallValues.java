// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.calls;

import com.botmaker.bot.calls.CalledBot;
import com.botmaker.core.project.ProjectConfig;
import com.botmaker.core.run.SideRunner.CallBuild;
import com.botmaker.core.run.agent.RunPlan;
import com.botmaker.core.run.agent.run.CallAsk;
import com.botmaker.core.run.claims.Canonical;
import com.botmaker.core.run.claims.PoolSources;
import com.botmaker.core.project.managed.ManagedIds;
import com.botmaker.java.edit.LinksFile;
import com.botmaker.plugin.api.source.ManagedValue;
import com.botmaker.java.grammar.BotAnnotation;
import com.botmaker.java.grammar.JavaValue;
import com.botmaker.java.grammar.ParamsFitter;
import com.botmaker.java.grammar.SourceParser;
import com.botmaker.java.parse.JavaLevel;
import org.eclipse.jdt.core.dom.Annotation;
import org.eclipse.jdt.core.dom.CompilationUnit;
import org.eclipse.jdt.core.dom.ImportDeclaration;
import org.eclipse.jdt.core.dom.MethodDeclaration;
import org.eclipse.jdt.core.dom.ReturnStatement;
import org.eclipse.jdt.core.dom.TypeDeclaration;

import javax.lang.model.SourceVersion;
import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.MethodModel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * The values a call hands the called bot (spec {@code 2026-11-29-bot-contract-design.md} §5.5): each parameter of the
 * caller's copy of its groups, read off the caller's {@code params/<group>/<artifact>/} (else its starting copy) by the
 * grammar, never run; then each value the caller's run set, typed. Each becomes a method the called run's agent
 * rewrites to return it, as a pooled run's are.
 *
 * <p>A value the grammar cannot write one way, or a parameter the called bot no longer has, is left at the called
 * bot's own starting value, and said on standard error.
 */
final class CallValues {

    /** The package of a bot's own groups below its {@code params} package. */
    private static final String OWN = "bot";

    private CallValues() {}

    /**
     * The caller's run as a call sees it (spec {@code 2026-11-30-linked-parameters-design.md}): what it was handed
     * ({@link DealtValues}), and each plugin parameter that follows its caller, bound in both bots.
     */
    record CallerRun(List<RunPlan.Pooled> dealt, List<BoundPair> following) {

        static final CallerRun NONE = new CallerRun(List.of(), List.of());

        CallerRun {
            dealt = List.copyOf(dealt);
            following = List.copyOf(following);
        }
    }

    /** One plugin parameter that follows its caller: the caller's method {@code mine}, the called bot's {@code theirs}. */
    record BoundPair(PoolSources.Target mine, PoolSources.Target theirs) {}

    /** What {@code caller} hands {@code bot}, built as {@code build}, with {@code set} what its run set. */
    static List<RunPlan.Pooled> pooled(JavaLevel level, Path caller, CalledBot bot, CallBuild build,
                                       List<CallAsk.Value> set) throws IOException {
        return pooled(level, caller, bot, build, set, CallerRun.NONE);
    }

    /**
     * What {@code caller} hands {@code bot}: for each of its parameters a linked one's value, else the caller's copy's,
     * else its own starting value; a followed plugin parameter takes the caller's; then what the caller's run set. The
     * caller's value of a link or a followed parameter is what its run was handed, else its {@code params/}, else its
     * {@code starting-params/}.
     *
     * @throws IOException a file did not read, or a link joins two types, naming both parameters
     */
    static List<RunPlan.Pooled> pooled(JavaLevel level, Path caller, CalledBot bot, CallBuild build,
                                       List<CallAsk.Value> set, CallerRun run) throws IOException {
        Map<String, String> values = new LinkedHashMap<>(inFiles(level, caller, bot));
        linked(level, caller, bot, run.dealt(), values);
        for (CallAsk.Value value : set) {
            String key = value.group() + "#" + value.method();
            if (CallAsk.Type.fromId(value.type()) == CallAsk.Type.STARTING) values.remove(key);
            else java(value).ifPresent(java -> values.put(key, java));
        }
        String groups = build.config().parametersPackage() + "." + OWN + ".";
        List<RunPlan.Pooled> out = new ArrayList<>();
        values.forEach((key, java) -> {
            String group = key.substring(0, key.indexOf('#'));
            String method = key.substring(key.indexOf('#') + 1);
            String owner = groups + group;
            descriptor(build.classes(), owner, method).ifPresentOrElse(
                    descriptor -> out.add(new RunPlan.Pooled(owner, method, descriptor, java, "", List.of())),
                    () -> System.err.println("[BotMaker] " + bot + " has no parameter " + group + "." + method
                            + " any more: the caller's value is left out"));
        });
        if (!run.following().isEmpty()) {
            Map<String, String> mine = callerValues(level, caller, run.dealt());
            for (BoundPair pair : run.following()) {
                String value = mine.get(pair.mine().owner() + "#" + pair.mine().method());
                if (value == null) continue;
                out.removeIf(pooled -> pooled.owner().equals(pair.theirs().owner())
                        && pooled.method().equals(pair.theirs().method()));
                out.add(new RunPlan.Pooled(pair.theirs().owner(), pair.theirs().method(), pair.theirs().descriptor(),
                        value, "", List.of()));
            }
        }
        return out;
    }

    /**
     * Puts each link of {@code caller}'s {@code calls/Links.java} that names {@code bot}'s copy into {@code values},
     * keyed {@code Group#method}, the caller's value of its own parameter. A line naming a parameter either bot no longer
     * has is said and skipped; one whose value does not read leaves the called bot's starting value, said.
     */
    private static void linked(JavaLevel level, Path caller, CalledBot bot, List<RunPlan.Pooled> dealt,
                               Map<String, String> values) throws IOException {
        List<LinksFile.Entry> entries = ParamLinks.read(caller);
        if (entries.isEmpty()) return;
        ProjectConfig config = ProjectConfig.forDirectory(caller);
        String copy = config.parametersPackage() + "."
                + ChainParams.folderOf(bot).toString().replace('\\', '/').replace('/', '.');
        Map<LinksFile.Ref, ParamLinks.Parameter> known = ParamLinks.parameters(caller,
                CallValues.class.getClassLoader());
        Map<String, String> mine = null;
        for (LinksFile.Entry entry : entries) {
            for (LinksFile.Ref theirs : entry.theirs()) {
                int dot = theirs.owner().lastIndexOf('.');
                if (dot < 0 || !theirs.owner().substring(0, dot).equals(copy)) continue;
                String key = theirs.owner().substring(dot + 1) + "#" + theirs.method();
                String line = name(entry.mine()) + " → " + name(theirs);
                ParamLinks.Parameter from = known.get(entry.mine());
                ParamLinks.Parameter to = known.get(theirs);
                if (from == null || to == null) {
                    System.err.println("[BotMaker] the link " + line + " names a parameter that is gone: skipped");
                    continue;
                }
                if (!from.type().equals(to.type())) {
                    throw new IOException(name(entry.mine()) + " is a " + from.type() + " but " + bot.artifactId()
                            + "'s " + name(theirs) + " is a " + to.type() + ": unlink them or change one");
                }
                if (mine == null) mine = callerValues(level, caller, dealt);
                String value = mine.get(entry.mine().owner() + "#" + entry.mine().method());
                if (value == null) {
                    System.err.println("[BotMaker] the link " + line + ": the caller's value does not read, so "
                            + bot.artifactId() + " runs at its starting value");
                    values.remove(key);
                } else {
                    values.put(key, value);
                }
            }
        }
    }

    /**
     * The caller's own value of each of its parameters, {@code pkg.Group#method}: its {@code starting-params/}, its
     * {@code params/} over it, then what its run was {@code dealt}.
     */
    static Map<String, String> callerValues(JavaLevel level, Path caller, List<RunPlan.Pooled> dealt)
            throws IOException {
        ProjectConfig config = ProjectConfig.forDirectory(caller);
        Map<String, String> out = new LinkedHashMap<>();
        for (Path root : List.of(caller.resolve(ParamsFitter.STARTING), config.parametersPackageDir())) {
            if (!Files.isDirectory(root)) continue;
            List<Path> files;
            try (Stream<Path> each = Files.walk(root)) {
                files = each.filter(path -> path.toString().endsWith(".java")).sorted().toList();
            }
            for (Path file : files) read(level, Files.readString(file), out, true, "the call");
        }
        for (RunPlan.Pooled value : dealt) out.put(value.owner() + "#" + value.method(), value.value());
        return out;
    }

    /**
     * Each plugin parameter of {@code followed} that both the caller and the called bot bind, by its id: the caller's
     * method and the called bot's, found in {@code classes}. A parameter one of them lacks follows nothing.
     */
    static List<BoundPair> following(JavaLevel level, Path caller, Path called, Path classes,
                                     Collection<ManagedValue<?>> followed) throws IOException {
        if (followed.isEmpty()) return List.of();
        Map<String, LinksFile.Ref> mine = marked(level, caller, followed);
        Map<String, LinksFile.Ref> theirs = marked(level, called, followed);
        List<BoundPair> out = new ArrayList<>();
        mine.forEach((id, ref) -> {
            LinksFile.Ref other = theirs.get(id);
            if (other == null) return;
            descriptor(classes, other.owner(), other.method()).ifPresent(descriptor -> out.add(new BoundPair(
                    new PoolSources.Target(ref.owner(), ref.method(), descriptor, ""),
                    new PoolSources.Target(other.owner(), other.method(), descriptor, ""))));
        });
        return out;
    }

    /** By id, the method of {@code project}'s groups that carries the mark of one of {@code known}. */
    private static Map<String, LinksFile.Ref> marked(JavaLevel level, Path project,
                                                     Collection<ManagedValue<?>> known) throws IOException {
        ProjectConfig config = ProjectConfig.forDirectory(project);
        Map<String, LinksFile.Ref> out = new LinkedHashMap<>();
        for (Path root : List.of(project.resolve(ParamsFitter.STARTING), config.parametersPackageDir())) {
            if (!Files.isDirectory(root)) continue;
            List<Path> files;
            try (Stream<Path> each = Files.walk(root)) {
                files = each.filter(path -> path.toString().endsWith(".java")).sorted().toList();
            }
            for (Path file : files) {
                CompilationUnit unit = SourceParser.parse(level, Files.readString(file));
                if (SourceParser.hasSyntaxErrors(unit) || unit.getPackage() == null) continue;
                String pack = unit.getPackage().getName().getFullyQualifiedName();
                for (Object each : unit.types()) {
                    if (!(each instanceof TypeDeclaration group) || BotAnnotation.PARAM.on(group) == null) continue;
                    for (MethodDeclaration method : group.getMethods()) {
                        Annotation mark = ManagedIds.on(method, known);
                        if (mark == null) continue;
                        out.putIfAbsent(ManagedIds.idOf(mark, known), new LinksFile.Ref(
                                pack + "." + group.getName().getIdentifier(), method.getName().getIdentifier()));
                    }
                }
            }
        }
        return out;
    }

    private static String name(LinksFile.Ref ref) {
        return ref.group() + "." + ref.method();
    }

    /** Each parameter of the caller's copy, {@code Group#method} to its value written one way. */
    static Map<String, String> inFiles(JavaLevel level, Path caller, CalledBot bot) throws IOException {
        ProjectConfig config = ProjectConfig.forDirectory(caller);
        Path folder = ChainParams.folderOf(bot);
        Path mine = config.parametersPackageDir().resolve(folder);
        Path starting = caller.resolve(ParamsFitter.STARTING).resolve(folder);
        Map<String, Path> files = new LinkedHashMap<>();
        for (Path file : javaFiles(starting)) files.put(file.getFileName().toString(), file);
        for (Path file : javaFiles(mine)) files.put(file.getFileName().toString(), file);
        Map<String, String> out = new LinkedHashMap<>();
        for (Path file : files.values()) read(level, Files.readString(file), out, false, bot.toString());
        return out;
    }

    /**
     * The runner's values of a bot run while it is not open (plan {@code 2026-11-29-run-page-and-open-bots.md} phase
     * 3): each parameter of its {@code params/}, every group below it, as a method the agent rewrites in {@code build}.
     * A parameter the build no longer has keeps its starting value; with no {@code params/} (never opened) all do.
     */
    static List<RunPlan.Pooled> own(JavaLevel level, CallBuild build) throws IOException {
        Path params = build.config().parametersPackageDir();
        Map<String, String> values = new LinkedHashMap<>();
        if (Files.isDirectory(params)) {
            List<Path> files;
            try (Stream<Path> each = Files.walk(params)) {
                files = each.filter(path -> path.toString().endsWith(".java")).sorted().toList();
            }
            String bot = build.config().projectPath().getFileName().toString();
            for (Path file : files) read(level, Files.readString(file), values, true, bot);
        }
        List<RunPlan.Pooled> out = new ArrayList<>();
        values.forEach((key, java) -> {
            String owner = key.substring(0, key.indexOf('#'));
            String method = key.substring(key.indexOf('#') + 1);
            descriptor(build.classes(), owner, method).ifPresent(
                    descriptor -> out.add(new RunPlan.Pooled(owner, method, descriptor, java, "", List.of())));
        });
        return out;
    }

    /**
     * Each parameter of {@code source}'s {@code @Param} groups into {@code out}, keyed {@code Group#method}, or
     * {@code pkg.Group#method} when {@code qualified}; {@code to} names the bot a value that cannot go is said for.
     */
    private static void read(JavaLevel level, String source, Map<String, String> out, boolean qualified, String to) {
        CompilationUnit unit = SourceParser.parse(level, source);
        if (SourceParser.hasSyntaxErrors(unit)) return;
        List<String> imports = new ArrayList<>();
        for (Object each : unit.imports()) {
            ImportDeclaration imp = (ImportDeclaration) each;
            if (!imp.isStatic() && !imp.isOnDemand()) imports.add(imp.getName().getFullyQualifiedName());
        }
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
                String name = group.getName().getIdentifier() + "." + method.getName().getIdentifier();
                String owner = qualified && unit.getPackage() != null
                        ? unit.getPackage().getName().getFullyQualifiedName() + "." + group.getName().getIdentifier()
                        : group.getName().getIdentifier();
                try {
                    out.put(owner + "#" + method.getName().getIdentifier(),
                            Canonical.of(new JavaValue(returned.getExpression(), imports, "")));
                } catch (Canonical.Unwritten e) {
                    System.err.println("[BotMaker] " + name + " goes to " + to + " at its own starting value: "
                            + e.getMessage());
                }
            }
        }
    }

    /** {@code value} written as the agent builds it; empty for a type this build does not know. */
    static Optional<String> java(CallAsk.Value value) {
        String words = value.value();
        return Optional.ofNullable(switch (CallAsk.Type.fromId(value.type())) {
            case STRING -> Canonical.string(words);
            case CHAR -> words.length() == 1 ? Canonical.character(words.charAt(0)) : null;
            case BOOLEAN -> Boolean.toString(Boolean.parseBoolean(words));
            case INT -> number(words, "");
            case LONG -> number(words, "L");
            case DOUBLE -> number(words, "D");
            case FLOAT -> number(words, "F");
            case DURATION -> "java.time.Duration.parse(" + Canonical.string(words) + ")";
            case ENUM -> enumConstant(words);
            case SECRET -> "com.botmaker.bot.secrets.Secret.of(" + Canonical.string(words) + ")";
            case STARTING, UNKNOWN -> null;
        });
    }

    private static String number(String words, String suffix) {
        try {
            switch (suffix) {
                case "" -> Integer.parseInt(words);
                case "L" -> Long.parseLong(words);
                default -> {
                    double parsed = Double.parseDouble(words);
                    if (!Double.isFinite(parsed)) return null;
                }
            }
        } catch (NumberFormatException e) {
            return null;
        }
        boolean negative = words.startsWith("-");
        String digits = (negative ? words.substring(1) : words) + suffix;
        return negative ? "-" + digits : digits;
    }

    /** {@code java.time.DayOfWeek#MONDAY} as {@code java.time.DayOfWeek.MONDAY}; a nested class's {@code $} a dot. */
    private static String enumConstant(String words) {
        int hash = words.indexOf('#');
        if (hash <= 0 || hash == words.length() - 1) return null;
        String type = words.substring(0, hash);
        String constant = words.substring(hash + 1);
        if (!type.startsWith("java.") && !type.startsWith("com.botmaker.bot.")) return null;
        for (String part : (type.replace('$', '.') + "." + constant).split("\\.")) {
            if (!SourceVersion.isIdentifier(part)) return null;
        }
        return type.replace('$', '.') + "." + constant;
    }

    /** The descriptor of {@code owner}'s method {@code name}, taking nothing, in the compiled {@code classes}. */
    static Optional<String> descriptor(Path classes, String owner, String name) {
        Path file = classes.resolve(owner.replace('.', '/') + ".class");
        if (!Files.isRegularFile(file)) return Optional.empty();
        try {
            ClassModel model = ClassFile.of().parse(Files.readAllBytes(file));
            for (MethodModel method : model.methods()) {
                if (method.methodName().equalsString(name)
                        && method.methodTypeSymbol().parameterCount() == 0) {
                    return Optional.of(method.methodTypeSymbol().descriptorString());
                }
            }
        } catch (IOException | IllegalArgumentException e) {
            return Optional.empty();
        }
        return Optional.empty();
    }

    private static List<Path> javaFiles(Path dir) throws IOException {
        if (!Files.isDirectory(dir)) return List.of();
        try (Stream<Path> each = Files.list(dir)) {
            return each.filter(path -> path.toString().endsWith(".java")).sorted().toList();
        }
    }
}
