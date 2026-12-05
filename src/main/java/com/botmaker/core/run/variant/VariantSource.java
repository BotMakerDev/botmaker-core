// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run.variant;

import com.botmaker.bot.params.ParamKey;
import com.botmaker.core.calls.LinkedLibraries;
import com.botmaker.core.project.ProjectConfig;
import com.botmaker.core.project.params.BotMarks;
import com.botmaker.core.project.params.GroupName;
import com.botmaker.core.project.params.ParamDeclaration;
import com.botmaker.core.runtime.JavacRelease;
import com.botmaker.java.grammar.JavaValue;
import com.botmaker.java.grammar.ParamValues;
import com.botmaker.java.parse.JavaLevel;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

/**
 * The sources of a run's variant (spec {@code 2026-12-04-params-variants-design.md} § Variant): each parameter group a
 * layer changes, as the bot declares it with those methods' bodies replaced. The layers go in order, the last one's body
 * winning for a key: the user's edits, then a pool row's, then the facts kept for the run, then a call's sets. A group no layer touches is left out, so
 * the base's class stands; every body is Java text as the grammar wrote it, and nothing converts a value.
 */
public final class VariantSource {

    /**
     * One source of values over the declarations.
     *
     * @param name   what the layer is, for a message: {@code this PC}, {@code pool row 2}, {@code call from Farm}
     * @param bodies each changed parameter's Java, by key
     * @param kept   when a fact's value was read, by key: the method carries it as {@code @Param.Kept(at = …)}
     */
    public record Layer(String name, Map<ParamKey, String> bodies, Map<ParamKey, Instant> kept) {

        public Layer {
            bodies = Map.copyOf(bodies);
            kept = Map.copyOf(kept);
        }

        /** A layer of values no run read. */
        public Layer(String name, Map<ParamKey, String> bodies) {
            this(name, bodies, Map.of());
        }
    }

    private VariantSource() {}

    /**
     * Each group a layer changes, as Java source: text only because javac takes it so.
     *
     * @throws IllegalArgumentException naming the key and its layer, when a key no declaration has is set, or a body
     *                                  is not one Java expression
     * @throws UncheckedIOException     when a group's file cannot be read
     */
    public static Map<GroupName, String> merge(ProjectConfig bot, BotMarks.Declared declared, List<Layer> layers) {
        Map<ParamKey, ParamDeclaration> byKey = new LinkedHashMap<>();
        for (ParamDeclaration each : declared.parameters()) byKey.putIfAbsent(each.key(), each);
        Map<ParamKey, String> wins = new LinkedHashMap<>();
        Map<ParamKey, String> from = new LinkedHashMap<>();
        Map<ParamKey, Instant> at = new LinkedHashMap<>();
        for (Layer layer : layers) {
            layer.bodies().forEach((key, java) -> {
                if (!byKey.containsKey(key)) {
                    throw new IllegalArgumentException(layer.name() + " sets " + key
                            + ", which no parameter of the bot has.");
                }
                wins.put(key, java);
                from.put(key, layer.name());
                // A later layer's value was not read when the earlier one's was: its time goes with it.
                if (layer.kept().containsKey(key)) at.put(key, layer.kept().get(key));
                else at.remove(key);
            });
        }
        JavaLevel level = JavacRelease.level(bot.projectPath());
        Map<GroupName, String> sources = new TreeMap<>();
        wins.forEach((key, java) -> {
            ParamDeclaration parameter = byKey.get(key);
            GroupName group = parameter.group();
            String source = sources.computeIfAbsent(group, any -> read(bot, group));
            Optional<JavaValue> value = JavaValue.parse(java);
            Optional<String> changed = value.flatMap(each -> at.containsKey(key)
                    ? ParamValues.withReturned(level, source, group.simpleName(), parameter.name(), each, at.get(key))
                    : ParamValues.withReturned(level, source, group.simpleName(), parameter.name(), each));
            if (changed.isEmpty()) {
                throw new IllegalArgumentException(from.get(key) + " gives " + group.simpleName() + "."
                        + parameter.name() + "() “" + java + "”, which is not a value Java reads.");
            }
            sources.put(group, changed.get());
        });
        return sources;
    }

    /**
     * The group's file under the bot's source root, else under a library-bot's it links (plan phase 5h): a group is a
     * top-level class of {@code params/}.
     */
    private static String read(ProjectConfig bot, GroupName group) {
        Path file = group.file(bot.sourceRoot());
        if (!Files.isRegularFile(file)) {
            for (Path root : LinkedLibraries.sourceRoots(bot.projectPath())) {
                if (Files.isRegularFile(group.file(root))) {
                    file = group.file(root);
                    break;
                }
            }
        }
        try {
            return Files.readString(file);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
