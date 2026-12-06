// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.assist;

import com.botmaker.core.run.claims.RunRegistry;
import com.botmaker.core.run.claims.RunRegistry.Hold;
import com.botmaker.core.run.claims.RunRegistry.LiveRun;
import com.botmaker.plugin.api.assist.AgentReply;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RestToolsTest {

    private static final String ACCOUNT = "type:com.bot.GoogleAccount";

    @TempDir
    Path dir;

    private static String text(AgentReply reply) {
        return reply.parts().getFirst().text();
    }

    @Test
    void listMasksAnAddressAndClearEndsTheRestItNames() {
        RunRegistry registry = new RunRegistry(dir, RunRegistry.Alive.PROCESSES);
        Hold account = Hold.plugin("g:sdk", ACCOUNT, "GoogleAccount.of(\"jane.doe@example.com\")");
        assertTrue(registry.hold(LiveRun.ofThisProcess("r1", "GoogleSignIn", List.of(account))).isEmpty());
        RunRegistry.Rest rest = registry.rest("r1", List.of(ACCOUNT), Instant.now().plus(Duration.ofHours(3)),
                "Google locked its phone prompt").getFirst();
        var tool = RestTools.tool(registry);

        String listed = text(tool.invoke(Map.of("action", "list"), null));
        assertTrue(listed.startsWith(rest.id() + "  GoogleSignIn  GoogleAccount.of(\"j…@example.com\") rests until "),
                listed);
        assertFalse(listed.contains("jane"), listed);
        assertTrue(listed.endsWith(": Google locked its phone prompt"), listed);

        AgentReply unknown = tool.invoke(Map.of("action", "clear", "id", "nope"), null);
        assertTrue(unknown.isRefused());
        assertEquals("REFUSED: no rest nope; list names them", text(unknown));

        assertTrue(text(tool.invoke(Map.of("action", "clear", "id", rest.id()), null)).startsWith("Ended:\n"));
        assertEquals("Nothing rests.", text(tool.invoke(Map.of("action", "list"), null)));
        assertTrue(tool.invoke(Map.of("action", "clear"), null).isRefused(), "nothing left to clear");
    }
}
