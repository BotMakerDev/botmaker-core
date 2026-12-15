// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.calls;

import com.botmaker.bot.Coordinate;
import com.botmaker.bot.calls.CallResult;
import com.botmaker.bot.calls.CalledBot;
import com.botmaker.bot.calls.Calls;
import com.botmaker.bot.params.ParamKey;
import com.botmaker.core.event.CoreEvent;
import com.botmaker.plugin.api.TraceLine;
import com.botmaker.plugin.api.managed.ManagedMarker;
import com.botmaker.core.run.RunTelemetry;
import com.botmaker.core.run.SideRunner;
import com.botmaker.core.run.agent.run.CallAsk;
import com.botmaker.core.run.claims.HeldRun;
import com.botmaker.core.run.claims.RunRegistry;
import com.botmaker.core.project.ProjectConfig;
import com.botmaker.core.project.params.ParamDeclaration;
import com.botmaker.core.run.claims.StoredStatus;
import com.botmaker.core.run.values.BotValues;
import com.botmaker.core.run.variant.RunVariants;
import com.botmaker.core.run.variant.VariantSource;
import com.botmaker.core.run.variant.Variants;
import com.botmaker.shared.ipc.IpcEnv;
import com.botmaker.shared.ipc.TelemetryEvent;
import com.botmaker.shared.ipc.TelemetryServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import javax.tools.ToolProvider;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A call of another bot, in real JVMs (plan {@code 2026-11-29-bot-calls-local.md} phase 7): a caller and a called bot
 * with no plugins, built against bot-api alone, the called bot's values its caller's.
 */
class CallRunnerTest {

