// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.calls;

import com.botmaker.bot.calls.CallResult;
import com.botmaker.bot.calls.CalledBot;
import com.botmaker.bot.calls.Calls;
import com.botmaker.bot.secrets.Secret;
import com.botmaker.core.event.CoreEvent;
import com.botmaker.plugin.api.TraceLine;
import com.botmaker.core.run.RunTelemetry;
import com.botmaker.core.run.SideRunner;
import com.botmaker.core.run.agent.run.CallAsk;
import com.botmaker.core.run.claims.HeldRun;
import com.botmaker.core.run.claims.RunRegistry;
import com.botmaker.core.run.claims.StoredStatus;
import com.botmaker.shared.ipc.IpcEnv;
import com.botmaker.shared.ipc.TelemetryEvent;
import com.botmaker.shared.ipc.TelemetryServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A call of another bot, in real JVMs (plan {@code 2026-11-29-bot-calls-local.md} phase 7): a caller and a called bot
 * with no plugins, built against bot-api alone, the called bot's values its caller's.
 */
class CallRunnerTest {

    private static final String GROUP = "com.github.x";
    private static final CalledBot CALLEE = CalledBot.from(GROUP + ":callee");
    private static final String ACCOUNT = "com.caller.params.bot.Account";

    @TempDir
    Path root;

    @Test
    void aBotWithNoPluginsCallsAnother() throws Exception {
        Path callee = callee("""
                java.nio.file.Files.writeString(java.nio.file.Path.of("seen.txt"), new Login().name());
                """);
        Path caller = caller("from-caller");
        Files.writeString(caller.resolve("src/main/java/com/caller/Main.java"), """
                package com.caller;

                import com.botmaker.bot.calls.CalledBot;
                import com.botmaker.bot.calls.Calls;

                public class Main {
                    public static void main(String[] args) throws Exception {
                        String said = Calls.bot(CalledBot.from("com.github.x:callee")).run().words();
                        java.nio.file.Files.writeString(java.nio.file.Path.of("result.txt"), said);
                    }
                }
                """);
        RunRegistry registry = registry();
        SideRunner.CallBuild build = SideRunner.buildForCall(caller, this::libraries);
        HeldRun held = HeldRun.open(registry, "caller").orElseThrow();
        ProcessBuilder channel = new ProcessBuilder();
        TelemetryServer server = RunTelemetry.start(event -> { }, RunTelemetry.Listener.NONE, channel,
                Optional.of(held), runner(caller, registry));
        Map<String, String> environment = new HashMap<>();
        environment.put(IpcEnv.PORT, channel.environment().get(IpcEnv.PORT));
        environment.put(IpcEnv.TOKEN, channel.environment().get(IpcEnv.TOKEN));
        try {
            Process process = SideRunner.startCall(build, held, List.of(), root.resolve("end.txt"), environment);
            assertTrue(process.waitFor(60, TimeUnit.SECONDS), "the caller ends");
            assertEquals(0, process.exitValue(), Files.readString(caller.resolve("target/" + SideRunner.OUTPUT)));
        } finally {
            server.close();
            held.close();
        }
        assertEquals("done", Files.readString(caller.resolve("result.txt")));
        assertEquals("from-caller", Files.readString(callee.resolve("seen.txt")));
        assertTrue(registry.live().isEmpty(), "neither run stays live");
    }

    @Test
    void aSetReachesOnlyThisCallersCall() throws Exception {
        Path callee = callee("""
                java.nio.file.Files.writeString(java.nio.file.Path.of("seen.txt"), new Login().name());
                """);
        Path caller = caller("from-caller");
        CallRunner runner = runner(caller, registry());

        CallAsk.Answer set = runner.call(new CallAsk(CALLEE.coordinate(), List.of(),
                        List.of(new CallAsk.Value(ACCOUNT, "user", "string", "set \"now\""))).json(),
                Optional.empty(), status -> { }, event -> { });
        assertEquals("done", set.ending(), set.why());
        assertEquals("set \"now\"", Files.readString(callee.resolve("seen.txt")));

        CallAsk.Answer again = runner.call(new CallAsk(CALLEE.coordinate(), List.of(), List.of()).json(), Optional.empty(),
                status -> { }, event -> { });
        assertEquals("done", again.ending(), again.why());
        assertEquals("from-caller", Files.readString(callee.resolve("seen.txt")), "the set went with its call");
    }

    @Test
    void aForgottenValueGoesBackToTheCallersStartingOne() throws Exception {
        Path callee = callee("""
                java.nio.file.Files.writeString(java.nio.file.Path.of("seen.txt"), new Login().name());
                """);
        Path caller = caller("from-caller");
        CallAsk.Answer answer = runner(caller, registry()).call(new CallAsk(CALLEE.coordinate(), List.of(),
                        List.of(new CallAsk.Value(ACCOUNT, "user", "starting", ""))).json(),
                Optional.empty(), status -> { }, event -> { });
        assertEquals("done", answer.ending(), answer.why());
        assertEquals("caller-start", Files.readString(callee.resolve("seen.txt")));
    }

