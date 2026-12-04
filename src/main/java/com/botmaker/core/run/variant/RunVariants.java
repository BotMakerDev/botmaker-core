// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run.variant;

import com.botmaker.bot.params.ParamKey;
import com.botmaker.core.plugin.HostFolders;
import com.botmaker.core.project.BotIdentity;
import com.botmaker.core.project.ProjectConfig;
import com.botmaker.core.project.params.BotMarks;
import com.botmaker.core.project.params.ParamDeclaration;
import com.botmaker.core.run.claims.Canonical;
import com.botmaker.core.run.claims.Dealer;
import com.botmaker.core.run.claims.PoolSources;
import com.botmaker.core.run.values.BotValues;
import com.botmaker.core.services.MavenService;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * What a run starts on (spec {@code 2026-12-04-params-variants-design.md} § Variant): the bot's base with the values on
 * this PC, then its pool row, compiled over it. Every start path builds its classpath here: the open bot's one run, a
 * try, several runs, Home's runs, a side run and a call.
 */
public final class RunVariants {

    /** The layer of the user's values, as a refusal names it. */
    public static final String THIS_PC = "the values on this PC";

    private RunVariants() {}

    /**
     * The bot's parameters and its values on this PC: {@code declared} is what the bot declares now, and the values are
     * refitted to it first, so a value whose parameter is gone or changed type becomes an orphan the Parameters window
     * lists rather than a refused run.
     *
     * @param declared what the bot declares now ({@link BotMarks#declared})
     * @param thisPc   the user's values over it; empty when the bot's pom names no coordinate
     */
    public record Values(BotMarks.Declared declared, VariantSource.Layer thisPc) {

        /** The values of the open bot: its plugins are loaded, so {@code declared} knows their marks. */
        public static Values of(ProjectConfig config, BotMarks.Declared declared) {
            Optional<BotValues> values = values(config);
            if (values.isEmpty()) return new Values(declared, new VariantSource.Layer(THIS_PC, Map.of()));
            values.get().refit(declared);
            return new Values(declared, new VariantSource.Layer(THIS_PC, values.get().bodies()));
        }

        /**
         * The values of a bot that is not open: its plugins' marks are known by the markers its values keep, which is
         * every marker a value of it was ever written under.
         */
        public static Values ofClosed(ProjectConfig config) {
            Optional<BotValues> values = values(config);
            BotMarks.Declared declared = BotMarks.declared(config, values.map(BotValues::owners).orElse(Map.of()));
            return values.isEmpty() ? new Values(declared, new VariantSource.Layer(THIS_PC, Map.of()))
                    : of(config, declared);
        }
    }

    /** The bot's values on this PC; empty when its pom names no coordinate. */
    public static Optional<BotValues> values(ProjectConfig config) {
        Optional<BotIdentity> identity = MavenService.readIdentity(config.projectPath());
        return identity.map(id -> BotValues.of(HostFolders.root(), id.groupId(), id.artifactId()));
    }

    /**
     * {@code base} with {@code values}, then each of {@code more} in order, compiled over it; {@code base} itself when
     * no layer changes a group.
     *
     * @throws IOException naming the parameter and the layer when a value is not Java, or the group it changes does not
     *                     compile
     */
    public static Variants.Variant forRun(Variants.Base base, Values values, List<VariantSource.Layer> more)
            throws IOException {
        List<VariantSource.Layer> layers = new ArrayList<>(List.of(values.thisPc()));
        layers.addAll(more);
        Map<String, String> sources;
        try {
            sources = VariantSource.merge(base.config(), values.declared(), layers);
        } catch (IllegalArgumentException e) {
            throw new IOException(base.config().projectPath().getFileName() + ": " + e.getMessage(), e);
        } catch (UncheckedIOException e) {
            throw e.getCause();
        }
        return Variants.variant(base, sources);
    }

    /** {@link #forRun} with the values on this PC only: a lone run, a try, a side run. */
    public static Variants.Variant forRun(Variants.Base base, Values values) throws IOException {
        return forRun(base, values, List.of());
    }

    /**
     * What {@code row} deals, as a layer: each pick written into the parameter its pool fills, a list of them for a
     * parameter that takes a list, and a type's pool's picks into its parameters in order.
     *
     * @throws IOException naming the parameter when the bot declares no such parameter with an id
     */
    public static VariantSource.Layer row(Dealer.Row row, PoolSources.Read read, BotMarks.Declared declared)
            throws IOException {
        Map<ParamKey, String> bodies = new LinkedHashMap<>();
        for (Map.Entry<String, List<String>> pick : row.picks().entrySet()) {
            List<String> elements = pick.getValue();
            List<PoolSources.Target> spread = read.spread().get(pick.getKey());
            if (spread != null) {
                for (int i = 0; i < spread.size() && i < elements.size(); i++) {
                    bodies.put(key(spread.get(i), declared), elements.get(i));
                }
                continue;
            }
            PoolSources.Target target = read.targets().get(pick.getKey());
            if (target == null || elements.isEmpty()) continue;
            bodies.put(key(target, declared), takesList(target) ? Canonical.listOf(elements) : elements.getFirst());
        }
        return new VariantSource.Layer("row " + (row.index() + 1), bodies);
    }

    /**
     * Keeps a run's change of the parameter {@code method} of the group {@code group} (its binary name) in the bot's
     * values on this PC, one commit labelled {@code label}: {@code java} its new value, empty its forget. A forget puts
     * back the value the run started with ({@code started}, the values on this PC then), not the author's default:
     * that is the run's starting value. The bot's folder is not touched.
     *
     * @return empty when kept, else why not
     */
    public static Optional<String> keep(ProjectConfig config, BotMarks.Declared declared, Map<ParamKey, String> started,
                                        String group, String method, String java, String label) {
        Optional<BotValues> values = values(config);
        if (values.isEmpty()) return Optional.of("the bot's pom names no coordinate, so it keeps no values on this PC");
        String canonical = group.replace('$', '.');
        Optional<ParamDeclaration> parameter = declared.parameters().stream()
                .filter(each -> each.group().equals(canonical) && each.name().equals(method)).findFirst();
        if (parameter.isEmpty()) return Optional.of(simpleName(group) + "#" + method + " has no id");
        ParamKey key = parameter.get().key();
        if (!java.isEmpty()) return values.get().write(parameter.get(), java, label);
        String before = started.get(key);
        return before == null ? values.get().forget(key, label) : values.get().write(parameter.get(), before, label);
    }

    private static ParamKey key(PoolSources.Target target, BotMarks.Declared declared) throws IOException {
        for (ParamDeclaration each : declared.parameters()) {
            if (each.group().equals(target.owner().replace('$', '.')) && each.name().equals(target.method())) {
                return each.key();
            }
        }
        throw new IOException(simpleName(target.owner()) + "#" + target.method()
                + " is filled by a pool, but it has no id: mark it in the Parameters window.");
    }

    /** Whether the target returns a list: a pool that takes several fills it with them all. */
    private static boolean takesList(PoolSources.Target target) {
        return target.descriptor().endsWith(")Ljava/util/List;");
    }

    private static String simpleName(String binary) {
        return binary.substring(Math.max(binary.lastIndexOf('.'), binary.lastIndexOf('$')) + 1);
    }
}
