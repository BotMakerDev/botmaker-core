// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.server;

import com.botmaker.cli.engine.Gap;
import com.botmaker.cli.engine.GapKind;
import com.botmaker.cli.engine.GlueEdit;
import com.botmaker.cli.engine.LibraryApi;
import com.botmaker.cli.engine.Member;
import com.botmaker.cli.engine.Point;
import com.botmaker.core.CoreJson;
import com.botmaker.core.edit.Edit;
import com.botmaker.core.edit.EditRequest;
import com.botmaker.core.edit.EditResult;
import com.botmaker.core.edit.HistoryStep;
import com.botmaker.core.event.CoreEvent;
import com.botmaker.core.pilot.PilotServer;
import com.botmaker.core.pilot.account.AccountDevice;
import com.botmaker.core.pilot.account.AccountNote;
import com.botmaker.core.pilot.PilotState;
import com.botmaker.core.pilot.transport.FunnelTransport;
import com.botmaker.core.pilot.transport.TransportKind;
import com.botmaker.core.plugin.PluginWrite;
import com.botmaker.core.run.claims.SeveralAsk;
import com.botmaker.core.run.trial.TrialAsk;
import com.botmaker.java.grammar.JavaValue;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Every message of the channel's protocol reads back equal to what was written. */
class RequestJsonTest {

    @Test
    void everyRequestRoundTrips() {
        List<Request> requests = List.of(
                new Request.Open(1, "/home/me/BotMakerProjects/MyBot"),
                new Request.Show(2, "com/mybot/MyBot.java"),
                new Request.Apply(3, new EditRequest("com/mybot/MyBot.java", List.of(new Edit.Delete("0.1.2")))),
                new Request.UserEdit(4, new Edit.Rename("0.1", "count")),
                new Request.Step(5, HistoryStep.REDO),
                new Request.Restore(5, "com/mybot/Miner.java", "mine", List.of("List.of is gone.")),
                new Request.Tools(6, List.of("{\"name\":\"ui\",\"inputSchema\":{\"type\":\"object\"}}"), true),
                new Request.Tools(22, List.of(), false),
                new Request.Called(8, 4, "{\"content\":[],\"isError\":false}"),
                new Request.PluginWriting(9, new PluginWrite.MoveBefore("sdk:SCREENS", "Home", "Shop")),
                new Request.Batch(19, "Record the walk", true),
                new Request.Batch(20, "", false),
                new Request.Reload(10),
                new Request.DevReload(33, "com.github.BotMakerDev", "botmaker-sdk", "Keep exploring"),
                new Request.LinkBot(34, "com.github.me:GoogleChooseAccount", "0.3.0", "GOOGLE_CHOOSE_ACCOUNT_0_3_0"),
                new Request.LinkBot(37, "com.github.me:GoogleChooseAccount", "0.4.0-SNAPSHOT", ""),
                new Request.UnlinkBot(35, "GOOGLE_CHOOSE_ACCOUNT"),
                new Request.ApplyUpdate(36, "GOOGLE_CHOOSE_ACCOUNT", "0.3.0"),
                new Request.Compile(11),
                new Request.Run(12),
                new Request.Run(39, List.of("place=Instance.named(\"ld-1\")")),
                new Request.RunEntry(13, "Explore map", "com.example.ExploreMap"),
                new Request.RunEntry(32, "Keep exploring", "com.example.KeepExploring", "eyJtaW51dGVzIjoxfQ"),
                new Request.RunEntry(40, "Walk to screen", "com.example.Walk", "", List.of("1:place=x")),
                new Request.RunSeveral(30, SeveralAsk.of(3), "5f0c-ab12"),
                new Request.StartRuns(38, "/home/me/BotMakerProjects/Farm", SeveralAsk.of(2), "5f0c-ab14"),
                new Request.RunSeveral(31, SeveralAsk.pinned(3, SeveralAsk.How.COUNT,
                        List.of("2:INSTANCE=Instance.named(\"ld-1\")")), "5f0c-ab13"),
                new Request.Try(14, new TrialAsk.OnItsOwn("com.mybot", "Mybot", "ore", true)),
                new Request.Try(15, new TrialAsk.OnItsOwn("", "Mybot.Inner", "ore", false)),
                new Request.Try(21, new TrialAsk.OneStatement("com/mybot/MyBot.java", "0.1.2", Map.of(),
                        Set.of("ore"))),
                new Request.Debug(15, true, Map.of("com/mybot/MyBot.java", Set.of("0.1.2"))),
                new Request.Stop(16),
                new Request.Record(17, true, CoreEvent.Recording.Look.PLAIN),
                new Request.Answer(17, 3, "Iron"),
                new Request.Debugging(18, Request.Debugging.Step.CONTINUE),
                new Request.Close(7, false),
                new Request.Close(8, true),
                new Request.Shown(39, true),
                new Request.Shown(40, false),
                new Request.WatchCalls(9),
                new Request.PluginLook(48, "/home/me/BotMakerProjects/greeter"),
                new Request.PluginEdit(49, "/home/me/BotMakerProjects/greeter", everyGlueEdit(), 3),
                new Request.PluginTry(50, "/home/me/BotMakerProjects/greeter", "/home/me/BotMakerProjects/Farm"),
                new Request.PluginTry(51, "/home/me/BotMakerProjects/greeter", ""),
                new Request.PluginShowcase(52, "/home/me/BotMakerProjects/greeter"),
                new Request.PilotWatch(40),
                new Request.PilotStart(41, null),
                new Request.PilotStart(42, TransportKind.QUICK_TUNNEL),
                new Request.PilotStop(43),
                new Request.PilotReset(44),
                new Request.PilotDisconnect(45, "ab12cd34"),
                new Request.PilotBackgroundStart(46),
                new Request.PilotBackgroundStop(47),
                new Request.AccountWatch(53),
                new Request.AccountClaim(54, "id-token", "Desk PC"),
                new Request.AccountRelease(55),
                new Request.AccountOpen(56, "r1"),
                new Request.AccountApprove(57, "r1"),
                new Request.AccountRefuse(58, "r1"),
                new Request.AccountDevices(59, "id-token"),
                new Request.AccountRemoveDevice(60, "id-token", "dev-a"),
                new Request.OfferWatch(61),
                new Request.OfferDismiss(62, "LiQiyeDev/SwordXStaff"));
        for (Request request : requests) {
            assertEquals(request, CoreJson.read(CoreJson.write(request), Request.class));
        }
    }

