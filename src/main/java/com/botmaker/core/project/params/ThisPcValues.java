// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.project.params;

import com.botmaker.bot.Coordinate;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * The Parameters window's side of a bot's values on this PC ({@link BotValues}, spec
 * {@code 2026-12-04-params-variants-design.md} § Editing): a group's parameter shows the user's value when there is one,
 * and an edit, a reset or <i>Make this the starting value</i> goes there, never into the declaration's body.
 *
 * <p>With an identity picked ({@link #as}, § Values per account), a parameter shows that identity's
 * own edit over this PC's value, and an edit or a reset goes to the identity's values: what a run of it starts on.
 *
 * @param values   the bot's values on this PC
 * @param byPlace  each parameter's declaration, by {@link #place}
 * @param identity the picked identity and its values; empty for this PC's values
 */
public record ThisPcValues(BotValues values, Map<Place, ParamDeclaration> byPlace, Optional<Picked> identity) {

    /** Where a group's parameter is declared: its group and its method's name. */
    public record Place(GroupName group, String method) {}

    /** The picked identity: the bot's identity parameter and the identity's own values. */
    public record Picked(ParamKey parameter, BotValues values) {

        public Picked {
            Objects.requireNonNull(parameter, "parameter");
            Objects.requireNonNull(values, "values");
        }
    }

    /**
     * An identity of the bot, as the Parameters window picked it.
     *
     * @param parameter the bot's identity parameter, which is never edited per identity
     * @param folder    the identity's folder of the bot's values ({@link BotValues#identity})
     */
    public record Pick(ParamKey parameter, String folder) {

        public Pick {
            Objects.requireNonNull(parameter, "parameter");
            Objects.requireNonNull(folder, "folder");
        }
    }

    /**
     * The identity the Parameters window's own calls read and write, bound around each of them by {@link #as}: nothing
     * else (the Runner, a run page, the assistant) ever sees an identity's values.
     */
    private static final ScopedValue<Pick> PICKED = ScopedValue.newInstance();

    public ThisPcValues {
        Objects.requireNonNull(identity, "identity");
    }

    /** {@code work} with {@code pick}'s values shown and edited, this PC's when empty. */
    public static <T> T as(Optional<Pick> pick, Supplier<T> work) {
        return pick.isEmpty() ? work.get() : ScopedValue.where(PICKED, pick.get()).call(work::get);
    }

    /** {@link #as(Optional, Supplier)} of work that answers nothing. */
    public static void as(Optional<Pick> pick, Runnable work) {
        as(pick, () -> {
            work.run();
            return null;
        });
    }

    /** The identity picked around this call ({@link #as}); empty: this PC's values. */
    public static Optional<Pick> picked() {
        return PICKED.isBound() ? Optional.of(PICKED.get()) : Optional.empty();
    }

    /**
     * The values of the bot at {@code config}, with its parameters as declared now, of the identity picked around this
     * call ({@link #as}), refitted to them; empty when its pom names none.
     */
    public static Optional<ThisPcValues> of(ProjectConfig config, ProjectState state) {
        if (config == null) return Optional.empty();
        Optional<Coordinate> bot = MavenService.readIdentity(config.projectPath()).flatMap(BotIdentity::toCoordinate);
        if (bot.isEmpty()) return Optional.empty();
        Map<Place, ParamDeclaration> byPlace = new HashMap<>();
        BotMarks.Declared declared = BotMarks.declared(config, state, PluginHost.plugins());
        for (ParamDeclaration each : declared.parameters()) {
            byPlace.putIfAbsent(new Place(each.group(), each.name()), each);
        }
        BotValues values = BotValues.of(HostFolders.root(), bot.get());
        Optional<Picked> picked = picked().map(pick -> new Picked(pick.parameter(), values.identity(pick.folder())));
        // An identity's edits follow a renamed parameter as this PC's do on open, so its orphans are listed too.
        picked.ifPresent(mine -> mine.values().refit(declared));
        return Optional.of(new ThisPcValues(values, byPlace, picked));
    }

    /** {@code parameter}'s declaration with its id; empty for a field, or a method with no mark or two. */
    public Optional<ParamDeclaration> declaration(ProjectConfig config, JavaParameter parameter) {
        if (!parameter.group()) return Optional.empty();
        return Optional.ofNullable(byPlace.get(place(config, parameter)));
    }

    /** Where an edit goes: the picked identity's values, else this PC's. */
    public BotValues edited() {
        return identity.map(Picked::values).orElse(values);
    }

    /**
     * Why {@code declared} cannot be edited here; empty when it can. The identity parameter says who a run is, so it is
     * never edited per identity.
     */
    public Optional<String> refusal(ParamDeclaration declared) {
        if (identity.isPresent() && identity.get().parameter().equals(declared.key())) {
            return Optional.of(declared.name() + " says which identity a run is: set it for this PC, not per identity.");
        }
        return Optional.empty();
    }

    /** The values shown: this PC's, then the picked identity's over them. */
    public Map<ParamKey, String> bodies() {
        Map<ParamKey, String> bodies = new LinkedHashMap<>(values.bodies());
        identity.ifPresent(picked -> bodies.putAll(picked.values().bodies()));
        return bodies;
    }

    /** {@code parameters} with each group method's value read from this PC's values where the user gave one. */
    public List<JavaParameter> overlay(ProjectConfig config, List<JavaParameter> parameters) {
        Map<ParamKey, String> bodies = bodies();
        if (bodies.isEmpty()) return parameters;
        List<JavaParameter> out = new ArrayList<>(parameters.size());
        for (JavaParameter parameter : parameters) {
            Optional<JavaValue> mine = declaration(config, parameter)
                    .map(declared -> bodies.get(declared.key())).flatMap(JavaValue::parse);
            out.add(mine.map(value -> parameter.withRow(parameter.row().withValue(value))).orElse(parameter));
        }
        return List.copyOf(out);
    }

    /** Where a group's parameter is declared, as {@link ParamDeclaration} names it: its file's folder and class. */
    static Place place(ProjectConfig config, JavaParameter parameter) {
        Path relative = config.sourceRoot().toAbsolutePath().normalize()
                .relativize(parameter.file().toAbsolutePath().normalize()).getParent();
        return new Place(GroupName.inFolder(relative, parameter.className()), parameter.name());
    }
}
