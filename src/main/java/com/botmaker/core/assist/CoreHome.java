// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.assist;

import com.botmaker.cli.PluginEngine;
import com.botmaker.core.calls.CalledBots;
import com.botmaker.core.project.ProjectInfo;
import com.botmaker.core.project.ProjectKind;
import com.botmaker.core.project.ProjectManager;
import com.botmaker.core.project.StudioProjectSettings;
import com.botmaker.core.run.claims.RunRegistry;
import com.botmaker.core.sharing.CatalogClient;
import com.botmaker.core.sharing.CatalogIndex;
import com.botmaker.plugin.api.assist.AssistantTool;
import com.botmaker.plugin.api.assist.Describe;
import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static com.botmaker.core.assist.McpTools.said;

/**
 * The tools the core serves itself, with or without a client (plan 2026-11-30 core coexistence; a client's of the same
 * name never replaces one): the user's projects, opening one, its runs, the core itself ({@link #lasting}) and
 * {@code device} ({@link #device}), the emulators on this computer.
 */
public final class CoreHome {

    /** What these tools ask of the core: its open project's runs, and an open for the MCP alone. */
    public interface Host extends BotRuns {
        /**
         * Opens {@code dir} for the MCP, held until a client opens another or the core ends; answers once it is open.
         *
         * @throws IllegalArgumentException with why it was not opened
         */
        String open(Path dir);

        /** The core itself: its version and process, who is attached, what is open, and the jars rebuilt under it. */
        String coreStatus();

        /**
         * Ends the core, answering first.
         *
         * @throws IllegalArgumentException with why it keeps running
         */
        String quitCore(boolean force);

        /**
         * Closes the open project, which no client with a screen holds, nor, unless {@code force}, another assistant
         * session; with {@code keepRun}, a bot running now finishes first.
         *
         * @throws IllegalArgumentException with why it stays open
         */
        String closeProject(boolean keepRun, boolean force);

        /**
         * The open project's libraries resolved again and its plugins bound again, as after a client changed them.
         *
         * @throws IllegalArgumentException with why they were not
         */
        String reloadPlugins();

        /**
         * Links the copy {@code bot} ({@code groupId:artifactId}) {@code version} from the open project as
         * {@code name} (null: the default), as Studio's <i>Bots it calls</i> does.
         *
         * @throws IllegalArgumentException with why not
         */
        void linkBot(String bot, String version, String name);

        /**
         * Removes the open project's link {@code name}.
         *
         * @throws IllegalArgumentException with why not
         */
        void unlinkBot(String name);
    }

    record Open(@Describe("the project's folder, absolute, as list_projects gives it") String path) {
    }

    record Quit(@Describe(value = "true to quit with Studio attached, which then joins a fresh core, or while another "
            + "assistant session works on a bot", optional = true) Boolean force) {
    }

    record Close(@Describe(value = "true to let a bot running now finish before the project closes", optional = true)
                 Boolean keep_run,
                 @Describe(value = "true to close a bot another assistant session works on", optional = true)
                 Boolean force) {
    }

    /** How long {@code bot_calls candidates} waits on the catalog before it lists this PC's bots only. */
    private static final Duration CATALOG_WAIT = Duration.ofSeconds(15);

    private CoreHome() {
    }

    /** The core's own home and run tools over {@code host}, what it ran told by {@code log}. */
    public static List<SyncToolSpecification> served(McpJsonMapper json, Host host, RunLog log) {
        List<AssistantTool<?>> tools = new ArrayList<>();
        tools.add(said("list_projects", "List the projects under ~/BotMakerProjects, newest first: each one's name "
                + "and folder.", CoreHome::listProjects));
        tools.add(said("open_project", "Open a project in BotMaker's core, beside any open already: your file and "
                + "run tools then act on it, whatever Studio shows; project names another open one. show_project "
                + "shows one in Studio's window.", Open.class,
                call -> host.open(HomeTools.projectAt(call.path()))));
        tools.addAll(RunTools.headless(host, log));
        return tools.stream().map(tool -> McpTools.served(json, tool)).toList();
    }

    /**
     * {@code device}, admitted by the client with a screen as the core's own tools are, since it acts on an emulator.
     */
    public static List<SyncToolSpecification> device(McpJsonMapper json) {
        return List.of(McpTools.served(json, DeviceTools.tool()));
    }

