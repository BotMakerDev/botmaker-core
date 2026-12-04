// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.project.params;

import com.botmaker.bot.params.ParamKey;
import com.botmaker.bot.params.RunValues;
import com.botmaker.core.project.ProjectConfig;
import com.botmaker.core.run.claims.Canonical;
import com.botmaker.core.run.values.ParamsMigration;
import com.botmaker.core.run.values.StoredValues;
import com.botmaker.java.grammar.JavaValue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The Parameters window's values of a migrated bot (spec {@code 2026-12-04-per-run-values-design.md}, phase 6): a
 * group parameter's value is a line of {@link StoredValues}, and its declaration's body is the default. A bot still
 * holding {@code starting-params/} is not migrated and keeps the old way, a body edit ({@link #in}).
 */
public final class StoredParameters {

    private StoredParameters() {}

    /** Whether {@code config}'s bot keeps its values as data. */
    public static boolean in(ProjectConfig config) {
        return config != null && !ParamsMigration.pending(config.projectPath());
    }

    /** The identity of a group parameter: its group's qualified name and its method. */
    public static ParamKey key(ProjectConfig config, JavaParameter parameter) {
        Path params = config.parametersPackageDir().toAbsolutePath().normalize();
        Path folder = parameter.file().toAbsolutePath().normalize().getParent();
        StringBuilder owner = new StringBuilder(config.parametersPackage());
        if (folder != null && folder.startsWith(params)) {
            for (Path part : params.relativize(folder)) {
                if (!part.toString().isEmpty()) {
                    owner.append('.').append(part);
                }
            }
        }
        return new ParamKey(owner.append('.').append(parameter.className()).toString(), parameter.name());
    }

    /** {@code parameters}, each group parameter of a migrated bot showing the value stored for it, if any. */
    public static List<JavaParameter> overlay(ProjectConfig config, List<JavaParameter> parameters) {
        if (!in(config)) {
            return parameters;
        }
        RunValues stored = StoredValues.read(config.projectPath());
        if (stored.sliceNames().isEmpty()) {
            return parameters;
        }
        List<JavaParameter> out = new ArrayList<>(parameters.size());
        for (JavaParameter parameter : parameters) {
            Optional<RunValues.Entry> entry = parameter.group()
                    ? stored.get(RunValues.BOT, key(config, parameter)) : Optional.empty();
            Optional<JavaValue> value = entry.flatMap(found -> JavaValue.parse(found.java()));
            out.add(value.isEmpty() ? parameter : new JavaParameter(parameter.file(), parameter.className(),
                    parameter.row().withValue(value.get()), parameter.form(), entry.get().java(),
                    parameter.editable(), parameter.note(), parameter.owner(), parameter.managedId(), true));
        }
        return List.copyOf(out);
    }

    /**
     * Stores {@code value} for {@code parameter}; false, nothing stored, when {@link Canonical} cannot write it.
     */
    public static boolean store(ProjectConfig config, JavaParameter parameter, JavaValue value) {
        String java;
        try {
            java = Canonical.of(value);
        } catch (Canonical.Unwritten unwritten) {
            System.err.println("[BotMaker] " + parameter.className() + "." + parameter.name()
                    + " is not stored: " + unwritten.getMessage());
            return false;
        }
        update(config, entries -> entries.put(key(config, parameter),
                new RunValues.Entry(java, System.currentTimeMillis())));
        return true;
    }

    /** Takes {@code parameter}'s stored value away, so it answers its default again; whether one was stored. */
    public static boolean forget(ProjectConfig config, JavaParameter parameter) {
        boolean[] had = {false};
        update(config, entries -> had[0] = entries.remove(key(config, parameter)) != null);
        return had[0];
    }

    private static void update(ProjectConfig config, java.util.function.Consumer<Map<ParamKey, RunValues.Entry>> change) {
        Path bot = config.projectPath();
        RunValues kept = StoredValues.read(bot);
        Map<String, Map<ParamKey, RunValues.Entry>> slices = new LinkedHashMap<>();
        for (String slice : kept.sliceNames()) {
            slices.put(slice, new LinkedHashMap<>(kept.slice(slice)));
        }
        change.accept(slices.computeIfAbsent(RunValues.BOT, name -> new LinkedHashMap<>()));
        slices.values().removeIf(Map::isEmpty);
        StoredValues.write(bot, RunValues.of(slices));
    }
}
