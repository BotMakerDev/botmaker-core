// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run.values;

import com.botmaker.bot.Coordinate;
import com.botmaker.bot.params.Param;
import com.botmaker.bot.params.ParamKey;
import com.botmaker.core.plugin.HostFolderHistory;
import com.botmaker.core.plugin.ValueProject;
import com.botmaker.core.project.params.BotMarks;
import com.botmaker.core.project.params.GroupName;
import com.botmaker.core.project.params.ParamDeclaration;
import com.botmaker.core.project.params.ParamIds;
import com.botmaker.core.project.vcs.VersionOrigin;
import com.botmaker.java.grammar.JavaValue;
import com.botmaker.java.grammar.SourceFormatter;
import com.botmaker.java.grammar.SourceNames;
import com.botmaker.java.grammar.SourceParser;
import com.botmaker.java.grammar.TypeNodes;
import com.botmaker.java.parse.BotParser;
import com.botmaker.java.parse.JavaLevel;
import com.botmaker.plugin.api.History;
import org.apache.maven.model.Model;
import org.apache.maven.model.io.xpp3.MavenXpp3Writer;
import org.eclipse.jdt.core.dom.AST;
import org.eclipse.jdt.core.dom.Annotation;
import org.eclipse.jdt.core.dom.Block;
import org.eclipse.jdt.core.dom.CompilationUnit;
import org.eclipse.jdt.core.dom.Expression;
import org.eclipse.jdt.core.dom.ImportDeclaration;
import org.eclipse.jdt.core.dom.Name;
import org.eclipse.jdt.core.dom.MemberValuePair;
import org.eclipse.jdt.core.dom.MethodDeclaration;
import org.eclipse.jdt.core.dom.Modifier;
import org.eclipse.jdt.core.dom.NormalAnnotation;
import org.eclipse.jdt.core.dom.PackageDeclaration;
import org.eclipse.jdt.core.dom.ReturnStatement;
import org.eclipse.jdt.core.dom.StringLiteral;
import org.eclipse.jdt.core.dom.TypeDeclaration;

import java.io.IOException;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.Stream;

/**
 * A bot's values on this PC (spec {@code 2026-12-04-params-variants-design.md} § The private project): a project the
 * host alone keeps under {@code <config>/bots/<groupId>/<artifactId>/}, holding only the parameters the user changed,
 * each a method of a class of its group's package and name, carrying its group's mark, so it is found by its
 * {@link ParamKey}, never by its name. An untouched parameter follows the author's default. Each change is a commit,
 * undone by {@link #history}. Never opened in Studio, published, or put in a version or a {@code .bmk}.
 *
 * <p><b>A refit never deletes an edit</b> ({@link #refit}): one whose parameter moved follows it; one whose id is gone,
 * or whose type changed shape, becomes an {@link Orphan}, kept under {@code src/orphans/<reason>/} until the user
 * matches it to a parameter or discards it.
 *
 * <p>Which owner each marker is ({@value #OWNERS}) is written beside the sources, so a mark is read back as the same
 * key whatever plugins are bound.
 *
 * <p>Facts are not here: they are the {@link FactStore} of their declaration's owner (2026-12-05).
 */
public final class BotValues {

    /** Each marker a stored mark names, to the coordinate that owns its ids. */
    static final String OWNERS = "owners.properties";

    private static final String LOCK_FILE = ".lock";
    private static final List<String> IGNORED = List.of("/" + LOCK_FILE, "target/");
    private static final Map<Path, Object> LOCKS = new ConcurrentHashMap<>();

    /** Why an edit is an orphan. */
    public enum Reason {
        /** No parameter has its id any more. */
        NO_KEY,
        /** Its parameter's type is no longer the one it was written for. */
        SHAPE
    }

    /** What a refit did: the edits that followed their parameter elsewhere, and those that became orphans. */
    public record Refit(List<ParamKey> moved, List<ParamKey> orphaned) {

        public Refit {
            moved = List.copyOf(moved);
            orphaned = List.copyOf(orphaned);
        }

        public boolean changed() {
            return !moved.isEmpty() || !orphaned.isEmpty();
        }
    }

    /** An edit no parameter takes: its id, where it was, its value's Java, and why. */
    public record Orphan(ParamKey key, GroupName group, String method, String java, Reason reason) {}

    /** Why {@link #replace} writes nothing over a value that is not the one its writer saw. */
    public static final String CHANGED_MEANWHILE = "It was changed on the computer meanwhile.";

    /** Where the values of each bot a bot calls are kept, in its own project. */
    public static final String CALLS = "calls";

    /** Where an identity's own values are kept, in the bot's project: a folder per identity, named by its hash. */
    public static final String IDENTITY = "identity";