    /** Every account note reads back equal; an ask's ID token is never in its text form. */
    @Test
    void accountRepliesRoundTripAndTokensStayOutOfText() {
        List<Reply> replies = List.of(
                new Reply.Account(new AccountNote.JoinAsked("r1", "Pixel 8")),
                new Reply.Account(new AccountNote.CheckCode("r1", "042137")),
                new Reply.Account(new AccountNote.OpenFailed("r1", "Another device is already answering this request.")),
                new Reply.Account(new AccountNote.Devices(59, List.of(
                        new AccountDevice("dev-a", "Pixel 8", "2026-12-20T09:00:00Z")))));
        for (Reply reply : replies) {
            assertEquals(reply, CoreJson.read(CoreJson.write(reply), Reply.class));
        }
        for (Request asked : List.of(new Request.AccountClaim(1, "secret-id-token", "PC"),
                new Request.AccountDevices(2, "secret-id-token"),
                new Request.AccountRemoveDevice(3, "secret-id-token", "dev-a"))) {
            assertFalse(asked.toString().contains("secret-id-token"), asked.toString());
        }
        assertFalse(new AccountNote.CheckCode("r1", "042137").toString().contains("042137"));
    }

    /** One edit of each kind the plugin window sends (plan {@code 2026-12-19-plugin-project.md} phase 4). */
    static List<GlueEdit> everyGlueEdit() {
        Member greet = new Member("com.acme.Api", "greet", "(Ljava/lang/String;)Ljava/lang/String;");
        Member to = new Member("com.acme.Greeting", "to", "(Ljava/lang/String;)Lcom/acme/Greeting;");
        Member hold = new Member("com.acme.Button", "hold", "()Lcom/acme/Button;");
        Member tap = new Member("com.acme.Button", "tap", "()Lcom/acme/Button;");
        List<GlueEdit> edits = List.of(new GlueEdit.Hide(greet, "never called"), new GlueEdit.Show(greet),
                new GlueEdit.Label(greet, "Say hello"), new GlueEdit.Lead(greet), new GlueEdit.EntryPoint(greet, true),
                new GlueEdit.Fills(to, "Greeting"), new GlueEdit.Offer("com.acme.Api", "util"),
                new GlueEdit.Drop("com.acme.Api"), new GlueEdit.AddShape(to), new GlueEdit.RemoveShape(to),
                new GlueEdit.RemoveFact(new Point.Exclusive("com.acme.Button", List.of(
                        new LibraryApi.LibraryMember(hold, LibraryApi.Role.BUILDER),
                        new LibraryApi.LibraryMember(tap, LibraryApi.Role.BUILDER)))),
                new GlueEdit.AddFact(new Point.After("com.acme.Button", List.of(
                        new LibraryApi.LibraryMember(hold, LibraryApi.Role.BUILDER),
                        new LibraryApi.LibraryMember(tap, LibraryApi.Role.BUILDER)))),
                new GlueEdit.Fix(new Gap(GapKind.NO_REF, to, "")),
                new GlueEdit.Dismiss(Member.type("com.acme.Api"), "the host writes it"),
                new GlueEdit.Undismiss(Member.type("com.acme.Api")));
        assertEquals(GlueEdit.Kind.values().length - 1, edits.stream().map(GlueEdit::kind).distinct().count(),
                "every kind once");
        return edits;
    }

