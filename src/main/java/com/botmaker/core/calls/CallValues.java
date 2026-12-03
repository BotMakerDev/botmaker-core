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
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * The values a call hands the called bot (spec {@code 2026-11-29-bot-contract-design.md} §5.5, spec
 * {@code 2026-12-03-called-bot-inputs-design.md}): to each parameter it marks {@code @Param.FromCaller}, the caller's
 * value of its parameter of that type, read off the caller's files by the grammar, never run, or set by its run, typed.
 * Each becomes a method the called run's agent rewrites to return it, as a pooled run's are.
 *
 * <p>A value the grammar cannot write one way, or a parameter the called bot no longer has, is left at the called
 * bot's own starting value, and said on standard error.
 */
final class CallValues {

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

    /** A parameter's method: its group, {@code pkg.Group}, and its name. */
    private record Ref(String owner, String method) {}

    /** The call cannot go: the called bot's inputs do not meet the caller's parameters ({@link CallInputs.Refused}). */
    static final class Refusal extends IOException {
        Refusal(String why) {
            super(why);
        }
    }

    /**
     * What {@code caller} hands {@code bot}, whose folder is {@code called} and build {@code build} (spec
     * {@code 2026-12-03-called-bot-inputs-design.md}): to each parameter it marks {@code @Param.FromCaller}, the
     * caller's parameter of its type ({@link CallInputs#match}, the {@code ask}'s {@code with} choosing among several);
     * a followed plugin parameter takes the caller's too. The caller's value is what its run set ({@code ask}'s values),
     * else what it was handed, else its {@code params/}, else its {@code starting-params/}. Everything else of the called
     * bot stays at its own starting value, as its build holds it.
     *
     * @throws Refusal     the inputs do not meet: none, or several and none named, of a type it takes
     * @throws IOException a file did not read
     */
    static List<RunPlan.Pooled> pooled(JavaLevel level, Path caller, Path called, CalledBot bot, CallBuild build,
                                       CallAsk ask, CallerRun run) throws IOException {
        List<RunPlan.Pooled> out = new ArrayList<>();
        List<CallInputs.Input> theirs = CallInputs.taken(level, called);
        Map<String, String> mine = null;
        if (!theirs.isEmpty() || !ask.with().isEmpty()) {            CallInputs.Match match = CallInputs.match(theirs, CallInputs.own(level, caller), ask.with());
            if (match instanceof CallInputs.Refused(String why)) throw new Refusal(why);
            mine = handed(level, caller, ask.values(), run.dealt());
            for (Map.Entry<CallInputs.Input, CallInputs.Input> pair
                    : ((CallInputs.Matched) match).theirsToMine().entrySet()) {
                CallInputs.Input to = pair.getKey();
                String value = mine.get(pair.getValue().key());
                if (value == null) {
                    System.err.println("[BotMaker] " + pair.getValue().words() + " does not read, so "
                            + bot.artifactId() + "'s " + to.words() + " runs at its own starting value");
                    continue;
                }
                descriptor(build.classes(), to.owner(), to.method()).ifPresentOrElse(
                        descriptor -> out.add(new RunPlan.Pooled(to.owner(), to.method(), descriptor, value, "",
                                List.of())),
                        () -> System.err.println("[BotMaker] " + bot + " has no parameter " + to.words()
                                + " in its build: the caller's value is left out"));
            }
        }
        if (!run.following().isEmpty()) {
            if (mine == null) mine = handed(level, caller, ask.values(), run.dealt());
            for (BoundPair pair : run.following()) {
                String value = mine.get(pair.mine().owner() + "#" + pair.mine().method());
                if (value == null) continue;
                out.removeIf(pooled -> pooled.owner().equals(pair.theirs().owner())
                        && pooled.method().equals(pair.theirs().method()));
                out.add(new RunPlan.Pooled(pair.theirs().owner(), pair.theirs().method(), pair.theirs().descriptor(),
                        value, "", List.of()));
            }
        }
        for (CallAsk.Value set : ask.sets()) setOne(bot, build, set, out);
        return out;
    }

    /**
     * One value the call {@code set} for a parameter of the called bot, which wins over any other value for it.
     * Fails closed (2026-12-03): no such parameter in the build, a type it does not take or a value that cannot be
     * written is a {@link Refusal}, never the parameter's starting value.
     */
    private static void setOne(CalledBot bot, CallBuild build, CallAsk.Value set, List<RunPlan.Pooled> out)
            throws Refusal {
        String key = set.group() + "#" + set.method();
        String descriptor = descriptor(build.classes(), set.group(), set.method()).orElseThrow(
                () -> new Refusal(bot.artifactId() + " has no parameter " + key));
        CallAsk.Type type = CallAsk.Type.fromId(set.type());
        String expected = descriptorOf(type, set.value());
        if (expected == null || !descriptor.equals(expected)) {
            throw new Refusal(key + " of " + bot.artifactId() + " is " + descriptor + ", not a " + set.type());
        }
        String java = java(set).orElseThrow(() -> new Refusal(key + " is set to a value that cannot be written: "
                + set.value()));
        out.removeIf(pooled -> pooled.owner().equals(set.group()) && pooled.method().equals(set.method()));
        out.add(new RunPlan.Pooled(set.group(), set.method(), descriptor, java, "", List.of()));
    }

