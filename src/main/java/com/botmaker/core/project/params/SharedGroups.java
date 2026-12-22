// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.project.params;

import com.botmaker.bot.Coordinate;
import com.botmaker.bot.calls.CalledBot;
import com.botmaker.bot.params.ParamKey;
import com.botmaker.core.calls.CallTree;
import com.botmaker.core.calls.CalledBots;
import com.botmaker.core.project.ProjectConfig;
import com.botmaker.core.run.values.BotValues;
import com.botmaker.core.run.variant.RunVariants;
import com.botmaker.core.run.variant.Variants;
import com.botmaker.java.grammar.JavaValue;
import com.botmaker.java.grammar.SourceParser;
import com.botmaker.java.grammar.TypeShape;
import com.botmaker.java.grammar.ValueGrammar;
import com.botmaker.java.parse.JavaLevel;
import com.botmaker.plugin.host.ClasspathGrammar;
import com.botmaker.plugin.host.PluginPoms;
import org.eclipse.jdt.core.dom.ASTMatcher;
import org.eclipse.jdt.core.dom.Block;
import org.eclipse.jdt.core.dom.Expression;
import org.eclipse.jdt.core.dom.ReturnStatement;

import java.io.IOException;
import java.lang.annotation.Annotation;
import java.lang.reflect.Method;
import java.lang.reflect.Type;
import java.net.URISyntaxException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.CodeSource;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

/**
 * The plugin parameters a top bot and the bots it calls share (spec {@code 2026-12-04-params-variants-design.md}
 * § Shared plugin parameters): one card per key {@code (plugin, Id)} and {@link TypeShape}, whose edit writes every
 * member in the top bot's private project, one commit, one undo. A bot's own parameter is never shared: its key names
 * that bot. Two bots whose plugin versions give the parameter's type another shape are two groups.
 */
public final class SharedGroups {

    /** The contract's meta-annotation of a plugin's marker, named because a bot's loader holds the class. */
    private static final String PLUGIN_MARKER = "com.botmaker.plugin.api.managed.ManagedMarker";

    private SharedGroups() {}

    /**
     * One bot of the tree as the groups read it.
     *
     * @param bot      its coordinate
     * @param version  the version the tree runs; empty for the top, which runs as it is
     * @param declared its parameters
     * @param shapes   the shape of each parameter's type, read with its own plugins; none for one that does not load
     * @param values   where its edits are kept: the top's own, or the top's {@link BotValues#calls} of it
     * @param plugins  the version of each plugin it was read with, by its coordinate; absent when its jar says none
     */
    public record Bot(Coordinate bot, String version, BotMarks.Declared declared, Map<ParamKey, TypeShape> shapes,
                      BotValues values, Map<Coordinate, String> plugins) {

        public Bot {
            Objects.requireNonNull(bot, "bot");
            shapes = Map.copyOf(shapes);
            plugins = Map.copyOf(plugins);
        }
    }

    /**
     * One bot's side of a group.
     *
     * @param body          the Java the user gave it; empty when it follows its author's default
     * @param pluginVersion the version of the parameter's plugin this bot is read with; empty when unknown or its own
     */
    public record Member(Coordinate bot, String version, ParamDeclaration declared, BotValues values,
                         Optional<String> body, Optional<String> pluginVersion) {

        /** The Java it runs on, for showing: its edit, else its author's default; empty when neither reads as one. */
        public Optional<String> java() {
            if (body.isPresent()) return body;
            return Optional.ofNullable(value()).map(Expression::toString);
        }

        /** Gives this member alone {@code java}, the user's own typing; empty when written, else why not. */
        public Optional<String> set(String java, String label) {
            return values.write(declared, java, label);
        }

        /** Puts this member back on its author's default; empty when done, else why not. */
        public Optional<String> follow(String label) {
            return values.forget(declared.key(), label);
        }

        /** The value it runs on: its edit, else its declaration's body; null when neither reads as one expression. */
        public Expression value() {
            if (body.isPresent()) return SourceParser.expression(JavaLevel.LATEST, body.get());
            Block block = declared.method().getBody();
            if (block != null && block.statements().size() == 1
                    && block.statements().getFirst() instanceof ReturnStatement returned) {
                return returned.getExpression();
            }
            return null;
        }
    }

    /**
     * One card: a plugin's parameter and the bots that have it with one shape.
     *
     * @param key   its key, owned by the plugin (or a library-bot)
     * @param shape what its type is made of, in every member
     */
    public record Group(ParamKey key, TypeShape shape, List<Member> members) {

        public Group {
            members = List.copyOf(members);
        }

        /** Whether its members run on values that differ, the card's <i>mixed</i>. */
        public boolean mixed() {
            for (int i = 1; i < members.size(); i++) {
                if (!same(members.getFirst().value(), members.get(i).value())) return true;
            }
            return false;
        }