    @Test
    void aParentThatDiesTakesItsChildAndItsClaims() throws Exception {
        callee("Thread.sleep(60_000);\n");
        Path caller = caller("from-caller");
        RunRegistry registry = registry();
        // The caller's process: one that lives until the test ends it.
        Process parent = new ProcessBuilder("sleep", "60").start();
        HeldRun held = HeldRun.open(registry, "caller").orElseThrow();
        held.movedTo(parent.toHandle());
        assertTrue(registry.claim(held.runId(), "desk:1"));
        CompletableFuture<CallAsk.Answer> call = CompletableFuture.supplyAsync(() -> runner(caller, registry)
                .call(new CallAsk(CALLEE.coordinate(), List.of(), List.of()).json(), Optional.of(held), status -> { },
                        event -> { }));
        awaitChild(registry, held.runId());
        parent.destroyForcibly();
        CallAsk.Answer answer = call.get(15, TimeUnit.SECONDS);
        assertEquals("stopped", answer.ending(), answer.why());
        held.close();
        assertTrue(registry.live().isEmpty(), "neither run nor its claim stays: " + registry.live());
    }

    @Test
    void aCallOfAFolderThatDoesNotCompileFails() throws Exception {
        callee("this is not Java;\n");
        CallAsk.Answer answer = runner(caller("from-caller"), registry()).call(
                new CallAsk(CALLEE.coordinate(), List.of(), List.of()).json(), Optional.empty(), status -> { }, event -> { });
        assertEquals("failed", answer.ending());
        assertTrue(answer.why().startsWith("callee doesn't compile: "), answer.why());
    }

    @Test
    void endingFailSaysWhy() throws Exception {
        callee("com.botmaker.bot.calls.Ending.fail(\"no account\");\n");
        CallAsk.Answer answer = runner(caller("from-caller"), registry()).call(
                new CallAsk(CALLEE.coordinate(), List.of(), List.of()).json(), Optional.empty(), status -> { }, event -> { });
        assertEquals(new CallResult.Failed("no account"), answer.result());
    }

    @Test
    void anExceptionSaysWhatItWas() throws Exception {
        callee("throw new IllegalStateException(\"the door is shut\");\n");
        CallAsk.Answer answer = runner(caller("from-caller"), registry()).call(
                new CallAsk(CALLEE.coordinate(), List.of(), List.of()).json(), Optional.empty(), status -> { }, event -> { });
        assertEquals(new CallResult.Failed("IllegalStateException: the door is shut"), answer.result());
    }

    @Test
    void aSecretCrossesByName() throws Exception {
        Path callee = callee("""
                java.nio.file.Files.writeString(java.nio.file.Path.of("seen.txt"), new Login().key().name());
                """);
        Path caller = caller("from-caller");
        CallAsk.Value value = CallAsk.Value.of(CallRunnerTest.class.getDeclaredMethod("secret"),
                Secret.of("work-key")).orElseThrow();
        assertEquals("work-key", value.value(), "only its name crosses");
        CallAsk.Answer answer = runner(caller, registry()).call(new CallAsk(CALLEE.coordinate(), List.of(),
                        List.of(new CallAsk.Value(ACCOUNT, "key", value.type(), value.value()))).json(),
                Optional.empty(), status -> { }, event -> { });
        assertEquals("done", answer.ending(), answer.why());
        assertEquals("work-key", Files.readString(callee.resolve("seen.txt")));
    }

    @Test
    void theChildsCardShowsOnTheParent() throws Exception {
        callee("");
        List<TelemetryEvent.Status> card = new CopyOnWriteArrayList<>();
        CallAsk.Answer answer = runner(caller("from-caller"), registry()).call(
                new CallAsk(CALLEE.coordinate(), List.of(), List.of()).json(), Optional.empty(), card::add, event -> { });
        assertEquals("done", answer.ending(), answer.why());
        assertEquals("waiting on callee", card.getFirst().headline());
        assertTrue(card.getLast().isNone(), "the card goes with the call");

        CoreEvent.RunStatus child = new CoreEvent.RunStatus("child-1", "sdk", StoredStatus.of(
                new TelemetryEvent.Status("sdk", "Signing in", 1, 3, List.of(), List.of(), false), List.of()));
        assertEquals(Optional.of(new CoreEvent.RunStatus("parent-1", "sdk", child.status())),
                CallRunner.forwarded(child, "parent-1"));
        assertEquals(Optional.empty(), CallRunner.forwarded(
                new CoreEvent.RunOutput(CoreEvent.RunOutput.Stream.values()[0], "x"), "parent-1"));
    }

