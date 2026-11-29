// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.pilot;

import com.botmaker.core.event.CoreEvent;
import com.botmaker.core.run.claims.StoredStatus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What the phone is told of each run's status and question (2026-11-29). */
class PilotStatusesTest {

    private static final String SDK = "com.github.BotMakerDev:botmaker-sdk";
    private static final String WEB = "com.github.acme:web-plugin";

    private static StoredStatus status(String headline, boolean waits, StoredStatus.Shot... pictures) {
        return new StoredStatus(headline, 0, 0, List.of(), List.of(pictures), waits, 1);
    }

    private static CoreEvent.InputAsked ask(long id, String runId) {
        return new CoreEvent.InputAsked(id, "text", "Code?", List.of(), 0, runId, "", null);
    }

    /** Review focus 2: two runs and two plugins of one run each keep their own card. */
    @Test
    void eachRunGetsItsOwnMessageWithEveryPluginsCard() {
        Map<String, String> made = new PilotStatuses().messages(
                List.of(new PilotRuns.Listed("r1", "Farm", 1), new PilotRuns.Listed("r2", "Farm", 2),
                        new PilotRuns.Listed("r3", "Farm", 3)), null,
                Map.of("r1", Map.of(SDK, status("Farming", false), WEB, status("Log in", true)),
                        "r2", Map.of(SDK, status("Code?", true))),
                Optional.empty(), List.of());

        assertEquals(List.of("r1", "r2"), List.copyOf(made.keySet()), "r3 tells nothing: no message");
        assertTrue(made.get("r1").contains("\"Farming\"") && made.get("r1").contains("\"Log in\""));
        assertFalse(made.get("r2").contains("Farming"));
    }

    @Test
    void anAskWithNoRunIdIsTheViewedRunsAndOneBeforeItsRunIsListedStillGoes() {
        Map<String, String> made = new PilotStatuses().messages(List.of(new PilotRuns.Listed("r1", "Farm", 1)), "r1",
                Map.of(), Optional.empty(), List.of(ask(1, ""), ask(2, "r9")));

        assertTrue(made.get("r1").contains("\"id\":1"));
        assertTrue(made.get("r9").contains("\"id\":2"), "r9 not listed yet: its ask still goes");

        Map<String, String> none = new PilotStatuses().messages(List.of(), null, Map.of(), Optional.empty(),
                List.of(ask(1, "")));
        assertTrue(none.get("").contains("\"id\":1"), "no run listed: the open project's own, under \"\"");
    }

    /** Review focus 3: a picture over the cap is never sent; the card goes without it. */
    @Test
    void aPictureOverTheCapOrMissingIsLeftOut(@TempDir Path folder) throws IOException {
        Files.write(folder.resolve("r1~big.png"), new byte[(int) PilotStatuses.PICTURE_MAX + 1]);
        Map<String, String> made = new PilotStatuses().messages(List.of(new PilotRuns.Listed("r1", "Farm", 1)), null,
                Map.of("r1", Map.of(SDK, status("Tap 64", true, new StoredStatus.Shot("r1~big.png", "")),
                        WEB, status("Gone", true, new StoredStatus.Shot("r1~swept.png", "")))),
                Optional.of(folder), List.of());

        assertFalse(made.get("r1").contains("\"data\""));
        assertTrue(made.get("r1").contains("\"Tap 64\"") && made.get("r1").contains("\"Gone\""));
    }

    /** A status told before its picture's file is written gets the picture on a later read. */
    @Test
    void aPictureNotYetWrittenIsReadOnceItIs(@TempDir Path folder) throws IOException {
        PilotStatuses statuses = new PilotStatuses();
        List<PilotRuns.Listed> live = List.of(new PilotRuns.Listed("r1", "Farm", 1));
        Map<String, Map<String, StoredStatus>> told =
                Map.of("r1", Map.of(SDK, status("Tap 64", true, new StoredStatus.Shot("r1~late.png", ""))));

        assertFalse(statuses.messages(live, null, told, Optional.of(folder), List.of()).get("r1").contains("\"data\""));
        Files.write(folder.resolve("r1~late.png"), new byte[] {(byte) 0x89, 0x50, 0x4E, 0x47});
        assertTrue(statuses.messages(live, null, told, Optional.of(folder), List.of()).get("r1").contains("\"data\""));
    }
}
