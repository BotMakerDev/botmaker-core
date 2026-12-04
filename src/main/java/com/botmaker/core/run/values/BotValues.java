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
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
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
import java.util.function.BiConsumer;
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
 * <p><b>Facts</b> (§ Facts): what runs read of the game is kept under {@code facts/<key>/}, the key a hash of what its
 * group is keyed by ({@link FactKey}), each fact a method of its group's name carrying its read time
 * ({@code @Param.Kept}). A fact is written at once and committed once per run ({@link #commitFacts}).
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

    /** Where the values of each bot a bot calls are kept, in its own project. */
    public static final String CALLS = "calls";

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

    private BotValues(BotValues top, Coordinate called) {
        this.project = top.project;
        this.root = top.root.resolve(CALLS).resolve(called.groupId()).resolve(called.artifactId());
        this.bot = called;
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
        return new BotValues(this, called);
    }

    /**
     * {@code <configRoot>/bots/<groupId>/<artifactId>}: each part a folder name, which {@link Coordinate} checked when
     * it was made.
     */
    public static Path folder(Path configRoot, Coordinate bot) {
        return configRoot.resolve("bots").resolve(bot.groupId()).resolve(bot.artifactId());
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
            return load().live().stream().filter(entry -> entry.key().equals(key)).findFirst().map(Entry::java);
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

    // ── facts ───────────────────────────────────────────────────────────────────────────────────────────────

    /** A fact a run read: its value's Java and when it was read. */
    public record Fact(String java, Instant at) {}

    /**
     * The facts kept under {@code key} ({@link FactKey}) that a parameter {@code declared} has still takes, by key: one
     * whose id is gone, or whose type changed, is left on disk and not answered, so a run starts not knowing it.
     */
    public Map<ParamKey, Fact> facts(FactKey key, BotMarks.Declared declared) {
        Map<ParamKey, ParamDeclaration> byKey = new LinkedHashMap<>();
        for (ParamDeclaration each : declared.parameters()) byKey.putIfAbsent(each.key(), each);
        Map<ParamKey, Fact> out = new LinkedHashMap<>();
        synchronized (lock) {
            for (Entry entry : read(factsRoot(key), known(readOwners()), Reason.NO_KEY)) {
                ParamDeclaration now = byKey.get(entry.key());
                Optional<Instant> at = keptAt(entry.method());
                if (now == null || at.isEmpty() || entry.value() == null
                        || !TypeNodes.same(entry.method().getReturnType2(), now.type())) {
                    continue;
                }
                out.putIfAbsent(entry.key(), new Fact(entry.java(), at.get()));
            }
        }
        return out;
    }

    /**
     * Keeps {@code fact}'s value {@code java}, read at {@code at}, under {@code key}: written at once, so a crash loses
     * little, and committed by {@link #commitFacts} at the run's end. Empty when written, else why not.
     */
    public Optional<String> keepFact(FactKey key, ParamDeclaration fact, String java, Instant at) {
        Expression value = SourceParser.expression(JavaLevel.LATEST, java);
        if (value == null) return Optional.of("“" + java + "” is not a value Java reads.");
        return changeFacts(key, (entries, owners) -> {
            entries.removeIf(entry -> entry.key().equals(fact.key()));
            entries.add(Entry.of(fact, value).kept(at));
            owners.put(fact.marker(), fact.key().owner());
        });
    }

    /** Lets {@code fact} be unknown again under {@code key}, uncommitted as {@link #keepFact} is. */
    public Optional<String> forgetFact(FactKey key, ParamKey fact) {
        return changeFacts(key, (entries, owners) -> entries.removeIf(entry -> entry.key().equals(fact)));
    }

    /** Commits what {@link #keepFact} and {@link #forgetFact} wrote, one version labelled {@code label}; empty when done. */
    public Optional<String> commitFacts(String label) {
        return locked(() -> {
            if (!project.isProject()) return Optional.empty();
            Optional<String> committed = project.commit(VersionOrigin.SAVE, label);
            history.changed();
            return committed;
        });
    }

    /** The facts under {@code key}, changed by {@code change} and written back without a commit. */
    private Optional<String> changeFacts(FactKey key, BiConsumer<List<Entry>, Map<String, Coordinate>> change) {
        Path root = factsRoot(key);
        return locked(() -> {
            Map<String, Coordinate> owners = readOwners();
            List<Entry> entries = new ArrayList<>(read(root, known(owners), Reason.NO_KEY));
            Map<Path, String> before = new TreeMap<>();
            layOut(root, entries, before);
            change.accept(entries, owners);
            Map<Path, String> after = new TreeMap<>();
            layOut(root, entries, after);
            if (before.equals(after) && owners.equals(readOwners())) return Optional.empty();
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
                writeOwners(owners);
            } catch (IOException | UncheckedIOException e) {
                return Optional.of("Could not write " + project.whose() + ": " + e.getMessage());
            }
            return Optional.empty();
        });
    }

    /** {@code facts/<key>/}: a key is a hash or {@code default}, never a value. */
    private Path factsRoot(FactKey key) {
        return root.resolve("facts").resolve(key.folderName());
    }

    /** {@code src/main/java} of {@link #root}. */
    private Path sourceRoot() {
        return root.resolve("src").resolve("main").resolve("java");
    }

    /** When {@code method}'s value was read, {@code @Param.Kept(at = …)}. */
    private static Optional<Instant> keptAt(MethodDeclaration method) {
        for (Object modifier : method.modifiers()) {
            if (!(modifier instanceof NormalAnnotation kept)
                    || !SourceNames.refersTo(kept.getTypeName(), KEPT)) {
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

    /** {@code @Param.Kept}'s canonical name, which a facts file spells in full. */
    private static final String KEPT = Param.Kept.class.getCanonicalName();

    // ── writing ─────────────────────────────────────────────────────────────────────────────────────────────

    /**
     * Gives {@code parameter} the value {@code java}, one commit labelled {@code label}. Empty when written, else why
     * not: Java that is not one expression, or a folder that cannot be written.
     */
    public Optional<String> write(ParamDeclaration parameter, String java, String label) {
        Expression value = SourceParser.expression(JavaLevel.LATEST, java);
        if (value == null) return Optional.of("“" + java + "” is not a value Java reads.");
        return change(label, model -> {
            model.live().removeIf(entry -> entry.key().equals(parameter.key()));
            model.live().add(Entry.of(parameter, value));
            model.owners().put(parameter.marker(), parameter.key().owner());
        });
    }

    /**
     * {@link #write(ParamDeclaration, String, String)} with a value the grammar built: its tree, and the classes it
     * names by simple name imported beside the declaration's own imports.
     */
    public Optional<String> write(ParamDeclaration parameter, JavaValue value, String label) {
        return change(label, model -> {
            model.live().removeIf(entry -> entry.key().equals(parameter.key()));
            model.live().add(Entry.of(parameter, value.node()).importing(value.imports()));
            model.owners().put(parameter.marker(), parameter.key().owner());
        });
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
    private record Entry(ParamKey key, GroupName group, MethodDeclaration method, List<ImportDeclaration> imports,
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
        Entry importing(List<String> canonicalNames) {
            if (canonicalNames.isEmpty()) return this;
            AST ast = method.getAST();
            List<ImportDeclaration> all = new ArrayList<>(imports);
            for (String name : canonicalNames) {
                ImportDeclaration added = ast.newImportDeclaration();
                added.setName(ast.newName(name));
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
    private record Stored(boolean exists, List<Entry> live, List<Entry> orphans, Map<String, Coordinate> owners) {}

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
        Set<String> botMarkers = new LinkedHashSet<>();
        Map<String, Coordinate> pluginMarkers = new LinkedHashMap<>();
        owners.forEach((marker, owner) -> {
            if (owner.equals(bot)) botMarkers.add(marker);
            else pluginMarkers.put(marker, owner);
        });
        return new ParamIds.Owners(bot, botMarkers, pluginMarkers);
    }

    /** The methods under {@code root} that carry a known mark; {@code reason} is an orphan's, unused for a live edit. */
    private List<Entry> read(Path root, ParamIds.Owners owners, Reason reason) {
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
        return locked(() -> {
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
        });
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
    private static void layOut(Path root, List<Entry> entries, Map<Path, String> out) {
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
