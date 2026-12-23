// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.pilot;

import com.botmaker.bot.Coordinate;
import com.botmaker.bot.params.ParamKey;
import com.botmaker.core.event.CoreEvent;
import com.botmaker.core.pilot.PilotMessages.PickerState;
import com.botmaker.core.pilot.PilotMessages.RunState;
import com.botmaker.core.run.claims.StoredStatus;
import com.botmaker.plugin.api.TraceLine;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * The host's half of the pilot wire contract. The pilot web app's {@code types.ts} names every field of every
 * message; this side writes records, and without this test the only thing claiming the two agree would be a
 * javadoc sentence.
 *
 * <p>Both halves read the <em>same</em> corpus — {@code pilot-wire/wire-golden.json} here,
 * {@code web/src/wire-golden.json} in the pilot repo — and both assert its SHA-256. Neither test can see
 * the other's repo, but the digest means neither copy can move alone: change the wire on one side and the
 * other side goes red until it is changed too.
 *
 * <p>The corpus's {@code telemetry.} cases are what a plugin draws over the picture
 * ({@link com.botmaker.plugin.api.run.RunView#overlay}), so the plugin that writes them asserts them.
 */
class TelemetryWireContractTest {

    private static final String GOLDEN = "/pilot-wire/wire-golden.json";

    /** The cases a plugin writes. */
    private static final String PLUGINS = "telemetry.";

    /**
     * The corpus, byte for byte. Update this together with {@code GOLDEN_SHA256} in the pilot repo's
     * {@code wire.test.ts} — and with the copy of the file itself, which must stay byte-identical.
     */
    private static final String GOLDEN_SHA256 = "c5865c02ce5e1c5cb18ec5bbd90b3b26cc6921aab9b4816033d388b13e5dcbac";

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final JsonNode CORPUS = corpus();

    /** Every case this class asserted, so a case added to the corpus and never wired up fails the build. */
    private static final Set<String> COVERED = new HashSet<>();

    // --- The corpus, message by message ---

    @Test
    void aTraceLineCarriesWhenHowSeriousWhatWroteItWhatItSaidAndHowOften() {
        // The source line, the writer and the region stay on the host: a phone's log drawer shows the words.
        assertWire("trace.debug", PilotMessages.traceJson(new TraceLine(
                Instant.ofEpochMilli(1_700_000_000_123L), TraceLine.Level.DEBUG, "Vision", "find ore → (150,80)", 3,
                "com.botmaker.sdk.api.vision.ImageFinder", "find", "com.example.Collect", OptionalInt.of(12),
                Optional.of(new TraceLine.Region(150, 80, 32, 24)))));
    }

    @Test
    void aTraceLineOfALevelTheHostDidNotKnowGoesOutWithAnEmptyLevel() {
        assertWire("trace.unknown", PilotMessages.traceJson(new TraceLine(
                Instant.EPOCH, TraceLine.Level.UNKNOWN, "", "a line from a newer bot", 1, "", "", "",
                OptionalInt.empty(), Optional.empty())));
    }

    @Test
    void theRunStateMessageCarriesTheStateAndWhetherInputStaysOffTheHostsCursor() {
        assertWire("state.running.background", PilotMessages.stateJson(RunState.RUNNING, true, null));
        assertWire("state.paused.foreground", PilotMessages.stateJson(RunState.PAUSED, false, null));
        assertWire("state.stopped.background", PilotMessages.stateJson(RunState.STOPPED, true, null));
    }

    @Test
    void aStateMessageCarriesAReasonOnlyWhenThereIsOne() {
        // The key is omitted rather than sent as null when there is no reason — which is why the three cases
        // above and this one are separate corpus entries rather than one shape with a nullable field.
        assertWire("state.stopped.reason", PilotMessages.stateJson(RunState.STOPPED, true,
                "The background session is not showing any pixels on its X display."));
    }

    @Test
    void aStateNamesItsRunWhenOneIsListedAndSaysWhenThereIsNoViewOfIt() {
        assertWire("state.running.run", PilotMessages.stateJson(RunState.RUNNING, true, null, "20261127-101500-a1b2"));
        assertWire("state.noview.run", PilotMessages.stateJson(RunState.RUNNING, false, "no view of this run yet",
                "20261127-101730-c3d4"));
    }

    @Test
    void theRunsMessageListsEveryLiveRunAndTheOneThisPhoneIsShown() {
        assertWire("runs.list", PilotMessages.runsJson("20261127-101500-a1b2", List.of(
                new PilotMessages.Listed("20261127-101500-a1b2", "Farmer", "Pixel 5", "paused", 1_700_000_000_000L),
                new PilotMessages.Listed("20261127-101730-c3d4", "Fisher", "", "running", 1_700_000_150_000L))));
        assertWire("runs.none", PilotMessages.runsJson(null, List.of()));
    }

    @Test
    void aThumbnailNamesItsRunAndCarriesItsPictureAsBase64() {
        assertWire("thumb", PilotMessages.thumbJson("20261127-101500-a1b2", new byte[] {(byte) 0xFF, (byte) 0xD8,
                (byte) 0xFF, (byte) 0xE0, 0x00, 0x10}));
    }

    @Test
    void aVideoStreamNamesItsRun() {
        assertWire("video.started.run", PilotMessages.videoJson("avc1.42E01E", 0, 0, 1920, 1080,
                "20261127-101500-a1b2"));
    }

    @Test
    void theVideoMessageCarriesTheCodecAndTheSurfaceRectTheStreamCovers() {
        // The rect lives here and not on each access unit: one encoder on one display means it changes only
        // when the stream does, and the client wants to hand the decoder a buffer with no header on it.
        assertWire("video.started", PilotMessages.videoJson("avc1.42E01E", 0, 0, 1920, 1080));
    }

    @Test
    void aNullCodecIsHowAStreamEnds() {
        // Sent on every way a stream can end — route change, dead encoder, last H.264 client gone — because
        // the client has to tear its decoder down and start reading JPEG frames again for any of them.
        assertWire("video.stopped", PilotMessages.videoStoppedJson());
    }

    @Test
    void onConnectTheHostSaysWhichInputKindsItTakes() {
        // A phone draws its keyboard only when "key" is here, so a host that never sends this has none.
        assertWire("input.kinds", PilotMessages.inputJson(PilotInputService.Kind.wireNames()));
    }

    @Test
    void aKeyThatWasNotSentComesBackAsANotice() {
        assertWire("notice.not-focused", PilotMessages.noticeJson(PilotInputService.Typed.NOT_FOCUSED.notice()));
    }

    @Test
    void theHeartbeatSaysNothingButItself() {
        assertWire("ping", PilotMessages.pingJson());
    }

    @Test
    void aRunsStatusCarriesEachPluginsCardItsFirstPictureAndItsOpenAsk(@TempDir Path registry) throws IOException {
        String run = "20261127-101500-a1b2";
        Files.write(registry.resolve(run + "~0a1b.png"), new byte[] {(byte) 0x89, 0x50, 0x4E, 0x47});
        StoredStatus waiting = new StoredStatus("Tap 64 on your phone", 2, 5,
                List.of(new StoredStatus.Fact("Account", "player one")),
                List.of(new StoredStatus.Shot(run + "~0a1b.png", "the number"),
                        new StoredStatus.Shot(run + "~ffff.png", "only the first goes")), true, 1000);
        Map<String, String> made = new PilotStatuses().messages(
                List.of(new PilotRuns.Listed(run, "Farmer", 1)), run,
                Map.of(run, Map.of("com.github.BotMakerDev:botmaker-sdk", waiting)), Optional.of(registry),
                List.of(new CoreEvent.InputAsked(7, "choice", "Which number did you tap?", List.of("12", "64", "87"),
                        3, "", "", null)));
        assertWire("status.waiting", made.get(run));
        assertWire("status.cleared", PilotMessages.statusJson("20261127-101730-c3d4", List.of(), null));
    }

    @Test
    void theBotsOfThisPcAreNamedByAnIdThePhoneSendsBack() {
        assertWire("bots", PilotMessages.botsJson(List.of(new PilotBots.Bot(FARMER, "Farmer"),
                new PilotBots.Bot("/home/me/BotMakerProjects/Fisher", "Fisher"))));
    }

    @Test
    void aBotsParametersCarryTheirControlAndTheirValueAsAPersonTypesIt() {
        Coordinate farmer = Coordinate.of("com.me", "farmer");
        assertWire("params", PilotMessages.paramsJson(FARMER, List.of(
                new PhoneParameter(new ParamKey(farmer, "ROUNDS"), "Farming", "rounds",
                        "How many rounds a run plays.", PhoneParameter.Control.WHOLE, List.of(), Optional.of("3"),
                        Optional.empty(), "3", true),
                new PhoneParameter(new ParamKey(farmer, "PACE"), "Farming", "pace", "",
                        PhoneParameter.Control.CHOICE, List.of("FAST", "SLOW"), Optional.of("SLOW"), Optional.empty(),
                        "Pace.SLOW", false),
                new PhoneParameter(new ParamKey(farmer, "PLACES"), "Farming", "places", "",
                        PhoneParameter.Control.PC_ONLY, List.of(), Optional.empty(), Optional.empty(), "places()",
                        false),
                new PhoneParameter(new ParamKey(farmer, "ROUTE"), "Farming", "route", "",
                        PhoneParameter.Control.PICKER, List.of(), Optional.empty(), Optional.of("Mine, Town"),
                        "List.of(Stop.MINE, Stop.TOWN)", false))));
        assertWire("params.refused", PilotMessages.paramsRefusedJson(FARMER, "“many” is not a value of rounds."));
    }

    @Test
    void aStartSaysTheRunOrWhyThereIsNone() {
        assertWire("started", PilotMessages.startedJson(FARMER, "20261127-101500-a1b2"));
        assertWire("started.refused", PilotMessages.startRefusedJson(FARMER, "Farmer is running already."));
    }

    @Test
    void aParameterOpenInItsOwnEditorSaysWhereItIs() {
        String route = "com.me:farmer#ROUTE";
        assertWire("picker.opening", PilotMessages.pickerJson(FARMER, route, PickerState.OPENING, null));
        assertWire("picker.open", PilotMessages.pickerJson(FARMER, route, PickerState.OPEN, null));
        assertWire("picker.saved", PilotMessages.pickerJson(FARMER, route, PickerState.SAVED, null));
        assertWire("picker.refused", PilotMessages.pickerJson(FARMER, route, PickerState.REFUSED,
                "route was changed on the computer meanwhile."));
        assertWire("picker.said", PilotMessages.pickerJson(FARMER, route, PickerState.SAID,
                "That opens on the computer only."));
        assertWire("picker.ended", PilotMessages.pickerJson(FARMER, route, PickerState.ENDED,
                "Two pickers are already open on this computer."));
    }

    private static final String FARMER = "/home/me/BotMakerProjects/Farmer";

    // --- The corpus itself ---

    @Test
    void theGoldenCorpusIsTheOneThePilotRepoHas() throws Exception {
        assertEquals(GOLDEN_SHA256, sha256(goldenBytes()),
                "pilot-wire/wire-golden.json changed. The pilot repo has a byte-identical copy and asserts the "
                        + "same digest — update both files and both constants, or the wire has silently forked.");
    }

    @AfterAll
    static void everyHostCaseInTheCorpusWasAsserted() {
        Set<String> uncovered = new TreeSet<>();
        for (Iterator<String> it = CORPUS.fieldNames(); it.hasNext(); ) {
            String name = it.next();
            if (!name.startsWith("_") && !name.startsWith(PLUGINS) && !COVERED.contains(name)) uncovered.add(name);
        }
        assertEquals(Set.of(), uncovered, "corpus cases with no host-side assertion");
    }

    // --- Helpers ---

    private static void assertWire(String caseName, String actualJson) {
        JsonNode expected = CORPUS.get(caseName);
        assertNotNull(expected, "no such case in " + GOLDEN + ": " + caseName);
        assertEquals(expected, parse(actualJson), caseName + " no longer matches the corpus the pilot decodes");
        COVERED.add(caseName);
    }

    private static JsonNode parse(String json) {
        try {
            return JSON.readTree(json);
        } catch (JsonProcessingException e) {
            throw new AssertionError("the serializer emitted invalid JSON: " + json, e);
        }
    }

    private static JsonNode corpus() {
        try {
            return JSON.readTree(goldenBytes());
        } catch (IOException e) {
            throw new AssertionError("cannot read " + GOLDEN, e);
        }
    }

    private static byte[] goldenBytes() throws IOException {
        try (InputStream in = TelemetryWireContractTest.class.getResourceAsStream(GOLDEN)) {
            assertNotNull(in, GOLDEN + " is missing from the test resources");
            return in.readAllBytes();
        }
    }

    private static String sha256(byte[] bytes) throws NoSuchAlgorithmException {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }
}
