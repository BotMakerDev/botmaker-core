// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
package com.botmaker.core.run;

import com.botmaker.core.event.CoreEvent;
import com.botmaker.core.run.claims.HeldRun;
import com.botmaker.core.run.claims.RunRegistry;
import com.botmaker.core.run.claims.StoredStatus;
import com.botmaker.plugin.api.TraceLine;
import com.botmaker.shared.ipc.TelemetryEvent;
import com.botmaker.shared.ipc.TelemetryFrame;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RunTelemetryTest {

    private static final String SDK = "com.github.BotMakerDev:botmaker-sdk";
    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10, 1, 2, 3};

    @TempDir
    Path dir;

    private final List<CoreEvent> told = new ArrayList<>();
    private final List<byte[]> relayed = new ArrayList<>();
    private final RunTelemetry.Listener listener = new RunTelemetry.Listener() {
        @Override
        public void trace(TraceLine line) {
        }

        @Override
        public void frame(byte[] payload) {
            relayed.add(payload);
        }
    };

    /** A status is told stamped with the run's id, kept in its registry entry with its pictures, and never relayed. */
    @Test
    void aStatusIsToldStampedKeptAndNotRelayed() throws IOException {
        RunRegistry registry = new RunRegistry(dir, RunRegistry.Alive.PROCESSES);
        HeldRun held = HeldRun.open(registry, "Farm").orElseThrow();
        RunTelemetry.Relay relay = new RunTelemetry.Relay(Optional.of(held));

        RunTelemetry.publish(told::add, listener, relay, frameOf(new TelemetryEvent.Status(SDK,
                "Approve the sign-in: 64", 0, 0, List.of(), List.of(new TelemetryEvent.Status.Picture(PNG, "phone")),
                true)));
        RunTelemetry.publish(told::add, listener, relay, frameOf(new TelemetryEvent.Step("Collect", "", 3)));

        CoreEvent.RunStatus status = (CoreEvent.RunStatus) told.getFirst();
        assertEquals(held.runId(), status.runId());
        assertEquals(SDK, status.plugin());
        assertTrue(status.status().waits());
        StoredStatus.Shot shot = status.status().pictures().getFirst();
        Path file = shot.in(dir).orElseThrow();
        assertTrue(Files.isRegularFile(file), "the picture is a file beside the entry");
        assertEquals(status.status(), registry.live().getFirst().statuses().get(SDK));
        assertEquals(1, relayed.size(), "only the step is relayed");

        RunTelemetry.publish(told::add, listener, relay, frameOf(TelemetryEvent.Status.none(SDK)));
        assertTrue(((CoreEvent.RunStatus) told.getLast()).isNone());
        assertTrue(registry.live().getFirst().statuses().isEmpty(), "none clears the entry's status");
        assertFalse(Files.exists(file), "and its pictures");
        held.close();
    }

    /** An ask carries its plugin's last status as its card, and the run's id; an ask of no plugin carries none. */
    @Test
    void anAskCarriesItsPluginsCard() throws IOException {
        RunTelemetry.Relay relay = new RunTelemetry.Relay(Optional.empty());
        RunTelemetry.publish(told::add, listener, relay, frameOf(new TelemetryEvent.Status(SDK, "Pick the tiles",
                0, 0, List.of(), List.of(), true)));
        RunTelemetry.publish(told::add, listener, relay, frameOf(new TelemetryEvent.Ask(4, "text", "Pick the tiles",
                List.of(), -1, SDK)));
        RunTelemetry.publish(told::add, listener, relay, frameOf(new TelemetryEvent.Ask(5, "text", "Which ore?",
                List.of(), 12)));

        CoreEvent.InputAsked carded = (CoreEvent.InputAsked) told.get(1);
        assertEquals("", carded.runId(), "a run held nowhere has no id");
        assertEquals(SDK, carded.plugin());
        assertEquals("Pick the tiles", carded.card().headline());
        assertTrue(carded.carded());
        assertFalse(((CoreEvent.InputAsked) told.get(2)).carded());
    }

    private static byte[] frameOf(TelemetryEvent event) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        TelemetryFrame.write(new DataOutputStream(bytes), event);
        return bytes.toByteArray();
    }
}
