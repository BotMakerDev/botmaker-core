// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.assist;

import com.botmaker.core.project.ProjectInfo;
import com.botmaker.core.project.ProjectManager;
import com.botmaker.plugin.api.assist.AssistantTool;
import com.botmaker.plugin.api.assist.Describe;
import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static com.botmaker.core.assist.McpTools.said;

/**
 * The tools the core serves itself while no client with a screen serves its own (plan phase 11): the user's projects,
 * opening one, and its runs. A client's tool of the same name wins, so with Studio attached these are Studio's. And,
 * with or without a client, the core itself ({@link #lasting}) and {@code device} ({@link #device}), the emulators on
 * this computer (2026-11-10; served with Studio attached since 2026-11-11).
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
         * Closes the open project, which no client with a screen holds; with {@code keepRun}, a bot running now
         * finishes first.
         *
         * @throws IllegalArgumentException with why it stays open
         */
        String closeProject(boolean keepRun);

        /**
         * The open project's libraries resolved again and its plugins bound again, as after a client changed them.
         *
         * @throws IllegalArgumentException with why they were not
         */
        String reloadPlugins();
    }

    record Open(@Describe("the project's folder, absolute, as list_projects gives it") String path) {
    }

    record Quit(@Describe(value = "true to quit with Studio attached, which then joins a fresh core", optional = true)
                Boolean force) {
    }

    record Close(@Describe(value = "true to let a bot running now finish before the project closes", optional = true)
                 Boolean keep_run) {
    }

    private CoreHome() {
    }

    /** The core's own home and run tools over {@code host}, what it ran told by {@code log}. */
    public static List<SyncToolSpecification> served(McpJsonMapper json, Host host, RunLog log) {
        List<AssistantTool<?>> tools = new ArrayList<>();
        tools.add(said("list_projects", "List the projects under ~/BotMakerProjects, newest first: each one's name "
                + "and folder.", CoreHome::listProjects));
        tools.add(said("open_project", "Open a project in BotMaker's core, with no Studio, beside any open already: "
                + "the file and run tools then act on it, named by project while several are open. Studio, when it "
                + "opens, shows the same project.", Open.class,
                call -> host.open(HomeTools.projectAt(call.path()))));
        tools.addAll(RunTools.headless(host, log));
        return tools.stream().map(tool -> McpTools.served(json, tool)).toList();
    }

    /**
     * {@code device}, which no client serves: served with Studio attached too, and admitted by it as the core's own
     * tools are, since it acts on an emulator (a client's tool of the same name still wins).
     */
    public static List<SyncToolSpecification> device(McpJsonMapper json) {
        return List.of(McpTools.served(json, DeviceTools.tool()));
    }

    /**
     * {@code core_status}, {@code quit_core}, {@code close_project} and {@code reload_plugins}, the core itself, and
     * {@code operations}, what its bound plugins offer ({@link Operations}): served with Studio attached too.
     */
    public static List<SyncToolSpecification> lasting(McpJsonMapper json, Host host) {
        List<AssistantTool<?>> tools = new ArrayList<>();
        tools.add(said("core_status", "BotMaker's core itself: its version and process, whether Studio is attached, "
                + "the open project, whether a bot runs, and the jars rebuilt since it started (then quit_core).",
                host::coreStatus));
        tools.add(said("quit_core", "End BotMaker's core, so the next call starts a fresh one on the jars built now; "
                + "refused while a bot runs, and while Studio is attached unless force.", Quit.class,
                call -> host.quitCore(Boolean.TRUE.equals(call.force()))));
        tools.add(said("close_project", "Close a project open in BotMaker's core (project names which while several "
                + "are open); refused while Studio holds it, which closes it itself. keep_run lets a running bot "
                + "finish first.", Close.class,
                call -> host.closeProject(Boolean.TRUE.equals(call.keep_run()))));
        tools.add(said("reload_plugins", "Resolve the open project's libraries again and bind its plugins again, as "
                + "after its pom changed (a local build in dev mode included).", host::reloadPlugins));
        tools.add(Operations.tool(host));
        return tools.stream().map(tool -> McpTools.served(json, tool)).toList();
    }

    private static String listProjects() {
        List<ProjectInfo> projects = new ProjectManager().listProjects();
        if (projects.isEmpty()) return "No project yet: Studio's bot list makes one.";
        return String.join("\n", projects.stream().map(p -> p.name() + "  " + p.projectPath()).toList());
    }
}