        /** Gives every member {@code value}, one commit, one undo; empty when written, else why not. */
        public Optional<String> set(JavaValue value, String label) {
            return BotValues.writeAll(members.stream()
                    .map(member -> new BotValues.Target(member.values(), member.declared())).toList(), value, label);
        }

        /** The member of {@code bot}; empty when it has none in this group. */
        public Optional<Member> of(Coordinate bot) {
            return members.stream().filter(member -> member.bot().equals(bot)).findFirst();
        }
    }

    /** The groups of {@code bots}, the top first: each key and shape once, its members in {@code bots}' order. */
    public static List<Group> of(List<Bot> bots) {
        record Card(ParamKey key, TypeShape shape) {}
        Map<Card, List<Member>> cards = new LinkedHashMap<>();
        for (Bot bot : bots) {
            Map<ParamKey, String> bodies = bot.values().bodies();
            for (ParamDeclaration declared : bot.declared().parameters()) {
                ParamKey key = declared.key();
                TypeShape shape = bot.shapes().get(key);
                if (key.owner().equals(bot.bot()) || shape == null) continue;
                List<Member> members = cards.computeIfAbsent(new Card(key, shape), any -> new ArrayList<>());
                if (members.stream().anyMatch(member -> member.bot().equals(bot.bot()))) continue;
                members.add(new Member(bot.bot(), bot.version(), declared, bot.values(),
                        Optional.ofNullable(bodies.get(key)), Optional.ofNullable(bot.plugins().get(key.owner()))));
            }
        }
        List<Group> out = new ArrayList<>();
        cards.forEach((card, members) -> out.add(new Group(card.key(), card.shape(), members)));
        return out;
    }

    /** {@code bot}'s own parameters, those its key names it as owner: never shared, set for it alone. */
    public static List<Member> own(Bot bot) {
        return all(bot).stream().filter(member -> member.declared().key().owner().equals(bot.bot())).toList();
    }

    /** Every parameter of {@code bot}, its own and its plugins', in file order, each once. */
    public static List<Member> all(Bot bot) {
        Map<ParamKey, String> bodies = bot.values().bodies();
        Map<ParamKey, Member> out = new LinkedHashMap<>();
        for (ParamDeclaration declared : bot.declared().parameters()) {
            ParamKey key = declared.key();
            out.putIfAbsent(key, new Member(bot.bot(), bot.version(), declared, bot.values(),
                    Optional.ofNullable(bodies.get(key)), Optional.ofNullable(bot.plugins().get(key.owner()))));
        }
        return List.copyOf(out.values());
    }

    /**
     * Seeds the values of {@code joined}, a bot just linked into the tree (spec § Calls and the tree): each group it
     * joins whose other members agree on one edit gives it that edit, one commit. A group they leave at their
     * defaults, or set apart, gives it nothing: it follows its author.
     *
     * @return empty when done or nothing was to seed, else why not
     */
    public static Optional<String> seed(List<Group> groups, Coordinate joined, String label) {
        List<BotValues.Target> targets = new ArrayList<>();
        List<JavaValue> values = new ArrayList<>();
        for (Group group : groups) {
            Optional<Member> mine = group.of(joined);
            if (mine.isEmpty() || mine.get().body().isPresent()) continue;
            List<Member> others = group.members().stream().filter(member -> !member.bot().equals(joined)).toList();
            if (others.isEmpty() || others.stream().anyMatch(member -> member.body().isEmpty())) continue;
            if (!same(others)) continue;
            // With the imports its file holds: the body alone may name a class the joined bot's file does not import.
            Optional<JavaValue> value = others.getFirst().values().value(group.key());
            if (value.isEmpty()) continue;
            targets.add(new BotValues.Target(mine.get().values(), mine.get().declared()));
            values.add(value.get());
        }
        if (targets.isEmpty()) return Optional.empty();
        List<String> refused = new ArrayList<>();
        targets.getFirst().values().history().batch(label, () -> {
            for (int i = 0; i < targets.size(); i++) {
                BotValues.writeAll(List.of(targets.get(i)), values.get(i), label).ifPresent(refused::add);
            }
        });
        return refused.stream().findFirst();
    }

    /**
     * The groups of the bot in {@code top} and the bots it calls, each read with its own plugins, built by
     * {@code libraries}. A bot of the tree that is not on this PC, or does not build, is left out and said in
     * {@code skipped}.
     *
     * @throws IOException when the top bot does not build, or its pom names no coordinate
     */
    public static List<Group> of(Path top, boolean devMode, Variants.Libraries libraries, List<String> skipped)
            throws IOException {
        return of(bots(top, devMode, libraries, skipped));
    }

