// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.event;

import com.botmaker.cli.engine.CheckFile;
import com.botmaker.cli.engine.EditStage;
import com.botmaker.cli.engine.Gap;
import com.botmaker.cli.engine.GapKind;
import com.botmaker.cli.engine.GlueKind;
import com.botmaker.cli.engine.GlueStep;
import com.botmaker.cli.engine.LibraryApi;
import com.botmaker.cli.engine.Member;
import com.botmaker.cli.engine.PluginView;
import com.botmaker.core.CoreJson;
import com.botmaker.core.edit.ChangedMethod;
import com.botmaker.core.run.claims.StoredStatus;
import com.botmaker.core.run.debug.DebugSnapshot;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Every event crosses the protocol as JSON and comes back equal. */
class CoreEventJsonTest {

    private static final String FILE = "com/mybot/Main.java";

    private static final List<CoreEvent> EVERY_EVENT = List.of(
            new CoreEvent.MethodsChanged(FILE, List.of(new ChangedMethod("types[0]/bodyDeclarations[0]", "main",
                    "public static void main(String[] args) {\n}",
                    List.of(new ChangedMethod.Node("types[0]/bodyDeclarations[0]/body", 39, 3)))),
                    List.of("types[0]/bodyDeclarations[3]"),
                    "package com.mybot;\n\npublic class Main {\n    public static void main(String[] args) {\n}\n}\n", true),
            new CoreEvent.HistoryChanged(true, false, "Delete the line", ""),
            new CoreEvent.Diagnostics(FILE, List.of(
                    new CoreEvent.Diagnostics.Problem("types[0]/bodyDeclarations[0]/body/statements[0]",
                            CoreEvent.Diagnostics.Severity.ERROR, 4, "ore cannot be resolved"),
                    new CoreEvent.Diagnostics.Problem("", CoreEvent.Diagnostics.Severity.WARNING, 1,
                            "The import java.util.List is never used"),
                    new CoreEvent.Diagnostics.Problem("", CoreEvent.Diagnostics.Severity.INFO, 3,
                            "main never starts the bot"))),
            new CoreEvent.RunState(CoreEvent.RunState.Phase.ENDED, "stopped by the user"),
            new CoreEvent.RunOutput(CoreEvent.RunOutput.Stream.ERR, "Ore not found\n"),
            new CoreEvent.RunLogged("/home/me/BotMakerProjects/MyBot/runs/20261105-101500"),
            new CoreEvent.RunTraced(1_000, "warn", "Vision", "no ore", 3, "com.mybot.Mouse", "click", "com.mybot.Main",
                    14, new CoreEvent.RunTraced.Region(1, 2, 3, 4), Map.of("screen", "Home")),
            new CoreEvent.RunTraced(0, "", "", "hi", 1, "", "", "", -1, null, Map.of()),
            new CoreEvent.RunFrame("", true, new byte[]{1, 2, -3}),
            new CoreEvent.RunFrame("r-7", false, new byte[]{1, 2}),
            new CoreEvent.RunProcess(4242),
            new CoreEvent.RunsStarted("5f0c-ab12","1 of 2 can run: 1 instance missing", List.of(
                    new CoreEvent.RunsStarted.Started(1, "r-1", Map.of("INSTANCE", List.of("Instance.named(\"ld-1\")")),
                            List.of("ld-1 last read other@example.com"))),
                    List.of("accounts() could not be read"), List.of("Create 1 instance"), false),
            new CoreEvent.RunsStarted("5f0c-ab13", "1 of 2 can run", List.of(
                    new CoreEvent.RunsStarted.Started(1, "", Map.of(), List.of())), List.of(), List.of(), true),
            new CoreEvent.DebugSession(CoreEvent.DebugSession.Phase.RESUMED),
            new CoreEvent.DebugPaused(FILE, 18, new DebugSnapshot("main", List.of(
                    new DebugSnapshot.Frame("play", "com.mybot.Main", Path.of("/bots/mybot/Main.java"), 18, List.of(
                            new DebugSnapshot.Variable("ore", "int", "3", List.of(
                                    new DebugSnapshot.Variable("left", "int", "1", List.of(), 2))))),
                    new DebugSnapshot.Frame("… 3 more", "", null, 0, List.of())))),
            new CoreEvent.DebugPaused("", 7, DebugSnapshot.empty()),
            new CoreEvent.DebugFollowed(new CoreEvent.DebugFollowed.Place(FILE, 4),
                    List.of(new CoreEvent.DebugFollowed.Place(FILE, 4), new CoreEvent.DebugFollowed.Place(FILE, 5)), true),
            new CoreEvent.SourcesChanged(List.of("params/bot/Bot.java")),
            new CoreEvent.InputAsked(3, "choice", "Which ore?", List.of("Iron", "Gold"), 12, "", "", null),
            new CoreEvent.InputAsked(5, "ordered", "Which phones?", List.of("Pixel 10", "Emulator"), 3, "", "", null),
            new CoreEvent.InputAsked(6, "value", "Wait how long?", List.of(), -1, "", "", null,
                    "java.time.Duration", "java.time.Duration.ofSeconds(5)"),
            new CoreEvent.InputAsked(4, "text", "Type the code", List.of(), -1, "20261129-1200-ab12",
                    "com.github.BotMakerDev:botmaker-sdk", new StoredStatus("Type the code", 0, 0, List.of(),
                    List.of(new StoredStatus.Shot("20261129-1200-ab12~0a1b2c3d.png", "the code")), true, 1000)),
            new CoreEvent.RunStatus("20261129-1200-ab12", "com.github.BotMakerDev:botmaker-sdk",
                    new StoredStatus("Approve the sign-in on your phone: 64", 2, 5,
                            List.of(new StoredStatus.Fact("Account", "player one")), List.of(), true, 1000)),
            new CoreEvent.RunStatus("", "com.github.BotMakerDev:botmaker-sdk", CoreEvent.RunStatus.NONE),
            new CoreEvent.InputAnswered(4),
            new CoreEvent.Recording(CoreEvent.Recording.State.OFF, "/home/me/Videos/BotMaker/Farm/a.mp4", ""),
            new CoreEvent.Status("Compiling..."),
            new CoreEvent.Opened(List.of("Restored 1 missing project file: pom.xml")),
            new CoreEvent.LibrariesResolved(List.of("/m2/sdk.jar"),
                    List.of("com.github.BotMakerDev:botmaker-sdk:9.9.9 — not found")),
            new CoreEvent.Refusal(FILE, "Pictures.ORE is not a number."),
            new CoreEvent.PluginViewed("/home/me/BotMakerProjects/greeter", aPluginView(), 4,
                    List.of("Wrote label(Api::greet) — 2 gaps to 1"), "/home/me/BotMakerProjects/Farm",
                    List.of("Wrote label(Api::greet)", "No gap."),
                    "/home/me/.config/botmaker/showcases/com.example/greeter-plugin"),
            new CoreEvent.PluginViewed("/home/me/BotMakerProjects/broken", PluginView.failed(
                    "[ERROR] /x/A.java:[3,5] ';' expected"), 1, List.of(), "", List.of()),
            new CoreEvent.PluginChecking("/home/me/BotMakerProjects/greeter", EditStage.BUILDING),
            new CoreEvent.ToolCallStarted(7, "botmaker_sdk_click", "BotMaker SDK", "{\"x\":450,\"y\":1520}",
                    Instant.parse("2026-11-11T20:41:12Z").toEpochMilli()),
            new CoreEvent.ToolCallStep(7, "127.0.0.1:5555", "input tap 450 1520", true, "",
                    Instant.parse("2026-11-11T20:41:12Z").toEpochMilli(), 38),
            new CoreEvent.ToolCallProgress(7, "127.0.0.1:5555", "install base.apk", 1_000, 3_000_000_000L),
            new CoreEvent.ToolCallEnded(7, CoreEvent.ToolCallEnded.Outcome.OK, List.of(
                    new CoreEvent.ToolCallEnded.Part(CoreEvent.ToolCallEnded.Part.Kind.TEXT, "The Notice closed."),
                    new CoreEvent.ToolCallEnded.Part(CoreEvent.ToolCallEnded.Part.Kind.IMAGE, "/9j/4AAQ", 1080, 1920)),
                    412, 2, new CoreEvent.ToolCallEnded.Extras(List.of(new CoreEvent.ToolCallEnded.Point(450, 1520)),
                    List.of(new CoreEvent.ToolCallEnded.Changed("/bot/src/Main.java", "Main", "run")))));

