// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run.variant;

import com.botmaker.bot.Coordinate;
import com.botmaker.bot.params.ParamKey;
import com.botmaker.core.calls.LinkedLibraries;
import com.botmaker.core.plugin.HostFolders;
import com.botmaker.core.project.BotIdentity;
import com.botmaker.core.project.ProjectConfig;
import com.botmaker.core.project.params.BotMarks;
import com.botmaker.core.project.params.GroupName;
import com.botmaker.core.project.params.ParamDeclaration;
import com.botmaker.core.run.claims.Canonical;
import com.botmaker.core.run.claims.Dealer;
import com.botmaker.core.run.claims.PoolSources;
import com.botmaker.core.run.claims.SeveralAsk;
import com.botmaker.core.run.locks.RunKeys;
import com.botmaker.core.run.values.BotValues;
import com.botmaker.core.run.values.FactScope;
import com.botmaker.core.run.values.FactStore;
import com.botmaker.core.run.values.ScopeHash;
import com.botmaker.core.services.MavenService;
import com.botmaker.java.grammar.JavaValue;
import org.eclipse.jdt.core.dom.MethodInvocation;
import org.eclipse.jdt.core.dom.Name;
import org.eclipse.jdt.core.dom.ReturnStatement;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * What a run starts on (spec {@code 2026-12-04-params-variants-design.md} § Variant): the bot's base with the values on
 * this PC, then its pool row, compiled over it. Every start path builds its classpath here: the open bot's one run, a
 * try, several runs, Home's runs, a side run and a call.
 */
public final class RunVariants {

    /** The layer of the user's values, as a refusal names it. */
    public static final String THIS_PC = "the values on this PC";

    /** The layer of the facts kept on this PC, as a refusal names it. */
    public static final String FACTS = "the facts kept on this PC";

    /** The layer of the run's identity's own values, as a refusal names it. */
    public static final String IDENTITY = "the values of the run's identity";

    private static final ClassDesc LIST = ClassDesc.of("java.util.List");

    private RunVariants() {}

    /**
     * The bot's parameters and its values on this PC: {@code declared} is what the bot declares now, and the values are
     * refitted to it first, so a value whose parameter is gone or changed type becomes an orphan the Parameters window
     * lists rather than a refused run.
     *
     * @param declared what the bot declares now ({@link BotMarks#declared})
     * @param thisPc   the user's values over it; empty when the bot's pom names no coordinate
     * @param own      the bot's own values on this PC, whose identities' edits a run of one lays over {@code thisPc};
     *                 empty for a called bot, whose values its top keeps
     */
    public record Values(BotMarks.Declared declared, VariantSource.Layer thisPc, Optional<BotValues> own) {

        public Values {
            Objects.requireNonNull(own, "own");
        }

        /** The values of the open bot: its plugins are loaded, so {@code declared} knows their marks. */
        public static Values of(ProjectConfig config, BotMarks.Declared declared) {
            Optional<BotValues> values = values(config);
            if (values.isEmpty()) return new Values(declared, new VariantSource.Layer(THIS_PC, Map.of()), values);
            values.get().refit(declared);
            return new Values(declared, new VariantSource.Layer(THIS_PC, values.get().bodies()), values);
        }

        /**
         * The values of a bot that is not open: its plugins' marks are known by the markers its values keep, which is
         * every marker a value of it was ever written under.
         */
        public static Values ofClosed(ProjectConfig config) {
            return ofClosed(config, Map.of());
        }

        /**
         * {@link #ofClosed(ProjectConfig)} of a compiled bot: its plugins' marks are known by its class path too
         * ({@link ClasspathMarkers}), so a bot that never kept a value on this PC has its plugins' parameters.
         */
        public static Values ofClosed(Variants.Base base) {
            return ofClosed(base.config(), ClasspathMarkers.of(base));
        }

        private static Values ofClosed(ProjectConfig config, Map<String, Coordinate> onClasspath) {
            Optional<BotValues> values = values(config);
            Map<String, Coordinate> owners = new LinkedHashMap<>(values.map(BotValues::owners).orElse(Map.of()));
            owners.putAll(onClasspath);
            BotMarks.Declared declared = BotMarks.declared(config, owners);
            return values.isEmpty() ? new Values(declared, new VariantSource.Layer(THIS_PC, Map.of()), values)
                    : of(config, declared);
        }

