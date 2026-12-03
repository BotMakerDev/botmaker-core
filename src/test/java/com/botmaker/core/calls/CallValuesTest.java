// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.calls;

import com.botmaker.bot.calls.CalledBot;
import com.botmaker.core.project.ProjectConfig;
import com.botmaker.core.project.managed.TestValue;
import com.botmaker.core.run.SideRunner.CallBuild;
import com.botmaker.core.run.agent.RunPlan;
import com.botmaker.core.run.agent.run.CallAsk;
import com.botmaker.core.run.claims.PoolSources;
import com.botmaker.java.parse.JavaLevel;
import com.botmaker.plugin.api.source.ManagedValue;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What a call hands the called bot: its marked parameters, from the caller's of their type (spec 2026-12-03). */
class CallValuesTest {

    private static final JavaLevel LEVEL = JavaLevel.LATEST;
    private static final CalledBot B = CalledBot.from("com.github.x:b");
    private static final String MINE = "com.a.params.bot.Google";
    private static final String CALLED = "com.b.params.bot.Google";

    @TempDir
    Path root;

    private Path caller;
    private Path called;
    private CallBuild build;

    @BeforeEach
    void twoBots() throws IOException {
        caller = BotFolders.folder(root, "com.github.x", "a", "a");
        write(caller, "starting-params/bot/Google.java", own("String", "\"start\""));
        called = BotFolders.folder(root, "com.github.x", "b", "b");
        write(called, "starting-params/bot/Google.java", """
                package com.b.params.bot;

                import com.botmaker.bot.params.Param;

                @Param
                public class Google {
                    @Param.FromCaller
                    public String account() {
                        return "theirs";
                    }

                    public String other() {
                        return "other";
                    }
                }
                """);
        Path classes = root.resolve("b-classes");
        compiled(classes, CALLED, "account", "other");
        compiled(classes, "com.b.params.com_github_p.q.Running", "place");
        build = new CallBuild(ProjectConfig.forDirectory(called), classes, List.of());
    }

    @Test
    void aMarkedParameterTakesTheCallersStartingValue() throws IOException {
        List<RunPlan.Pooled> values = pooled(ask(), CallValues.CallerRun.NONE);
        assertEquals(Optional.of("\"start\""), value(values, CALLED, "account"));
        assertEquals(Optional.empty(), value(values, CALLED, "other"), "an unmarked one stays the called bot's own");
    }

    @Test
    void theCallersPrivateValueWinsOverItsStartingOne() throws IOException {
        write(caller, "src/main/java/com/a/params/bot/Google.java", own("String", "\"mine\""));

        assertEquals(Optional.of("\"mine\""), value(pooled(ask(), CallValues.CallerRun.NONE), CALLED, "account"));
    }

    @Test
    void theCallersDealtValueWins() throws IOException {
        write(caller, "src/main/java/com/a/params/bot/Google.java", own("String", "\"mine\""));
        RunPlan.Pooled dealt = new RunPlan.Pooled(MINE, "account", "()Ljava/lang/String;", "\"dealt\"", "",
                List.of());

        assertEquals(Optional.of("\"dealt\""),
                value(pooled(ask(), new CallValues.CallerRun(List.of(dealt), List.of())), CALLED, "account"));
    }

    @Test
    void whatTheCallersRunSetWinsAndAForgottenOneIsBackAtStarting() throws IOException {
        write(caller, "src/main/java/com/a/params/bot/Google.java", own("String", "\"mine\""));

        assertEquals(Optional.of("\"set\""), value(pooled(ask(new CallAsk.Value(MINE, "account", "string", "set")),
                CallValues.CallerRun.NONE), CALLED, "account"));
        assertEquals(Optional.of("\"start\""), value(pooled(ask(new CallAsk.Value(MINE, "account", "starting", "")),
                CallValues.CallerRun.NONE), CALLED, "account"));
    }