    /**
     * Every plugin write, and a try given a value, read back writing the same JSON: a {@link JavaValue} holds a tree,
     * equal by what it writes.
     */
    @Test
    void aTryOnItsOwnNamesOnlyJavaNames() {
        // The names become the caller's path and its Java: a path or a splice is refused as the request is read.
        for (String[] bad : new String[][]{{"a/../../x", "Mybot", "ore"}, {"com.mybot", "Mybot;", "ore"},
                {"com.mybot", "Mybot", "ore()"}}) {
            assertThrows(IllegalArgumentException.class, () -> new TrialAsk.OnItsOwn(bad[0], bad[1], bad[2], false));
        }
    }

    @Test
    void everyPluginWriteRoundTrips() {
        JavaValue value = JavaValue.parse("Pictures.ORE").orElseThrow();
        PluginWrite.AddRunParameter.Mark mark = new PluginWrite.AddRunParameter.Mark("com.example.Shown",
                Map.of("label", "Ore"), Map.of("order", 2),
                Map.of("screen", new PluginWrite.AddRunParameter.ClassOf("sdk:SCREENS", "Home")));
        List<PluginWrite> writes = List.of(
                new PluginWrite.SetValue("sdk:FLOW", value),
                new PluginWrite.SetMember("sdk:PICTURES", "ORE", value),
                new PluginWrite.SetSetup("sdk:SCREENS", "Home", value),
                new PluginWrite.Create("sdk:FLOW"),
                new PluginWrite.AddClass("sdk:SCREENS", "Shop", value),
                new PluginWrite.AddRecord("sdk:SHAPES", "RecentApp", List.of(
                        new PluginWrite.AddRecord.Part("name", "java.lang.String", false, false),
                        new PluginWrite.AddRecord.Part("badges", "Badge", true, true))),
                new PluginWrite.AddConstant("sdk:PICTURES", "GOLD"),
                new PluginWrite.Add("sdk:PICTURES", "GOLD", "com.example.Picture", value),
                new PluginWrite.Rename("sdk:PICTURES", "GOLD", "SILVER"),
                new PluginWrite.Repoint("sdk:PICTURES", "GOLD", "SILVER", "merged"),
                new PluginWrite.Remove("sdk:PICTURES", "GOLD"),
                new PluginWrite.MoveBefore("sdk:SCREENS", "Shop", "Home"),
                new PluginWrite.AddGroup("sdk:PICTURES", "Shop", List.of("GOLD", "ORE")),
                new PluginWrite.RenameGroup("sdk:PICTURES", "Shop", "Store"),
                new PluginWrite.RemoveGroup("sdk:PICTURES", "Store"),
                new PluginWrite.CreateMethod("sdk:ACTIONS", "Mine", "com.mybot.Actions", "mine"),
                new PluginWrite.CreateBooleanMethod("com.mybot.Checks", "hasOre"),
                new PluginWrite.AppendCall("com.mybot.Walk#walk", value),
                new PluginWrite.AddRunParameter("Mining", "ore", 3, null, List.of(mark), List.of()),
                new PluginWrite.AddRunParameter("Mining", "fast", true, null, List.of(), List.of(mark)),
                new PluginWrite.AddRunParameter("Progress", "visits", null,
                        new PluginWrite.AddRunParameter.RowsOf("sdk:SHAPES", "Visit"), List.of(), List.of()),
                new PluginWrite.ForgetRunParameter("Mining", "ore"),
                new PluginWrite.ApplyPlan("Rename Ore", Map.of("/bots/a/Ore.java", "class Ore {}"),
                        Map.of("/bots/a/Old.java", "/bots/a/Ore.java")));
        for (PluginWrite write : writes) {
            String json = CoreJson.write(write);
            assertEquals(json, CoreJson.write(CoreJson.read(json, PluginWrite.class)));
        }
        assertEquals(Set.of(PluginWrite.class.getPermittedSubclasses()),
                writes.stream().map(Object::getClass).collect(Collectors.toSet()), "every kind of write is above");

        Request trial = new Request.Try(1, new TrialAsk.OneStatement("com/mybot/MyBot.java", "0.1",
                Map.of("ore", value), Set.of()));
        String json = CoreJson.write(trial);
        assertEquals(json, CoreJson.write(CoreJson.read(json, Request.class)));

        // A together carries its writes in order (2026-11-21).
        Request together = new Request.Together(34, "Tidy the map", List.of(
                new PluginWrite.SetSetup("sdk:SCREENS", "Home", value), new PluginWrite.SetValue("sdk:FLOW", value)));
        String togetherJson = CoreJson.write(together);
        assertEquals(togetherJson, CoreJson.write(CoreJson.read(togetherJson, Request.class)));
        assertEquals(List.of(), new Request.Together(35, "", null).writes());
    }

