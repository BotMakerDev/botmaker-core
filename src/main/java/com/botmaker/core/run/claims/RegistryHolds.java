// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run.claims;

import com.botmaker.core.plugin.PluginHost;
import com.botmaker.core.plugin.ProjectLiveRuns;
import com.botmaker.core.run.claims.RunRegistry.Hold;
import com.botmaker.core.run.claims.RunRegistry.LiveRun;
import com.botmaker.core.run.locks.ContractLocks;
import com.botmaker.core.run.locks.TakenLock;
import com.botmaker.java.grammar.JavaValue;
import com.botmaker.java.grammar.ValueGrammar;
import com.botmaker.plugin.api.StudioServices;
import com.botmaker.plugin.api.run.LiveRuns;
import com.botmaker.plugin.api.run.Lock;
import com.botmaker.plugin.api.run.PluginPool;
import com.botmaker.plugin.api.source.ManagedParam;
import com.botmaker.plugin.host.LoadedPlugin;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * The host's {@link LiveRuns} (spec {@code 2026-11-15-run-claims-design.md} §4): setup work holds a pooled value in
 * the registry of live runs as a run of this process would, under the plugin whose pool fills the parameter and as
 * {@link PoolSources} writes the element, with the locks the pool says a run dealt it holds (2026-12-04), so a dealing
 * finds it held and a run's own lock on it is refused. The hold is freed when it is closed, or when this process ends.
 */
public final class RegistryHolds implements ProjectLiveRuns {

    /**
     * The plugin whose pool fills a parameter.
     *
     * @param pool its pool, asked what a holder of a value locks
     */
    public record Owner(String coordinate, PluginPool<?> pool) {

        public Owner {
            Objects.requireNonNull(coordinate, "coordinate");
            Objects.requireNonNull(pool, "pool");
        }
    }

    private final RunRegistry registry;
    private final Supplier<ValueGrammar> grammar;
    private final Function<String, Optional<Owner>> owner;
    private final StudioServices services;

    /**
     * @param owner    by a parameter's managed id, the plugin whose pool fills it; empty when none does, and the hold
     *                 then holds nothing
     * @param services what a pool's claiming is asked with; null asks none, and a hold then takes no lock
     */
    public RegistryHolds(RunRegistry registry, Supplier<ValueGrammar> grammar,
                         Function<String, Optional<Owner>> owner, StudioServices services) {
        this.registry = registry;
        this.grammar = grammar;
        this.owner = owner;
        this.services = services;
    }

    /** Over this PC's registry and the bound plugins' pools and grammar, asking no pool what it locks. */
    public static RegistryHolds ofThisPc() {
        return new RegistryHolds(RunRegistry.ofThisPc(), PluginHost::grammar, RegistryHolds::pooledBy, null);
    }

    /** These holds, a pool's claiming asked with {@code services}: a project's. */
    @Override
    public RegistryHolds servedBy(StudioServices services) {
        return new RegistryHolds(registry, grammar, owner, services);
    }

    @Override
    public <T> Held hold(ManagedParam<T> parameter, T value, String by) throws Taken {
        // No bound plugin's pool fills it (no bot is open here): this process deals it nothing, and holds nothing.
        Optional<Owner> pooled = owner.apply(parameter.id());
        if (pooled.isEmpty()) return () -> {};
        String coordinate = pooled.get().coordinate();
        JavaValue written = grammar.get().spell(parameter.form(), value).orElseThrow(() ->
                new IllegalArgumentException("The host cannot write " + value + " for " + parameter.id()));
        String element;
        try {
            element = Canonical.of(written);
        } catch (Canonical.Unwritten e) {
            throw new IllegalArgumentException("No run can be given " + value + " for " + parameter.id(), e);
        }
        String runId = RunRegistry.newRunId();
        String who = by == null || by.isBlank() ? "setup work" : by.strip();
        Optional<RunRegistry.Conflict> conflict = registry.hold(LiveRun.ofThisProcess(runId, who,
                List.of(Hold.plugin(coordinate, parameter.id(), element)), locks(pooled.get().pool(), value)));
        if (conflict.isPresent()) throw new Taken(conflict.get().words());
        AtomicBoolean open = new AtomicBoolean(true);
        return () -> {
            if (open.getAndSet(false)) registry.release(runId);
        };
    }

    /** What a run dealt {@code value} from {@code pool} locks; none without services or of another type. */
    private List<TakenLock> locks(PluginPool<?> pool, Object value) {
        if (services == null || !pool.type().isInstance(value)) return List.of();
        return locksOf(pool, value).stream().map(ContractLocks::lock).toList();
    }

    private <T> List<Lock> locksOf(PluginPool<T> pool, Object value) {
        return pool.locksWith(pool.type().cast(value), services);
    }

    /** The bound plugin whose pool fills the parameter {@code id}, the first in the host's order. */
    private static Optional<Owner> pooledBy(String id) {
        for (LoadedPlugin plugin : PluginHost.plugins()) {
            List<PluginPool<?>> pools = plugin.plugin().pools();
            if (pools == null) continue;
            for (PluginPool<?> pool : pools) {
                if (pool.parameter().filter(filled -> filled.id().equals(id)).isPresent()) {
                    return Optional.of(new Owner(plugin.coordinate().toString(), pool));
                }
            }
        }
        return Optional.empty();
    }
}
