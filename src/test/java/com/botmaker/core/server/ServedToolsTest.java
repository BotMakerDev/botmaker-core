// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.server;

import com.botmaker.core.assist.CoreHome;
import com.botmaker.core.assist.LiveBot;
import com.botmaker.core.assist.PluginTools;
import com.botmaker.core.assist.RunLog;
import com.botmaker.core.calls.HomeRuns;
import com.botmaker.core.edit.EditResult;
import com.botmaker.core.run.claims.RunRegistry;
import com.botmaker.shared.tools.UserDirs;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.json.jackson2.JacksonMcpJsonMapper;
import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.lang.reflect.Proxy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ServedToolsTest {

    private static final CoreServer.Idle SLOW = new CoreServer.Idle(Duration.ofMinutes(10), Duration.ofSeconds(30));

    private final McpJsonMapper json = new JacksonMcpJsonMapper(new ObjectMapper());

    /**
     * A client's tool never takes a name the core serves (plan 2026-11-30 core coexistence): a Studio attaching used
     * to take an assistant's {@code open_project} and drop the core's home and run tools.
     */
    @Test
    void aClientsToolNeverShadowsTheCores() throws Exception {
        ServedTools tools = new ServedTools();
        CoreHome.Host host = anyHost();
        try (RunLog log = new RunLog(Clock.systemUTC(), () -> false)) {
            tools.fallback(CoreHome.served(json, host, log));
            tools.held(CoreHome.device(json));
            tools.lasting(CoreHome.lasting(json, host));
            tools.own(Path.of("/bots/abot"), anyBot());
            assertTrue(tools.chosen().containsKey("device"), "with no client");

            Channel studio = new Channel("studio", null, null);
            tools.register(studio, new Request.Tools(1,
                    List.of(tool("run_bot"), tool("open_project"), tool("ui")), false));
            Map<String, SyncToolSpecification> chosen = tools.chosen();
            Set<String> served = chosen.keySet();
            assertTrue(served.containsAll(List.of("ui", "device", "list_projects", "read_trace", "reports",
                    "list_files", "core_status", "quit_core", "close_project", "reload_plugins")), served::toString);
            // The client's own are described by their names here; the core's are not.
            assertNotEquals("run_bot", chosen.get("run_bot").tool().description());
            assertNotEquals("open_project", chosen.get("open_project").tool().description());
        }
    }

    @Test
    void aNameServedBeforeAndAfterIsNeverAbsent() throws Exception {
        ServedTools tools = new ServedTools();
        CoreHome.Host host = anyHost();
        Set<String> live = new HashSet<>();
        List<Set<String>> samples = new ArrayList<>();
        try (RunLog log = new RunLog(Clock.systemUTC(), () -> false)) {
            tools.fallback(CoreHome.served(json, host, log));
            tools.lasting(CoreHome.lasting(json, host));
            tools.serveOn(new ServedTools.Surface() {
                @Override
                public void add(SyncToolSpecification tool) {
                    live.add(tool.tool().name());
                    samples.add(Set.copyOf(live));
                }

                @Override
                public void remove(String name) {
                    live.remove(name);
                    samples.add(Set.copyOf(live));
                }

                @Override
                public void changed() {
                }
            });
            Set<String> before = Set.copyOf(live);
            Channel studio = new Channel("studio", null, null);
            samples.clear();
            tools.register(studio, new Request.Tools(1, List.of(tool("run_bot"), tool("ui")), true));
            tools.own(Path.of("/bots/abot"), anyBot());
            tools.register(studio, new Request.Tools(2, List.of(), false));
            Set<String> stayed = new HashSet<>(before);
            stayed.retainAll(live);
            assertTrue(stayed.contains("run_bot"), stayed::toString);
            for (Set<String> sample : samples) assertTrue(sample.containsAll(stayed), sample::toString);
        }
    }

    /** A tool only Studio serves acts on Studio's bot, so a session working on another is refused (plan 2026-11-30). */
    @Test
    void aProjectToolOfStudioRefusesASessionOnAnotherBot() throws Exception {
        Path a = Path.of("/bots/abot");
        Path b = Path.of("/bots/bbot");
        ServedTools tools = new ServedTools();
        McpSessions sessions = new McpSessions(Clock.systemUTC());
        tools.bySessions(sessions);
        FakeClient studio = new FakeClient(tools);
        resolving(tools, sessions, b, studio.channel, b);
        tools.register(studio.channel, new Request.Tools(1,
                List.of(tool("versions"), tool("ui"), tool("show_project")), true));
        sessions.opened("one", a);

        McpSchema.CallToolResult refused = callAs("one", tools, "versions", Map.of());
        assertTrue(refused.isError(), text(refused));
        assertTrue(text(refused).contains("abot") && text(refused).contains("bbot"), text(refused));
        assertEquals(List.of(), studio.asked);

        assertEquals("studio", text(callAs("two", tools, "versions", Map.of())), "a session on no bot follows Studio");
        assertEquals("studio", text(callAs("one", tools, "ui", Map.of())), "the screen is Studio's whoever asks");
        assertEquals("studio", text(callAs("one", tools, "show_project", Map.of())));
        assertEquals(Optional.empty(), sessions.current("one"), "it asked Studio to show a bot, so it follows");
        assertEquals("studio", text(callAs("one", tools, "versions", Map.of())));
        assertEquals(List.of("RUN versions", "RUN ui", "RUN show_project", "RUN versions"), studio.asked);
    }

    @Test
    void aToolThatNeedsAScreenGoesToStudioOnTheSameBot() throws Exception {
        Path a = Path.of("/bots/abot");
        Path b = Path.of("/bots/bbot");
        ServedTools tools = new ServedTools();
        McpSessions sessions = new McpSessions(Clock.systemUTC());
        tools.bySessions(sessions);
        FakeClient studio = new FakeClient(tools);
        AtomicReference<Path> studioOn = new AtomicReference<>(a);
        tools.resolveBy((named, session) -> ServedTools.Resolved.of(a),
                (named, session) -> ServedTools.Resolved.of(a), (named, session) -> ServedTools.Resolved.of(a),
                channel -> Optional.of(studioOn.get()));
        tools.plugins(a, List.of(SyncToolSpecification.builder()
                .tool(json.readValue(tool("sdk_click"), McpSchema.Tool.class))
                .callHandler((exchange, request) -> McpSchema.CallToolResult.builder()
                        .addTextContent("no screen").isError(true)
                        .meta(Map.of(PluginTools.NEEDS_SCREEN, true)).build())
                .build()));
        tools.register(studio.channel, new Request.Tools(1, List.of(tool("sdk_click")), true));

        assertEquals("studio", text(callAs("one", tools, "sdk_click", Map.of())));
        assertEquals(List.of("ADMIT sdk_click", "RUN sdk_click"), studio.asked);
        studioOn.set(b);
        assertEquals("no screen", text(callAs("one", tools, "sdk_click", Map.of())),
                "Studio's copy would click in its own bot");
    }

    /** Studio's question on screen or plugin move holds calls on its own bot, not on another's (plan 2026-11-30). */
    @Test
    void studioAdmitsOnlyCallsOnItsBot() throws Exception {
        Path a = Path.of("/bots/abot");
        Path b = Path.of("/bots/bbot");
        ServedTools tools = new ServedTools();
        McpSessions sessions = new McpSessions(Clock.systemUTC());
        tools.bySessions(sessions);
        FakeClient studio = new FakeClient(tools);
        resolving(tools, sessions, b, studio.channel, b);
        tools.own(a, anyBot());
        tools.own(b, anyBot());
        tools.register(studio.channel, new Request.Tools(1, List.of(), true));

        callAs("one", tools, "list_files", Map.of("project", "abot"));
        assertEquals(List.of(), studio.asked);
        callAs("one", tools, "list_files", Map.of("project", "bbot"));
        assertEquals(List.of("ADMIT list_files"), studio.asked);
    }

    /** The core's plugin and run tools are held as Studio's own were: by its question or its plugin move. */
    @Test
    void studioAdmitsTheCoresPluginAndRunTools() throws Exception {
        Path b = Path.of("/bots/bbot");
        ServedTools tools = new ServedTools();
        McpSessions sessions = new McpSessions(Clock.systemUTC());
        tools.bySessions(sessions);
        FakeClient studio = new FakeClient(tools);
        resolving(tools, sessions, b, studio.channel, b);
        tools.plugins(b, List.of(answering("sdk_click")));
        tools.fallback(List.of(answering("run_bot")));
        tools.register(studio.channel, new Request.Tools(1, List.of(), true));

        callAs("one", tools, "sdk_click", Map.of());
        callAs("one", tools, "run_bot", Map.of());
        assertEquals(List.of("ADMIT sdk_click", "ADMIT run_bot"), studio.asked);
    }

    private SyncToolSpecification answering(String name) throws Exception {
        return SyncToolSpecification.builder().tool(json.readValue(tool(name), McpSchema.Tool.class))
                .callHandler((exchange, request) -> McpSchema.CallToolResult.builder()
                        .addTextContent("done").isError(false).build())
                .build();
    }

    /** Resolves a named bot under /bots, else the session's, else {@code shown}; {@code client} is on {@code its}. */
    private static void resolving(ServedTools tools, McpSessions sessions, Path shown, Channel client, Path its) {
        ServedTools.Which which = (named, session) -> ServedTools.Resolved.of(named != null
                ? Path.of("/bots", named) : sessions.current(session).orElse(shown));
        tools.resolveBy(which, which, which, channel -> channel == client ? Optional.of(its) : Optional.empty());
    }

    private static McpSchema.CallToolResult callAs(String session, ServedTools tools, String tool,
                                                   Map<String, Object> arguments) {
        return ScopedValue.where(ServedTools.SESSION, session).call(() -> tools.chosen().get(tool).callHandler()
                .apply(null, new McpSchema.CallToolRequest(tool, arguments)));
    }

    private static CoreHome.Host anyHost() {
        return (CoreHome.Host) Proxy.newProxyInstance(CoreHome.Host.class.getClassLoader(),
                new Class<?>[]{CoreHome.Host.class}, (proxy, method, args) -> null);
    }

    private static LiveBot anyBot() {
        return (LiveBot) Proxy.newProxyInstance(LiveBot.class.getClassLoader(), new Class<?>[]{LiveBot.class},
                (proxy, method, args) -> null);
    }

    /** A client's channel that answers each call at once with the text {@code studio}, keeping what it was asked. */
    private static final class FakeClient {

        final List<String> asked = new CopyOnWriteArrayList<>();
        final Channel channel;

        FakeClient(ServedTools tools) {
            ObjectMapper mapper = new ObjectMapper();
            McpJsonMapper results = new JacksonMcpJsonMapper(mapper);
            OutputStream out = new OutputStream() {
                private final ByteArrayOutputStream line = new ByteArrayOutputStream();

                @Override
                public void write(int b) throws IOException {
                    if (b != '\n') {
                        line.write(b);
                        return;
                    }
                    JsonNode call = mapper.readTree(line.toByteArray());
                    line.reset();
                    String kind = call.get("kind").asText();
                    asked.add(kind + " " + call.get("tool").asText());
                    // As Studio with no news: an admission adds nothing to the answer.
                    McpSchema.CallToolResult answer = McpSchema.CallToolResult.builder()
                            .content(kind.equals("ADMIT") ? List.of() : List.of(new McpSchema.TextContent("studio")))
                            .isError(false).build();
                    tools.called(channel, new Request.Called(1, call.get("call").asLong(),
                            results.writeValueAsString(answer)));
                }
            };
            this.channel = new Channel("studio", null, out);
        }
    }

    /** {@code core_status} hands out a fresh link to the core's dashboard, which a browser opens without the token. */
    @Test
    void coreStatusGivesADashboardLink(@TempDir Path cache) throws Exception {
        try (CoreMain.Running core = CoreMain.serve(cache, "1.0", SLOW, CoreServerTest.TEST_LIBRARIES, () -> { })) {
            String prefix = "http://127.0.0.1:" + core.server().port() + "/dashboard?key=";
            String status = core.projects().coreStatus();
            assertTrue(status.contains(prefix), status);
            Matcher link = Pattern.compile(Pattern.quote(prefix) + "[0-9a-f]+").matcher(status);
            assertTrue(link.find(), status);

            HttpResponse<Void> traded = HttpClient.newHttpClient().send(
                    HttpRequest.newBuilder(URI.create(link.group())).GET().build(),
                    HttpResponse.BodyHandlers.discarding());
            assertEquals(303, traded.statusCode(), "the key is traded for the page's cookie");
            assertFalse(core.projects().coreStatus().contains(link.group()), "each status gives a new key");
        }
    }

    /** {@code botmaker core} reads the page's feed with the token it holds, no key and no cookie (plan phase 6). */
    @Test
    void theBearerReadsTheDashboardFeed(@TempDir Path cache) throws Exception {
        try (CoreMain.Running core = CoreMain.serve(cache, "1.0", SLOW, CoreServerTest.TEST_LIBRARIES, () -> { })) {
            URI events = URI.create("http://127.0.0.1:" + core.server().port() + "/dashboard/events");
            HttpClient http = HttpClient.newHttpClient();
            HttpResponse<InputStream> feed = http.send(HttpRequest.newBuilder(events)
                    .header("Authorization", "Bearer " + CoreLauncher.token(cache)).GET().build(),
                    HttpResponse.BodyHandlers.ofInputStream());
            assertEquals(200, feed.statusCode());
            try (BufferedReader lines = new BufferedReader(new InputStreamReader(feed.body(), StandardCharsets.UTF_8))) {
                assertEquals("event: inside", lines.readLine(), "the snapshot comes first");
            }
            HttpResponse<Void> forged = http.send(HttpRequest.newBuilder(events)
                    .header("Authorization", "Bearer forged").GET().build(), HttpResponse.BodyHandlers.discarding());
            assertEquals(401, forged.statusCode());
        }
    }

    /** {@code close_project} closes what the MCP opened, and says so when nothing is open. */
    @Test
    void closeProjectClosesWhatNoClientHolds(@TempDir Path cache, @TempDir Path projects) throws Exception {
        Path project = bot(projects);
        try (CoreMain.Running core = CoreMain.serve(cache, "1.0", SLOW, CoreServerTest.TEST_LIBRARIES, () -> { })) {
            core.projects().open(project);
            assertTrue(core.projects().reloadPlugins().startsWith("mybot"), "reloaded with it open");
            assertEquals("mybot is closed.", core.projects().closeProject(false, false));
            assertTrue(core.projects().projectDir().isEmpty(), "nothing is open after");
            IllegalArgumentException none = assertThrows(IllegalArgumentException.class,
                    () -> core.projects().closeProject(false, false));
            assertEquals("No project is open.", none.getMessage());
        }
    }

    /** A project Studio holds is Studio's to close: {@code close_project} refuses and leaves it open. */
    @Test
    void closeProjectLeavesWhatStudioHolds(@TempDir Path cache, @TempDir Path projects) throws Exception {
        Path project = bot(projects);
        try (CoreMain.Running core = CoreMain.serve(cache, "1.0", SLOW, CoreServerTest.TEST_LIBRARIES, () -> { })) {
            CoreLauncher.Address at = new CoreLauncher.Address(core.server().port(), CoreLauncher.token(cache));
            try (CoreClient studio = CoreClient.connect(at, "1.0", event -> { }, () -> { })) {
                assertInstanceOf(EditResult.Accepted.class, studio.open(project));
                IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                        () -> core.projects().closeProject(false, false));
                assertEquals("Studio holds mybot: close it there.", refused.getMessage());
                assertTrue(core.projects().projectDir().isPresent(), "still open");
            }
        }
    }

    @Test
    void reloadPluginsWithNothingOpenIsRefused(@TempDir Path cache) throws Exception {
        try (CoreMain.Running core = CoreMain.serve(cache, "1.0", SLOW, CoreServerTest.TEST_LIBRARIES, () -> { })) {
            IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                    () -> core.projects().reloadPlugins());
            assertTrue(refused.getMessage().startsWith("No project is open"), refused.getMessage());
        }
    }

    /** With several bots open, a call naming one by {@code project} acts on it (plan 2026-11-29 phase 2). */
    @Test
    void aCallNamingItsProjectReachesIt(@TempDir Path cache, @TempDir Path projects) throws Exception {
        Path a = bot(projects, "abot");
        Path b = bot(projects, "bbot");
        try (CoreMain.Running core = CoreMain.serve(cache, "1.0", SLOW, CoreServerTest.TEST_LIBRARIES, () -> { })) {
            core.projects().open(a);
            core.projects().open(b);
            String listed = text(call(core, "list_files", Map.of("project", "bbot")));
            assertTrue(listed.contains("Bbot.java") && !listed.contains("Abot.java"), listed);
            assertTrue(text(call(core, "list_files", Map.of("project", "abot"))).contains("Abot.java"));
            McpSchema.CallToolResult closed = call(core, "list_files", Map.of("project", "cbot"));
            assertTrue(closed.isError() && text(closed).contains("cbot is not open (open: abot, bbot)"), text(closed));
        }
    }

    /** run_bot naming a bot that is not open starts it apart; run_state and stop name it the same way (phase 3). */
    @Test
    void runBotNamingABotThatIsNotOpenStartsItWithoutOpeningIt(@TempDir Path cache, @TempDir Path projects,
                                                               @TempDir Path data) throws Exception {
        Path a = bot(projects, "abot");
        Path b = bot(projects, "bbot");
        Files.writeString(b.resolve("src/main/java/com/bbot/Bbot.java"), "package com.bbot;\npublic class Bbot {\n"
                + "    public static void main(String[] args) throws Exception {\n        Thread.sleep(60_000);\n"
                + "    }\n}\n");
        String before = System.getProperty(UserDirs.DATA_PROPERTY);
        System.setProperty(UserDirs.DATA_PROPERTY, data.toString());
        try (CoreMain.Running core = CoreMain.serve(cache, "1.0", SLOW, CoreServerTest.TEST_LIBRARIES, () -> { })) {
            core.projects().homeRunsBy(new HomeRuns(dir -> List.of(), RunRegistry.ofThisPc()));
            core.projects().open(a);
            String bot = b.toAbsolutePath().toString();

            String started = text(call(core, "run_bot", Map.of("project", bot)));
            assertTrue(started.startsWith("Started bbot without opening it, run "), started);
            assertEquals(List.of(a.toAbsolutePath().normalize()), core.projects().projectDirs());
            String state = text(call(core, "run_state", Map.of("project", bot)));
            assertTrue(state.contains("1 run of this bot go"), state);
            McpSchema.CallToolResult listed = call(core, "list_files", Map.of("project", bot));
            assertTrue(listed.isError(), "a file tool names open bots only: " + text(listed));

            String stopped = text(call(core, "stop", Map.of("project", bot)));
            assertTrue(stopped.startsWith("Stopped 1 run"), stopped);
        } finally {
            if (before == null) System.clearProperty(UserDirs.DATA_PROPERTY);
            else System.setProperty(UserDirs.DATA_PROPERTY, before);
        }
    }

    /** A call naming none goes to the bot Studio shows, though the MCP opened another since. */
    @Test
    void aCallNamingNoneGoesToTheShownBot(@TempDir Path cache, @TempDir Path projects) throws Exception {
        Path a = bot(projects, "abot");
        Path b = bot(projects, "bbot");
        try (CoreMain.Running core = CoreMain.serve(cache, "1.0", SLOW, CoreServerTest.TEST_LIBRARIES, () -> { })) {
            CoreLauncher.Address at = new CoreLauncher.Address(core.server().port(), CoreLauncher.token(cache));
            try (CoreClient studio = CoreClient.connect(at, "1.0", event -> { }, () -> { })) {
                assertInstanceOf(EditResult.Accepted.class, studio.open(a));
                core.projects().open(b);
                String listed = text(call(core, "list_files", Map.of()));
                assertTrue(listed.contains("Abot.java") && !listed.contains("Bbot.java"), listed);
            }
        }
    }

    /** Home shown, two bots open: a call naming none is refused with the open bots' names (Review Focus 3). */
    @Test
    void aCallNamingNoneWithSeveralAndNoneShownIsRefused(@TempDir Path cache, @TempDir Path projects)
            throws Exception {
        Path a = bot(projects, "abot");
        Path b = bot(projects, "bbot");
        try (CoreMain.Running core = CoreMain.serve(cache, "1.0", SLOW, CoreServerTest.TEST_LIBRARIES, () -> { })) {
            core.projects().open(a);
            core.projects().open(b);
            for (String tool : List.of("list_files", "run_state", "close_project", "operations")) {
                McpSchema.CallToolResult refused = call(core, tool, Map.of());
                assertTrue(text(refused).contains("Several bots are open (abot, bbot): say which by project."),
                        tool + ": " + text(refused));
            }
            assertEquals("abot is closed.", text(call(core, "close_project", Map.of("project", "abot"))));
            assertEquals(List.of(b), core.projects().projectDirs());
        }
    }

    /** One bot open: no call needs to name it, and every project tool says it may. */
    @Test
    void withOneOpenNoNameIsNeeded(@TempDir Path cache, @TempDir Path projects) throws Exception {
        Path a = bot(projects, "abot");
        try (CoreMain.Running core = CoreMain.serve(cache, "1.0", SLOW, CoreServerTest.TEST_LIBRARIES, () -> { })) {
            core.projects().open(a);
            assertTrue(text(call(core, "list_files", Map.of())).contains("Abot.java"));
            Map<String, SyncToolSpecification> chosen = core.projects().servedTools().chosen();
            for (String tool : List.of("list_files", "run_bot", "close_project")) {
                assertTrue(chosen.get(tool).tool().inputSchema().get("properties") instanceof Map<?, ?> properties
                        && properties.containsKey("project"), tool);
            }
            Object home = chosen.get("list_projects").tool().inputSchema().get("properties");
            assertFalse(home instanceof Map<?, ?> properties && properties.containsKey("project"),
                    "a home tool acts on no project");
        }
    }

    private static McpSchema.CallToolResult call(CoreMain.Running core, String tool, Map<String, Object> arguments) {
        return core.projects().servedTools().chosen().get(tool).callHandler()
                .apply(null, new McpSchema.CallToolRequest(tool, arguments));
    }

    private static String text(McpSchema.CallToolResult result) {
        return String.join("\n", result.content().stream().filter(McpSchema.TextContent.class::isInstance)
                .map(content -> ((McpSchema.TextContent) content).text()).toList());
    }

    private static Path bot(Path projects) throws IOException {
        return bot(projects, "mybot");
    }

    static Path bot(Path projects, String name) throws IOException {
        Path project = projects.resolve(name);
        String type = Character.toUpperCase(name.charAt(0)) + name.substring(1);
        Path source = project.resolve("src/main/java/com/" + name + "/" + type + ".java");
        Files.createDirectories(source.getParent());
        Files.writeString(source, "package com." + name + ";\npublic class " + type + " {\n"
                + "    public static void main(String[] args) {\n    }\n}\n");
        Files.writeString(project.resolve("pom.xml"), """
                <project><modelVersion>4.0.0</modelVersion><groupId>com.%s</groupId>\
                <artifactId>%s</artifactId><version>1.0</version></project>
                """.formatted(name, name));
        return project;
    }

    private String tool(String name) throws Exception {
        return json.writeValueAsString(McpSchema.Tool.builder().name(name).description(name)
                .inputSchema(new McpSchema.JsonSchema("object", null, null, null, null, null)).build());
    }
}
