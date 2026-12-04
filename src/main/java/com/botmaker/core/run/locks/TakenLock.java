// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run.locks;

import java.util.Objects;

/**
 * A plugin's {@code Lock} as the host keeps it ({@link ContractLocks#lock}) in the registry of live runs: its scope by
 * {@link ScopeKey} and its capacity. Two of one scope are one lock, whatever capacity each says; the least of them is the limit.
 *
 * @param scope    what it locks
 * @param capacity how many live runs may hold it at once, at least one
 */
public record TakenLock(ScopeKey scope, int capacity) {

    public TakenLock {
        Objects.requireNonNull(scope, "scope");
        if (scope.isEmpty()) throw new IllegalArgumentException("A lock's scope has a part");
        if (capacity < 1) throw new IllegalArgumentException("A lock's capacity " + capacity + " is under one");
    }

    /** Whether {@code other} locks the same scope, whatever its capacity. */
    public boolean sameScope(TakenLock other) {
        return scope.equals(other.scope);
    }

    /** In words for a refusal. */
    public String words() {
        return scope.words();
    }
}