        /**
         * The values of the bot in {@code config} as a tree's top calls it (spec § Calls and the tree): {@code stored},
         * kept in the top's project ({@link BotValues#calls}), refitted first. Its plugins' marks are known by the
         * markers its own values and these keep.
         */
        public static Values ofCalled(ProjectConfig config, BotValues stored) {
            return ofCalled(config, stored, Map.of());
        }

        /**
         * {@link #ofCalled(ProjectConfig, BotValues)} of a compiled bot: its plugins' marks are known by its class path
         * too ({@link ClasspathMarkers}), so its caller's pool row reaches its plugins' parameters (its place) though
         * neither bot ever kept a value of it.
         */
        public static Values ofCalled(Variants.Base base, BotValues stored) {
            return ofCalled(base.config(), stored, ClasspathMarkers.of(base));
        }

        private static Values ofCalled(ProjectConfig config, BotValues stored, Map<String, Coordinate> onClasspath) {
            Map<String, Coordinate> owners = new LinkedHashMap<>(values(config).map(BotValues::owners).orElse(Map.of()));
            owners.putAll(stored.owners());
            owners.putAll(onClasspath);
            BotMarks.Declared declared = BotMarks.declared(config, owners);
            stored.refit(declared);
            return new Values(declared, new VariantSource.Layer(THIS_PC, stored.bodies()), Optional.empty());
        }

        /**
         * {@code layer} with only the parameters this bot declares: a layer of the whole tree (its pool row) reaches
         * a bot only through the plugin parameters it has too.
         */
        public VariantSource.Layer only(VariantSource.Layer layer) {
            Set<ParamKey> keys = declared.keys();
            Map<ParamKey, String> bodies = new LinkedHashMap<>(layer.bodies());
            bodies.keySet().retainAll(keys);
            Map<ParamKey, Instant> kept = new LinkedHashMap<>(layer.kept());
            kept.keySet().retainAll(keys);
            return new VariantSource.Layer(layer.name(), bodies, kept);
        }

        /**
         * A call's sets as a layer, each by the key the caller's {@code Bots.java} wrote, Java as the caller's grammar
         * wrote it.
         *
         * @param bot what a refusal calls the bot
         * @throws IOException naming the key when the bot declares no parameter with it
         */
        public VariantSource.Layer sets(String bot, Map<ParamKey, String> sets) throws IOException {
            Set<ParamKey> keys = declared.keys();
            for (ParamKey key : sets.keySet()) {
                if (!keys.contains(key)) throw new IOException(bot + " has no parameter " + key);
            }
            return new VariantSource.Layer("the call's sets", sets);
        }
    }

    /** The bot's values on this PC; empty when its pom names no coordinate. */
    public static Optional<BotValues> values(ProjectConfig config) {
        return MavenService.readIdentity(config.projectPath()).flatMap(BotIdentity::toCoordinate)
                .map(bot -> BotValues.of(HostFolders.root(), bot));
    }

    /**
     * What a run starts on, and where its facts go.
     *
     * @param variant what it runs
     * @param facts   each facts group of the bot to the {@link FactScope} its facts are kept in for this run: what the
     *                run's keeper files a fact it reads in
     * @param keys     the run's value of each key type ({@link #keys}): what fills its locks' key parts
     * @param identity the folder of the identity the run is ({@link Identities#folder}), whose edits it started on;
     *                 empty for a run of none, or a called run
     */
    public record Start(Variants.Variant variant, Map<GroupName, FactScope> facts, RunKeys keys,
                        Optional<String> identity) {

        public Start {
            facts = Map.copyOf(facts);
            Objects.requireNonNull(keys, "keys");
            Objects.requireNonNull(identity, "identity");
        }
    }

    /**
     * What files a run's facts: what the plugins said of the run ({@code PoolSources.Start}; its keys are filled here),
     * whose scope says each group's scope, and whether the run holds its locks already, as a pooled run and a lone run
     * do before they start. A run that holds none (a debug run, a try, a called run) owns no scope: what it reads is
     * shared, the newest reading winning, and it never commits an owned scope's leftovers at its start.
     */
    public record Facts(PoolSources.Start run, boolean held) {

        /** A run that starts on nothing a plugin said, holding nothing: a called run's, a tree's. */
        public static final Facts NONE = new Facts(PoolSources.Start.NONE, false);

        public Facts {
            Objects.requireNonNull(run, "run");
        }

