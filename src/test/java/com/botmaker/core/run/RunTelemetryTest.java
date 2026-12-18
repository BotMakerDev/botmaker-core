// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
package com.botmaker.core.run;

import com.botmaker.bot.Coordinate;
import com.botmaker.bot.params.ParamKey;
import com.botmaker.core.event.CoreEvent;
import com.botmaker.core.run.agent.run.RunKept;
import com.botmaker.core.run.agent.run.RunPushed;
import com.botmaker.core.run.claims.HeldRun;
import com.botmaker.core.run.claims.RunRegistry;
import com.botmaker.core.run.claims.StoredStatus;
import com.botmaker.core.run.values.FactScope;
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
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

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
        public void frame(String runId, boolean lone, byte[] payload) {
            relayed.add(payload);
        }
    };

    /**
     * A frame of one of several runs started at once goes out with its run's id and not as the lone run's, so only a
     * watch of that run shows it; its trace is not told (2026-12-15).
     */
    @Test
    void pooledFrameToldWithItsRunId() throws IOException {
        RunRegistry registry = new RunRegistry(dir, RunRegistry.Alive.PROCESSES);
        HeldRun held = HeldRun.open(registry, "Farm").orElseThrow();
        RunTelemetry.Relay relay = new RunTelemetry.Relay(Optional.of(held));
        RunTelemetry.Listener pooled = RunTelemetry.pooled(RunTelemetry.told(told::add));

        RunTelemetry.publish(told::add, pooled, relay, frameOf(new TelemetryEvent.Step("Collect", "", 3)));
        pooled.trace(new TraceLine(Instant.EPOCH, TraceLine.Level.INFO, "Bot", "hidden", 1, "", "", "",
                OptionalInt.empty(), Optional.empty()));

        assertEquals(1, told.size(), "the frame only, no trace line");
        CoreEvent.RunFrame frame = (CoreEvent.RunFrame) told.getFirst();
        assertEquals(held.runId(), frame.runId());
        assertFalse(frame.lone());
        held.close();
    }

    /** The project's one run's frame is told as the lone run's, with its id. */
    @Test
    void loneFrameToldAsLone() throws IOException {
        RunTelemetry.publish(told::add, RunTelemetry.told(told::add), new RunTelemetry.Relay(Optional.empty()),
                frameOf(new TelemetryEvent.Step("Collect", "", 3)));
        CoreEvent.RunFrame frame = (CoreEvent.RunFrame) told.getFirst();
        assertEquals("", frame.runId());
        assertTrue(frame.lone());
    }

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

    /** A question the run answered in its own window is answered for every client. */
    @Test
    void anAnswerFromTheRunClosesItsAsk() throws IOException {
        RunTelemetry.Relay relay = new RunTelemetry.Relay(Optional.empty());
        RunTelemetry.publish(told::add, listener, relay, frameOf(new TelemetryEvent.Answer(7, "1,0")));

        assertEquals(List.of(new CoreEvent.InputAnswered(7)), told);
    }

    /** A shared reading one run keeps is pushed to each other live run of its scope, never to one of another scope. */
    @Test
    void sharedReadingPushedToOtherRunsOfScope() throws Exception {
        RunTelemetry.Relay writer = hearing(MARKET);
        RunTelemetry.Relay other = hearing(MARKET);
        RunTelemetry.Relay elsewhere = hearing(new FactScope(OWNER, "b".repeat(24), false));
        try {
            RunKept.Change change = keptBy(writer);

            assertEquals(List.of(change), other.pushed());
            assertEquals(List.of(), elsewhere.pushed());
        } finally {
            for (RunTelemetry.Relay each : List.of(writer, other, elsewhere)) RunTelemetry.unheard(each);
        }
    }

    /** The run that kept a reading is not told it back. */
    @Test
    void notToItsWriter() throws Exception {
        RunTelemetry.Relay writer = hearing(MARKET);
        try {
            keptBy(writer);

            assertEquals(List.of(), writer.pushed());
        } finally {
            RunTelemetry.unheard(writer);
        }
    }

    /** A second reading of one fact waiting for the run replaces the first: the newest wins there too. */
    @Test
    void aWaitingReadingIsReplacedByTheNext() {
        RunTelemetry.Relay relay = hearing(MARKET);
        try {
            relay.push(RunKept.Change.of(PRICE, "3", 1_000));
            relay.push(RunKept.Change.of(PRICE, "4", 2_000));
            relay.push(RunKept.Change.of(PRICE, "2", 1_500));

            assertEquals(List.of(RunKept.Change.of(PRICE, "4", 2_000)), relay.pushed(), "by read time, not arrival");
        } finally {
            RunTelemetry.unheard(relay);
        }
    }

    /** A run's wait is answered at once by the readings waiting for it; with none, the wait is held for the next one. */
    @Test
    void aWaitTakesWhatWaits() throws IOException {
        RunTelemetry.Relay relay = hearing(MARKET);
        try {
            relay.push(RunKept.Change.of(PRICE, "3", 1_000));
            RunTelemetry.publish(told::add, listener, relay, frameOf(new TelemetryEvent.Ask(2, RunPushed.KIND, "",
                    List.of(), -1)));

            // No channel to answer on: what was taken is kept for the next wait.
            assertEquals(List.of(RunKept.Change.of(PRICE, "3", 1_000)), relay.pushed());
            assertEquals(List.of(), told, "a wait for readings is never a client's");
        } finally {
            RunTelemetry.unheard(relay);
        }
    }

    /** What the core answers a run's wait is what the run reads back. */
    @Test
    void pushedReadingsCrossAsJson() throws IOException {
        List<RunKept.Change> changes = List.of(RunKept.Change.of(PRICE, "4", 2_000));

        assertEquals(changes, RunPushed.read(RunPushed.json(changes)));
    }

    private static final Coordinate OWNER =Coordinate.of("com.example", "market");
    private static final FactScope MARKET = new FactScope(OWNER, "a".repeat(24), false);
    private static final ParamKey PRICE = new ParamKey(OWNER, "PRICE");

    /** Counted down by each relay's keeper at its run's end. */
    private final Map<RunTelemetry.Relay, CountDownLatch> ends = new ConcurrentHashMap<>();

    /** A live run's relay that hears {@code scope} and keeps each change there. */
    private RunTelemetry.Relay hearing(FactScope scope) {
        CountDownLatch ended = new CountDownLatch(1);
        RunTelemetry.Relay relay = new RunTelemetry.Relay(Optional.empty(), CallHost.NONE, RunTelemetry.Keeper.of(
                change -> Optional.empty(), ended::countDown, Set.of(scope), key -> Optional.of(scope)));
        ends.put(relay, ended);
        RunTelemetry.heard(relay);
        return relay;
    }

    /** The change of {@link #PRICE} {@code writer}'s run kept, once its keeping thread is done. */
    private RunKept.Change keptBy(RunTelemetry.Relay writer) throws Exception {
        RunKept.Change change = RunKept.Change.of(PRICE, "7", 5_000);
        RunTelemetry.publish(told::add, listener, writer, frameOf(new TelemetryEvent.Ask(1, RunKept.KIND,
                change.json(), List.of(), -1)));
        writer.end();
        assertTrue(ends.get(writer).await(5, TimeUnit.SECONDS));
        assertEquals(List.of(), told, "a kept change is never a client's");
        return change;
    }

    private static byte[] frameOf(TelemetryEvent event) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        TelemetryFrame.write(new DataOutputStream(bytes), event);
        return bytes.toByteArray();
    }
}
