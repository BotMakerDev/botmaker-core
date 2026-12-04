// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.project.params;

import com.botmaker.bot.params.ParamKey;
import com.botmaker.core.plugin.HostFolders;
import com.botmaker.core.plugin.PluginHost;
import com.botmaker.core.project.BotIdentity;
import com.botmaker.core.project.ProjectConfig;
import com.botmaker.core.project.ProjectState;
import com.botmaker.core.run.values.BotValues;
import com.botmaker.core.services.MavenService;
import com.botmaker.java.grammar.JavaValue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The Parameters window's side of a bot's values on this PC ({@link BotValues}, spec
 * {@code 2026-12-04-params-variants-design.md} § Editing): a group's parameter shows the user's value when there is one,
 * and an edit, a reset or <i>Make this the starting value</i> goes there, never into the declaration's body.
 *
 * @param values the bot's values on this PC
 * @param byPlace each parameter's declaration, by {@link #place}
 */
public record ThisPcValues(BotValues values, Map<String, ParamDeclaration> byPlace) {

    /** The values of the bot at {@code config}, with its parameters as declared now; empty when its pom names none. */
    public static Optional<ThisPcValues> of(ProjectConfig config, ProjectState state) {
        if (config == null) return Optional.empty();
        Optional<BotIdentity> identity = MavenService.readIdentity(config.projectPath());
        if (identity.isEmpty()) return Optional.empty();
        Map<String, ParamDeclaration> byPlace = new HashMap<>();
        for (ParamDeclaration each : BotMarks.declared(config, state, PluginHost.plugins()).parameters()) {
            byPlace.putIfAbsent(each.group() + '#' + each.name(), each);
        }
        return Optional.of(new ThisPcValues(
                BotValues.of(HostFolders.root(), identity.get().groupId(), identity.get().artifactId()), byPlace));
    }

    /** {@code parameter}'s declaration with its id; empty for a field, or a method with no mark or two. */
    public Optional<ParamDeclaration> declaration(ProjectConfig config, JavaParameter parameter) {
        if (!parameter.group()) return Optional.empty();
        return Optional.ofNullable(byPlace.get(place(config, parameter)));
    }

    /** {@code parameters} with each group method's value read from this PC's values where the user gave one. */
    public List<JavaParameter> overlay(ProjectConfig config, List<JavaParameter> parameters) {
        Map<ParamKey, String> bodies = values.bodies();
        if (bodies.isEmpty()) return parameters;
        List<JavaParameter> out = new ArrayList<>(parameters.size());
        for (JavaParameter parameter : parameters) {
            Optional<JavaValue> mine = declaration(config, parameter)
                    .map(declared -> bodies.get(declared.key())).flatMap(JavaValue::parse);
            out.add(mine.map(value -> parameter.withRow(parameter.row().withValue(value))).orElse(parameter));
        }
        return List.copyOf(out);
    }

    /**
     * Where a group's parameter is declared, as {@link ParamDeclaration} names it: the group's canonical name (its
     * file's package and the class's name) and the method's.
     */
    static String place(ProjectConfig config, JavaParameter parameter) {
        Path relative = config.sourceRoot().toAbsolutePath().normalize()
                .relativize(parameter.file().toAbsolutePath().normalize()).getParent();
        StringBuilder canonical = new StringBuilder();
        if (relative != null) {
            for (Path part : relative) canonical.append(part).append('.');
        }
        return canonical.append(parameter.className()).append('#').append(parameter.name()).toString();
    }
}