        /** A run that holds {@code run}'s locks: it owns the scopes they cover. */
        public static Facts held(PoolSources.Start run) {
            return new Facts(run, true);
        }

        /** A run of {@code run}'s scope that holds none of its locks. */
        public static Facts unheld(PoolSources.Start run) {
            return new Facts(run, false);
        }
    }

    /** {@link #start(Variants.Base, Values, List, Facts)} of a run the plugins said nothing of: a called run's. */
    public static Start start(Variants.Base base, Values values, List<VariantSource.Layer> more) throws IOException {
        return start(base, values, more, Facts.NONE, List.of());
    }

    /**
     * A called run: as {@link #start(Variants.Base, Values, List)}, with the call's {@code sets} laid last, after its
     * facts, so a set always wins (bot-api {@code Call.set}: never a silent fallback).
     */
    public static Start called(Variants.Base base, Values values, List<VariantSource.Layer> more,
                               VariantSource.Layer sets) throws IOException {
        return start(base, values, more, Facts.NONE, List.of(sets));
    }

    /**
     * {@code base} with {@code values}, then the edits of the identity the run is (spec § Values per account), then each
     * of {@code more} in order, then the facts kept in each group's scope ({@code facts}), compiled over it; {@code base}
     * itself when no layer changes a group. Facts of a scope the run owns that an earlier run left uncommitted (a core
     * that stopped mid-run) are committed first.
     *
     * @throws IOException naming the parameter and the layer when a value is not Java, or the group it changes does not
     *                     compile; or when this PC's facts or identities cannot be named
     */
    public static Start start(Variants.Base base, Values values, List<VariantSource.Layer> more, Facts facts)
            throws IOException {
        return start(base, values, more, facts, List.of());
    }

    /** {@link #start(Variants.Base, Values, List, Facts)} with {@code last} laid over the facts too: a pin wins. */
    public static Start start(Variants.Base base, Values values, List<VariantSource.Layer> more, Facts facts,
                              List<VariantSource.Layer> last) throws IOException {
        List<VariantSource.Layer> layers = new ArrayList<>(List.of(values.thisPc()));
        // The identity comes from this PC's values, the row and a caller's sets, never from its own edits: they cannot
        // change who it is. A called run is who its caller says, so its facts are that identity's.
        List<VariantSource.Layer> keyed = new ArrayList<>(more);
        keyed.addAll(last);
        RunKeys keys = keys(base, values, keyed);
        Optional<String> identity;
        try {
            identity = values.own().isEmpty() ? Optional.empty() : Identities.folder(keys);
            if (identity.isPresent()) {
                BotValues mine = values.own().get().identity(identity.get());
                mine.refit(values.declared());
                Map<ParamKey, String> bodies = mine.bodies();
                if (!bodies.isEmpty()) layers.add(new VariantSource.Layer(IDENTITY, bodies));
            }
        } catch (UncheckedIOException e) {
            throw e.getCause();
        }
        layers.addAll(more);
        Map<GroupName, FactGroups.Group> groups = FactGroups.of(base.classpath(), values.declared());
        PoolSources.Start run = facts.run().filled(keys);
        Map<GroupName, FactScope> scopes;
        try {
            scopes = groups.isEmpty() ? Map.of() : FactGroups.scopes(groups, run.scope(),
                    facts.held() ? run.locks() : List.of(), ScopeHash.of(HostFolders.root()));
        } catch (UncheckedIOException e) {
            throw e.getCause();
        }
        if (!scopes.isEmpty()) {
            for (FactScope scope : new LinkedHashSet<>(scopes.values())) {
                if (!scope.owned()) continue;
                FactStore.of(HostFolders.root(), scope.owner()).commit(scope.folder(), "Facts of an earlier run")
                        .ifPresent(why -> System.err.println("[BotMaker] " + why));
            }
            layers.add(factsLayer(base.config(), values.declared(), scopes));
        }
        layers.addAll(last);
        Map<GroupName, String> sources;
        try {
            sources = VariantSource.merge(base.config(), values.declared(), layers);
        } catch (IllegalArgumentException e) {
            throw new IOException(base.config().projectPath().getFileName() + ": " + e.getMessage(), e);
        } catch (UncheckedIOException e) {
            throw e.getCause();
        }
        return new Start(Variants.variant(base, sources), scopes, keys, identity);
    }