    private final ValueProject project;
    /** Where these values' files are: the project's folder, or a called bot's folder under its {@value #CALLS}. */
    private final Path root;
    /** Whose values these are. */
    private final Coordinate bot;
    /** Whose project holds them: {@link #bot} itself, or the bot that calls it. */
    private final Coordinate projectBot;
    private final Object lock;
    private final HostFolderHistory history;

    private BotValues(Path folder, Coordinate bot) {
        this.project = new ValueProject(folder, "this PC's values of " + bot.artifactId());
        this.root = folder;
        this.bot = bot;
        this.projectBot = bot;
        this.lock = LOCKS.computeIfAbsent(folder.toAbsolutePath().normalize(), key -> new Object());
        this.history = new HostFolderHistory(folder, project, this::locked, () -> {
        }, Optional::empty, message -> {
        });
    }

    private BotValues(BotValues top, Path root, Coordinate bot) {
        this.project = top.project;
        this.root = root;
        this.bot = bot;
        this.projectBot = top.projectBot;
        this.lock = top.lock;
        this.history = top.history;
    }

    /** The values of {@code bot} under {@code configRoot}; nothing is made on disk yet. */
    public static BotValues of(Path configRoot, Coordinate bot) {
        return new BotValues(folder(configRoot, bot), bot);
    }

    /**
     * The values of {@code called} when this bot calls it (spec § Calls and the tree): kept in this bot's project,
     * under {@code calls/<groupId>/<artifactId>/}, each change a commit of it and undone by its {@link #history}. The
     * called bot's own values, which it runs on alone, are not these. Its facts are its own: none is kept here.
     *
     * @throws IllegalStateException on a view already: a tree is flattened, so only its top keeps the calls
     */
    public BotValues calls(Coordinate called) {
        if (!root.equals(project.folder())) throw new IllegalStateException("only a top bot keeps its calls' values");
        return new BotValues(this, root.resolve(CALLS).resolve(called.groupId()).resolve(called.artifactId()), called);
    }

    /**
     * The values of one identity of this bot (spec § Values per account): kept in this bot's project under
     * {@code identity/<folder>/}, each change a commit of it and undone by its {@link #history}. They lie over this
     * PC's values for a run of that identity, and under its pool row.
     *
     * @param folder the identity's folder name, its keyed hash ({@link ScopeHash}): 24 hex digits
     * @throws IllegalStateException    on a view already: only the bot's own values have identities
     * @throws IllegalArgumentException when {@code folder} is not such a hash
     */
    public BotValues identity(String folder) {
        if (!root.equals(project.folder())) throw new IllegalStateException("only a bot's own values have identities");
        if (folder == null || !folder.matches("[0-9a-f]{24}")) {
            throw new IllegalArgumentException("not an identity's folder name: " + folder);
        }
        return new BotValues(this, root.resolve(IDENTITY).resolve(folder), bot);
    }

    /**
     * {@code <configRoot>/bots/<groupId>/<artifactId>}: each part a folder name, which {@link Coordinate} checked when
     * it was made.
     */
    public static Path folder(Path configRoot, Coordinate bot) {
        return configRoot.resolve("bots").resolve(bot.groupId()).resolve(bot.artifactId());
    }

    /** Whose values these are: the project's bot, or a bot it calls. */
    public Coordinate bot() {
        return bot;
    }

    /** Where these values' files are: the project's folder, or a called bot's folder in it. */
    public Path folder() {
        return root;
    }

    /** The undo of these values: ↶ and ↷ over the folder's commits. */
    public History history() {
        return history;
    }

    // ── reading ─────────────────────────────────────────────────────────────────────────────────────────────

    /** The Java of the value the user gave {@code key}; empty when it follows the author's default. */
    public Optional<String> body(ParamKey key) {
        synchronized (lock) {
            return load().body(key);
        }
    }

    /**
     * The value the user gave {@code key} with the classes its file imports by single name, so it is written into
     * another bot's file as it compiled here (a shared edit's seed); empty when it follows the author's default.
     */
    public Optional<JavaValue> value(ParamKey key) {
        synchronized (lock) {
            return load().live().stream().filter(entry -> entry.key().equals(key)).findFirst()
                    .flatMap(entry -> Optional.ofNullable(entry.value()).map(value -> JavaValue.built(value,
                            entry.imports().stream().filter(each -> !each.isStatic() && !each.isOnDemand())
                                    .map(ImportDeclaration::getName).toList())));
        }
    }

