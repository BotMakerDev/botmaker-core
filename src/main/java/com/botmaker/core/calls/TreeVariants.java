// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.calls;

import com.botmaker.bot.calls.CalledBot;
import com.botmaker.bot.params.ParamKey;
import com.botmaker.core.project.ProjectConfig;
import com.botmaker.core.project.params.ParamDeclaration;
import com.botmaker.core.run.values.BotValues;
import com.botmaker.core.run.variant.RunVariants;
import com.botmaker.core.run.variant.VariantSource;
import com.botmaker.core.run.variant.Variants;

import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.MethodModel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * What each bot of a top bot's {@link CallTree} starts on when called (spec {@code 2026-12-04-params-variants-design.md}
 * § Calls and the tree): its base with the values the top keeps for it ({@link BotValues#calls}; its own when the top
 * keeps none), then the layers of the whole tree (the top run's pool row), then its own facts, compiled once per run of
 * the top, before it starts ({@link #prepare}). A call's sets are a variant derived from that one, compiled at the call
 * and cached by hash ({@link #forCall}).
 *
 * <p>One instance serves a top run and every call below it: a bot called from two places is one entry, one variant.
 */
public final class TreeVariants {

    private final Path top;
    private final Supplier<CallTree> tree;
    private final Variants.Libraries libraries;
    private final List<VariantSource.Layer> shared;
    private final Map<String, List<String>> byType;
    private final VariantSource.Layer lent;
    private final Map<CalledBot, Ready> ready = new ConcurrentHashMap<>();
    private volatile CallTree resolved;

    /** A bot of the tree, built: where it is, its base and its values. */
    private record Ready(Path dir, Variants.Base base, RunVariants.Values values) {}

    /**
     * What a called bot runs: its folder and its start.
     *
     * @param dir   the called bot's folder, where its own calls are looked for
     * @param start its variant and where its facts go
     */
    public record Called(Path dir, RunVariants.Start start) {}

    /**
     * The tree of the bot in {@code top}, resolved at its first use, built by {@code libraries}, each bot's variant over
     * {@code shared} too (a pool row the top run was dealt, for the whole tree), then over {@code byType}: by a type's
     * binary name, what a pool for that type dealt the top run, written into each called bot's own parameters of
     * exactly that type, in their order (spec {@code 2026-11-30-linked-parameters-design.md}, 2026-12-06), then over
     * {@code lent}: the picks of the top run's pools lent to calls ({@code PluginPool.lentToCalls}, 2026-12-09), laid
     * last but a call's sets, so a value the top keeps for a called bot never moves it off its caller's place.
     */
    public TreeVariants(Path top, Supplier<CallTree> tree, Variants.Libraries libraries,
                        List<VariantSource.Layer> shared, Map<String, List<String>> byType,
                        VariantSource.Layer lent) {
        this.top = top.toAbsolutePath().normalize();
        this.tree = tree;
        this.libraries = libraries;
        this.shared = List.copyOf(shared);
        this.byType = Map.copyOf(byType);
        this.lent = lent;
    }

    /** The tree of the bot in {@code top} as this PC finds its links (dev mode read once, at the first use). */
    public static TreeVariants of(Path top, Supplier<Boolean> devMode, CalledBots.Places places,
                                  Variants.Libraries libraries, List<VariantSource.Layer> shared,
                                  Map<String, List<String>> byType) {
        return of(top, devMode, places, libraries, shared, byType, NOTHING_LENT);
    }

    /** {@link #of(Path, Supplier, CalledBots.Places, Variants.Libraries, List, Map)}, {@code lent} to every call. */
    public static TreeVariants of(Path top, Supplier<Boolean> devMode, CalledBots.Places places,
                                  Variants.Libraries libraries, List<VariantSource.Layer> shared,
                                  Map<String, List<String>> byType, VariantSource.Layer lent) {
        return new TreeVariants(top, () -> CallTree.of(top, devMode.get(), places), libraries, shared, byType, lent);
    }

    /** No pick lent to a call. */
    public static final VariantSource.Layer NOTHING_LENT = new VariantSource.Layer("lent to calls", Map.of());

    /** The tree, resolved once. */
    public CallTree tree() {
        CallTree known = resolved;
        if (known == null) {
            known = tree.get();
            resolved = known;
        }
        return known;
    }

    /**
     * Builds every bot of the tree before the top run starts, so a value that does not compile refuses the start. A bot
     * that is not on this PC is skipped: a call of it fails, saying why.
     *
     * @throws IOException naming the bot and the parameter, the first that fails
     */
    public void prepare() throws IOException {
        for (CallTree.Node node : tree().nodes()) {
            if (node.source() instanceof CalledBots.Source.Missing) continue;
            ready(node);
        }
    }

    /**
     * What {@code bot} starts on for one call: its ready variant, or one derived from it with {@code sets} (each by
     * its key, Java) laid last.
     *
     * @throws IOException saying why, naming the bot (and the parameter for a value): it is not in the tree, it does
     *                     not compile, or a set is not one of its parameters or does not compile
     */
    public Called forCall(CalledBot bot, Map<ParamKey, String> sets) throws IOException {
        CallTree.Node node = tree().node(bot)
                .orElseThrow(() -> new IOException(bot + " is not a bot this one links"));
        Ready built = ready(node);
        List<VariantSource.Layer> layers = layers(bot, built.base(), built.values());
        // Started again at each call, so a fact an earlier call kept is read; an unchanged variant is not recompiled.
        // The sets go last, over the facts too.
        try {
            return new Called(built.dir(), sets.isEmpty()
                    ? RunVariants.start(built.base(), built.values(), layers)
                    : RunVariants.called(built.base(), built.values(), layers,
                            built.values().sets(bot.artifactId(), sets)));
        } catch (IOException e) {
            throw new IOException(bot.artifactId() + " was not called: " + e.getMessage(), e);
        }
    }

    private Ready ready(CallTree.Node node) throws IOException {
        Ready known = ready.get(node.bot());
        if (known != null) return known;
        CalledBot bot = node.bot();
        Path dir = node.folder();
        Variants.Base base;
        try {
            base = Variants.base(dir, libraries);
        } catch (Variants.NotCompiled e) {
            throw new IOException(bot.artifactId() + " doesn't compile: " + e.firstError(), e);
        } catch (IOException e) {
            throw new IOException(bot.artifactId() + " could not be built: " + e.getMessage(), e);
        }
        RunVariants.Values values;
        try {
            values = valuesOf(base, bot);
        } catch (IllegalArgumentException e) {
            throw new IOException(bot.artifactId() + " could not be built: " + e.getMessage(), e);
        }
        try {
            RunVariants.start(base, values, layers(bot, base, values));
        } catch (IOException e) {
            throw new IOException(bot.artifactId() + ": " + e.getMessage(), e);
        }
        Ready built = new Ready(dir, base, values);
        Ready raced = ready.putIfAbsent(bot, built);
        return raced == null ? built : raced;
    }

    /** {@code bot}'s values as the top keeps them; its own when the top's pom names no coordinate. */
    private RunVariants.Values valuesOf(Variants.Base called, CalledBot bot) {
        Optional<BotValues> stored = RunVariants.values(ProjectConfig.forDirectory(top));
        return stored.map(values -> RunVariants.Values.ofCalled(called, values.calls(bot.coordinate())))
                .orElseGet(() -> RunVariants.Values.ofClosed(called));
    }

    /**
     * The tree's shared layers, each with only what {@code values}' bot declares, then what a pool for a type dealt,
     * into {@code bot}'s own parameters of that type.
     */
    private List<VariantSource.Layer> layers(CalledBot bot, Variants.Base base, RunVariants.Values values) {
        List<VariantSource.Layer> out = new ArrayList<>();
        for (VariantSource.Layer layer : shared) out.add(values.only(layer));
        Map<ParamKey, String> typed = typed(bot, base, values);
        if (!typed.isEmpty()) out.add(new VariantSource.Layer("the pools for a type", typed));
        VariantSource.Layer itsLent = values.only(lent);
        if (!itsLent.bodies().isEmpty()) out.add(itsLent);
        return out;
    }

    /** By key, {@code byType}'s picks for each of {@code bot}'s own parameters compiled to return a pooled type. */
    private Map<ParamKey, String> typed(CalledBot bot, Variants.Base base, RunVariants.Values values) {
        Map<ParamKey, String> out = new LinkedHashMap<>();
        if (byType.isEmpty()) return out;
        Map<String, Integer> taken = new HashMap<>();
        for (ParamDeclaration parameter : values.declared().parameters()) {
            if (!parameter.key().owner().equals(bot.coordinate())) continue;
            Optional<String> type = returned(base.classes(), parameter);
            if (type.isEmpty()) continue;
            List<String> picks = byType.get(type.get());
            if (picks == null) continue;
            int next = taken.merge(type.get(), 1, Integer::sum) - 1;
            if (next < picks.size()) out.put(parameter.key(), picks.get(next));
        }
        return out;
    }

    /** The binary name of the class {@code parameter}'s method returns as compiled in {@code classes}; empty else. */
    private static Optional<String> returned(Path classes, ParamDeclaration parameter) {
        Path file = classes.resolve(parameter.group().canonical().replace('.', '/') + ".class");
        ClassModel model;
        try {
            model = ClassFile.of().parse(Files.readAllBytes(file));
        } catch (IOException | IllegalArgumentException e) {
            return Optional.empty();
        }
        for (MethodModel method : model.methods()) {
            String descriptor = method.methodType().stringValue();
            if (method.methodName().equalsString(parameter.name()) && descriptor.startsWith("()L")) {
                return Optional.of(descriptor.substring(3, descriptor.length() - 1).replace('/', '.'));
            }
        }
        return Optional.empty();
    }
}
