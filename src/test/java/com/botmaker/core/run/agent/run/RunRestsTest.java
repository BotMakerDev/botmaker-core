// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run.agent.run;

import com.botmaker.bot.keys.Key;
import com.botmaker.core.run.claims.RunRegistry;
import com.botmaker.core.run.claims.RunRegistry.Hold;
import com.botmaker.core.run.claims.RunRegistry.LiveRun;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RunRestsTest {

    /** An identity type, as a bot's author makes one. */
    public static final class Mail implements Key.Identity {
    }

    /** A group of the bot's parameters, in the order the host declares them. */
    public static final class Farm {
        public Key.Identity anyone() {
            return null;
        }

        public String name() {
            return "";
        }

        public Mail account() {
            return new Mail();
        }

        public Mail alt() {
            return new Mail();
        }
    }

    @TempDir
    Path dir;

    private static final String GROUP = Farm.class.getName();

    @Test
    void theIdentityIsTheFirstParameterOfAnIdentityClassAsTheHostDeclaresThem() {
        RunRegistry registry = new RunRegistry(dir, RunRegistry.Alive.PROCESSES);
        Hold mail = Hold.plugin("g:sdk", "type:" + Mail.class.getName(), "Mail.of(\"m\")");
        assertTrue(registry.hold(LiveRun.ofThisProcess("r1", "farm", List.of(mail))).isEmpty());
        ClassLoader loader = getClass().getClassLoader();
        // An interface type is no identity, as the host's key types skip it; alt comes after account.
        RunRests rests = new RunRests(registry, "r1",
                List.of(GROUP + "#anyone", GROUP + "#name", GROUP + "#account", GROUP + "#alt"), loader);

        assertEquals(Optional.empty(), rests.restIdentity(Duration.ofHours(3), "locked"));
        assertEquals(1, registry.rests().size());
        assertTrue(registry.rests().getFirst().rests(mail), "the type pool's hold of account's type");

        assertEquals(Optional.of("the bot has no parameter of an identity type"),
                new RunRests(registry, "r1", List.of(GROUP + "#name", "gone.Group#x"), loader)
                        .restIdentity(Duration.ofHours(3), "locked"));
        assertEquals(Optional.of("this run holds nothing a pool dealt for " + GROUP + "#account"),
                new RunRests(registry, "r2", List.of(GROUP + "#account"), loader)
                        .restIdentity(Duration.ofHours(3), "locked"), "a run that is not live holds nothing");
    }
}
