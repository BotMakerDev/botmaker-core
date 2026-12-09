// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run.claims;

import com.botmaker.core.run.locks.ContractLocks;
import com.botmaker.core.run.locks.RunKeys;
import com.botmaker.core.run.locks.ScopeKey;
import com.botmaker.core.run.locks.TakenLock;
import com.botmaker.java.grammar.JavaValue;
import com.botmaker.java.grammar.ValueGrammar;
import com.botmaker.java.index.PoolReader;
import com.botmaker.plugin.api.StudioServices;
import com.botmaker.plugin.api.run.PluginPool;
import com.botmaker.plugin.api.run.PoolOffer;
import com.botmaker.plugin.api.run.RunStart;
import com.botmaker.plugin.api.source.ManagedParam;

import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

/**
 * The pools a dealing reads (spec {@code 2026-11-15-run-claims-design.md} §2, §4): the plugins' first, each asked
 * for this PC's candidates now, then the bot's own as the grammar read them. Every element is {@link Canonical}'s
 * writing, so two that read the same are one, and the run's agent builds what was dealt from it.
 */
public final class PoolSources {

    private PoolSources() {}

    /** What a pool for a type is keyed by, before the type's binary name. */
    public static final String TYPE = "type:";

    /**
     * The bot's method a pool fills, which a run's agent rewrites to return what the run was dealt.
     *
     * @param owner      the method's class, its binary name
     * @param method     its name
     * @param descriptor its JVM descriptor, {@code ()Lcom/bot/GameAccount;}
     * @param pool       the {@code @Pools} method that fills it, {@code group#method}, which the agent builds again;
     *                   empty for a plugin's pool
     */
    public record Target(String owner, String method, String descriptor, String pool) {

        public Target {
            Objects.requireNonNull(owner, "owner");
            Objects.requireNonNull(method, "method");
            Objects.requireNonNull(descriptor, "descriptor");
            pool = pool == null ? "" : pool;
        }
    }

    /**
     * The pools to deal from.
     *
     * @param pools    in the order a row is dealt
     * @param targets  by each pool's parameter, the method it fills
     * @param warnings what several runs should be told: a pool that could not be read is dealt by nothing
     * @param spread   by a type pool's key ({@code type:<class>}), the bot's methods it fills, the row's first pick
     *                 into the first, and so on: each own parameter of the type a different element
     * @param lent     the keys of the pools whose pick is lent to every bot the run calls
     *                 ({@code PluginPool.lentToCalls}, 2026-12-09)
     */
    public record Read(List<Dealer.Source> pools, Map<String, Target> targets, List<String> warnings,
                       Map<String, List<Target>> spread, Function<Map<String, List<String>>, Start> starts,
                       Set<String> lent) {

        public Read {
            pools = List.copyOf(pools);
            targets = Map.copyOf(targets);
            warnings = List.copyOf(warnings);
            spread = Map.copyOf(spread);
            Objects.requireNonNull(starts, "starts");
            lent = Set.copyOf(lent);
        }

        /** Pools none of which is lent to a call. */
        public Read(List<Dealer.Source> pools, Map<String, Target> targets, List<String> warnings,
                    Map<String, List<Target>> spread, Function<Map<String, List<String>>, Start> starts) {
            this(pools, targets, warnings, spread, starts, Set.of());
        }

        /** Pools that each fill one method, no plugin saying what a run starts as. */
        public Read(List<Dealer.Source> pools, Map<String, Target> targets, List<String> warnings) {
            this(pools, targets, warnings, Map.of(), picks -> Start.NONE);
        }

        /**
         * What the plugins say of the run a row with {@code picks} starts (2026-12-04).
         *
         * @throws Dealer.Failed when a plugin's start step throws
         */
        public Start start(Map<String, List<String>> picks) {
            return starts.apply(picks);
        }
    }

    /**
     * What the plugins say of a run about to start, every plugin's in the host's order: its scope, the parts of
     * each, and the locks it holds for its whole life ({@code RunStart}).
     */
    public record Start(ScopeKey scope, List<TakenLock> locks) {

        /** Nothing said. */
        public static final Start NONE = new Start(ScopeKey.NONE, List.of());

        public Start {
            Objects.requireNonNull(scope, "scope");
            locks = List.copyOf(locks);
        }

