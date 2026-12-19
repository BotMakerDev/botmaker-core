// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
package com.botmaker.core.server;

import com.botmaker.cli.PluginEngine;
import com.botmaker.cli.engine.EditStage;
import com.botmaker.cli.engine.GlueEdit;
import com.botmaker.cli.engine.PluginView;
import com.botmaker.cli.project.PluginModules;
import com.botmaker.core.edit.EditResult;
import com.botmaker.core.event.CoreEvent;
import com.botmaker.core.project.ProjectKind;
import com.botmaker.core.project.vcs.ProjectVcs;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * A plugin project open in the core (plan {@code 2026-12-19-plugin-project.md} phase 1), beside the bots
 * ({@link OpenProject}): its repository, held by this process ({@link ProjectLock}), its history, and one engine call
 * at a time on it. Opening builds nothing: a plugin that does not compile opens, and the engine says why.
 *
 * <p>Since phase 4 it keeps the engine's view of the plugin for the window, numbered by a version that each read
 * raises, and tells each channel that looked ({@link #watch}). The code is the truth: an edit is read again after, and
 * while anyone looks, the plugin's files are watched and a change read again; an edit made on an older version, or
 * while the files moved since the last read, is refused.
 */
public final class OpenPlugin implements AutoCloseable {

    /** How often the files of a watched plugin are looked at; a change is read once it held still for one more. */
    static final Duration POLL = Duration.ofSeconds(1);

    /** Folders no source of the plugin lives in: builds, history, Studio's state. */
    private static final Set<String> SKIPPED = Set.of("target", ".git", ".botmaker", ".idea", "node_modules");

    private final Path directory;
    private final ProjectLock lock;
    private final ProjectVcs versions;
    private final PluginEngine engine;
    private final ReentrantLock alone = new ReentrantLock();
    private final Map<String, Consumer<CoreEvent>> watchers = new ConcurrentHashMap<>();

    /** The last read, guarded by {@link #alone}; null before the first. */
    private Read last;
    /** The bot this plugin is tried in, guarded by {@link #alone}; null with no try. */
    private PluginTry trying;
    /** How a try installs the plugin, and how its bot loads it again: set by {@link #tryIn}. */
    private PluginTry.Installer installer = PluginTry.Installer.maven();
    private Consumer<Path> reload = bot -> { };
    private ScheduledExecutorService poll;
    /** The fingerprint the poll saw last, so a change is read only once it held still. */
    private volatile long polled;

    /** One read of the plugin: its view, its number, and the files' fingerprint just before it. */
    private record Read(PluginView view, long version, long fingerprint) {
    }

    private OpenPlugin(Path directory, ProjectLock lock, ProjectVcs versions, PluginEngine engine) {
        this.directory = directory;
        this.lock = lock;
        this.versions = versions;
        this.engine = engine;
    }

    /**
     * The plugin repository {@code dir} is (given its {@code -plugin} module, the repository) open, read by the engine
     * over Maven on this computer.
     *
     * @throws IllegalArgumentException when {@code dir} holds no plugin
     * @throws ProjectLock.Held         when another process, or this one, holds it
     */
    public static OpenPlugin open(Path dir) throws IOException {
        return open(dir, PluginEngine.onThisComputer());
    }

    /** {@link #open(Path)}, read by {@code engine}. */
    public static OpenPlugin open(Path dir, PluginEngine engine) throws IOException {
        Path repository = ProjectKind.pluginRepository(dir).orElseThrow(() -> new IllegalArgumentException(
                dir.getFileName() + " holds no plugin: no pom in it sets botmaker.plugin."));
        ProjectLock lock = ProjectLock.take(repository);
        try {
            ProjectVcs versions = new ProjectVcs(repository);
            versions.keepStudioStateOut();
            return new OpenPlugin(repository, lock, versions, engine);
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
        alone.lock();
        try {
            return call.get();
        } finally {
            alone.unlock();
        }
    }

    /**
     * The plugin's view, read now when it never was or its files changed since; a new read is told to every watcher,
     * so none is left editing an older version.
     */
    public CoreEvent.PluginViewed look() {
        return alone(() -> {
            if (stale()) {
                CoreEvent.PluginViewed now = reread(List.of());
                tell(now);
                return now;
            }
            return viewed(List.of());
        });
    }

    /**
     * Tells {@code to} the view now and after each read from now on, under {@code key} (a channel's id: a second look
     * replaces the first), until the returned handle is closed. The first view is told under the plugin's lock, so no
     * later read reaches {@code to} before it; a look that fails registers nothing.
     */
    public AutoCloseable watch(String key, Consumer<CoreEvent> to) {
        alone(() -> {
            boolean read = stale();
            CoreEvent.PluginViewed now = read ? reread(List.of()) : viewed(List.of());
            watchers.put(key, to);
            if (read) {
                tell(now);
            } else {
                to.accept(now);
            }
            return now;
        });
        startPolling();
        return () -> watchers.remove(key, to);
    }

    /** On {@link #alone}: whether the plugin was never read or its files moved since. */
    private boolean stale() {
        return last == null || last.fingerprint() != fingerprint();
    }

    /**
     * Writes {@code edits} when the plugin is still as read at {@code seenVersion}, reads it again and tells every
     * watcher; the answer is refused with the engine's words when an edit was left or every file put back.
     */
    public EditResult edit(List<GlueEdit> edits, long seenVersion) {
        return alone(() -> {
            if (stale()) {
                CoreEvent.PluginViewed now = reread(List.of());
                tell(now);
                return new EditResult.Refused(directory.getFileName() + " changed on disk since it was read: look at"
                        + " version " + now.version() + " and edit again.");
            }
            if (seenVersion != last.version()) {
                return new EditResult.Refused(directory.getFileName() + " is at version " + last.version()
                        + ", not " + seenVersion + ": look again and edit again.");
            }
            PluginEngine.Answer answer;
            try {
                answer = engine.edit(directory, edits,
                        stage -> tell(new CoreEvent.PluginChecking(directory.toString(), stage)));
            } catch (IOException | RuntimeException e) {
                String why = "The edit could not be made: "
                        + PluginView.firstError(e.getMessage() != null ? e.getMessage() : e.toString());
                // The stages told end with a view, as every edit's do.
                tell(new CoreEvent.PluginChecking(directory.toString(), EditStage.READING));
                tell(reread(List.of(why), List.of()));
                return new EditResult.Refused(why);
            }
            List<String> refusals = answer.lines().stream()
                    .filter(l -> l.startsWith("Left ") || l.startsWith("Put every file back")).toList();
            boolean refused = !refusals.isEmpty();
            List<String> said = new ArrayList<>(List.of(answer.summary()));
            if (trying != null && !refused) said.add(reinstalled());
            tell(new CoreEvent.PluginChecking(directory.toString(), EditStage.READING));
            tell(reread(said, answer.lines()));
            // The sender gets every reason, one per line: the summary names the first only.
            return refused ? new EditResult.Refused(String.join("\n", refusals)) : new EditResult.Accepted(List.of());
        });
    }

    /**
     * Tries the plugin in the bot in {@code bot} (phase 8): installs it by {@code installer}, moves the bot onto its
     * local build, has {@code reload} load the bot's plugins again, and from then on does both after each accepted
     * edit. A try in another bot ends first; a blank {@code bot} only ends the try. Every watcher is told the view with
     * the try's bot.
     */
    public EditResult tryIn(Optional<Path> bot, PluginTry.Installer installer, Consumer<Path> reload) {
        return alone(() -> {
            if (bot.isPresent() && trying != null && trying.bot().equals(bot.get())) {
                return new EditResult.Accepted(List.of());
            }
            try {
                endTry();
            } catch (IOException e) {
                return new EditResult.Refused("The try in " + trying.bot().getFileName()
                        + " could not be put back: " + e.getMessage());
            }
            String said = "";
            if (bot.isPresent()) {
                try {
                    trying = PluginTry.begin(directory, bot.get(), installer);
                } catch (IllegalArgumentException refused) {
                    tellViewed(List.of());
                    return new EditResult.Refused(refused.getMessage());
                } catch (IOException e) {
                    tellViewed(List.of());
                    return new EditResult.Refused("The try could not start: " + e.getMessage());
                }
                this.installer = installer;
                this.reload = reload;
                reload.accept(trying.bot());
                said = trying.said();
            }
            tellViewed(said.isEmpty() ? List.of() : List.of(said));
            return new EditResult.Accepted(List.of());
        });
    }

    /** On {@link #alone}: ends the try, putting back its bot's pin and dev mode, and reloads that bot. */
    private void endTry() throws IOException {
        if (trying == null) return;
        PluginTry ended = trying;
        ended.end();
        trying = null;
        reload.accept(ended.bot());
    }

    /** On {@link #alone}: the try's bot after an accepted edit, installed again and reloaded, in a line. */
    private String reinstalled() {
        Optional<String> failed = trying.again(installer);
        if (failed.isPresent()) {
            return "Not reloaded in " + trying.bot().getFileName() + ": " + failed.get();
        }
        reload.accept(trying.bot());
        return "Installed; " + trying.bot().getFileName() + " reloads it when it is open.";
    }

    /** On {@link #alone}: the last view told again, with {@code said}; nothing before the first read. */
    private void tellViewed(List<String> said) {
        if (last != null) tell(viewed(said));
    }

    /** On {@link #alone}: reads the plugin, raising the version, and the event saying so. */
    private CoreEvent.PluginViewed reread(List<String> said) {
        return reread(said, List.of());
    }

    /** {@link #reread(List)}, with the whole {@code report} of the edit that led to it. */
    private CoreEvent.PluginViewed reread(List<String> said, List<String> report) {
        long fingerprint = fingerprint();
        PluginView view = engine.view(directory);
        last = new Read(view, last == null ? 1 : last.version() + 1, fingerprint);
        polled = fingerprint;
        return viewed(said, report);
    }

    private CoreEvent.PluginViewed viewed(List<String> said) {
        return viewed(said, List.of());
    }

    private CoreEvent.PluginViewed viewed(List<String> said, List<String> report) {
        return new CoreEvent.PluginViewed(directory.toString(), last.view(), last.version(), said,
                trying == null ? "" : trying.bot().toString(), report);
    }

    private void tell(CoreEvent event) {
        for (Consumer<CoreEvent> watcher : List.copyOf(watchers.values())) {
            try {
                watcher.accept(event);
            } catch (RuntimeException e) {
                System.err.println("[core] " + directory.getFileName() + "'s view not told: " + e.getMessage());
            }
        }
    }

    private synchronized void startPolling() {
        if (poll != null) {
            return;
        }
        poll = Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon()
                .name("plugin-watch-" + directory.getFileName()).factory());
        poll.scheduleWithFixedDelay(this::polled, POLL.toMillis(), POLL.toMillis(), TimeUnit.MILLISECONDS);
    }

    /** One look at the files: a change that held still since the last look is read and told. */
    private void polled() {
        try {
            if (watchers.isEmpty()) {
                return;
            }
            long now = fingerprint();
            long before = polled;
            polled = now;
            if (now != before || !alone.tryLock()) {
                return;
            }
            try {
                if (last != null && last.fingerprint() != now) {
                    tell(reread(List.of()));
                }
            } finally {
                alone.unlock();
            }
        } catch (RuntimeException | LinkageError e) {
            // Caught whole: a throw out of a scheduled task ends its schedule, and the watch with it.
            System.err.println("[core] " + directory.getFileName() + "'s files not watched: " + e.getMessage());
        }
    }

    /** What the plugin's sources, poms and {@code check.txt} are now: their paths, sizes and times, summed. */
    long fingerprint() {
        long[] sum = {0};
        try {
            Files.walkFileTree(directory, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attributes) {
                    return !dir.equals(directory) && SKIPPED.contains(dir.getFileName().toString())
                            ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                    String name = file.getFileName().toString();
                    if (name.endsWith(".java") || name.equals("pom.xml") || name.equals("check.txt")) {
                        sum[0] += (file.toString().hashCode() * 1_000_003L) ^ attributes.lastModifiedTime().toMillis()
                                ^ (attributes.size() << 20);
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException gone) {
                    // A file an editor saves by rename may go between the listing and its read: the next look sees it.
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return sum[0];
    }

    @Override
    public void close() throws IOException {
        synchronized (this) {
            if (poll != null) {
                poll.shutdownNow();
            }
        }
        watchers.clear();
        try {
            // A plugin closed mid-try leaves no bot on its local build.
            alone(() -> {
                try {
                    endTry();
                } catch (IOException e) {
                    System.err.println("[core] " + directory.getFileName() + "'s try not put back: " + e.getMessage());
                }
                return null;
            });
        } finally {
            lock.close();
        }
    }
}