    /** The Java of every value the user gave, by key, read once: what a window or a variant lays over the defaults. */
    public Map<ParamKey, String> bodies() {
        synchronized (lock) {
            Map<ParamKey, String> out = new LinkedHashMap<>();
            for (Entry entry : load().live()) out.putIfAbsent(entry.key(), entry.java());
            return out;
        }
    }

    /**
     * Each marker a stored value carries, by canonical name, to its owner's coordinate: what reads a plugin's marks of
     * a bot whose plugins are not loaded (a bot a call or Home starts).
     */
    public Map<String, Coordinate> owners() {
        synchronized (lock) {
            return Map.copyOf(readOwners());
        }
    }

    /** Every edit no parameter takes, by the reason of the last refit. */
    public List<Orphan> orphans() {
        synchronized (lock) {
            return load().orphans().stream().map(Entry::orphan).toList();
        }
    }

    /** {@code src/main/java} of {@link #root}. */
    private Path sourceRoot() {
        return root.resolve("src").resolve("main").resolve("java");
    }

    /** {@code @Param.Kept}'s canonical name, which a facts file spells in full. */
    static final String KEPT = Param.Kept.class.getCanonicalName();

    // ── writing ─────────────────────────────────────────────────────────────────────────────────────────────

    /**
     * Gives {@code parameter} the value {@code java}, one commit labelled {@code label}. Empty when written, else why
     * not: Java that is not one expression, or a folder that cannot be written.
     */
    public Optional<String> write(ParamDeclaration parameter, String java, String label) {
        Expression value = SourceParser.expression(JavaLevel.LATEST, java);
        if (value == null) return Optional.of("“" + java + "” is not a value Java reads.");
        return giving(() -> changed(label, model -> put(model, parameter, Entry.of(parameter, value))));
    }

    /**
     * {@link #write(ParamDeclaration, String, String)} with a value the grammar built: its tree, and the classes it
     * names by simple name imported beside the declaration's own imports.
     */
    public Optional<String> write(ParamDeclaration parameter, JavaValue value, String label) {
        return giving(() -> changed(label, model -> put(model, parameter, entry(parameter, value))));
    }

    /**
     * What became of a {@link #replace}.
     *
     * @param refused why it was not written, or not recorded; empty when done
     * @param seen    what the next one is written over: the value as this one left it, never one another writer set
     *                after it, and the value it was given when that was no longer the bot's
     */
    public record Replaced(Optional<String> refused, Optional<String> seen) { }

    /**
     * {@link #write(ParamDeclaration, JavaValue, String)} over the value its writer saw: {@code seen} is what
     * {@link #body} said when it was shown. Refused with {@link #CHANGED_MEANWHILE}, nothing written, when the value is
     * another by now; the look and the write are under one lock, so no other writer comes between them.
     */
    public Replaced replace(ParamDeclaration parameter, Optional<String> seen, JavaValue value, String label) {
        AtomicReference<Optional<String>> left = new AtomicReference<>(seen);
        Optional<String> refused = giving(() -> {
            if (!load().body(parameter.key()).equals(seen)) return Optional.of(CHANGED_MEANWHILE);
            Optional<String> failed = changed(label, model -> put(model, parameter, entry(parameter, value)));
            left.set(load().body(parameter.key()));
            return failed;
        });
        return new Replaced(refused, left.get());
    }

    private static Entry entry(ParamDeclaration parameter, JavaValue value) {
        return Entry.of(parameter, value.node()).importing(value.imports());
    }

    private static void put(Stored model, ParamDeclaration parameter, Entry given) {
        model.live().removeIf(entry -> entry.key().equals(parameter.key()));
        model.live().add(given);
        model.owners().put(parameter.marker(), parameter.key().owner());
    }

    /** {@link #locked} for work that gives a value: the folder is made first, so the first value is under both locks too. */
    private Optional<String> giving(Supplier<Optional<String>> work) {
        try {
            Files.createDirectories(project.folder());
        } catch (IOException e) {
            return Optional.of("Could not make " + project.folder() + ": " + e.getMessage());
        }
        return locked(work);
    }

    /** One parameter a shared edit writes: whose values, and its declaration in that bot. */
    public record Target(BotValues values, ParamDeclaration declared) {

        public Target {
            Objects.requireNonNull(values, "values");
            Objects.requireNonNull(declared, "declared");
        }
    }