        /**
         * This start for a run of {@code keys}: its scope with every key of the run, each lock's key parts filled from
         * them, and a lock naming a key the run has none of left out (spec § Worlds: a run lacking a key does not take
         * that session).
         */
        public Start filled(RunKeys keys) {
            List<TakenLock> taken = new ArrayList<>();
            for (TakenLock lock : locks) {
                lock.scope().filled(keys).ifPresent(scope -> taken.add(new TakenLock(scope, lock.capacity())));
            }
            return new Start(scope.with(keys), taken);
        }
    }

    /** What a plugin says of a run about to start, given what it was dealt: {@code StudioPlugin.runStarts}. */
    @FunctionalInterface
    public interface Starts {

        /** A plugin with no start step. */
        Starts NONE = (picks, services) -> List.of();

        List<RunStart> of(PluginPool.Picks picks, StudioServices services);
    }

    /** One plugin's pools and start step, as the host loaded it. */
    public record Declared(String coordinate, List<PluginPool<?>> pools, Starts starts) {

        public Declared {
            pools = List.copyOf(pools);
            Objects.requireNonNull(starts, "starts");
        }

        /** Pools with no start step. */
        public Declared(String coordinate, List<PluginPool<?>> pools) {
            this(coordinate, pools, Starts.NONE);
        }
    }

    /**
     * The plugins' pools then the bot's.
     *
     * @param plugins  each plugin's pools, a plugin after those it depends on
     * @param bound    the bot's method a plugin's parameter id is bound to; empty for a parameter the bot has no method
     *                 for (a conditional one whose condition does not hold), whose pool is left out of the row
     * @param ofType   the bot's own parameters a pool for a type fills ({@link BoundMethods#ofType}); none leaves the
     *                 pool out. A second pool of one type deals nothing: the first fills them all
     * @param bot      who the bot's own elements are held under
     * @param readings the bot's {@code @Pools} groups, read
     * @throws Dealer.Failed when a plugin throws, or gives a candidate the grammar cannot write
     */
    public static Read of(List<Declared> plugins, Function<String, Optional<Target>> bound,
                          Function<Class<?>, List<Target>> ofType, ValueGrammar grammar, StudioServices services,
                          String bot, List<PoolReader.Reading> readings) {
        List<Dealer.Source> pools = new ArrayList<>();
        Map<String, Target> targets = new LinkedHashMap<>();
        Map<String, List<Target>> spread = new LinkedHashMap<>();
        // By pool key, each element back to the plugin's own value: what a narrowing is handed.
        Map<String, Map<String, Object>> typed = new HashMap<>();
        Set<String> lent = new LinkedHashSet<>();
        for (Declared plugin : plugins) {
            for (PluginPool<?> pool : plugin.pools()) {
                if (pool.parameter().isEmpty()) {
                    // Never lent: a called bot's own parameters of the type are dealt by byType, each its own.
                    // A pool for a type (spec 2026-11-30-linked-parameters): one element for each own parameter of it,
                    // all held under the type, so no two of them, and no two runs, are dealt one element.
                    String key = TYPE + pool.type().getName();
                    List<Target> each = ofType.apply(pool.type());
                    if (each.isEmpty() || spread.containsKey(key)) continue;
                    String name = each.size() == 1 ? each.getFirst().method() : pool.type().getSimpleName();
                    Dealer.Source source = plugin(plugin.coordinate(), key, name, pool.type(), pool, grammar,
                            services, typed);
                    // Fewer candidates than parameters: the first ones are dealt, the rest keep their own value, so
                    // a row still deals (a book with no account offers only "none") and no element is dealt twice.
                    int take = Math.min(each.size(), source.elements().size());
                    if (take == 0) continue;
                    pools.add(take > 1 ? source.taking(take) : source);
                    spread.put(key, each.subList(0, take));
                    continue;
                }
                ManagedParam<?> parameter = pool.parameter().get();
                Optional<Target> method = bound.apply(parameter.id());
                if (method.isEmpty()) continue;
                pools.add(plugin(plugin.coordinate(), parameter.id(), method.get().method(), parameter.form(), pool,
                        grammar, services, typed));
                targets.put(parameter.id(), method.get());
                if (pool.isLentToCalls()) lent.add(parameter.id());
            }
        }
        Read own = ofBot(bot, readings);
        List<Target> filled = new ArrayList<>(targets.values());
        spread.values().forEach(filled::addAll);
        // One method dealt twice would be rewritten twice, with two values: the bot's pool gives way to the plugin's.
        for (Target mine : own.targets().values()) {
            for (Target theirs : filled) {
                if (mine.owner().equals(theirs.owner()) && mine.method().equals(theirs.method())) {
                    String type = mine.owner().substring(mine.owner().lastIndexOf('.') + 1);
                    throw new Dealer.Failed(bot, "fills " + type + "::" + mine.method()
                            + " from its own pool " + mine.pool() + ", which a plugin's pool already fills: remove "
                            + "the bot's pool", null);
                }
            }
        }
        pools.addAll(own.pools());
        targets.putAll(own.targets());
        return new Read(pools, targets, own.warnings(), spread, picks -> start(plugins, picks, typed, services), lent);
    }