    /** {@link #start}'s variant: a run whose facts are not kept. */
    public static Variants.Variant forRun(Variants.Base base, Values values, List<VariantSource.Layer> more)
            throws IOException {
        return start(base, values, more).variant();
    }

    /**
     * The keys of a run starting on {@code base} with {@code values} then {@code more}: each parameter whose type is a
     * key ({@link KeyTypes}), its value the last layer's, else its author's default, written one way. A parameter with
     * neither keys nothing, and nor does one whose value is its type's {@code none()} (bot-api's {@code Key}).
     *
     * @throws IOException when the base's classpath cannot be opened
     */
    public static RunKeys keys(Variants.Base base, Values values, List<VariantSource.Layer> more) throws IOException {
        List<VariantSource.Layer> layers = new ArrayList<>(List.of(values.thisPc()));
        layers.addAll(more);
        Map<String, String> written = new LinkedHashMap<>();
        for (Map.Entry<ParamKey, List<String>> each : KeyTypes.of(base.classpath(), values.declared()).entrySet()) {
            String java = null;
            for (VariantSource.Layer layer : layers) java = layer.bodies().getOrDefault(each.getKey(), java);
            String value = java != null ? written(java)
                    : values.declared().of(each.getKey()).map(RunVariants::defaultOf).orElse(null);
            if (value == null || isNone(value)) continue;
            for (String name : each.getValue()) written.put(name, value);
        }
        return RunKeys.of(written);
    }

    /** Whether {@code written} is a call {@code Type.none()}: a key's "no value", which keys nothing. */
    static boolean isNone(String written) {
        return JavaValue.parse(written).map(JavaValue::node)
                .filter(MethodInvocation.class::isInstance).map(MethodInvocation.class::cast)
                .filter(call -> call.getName().getIdentifier().equals("none") && call.arguments().isEmpty()
                        && call.getExpression() instanceof Name)
                .isPresent();
    }

    /** {@link #forRun} with the values on this PC only: a lone run, a try, a side run. */
    public static Variants.Variant forRun(Variants.Base base, Values values) throws IOException {
        return forRun(base, values, List.of());
    }

    /** {@code java} written one way, so the same value spelled twice keys the same facts; as it is when it cannot be. */
    static String written(String java) {
        try {
            return JavaValue.parse(java).map(Canonical::of).orElse(java.strip());
        } catch (Canonical.Unwritten e) {
            return java.strip();
        }
    }

    /** The value {@code declaration} returns, its author's default, {@linkplain #written written}; null when none. */
    static String defaultOf(ParamDeclaration declaration) {
        if (declaration.method().getBody() == null) return null;
        for (Object statement : declaration.method().getBody().statements()) {
            if (statement instanceof ReturnStatement returned && returned.getExpression() != null) {
                return written(returned.getExpression().toString());
            }
        }
        return null;
    }

    /**
     * The facts {@code owner} declares, as the bot in {@code config} reads them: a library-bot's at the version the bot
     * links, so the newest version serves and repairs them (plan phase 5h); the bot's own at none, its one writer.
     */
    static FactStore store(ProjectConfig config, Coordinate owner) {
        Optional<String> version = LinkedLibraries.of(config.projectPath()).stream()
                .filter(library -> library.owner().equals(owner)).map(LinkedLibraries.Library::version).findFirst();
        return FactStore.of(HostFolders.root(), owner).at(version);
    }

    /** The facts kept in each group's scope, as a layer carrying their read times. */
    private static VariantSource.Layer factsLayer(ProjectConfig config, BotMarks.Declared declared,
                                                  Map<GroupName, FactScope> scopes) {
        Map<ParamKey, String> bodies = new LinkedHashMap<>();
        Map<ParamKey, Instant> kept = new LinkedHashMap<>();
        for (FactScope scope : new LinkedHashSet<>(scopes.values())) {
            store(config, scope.owner()).facts(scope.folder(), declared).forEach((fact, value) -> {
                boolean ofThisScope = declared.of(fact).map(each -> scope.equals(scopes.get(each.group())))
                        .orElse(false);
                if (!ofThisScope) return;
                bodies.put(fact, value.java());
                kept.put(fact, value.at());
            });
        }
        return new VariantSource.Layer(FACTS, bodies, kept);
    }

