// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run.variant;

import com.botmaker.bot.params.ParamKey;
import com.botmaker.core.plugin.HostFolders;
import com.botmaker.core.project.params.BotMarks;
import com.botmaker.core.project.params.GroupName;
import com.botmaker.core.project.params.ParamDeclaration;
import com.botmaker.core.run.claims.Dealer;
import com.botmaker.core.run.claims.PoolSources;
import com.botmaker.core.run.locks.RunKeys;
import com.botmaker.core.run.locks.ScopeKey;
import com.botmaker.core.run.values.BotValues;
import com.botmaker.core.run.values.ScopeHash;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * A bot's identities (spec {@code 2026-12-04-params-variants-design.md} § Values per account): the run's value of its
 * first parameter whose type implements bot-api's {@code Key.Identity} ({@link KeyTypes}), whose own edits lie over this
 * PC's values and under the pool row. The core never knows what an identity is (an account, a player): it files one's
 * edits by its keyed hash ({@link ScopeHash}), so a folder name says nothing of whose they are.
 */
public final class Identities {

    private Identities() {}

    /**
     * One identity the Parameters window offers.
     *
     * @param java   its value, as the grammar writes it: what the picker shows
     * @param folder its folder of the bot's values ({@link BotValues#identity})
     */
    public record Choice(String java, String folder) {

        public Choice {
            Objects.requireNonNull(java, "java");
            Objects.requireNonNull(folder, "folder");
        }
    }

    /**
     * The bot's identity parameter and the identities it can be, the current one first.
     *
     * @param parameter the parameter whose value is the run's identity: never edited per identity
     * @param choices   each identity once
     */
    public record Picker(ParamKey parameter, List<Choice> choices) {

        public Picker {
            Objects.requireNonNull(parameter, "parameter");
            choices = List.copyOf(choices);
        }
    }

    /**
     * The bot's identity parameter, read off {@code classpath}: the first parameter of {@code declared} whose type is a
     * {@code Key.Identity}; empty when none is.
     *
     * @throws IOException when the classpath cannot be opened
     */
    public static Optional<ParamKey> parameter(List<String> classpath, BotMarks.Declared declared) throws IOException {
        return KeyTypes.of(classpath, declared).entrySet().stream()
                .filter(each -> each.getValue().contains(KeyTypes.IDENTITY)).map(Map.Entry::getKey).findFirst();
    }

    /**
     * The folder of the identity a run of {@code keys} is; empty for a run of none.
     *
     * @throws UncheckedIOException when this PC's secret can be neither read nor made
     */
    public static Optional<String> folder(RunKeys keys) {
        return keys.of(KeyTypes.IDENTITY).map(hash -> ScopeHash.of(HostFolders.root())
                .of(new ScopeKey(List.of(ScopeKey.Part.key(KeyTypes.IDENTITY, hash)))));
    }

    /**
     * The folder of the identity whose value is {@code java}, written one way as a run's key is; empty when it is its
     * type's {@code none()}, which is no identity.
     */
    public static Optional<String> folderOf(String java) {
        String written = RunVariants.written(java);
        if (RunVariants.isNone(written)) return Optional.empty();
        return folder(RunKeys.of(Map.of(KeyTypes.IDENTITY, written)));
    }

    /**
     * The picker of the bot whose identity parameter is {@code parameter}: its value now ({@code current}, this PC's
     * else the author's default), then every element of a pool of {@code read} that fills it; each identity once, none
     * of them a {@code none()}.
     */
    public static Picker picker(ParamDeclaration parameter, Optional<String> current, Optional<PoolSources.Read> read) {
        Map<String, String> byFolder = new LinkedHashMap<>();
        List<String> values = new ArrayList<>();
        current.ifPresent(values::add);
        read.ifPresent(pools -> {
            for (Dealer.Source source : pools.pools()) {
                if (fills(pools, source.parameter(), parameter)) values.addAll(source.elements());
            }
        });
        for (String java : values) {
            folderOf(java).ifPresent(folder -> byFolder.putIfAbsent(folder, RunVariants.written(java)));
        }
        List<Choice> choices = new ArrayList<>();
        byFolder.forEach((folder, java) -> choices.add(new Choice(java, folder)));
        return new Picker(parameter.key(), choices);
    }

    /** Whether the pool {@code key} of {@code read} fills {@code parameter}: its target, or one of a type's. */
    private static boolean fills(PoolSources.Read read, String key, ParamDeclaration parameter) {
        List<PoolSources.Target> targets = new ArrayList<>();
        Optional.ofNullable(read.targets().get(key)).ifPresent(targets::add);
        targets.addAll(read.spread().getOrDefault(key, List.of()));
        return targets.stream().anyMatch(target -> target.method().equals(parameter.name())
                && GroupName.ofBinaryName(target.owner()).filter(parameter.group()::equals).isPresent());
    }

    /** The current value of {@code parameter}: this PC's, else its author's default; empty when it has neither. */
    public static Optional<String> current(Optional<BotValues> values, ParamDeclaration parameter) {
        return values.flatMap(mine -> mine.body(parameter.key()))
                .or(() -> Optional.ofNullable(RunVariants.defaultOf(parameter)));
    }
}
