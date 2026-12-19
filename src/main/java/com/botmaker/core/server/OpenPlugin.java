// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
package com.botmaker.core.server;

import com.botmaker.cli.project.PluginModules;
import com.botmaker.core.project.ProjectKind;
import com.botmaker.core.project.vcs.ProjectVcs;

import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

/**
 * A plugin project open in the core (plan {@code 2026-12-19-plugin-project.md} phase 1), beside the bots
 * ({@link OpenProject}): its repository, held by this process ({@link ProjectLock}), its history, and one engine call
 * at a time on it. Opening builds nothing: a plugin that does not compile opens, and the engine says why.
 */
public final class OpenPlugin implements AutoCloseable {

    private final Path directory;
    private final ProjectLock lock;
    private final ProjectVcs versions;
    private final ReentrantLock engine = new ReentrantLock();

    private OpenPlugin(Path directory, ProjectLock lock, ProjectVcs versions) {
        this.directory = directory;
        this.lock = lock;
        this.versions = versions;
    }

    /**
     * The plugin repository {@code dir} is (given its {@code -plugin} module, the repository) open.
     *
     * @throws IllegalArgumentException when {@code dir} holds no plugin
     * @throws ProjectLock.Held         when another process, or this one, holds it
     */
    public static OpenPlugin open(Path dir) throws IOException {
        Path repository = ProjectKind.pluginRepository(dir).orElseThrow(() -> new IllegalArgumentException(
                dir.getFileName() + " holds no plugin: no pom in it sets botmaker.plugin."));
        ProjectLock lock = ProjectLock.take(repository);
        try {
            ProjectVcs versions = new ProjectVcs(repository);
            versions.keepStudioStateOut();
            return new OpenPlugin(repository, lock, versions);
        } catch (IOException | RuntimeException e) {
            lock.close();
            throw e;
        }
    }

    /** The repository's folder: its aggregator pom, or the plugin's own pom when it is alone. */
    public Path directory() {
        return directory;
    }

    /** The plugin's own module: the folder whose pom sets {@code botmaker.plugin}. */
    public Path pluginModule() {
        return PluginModules.local(directory);
    }

    /** The repository's history. */
    public ProjectVcs versions() {
        return versions;
    }

    /** {@code call}'s answer, run alone on this plugin: one engine call at a time reads or writes it. */
    public <T> T alone(Supplier<T> call) {
        engine.lock();
        try {
            return call.get();
        } finally {
            engine.unlock();
        }
    }

    @Override
    public void close() throws IOException {
        lock.close();
    }
}
