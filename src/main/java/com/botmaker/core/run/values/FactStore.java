// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run.values;

import com.botmaker.bot.Coordinate;
import com.botmaker.bot.params.ParamKey;
import com.botmaker.core.plugin.ValueProject;
import com.botmaker.core.project.params.BotMarks;
import com.botmaker.core.project.params.ParamDeclaration;
import com.botmaker.core.project.vcs.VersionOrigin;
import com.botmaker.java.grammar.SourceNames;
import com.botmaker.java.grammar.SourceParser;
import com.botmaker.java.grammar.TypeNodes;
import com.botmaker.java.parse.JavaLevel;
import org.apache.maven.model.Model;
import org.apache.maven.model.io.xpp3.MavenXpp3Writer;
import org.eclipse.jdt.core.dom.Expression;
import org.eclipse.jdt.core.dom.MemberValuePair;
import org.eclipse.jdt.core.dom.MethodDeclaration;
import org.eclipse.jdt.core.dom.NormalAnnotation;
import org.eclipse.jdt.core.dom.StringLiteral;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

/**
 * The facts of one owner's declarations on this PC (spec {@code 2026-12-04-params-variants-design.md} § Worlds, locks
 * and fact scopes): a project the host alone keeps under {@code <config>/facts/<groupId>/<artifactId>/}, a folder per
 * scope named by its {@link ScopeHash}, each fact a method of its group's name carrying its mark and its read time
 * ({@code @Param.Kept}). Never published, opened in Studio, or put in a version of the bot.
 *
 * <p>An owned scope's fact is written at once and committed at its run's end, that folder only; a shared scope's
 * reading is kept only when it is newer than the one stored, and committed a minute after its first uncommitted write
 * and at a run's end, so a fast-changing value makes no commit per reading.
 */
public final class FactStore {

    /** How long a shared reading waits for its commit. */
    static final Duration SHARED_COMMIT = Duration.ofMinutes(1);

    private static final String LOCK_FILE = ".lock";
    private static final List<String> IGNORED = List.of("/" + LOCK_FILE, "target/");
    private static final Map<Path, Object> LOCKS = new ConcurrentHashMap<>();
    /** Each store's scope folder waiting for its timed commit, by its path. */
    private static final Set<Path> PENDING = ConcurrentHashMap.newKeySet();
    private static final ScheduledExecutorService TIMER = Executors.newSingleThreadScheduledExecutor(task -> {
        Thread thread = new Thread(task, "botmaker-shared-facts");
        thread.setDaemon(true);
        return thread;
    });

    /** A fact a run read: its value's Java and when it was read. */
    public record Fact(String java, Instant at) {}

    private final ValueProject project;
    private final Path root;
    private final Coordinate owner;
    private final Object lock;

    private FactStore(Path root, Coordinate owner) {
        this.project = new ValueProject(root, "the facts of " + owner.artifactId() + " on this PC");
        this.root = root;
        this.owner = owner;
        this.lock = LOCKS.computeIfAbsent(root.toAbsolutePath().normalize(), key -> new Object());
    }

    /** The facts {@code owner} declares, under {@code configRoot}; nothing is made on disk yet. */
    public static FactStore of(Path configRoot, Coordinate owner) {
        return new FactStore(folder(configRoot, owner), owner);
    }

    /** {@code <configRoot>/facts/<groupId>/<artifactId>}, each part a folder name {@link Coordinate} checked. */
    public static Path folder(Path configRoot, Coordinate owner) {
        return configRoot.resolve("facts").resolve(owner.groupId()).resolve(owner.artifactId());
    }

    /** The store's folder. */
    public Path folder() {
        return root;
    }

    /**
     * The facts kept in the scope {@code folder} that a parameter {@code declared} still takes, by key: one whose id is
     * gone, or whose type changed, is left on disk and not answered, so a run starts not knowing it.
     */
    public Map<ParamKey, Fact> facts(String folder, BotMarks.Declared declared) {
        Map<ParamKey, ParamDeclaration> byKey = new LinkedHashMap<>();
        for (ParamDeclaration each : declared.parameters()) byKey.putIfAbsent(each.key(), each);
        Map<ParamKey, Fact> out = new LinkedHashMap<>();
        // Under the file lock too: another core may be writing this scope.
        Optional<String> unread = locked(() -> {
            for (BotValues.Entry entry : entries(folder)) {
                ParamDeclaration now = byKey.get(entry.key());
                Optional<Instant> at = keptAt(entry.method());
                if (now == null || at.isEmpty() || entry.value() == null
                        || !TypeNodes.same(entry.method().getReturnType2(), now.type())) {
                    continue;
                }
                out.putIfAbsent(entry.key(), new Fact(entry.java(), at.get()));
            }
            return Optional.empty();
        });
        unread.ifPresent(why -> System.err.println("[BotMaker] " + why));
        return out;
    }