    /**
     * What the plugins say of a lone run, dealt nothing: each start step asked with no pick (its key parts filled from
     * the run by {@link Start#filled}).
     *
     * @throws Dealer.Failed when a plugin throws, or two say two values on one axis
     */
    public static Start alone(List<Declared> plugins, StudioServices services) {
        return start(plugins, Map.of(), Map.of(), services);
    }

    /** Each plugin's start step asked with the row's {@code picks}, their scopes' parts and locks together. */
    private static Start start(List<Declared> plugins, Map<String, List<String>> picks,
                               Map<String, Map<String, Object>> typed, StudioServices services) {
        List<ScopeKey.Part> parts = new ArrayList<>();
        List<TakenLock> locks = new ArrayList<>();
        PluginPool.Picks given = picksOf(picks, typed);
        for (Declared plugin : plugins) {
            try {
                List<RunStart> said = plugin.starts().of(given, services);
                for (RunStart start : said == null ? List.<RunStart>of() : said) {
                    if (start == null) continue;
                    for (ScopeKey.Part part : ContractLocks.scope(start.scope()).parts()) {
                        // Two starts may both say an axis: once if they agree, refused if not.
                        if (parts.contains(part)) continue;
                        if (parts.stream().anyMatch(had -> had.axisType().equals(part.axisType())
                                && had.axis().equals(part.axis()))) {
                            throw new IllegalStateException("two values on " + part.axis());
                        }
                        parts.add(part);
                    }
                    start.locks().forEach(lock -> locks.add(ContractLocks.lock(lock)));
                }
            } catch (RuntimeException | LinkageError e) {
                throw new Dealer.Failed(plugin.coordinate(), "failed while saying what a run starts as", e);
            }
        }
        return new Start(new ScopeKey(parts), locks);
    }

    /**
     * The titles of what {@code plugins} offer for each of their pools {@code dealing} found too few elements in, the
     * likeliest first. Asking runs nothing; a plugin that throws while asked offers nothing.
     */
    public static List<String> offers(List<Declared> plugins, Dealer.Dealing dealing, StudioServices services) {
        List<String> titles = new ArrayList<>();
        for (Dealer.Reason reason : dealing.reasons()) {
            if (reason.kind() != Dealer.Reason.Kind.TOO_FEW || reason.count() < 1) continue;
            PluginPool.Shortfall shortfall = new PluginPool.Shortfall() {
                @Override
                public int asked() {
                    return dealing.asked();
                }

                @Override
                public int missing() {
                    return reason.count();
                }
            };
            for (Declared plugin : plugins) {
                for (PluginPool<?> pool : plugin.pools()) {
                    String key = pool.parameter().map(ManagedParam::id).orElse(TYPE + pool.type().getName());
                    if (!key.equals(reason.pool())) continue;
                    try {
                        for (PoolOffer offer : pool.offers(shortfall, services)) {
                            if (!titles.contains(offer.title())) titles.add(offer.title());
                        }
                    } catch (RuntimeException | LinkageError e) {
                        // Only an offer is lost: the start already said why fewer runs started.
                    }
                }
            }
        }
        return List.copyOf(titles);
    }