    @Test
    void everyReplyRoundTrips() {
        List<Reply> replies = List.of(
                new Reply.Answer(1, new EditResult.Refused("No project is open.")),
                new Reply.Answer(2, new EditResult.Accepted(List.of())),
                new Reply.Told(new CoreEvent.Status("Saved.")),
                new Reply.Call(3, Reply.Call.Kind.RUN, "ui", "{\"action\":\"look\"}"),
                new Reply.Call(4, Reply.Call.Kind.ADMIT, "edit_code", "{}"),
                new Reply.Pilot(new PilotState(PilotState.Phase.ON, TransportKind.LAN, TransportKind.LAN,
                        "http://10.0.0.5:4000", "http://10.0.0.5:4000/?token=t", List.of("10", "01"), null, null,
                        new FunnelTransport.Diag(true, true, FunnelTransport.Issue.NONE),
                        List.of(new PilotState.Option(TransportKind.LAN, true, null, null)),
                        List.of(new PilotServer.Connected("ab12cd34", "10.0.0.9", 5L, true)),
                        List.of(new PilotState.TailnetPhone("pixel", true, 0L)))),
                new Reply.Pilot(new PilotState(PilotState.Phase.OFF, TransportKind.TAILNET, null, null, null, null,
                        "Tailscale is off", "Turn it on", null, null, null, null)));
        for (Reply reply : replies) {
            assertEquals(reply, CoreJson.read(CoreJson.write(reply), Reply.class));
        }
    }
}