    /**
     * What {@code row}'s pools for a type dealt, by the type's binary name, Java in order: the whole call tree's, which
     * each bot it calls takes into its own parameters of that type ({@code TreeVariants}).
     */
    public static Map<String, List<String>> byType(Dealer.Row row) {
        Map<String, List<String>> out = new LinkedHashMap<>();
        row.picks().forEach((key, elements) -> {
            if (key.startsWith(PoolSources.TYPE)) out.put(key.substring(PoolSources.TYPE.length()), elements);
        });
        return out;
    }

    /**
     * What {@code row} deals from the pools lent to calls ({@code PluginPool.lentToCalls}, {@link PoolSources.Read#lent}),
     * as {@link #row} writes it: the layer every bot the run calls is compiled with last but its call's sets.
     *
     * @throws IOException naming the parameter when the bot declares no such parameter with an id
     */
    public static VariantSource.Layer lent(Dealer.Row row, PoolSources.Read read, BotMarks.Declared declared)
            throws IOException {
        Map<String, List<String>> picks = new LinkedHashMap<>(row.picks());
        picks.keySet().retainAll(read.lent());
        VariantSource.Layer written = row(new Dealer.Row(row.index(), picks, List.of()), read, declared);
        return new VariantSource.Layer("lent to calls", written.bodies());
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
     * One run's pins, split (2026-12-09): those a pool fills, which the dealer deals, and those naming a parameter
     * the bot declares that no pool fills, each that parameter's value for this run only, laid over the row. A pin
     * naming neither stays with the dealer, which refuses it in its own words.
     *
     * @param pooled the pins a pool fills, by pool
     * @param set    the rest, as a layer
     */
    public record Pinned(Map<String, List<String>> pooled, VariantSource.Layer set) {

        /** {@link #pooled} written as {@code pool=value}, as a lone run takes its pins. */
        public List<String> written() {
            List<String> out = new ArrayList<>();
            pooled.forEach((pool, values) -> values.forEach(value -> out.add(pool + "=" + value)));
            return out;
        }
    }

    /**
     * Several runs' pins, split by row as {@link Pinned}: the ask the dealer deals, and each row's values set.
     *
     * @param ask  {@code ask} with only the pins a pool fills
     * @param sets each row's values set, by row index; a row with none is absent
     */
    public record SeveralPinned(SeveralAsk ask, Map<Integer, VariantSource.Layer> sets) {

        /** What row {@code index} sets: an empty layer when nothing. */
        public VariantSource.Layer set(int index) {
            return sets.getOrDefault(index, new VariantSource.Layer("pinned", Map.of()));
        }
    }

    /** A lone run's {@code pins} ({@code pool=value}, as {@code run_bot} takes them) split by {@link Pinned}. */
    public static Pinned split(List<String> pins, PoolSources.Read read, BotMarks.Declared declared) {
        return split(SeveralAsk.pinned(1, SeveralAsk.How.START, pins).pins().getOrDefault(0, Map.of()), read,
                declared);
    }

    /** {@code ask}'s pins split row by row, as {@link #split(List, PoolSources.Read, BotMarks.Declared)}. */
    public static SeveralPinned split(SeveralAsk ask, PoolSources.Read read, BotMarks.Declared declared) {
        Map<Integer, Map<String, List<String>>> pooled = new LinkedHashMap<>();
        Map<Integer, VariantSource.Layer> sets = new LinkedHashMap<>();
        ask.pins().forEach((row, pins) -> {
            Pinned pinned = split(pins, read, declared);
            if (!pinned.pooled().isEmpty()) pooled.put(row, pinned.pooled());
            if (!pinned.set().bodies().isEmpty()) sets.put(row, pinned.set());
        });
        return new SeveralPinned(new SeveralAsk(ask.runs(), ask.how(), pooled), sets);
    }

    private static Pinned split(Map<String, List<String>> pins, PoolSources.Read read, BotMarks.Declared declared) {
        Set<String> pools = new LinkedHashSet<>();
        read.pools().forEach(pool -> pools.add(pool.parameter()));
        // A parameter a pool fills is that pool's to deal, however the pin spells it.
        Map<ParamKey, String> filled = new LinkedHashMap<>();
        read.targets().forEach((pool, target) -> filledBy(target, declared)
                .ifPresent(key -> filled.put(key, pool)));
        read.spread().forEach((pool, targets) -> targets.forEach(target -> filledBy(target, declared)
                .ifPresent(key -> filled.put(key, pool))));
        Map<String, List<String>> pooled = new LinkedHashMap<>();
        Map<ParamKey, String> bodies = new LinkedHashMap<>();
        pins.forEach((key, values) -> {
            Optional<ParamDeclaration> named = pools.contains(key) ? Optional.empty() : declaredBy(key, declared);
            if (named.isEmpty()) {
                pooled.put(key, values);
                return;
            }
            String pool = filled.get(named.get().key());
            if (pool != null) {
                throw new IllegalArgumentException(key + " is filled by the pool " + pool + ": pin that pool.");
            }
            if (values.size() != 1) {
                throw new IllegalArgumentException(key + " is pinned once, not " + values.size() + " times.");
            }
            bodies.put(named.get().key(), values.getFirst());
        });
        return new Pinned(pooled, new VariantSource.Layer("pinned", bodies));
    }

    /** The id of the parameter a pool fills by {@code target}; empty when it has none. */
    private static Optional<ParamKey> filledBy(PoolSources.Target target, BotMarks.Declared declared) {
        return GroupName.ofBinaryName(target.owner()).flatMap(group -> declared.at(group, target.method()))
                .map(ParamDeclaration::key);
    }

    /**
     * The parameter {@code key} names, spelled as a plugin's pool is: its marker's binary name, its id enum, its id
     * ({@code com.botmaker.sdk.api.values.SdkValue$Id.PLAN}).
     */
    static Optional<ParamDeclaration> declaredBy(String key, BotMarks.Declared declared) {
        int dot = key.lastIndexOf('.');
        int nested = dot < 0 ? -1 : key.lastIndexOf('$', dot);
        if (nested < 0) return Optional.empty();
        String marker = key.substring(0, nested).replace('$', '.');
        String id = key.substring(dot + 1);
        return declared.parameters().stream()
                .filter(each -> each.key().id().equals(id) && each.marker().equals(marker)).findFirst();
    }

    /**
     * Keeps a run's change of the parameter {@code key} in the bot's values on this PC: {@code java} its new value,
     * empty its forget. The bot's folder is not touched.
     *
     * <p>A fact (its group in {@code facts}, the run's {@link Start#facts}) is kept in its scope's folder of its
     * owner's {@link FactStore} with its read time {@code at}, uncommitted until the run's end; its forget makes it
     * unknown again. Any other parameter is one commit labelled {@code label}, and its forget puts back the value the
     * run started with ({@code started}, the values on this PC then), not the author's default: that is the run's
     * starting value.
     *
     * @return empty when kept, else why not
     */
    public static Optional<String> keep(ProjectConfig config, BotMarks.Declared declared, Map<ParamKey, String> started,
                                        Map<GroupName, FactScope> facts, ParamKey key, String java, Instant at,
                                        String label) {
        return keep(config, declared, started, facts, Optional.empty(), key, java, at, label);
    }

    /**
     * {@link #keep(ProjectConfig, BotMarks.Declared, Map, Map, ParamKey, String, Instant, String)} of a run of the
     * identity whose folder is {@code identity} ({@link Start#identity}): a change of a parameter that identity has an
     * edit of goes to that edit, so its next run starts on it; any other to this PC's values.
     */
    public static Optional<String> keep(ProjectConfig config, BotMarks.Declared declared, Map<ParamKey, String> started,
                                        Map<GroupName, FactScope> facts, Optional<String> identity, ParamKey key,
                                        String java, Instant at, String label) {
        Optional<ParamDeclaration> parameter = declared.of(key);
        if (parameter.isEmpty()) return Optional.of("the bot declares no parameter " + key + " now");
        FactScope scope = facts.get(parameter.get().group());
        if (scope != null) {
            FactStore store = store(config, scope.owner());
            return java.isEmpty() ? store.forget(scope, key, at) : store.keep(scope, parameter.get(), java, at);
        }
        Optional<BotValues> values = values(config);
        if (values.isEmpty()) return Optional.of("the bot's pom names no coordinate, so it keeps no values on this PC");
        BotValues target = identity.map(folder -> values.get().identity(folder))
                .filter(mine -> mine.body(key).isPresent()).orElse(values.get());
        if (!java.isEmpty()) return target.write(parameter.get(), java, label);
        String before = started.get(key);
        return before == null ? target.forget(key, label) : target.write(parameter.get(), before, label);
    }

    /**
     * What one run keeps, from its start to its end: its changes through {@link #keep}, its facts in their scopes
     * ({@code facts}, the run's {@link Start#facts}), each scope it wrote committed at its {@link #ended}.
     */
    public static final class Kept {
        private final ProjectConfig config;
        private final Map<GroupName, FactScope> facts;
        private final boolean factsOnly;
        private final Optional<String> identity;
        private final Set<FactScope> written = ConcurrentHashMap.newKeySet();
        /** The scope each fact the run kept went to, by its key. */
        private final Map<ParamKey, FactScope> scopes = new ConcurrentHashMap<>();

        private Kept(ProjectConfig config, Map<GroupName, FactScope> facts, boolean factsOnly,
                     Optional<String> identity) {
            this.config = config;
            this.facts = Map.copyOf(facts);
            this.factsOnly = factsOnly;
            this.identity = identity;
        }

        /** A run that keeps every change: the open bot's runs. */
        public static Kept all(ProjectConfig config, Map<GroupName, FactScope> facts) {
            return all(config, facts, Optional.empty());
        }

        /**
         * A run of the identity whose folder is {@code identity} that keeps every change, a change of a parameter the
         * identity has an edit of going to that edit.
         */
        public static Kept all(ProjectConfig config, Map<GroupName, FactScope> facts, Optional<String> identity) {
            return new Kept(config, facts, false, identity);
        }

        /** A run that keeps only its facts, its other changes lasting the run: a called run. */
        public static Kept factsOnly(ProjectConfig config, Map<GroupName, FactScope> facts) {
            return new Kept(config, facts, true, Optional.empty());
        }

        /** {@link RunVariants#keep} of one change, refused when it is not a fact and this run keeps only facts. */
        public Optional<String> keep(BotMarks.Declared declared, Map<ParamKey, String> started, ParamKey key,
                                     String java, Instant at, String label) {
            Optional<FactScope> scope = declared.of(key).map(each -> facts.get(each.group()));
            if (scope.isEmpty() && factsOnly) return Optional.of("this run keeps no change for the next runs");
            scope.ifPresent(written::add);
            Optional<String> why = RunVariants.keep(config, declared, started, facts, identity, key, java, at, label);
            // A shared reading is another run's to hear only when it is the one stored: an older one lost to a newer.
            scopes.remove(key);
            if (why.isEmpty() && scope.isPresent()
                    && FactStore.of(HostFolders.root(), scope.get().owner()).newest(scope.get(), key, at)) {
                scopes.put(key, scope.get());
            }
            return why;
        }

        /** The shared scopes the run reads facts in: what another live run keeps there is pushed to it. */
        public Set<FactScope> shared() {
            Set<FactScope> out = new LinkedHashSet<>();
            for (FactScope scope : facts.values()) if (!scope.owned()) out.add(scope);
            return out;
        }

        /**
         * The shared scope the run's last {@link #keep} of {@code key} stored its reading in; empty for any other
         * parameter, and for a reading a newer one won over.
         */
        public Optional<FactScope> sharedOf(ParamKey key) {
            return Optional.ofNullable(scopes.get(key)).filter(scope -> !scope.owned());
        }

        /** The run ended: each scope it wrote facts in is committed, that folder only, as {@code label}. */
        public void ended(String label) {
            for (FactScope scope : List.copyOf(written)) {
                written.remove(scope);
                FactStore.of(HostFolders.root(), scope.owner()).commit(scope.folder(), label)
                        .ifPresent(why -> System.err.println("[BotMaker] The run's facts are not committed: " + why));
            }
        }
    }

    /** The parameter a pool's {@code target} fills, read off the bot's bytecode as its group's binary name. */
    private static ParamKey key(PoolSources.Target target, BotMarks.Declared declared) throws IOException {
        Optional<ParamDeclaration> filled = GroupName.ofBinaryName(target.owner())
                .flatMap(group -> declared.at(group, target.method()));
        if (filled.isEmpty()) {
            throw new IOException(target.method() + "() of " + target.owner()
                    + " is filled by a pool, but it has no id: mark it in the Parameters window.");
        }
        return filled.get().key();
    }

    /** Whether the target returns a list: a pool that takes several fills it with them all. */
    private static boolean takesList(PoolSources.Target target) {
        return MethodTypeDesc.ofDescriptor(target.descriptor()).returnType().equals(LIST);
    }
}