    /**
     * Seeds {@code linked}'s values in the bot in {@code top} after a new link ({@link #seed}); nothing when the top
     * already keeps values of it. Why a seed failed is answered, never thrown: the link stands.
     */
    public static Optional<String> seedLink(Path top, CalledBot linked, boolean devMode, Variants.Libraries libraries) {
        try {
            Optional<BotValues> values = RunVariants.values(ProjectConfig.forDirectory(top));
            if (values.isEmpty() || Files.exists(values.get().calls(linked.coordinate()).folder())) {
                return Optional.empty();
            }
            return seed(of(top, devMode, libraries, new ArrayList<>()), linked.coordinate(),
                    "Linked " + linked.artifactId() + ": the shared parameters' values");
        } catch (IOException | RuntimeException | LinkageError e) {
            return Optional.of(linked.artifactId() + "'s shared parameters were not seeded: " + e.getMessage());
        }
    }

    /**
     * The top bot and each bot of its tree on this PC, read: slow, every bot is built. A window keeps them and asks
     * {@link #of(List)} again after each edit, which reads only the values.
     */
    public static List<Bot> bots(Path top, boolean devMode, Variants.Libraries libraries, List<String> skipped)
            throws IOException {
        CallTree tree = CallTree.of(top, devMode, CalledBots.Places.ofThisPcOffline());
        List<Bot> out = new ArrayList<>();
        out.add(top(top, libraries));
        BotValues own = out.getFirst().values();
        Set<Coordinate> read = new HashSet<>();
        for (CallTree.Node node : tree.nodes()) {
            // Every copy of a bot runs on its one set of values: the nearest copy reads them.
            // A copy that cannot be read leaves the bot to its next copy.
            if (read.contains(node.bot().coordinate())) continue;
            try {
                out.add(bot(node.folder(), node.bot().coordinate(), node.version(),
                        own.calls(node.bot().coordinate()), libraries));
                read.add(node.bot().coordinate());
            } catch (IOException | RuntimeException | LinkageError e) {
                // A bot whose plugins cannot be read is left out: the others still share.
                skipped.add(node.bot().artifactId() + ": " + e.getMessage());
            }
        }
        return out;
    }

    /**
     * The bot in {@code dir} alone, as {@link #bots} reads the top: what sets one bot's parameters.
     *
     * @throws IOException when it does not build, or its pom names no coordinate
     */
    public static Bot top(Path dir, Variants.Libraries libraries) throws IOException {
        BotValues own = RunVariants.values(ProjectConfig.forDirectory(dir))
                .orElseThrow(() -> new IOException("The bot's pom names no coordinate, so it keeps no values."));
        return bot(dir, own.bot(), "", own, libraries);
    }

    /** The bot in {@code dir}: built, its plugins' marks found on its classpath, each parameter type's shape read. */
    private static Bot bot(Path dir, Coordinate coordinate, String version, BotValues values,
                           Variants.Libraries libraries) throws IOException {
        Variants.Base base = Variants.base(dir, libraries);
        List<URL> urls = new ArrayList<>();
        urls.add(base.classes().toUri().toURL());
        for (String entry : base.classpath()) urls.add(Path.of(entry).toUri().toURL());
        // Parent first: bot-api and the contract are the core's own, as a run's loader answers them.
        try (URLClassLoader loader = new URLClassLoader(urls.toArray(URL[]::new), SharedGroups.class.getClassLoader())) {
            ValueGrammar grammar = ClasspathGrammar.of(base.classpath(), loader);
            List<Class<?>> groups = groupClasses(base.classes(), base.config(), loader);
            Map<String, Coordinate> markers = new LinkedHashMap<>(values.owners());
            Map<Coordinate, String> plugins = new HashMap<>();
            markers.putAll(pluginMarkers(groups, plugins));
            BotMarks.Declared declared = BotMarks.declared(base.config(), markers);
            Map<ParamKey, TypeShape> shapes = new HashMap<>();
            for (ParamDeclaration parameter : declared.parameters()) {
                try {
                    returned(loader, parameter).ifPresent(type -> shapes.put(parameter.key(),
                            TypeShape.of(type, grammar)));
                } catch (RuntimeException | LinkageError unread) {
                    // A type whose signature or plugin does not load has no shape: it shares nothing.
                }
            }
            return new Bot(coordinate, version, declared, shapes, values, plugins);
        }
    }