    /** A plugin view holding one of each of its parts (plan {@code 2026-12-19-plugin-project.md} phase 4). */
    private static PluginView aPluginView() {
        Member to = new Member("com.acme.Greeting", "to", "(Ljava/lang/String;)Lcom/acme/Greeting;");
        Gap gap = new Gap(GapKind.UNSHAPED_FACTORY, to, "a factory of a declared type its declaration does not write by");
        GlueStep shape = new GlueStep(GlueKind.TYPES, "writtenAs", "com.acme.Greeting", List.of(to), List.of(),
                "src/main/java/com/acme/plugin/Types.java", 12);
        GlueStep value = new GlueStep(GlueKind.VALUES, "WELCOME", "", List.of(), List.of("Values"),
                "src/main/java/com/acme/plugin/Values.java", 9);
        PluginView.TypeView type = new PluginView.TypeView("com.acme.Greeting", List.of(gap), List.of(shape),
                List.of(), List.of(), List.of(), List.of(new LibraryApi.LibraryMember(to, LibraryApi.Role.FACTORY)));
        return new PluginView(List.of(type), List.of(new PluginView.KindView(GlueKind.TYPES, List.of(gap),
                List.of(shape))), Map.of(GapKind.UNSHAPED_FACTORY, 1, GapKind.NO_REF, 0),
                List.of(new CheckFile.Finding(new CheckFile.Line(3, "com.acme.Gone", "kept"), "names nothing")),
                List.of(value), "", "", List.of(gap));
    }

    @Test
    void everyEventRoundTrips() {
        for (CoreEvent event : EVERY_EVENT) {
            assertEquals(event, CoreJson.read(CoreJson.write(event), CoreEvent.class), CoreJson.write(event));
        }
    }

    /** A new kind of event is a protocol change: it joins the list above, or this fails. */
    @Test
    void theListAboveHoldsEveryKindOfEvent() {
        Set<Class<?>> kinds = Arrays.stream(CoreEvent.class.getPermittedSubclasses()).collect(Collectors.toSet());
        assertEquals(kinds, EVERY_EVENT.stream().map(Object::getClass).collect(Collectors.toSet()));
    }

    @Test
    void anEventIsNamedOnTheWire() {
        assertEquals("{\"event\":\"runState\",\"phase\":\"RUNNING\",\"detail\":\"\"}",
                CoreJson.write(new CoreEvent.RunState(CoreEvent.RunState.Phase.RUNNING, null)));
    }
}