    /** The bot's own pools, in its groups' order; one that does not read is a warning and no pool. */
    public static Read ofBot(String bot, List<PoolReader.Reading> readings) {
        List<Dealer.Source> pools = new ArrayList<>();
        Map<String, Target> targets = new LinkedHashMap<>();
        List<String> warnings = new ArrayList<>();
        for (PoolReader.Reading reading : readings) {
            if (!reading.reads() || reading.fills().isEmpty()) {
                warnings.add(unread(reading, reading.problem()));
                continue;
            }
            List<String> elements;
            try {
                elements = reading.elements().stream().map(Canonical::of).toList();
            } catch (Canonical.Unwritten e) {
                warnings.add(unread(reading, e.getMessage()));
                continue;
            }
            PoolReader.Filled filled = reading.fills().get();
            String parameter = filled.owner() + "#" + filled.method();
            Dealer.Source pool = Dealer.Source.bot(bot, parameter, reading.method(), elements);
            if (reading.take() > 0) pool = pool.taking(reading.take());
            if (reading.each() > 1) pool = pool.sharedBy(reading.each());
            pools.add(reading.rotates() ? pool.rotating() : pool);
            targets.put(parameter, new Target(filled.owner(), filled.method(), filled.descriptor(),
                    reading.group() + "#" + reading.method()));
        }
        return new Read(pools, targets, warnings);
    }

    private static String unread(PoolReader.Reading reading, String why) {
        return reading.method() + "() could not be read (" + why + "); make sure the runs differ";
    }

    /**
     * A plugin's pool as the dealing reads it.
     *
     * @param key    what it is dealt and held under: its parameter's id, or {@code type:<class>} for a type's
     * @param method what its elements are called in a reason
     * @param form   the type the grammar writes each candidate as
     */
    private static <T> Dealer.Source plugin(String coordinate, String key, String method, Type form,
                                            PluginPool<T> pool, ValueGrammar grammar, StudioServices services,
                                            Map<String, Map<String, Object>> typed) {
        Map<String, T> values = new LinkedHashMap<>();
        List<T> candidates;
        try {
            candidates = pool.candidates(services);
        } catch (RuntimeException | LinkageError e) {
            throw new Dealer.Failed(coordinate, "failed while giving the candidates of " + method, e);
        }
        for (T candidate : candidates) {
            JavaValue written = grammar.spell(form, candidate).orElseThrow(() -> new Dealer.Failed(
                    coordinate, "gave a candidate of " + method + " the host cannot write", null));
            String element;
            try {
                element = Canonical.of(written);
            } catch (Canonical.Unwritten e) {
                throw new Dealer.Failed(coordinate, "gave a candidate of " + method + " no run can be given", e);
            }
            values.putIfAbsent(element, candidate);
        }
        typed.put(key, Map.copyOf(values));
        // What the plugin lets several runs hold at once (PluginPool.sharing), by element; one run each otherwise.
        Map<String, Integer> shares = new HashMap<>();
        values.forEach((element, candidate) -> {
            int share = pool.sharedBy(candidate);
            if (share > 1) shares.put(element, share);
        });
        // What a run dealt each element holds beside it (PluginPool.claiming): a desktop's taken-over mouse.
        Map<String, List<TakenLock>> locks = new HashMap<>();
        values.forEach((element, candidate) -> {
            List<TakenLock> held;
            try {
                held = pool.locksWith(candidate, services).stream().map(ContractLocks::lock).toList();
            } catch (RuntimeException | LinkageError e) {
                throw new Dealer.Failed(coordinate, "failed while giving what a run of " + method + " locks", e);
            }
            if (!held.isEmpty()) locks.put(element, held);
        });
        Dealer.Narrowing narrowing = (free, picks) -> {
            List<T> given = free.stream().map(values::get).toList();
            List<T> left = pool.left(given, picksOf(picks, typed), services);
            return free.stream().filter(element -> left.contains(values.get(element))).toList();
        };
        // What the plugin says about a row dealt an element (PluginPool.noting), shown on it with ⚠.
        Dealer.Noting noting = (element, picks) -> {
            T candidate = values.get(element);
            return candidate == null ? Optional.empty() : pool.noteOn(candidate, picksOf(picks, typed), services);
        };
        return Dealer.Source.plugin(coordinate, key, method, List.copyOf(values.keySet()))
                .narrowedBy(narrowing).sharedBy(shares).locking(locks).noting(noting);
    }

    /** The row's picks as a plugin reads them: its own parameters' and other plugins', each its typed value. */
    private static PluginPool.Picks picksOf(Map<String, List<String>> picks, Map<String, Map<String, Object>> typed) {
        return new PluginPool.Picks() {
            @Override
            public <V> Optional<V> of(ManagedParam<V> parameter) {
                List<String> pick = parameter == null ? null : picks.get(parameter.id());
                if (pick == null || pick.isEmpty()) return Optional.empty();
                Object value = typed.getOrDefault(parameter.id(), Map.of()).get(pick.getFirst());
                return Optional.ofNullable(parameter.cast(value));
            }
        };
    }
}