    /**
     * Keeps {@code fact}'s value {@code java}, read at {@code at}, in {@code scope}: written at once, so a crash loses
     * little. A shared scope keeps it only when no newer reading is stored, and commits it on a timer. Empty when
     * written or older, else why not.
     */
    public Optional<String> keep(FactScope scope, ParamDeclaration fact, String java, Instant at) {
        check(scope);
        Expression value = SourceParser.expression(JavaLevel.LATEST, java);
        if (value == null) return Optional.of("“" + java + "” is not a value Java reads.");
        Optional<String> kept = change(scope.folder(), (entries, owners) -> {
            if (newer(scope, entries, fact.key(), at)) return;
            entries.removeIf(entry -> entry.key().equals(fact.key()));
            entries.add(BotValues.Entry.of(fact, value).kept(at));
            owners.put(fact.marker(), fact.key().owner());
        });
        if (kept.isEmpty() && !scope.owned()) commitLater(scope.folder());
        return kept;
    }

    /**
     * Lets {@code fact} be unknown again in {@code scope} as of {@code at}, uncommitted as {@link #keep} is; in a shared
     * scope a reading newer than {@code at} stays.
     */
    public Optional<String> forget(FactScope scope, ParamKey fact, Instant at) {
        check(scope);
        Optional<String> forgot = change(scope.folder(), (entries, owners) -> {
            if (!newer(scope, entries, fact, at)) entries.removeIf(entry -> entry.key().equals(fact));
        });
        if (forgot.isEmpty() && !scope.owned()) commitLater(scope.folder());
        return forgot;
    }

    /** Whether a shared {@code scope} holds a reading of {@code fact} newer than {@code at}: the newest wins. */
    private static boolean newer(FactScope scope, List<BotValues.Entry> entries, ParamKey fact, Instant at) {
        if (scope.owned()) return false;
        for (BotValues.Entry entry : entries) {
            if (!entry.key().equals(fact)) continue;
            Optional<Instant> stored = keptAt(entry.method());
            if (stored.isPresent() && stored.get().isAfter(at)) return true;
        }
        return false;
    }

    /**
     * Commits what was written in the scope {@code folder} and nothing else, one version labelled {@code label}:
     * a run's end, or the next start of an owned scope a stopped core left. Empty when done or nothing changed.
     */
    public Optional<String> commit(String folder, String label) {
        PENDING.remove(root.resolve(folder).toAbsolutePath().normalize());
        return locked(() -> {
            if (!project.isProject() || !Files.isDirectory(root.resolve(folder))) return Optional.empty();
            try {
                project.vcs().checkpointOnly(VersionOrigin.SAVE, label, List.of(folder, BotValues.OWNERS));
                return Optional.empty();
            } catch (IOException | RuntimeException e) {
                return Optional.of("Could not record \"" + label + "\" in " + project.whose() + ": " + e.getMessage());
            }
        });
    }

    /** Commits the shared {@code folder} after {@link #SHARED_COMMIT}, once however many readings meanwhile. */
    private void commitLater(String folder) {
        if (!PENDING.add(root.resolve(folder).toAbsolutePath().normalize())) return;
        TIMER.schedule(() -> commit(folder, "Shared facts")
                        .ifPresent(why -> System.err.println("[BotMaker] " + why)),
                SHARED_COMMIT.toMillis(), TimeUnit.MILLISECONDS);
    }

    private void check(FactScope scope) {
        if (!scope.owner().equals(owner)) {
            throw new IllegalArgumentException("facts of " + scope.owner() + " are not " + owner + "'s");
        }
    }

