// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.server;

import com.botmaker.core.CoreJson;
import com.botmaker.core.assist.LiveBot;
import com.botmaker.core.assist.McpTools;
import com.botmaker.core.assist.PluginTools;
import com.botmaker.core.event.CoreEvent;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.json.jackson2.JacksonMcpJsonMapper;
import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.server.McpSyncServerExchange;
import io.modelcontextprotocol.spec.McpSchema;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * The tools the core's MCP serves (plan phase 10d): its own over the open projects' files, its plugins', home and run
 * tools, and each attached client's, registered over its channel ({@link Request.Tools}) and forwarded to it call by
 * call ({@link Reply.Call}). A client's tool never takes a name the core serves (plan 2026-11-30 core coexistence),
 * so a Studio attaching changes nothing an assistant already calls: it adds its screen, versions and window tools,
 * which come and go with it.
 *
 * <p>Two callers are kept apart. A call naming no project goes to the bot its MCP session works on
 * ({@link McpSessions}); a client's tool acts on the client's bot, so it is refused to a session on another one
 * ({@link #ANY_SESSION} excepted). A plugin's tool that needs a screen is answered by the client on the same bot.
 *
 * <p>A call of the core's own tool on the bot of the client with a screen is first admitted by that client
 * ({@link Request.Tools#admits}): a question on screen or a plugin move in Studio holds it, as Studio's own tools are
 * held there.
 */
public final class ServedTools {

    /** How long a forwarded call may take: a {@code ui} press waits on a window, a run on the bot. */
    static final Duration CALL_TIMEOUT = Duration.ofMinutes(15);
    /** How long a client may take to admit a call of the core's own tool. */
    static final Duration ADMIT_TIMEOUT = Duration.ofSeconds(30);

    /** The argument a project tool names its bot by (plan 2026-11-29 phase 2: several bots open). */
    static final String PROJECT = "project";
    /**
     * The core's home and run tools that act on one open project, so they take {@link #PROJECT} too; the others
     * ({@code list_projects}, {@code open_project}, {@code core_status}, …) act on none.
     */
    static final Set<String> ON_A_PROJECT = Set.of("run_bot", "stop", "run_state", "answer", "read_trace", "reports",
            "close_project", "reload_plugins", "operations", "bot_calls");
    /**
     * The run tools whose {@link #PROJECT} may name a bot that is not open (plan 2026-11-29 phase 3): its runs start,
     * go and stop without opening it.
     */
    static final Set<String> ANY_BOT = Set.of("run_bot", "stop", "run_state", "read_trace");
    /**
     * The tools of {@link #ON_A_PROJECT} that act on an open plugin project too (plan
     * {@code 2026-12-19-plugin-project.md} phase 1); every other refuses one, saying it works on a bot.
     */
    static final Set<String> ON_A_PLUGIN = Set.of("close_project");
    /**
     * A client's tools any session may call, whatever bot it works on: the client's window ({@code ui},
     * {@code quit_studio}, {@code show_project}), and what acts on no open bot.
     */
    private static final Set<String> ANY_SESSION =
            Set.of("ui", "quit_studio", "show_project", "list_bots", "create_project");
    /** The open project a call of a tool acting on one runs on, bound while it runs. */
    private static final ScopedValue<Path> CALLED_ON = ScopedValue.newInstance();
    /** The MCP session whose call runs on this thread. */
    static final ScopedValue<String> SESSION = ScopedValue.newInstance();

    /** Which open project a call acts on. */
    interface Which {
        /**
         * The open project {@code named} names, its folder name or its folder; with none named, the one
         * {@code session} works on (refused if it closed), else the bot Studio shows, else the only one open. Refused
         * with the words to answer; neither with none open.
         */
        Resolved resolve(String named, String session);
    }

    /** What serves the tools: the MCP server. */
    interface Surface {
        /** Serves {@code tool}, in place of one of its name. */
        void add(SyncToolSpecification tool);

        void remove(String name);

        /** The list changed. */
        void changed();
    }

    /** An open project's folder, or why a call has none; neither with none open. */
    record Resolved(Path dir, String refused) {

        static final Resolved NONE_OPEN = new Resolved(null, null);

        static Resolved of(Path dir) {
            return new Resolved(dir, null);
        }

        static Resolved refused(String why) {
            return new Resolved(null, why);
        }
    }

    private final McpJsonMapper json = new JacksonMcpJsonMapper(new ObjectMapper());
    private final AtomicLong calls = new AtomicLong();
    private final Map<Long, Pending> pending = new ConcurrentHashMap<>();
    /** Each client's tools by name, in the order registered; guarded by this. */
    private final Map<Channel, Map<String, SyncToolSpecification>> theirs = new LinkedHashMap<>();
    /** The client the core's own tools ask first, the last one that said it admits. */
    private volatile Channel admitting;
    private volatile Which projects = (named, session) -> Resolved.NONE_OPEN;
    /** As {@link #projects}, a named bot that is not open found too: the tools of {@link #ANY_BOT}. */
    private volatile Which bots = (named, session) -> Resolved.NONE_OPEN;
    /** As {@link #projects}, an open plugin project resolved too: the tools of {@link #ON_A_PLUGIN}. */
    private volatile Which any = (named, session) -> Resolved.NONE_OPEN;
    /** The bot a client is on; empty on none. */
    private volatile Function<Channel, Optional<Path>> on = channel -> Optional.empty();
    private volatile McpSessions sessions = new McpSessions(Clock.systemUTC());
    /** The core's own tools over each open project's files, by its folder, in the order they opened. */
    private final Map<Path, List<SyncToolSpecification>> own = new LinkedHashMap<>();
    /** The core's home and run tools. */
    private List<SyncToolSpecification> fallback = List.of();
    /** Each open project's bound plugins' tools with no screen. */
    private final Map<Path, List<SyncToolSpecification>> plugins = new LinkedHashMap<>();
    /** The catalog's plugins' tools, bound with no project open. */
    private List<SyncToolSpecification> homePlugins = List.of();
    /** What each project tool is served as, by name: kept while its tool stays the same, so it stays served. */
    private final Map<String, SyncToolSpecification> routed = new LinkedHashMap<>();
    /** The core's tools that act on something of this PC ({@link #held}). */
    private List<SyncToolSpecification> held = List.of();
    /** The core's tools about itself. */
    private List<SyncToolSpecification> lasting = List.of();
    /** Every tool served now by name, so a change removes and adds exactly what changed. */
    private final Map<String, SyncToolSpecification> served = new LinkedHashMap<>();
    /** Every call of a served tool, told to the clients ({@link #watch}). */
    private final ToolCallLog log = new ToolCallLog(json, Clock.systemUTC());
    private Surface surface;

    /** A call sent to a client, answered by its {@link Request.Called}. */
    private record Pending(Channel channel, CompletableFuture<String> answer) {
    }

    /**
     * {@code told} hears the calls kept so far, then every call of a served tool as it begins and ends, until the
     * returned stop: a client's channel, with or without a project open.
     */
    Runnable watch(Consumer<CoreEvent> told) {
        return log.watch(told);
    }

    /** Serves on {@code server} from now on what was registered before. */
    void serveOn(McpSyncServer server) {
        serveOn(new Surface() {
            @Override
            public void add(SyncToolSpecification tool) {
                server.addTool(tool);
            }

            @Override
            public void remove(String name) {
                server.removeTool(name);
            }

            @Override
            public void changed() {
                server.notifyToolsListChanged();
            }
        });
    }

    synchronized void serveOn(Surface surface) {
        this.surface = surface;
        refresh();
    }

    /** Which open project each call acts on, and the bot each client is on, from now on. */
    void resolveBy(Which projects, Which bots, Which any, Function<Channel, Optional<Path>> on) {
        this.projects = projects;
        this.bots = bots;
        this.any = any;
        this.on = on;
    }

    /** What each MCP session works on, from now on. */
    void bySessions(McpSessions sessions) {
        this.sessions = sessions;
    }

    /**
     * The project the running call of a tool acting on one runs on, open, or for {@link #ANY_BOT} a bot's folder that
     * may not be; empty outside one.
     */
    static Optional<Path> calledOn() {
        return CALLED_ON.isBound() ? Optional.of(CALLED_ON.get()) : Optional.empty();
    }

    /** The MCP session whose call runs on this thread; empty for a call of no session. */
    static Optional<String> callingSession() {
        return SESSION.isBound() ? Optional.of(SESSION.get()) : Optional.empty();
    }

    /** The core's own tools over {@code bot}, the files of the open project {@code dir}; a null {@code bot} drops them. */
    synchronized void own(Path dir, LiveBot bot) {
        if (bot == null) own.remove(dir);
        else own.put(dir, McpTools.own(json, bot));
        refresh();
    }

    /** The core's own home and run tools ({@code CoreHome}). */
    synchronized void fallback(List<SyncToolSpecification> tools) {
        fallback = List.copyOf(tools);
        refresh();
    }

    /** The core's tools about itself ({@code core_status}, {@code quit_core}). */
    synchronized void lasting(List<SyncToolSpecification> tools) {
        lasting = List.copyOf(tools);
        refresh();
    }

    /**
     * The core's tools that act on something of this PC ({@code device}), admitted by the client with a screen as the
     * core's own are.
     */
    synchronized void held(List<SyncToolSpecification> tools) {
        held = tools.stream().map(this::admitted).toList();
        refresh();
    }

    /**
     * The open project {@code dir}'s bound plugins' tools the core serves with no screen
     * ({@code PluginTools.headless}); a call that needs a screen goes to a client on {@code dir} serving the same name.
     * None drops them.
     */
    synchronized void plugins(Path dir, List<SyncToolSpecification> tools) {
        if (tools.isEmpty()) plugins.remove(dir);
        else plugins.put(dir, List.copyOf(tools));
        refresh();
    }

    /** The catalog's plugins' tools, bound while no project is open; served like a project's, with no project. */
    synchronized void homePlugins(List<SyncToolSpecification> tools) {
        homePlugins = List.copyOf(tools);
        refresh();
    }

    /** {@code channel}'s tools from now on; the ones it registered before go. */
    void register(Channel channel, Request.Tools tools) {
        List<McpSchema.Tool> read = new ArrayList<>();
        for (String text : tools.tools()) {
            try {
                read.add(json.readValue(text, McpSchema.Tool.class));
            } catch (IOException e) {
                throw new IllegalArgumentException("A tool the client registered could not be read: " + e.getMessage());
            }
        }
        synchronized (this) {
            if (!channel.isOpen()) return;
            boolean first = !theirs.containsKey(channel);
            Map<String, SyncToolSpecification> before = theirs.getOrDefault(channel, Map.of());
            Map<String, SyncToolSpecification> specs = new LinkedHashMap<>();
            for (McpSchema.Tool tool : read) {
                // The same tool keeps its spec, so refresh() leaves it served.
                SyncToolSpecification kept = before.get(tool.name());
                specs.put(tool.name(), kept != null && kept.tool().equals(tool) ? kept
                        : SyncToolSpecification.builder().tool(tool)
                        .callHandler((exchange, request) -> clients(channel, request)).build());
            }
            theirs.put(channel, specs);
            if (tools.admits()) admitting = channel;
            else if (admitting == channel) admitting = null;
            refresh();
            if (first) channel.onClose(() -> gone(channel));
        }
    }

    /** {@code channel}'s answer to the call {@code called.call()}; an answer from another channel is not taken. */
    void called(Channel channel, Request.Called called) {
        Pending asked = pending.get(called.call());
        if (asked != null && asked.channel() == channel) asked.answer().complete(called.result());
    }

    /** A channel that ended: its tools go, and the calls it was asked fail. */
    private void gone(Channel channel) {
        synchronized (this) {
            theirs.remove(channel);
            if (admitting == channel) admitting = null;
            refresh();
        }
        pending.values().stream().filter(p -> p.channel() == channel)
                .forEach(p -> p.answer().completeExceptionally(new IOException("the client went away")));
    }

    /**
     * A call of {@code channel}'s own tool: refused to a session working on another bot than the client is on, since
     * the tool acts on the client's.
     */
    private CallToolResult clients(Channel channel, CallToolRequest request) {
        String name = request.name();
        String session = callingSession().orElse(null);
        Optional<Path> mine = sessions.current(session);
        if (!ANY_SESSION.contains(name) && mine.isPresent()) {
            Optional<Path> its = on.apply(channel);
            if (!mine.equals(its)) {
                String own = String.valueOf(mine.get().getFileName());
                return failed(its.map(dir -> "Studio's " + name + " acts on " + dir.getFileName()
                                + ", but this session works on " + own + ": open_project " + dir.getFileName()
                                + " first, or do it in Studio.")
                        .orElse("Studio's " + name + " acts on the bot Studio shows, and it shows none; this session "
                                + "works on " + own + ": show_project shows it there."));
            }
        }
        CallToolResult answer = forward(channel, Reply.Call.Kind.RUN, request);
        // Asked to show a bot, the session follows Studio again.
        if (name.equals("show_project") && !Boolean.TRUE.equals(answer.isError())) sessions.follow(session);
        return answer;
    }

    /** {@code tool}, each call {@link #admitted(CallToolRequest, Supplier) admitted}. */
    private SyncToolSpecification admitted(SyncToolSpecification tool) {
        return SyncToolSpecification.builder().tool(tool.tool()).callHandler((exchange, request) ->
                admitted(request, () -> tool.callHandler().apply(exchange, request))).build();
    }

    /**
     * What {@code call} of the core's answers {@code request}, asking the client with a screen first, and adding what it
     * says after the answer; a call on another bot than that client's is not its to hold.
     */
    private CallToolResult admitted(CallToolRequest request, Supplier<CallToolResult> call) {
        Channel screen = admitting;
        if (screen == null || !screen.isOpen() || calledOn().isPresent() && !calledOn().equals(on.apply(screen))) {
            return call.get();
        }
        CallToolResult admitted = ask(screen, Reply.Call.Kind.ADMIT, request, ADMIT_TIMEOUT);
        if (Boolean.TRUE.equals(admitted.isError())) return admitted;
        CallToolResult answer = call.get();
        if (admitted.content() == null || admitted.content().isEmpty()) return answer;
        List<McpSchema.Content> content = new ArrayList<>(answer.content() == null ? List.of() : answer.content());
        content.addAll(admitted.content());
        return CallToolResult.builder().content(content).isError(answer.isError()).meta(answer.meta()).build();
    }

    private CallToolResult forward(Channel channel, Reply.Call.Kind kind, CallToolRequest request) {
        return ask(channel, kind, request, CALL_TIMEOUT);
    }

    /** {@code request} sent to {@code channel} and its answer, or an error result saying why there is none. */
    private CallToolResult ask(Channel channel, Reply.Call.Kind kind, CallToolRequest request, Duration timeout) {
        long call = calls.incrementAndGet();
        CompletableFuture<String> answer = new CompletableFuture<>();
        pending.put(call, new Pending(channel, answer));
        try {
            String arguments = json.writeValueAsString(request.arguments() == null ? Map.of() : request.arguments());
            if (!channel.send(CoreJson.write(new Reply.Call(call, kind, request.name(), arguments)))) {
                return failed("BotMaker Studio went away; call again once it is back.");
            }
            return json.readValue(answer.get(timeout.toMillis(), TimeUnit.MILLISECONDS), CallToolResult.class);
        } catch (ExecutionException e) {
            return failed("BotMaker Studio went away during that call; call again once it is back.");
        } catch (TimeoutException e) {
            return failed("BotMaker Studio did not answer that call in " + timeout.toSeconds() + " s.");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return failed("The call was interrupted.");
        } catch (IOException e) {
            return failed("The call's answer could not be read: " + e.getMessage());
        } finally {
            pending.remove(call);
        }
    }

    private static CallToolResult failed(String why) {
        return CallToolResult.builder().content(List.of(new McpSchema.TextContent("FAILED: " + why))).isError(true)
                .build();
    }

    /**
     * What is served made what is registered now. A tool of a name already served replaces it in place, and only then
     * are the names gone removed, so a name served before and after is never absent. Under this.
     */
    private void refresh() {
        if (surface == null) return;
        Map<String, SyncToolSpecification> now = chosen();
        try {
            for (Map.Entry<String, SyncToolSpecification> tool : now.entrySet()) {
                if (served.get(tool.getKey()) == tool.getValue()) continue;
                surface.add(inItsSession(log.logged(tool.getValue())));
                served.put(tool.getKey(), tool.getValue());
            }
            for (String name : List.copyOf(served.keySet())) {
                if (now.containsKey(name)) continue;
                surface.remove(name);
                served.remove(name);
            }
            surface.changed();
        } catch (RuntimeException e) {
            // A client that is not told lists the tools again on its next start.
            System.err.println("Warning: the core's tools could not be served anew: " + e.getMessage());
        }
    }

    /** {@code tool}, its calls run with {@link #SESSION} bound to the calling session. */
    private static SyncToolSpecification inItsSession(SyncToolSpecification tool) {
        return SyncToolSpecification.builder().tool(tool.tool()).callHandler((exchange, request) -> {
            String session = exchange == null ? null : exchange.sessionId();
            if (session == null) return tool.callHandler().apply(exchange, request);
            return ScopedValue.where(SESSION, session).call(() -> tool.callHandler().apply(exchange, request));
        }).build();
    }

    /**
     * What {@link #refresh} serves, by name, in the order a name is first taken: the core's tools, then each client's
     * for the names the core has none of.
     */
    synchronized Map<String, SyncToolSpecification> chosen() {
        Map<String, SyncToolSpecification> now = new LinkedHashMap<>();
        Map<String, SyncToolSpecification> wasRouted = new LinkedHashMap<>(routed);
        routed.clear();
        routedOver("own", own, wasRouted).forEach(now::putIfAbsent);
        routedOver("plugins", plugins, wasRouted).forEach(now::putIfAbsent);
        homePlugins.forEach(tool -> now.putIfAbsent(tool.tool().name(), tool));
        fallback.forEach(tool -> now.putIfAbsent(tool.tool().name(), onAProject(tool, wasRouted)));
        held.forEach(tool -> now.putIfAbsent(tool.tool().name(), tool));
        lasting.forEach(tool -> now.putIfAbsent(tool.tool().name(), onAProject(tool, wasRouted)));
        theirs.values().forEach(specs -> specs.forEach(now::putIfAbsent));
        return now;
    }

    /**
     * One tool of each name among {@code by}'s projects, taking {@link #PROJECT}: a call resolves its project and runs
     * that project's tool of the name. The same tool as before keeps its spec ({@code was}), so it stays served.
     */
    private Map<String, SyncToolSpecification> routedOver(String kind, Map<Path, List<SyncToolSpecification>> by,
                                                          Map<String, SyncToolSpecification> was) {
        Map<String, SyncToolSpecification> served = new LinkedHashMap<>();
        for (List<SyncToolSpecification> tools : by.values()) {
            for (SyncToolSpecification tool : tools) {
                String name = tool.tool().name();
                if (served.containsKey(name)) continue;
                served.put(name, kept(kind + ":" + name, withProject(tool.tool()), was,
                        (exchange, request) -> routed(by, exchange, request)));
            }
        }
        return served;
    }

    /** {@code tool}, which takes {@link #PROJECT} when it is of {@link #ON_A_PROJECT}, and runs bound to it. */
    private SyncToolSpecification onAProject(SyncToolSpecification tool, Map<String, SyncToolSpecification> was) {
        String name = tool.tool().name();
        if (!ON_A_PROJECT.contains(name)) return tool;
        return kept("core:" + name, withProject(tool.tool()), was, (exchange, request) -> {
            Resolved to = (ANY_BOT.contains(name) ? bots : ON_A_PLUGIN.contains(name) ? any : projects)
                    .resolve(named(request), callingSession().orElse(null));
            if (to.refused() != null) return failed(to.refused());
            // None open: the tool says so in its own words.
            if (to.dir() == null) return tool.callHandler().apply(exchange, without(request));
            CallToolRequest bare = without(request);
            return ScopedValue.where(CALLED_ON, to.dir())
                    .call(() -> admitted(bare, () -> tool.callHandler().apply(exchange, bare)));
        });
    }

    private SyncToolSpecification kept(String key, McpSchema.Tool tool, Map<String, SyncToolSpecification> was,
                                       BiFunction<McpSyncServerExchange, CallToolRequest, CallToolResult> handler) {
        SyncToolSpecification before = was.get(key);
        SyncToolSpecification spec = before != null && before.tool().equals(tool) ? before
                : SyncToolSpecification.builder().tool(tool).callHandler(handler).build();
        routed.put(key, spec);
        return spec;
    }

    /**
     * The tool of {@code request}'s name of the project it goes to, called without {@link #PROJECT}. Needing a screen,
     * it is answered by a client on that project serving the name, if one is.
     */
    private CallToolResult routed(Map<Path, List<SyncToolSpecification>> by, McpSyncServerExchange exchange,
                                  CallToolRequest request) {
        Resolved to = projects.resolve(named(request), callingSession().orElse(null));
        if (to.refused() != null) return failed(to.refused());
        if (to.dir() == null) return failed("No project is open: open_project opens one.");
        SyncToolSpecification tool;
        synchronized (this) {
            tool = by.getOrDefault(to.dir(), List.of()).stream()
                    .filter(each -> each.tool().name().equals(request.name())).findFirst().orElse(null);
        }
        if (tool == null) return failed(to.dir().getFileName() + " has no tool " + request.name() + ".");
        SyncToolSpecification found = tool;
        CallToolRequest bare = without(request);
        return ScopedValue.where(CALLED_ON, to.dir())
                .call(() -> admitted(bare, () -> screened(found.callHandler().apply(exchange, bare), bare, to.dir())));
    }

    /** {@code answer}, or, when it needs a screen, a client's on {@code dir} serving {@code request}'s tool, if one is. */
    private CallToolResult screened(CallToolResult answer, CallToolRequest request, Path dir) {
        if (answer.meta() == null || !Boolean.TRUE.equals(answer.meta().get(PluginTools.NEEDS_SCREEN))) return answer;
        return screenOn(request.name(), dir)
                .map(channel -> forward(channel, Reply.Call.Kind.RUN, request)).orElse(answer);
    }

    /** The client on {@code dir} that serves a tool {@code name}. */
    private synchronized Optional<Channel> screenOn(String name, Path dir) {
        return theirs.entrySet().stream()
                .filter(each -> each.getValue().containsKey(name) && on.apply(each.getKey()).equals(Optional.of(dir)))
                .map(Map.Entry::getKey).findFirst();
    }

    /** The project {@code request} names; null when it names none. */
    private static String named(CallToolRequest request) {
        Object named = request.arguments() == null ? null : request.arguments().get(PROJECT);
        return named == null || named.toString().isBlank() ? null : named.toString().strip();
    }

    /** {@code request} without {@link #PROJECT}, which no tool beneath reads. */
    private static CallToolRequest without(CallToolRequest request) {
        if (request.arguments() == null || !request.arguments().containsKey(PROJECT)) return request;
        Map<String, Object> arguments = new LinkedHashMap<>(request.arguments());
        arguments.remove(PROJECT);
        return CallToolRequest.builder().name(request.name()).arguments(arguments).meta(request.meta()).build();
    }

    /** {@code tool} taking {@link #PROJECT} besides its own arguments. */
    private static McpSchema.Tool withProject(McpSchema.Tool tool) {
        Map<String, Object> schema = new LinkedHashMap<>();
        if (tool.inputSchema() != null) schema.putAll(tool.inputSchema());
        schema.putIfAbsent("type", "object");
        Map<String, Object> properties = new LinkedHashMap<>();
        if (schema.get("properties") instanceof Map<?, ?> own) {
            own.forEach((name, property) -> properties.put(String.valueOf(name), property));
        }
        properties.putIfAbsent(PROJECT, Map.of("type", "string", "description", "The open bot to act on, by its "
                + "folder's name (as list_projects gives it). Without it: the bot you opened last, else the one Studio "
                + "shows, else the only one open."));
        schema.put("properties", properties);
        return McpSchema.Tool.builder().name(tool.name()).title(tool.title()).description(tool.description())
                .inputSchema(schema).outputSchema(tool.outputSchema()).annotations(tool.annotations())
                .meta(tool.meta()).build();
    }
}
