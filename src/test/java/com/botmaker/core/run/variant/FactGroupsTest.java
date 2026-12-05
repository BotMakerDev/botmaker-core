// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run.variant;

import com.botmaker.bot.Coordinate;
import com.botmaker.core.project.params.GroupName;
import com.botmaker.core.run.claims.PoolSources;
import com.botmaker.core.run.locks.ScopeKey;
import com.botmaker.core.run.locks.TakenLock;
import com.botmaker.core.run.values.FactScope;
import com.botmaker.core.run.values.ScopeHash;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Where a run keeps a group's facts, owned or shared (plan {@code 2026-12-04-params-variants.md} phase 5e). */
class FactGroupsTest {

    private static final GroupName PROGRESS = new GroupName(List.of("com", "bot", "params", "bot"), "Progress");
    private static final Coordinate BOT = Coordinate.of("com.example", "bot");
    private static final ScopeKey.Part WORLD = new ScopeKey.Part("com.sdk.GameAxis", "WORLD", "w1");
    private static final ScopeKey.Part ACCOUNT = ScopeKey.Part.key("com.bot.Account", "a1");
    private static final ScopeKey.Part DEVICE = ScopeKey.Part.key("com.bot.Device", "d1");

    @TempDir
    Path config;

    @Test
    void ownedWhenScopeHoldsTheSessionsLock() {
        ScopeHash hash = ScopeHash.of(config);
        PoolSources.Start run = new PoolSources.Start(new ScopeKey(List.of(WORLD, ACCOUNT, DEVICE)),
                List.of(new TakenLock(new ScopeKey(List.of(WORLD, ACCOUNT)), 1)));

        FactScope scope = scopes(Set.of("com.bot.Account"), run, hash);

        assertTrue(scope.owned());
        assertEquals(hash.of(new ScopeKey(List.of(WORLD, ACCOUNT))), scope.folder(), "a key it names not: left out");
    }

    @Test
    void sharedWhenTheSessionIsPerServerButFactsPerAccount() {
        ScopeHash hash = ScopeHash.of(config);
        // A session lock per world and account, a fact filed per world only: several accounts write it.
        PoolSources.Start run = new PoolSources.Start(new ScopeKey(List.of(WORLD, ACCOUNT)),
                List.of(new TakenLock(new ScopeKey(List.of(WORLD, ACCOUNT)), 1)));

        FactScope scope = scopes(Set.of(), run, hash);

        assertFalse(scope.owned());
        assertEquals(hash.of(new ScopeKey(List.of(WORLD))), scope.folder());
    }

    @Test
    void sharedWhenTheLockHoldsSeveral() {
        PoolSources.Start run = new PoolSources.Start(new ScopeKey(List.of(WORLD)),
                List.of(new TakenLock(new ScopeKey(List.of(WORLD)), 3)));

        assertFalse(scopes(Set.of(), run, ScopeHash.of(config)).owned());
    }

    /** {@code run}'s scope, its locks held. */
    private static FactScope scopes(Set<String> keys, PoolSources.Start run, ScopeHash hash) {
        return FactGroups.scopes(Map.of(PROGRESS, new FactGroups.Group(keys, BOT)), run.scope(), run.locks(), hash)
                .get(PROGRESS);
    }
}