    @Test
    void aBotItDoesNotLinkIsRefused() throws Exception {
        callee("");
        CallAsk.Answer answer = runner(caller("from-caller"), registry()).call(
                new CallAsk(GROUP + ":stranger", List.of(), List.of()).json(), Optional.empty(), status -> { }, event -> { });
        assertEquals("failed", answer.ending());
        assertTrue(answer.why().contains("is not a bot this one links"), answer.why());
    }

    @SuppressWarnings("unused") // its type is what a test reads
    private static Secret secret() {
        return Secret.of("x");
    }

    /** The called bot: a group {@code Login} of {@code name()} and {@code key()}, and a main of {@code body}. */
    private Path callee(String body) throws IOException {
        Path dir = BotFolders.folder(root, GROUP, "callee", "callee");
        Files.writeString(dir.resolve("src/main/java/com/callee/Main.java"), """
                package com.callee;

                import com.callee.params.bot.Login;

                public class Main {
                    public static void main(String[] args) throws Exception {
                        %s
                    }
                }
                """.formatted(body));
        Path group = dir.resolve("starting-params/bot/Login.java");
        Files.createDirectories(group.getParent());
        Files.writeString(group, """
                package com.callee.params.bot;

                import com.botmaker.bot.params.Param;
                import com.botmaker.bot.secrets.Secret;

                @Param
                public class Login {
                    @Param.FromCaller
                    public String name() {
                        return "starter";
                    }

                    @Param.FromCaller
                    public Secret key() {
                        return Secret.of("own-key");
                    }
                }
                """);
        return dir;
    }

    /**
     * A caller linking the callee, its own group {@code Account} of the types the callee takes: {@code user()} gives
     * {@code name} in its {@code params/} and {@code caller-start} in its {@code starting-params/}.
     */
    private Path caller(String name) throws IOException {
        Path dir = BotFolders.folder(root, GROUP, "caller", "caller", GROUP + ":callee:1.0.0-SNAPSHOT");
        String group = """
                package com.caller.params.bot;

                import com.botmaker.bot.params.Param;
                import com.botmaker.bot.secrets.Secret;

                @Param
                public class Account {
                    public String user() {
                        return "%s";
                    }

                    public Secret key() {
                        return Secret.of("caller-key");
                    }
                }
                """;
        for (String file : List.of("starting-params/bot/Account.java",
                "src/main/java/com/caller/params/bot/Account.java")) {
            Path path = dir.resolve(file);
            Files.createDirectories(path.getParent());
            Files.writeString(path, group.formatted(file.startsWith("starting") ? "caller-start" : name));
        }
        return dir;
    }

    private CallRunner runner(Path caller, RunRegistry registry) {
        return new CallRunner(caller, () -> true, BotFolders.places(root), this::libraries, registry);
    }

    private RunRegistry registry() {
        return new RunRegistry(root.resolve("live"), RunRegistry.Alive.PROCESSES);
    }

    private List<String> libraries(Path dir) {
        try {
            return List.of(Path.of(Calls.class.getProtectionDomain().getCodeSource().getLocation().toURI())
                    .toString());
        } catch (URISyntaxException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Until a run {@code parent} called is held by its own process. */
    private static void awaitChild(RunRegistry registry, String parent) throws InterruptedException {
        long until = System.nanoTime() + Duration.ofSeconds(30).toNanos();
        long self = ProcessHandle.current().pid();
        while (System.nanoTime() < until) {
            if (registry.live().stream().anyMatch(run -> run.parent().equals(parent) && run.pid() != self)) return;
            Thread.sleep(50);
        }
        throw new AssertionError("the call is not live under its caller: " + registry.live());
    }

    @Test
    void aCalledRunsLinesReachItsCallersConsoleNamedByTheCalledBot() {
        List<TraceLine> heard = new CopyOnWriteArrayList<>();
        RunTelemetry.Listener console = new RunTelemetry.Listener() {
            @Override
            public void trace(TraceLine line) {
                heard.add(line);
            }

            @Override
            public void frame(byte[] payload) {
            }
        };
        TraceLine said = new TraceLine(Instant.EPOCH, TraceLine.Level.INFO, "Emulator", "click {1, 2}", 1, "", "", "",
                OptionalInt.empty(), Optional.empty());

        CallRunner.tracedAs(CALLEE, console).trace(said);
        CallRunner.tracedAs(CALLEE, CallRunner.tracedAs(CalledBot.from(GROUP + ":caller"), console)).trace(said);

        assertEquals(List.of("callee · Emulator", "caller · callee · Emulator"),
                heard.stream().map(TraceLine::source).toList());
        assertEquals("click {1, 2}", heard.getFirst().text());
    }
}