    /** The descriptor of a no-argument method returning a value of {@code type}; null for a type that has none. */
    private static String descriptorOf(CallAsk.Type type, String words) {
        return switch (type) {
            case STRING -> "()Ljava/lang/String;";
            case BOOLEAN -> "()Z";
            case CHAR -> "()C";
            case INT -> "()I";
            case LONG -> "()J";
            case DOUBLE -> "()D";
            case FLOAT -> "()F";
            case DURATION -> "()Ljava/time/Duration;";
            case SECRET -> "()Lcom/botmaker/bot/secrets/Secret;";
            case ENUM -> {
                int hash = words.indexOf('#');
                yield hash <= 0 ? null : "()L" + words.substring(0, hash).replace('.', '/') + ";";
            }
            case STARTING, UNKNOWN -> null;
        };
    }

    /**
     * The caller's value of each of its parameters as its run stands, {@code pkg.Group#method}: {@link #callerValues},
     * then what its run {@code set}; one it forgot is back at its {@code starting-params/} value.
     */
    static Map<String, String> handed(JavaLevel level, Path caller, List<CallAsk.Value> set,
                                      List<RunPlan.Pooled> dealt) throws IOException {
        Map<String, String> out = callerValues(level, caller, dealt);
        Map<String, String> starting = null;
        for (CallAsk.Value value : set) {
            String key = value.group() + "#" + value.method();
            if (CallAsk.Type.fromId(value.type()) == CallAsk.Type.STARTING) {
                if (starting == null) starting = values(level, List.of(caller.resolve(ParamsFitter.STARTING)));
                String back = starting.get(key);
                if (back == null) out.remove(key);
                else out.put(key, back);
            } else {
                java(value).ifPresentOrElse(java -> out.put(key, java), () -> System.err.println("[BotMaker] "
                        + value.method() + " as the caller's run set it does not cross a call: its file value goes"));
            }
        }
        return out;
    }

    /**
     * The caller's own value of each of its parameters, {@code pkg.Group#method}: its {@code starting-params/}, its
     * {@code params/} over it, then what its run was {@code dealt}.
     */
    static Map<String, String> callerValues(JavaLevel level, Path caller, List<RunPlan.Pooled> dealt)
            throws IOException {
        ProjectConfig config = ProjectConfig.forDirectory(caller);
        Map<String, String> out = values(level,
                List.of(caller.resolve(ParamsFitter.STARTING), config.parametersPackageDir()));
        for (RunPlan.Pooled value : dealt) out.put(value.owner() + "#" + value.method(), value.value());
        return out;
    }

    /** Each parameter of the groups under {@code roots}, {@code pkg.Group#method}, a later root's over an earlier's. */
    private static Map<String, String> values(JavaLevel level, List<Path> roots) throws IOException {
        Map<String, String> out = new LinkedHashMap<>();
        for (Path root : roots) {
            if (!Files.isDirectory(root)) continue;
            List<Path> files;
            try (Stream<Path> each = Files.walk(root)) {
                files = each.filter(path -> path.toString().endsWith(".java")).sorted().toList();
            }
            for (Path file : files) read(level, Files.readString(file), out, true, "the call");
        }
        return out;
    }

    /**
     * Each plugin parameter of {@code followed} that both the caller and the called bot bind, by its id: the caller's
     * method and the called bot's, found in {@code classes}. A parameter one of them lacks follows nothing.
     */
    static List<BoundPair> following(JavaLevel level, Path caller, Path called, Path classes,
                                     Collection<ManagedValue<?>> followed) throws IOException {
        if (followed.isEmpty()) return List.of();
        Map<String, Ref> mine = marked(level, caller, followed);
        Map<String, Ref> theirs = marked(level, called, followed);
        List<BoundPair> out = new ArrayList<>();
        mine.forEach((id, ref) -> {
            Ref other = theirs.get(id);
            if (other == null) return;
            descriptor(classes, other.owner(), other.method()).ifPresent(descriptor -> out.add(new BoundPair(
                    new PoolSources.Target(ref.owner(), ref.method(), descriptor, ""),
                    new PoolSources.Target(other.owner(), other.method(), descriptor, ""))));
        });
        return out;
    }

    /**
     * By id, the method of {@code project}'s groups that carries the mark of one of {@code known}: that value's own id,
     * not just its plugin's marker, or every parameter of the plugin would follow the caller, its plan too.
     */
    private static Map<String, Ref> marked(JavaLevel level, Path project,
                                                     Collection<ManagedValue<?>> known) throws IOException {
        ProjectConfig config = ProjectConfig.forDirectory(project);
        Set<String> ids = known.stream().map(ManagedValue::id).collect(Collectors.toSet());
        Map<String, Ref> out = new LinkedHashMap<>();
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
                        String id = ManagedIds.idOf(mark, known);
                        if (!ids.contains(id)) continue;
                        out.putIfAbsent(id, new Ref(
                                pack + "." + group.getName().getIdentifier(), method.getName().getIdentifier()));
                    }
                }
            }
        }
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
}