    /**
     * Gives each of {@code targets} the value {@code value}, one commit labelled {@code label} and one undo for all
     * (spec § Shared plugin parameters: one edit for n bots). Every target is kept in one project, a top bot's and its
     * calls'. Empty when written, else the first refusal; what was written before it stays in the one commit.
     *
     * @throws IllegalArgumentException when the targets are kept in two projects
     */
    public static Optional<String> writeAll(List<Target> targets, JavaValue value, String label) {
        if (targets.isEmpty()) return Optional.empty();
        HostFolderHistory history = targets.getFirst().values().history;
        for (Target target : targets) {
            if (target.values().history != history) {
                throw new IllegalArgumentException("A shared edit writes one project's values: "
                        + target.values().project.folder() + " is another");
            }
        }
        List<String> refused = new ArrayList<>();
        history.batch(label, () -> {
            for (Target target : targets) target.values().write(target.declared(), value, label).ifPresent(refused::add);
        });
        return refused.stream().findFirst();
    }

    /** Lets {@code key} follow the author's default again, one commit; empty when done or it had no edit. */
    public Optional<String> forget(ParamKey key, String label) {
        return change(label, model -> model.live().removeIf(entry -> entry.key().equals(key)));
    }

    /** Gives {@code orphan}'s value to {@code to} and drops the orphan, one commit. */
    public Optional<String> match(Orphan orphan, ParamDeclaration to, String label) {
        Expression value = SourceParser.expression(JavaLevel.LATEST, orphan.java());
        if (value == null) return Optional.of("The orphan of " + orphan.key() + " holds no value Java reads.");
        return change(label, model -> {
            model.orphans().removeIf(entry -> entry.orphan().equals(orphan));
            model.live().removeIf(entry -> entry.key().equals(to.key()));
            model.live().add(Entry.of(to, value));
            model.owners().put(to.marker(), to.key().owner());
        });
    }