    /**
     * {@code core_status}, {@code quit_core}, {@code close_project} and {@code reload_plugins}, the core itself, and
     * {@code operations}, what its bound plugins offer ({@link Operations}), {@code rests}, the pool candidates runs
     * rested ({@link RestTools}), {@code bot_calls}, the bots the open bot calls ({@link BotCallsTool}), and
     * {@code plugin_engine}, a plugin's glue to its library ({@link PluginEngineTool}).
     */
    public static List<SyncToolSpecification> lasting(McpJsonMapper json, Host host) {
        List<AssistantTool<?>> tools = new ArrayList<>();
        tools.add(said("core_status", "BotMaker's core itself: its version and process, whether Studio is attached, "
                + "the open project, whether a bot runs, and the jars rebuilt since it started (then quit_core).",
                host::coreStatus));
        tools.add(said("quit_core", "End BotMaker's core, so the next call starts a fresh one on the jars built now; "
                + "refused while a bot runs, and, unless force, while Studio is attached or another assistant "
                + "session works on a bot.", Quit.class,
                call -> host.quitCore(Boolean.TRUE.equals(call.force()))));
        tools.add(said("close_project", "Close a project open in BotMaker's core (yours, unless project names "
                + "another); refused while Studio holds it, which closes it itself, and, unless force, while another "
                + "assistant session works on it. keep_run lets a running bot finish first.", Close.class,
                call -> host.closeProject(Boolean.TRUE.equals(call.keep_run()),
                        Boolean.TRUE.equals(call.force()))));
        tools.add(said("reload_plugins", "Resolve the open project's libraries again and bind its plugins again, as "
                + "after its pom changed (a local build in dev mode included).", host::reloadPlugins));
        tools.add(Operations.tool(host));
        tools.add(RestTools.tool(RunRegistry.ofThisPc()));
        tools.add(BotCallsTool.tool(callsPort(host)));
        tools.add(PluginEngineTool.tool(PluginEngine.onThisComputer()));
        return tools.stream().map(tool -> McpTools.served(json, tool)).toList();
    }

    /** {@code bot_calls} on this PC: the open project's links, made through {@code host}. */
    private static BotCallsTool.Port callsPort(Host host) {
        return new BotCallsTool.Port() {
            @Override
            public Optional<Path> projectDir() {
                return host.projectDir();
            }

            @Override
            public boolean devMode(Path project) {
                return StudioProjectSettings.devModeIn(project);
            }

            @Override
            public CalledBots.Places places() {
                // A link fetched what it pins; listing fetches nothing.
                return CalledBots.Places.ofThisPcOffline();
            }

            @Override
            public List<ProjectInfo> projects() {
                return new ProjectManager().listProjects();
            }

            @Override
            public Optional<CatalogIndex> catalog() {
                try {
                    // Asked again, as New Project does: a bot published since the core started is offered.
                    CatalogClient.Reply reply = CatalogClient.session().refresh().get(CATALOG_WAIT.toSeconds(),
                            TimeUnit.SECONDS);
                    return reply.fresh() ? Optional.of(reply.index()) : Optional.empty();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return Optional.empty();
                } catch (ExecutionException | TimeoutException e) {
                    return Optional.empty();
                }
            }

            @Override
            public void link(String bot, String version, String name) {
                host.linkBot(bot, version, name);
            }

            @Override
            public void unlink(String name) {
                host.unlinkBot(name);
            }
        };
    }

    private static String listProjects() {
        ProjectManager manager = new ProjectManager();
        Map<Path, ProjectInfo> projects = new LinkedHashMap<>();
        manager.listProjects().forEach(p -> projects.put(p.projectPath(), p));
        manager.listPluginProjects().forEach(p -> projects.putIfAbsent(p.projectPath(), p));
        if (projects.isEmpty()) return "No project yet: Studio's bot list makes one.";
        // A plugin project says so: the bot tools refuse it (plan 2026-12-19-plugin-project.md phase 1).
        return String.join("\n", projects.values().stream().map(p -> p.name() + "  " + p.projectPath()
                + (ProjectKind.of(p.projectPath()) == ProjectKind.PLUGIN ? "  (plugin)" : "")).toList());
    }
}