    /** The classes of the bot's {@code params/} package and below, loaded uninitialised. */
    private static List<Class<?>> groupClasses(Path classes, ProjectConfig config, ClassLoader loader)
            throws IOException {
        String params = config.mainPackage().isEmpty() ? "params" : config.mainPackage() + ".params";
        Path folder = classes.resolve(params.replace('.', '/'));
        if (!Files.isDirectory(folder)) return List.of();
        List<Class<?>> out = new ArrayList<>();
        try (Stream<Path> files = Files.walk(folder)) {
            for (Path file : files.filter(path -> path.toString().endsWith(".class")).sorted().toList()) {
                String relative = classes.relativize(file).toString().replace('\\', '/');
                String binary = relative.substring(0, relative.length() - ".class".length()).replace('/', '.');
                try {
                    out.add(Class.forName(binary, false, loader));
                } catch (ClassNotFoundException | LinkageError unloadable) {
                    // A class its own classpath cannot load marks nothing the groups can read.
                }
            }
        }
        return out;
    }

    /**
     * Each plugin marker a method of {@code groups} carries, to the plugin whose jar holds it; each plugin's version,
     * when its jar sits in a Maven repository's layout, into {@code versions}.
     */
    private static Map<String, Coordinate> pluginMarkers(List<Class<?>> groups, Map<Coordinate, String> versions) {
        Map<String, Coordinate> out = new LinkedHashMap<>();
        Map<Path, Optional<Coordinate>> jars = new HashMap<>();
        for (Class<?> group : groups) {
            Method[] methods;
            try {
                methods = group.getDeclaredMethods();
            } catch (RuntimeException | LinkageError unreadable) {
                continue;
            }
            for (Method method : methods) {
                Annotation[] annotations;
                try {
                    annotations = method.getAnnotations();
                } catch (RuntimeException | LinkageError unreadable) {
                    continue;
                }
                for (Annotation mark : annotations) {
                    Class<? extends Annotation> type = mark.annotationType();
                    if (!isPluginMarker(type) || out.containsKey(type.getCanonicalName())) continue;
                    Optional<Path> jar = jarOf(type);
                    Optional<Coordinate> owner = jar.flatMap(at -> jars.computeIfAbsent(at, SharedGroups::pluginOf));
                    if (owner.isEmpty()) continue;
                    out.put(type.getCanonicalName(), owner.get());
                    repositoryVersion(jar.get(), owner.get()).ifPresent(v -> versions.putIfAbsent(owner.get(), v));
                }
            }
        }
        return out;
    }

    private static boolean isPluginMarker(Class<? extends Annotation> type) {
        for (Annotation meta : type.getAnnotations()) {
            if (meta.annotationType().getName().equals(PLUGIN_MARKER)) return true;
        }
        return false;
    }

    private static Optional<Path> jarOf(Class<?> type) {
        CodeSource source = type.getProtectionDomain() == null ? null : type.getProtectionDomain().getCodeSource();
        if (source == null || source.getLocation() == null) return Optional.empty();
        try {
            return Optional.of(Path.of(source.getLocation().toURI()));
        } catch (URISyntaxException | RuntimeException unread) {
            return Optional.empty();
        }
    }

    /** The plugin {@code jar} declares, by its pom. */
    private static Optional<Coordinate> pluginOf(Path jar) {
        return PluginPoms.read(jar).stream().findFirst()
                .map(pom -> Coordinate.of(pom.coordinate().groupId(), pom.coordinate().artifactId()));
    }

    /**
     * The version of {@code jar} as a repository lays it out, {@code <artifactId>/<version>/<artifactId>-<version>…};
     * else empty (a module's {@code target/} jar among them).
     */
    static Optional<String> repositoryVersion(Path jar, Coordinate plugin) {
        Path versionDir = jar.getParent();
        Path artifactDir = versionDir == null ? null : versionDir.getParent();
        if (artifactDir == null || artifactDir.getFileName() == null || jar.getFileName() == null
                || !artifactDir.getFileName().toString().equals(plugin.artifactId())) {
            return Optional.empty();
        }
        String version = versionDir.getFileName().toString();
        String file = jar.getFileName().toString();
        return file.startsWith(plugin.artifactId() + "-" + version) ? Optional.of(version) : Optional.empty();
    }

    /** The generic return type of {@code parameter}'s method, its group loaded by {@code loader}: the bot's or a library's. */
    private static Optional<Type> returned(ClassLoader loader, ParamDeclaration parameter) {
        try {
            Class<?> group = Class.forName(parameter.group().canonical(), false, loader);
            return Optional.of(group.getDeclaredMethod(parameter.name()).getGenericReturnType());
        } catch (ReflectiveOperationException | LinkageError | TypeNotPresentException unread) {
            return Optional.empty();
        }
    }

    /** Whether every member's value of {@code members} reads as one tree. */
    private static boolean same(List<Member> members) {
        for (int i = 1; i < members.size(); i++) {
            if (!same(members.getFirst().value(), members.get(i).value())) return false;
        }
        return true;
    }

    private static boolean same(Expression one, Expression other) {
        if (one == null || other == null) return one == other;
        return one.subtreeMatch(new ASTMatcher(), other);
    }
}
