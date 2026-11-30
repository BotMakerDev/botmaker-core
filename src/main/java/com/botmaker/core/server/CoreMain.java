// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.server;

import com.botmaker.core.assist.McpConfig;
import com.botmaker.core.calls.HostCalls;
import com.botmaker.core.config.AppVersion;
import com.botmaker.core.pilot.Pilot;
import com.botmaker.core.pilot.PilotPreferences;
import com.botmaker.core.plugin.HostServices;
import com.botmaker.core.pilot.SideViews;
import com.botmaker.core.run.SideRunner;
import com.botmaker.core.run.claims.RegistryHolds;
import com.botmaker.shared.config.CacheDirs;
import com.botmaker.shared.tools.UserDirs;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;

/**
 * The core's process: {@code java -cp <Studio's classpath> com.botmaker.core.server.CoreMain [--dir <cache dir>]},
 * as {@link CoreLauncher#process} starts it. It serves on a free port of {@code 127.0.0.1}, says so in its
 * {@link CoreFile}, and ends when idle or asked to quit, removing the file.
 */
public final class CoreMain {

    public static final String DIR = "--dir";

    private CoreMain() {}

    public static void main(String[] args) throws Exception {
        Path dir = CacheDirs.cacheRoot();
        for (int i = 0; i + 1 < args.length; i++) {
            if (DIR.equals(args[i])) dir = Path.of(args[++i]);
        }
        // First, before another start may prune what this process loads from.
        CoreJars.hold();
        CountDownLatch ended = new CountDownLatch(1);
        HostServices.serveSideRuns(new SideRunner(SideViews.ofThisCore()));
        HostServices.serveLiveRuns(RegistryHolds.ofThisPc());
        HostServices.serveCalls(HostCalls.ofThisPc());
        Running core = serveOnMcpPort(dir, ended::countDown);
        Runtime.getRuntime().addShutdownHook(new Thread(core::close, "core-shutdown"));
        System.out.println("BotMaker's core " + AppVersion.label() + " serves on port " + core.server().port() + ".");
        ended.await();
        System.exit(0);
    }

    /** A core serving for {@code dir}; {@link #close} ends it as an idle exit would. */
    public record Running(CoreServer server, CoreFile file, Path dir, Projects projects) implements AutoCloseable {
        @Override
        public void close() {
            server.close();
            projects.close();
            file.removeFrom(dir);
        }
    }

    /**
     * The user's core: on the MCP's port ({@link McpConfig#port}, plan phase 10d), so an MCP client pointed there talks
     * to it; on a free port when another process holds that one, said on the error stream.
     */
    private static Running serveOnMcpPort(Path dir, Runnable ended) throws Exception {
        int port = McpConfig.read(dir.resolve(CoreLauncher.TOKEN_FILE)).port();
        try {
            return serve(dir, port, AppVersion.label(), CoreServer.Idle.DEFAULT, OpenProject.Libraries.MAVEN, true,
                    ended);
        } catch (IOException taken) {
            Optional<String> core = holder(dir, port);
            if (core.isPresent()) {
                // A second core beside it would serve where no MCP client looks: the one there is the user's.
                throw new IOException("Port " + port + " is held by " + core.get() + ", so this core ends.", taken);
            }
            System.err.println("Port " + port + " is taken, so MCP clients set up for it will not reach the core: "
                    + taken.getMessage());
            return serve(dir, 0, AppVersion.label(), CoreServer.Idle.DEFAULT, OpenProject.Libraries.MAVEN, true,
                    ended);
        }
    }

    /**
     * The core that holds {@code port}, as words naming its version and pid: the one {@code dir}'s {@link CoreFile}
     * names on that port, proven by its hello. Empty for any other holder, a file left by a killed core among them.
     */
    static Optional<String> holder(Path dir, int port) {
        return CoreFile.read(dir)
                .filter(file -> file.port() == port)
                .flatMap(file -> CoreLauncher.info(new CoreLauncher.Address(port, CoreLauncher.token(dir))))
                .map(core -> "BotMaker's core " + core.version() + " (pid " + core.pid() + ")");
    }

    /**
     * Serves for {@code dir} on a free port until idle or asked to quit, then closes and runs {@code ended};
     * in-process for tests, whose {@code ended} does not exit the JVM.
     */
    public static Running serve(Path dir, String version, CoreServer.Idle idle, Runnable ended) throws Exception {
        return serve(dir, version, idle, OpenProject.Libraries.MAVEN, ended);
    }

    /** {@link #serve(Path, String, CoreServer.Idle, Runnable)}, opening projects over {@code libraries}. */
    public static Running serve(Path dir, String version, CoreServer.Idle idle, OpenProject.Libraries libraries,
                                Runnable ended) throws Exception {
        return serve(dir, 0, version, idle, libraries, ended);
    }

    /** As {@link #serve(Path, String, CoreServer.Idle, OpenProject.Libraries, Runnable)}, on {@code port}. */
    static Running serve(Path dir, int port, String version, CoreServer.Idle idle, OpenProject.Libraries libraries,
                         Runnable ended) throws Exception {
        return serve(dir, port, version, idle, libraries, false, ended);
    }

    /**
     * As {@link #serve(Path, int, String, CoreServer.Idle, OpenProject.Libraries, Runnable)}, binding the catalog's
     * plugins with no project open when {@code home}: the user's core, never a test's, which would download them.
     */
    private static Running serve(Path dir, int port, String version, CoreServer.Idle idle,
                                 OpenProject.Libraries libraries, boolean home, Runnable ended) throws Exception {
        String token = CoreLauncher.token(dir);
        Running[] self = new Running[1];
        CountDownLatch started = new CountDownLatch(1);
        ServedTools tools = new ServedTools();
        // The user's core keeps the pilot's token and way in the config folder; a test's core forgets them.
        Pilot pilot = new Pilot(home ? PilotPreferences.in(UserDirs.config().resolve(PilotPreferences.NAME))
                : PilotPreferences.inMemory());
        Projects projects = new Projects(libraries, tools, pilot);
        if (home) pilot.clearLeftover();
        CoreServer server;
        try {
            // A bot kept running, or started through the MCP, keeps the core up with no client (plan phase 11).
            server = CoreServer.start(port, token, version, new CoreServer.Hooks(idle, projects::busy,
                    projects::attach, () -> {
                        awaitQuietly(started);
                        self[0].close();
                        ended.run();
                    }, projects::inside, projects.feed(), projects, projects.sessions(),
                    () -> !CoreJars.settledChanges().isEmpty()));
        } catch (IOException e) {
            projects.close();
            throw e;
        } catch (Exception e) {
            projects.close();
            throw new IOException(e.getMessage(), e);
        }
        tools.serveOn(server.mcp());
        projects.servedBy(server);
        if (home) projects.serveHomePlugins();
        CoreFile file = new CoreFile(version, ProcessHandle.current().pid(), server.port());
        try {
            file.write(dir);
        } catch (IOException e) {
            server.close();
            throw e;
        }
        self[0] = new Running(server, file, dir, projects);
        started.countDown();
        return self[0];
    }

    private static void awaitQuietly(CountDownLatch started) {
        try {
            started.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