    @Test
    void aValueTheCallSetsReachesTheCalledBotAndWinsOverTheCallers() throws IOException {
        write(caller, "src/main/java/com/a/params/bot/Google.java", own("String", "\"mine\""));
        CallAsk ask = new CallAsk(B.coordinate(), List.of(), List.of(), List.of(CallAsk.Value.ofSet(CALLED + "#other",
                "given"), CallAsk.Value.ofSet(CALLED + "#account", "wins")));

        List<RunPlan.Pooled> values = pooled(ask, CallValues.CallerRun.NONE);
        assertEquals(Optional.of("\"given\""), value(values, CALLED, "other"));
        assertEquals(Optional.of("\"wins\""), value(values, CALLED, "account"));
    }

    @Test
    void aSetOfAParameterTheBotLacksIsRefused() {
        CallValues.Refusal refused = assertThrows(CallValues.Refusal.class, () -> pooled(
                setting(CallAsk.Value.ofSet(CALLED + "#nothing", "x")), CallValues.CallerRun.NONE));
        assertTrue(refused.getMessage().contains("has no parameter " + CALLED + "#nothing"), refused.getMessage());
    }

    @Test
    void aSetOfTheWrongTypeIsRefused() {
        CallValues.Refusal refused = assertThrows(CallValues.Refusal.class, () -> pooled(
                setting(CallAsk.Value.ofSet(CALLED + "#other", 3)), CallValues.CallerRun.NONE));
        assertTrue(refused.getMessage().contains("not a int"), refused.getMessage());
    }

    @Test
    void aSetValueThatCannotBeWrittenIsRefused() {
        CallValues.Refusal refused = assertThrows(CallValues.Refusal.class, () -> pooled(
                setting(new CallAsk.Value("com.b.params.bot.Google", "other", "string", null),
                        new CallAsk.Value("com.b.params.bot.Google", "account", "duration", "soon")),
                CallValues.CallerRun.NONE));
        assertTrue(refused.getMessage().contains("not a duration") || refused.getMessage().contains("cannot be written"),
                refused.getMessage());
    }

    @Test
    void aCallerWithNoneOfTheTypeIsRefused() throws IOException {
        write(caller, "starting-params/bot/Google.java", own("int", "3"));

        CallValues.Refusal refused = assertThrows(CallValues.Refusal.class,
                () -> pooled(ask(), CallValues.CallerRun.NONE));
        assertTrue(refused.getMessage().contains("Google.account takes a String"), refused.getMessage());
    }

    @Test
    void aWithToABotThatTakesNothingIsRefused() throws IOException {
        write(called, "starting-params/bot/Google.java", own("String", "\"theirs\"").replace("com.a.", "com.b."));

        CallValues.Refusal refused = assertThrows(CallValues.Refusal.class, () -> pooled(
                new CallAsk(B.coordinate(), List.of(MINE + "#account"), List.of()), CallValues.CallerRun.NONE));
        assertTrue(refused.getMessage().contains("Google.account"), refused.getMessage());
    }

    @Test
    void anUnreadableValueLeavesTheCalledBotsOwn() throws IOException {
        write(caller, "starting-params/bot/Google.java", own("String", "\"a\" + \"b\""));

        assertEquals(Optional.empty(), value(pooled(ask(), CallValues.CallerRun.NONE), CALLED, "account"));
    }

    @Test
    void aFollowedPluginParameterTakesTheCallersValue() throws IOException {
        write(caller, "starting-params/com_github_p/q/Running.java", """
                package com.a.params.com_github_p.q;

                import com.botmaker.bot.params.Param;

                @Param
                public class Running {
                    public String place() {
                        return "Waydroid";
                    }
                }
                """);
        CallValues.BoundPair pair = new CallValues.BoundPair(
                new PoolSources.Target("com.a.params.com_github_p.q.Running", "place", "()Ljava/lang/String;", ""),
                new PoolSources.Target("com.b.params.com_github_p.q.Running", "place", "()Ljava/lang/String;", ""));
        // Two String parameters now: the call names which one goes to the marked account.
        CallAsk ask = new CallAsk(B.coordinate(), List.of(MINE + "#account"), List.of());

        List<RunPlan.Pooled> values = pooled(ask, new CallValues.CallerRun(List.of(), List.of(pair)));
        assertEquals(Optional.of("\"Waydroid\""), value(values, "com.b.params.com_github_p.q.Running", "place"));
        assertEquals(Optional.of("\"start\""), value(values, CALLED, "account"));
        assertEquals(Optional.empty(), value(pooled(ask, CallValues.CallerRun.NONE),
                "com.b.params.com_github_p.q.Running", "place"), "one not followed stays at its starting value");
    }