    /** A groupId of this class's own: the caller's values are kept under the fork's config, shared by its tests. */
    private static final String GROUP = "com.github.x" + System.nanoTime();
    private static final CalledBot CALLEE = CalledBot.from(GROUP + ":callee:1.0.0-SNAPSHOT");
    private static final ParamKey NAME = new ParamKey(CALLEE.coordinate(), "NAME");
    private static final CallAsk.Answer.Ending DONE = CallAsk.Answer.Ending.DONE;
    private static final CallAsk.Answer.Ending FAILED = CallAsk.Answer.Ending.FAILED;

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
                        String said = Calls.bot(CalledBot.from("%s")).run().words();
                        java.nio.file.Files.writeString(java.nio.file.Path.of("result.txt"), said);
                    }
                }
                """.formatted(CALLEE));
        RunRegistry registry = registry();
        Variants.Variant build = Variants.variant(Variants.base(caller, this::libraries), Map.of());
        HeldRun held = HeldRun.open(registry, "caller").orElseThrow();
        ProcessBuilder channel = new ProcessBuilder();
        TelemetryServer server = RunTelemetry.start(event -> { }, RunTelemetry.Listener.NONE, channel,
                Optional.of(held), runner(caller, registry));
        Map<String, String> environment = new HashMap<>();
        environment.put(IpcEnv.PORT, channel.environment().get(IpcEnv.PORT));
        environment.put(IpcEnv.TOKEN, channel.environment().get(IpcEnv.TOKEN));
        try {
            Process process = SideRunner.startCall(build, held, root.resolve("end.txt"), environment);
            assertTrue(process.waitFor(60, TimeUnit.SECONDS), "the caller ends");
            assertEquals(0, process.exitValue(), Files.readString(caller.resolve("target/" + SideRunner.OUTPUT)));
        } finally {
            server.close();
            held.close();
        }
        assertEquals("done", Files.readString(caller.resolve("result.txt")));
        assertEquals("starter", Files.readString(callee.resolve("seen.txt")),
                "a call that sets nothing runs the bot on its own starting value");
        assertTrue(registry.live().isEmpty(), "neither run stays live");
    }

    @Test
    void aSetReachesOnlyThisCallersCall() throws Exception {
        Path callee = callee("""
                java.nio.file.Files.writeString(java.nio.file.Path.of("seen.txt"), new Login().name());
                """);
        Path caller = caller("from-caller");
        CallRunner runner = runner(caller, registry());

        CallAsk.Answer set = runner.call(CallAsk.of(CALLEE,
                        List.of(CallAsk.Value.of(NAME, "\"set \\\"now\\\"\""))).json(),
                Optional.empty(), status -> { }, event -> { });
        assertEquals(DONE, set.ending(), set.why());
        assertEquals("set \"now\"", Files.readString(callee.resolve("seen.txt")));

        CallAsk.Answer again = runner.call(CallAsk.of(CALLEE, List.of()).json(), Optional.empty(),
                status -> { }, event -> { });
        assertEquals(DONE, again.ending(), again.why());
        assertEquals("starter", Files.readString(callee.resolve("seen.txt")),
                "the set went with its call; the bot runs on its own starting value");
    }

    @Test
    void aSetOfAParameterTheBotLacksFailsTheCall() throws Exception {
        callee("");
        CallAsk.Answer answer = runner(caller("from-caller"), registry()).call(CallAsk.of(CALLEE,
                        List.of(CallAsk.Value.of(new ParamKey(CALLEE.coordinate(), "NOTHING"), "\"x\""))).json(),
                Optional.empty(), status -> { }, event -> { });
        assertEquals(FAILED, answer.ending(), answer.why());
        assertTrue(answer.why().contains("has no parameter"), answer.why());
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
                .call(CallAsk.of(CALLEE, List.of()).json(), Optional.of(held), status -> { },
                        event -> { }));
        awaitChild(registry, held.runId());
        parent.destroyForcibly();
        CallAsk.Answer answer = call.get(15, TimeUnit.SECONDS);
        assertEquals(CallAsk.Answer.Ending.STOPPED, answer.ending(), answer.why());
        held.close();
        assertTrue(registry.live().isEmpty(), "neither run nor its claim stays: " + registry.live());
    }

    @Test
    void aCallOfAFolderThatDoesNotCompileFails() throws Exception {
        callee("this is not Java;\n");
        CallAsk.Answer answer = runner(caller("from-caller"), registry()).call(
                CallAsk.of(CALLEE, List.of()).json(), Optional.empty(), status -> { }, event -> { });
        assertEquals(FAILED, answer.ending());
        assertTrue(answer.why().startsWith("callee doesn't compile: "), answer.why());
    }

    @Test
    void endingFailSaysWhy() throws Exception {
        callee("com.botmaker.bot.calls.Ending.fail(\"no account\");\n");
        CallAsk.Answer answer = runner(caller("from-caller"), registry()).call(
                CallAsk.of(CALLEE, List.of()).json(), Optional.empty(), status -> { }, event -> { });
        assertEquals(new CallResult.Failed("no account"), answer.result());
    }

    @Test
    void anExceptionSaysWhatItWas() throws Exception {
        callee("throw new IllegalStateException(\"the door is shut\");\n");
        CallAsk.Answer answer = runner(caller("from-caller"), registry()).call(
                CallAsk.of(CALLEE, List.of()).json(), Optional.empty(), status -> { }, event -> { });
        assertEquals(new CallResult.Failed("IllegalStateException: the door is shut"), answer.result());
    }

    @Test
    void aSetThatDoesNotCompileFailsTheCallNamingIt() throws Exception {
        Path callee = callee("""
                java.nio.file.Files.writeString(java.nio.file.Path.of("seen.txt"), new Login().name());
                """);
        CallAsk.Answer answer = runner(caller("from-caller"), registry()).call(CallAsk.of(CALLEE,
                        List.of(CallAsk.Value.of(NAME, "42"))).json(),
                Optional.empty(), status -> { }, event -> { });
        assertEquals(FAILED, answer.ending(), answer.why());
        assertTrue(answer.why().startsWith("callee was not called: "), answer.why());
        assertTrue(Files.notExists(callee.resolve("seen.txt")), "the bot never ran");
    }

    @Test
    void theCalledBotRunsOnTheValuesItsTopKeepsForIt() throws Exception {
        Path callee = callee("""
                java.nio.file.Files.writeString(java.nio.file.Path.of("seen.txt"), new Login().name());
                """);
        Path caller = caller("from-caller");
        BotValues top = RunVariants.values(ProjectConfig.forDirectory(caller)).orElseThrow();
        BotValues kept = top.calls(CALLEE.coordinate());
        BotValues own = RunVariants.values(ProjectConfig.forDirectory(callee)).orElseThrow();
        ParamDeclaration name = RunVariants.Values.ofCalled(ProjectConfig.forDirectory(callee), kept).declared()
                .parameters().stream().filter(each -> each.name().equals("name")).findFirst().orElseThrow();
        try {
            assertEquals(Optional.empty(), kept.write(name, "\"kept by the caller\"", "edit"));
            CallRunner runner = runner(caller, registry());

            CallAsk.Answer answer = runner.call(CallAsk.of(CALLEE, List.of()).json(), Optional.empty(),
                    status -> { }, event -> { });

            assertEquals(DONE, answer.ending(), answer.why());
            assertEquals("kept by the caller", Files.readString(callee.resolve("seen.txt")));
            assertEquals(Optional.empty(), own.body(name.key()), "the bot's own values are not the caller's");
            assertTrue(Files.isRegularFile(top.folder().resolve("calls").resolve(GROUP).resolve("callee")
                    .resolve("src/main/java/com/callee/params/bot/Login.java")), "kept in the caller's project");
        } finally {
            kept.forget(name.key(), "undo");
        }
    }

    @Test
    void twoCopiesShareValues() throws Exception {
        Path callee = callee("""
                java.nio.file.Files.writeString(java.nio.file.Path.of("seen.txt"), new Login().name());
                """);
        CalledBot other = CalledBot.from(GROUP + ":callee:2.0.0-SNAPSHOT");
        Path caller = caller("from-caller", CALLEE.toString(), other.toString());
        BotValues kept = RunVariants.values(ProjectConfig.forDirectory(caller)).orElseThrow()
                .calls(CALLEE.coordinate());
        ParamDeclaration name = RunVariants.Values.ofCalled(ProjectConfig.forDirectory(callee), kept).declared()
                .parameters().stream().filter(each -> each.name().equals("name")).findFirst().orElseThrow();
        try {
            assertEquals(Optional.empty(), kept.write(name, "\"one for both\"", "edit"));
            CallRunner runner = runner(caller, registry());

            assertEquals(List.of(CALLEE, other), CallTree.of(caller, true, BotFolders.places(root)).nodes().stream()
                    .map(CallTree.Node::bot).toList(), "two copies, two nodes");
            for (CalledBot copy : List.of(CALLEE, other)) {
                Files.deleteIfExists(callee.resolve("seen.txt"));
                CallAsk.Answer answer = runner.call(CallAsk.of(copy, List.of()).json(), Optional.empty(),
                        status -> { }, event -> { });
                assertEquals(DONE, answer.ending(), answer.why());
                assertEquals("one for both", Files.readString(callee.resolve("seen.txt")), copy.toString());
            }
        } finally {
            kept.forget(name.key(), "undo");
        }
    }

    @Test
    void aCalledValueThatDoesNotCompileRefusesTheTopsStart() throws Exception {
        Path callee = callee("");
        Path caller = caller("from-caller");
        BotValues kept = RunVariants.values(ProjectConfig.forDirectory(caller)).orElseThrow().calls(CALLEE.coordinate());
        ParamDeclaration name = RunVariants.Values.ofCalled(ProjectConfig.forDirectory(callee), kept)
                .declared().parameters().stream().filter(each -> each.name().equals("name")).findFirst()
                .orElseThrow();
        try {
            assertEquals(Optional.empty(), kept.write(name, "42", "edit"));

            IOException refused = assertThrows(IOException.class, () -> runner(caller, registry()).prepare());

            assertTrue(refused.getMessage().startsWith("callee: "), refused.getMessage());
        } finally {
            kept.forget(name.key(), "undo");
        }
    }

    @Test
    void theTreeIsBuiltBeforeTheStartAndACallReusesIt() throws Exception {
        callee("");
        TreeVariants tree = TreeVariants.of(caller("from-caller"), () -> true, BotFolders.places(root),
                this::libraries, List.of(), Map.of());
        tree.prepare();

        RunVariants.Start first = tree.forCall(CALLEE, Map.of()).start();

        assertEquals(first.variant(), tree.forCall(CALLEE, Map.of()).start().variant(), "built once, before the start");
        assertEquals(List.of(CALLEE), tree.tree().nodes().stream().map(CallTree.Node::bot).toList());
    }

    @Test
    void aTypesPickFillsTheCalledBotsOwnParameterOfThatType() throws Exception {
        Path callee = callee("""
                java.nio.file.Files.writeString(java.nio.file.Path.of("seen.txt"), new Login().name());
                """);
        TreeVariants tree = TreeVariants.of(caller("from-caller"), () -> true, BotFolders.places(root),
                this::libraries, List.of(), Map.of(String.class.getName(), List.of("\"pooled\"")));

        CallAsk.Answer answer = new CallRunner(tree, registry()).call(
                CallAsk.of(CALLEE, List.of()).json(), Optional.empty(), status -> { }, event -> { });

        assertEquals(DONE, answer.ending(), answer.why());
        assertEquals("pooled", Files.readString(callee.resolve("seen.txt")),
                "a pool for String dealt the top run fills the called bot's own String parameter");
    }

    @Test
    void theChildsCardShowsOnTheParent() throws Exception {
        callee("");
        List<TelemetryEvent.Status> card = new CopyOnWriteArrayList<>();
        CallAsk.Answer answer = runner(caller("from-caller"), registry()).call(
                CallAsk.of(CALLEE, List.of()).json(), Optional.empty(), card::add, event -> { });
        assertEquals(DONE, answer.ending(), answer.why());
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
                CallAsk.of(CalledBot.of(Coordinate.of(GROUP, "stranger"), "1.0"), List.of()).json(), Optional.empty(), status -> { }, event -> { });
        assertEquals(FAILED, answer.ending());
        assertTrue(answer.why().contains("is not a bot this one links"), answer.why());
    }

    @Test
    void aRowsPluginParameterReachesACalledBotThatNeverKeptAValue() throws Exception {
        Path callee = callee("""
                java.nio.file.Files.writeString(java.nio.file.Path.of("seen.txt"),
                        new com.callee.params.plugin.Game().place());
                """);
        Path game = callee.resolve("src/main/java/com/callee/params/plugin/Game.java");
        Files.createDirectories(game.getParent());
        Files.writeString(game, """
                package com.callee.params.plugin;

                import com.botmaker.bot.params.Param;
                import com.plug.PlugValue;

                @Param
                public class Game {
                    @PlugValue(PlugValue.Id.PLACE)
                    public String place() {
                        return "its-own";
                    }
                }
                """);
        pluginJar = pluginJar();
        ParamKey place = new ParamKey(Coordinate.of(GROUP, "plug"), "PLACE");
        TreeVariants tree = TreeVariants.of(caller("from-caller"), () -> true, BotFolders.places(root),
                this::libraries, List.of(new VariantSource.Layer("the pool row", Map.of(place, "\"the-callers\""))),
                Map.of());

        CallAsk.Answer answer = new CallRunner(tree, registry()).call(
                CallAsk.of(CALLEE, List.of()).json(), Optional.empty(), status -> { }, event -> { });

        assertEquals(DONE, answer.ending(), answer.why());
        assertEquals("the-callers", Files.readString(callee.resolve("seen.txt")),
                "the plugin's marker is known from the called bot's class path, though no owners.properties names it");
    }

    @Test
    void aPickLentToCallsIsLaidOverTheOtherLayers() throws Exception {
        Path callee = callee("""
                java.nio.file.Files.writeString(java.nio.file.Path.of("seen.txt"),
                        new com.callee.params.plugin.Game().place());
                """);
        Path game = callee.resolve("src/main/java/com/callee/params/plugin/Game.java");
        Files.createDirectories(game.getParent());
        Files.writeString(game, """
                package com.callee.params.plugin;

                import com.botmaker.bot.params.Param;
                import com.plug.PlugValue;

                @Param
                public class Game {
                    @PlugValue(PlugValue.Id.PLACE)
                    public String place() {
                        return "its-own";
                    }
                }
                """);
        pluginJar = pluginJar();
        ParamKey place = new ParamKey(Coordinate.of(GROUP, "plug"), "PLACE");
        TreeVariants tree = TreeVariants.of(caller("from-caller"), () -> true, BotFolders.places(root),
                this::libraries, List.of(new VariantSource.Layer("the pool row", Map.of(place, "\"shared\""))),
                Map.of(), new VariantSource.Layer("lent to calls", Map.of(place, "\"lent\"")));

        CallAsk.Answer answer = new CallRunner(tree, registry()).call(
                CallAsk.of(CALLEE, List.of()).json(), Optional.empty(), status -> { }, event -> { });

        assertEquals(DONE, answer.ending(), answer.why());
        assertEquals("lent", Files.readString(callee.resolve("seen.txt")), "the lent pick is laid last");
    }

    /** A plugin jar of {@code GROUP:plug}: its marker {@code com.plug.PlugValue}, its pom declaring the plugin. */
    private Path pluginJar() throws Exception {
        Path src = root.resolve("plug-src/com/plug/PlugValue.java");
        Files.createDirectories(src.getParent());
        Files.writeString(src, """
                package com.plug;

                import com.botmaker.plugin.api.managed.ManagedMarker;
                import java.lang.annotation.ElementType;
                import java.lang.annotation.Retention;
                import java.lang.annotation.RetentionPolicy;
                import java.lang.annotation.Target;

                @ManagedMarker
                @Retention(RetentionPolicy.RUNTIME)
                @Target(ElementType.METHOD)
                public @interface PlugValue {
                    Id value();

                    enum Id { PLACE }
                }
                """);
        Path classes = root.resolve("plug-classes");
        Files.createDirectories(classes);
        int status = ToolProvider.getSystemJavaCompiler().run(null, null, null, "-d", classes.toString(),
                "-cp", codeSource(ManagedMarker.class), src.toString());
        assertEquals(0, status, "the plugin's marker compiles");
        Path jar = root.resolve("plug.jar");
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar));
             var files = Files.walk(classes)) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                out.putNextEntry(new JarEntry(classes.relativize(file).toString().replace('\\', '/')));
                out.write(Files.readAllBytes(file));
                out.closeEntry();
            }
            out.putNextEntry(new JarEntry("META-INF/maven/" + GROUP + "/plug/pom.xml"));
            out.write(("<project><groupId>" + GROUP + "</groupId><artifactId>plug</artifactId><properties>"
                    + "<botmaker.plugin>com.plug.Plug</botmaker.plugin></properties></project>")
                    .getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
        }
        return jar;
    }

    private static String codeSource(Class<?> type) throws URISyntaxException {
        return Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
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
        Path group = dir.resolve("src/main/java/com/callee/params/bot/Login.java");
        BotFolders.marker(group, "NAME", "KEY");
        Files.writeString(group, """
                package com.callee.params.bot;

                import com.botmaker.bot.params.Param;
                import com.botmaker.bot.secrets.Secret;

                @Param
                public class Login {
                    @CalleeParam(CalleeParam.Id.NAME)
                    public String name() {
                        return "starter";
                    }

                    @CalleeParam(CalleeParam.Id.KEY)
                    public Secret key() {
                        return Secret.of("own-key");
                    }
                }
                """);
        return dir;
    }

    /**
     * A caller linking the callee, its own group {@code Account} of the types the callee takes: {@code user()} gives
     * {@code name} in its {@code params/}.
     */
    private Path caller(String name) throws IOException {
        return caller(name, GROUP + ":callee:1.0.0-SNAPSHOT");
    }

    /** The caller, linking each of {@code links} ({@code groupId:artifactId:version}). */
    private Path caller(String name, String... links) throws IOException {
        Path dir = BotFolders.folder(root, GROUP, "caller", "caller", links);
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
        Path path = dir.resolve("src/main/java/com/caller/params/bot/Account.java");
        Files.createDirectories(path.getParent());
        Files.writeString(path, group.formatted(name));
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
            List<String> jars = new ArrayList<>(List.of(codeSource(Calls.class)));
            if (pluginJar != null) jars.addAll(List.of(pluginJar.toString(), codeSource(ManagedMarker.class)));
            return jars;
        } catch (URISyntaxException e) {
            throw new IllegalStateException(e);
        }
    }

    /** A plugin jar the bots are built with too; none for most tests. */
    private Path pluginJar;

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
            public void frame(String runId, boolean lone, byte[] payload) {
            }
        };
        TraceLine said = new TraceLine(Instant.EPOCH, TraceLine.Level.INFO, "Emulator", "click {1, 2}", 1, "", "", "",
                OptionalInt.empty(), Optional.empty());

        CallRunner.tracedAs(CALLEE, console).trace(said);
        CallRunner.tracedAs(CALLEE, CallRunner.tracedAs(CalledBot.from(GROUP + ":caller:1.0.0-SNAPSHOT"), console)).trace(said);

        assertEquals(List.of("callee · Emulator", "caller · callee · Emulator"),
                heard.stream().map(TraceLine::source).toList());
        assertEquals("click {1, 2}", heard.getFirst().text());
    }
}