    /**
     * Whether {@code scope} holds no reading of {@code fact} newer than {@code at}: a reading kept at {@code at} is the
     * one stored, so another run may be told it. Always true in an owned scope.
     */
    public boolean newest(FactScope scope, ParamKey fact, Instant at) {
        check(scope);
        if (scope.owned()) return true;
        AtomicBoolean newest = new AtomicBoolean();
        locked(() -> {
            newest.set(!newer(scope, entries(scope.folder()), fact, at));
            return Optional.empty();
        }).ifPresent(why -> System.err.println("[BotMaker] " + why));
        return newest.get();
    }

    private List<BotValues.Entry> entries(String folder) {
        return BotValues.read(root.resolve(folder), BotValues.known(owner, BotValues.readOwners(root)),
                BotValues.Reason.NO_KEY);
    }

    /** The facts of {@code folder}, changed by {@code change} and written back without a commit. */
    private Optional<String> change(String folder, Change change) {
        Path scope = root.resolve(folder);
        return locked(() -> {
            Map<String, Coordinate> owners = BotValues.readOwners(root);
            List<BotValues.Entry> entries = new ArrayList<>(entries(folder));
            Map<Path, String> before = new TreeMap<>();
            BotValues.layOut(scope, entries, before);
            change.apply(entries, owners);
            Map<Path, String> after = new TreeMap<>();
            BotValues.layOut(scope, entries, after);
            if (before.equals(after) && owners.equals(BotValues.readOwners(root))) return Optional.empty();
            Optional<String> made = project.ready(this::writePom, IGNORED);
            if (made.isPresent()) return made;
            try {
                for (Path gone : before.keySet()) {
                    if (!after.containsKey(gone)) Files.deleteIfExists(gone);
                }
                for (Map.Entry<Path, String> each : after.entrySet()) {
                    if (each.getValue().equals(before.get(each.getKey()))) continue;
                    Files.createDirectories(each.getKey().getParent());
                    Files.writeString(each.getKey(), each.getValue());
                }
                BotValues.writeOwners(root, owners);
            } catch (IOException | UncheckedIOException e) {
                return Optional.of("Could not write " + project.whose() + ": " + e.getMessage());
            }
            return Optional.empty();
        });
    }

    @FunctionalInterface
    private interface Change {
        void apply(List<BotValues.Entry> entries, Map<String, Coordinate> owners);
    }

    /** When {@code method}'s value was read, {@code @Param.Kept(at = …)}. */
    private static Optional<Instant> keptAt(MethodDeclaration method) {
        for (Object modifier : method.modifiers()) {
            if (!(modifier instanceof NormalAnnotation kept)
                    || !SourceNames.refersTo(kept.getTypeName(), BotValues.KEPT)) {
                continue;
            }
            for (Object each : kept.values()) {
                if (each instanceof MemberValuePair pair && pair.getName().getIdentifier().equals("at")
                        && pair.getValue() instanceof StringLiteral time) {
                    try {
                        return Optional.of(Instant.parse(time.getLiteralValue()));
                    } catch (DateTimeParseException garbled) {
                        return Optional.empty();
                    }
                }
            }
        }
        return Optional.empty();
    }

    private void writePom(Path pom) throws IOException {
        Model model = new Model();
        model.setModelVersion("4.0.0");
        model.setGroupId(owner.groupId());
        model.setArtifactId(owner.artifactId() + "-facts");
        model.setVersion("1");
        model.setName("The facts of " + owner.artifactId() + " on this PC");
        model.setDescription("Written and read by BotMaker only: what runs read of the game, a folder per scope.");
        try (Writer writer = Files.newBufferedWriter(pom)) {
            new MavenXpp3Writer().write(writer, model);
        }
    }

    /** {@code work} under the store's locks: one per folder in this process, and a file lock for another process. */
    private Optional<String> locked(Supplier<Optional<String>> work) {
        synchronized (lock) {
            if (!Files.isDirectory(root)) return Objects.requireNonNull(work.get());
            try (FileChannel channel = FileChannel.open(root.resolve(LOCK_FILE),
                    StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                 FileLock ignored = channel.lock()) {
                return Objects.requireNonNull(work.get());
            } catch (IOException | OverlappingFileLockException e) {
                return Optional.of("Could not lock " + root + ": " + e.getMessage());
            }
        }
    }
}
