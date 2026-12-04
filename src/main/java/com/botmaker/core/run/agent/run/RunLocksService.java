// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run.agent.run;

import com.botmaker.core.run.claims.RunRegistry;
import com.botmaker.core.run.locks.ContractLocks;
import com.botmaker.core.run.locks.LockRegistry;
import com.botmaker.core.run.locks.TakenLock;
import com.botmaker.plugin.api.run.Lock;
import com.botmaker.plugin.api.run.RunLocks;

import java.util.List;

/**
 * The {@link RunLocks} of one of several runs (2026-12-04): a plugin's lock taken while the run goes, counted with
 * every live run's of this PC, and freed with this run's process. A registry that cannot be read refuses the lock:
 * granting it could put more runs on it than it allows.
 */
final class RunLocksService implements RunLocks.Service {

    private final LockRegistry locks;
    private final String runId;

    private RunLocksService(RunRegistry registry, String runId) {
        this.locks = new LockRegistry(registry);
        this.runId = runId;
    }

    /**
     * Serves {@code runId}'s locks. Here, not in {@link AgentRun}: verifying a call that passes this class as a
     * {@link RunLocks.Service} loads the contract, which a bot naming no plugin does not have.
     */
    static void serve(RunRegistry registry, String runId) {
        RunLocks.serve(new RunLocksService(registry, runId));
    }

    @Override
    public boolean take(Lock lock) {
        TakenLock taken = ContractLocks.lock(lock);
        try {
            LockRegistry.Outcome outcome = locks.take(runId, List.of(taken));
            if (outcome instanceof LockRegistry.Busy busy) {
                System.err.println("[BotMaker] " + busy.words());
                return false;
            }
            return true;
        } catch (RuntimeException e) {
            System.err.println("[BotMaker] " + taken.words() + " is refused: the live runs could not be read: " + e);
            return false;
        }
    }

    @Override
    public void release(Lock lock) {
        TakenLock taken = ContractLocks.lock(lock);
        try {
            locks.release(runId, taken);
        } catch (RuntimeException e) {
            // Freed anyway when this run's process ends.
            System.err.println("[BotMaker] " + taken.words() + " stays held until this run ends: " + e);
        }
    }
}
