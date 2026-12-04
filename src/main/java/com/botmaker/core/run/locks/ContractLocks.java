// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run.locks;

import com.botmaker.plugin.api.run.Lock;
import com.botmaker.plugin.api.run.Scope;
import com.botmaker.plugin.api.run.ScopePart;

/**
 * A plugin's {@link Scope} and {@link Lock} as the host keeps them. Apart from {@link ScopeKey} and {@link TakenLock}:
 * those are read from the registry in a run's agent, whose bot may lack the contract, and Jackson's look at a record's
 * methods would load every type they name.
 */
public final class ContractLocks {

    private ContractLocks() {}

    /** {@code part} as the host keeps it: a key part still to be filled from the run. */
    public static ScopeKey.Part part(ScopePart part) {
        if (part.key().isPresent()) return ScopeKey.Part.key(part.key().get(), "");
        return new ScopeKey.Part(part.axisType().orElseThrow().getName(), part.axis().orElseThrow().name(),
                part.value());
    }

    /** {@code scope} as the host keeps it. */
    public static ScopeKey scope(Scope scope) {
        return new ScopeKey(scope.parts().stream().map(ContractLocks::part).toList());
    }

    /** {@code lock} as the host keeps it. */
    public static TakenLock lock(Lock lock) {
        return new TakenLock(scope(lock.scope()), lock.capacity());
    }
}