    /**
     * Every stored source of this bot's own values, by path: this PC's, each identity's, and their orphans; never the
     * values kept for a called bot ({@value #CALLS}), which name that bot's code. Empty before the first change.
     */
    public Map<Path, String> sources() {
        synchronized (lock) {
            Map<Path, String> out = new TreeMap<>();
            if (!Files.isDirectory(root)) return out;
            try (Stream<Path> walk = Files.walk(root)) {
                for (Path file : walk.filter(path -> path.toString().endsWith(".java")).toList()) {
                    Path inside = root.relativize(file);
                    String first = inside.getName(0).toString();
                    if (first.equals(CALLS) || first.equals(".git") || first.equals("target")) continue;
                    out.put(file, Files.readString(file));
                }
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            return out;
        }
    }

    /**
     * When each file of this bot's values was last written, its identities' and called bots' included: two readings
     * that differ mean a value was changed in between, by whichever client. Reads no file's text, so a window may ask
     * often.
     */
    public Map<Path, FileTime> writtenAt() {
        Map<Path, FileTime> out = new HashMap<>();
        if (!Files.isDirectory(root)) return out;
        try {
            Files.walkFileTree(root, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attributes) {
                    // Git's own files come and go during a commit, and hold no value.
                    return dir.endsWith(".git") ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                    if (file.toString().endsWith(".java")) out.put(file, attributes.lastModifiedTime());
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException gone) {
                    // Removed since it was listed: the reading lacks it, which is what is asked.
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult postVisitDirectory(Path dir, IOException gone) {
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException unreadable) {
            // Every failure is answered above; what was read so far stands.
        }
        return out;
    }

    /**
     * Writes {@code rewrites}, sources {@link #sources} gave with a name in them renamed, one commit labelled
     * {@code label}: a rename in the bot reaching the values that spell it. Empty when written or nothing changed,
     * else why not; a path outside this bot's own values is refused whole.
     */
    public Optional<String> rewrite(Map<Path, String> rewrites, String label) {
        Path base = root.toAbsolutePath().normalize();
        for (Path path : rewrites.keySet()) {
            Path inside = path.toAbsolutePath().normalize();
            if (!inside.startsWith(base) || base.relativize(inside).getName(0).toString().equals(CALLS)) {
                return Optional.of(path + " is not a stored value of " + bot + ".");
            }
        }
        return locked(() -> {
            // Each file's text before, so a failed write puts back those already written: all or none.
            Map<Path, String> before = new LinkedHashMap<>();
            try {
                for (Map.Entry<Path, String> each : rewrites.entrySet()) {
                    if (!Files.isRegularFile(each.getKey())) continue;
                    String was = Files.readString(each.getKey());
                    if (was.equals(each.getValue())) continue;
                    before.put(each.getKey(), was);
                    Files.writeString(each.getKey(), each.getValue());
                }
            } catch (IOException e) {
                for (Map.Entry<Path, String> written : before.entrySet()) {
                    try {
                        Files.writeString(written.getKey(), written.getValue());
                    } catch (IOException ignored) {
                        // The commit below never ran: git's working copy still holds what it was.
                    }
                }
                return Optional.of("Could not write " + project.whose() + ": " + e.getMessage());
            }
            if (before.isEmpty()) return Optional.empty();
            Optional<String> committed = history.batching() ? Optional.empty()
                    : project.commit(VersionOrigin.SAVE, label);
            history.changed();
            return committed;
        });
    }

    /**
     * Makes every mark a renamed plugin owned read as its coordinate now (2026-12-19, spec
     * {@code 2026-12-19-library-to-plugin-design.md} decision 6): each {@value #OWNERS} of the project, its identities'
     * and its calls' too, whose marker names a key of {@code renamed} names that key's value instead, one commit
     * labelled {@code label}. The sources stay as they are: a mark is the marker's, which a rename keeps, and a group
     * the plugin's new folder holds is the refit's to follow. Empty when written or nothing named a former
     * coordinate, else why not.
     *
     * @param renamed each former coordinate to the one its plugin has now
     */
    public Optional<String> followRenamed(Map<Coordinate, Coordinate> renamed, String label) {
        if (renamed.isEmpty() || !root.equals(project.folder())) return Optional.empty();
        return locked(() -> {
            if (!Files.isDirectory(root)) return Optional.empty();
            boolean changed = false;
            try (Stream<Path> walk = Files.walk(root)) {
                List<Path> files = walk.filter(path -> path.getFileName().toString().equals(OWNERS))
                        .filter(path -> !root.relativize(path).getName(0).toString().equals(".git")).toList();
                for (Path file : files) {
                    Map<String, Coordinate> owners = readOwners(file.getParent());
                    Map<String, Coordinate> now = new TreeMap<>(owners);
                    now.replaceAll((marker, owner) -> renamed.getOrDefault(owner, owner));
                    if (now.equals(owners)) continue;
                    writeOwners(file.getParent(), now);
                    changed = true;
                }
            } catch (IOException | UncheckedIOException e) {
                return Optional.of("Could not write " + project.whose() + ": " + e.getMessage());
            }
            if (!changed) return Optional.empty();
            Optional<String> committed = history.batching() ? Optional.empty()
                    : project.commit(VersionOrigin.SAVE, label);
            history.changed();
            return committed;
        });
    }

    /** Deletes {@code orphan}, one commit. */
    public Optional<String> discard(Orphan orphan, String label) {
        return change(label, model -> model.orphans().removeIf(entry -> entry.orphan().equals(orphan)));
    }

    /**
     * Fits the edits to the bot's parameters as {@code declared} says they are now, one commit when anything moved: an
     * edit follows its id through the bot's rename rules and to the group and method that carry it now; one whose id
     * no parameter has, or whose type is not its parameter's any more, becomes an orphan; an orphan its parameter
     * takes again, with no edit of its own since, comes back.
     */
    public Refit refit(BotMarks.Declared declared) {
        Map<ParamKey, ParamDeclaration> byKey = new LinkedHashMap<>();
        for (ParamDeclaration each : declared.parameters()) byKey.putIfAbsent(each.key(), each);
        List<ParamKey> moved = new ArrayList<>();
        List<ParamKey> orphaned = new ArrayList<>();
        change("Fitted to the bot's parameters", model -> {
            if (!model.exists()) return;
            List<Entry> live = new ArrayList<>();
            List<Entry> orphans = new ArrayList<>(model.orphans());
            Set<ParamKey> taken = new HashSet<>();
            // An edit already at its id goes first, so a renamed one that lands on it becomes the orphan.
            List<Entry> ordered = new ArrayList<>(model.live());
            ordered.sort(Comparator.comparing((Entry entry) -> !byKey.containsKey(entry.key())));
            for (Entry entry : ordered) {
                ParamDeclaration now = byKey.get(followed(entry.key(), declared.renamed()));
                if (now == null || taken.contains(now.key())
                        || !TypeNodes.same(entry.method().getReturnType2(), now.type())) {
                    orphans.add(entry.asOrphan(now == null || taken.contains(now.key()) ? Reason.NO_KEY
                            : Reason.SHAPE));
                    orphaned.add(entry.key());
                    continue;
                }
                taken.add(now.key());
                if (entry.sits(now)) {
                    live.add(entry);
                } else {
                    live.add(Entry.of(now, entry.value()));
                    model.owners().put(now.marker(), now.key().owner());
                    moved.add(entry.key());
                }
            }
            for (Entry orphan : List.copyOf(orphans)) {
                ParamDeclaration now = byKey.get(followed(orphan.key(), declared.renamed()));
                if (now == null || taken.contains(now.key())
                        || !TypeNodes.same(orphan.method().getReturnType2(), now.type())) {
                    continue;
                }
                orphans.remove(orphan);
                live.add(Entry.of(now, orphan.value()));
                model.owners().put(now.marker(), now.key().owner());
                taken.add(now.key());
                moved.add(orphan.key());
            }
            model.live().clear();
            model.live().addAll(live);
            model.orphans().clear();
            model.orphans().addAll(orphans);
        }).ifPresent(why -> {
            throw new UncheckedIOException(new IOException(why));
        });
        return new Refit(moved, orphaned);
    }

    /** {@code key} through each rename rule, to the id it is now. */
    private static ParamKey followed(ParamKey key, Map<ParamKey, ParamKey> renamed) {
        Set<ParamKey> seen = new HashSet<>();
        while (renamed.containsKey(key) && seen.add(key)) key = renamed.get(key);
        return key;
    }

    // ── the model ───────────────────────────────────────────────────────────────────────────────────────────

    /**
     * One stored method: its id, its group, and the method in its parsed unit (or a detached one a change made), whose
     * return is its value.
     */
    record Entry(ParamKey key, GroupName group, MethodDeclaration method, List<ImportDeclaration> imports,
                         Reason reason) {

        /** A method of {@code parameter} returning {@code value}, carrying its mark. */
        @SuppressWarnings("unchecked")
        static Entry of(ParamDeclaration parameter, Expression value) {
            AST ast = JavaLevel.LATEST.newAst();
            MethodDeclaration method = ast.newMethodDeclaration();
            method.setName(ast.newSimpleName(parameter.name()));
            method.setReturnType2(JavaLevel.copy(ast, parameter.type()));
            for (Object modifier : parameter.method().modifiers()) {
                if (modifier instanceof Annotation mark
                        && SourceNames.refersTo(mark.getTypeName(), parameter.marker())) {
                    method.modifiers().add(JavaLevel.copy(ast, mark));
                }
            }
            method.modifiers().add(ast.newModifier(Modifier.ModifierKeyword.PUBLIC_KEYWORD));
            Block body = ast.newBlock();
            ReturnStatement returned = ast.newReturnStatement();
            returned.setExpression(JavaLevel.copy(ast, value));
            body.statements().add(returned);
            method.setBody(body);
            return new Entry(parameter.key(), parameter.group(), method, parameter.unit().imports(), Reason.NO_KEY);
        }

        /** The same, importing each of {@code canonicalNames} too. */
        Entry importing(List<Name> names) {
            if (names.isEmpty()) return this;
            AST ast = method.getAST();
            List<ImportDeclaration> all = new ArrayList<>(imports);
            for (Name name : names) {
                ImportDeclaration added = ast.newImportDeclaration();
                added.setName(JavaLevel.copy(ast, name));
                all.add(added);
            }
            return new Entry(key, group, method, all, reason);
        }

        /** The same, carrying the time {@code at} its value was read: {@code @Param.Kept(at = …)}, spelled in full. */
        @SuppressWarnings("unchecked")
        Entry kept(Instant at) {
            AST ast = method.getAST();
            StringLiteral time = ast.newStringLiteral();
            time.setLiteralValue(at.toString());
            MemberValuePair pair = ast.newMemberValuePair();
            pair.setName(ast.newSimpleName("at"));
            pair.setValue(time);
            NormalAnnotation kept = ast.newNormalAnnotation();
            kept.setTypeName(ast.newName(KEPT));
            kept.values().add(pair);
            method.modifiers().add(0, kept);
            return this;
        }

        Entry asOrphan(Reason why) {
            return new Entry(key, group, method, imports, why);
        }

        /** Whether it sits where {@code now} is declared, by group and name. */
        boolean sits(ParamDeclaration now) {
            return key.equals(now.key()) && group.equals(now.group())
                    && method.getName().getIdentifier().equals(now.name());
        }

        Expression value() {
            Block body = method.getBody();
            if (body != null && body.statements().size() == 1
                    && body.statements().getFirst() instanceof ReturnStatement returned) {
                return returned.getExpression();
            }
            return null;
        }

        String java() {
            Expression value = value();
            if (value == null) return "";
            if (method.getRoot() instanceof CompilationUnit unit
                    && unit.getProperty(SOURCE) instanceof String source) {
                return source.substring(value.getStartPosition(), value.getStartPosition() + value.getLength());
            }
            return value.toString();
        }

        Orphan orphan() {
            return new Orphan(key, group, method.getName().getIdentifier(), java(), reason);
        }
    }

    private static final String SOURCE = "botmaker.botValues.source";

    /** What the folder holds: its live edits, its orphans, and who owns each marker. */
    private record Stored(boolean exists, List<Entry> live, List<Entry> orphans, Map<String, Coordinate> owners) {

        /** The Java of {@code key}'s value; empty when it follows the author's default. */
        Optional<String> body(ParamKey key) {
            return live.stream().filter(entry -> entry.key().equals(key)).findFirst().map(Entry::java);
        }
    }

    /** The folder read whole. */
    private Stored load() {
        Map<String, Coordinate> owners = readOwners();
        if (!project.isProject()) return new Stored(false, new ArrayList<>(), new ArrayList<>(), owners);
        ParamIds.Owners known = known(owners);
        List<Entry> orphans = new ArrayList<>();
        for (Reason reason : Reason.values()) orphans.addAll(read(orphansRoot(reason), known, reason));
        return new Stored(true, read(sourceRoot(), known, Reason.NO_KEY), orphans, owners);
    }

    /** Who owns each marker {@code owners} names: the bot, or a plugin. */
    private ParamIds.Owners known(Map<String, Coordinate> owners) {
        return known(bot, owners);
    }

    /** Who owns each marker {@code owners} names: {@code bot}, or a plugin. */
    static ParamIds.Owners known(Coordinate bot, Map<String, Coordinate> owners) {
        Set<String> botMarkers = new LinkedHashSet<>();
        Map<String, Coordinate> pluginMarkers = new LinkedHashMap<>();
        owners.forEach((marker, owner) -> {
            if (owner.equals(bot)) botMarkers.add(marker);
            else pluginMarkers.put(marker, owner);
        });
        return new ParamIds.Owners(bot, botMarkers, pluginMarkers);
    }

    /** The methods under {@code root} that carry a known mark; {@code reason} is an orphan's, unused for a live edit. */
    static List<Entry> read(Path root, ParamIds.Owners owners, Reason reason) {
        List<Entry> out = new ArrayList<>();
        for (Path file : javaFiles(root)) {
            String source;
            try {
                source = Files.readString(file);
            } catch (IOException unreadable) {
                continue;
            }
            CompilationUnit unit = BotParser.syntax(source);
            unit.setProperty(SOURCE, source);
            for (Object each : unit.types()) {
                if (!(each instanceof TypeDeclaration type)) continue;
                GroupName group = GroupName.of(type);
                for (MethodDeclaration method : type.getMethods()) {
                    ParamIds.keyOf(method, owners).ifPresent(key -> out.add(
                            new Entry(key, group, method, unit.imports(), reason)));
                }
            }
        }
        return out;
    }

    /**
     * Reads the folder, applies {@code change} under the lock, and writes back what it changed as one commit labelled
     * {@code label}. The folder is made a project on its first change. Empty when done or nothing changed.
     */
    private Optional<String> change(String label, Consumer<Stored> change) {
        return locked(() -> changed(label, change));
    }

    /** {@link #change}, by a caller that holds the lock. */
    private Optional<String> changed(String label, Consumer<Stored> change) {
        Stored model = load();
        Map<Path, String> before = files(model);
        change.accept(model);
        Map<Path, String> after = files(model);
        if (before.equals(after) && model.owners().equals(readOwners())) return Optional.empty();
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
            writeOwners(model.owners());
        } catch (IOException | UncheckedIOException e) {
            return Optional.of("Could not write " + project.whose() + ": " + e.getMessage());
        }
        Optional<String> committed = history.batching() ? Optional.empty()
                : project.commit(VersionOrigin.SAVE, label);
        history.changed();
        return committed;
    }

    /** Each file the model is, by path: one class per group, its edits' imports and methods. */
    private Map<Path, String> files(Stored model) {
        Map<Path, String> out = new TreeMap<>();
        layOut(sourceRoot(), model.live(), out);
        for (Reason reason : Reason.values()) {
            layOut(orphansRoot(reason), model.orphans().stream().filter(entry -> entry.reason() == reason).toList(),
                    out);
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    static void layOut(Path root, List<Entry> entries, Map<Path, String> out) {
        Map<GroupName, List<Entry>> byGroup = new TreeMap<>();
        for (Entry entry : entries) byGroup.computeIfAbsent(entry.group(), key -> new ArrayList<>()).add(entry);
        byGroup.forEach((group, members) -> {
            AST ast = JavaLevel.LATEST.newAst();
            CompilationUnit unit = ast.newCompilationUnit();
            if (!group.packagePath().isEmpty()) {
                PackageDeclaration declaration = ast.newPackageDeclaration();
                declaration.setName(ast.newName(group.packagePath().toArray(String[]::new)));
                unit.setPackage(declaration);
            }
            Map<String, ImportDeclaration> imports = new TreeMap<>();
            for (Entry member : members) {
                for (ImportDeclaration each : member.imports()) {
                    imports.putIfAbsent(each.toString(), JavaLevel.copy(ast, each));
                }
            }
            unit.imports().addAll(imports.values());
            TypeDeclaration type = ast.newTypeDeclaration();
            type.setName(ast.newSimpleName(group.simpleName()));
            type.modifiers().add(ast.newModifier(Modifier.ModifierKeyword.PUBLIC_KEYWORD));
            members.stream().sorted(Comparator.comparing((Entry member) -> member.key().owner())
                            .thenComparing(member -> member.key().id()))
                    .forEach(member -> type.bodyDeclarations().add(JavaLevel.copy(ast, member.method())));
            unit.types().add(type);
            StringBuilder text = new StringBuilder();
            SourceFormatter.format(JavaLevel.LATEST, unit.toString()).lines()
                    .forEach(line -> text.append(line.stripTrailing()).append('\n'));
            out.put(group.file(root), text.toString());
        });
    }

    /** {@code src/orphans/<reason>/}: an orphan's folder says why it is one. */
    private Path orphansRoot(Reason reason) {
        return root.resolve("src").resolve("orphans").resolve(reason.name().toLowerCase(Locale.ROOT));
    }

    private static List<Path> javaFiles(Path root) {
        if (!Files.isDirectory(root)) return List.of();
        try (Stream<Path> files = Files.walk(root)) {
            return files.filter(file -> file.toString().endsWith(".java")).sorted().toList();
        } catch (IOException | UncheckedIOException unreadable) {
            return List.of();
        }
    }

    /** {@value #OWNERS} read back; a line whose owner is no {@link Coordinate} is left out, its marks unread. */
    private Map<String, Coordinate> readOwners() {
        return readOwners(root);
    }

    /** {@value #OWNERS} of {@code root}. */
    static Map<String, Coordinate> readOwners(Path root) {
        Map<String, Coordinate> out = new TreeMap<>();
        Path file = root.resolve(OWNERS);
        if (!Files.isRegularFile(file)) return out;
        Properties properties = new Properties();
        try (Reader reader = Files.newBufferedReader(file)) {
            properties.load(reader);
        } catch (IOException | IllegalArgumentException unreadable) {
            return out;
        }
        properties.forEach((marker, owner) -> {
            try {
                out.put(marker.toString(), Coordinate.parse(owner.toString()));
            } catch (IllegalArgumentException garbled) {
                // Not written by writeOwners: a hand edit. Its marks are read as no one's.
            }
        });
        return out;
    }

    /** One line per marker, {@code marker=groupId:artifactId}, sorted, with no date: it changes only when an owner does. */
    private void writeOwners(Map<String, Coordinate> owners) throws IOException {
        writeOwners(root, owners);
    }

    /** {@value #OWNERS} of {@code root}, written when it changed. */
    static void writeOwners(Path root, Map<String, Coordinate> owners) throws IOException {
        StringBuilder text = new StringBuilder();
        new TreeMap<>(owners).forEach((marker, owner) -> text.append(marker).append('=').append(owner).append('\n'));
        Path file = root.resolve(OWNERS);
        Files.createDirectories(root);
        if (!Files.isRegularFile(file) || !Files.readString(file).contentEquals(text)) {
            Files.writeString(file, text.toString());
        }
    }

    private void writePom(Path pom) throws IOException {
        Model model = new Model();
        model.setModelVersion("4.0.0");
        model.setGroupId(projectBot.groupId());
        model.setArtifactId(projectBot.artifactId() + "-this-pc");
        model.setVersion("1");
        model.setName(project.whose().substring(0, 1).toUpperCase() + project.whose().substring(1));
        model.setDescription("Written and read by BotMaker only: the bot's parameters the user changed.");
        try (Writer writer = Files.newBufferedWriter(pom)) {
            new MavenXpp3Writer().write(writer, model);
        }
    }

    /**
     * {@code work} under the folder's locks: one per folder in this process, and, once the folder exists, a file lock
     * on {@code .lock} for another process (two cores, or Studio's in-process one beside {@code botmaker core}).
     */
    private Optional<String> locked(Supplier<Optional<String>> work) {
        synchronized (lock) {
            Path folder = project.folder();
            if (!Files.isDirectory(folder)) return Objects.requireNonNull(work.get());
            try (FileChannel channel = FileChannel.open(folder.resolve(LOCK_FILE),
                    StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                 FileLock ignored = channel.lock()) {
                return Objects.requireNonNull(work.get());
            } catch (IOException | OverlappingFileLockException e) {
                return Optional.of("Could not lock " + folder + ": " + e.getMessage());
            }
        }
    }
}