    static final ManagedValue<Integer> FOLLOWED = ManagedValue.param(TestValue.Id.PAUSE).in(TestValue.Holder.SDK)
            .startsAs(CallValuesTest::pause).shown("Pause").followsCaller().because("Followed.");

    public static int pause() {
        return 1;
    }

    @Test
    void onlyAFollowedMarkPairsNotEveryMarkOfItsPlugin() throws IOException {
        // A live call handed every SDK parameter of its caller, its plan too, when only the place followed (2026-12-03).
        String group = """
                package %s.params.com_github_p.q;

                import %s;
                import com.botmaker.bot.params.Param;

                @Param
                public class Running {
                    @TestValue(TestValue.Id.PAUSE)
                    public int pause() {
                        return 2;
                    }

                    @TestValue(TestValue.Id.DO_SETUP)
                    public boolean doSetup() {
                        return true;
                    }
                }
                """;
        write(caller, "starting-params/com_github_p/q/Running.java",
                group.formatted("com.a", TestValue.class.getCanonicalName()));
        write(called, "starting-params/com_github_p/q/Running.java",
                group.formatted("com.b", TestValue.class.getCanonicalName()));
        compiled(build.classes(), "com.b.params.com_github_p.q.Running", "pause", "doSetup");

        List<CallValues.BoundPair> pairs = CallValues.following(LEVEL, caller, called, build.classes(),
                List.of(FOLLOWED));
        assertEquals(List.of("pause"), pairs.stream().map(pair -> pair.theirs().method()).toList());
    }

    private List<RunPlan.Pooled> pooled(CallAsk ask, CallValues.CallerRun run) throws IOException {
        return CallValues.pooled(LEVEL, caller, called, B, build, ask, run);
    }

    private static CallAsk setting(CallAsk.Value... sets) {
        return new CallAsk(B.coordinate(), List.of(), List.of(), List.of(sets));
    }

    private static CallAsk ask(CallAsk.Value... set) {
        return new CallAsk(B.coordinate(), List.of(), List.of(set));
    }

    private static Optional<String> value(List<RunPlan.Pooled> values, String owner, String method) {
        Map<String, String> byKey = values.stream()
                .collect(Collectors.toMap(each -> each.owner() + "#" + each.method(), RunPlan.Pooled::value));
        assertFalse(values.size() > byKey.size());
        return Optional.ofNullable(byKey.get(owner + "#" + method));
    }

    private static String own(String type, String body) {
        return """
                package com.a.params.bot;

                import com.botmaker.bot.params.Param;

                @Param
                public class Google {
                    public %s account() {
                        return %s;
                    }
                }
                """.formatted(type, body);
    }

    /** A class file of {@code owner} with each of {@code methods}, taking nothing and giving a String. */
    private static void compiled(Path classes, String owner, String... methods) throws IOException {
        byte[] bytes = ClassFile.of().build(ClassDesc.of(owner), shape -> {
            for (String method : methods) {
                shape.withMethodBody(method, MethodTypeDesc.of(ConstantDescs.CD_String), ClassFile.ACC_PUBLIC,
                        code -> code.aconst_null().areturn());
            }
        });
        Path file = classes.resolve(owner.replace('.', '/') + ".class");
        Files.createDirectories(file.getParent());
        Files.write(file, bytes);
    }

    private static void write(Path project, String relative, String text) throws IOException {
        Path file = project.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, text);
    }
}
