// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.calls;

import com.botmaker.bot.calls.CalledBot;
import com.botmaker.core.calls.CalledBots.Linked;
import com.botmaker.core.calls.CalledBots.Source;
import com.botmaker.core.project.FileJournal;
import com.botmaker.core.project.SourceWriter;
import com.botmaker.java.edit.helpers.AstRewriteHelper;
import com.botmaker.java.grammar.BotAnnotation;
import com.botmaker.java.grammar.ParamsFitter;
import com.botmaker.java.grammar.SourceParser;
import com.botmaker.java.parse.JavaLevel;
import com.botmaker.plugin.api.PluginState;
import com.botmaker.plugin.api.meta.Migrate;
import org.eclipse.jdt.core.dom.AST;
import org.eclipse.jdt.core.dom.ASTNode;
import org.eclipse.jdt.core.dom.ASTVisitor;
import org.eclipse.jdt.core.dom.Annotation;
import org.eclipse.jdt.core.dom.BodyDeclaration;
import org.eclipse.jdt.core.dom.CompilationUnit;
import org.eclipse.jdt.core.dom.ExpressionMethodReference;
import org.eclipse.jdt.core.dom.ImportDeclaration;
import org.eclipse.jdt.core.dom.MethodDeclaration;
import org.eclipse.jdt.core.dom.MethodInvocation;
import org.eclipse.jdt.core.dom.Name;
import org.eclipse.jdt.core.dom.NameQualifiedType;
import org.eclipse.jdt.core.dom.PackageDeclaration;
import org.eclipse.jdt.core.dom.SimpleName;
import org.eclipse.jdt.core.dom.SimpleType;
import org.eclipse.jdt.core.dom.SingleVariableDeclaration;
import org.eclipse.jdt.core.dom.Type;
import org.eclipse.jdt.core.dom.TypeDeclaration;
import org.eclipse.jdt.core.dom.TypeMethodReference;
import org.eclipse.jdt.core.dom.rewrite.ASTRewrite;
import org.eclipse.jdt.core.dom.rewrite.ListRewrite;

import javax.lang.model.SourceVersion;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Predicate;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * The parameters of the bots a bot calls, kept in the caller (spec {@code 2026-11-29-bot-contract-design.md} §5.4): each
 * bot of the chain's {@code starting-params/bot/} {@code @Param} groups, from its folder or its {@code .bmk}, copied into
 * the caller's {@code starting-params/<group>/<artifact>/} under the caller's {@code params.<group>.<artifact>} package,
 * each part named as a plugin's ({@link PluginState#part}). {@code params/} is then fitted to it by {@link ParamsFitter},
 * so the caller's own values stay. Run before each compile; never asks the network.
 *
 * <p>Only what a caller can set crosses: a method naming a type outside the JDK and {@code com.botmaker.bot} is left
 * out, a parameter so left with a {@link CopyNote}. Each copied folder holds a {@link #MARK} file, its bot's coordinate
 * and those notes, which is how a folder of a bot that left the chain is told from a plugin's and removed, the
 * {@code params/} copy backed up first. A bot of the chain that is not found keeps the folder it had.
 *
 * <p>The bot's own {@code @Migrate} rename rules cross, so a rename keeps the caller's value; the mark also keeps the
 * caller's {@link Decision}s of an update ({@link ChainUpdate}), applied again at each fit.
 */
public final class ChainParams {

    /** The file that marks a folder of {@code starting-params/} as a called bot's: its coordinate, then its notes. */
    public static final String MARK = ".called-bot";

    /** Why a parameter is left out of the caller's copy. */
    public static final String CANNOT_SET = "callers cannot set it";

    /** Why a bot's parameters are not copied at all: its folder name is a plugin's. */
    public static final String TAKEN = "its folder in starting-params/ holds another's parameters";

    private static final String BOT_GROUPS = ParamsFitter.STARTING + "/bot/";
    private static final String BACKUPS = ".botmaker/values-removed";
    private static final String MIGRATE = Migrate.class.getName();
    private static final String SOURCES = "src/main/java";
    private static final String DECISION = ">";

    /** A parameter of {@code bot} ({@code Group.method}) the caller's copy lacks, and why. */
    public record CopyNote(CalledBot bot, String parameter, String why) {}

    /**
     * What the caller decided, at an update, of a parameter its bot no longer has ({@code Group.method}), kept in the
     * copy's {@link #MARK} so each fit applies it again (spec §5.6): {@link Decided#BECOMES} writes the caller's rename
     * rule to {@code value}, a parameter of the same group, which wins over the bot's own; {@link Decided#KEPT} keeps the
     * method while the caller's code names it, {@code value} its note.
     */
    record Decision(Decided kind, String parameter, String value) {

        enum Decided {
            BECOMES("becomes"), KEPT("kept"), UNKNOWN("unknown");

            private final String id;

            Decided(String id) {
                this.id = id;
            }

            String id() {
                return id;
            }

            static Decided fromId(String id) {
                for (Decided each : values()) if (each.id.equals(id)) return each;
                return UNKNOWN;
            }
        }

        String group() {
            return parameter.substring(0, parameter.indexOf('.'));
        }

        String method() {
            return parameter.substring(parameter.indexOf('.') + 1);
        }

        private String line() {
            return DECISION + kind.id() + '\t' + parameter + '\t' + value;
        }

        private static Optional<Decision> read(String line) {
            if (!line.startsWith(DECISION)) return Optional.empty();
            String[] parts = line.substring(DECISION.length()).split("\t", 3);
            if (parts.length != 3 || parts[1].indexOf('.') <= 0) return Optional.empty();
            Decided kind = Decided.fromId(parts[0]);
            return kind == Decided.UNKNOWN ? Optional.empty() : Optional.of(new Decision(kind, parts[1], parts[2]));
        }
    }

    /** What a fit changed, each file relative to the project, and every note of the chain's copies. */
    public record Fitted(List<Path> changed, List<CopyNote> notes) {
        public Fitted {
            changed = List.copyOf(changed);
            notes = List.copyOf(notes);
        }
    }

    private ChainParams() {}

    /**
     * Fits {@code project}'s copies of {@code chain}'s parameters: writes what differs, removes what no bot of the chain
     * gives any more. {@code paramsRoot} is the project's {@code params} package folder and {@code basePackage} its
     * base package. Only the JDK's and bot-api's types cross.
     */
    public static Fitted fit(JavaLevel level, Path project, Path paramsRoot, String basePackage, CalledBots.Chain chain)
            throws IOException {
        return fit(level, project, paramsRoot, basePackage, chain, ChainParams::crosses);
    }

    /** {@link #fit(JavaLevel, Path, Path, String, CalledBots.Chain)} where the types {@code crosses} names cross. */
    public static Fitted fit(JavaLevel level, Path project, Path paramsRoot, String basePackage, CalledBots.Chain chain,
                             Predicate<String> crosses) throws IOException {
        Path startingRoot = project.resolve(ParamsFitter.STARTING);
        List<Path> changed = new ArrayList<>();
        List<CopyNote> notes = new ArrayList<>();
        Set<Path> kept = new HashSet<>();
        // A bot not found hides the bots it calls, so no folder is dropped while one is missing.
        boolean whole = true;
        for (Linked linked : chain.bots()) {
            Path folder = folderOf(linked.bot());
            kept.add(folder);
            if (linked.source() instanceof Source.Missing) {
                whole = false;
                notes.addAll(notesIn(startingRoot.resolve(folder)));
                continue;
            }
            if (!ours(startingRoot.resolve(folder), linked.bot())) {
                notes.add(new CopyNote(linked.bot(), "*", TAKEN));
                continue;
            }
            String pkg = basePackage + "." + ParamsFitter.PARAMS + "." + folder.getName(0) + "." + folder.getName(1);
            Map<String, String> wanted = new TreeMap<>();
            List<CopyNote> mine = new ArrayList<>();
            groupsOf(linked.source()).forEach((name, source) ->
                    copy(level, source, pkg, linked.bot(), mine, crosses).ifPresent(text -> wanted.put(name, text)));
            Path target = startingRoot.resolve(folder);
            List<Decision> decided = new ArrayList<>();
            for (Decision decision : decisionsIn(target)) {
                String file = decision.group() + ".java";
                Path had = target.resolve(file);
                if (!wanted.containsKey(file) || !Files.isRegularFile(had)) continue;
                Optional<String> applied = switch (decision.kind()) {
                    case BECOMES -> withRule(level, wanted.get(file), Files.readString(had), decision);
                    case KEPT -> namedBy(level, project.resolve(SOURCES), paramsRoot, pkg + "." + decision.group(),
                            decision.method())
                            ? withKept(level, wanted.get(file), Files.readString(had), decision) : Optional.empty();
                    case UNKNOWN -> Optional.empty();
                };
                if (applied.isEmpty()) {
                    // a rename rule stays the caller's for good, as a committed one does; a kept method goes with its use
                    if (decision.kind() == Decision.Decided.BECOMES) decided.add(decision);
                    continue;
                }
                wanted.put(file, applied.get());
                decided.add(decision);
                if (decision.kind() == Decision.Decided.KEPT) {
                    mine.add(new CopyNote(linked.bot(), decision.parameter(), decision.value()));
                }
            }
            if (wanted.isEmpty() && mine.isEmpty()) {
                kept.remove(folder);
                continue;
            }
            notes.addAll(mine);
            Files.createDirectories(target);
            for (Map.Entry<String, String> file : wanted.entrySet()) {
                changed.addAll(writeIfDiffers(project, target.resolve(file.getKey()), file.getValue()));
            }
            for (Path old : javaFiles(target)) {
                if (wanted.containsKey(old.getFileName().toString())) continue;
                deleteHeard(old);
                changed.add(project.relativize(old));
            }
            changed.addAll(writeIfDiffers(project, target.resolve(MARK), markOf(linked.bot(), mine, decided)));
        }
        for (Path folder : whole ? markedFolders(startingRoot) : List.<Path>of()) {
            if (!kept.contains(folder)) changed.addAll(drop(project, paramsRoot, folder));
        }
        return new Fitted(changed, notes);
    }

    /**
     * Whether {@code folder} may hold {@code bot}'s copy: absent, empty, or marked as its own. A folder of a plugin's
     * whose name the bot's coordinate also spells ({@code a-b} and {@code a_b}) is never written over.
     */
    private static boolean ours(Path folder, CalledBot bot) throws IOException {
        Path mark = folder.resolve(MARK);
        if (Files.isRegularFile(mark)) {
            List<String> lines = Files.readAllLines(mark);
            return !lines.isEmpty() && lines.getFirst().trim().equals(bot.coordinate());
        }
        return javaFiles(folder).isEmpty();
    }

    /** Every note the copies in {@code project}'s {@code starting-params/} keep, as the Parameters window shows them. */
    public static List<CopyNote> notes(Path project) throws IOException {
        Path startingRoot = project.resolve(ParamsFitter.STARTING);
        List<CopyNote> out = new ArrayList<>();
        for (Path folder : markedFolders(startingRoot)) out.addAll(notesIn(startingRoot.resolve(folder)));
        return out;
    }

    /** Whether {@code project}'s {@code starting-params/} holds a called bot's copy, which an unlink leaves to remove. */
    public static boolean hasCopies(Path project) throws IOException {
        return !markedFolders(project.resolve(ParamsFitter.STARTING)).isEmpty();
    }

    /** {@code bot}'s folder below {@code starting-params/} and {@code params/}: {@code com_github_x/b}. */
    static Path folderOf(CalledBot bot) {
        return Path.of(PluginState.part(bot.groupId()), PluginState.part(bot.artifactId()));
    }

    /**
     * {@code source}, a group of {@code bot}'s, as the caller's copy: in {@code pkg}, without the imports and methods
     * that name a type a caller cannot set, each such parameter noted in {@code notes}. Empty for a file that is no
     * {@code @Param} group or does not parse. Only the JDK's and bot-api's types cross.
     */
    static Optional<String> copy(JavaLevel level, String source, String pkg, CalledBot bot, List<CopyNote> notes) {
        return copy(level, source, pkg, bot, notes, ChainParams::crosses);
    }

    /** {@link #copy(JavaLevel, String, String, CalledBot, List)} where the types {@code crosses} names cross. */
    static Optional<String> copy(JavaLevel level, String source, String pkg, CalledBot bot, List<CopyNote> notes,
                                 Predicate<String> crosses) {
        CompilationUnit unit = SourceParser.parse(level, source);
        if (SourceParser.hasSyntaxErrors(unit) || unit.getPackage() == null) return Optional.empty();
        TypeDeclaration group = null;
        for (Object each : unit.types()) {
            if (each instanceof TypeDeclaration type && !type.isInterface() && BotAnnotation.PARAM.on(type) != null) {
                group = type;
                break;
            }
        }
        if (group == null) return Optional.empty();
        ASTRewrite rewrite = ASTRewrite.create(unit.getAST());
        rewrite.set(unit.getPackage(), PackageDeclaration.NAME_PROPERTY, unit.getAST().newName(pkg), null);
        List<ImportDeclaration> imports = new ArrayList<>();
        Set<String> gone = new HashSet<>();
        for (Object each : unit.imports()) {
            ImportDeclaration imp = (ImportDeclaration) each;
            String name = imp.getName().getFullyQualifiedName();
            if (crosses.test(name) || name.equals(MIGRATE)) imports.add(imp);
            else {
                rewrite.remove(imp, null);
                if (!imp.isOnDemand()) gone.add(name.substring(name.lastIndexOf('.') + 1));
            }
        }
        // A plugin's annotation on the group (the SDK's @Facts: values the run writes) makes it the called bot's own.
        for (Object each : group.modifiers()) {
            if (each instanceof Annotation annotation && usesAny(annotation.getTypeName(), gone)) {
                for (MethodDeclaration method : group.getMethods()) {
                    if (ParamsFitter.isParameter(method)) {
                        notes.add(new CopyNote(bot, group.getName().getIdentifier() + "."
                                + method.getName().getIdentifier(), CANNOT_SET));
                    }
                }
                return Optional.empty();
            }
        }
        // A member the copy keeps may still name, in a body or an initializer, what its import no longer brings.
        for (Object each : group.bodyDeclarations()) {
            if (!(each instanceof MethodDeclaration) && usesAny((BodyDeclaration) each, gone)) {
                rewrite.remove((BodyDeclaration) each, null);
            }
        }
        for (MethodDeclaration method : group.getMethods()) {
            if (!usesAny(method.getBody(), gone)) {
                if (namesOnlyCrossing(method, imports, crosses)) continue;
                // the bot's own rename rule, which carries the caller's value across its rename (spec §5.6)
                if (ParamsFitter.renameTarget(method).isPresent() && returnCrosses(method, imports, crosses)) continue;
            }
            rewrite.remove(method, null);
            if (ParamsFitter.isParameter(method)) {
                notes.add(new CopyNote(bot, group.getName().getIdentifier() + "." + method.getName().getIdentifier(),
                        CANNOT_SET));
            }
        }
        return Optional.of(AstRewriteHelper.applyRewrite(rewrite, source));
    }

    /** Whether {@code node} writes any of {@code names} as a simple name, which is how an imported type is used. */
    private static boolean usesAny(ASTNode node, Set<String> names) {
        if (node == null || names.isEmpty()) return false;
        boolean[] found = {false};
        node.accept(new ASTVisitor() {
            @Override
            public boolean visit(SimpleName name) {
                if (names.contains(name.getIdentifier())) found[0] = true;
                return false;
            }
        });
        return found[0];
    }

    /** Whether a qualified name is of a type every caller may set: the JDK's or bot-api's. */
    private static boolean crosses(String qualified) {
        return qualified.startsWith("java.") || qualified.startsWith("com.botmaker.bot.");
    }

    /**
     * The types a caller whose resolved classpath is {@code jars} may set (spec 2026-11-30, *Types that cross a call*):
     * the JDK's, bot-api's, and every class one of those jars holds, a nested one by its dotted name. A jar that does
     * not read adds nothing.
     */
    public static Predicate<String> crossing(List<String> jars) {
        Set<String> classes = new HashSet<>();
        for (String jar : jars) {
            if (!jar.endsWith(".jar")) continue;
            try (ZipFile zip = new ZipFile(jar)) {
                zip.stream().map(ZipEntry::getName)
                        .filter(name -> name.endsWith(".class") && !name.startsWith("META-INF/"))
                        .forEach(name -> classes.add(name.substring(0, name.length() - ".class".length())
                                .replace('/', '.').replace('$', '.')));
            } catch (IOException e) {
                // a jar that does not read lends no type
            }
        }
        return qualified -> crosses(qualified) || classes.contains(qualified);
    }

    /** Whether every type {@code method}'s return type names crosses, by {@code imports}. */
    private static boolean returnCrosses(MethodDeclaration method, List<ImportDeclaration> imports,
                                         Predicate<String> crosses) {
        List<Name> names = new ArrayList<>();
        method.getReturnType2().accept(typeNames(names));
        return names.stream().allMatch(name -> resolvesCrossing(name.getFullyQualifiedName(), imports, crosses));
    }

    private static ASTVisitor typeNames(List<Name> names) {
        return new ASTVisitor() {
            @Override
            public boolean visit(SimpleType node) {
                names.add(node.getName());
                return true;
            }

            @Override
            public boolean visit(NameQualifiedType node) {
                names.add(node.getQualifier());
                return true;
            }
        };
    }

    /** Whether every type {@code method}'s signature and annotations name crosses, by {@code imports}. */
    private static boolean namesOnlyCrossing(MethodDeclaration method, List<ImportDeclaration> imports,
                                             Predicate<String> crosses) {
        List<Name> names = new ArrayList<>();
        ASTVisitor collect = typeNames(names);
        if (method.getReturnType2() != null) method.getReturnType2().accept(collect);
        for (Object each : method.parameters()) ((SingleVariableDeclaration) each).getType().accept(collect);
        for (Object each : method.modifiers()) {
            if (each instanceof Annotation annotation) names.add(annotation.getTypeName());
        }
        for (Object each : method.thrownExceptionTypes()) ((Type) each).accept(collect);
        return names.stream().allMatch(name -> resolvesCrossing(name.getFullyQualifiedName(), imports, crosses));
    }

    /** Whether the type {@code written} in a source of {@code imports}, which all cross, is one {@code crosses}. */
    private static boolean resolvesCrossing(String written, List<ImportDeclaration> imports, Predicate<String> crosses) {
        String first = written.contains(".") ? written.substring(0, written.indexOf('.')) : written;
        if (Character.isLowerCase(first.charAt(0))) return crosses.test(written);
        for (ImportDeclaration imp : imports) {
            String name = imp.getName().getFullyQualifiedName();
            if (!imp.isOnDemand() && !imp.isStatic() && name.endsWith("." + first)) return true;
        }
        for (ImportDeclaration imp : imports) {
            if (imp.isOnDemand() && !imp.isStatic()) {
                String named = imp.getName().getFullyQualifiedName() + "." + first;
                // the JDK's and bot-api's by loading, since every package of theirs crosses; a library's by its jar
                if (loads(named) || !crosses(named) && crosses.test(named)) return true;
            }
        }
        return loads("java.lang." + first);
    }

    private static boolean loads(String className) {
        try {
            Class.forName(className, false, ChainParams.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError e) {
            return false;
        }
    }

    /** {@code source}'s {@code starting-params/bot/} files by name: its folder's, or its {@code .bmk}'s entries. */
    static Map<String, String> groupsOf(Source source) throws IOException {
        Map<String, String> out = new TreeMap<>();
        switch (source) {
            case Source.Folder folder -> {
                Path dir = folder.dir().resolve(BOT_GROUPS);
                for (Path file : javaFiles(dir)) out.put(file.getFileName().toString(), Files.readString(file));
            }
            case Source.RunCopy copy -> readZip(copy.bmk(), out);
            case Source.Bmk bmk -> readZip(bmk.bmk(), out);
            case Source.Missing ignored -> { }
        }
        return out;
    }

    private static void readZip(Path bmk, Map<String, String> out) throws IOException {
        try (ZipFile zip = new ZipFile(bmk.toFile())) {
            for (ZipEntry entry : zip.stream().toList()) {
                String name = entry.getName();
                if (!name.startsWith(BOT_GROUPS) || !name.endsWith(".java")) continue;
                String file = name.substring(BOT_GROUPS.length());
                // a group's file name is its class's: anything else (a separator, "..") could leave the folder
                if (!SourceVersion.isIdentifier(file.substring(0, file.length() - ".java".length()))) continue;
                try (InputStream in = zip.getInputStream(entry)) {
                    out.put(file, new String(in.readAllBytes(), StandardCharsets.UTF_8));
                }
            }
        }
    }

    private static String markOf(CalledBot bot, List<CopyNote> notes, List<Decision> decisions) {
        StringBuilder out = new StringBuilder(bot.coordinate()).append('\n');
        for (CopyNote note : notes) out.append(note.parameter()).append('\t').append(note.why()).append('\n');
        for (Decision decision : decisions) out.append(decision.line()).append('\n');
        return out.toString();
    }

    private static List<CopyNote> notesIn(Path folder) throws IOException {
        Path mark = folder.resolve(MARK);
        if (!Files.isRegularFile(mark)) return List.of();
        List<String> lines = Files.readAllLines(mark);
        if (lines.isEmpty() || lines.getFirst().isBlank()) return List.of();
        CalledBot bot = CalledBot.from(lines.getFirst().trim());
        List<CopyNote> out = new ArrayList<>();
        for (String line : lines.subList(1, lines.size())) {
            int tab = line.indexOf('\t');
            if (tab > 0 && !line.startsWith(DECISION)) {
                out.add(new CopyNote(bot, line.substring(0, tab), line.substring(tab + 1)));
            }
        }
        return out;
    }

    /** The decisions {@code folder}'s {@link #MARK} keeps. */
    private static List<Decision> decisionsIn(Path folder) throws IOException {
        Path mark = folder.resolve(MARK);
        if (!Files.isRegularFile(mark)) return List.of();
        List<String> lines = Files.readAllLines(mark);
        return lines.stream().skip(1).map(Decision::read).flatMap(Optional::stream).toList();
    }

    /** Whether {@code project}'s {@code starting-params/} holds a copy of {@code bot}'s, marked as its own. */
    static boolean holdsCopy(Path project, CalledBot bot) throws IOException {
        Path mark = project.resolve(ParamsFitter.STARTING).resolve(folderOf(bot)).resolve(MARK);
        if (!Files.isRegularFile(mark)) return false;
        List<String> lines = Files.readAllLines(mark);
        return !lines.isEmpty() && lines.getFirst().trim().equals(bot.coordinate());
    }

    /**
     * Keeps {@code decisions} in the copy of {@code bot} in {@code project}, each in place of any earlier one on its
     * parameter, and forgets the earlier ones on {@code forgotten}; the next fit applies them. False when the project
     * holds no copy of {@code bot}.
     */
    static boolean decide(Path project, CalledBot bot, List<Decision> decisions, Set<String> forgotten)
            throws IOException {
        if (!holdsCopy(project, bot)) return false;
        Path mark = project.resolve(ParamsFitter.STARTING).resolve(folderOf(bot)).resolve(MARK);
        List<String> lines = Files.readAllLines(mark);
        Set<String> replaced = new HashSet<>(forgotten);
        decisions.forEach(decision -> replaced.add(decision.parameter()));
        StringBuilder out = new StringBuilder();
        for (String line : lines) {
            Optional<Decision> had = Decision.read(line);
            if (had.isEmpty() || !replaced.contains(had.get().parameter())) out.append(line).append('\n');
        }
        for (Decision decision : decisions) out.append(decision.line()).append('\n');
        Files.writeString(mark, out.toString());
        return true;
    }

    /**
     * {@code text}, a group as its bot now gives it, with the caller's rule that {@code decision}'s parameter became
     * its value, at the type {@code had} (the caller's copy before) gave it, in place of any rule of the bot's on that
     * name. Empty when the group lacks the new parameter, still has the old, or {@code had} lacks the old name.
     */
    private static Optional<String> withRule(JavaLevel level, String text, String had, Decision decision) {
        CompilationUnit unit = SourceParser.parse(level, text);
        TypeDeclaration group = groupNamed(unit, decision.group());
        String to = decision.value().substring(decision.value().indexOf('.') + 1);
        CompilationUnit before = SourceParser.parse(level, had);
        Optional<MethodDeclaration> old = methodNamed(groupNamed(before, decision.group()), decision.method());
        if (group == null || old.isEmpty() || parameterNamed(group, to).isEmpty()
                || parameterNamed(group, decision.method()).isPresent()) {
            return Optional.empty();
        }
        AST ast = unit.getAST();
        ASTRewrite rewrite = ASTRewrite.create(ast);
        ListRewrite body = rewrite.getListRewrite(group, TypeDeclaration.BODY_DECLARATIONS_PROPERTY);
        for (MethodDeclaration each : group.getMethods()) {
            if (each.getName().getIdentifier().equals(decision.method())) body.remove(each, null);
        }
        body.insertLast(ParamsFitter.renameRule(ast, decision.group(), decision.method(), to,
                old.get().getReturnType2()), null);
        addImports(rewrite, unit, before, true);
        return Optional.of(AstRewriteHelper.applyRewrite(rewrite, text));
    }

    /**
     * {@code text}, a group as its bot now gives it, with {@code decision}'s parameter copied back from {@code had},
     * the caller's copy before, value and all. Empty when the group has a method of that name or {@code had} lacks the
     * parameter.
     */
    private static Optional<String> withKept(JavaLevel level, String text, String had, Decision decision) {
        CompilationUnit unit = SourceParser.parse(level, text);
        TypeDeclaration group = groupNamed(unit, decision.group());
        CompilationUnit before = SourceParser.parse(level, had);
        Optional<MethodDeclaration> old = parameterNamed(groupNamed(before, decision.group()), decision.method());
        if (group == null || old.isEmpty() || methodNamed(group, decision.method()).isPresent()) return Optional.empty();
        AST ast = unit.getAST();
        ASTRewrite rewrite = ASTRewrite.create(ast);
        rewrite.getListRewrite(group, TypeDeclaration.BODY_DECLARATIONS_PROPERTY)
                .insertLast(JavaLevel.copy(ast, old.get()), null);
        addImports(rewrite, unit, before, false);
        return Optional.of(AstRewriteHelper.applyRewrite(rewrite, text));
    }

    /** Adds to {@code unit} each single-type import of {@code before} that crosses and it lacks, and the rule's own. */
    private static void addImports(ASTRewrite rewrite, CompilationUnit unit, CompilationUnit before, boolean rule) {
        Set<String> has = new HashSet<>();
        for (Object each : unit.imports()) has.add(((ImportDeclaration) each).getName().getFullyQualifiedName());
        ListRewrite imports = rewrite.getListRewrite(unit, CompilationUnit.IMPORTS_PROPERTY);
        AST ast = unit.getAST();
        for (Object each : before.imports()) {
            ImportDeclaration imp = (ImportDeclaration) each;
            String name = imp.getName().getFullyQualifiedName();
            if (imp.isStatic() || imp.isOnDemand() || !crosses(name) || !has.add(name)) continue;
            imports.insertLast(JavaLevel.copy(ast, imp), null);
        }
        if (rule && has.add(MIGRATE)) {
            ImportDeclaration migrate = ast.newImportDeclaration();
            migrate.setName(ast.newName(MIGRATE));
            imports.insertLast(migrate, null);
        }
    }

    private static TypeDeclaration groupNamed(CompilationUnit unit, String name) {
        for (Object each : unit.types()) {
            if (each instanceof TypeDeclaration type && type.getName().getIdentifier().equals(name)) return type;
        }
        return null;
    }

    private static Optional<MethodDeclaration> methodNamed(TypeDeclaration group, String name) {
        if (group == null) return Optional.empty();
        return Stream.of(group.getMethods()).filter(m -> m.getName().getIdentifier().equals(name)).findFirst();
    }

    private static Optional<MethodDeclaration> parameterNamed(TypeDeclaration group, String name) {
        return methodNamed(group, name).filter(ParamsFitter::isParameter);
    }

    /**
     * Whether a source under {@code sources}, outside {@code paramsRoot}, names {@code method} of the class
     * {@code qualified}: by a method reference or a call on that class, imported or written in full.
     */
    private static boolean namedBy(JavaLevel level, Path sources, Path paramsRoot, String qualified, String method)
            throws IOException {
        if (!Files.isDirectory(sources)) return false;
        String simple = qualified.substring(qualified.lastIndexOf('.') + 1);
        String pkg = qualified.substring(0, qualified.lastIndexOf('.'));
        Path params = paramsRoot.toAbsolutePath().normalize();
        List<Path> files;
        try (Stream<Path> walk = Files.walk(sources)) {
            files = walk.filter(f -> Files.isRegularFile(f) && f.toString().endsWith(".java"))
                    .filter(f -> !f.toAbsolutePath().normalize().startsWith(params)).sorted().toList();
        }
        for (Path file : files) {
            CompilationUnit unit = SourceParser.parse(level, Files.readString(file));
            boolean imported = false;
            for (Object each : unit.imports()) {
                ImportDeclaration imp = (ImportDeclaration) each;
                String name = imp.getName().getFullyQualifiedName();
                if (!imp.isStatic() && (imp.isOnDemand() ? name.equals(pkg) : name.equals(qualified))) imported = true;
            }
            boolean simpleNames = imported;
            boolean[] found = {false};
            unit.accept(new ASTVisitor() {
                private boolean onTheClass(Name receiver, SimpleName name) {
                    if (!name.getIdentifier().equals(method) || receiver == null) return false;
                    return receiver.isSimpleName()
                            ? simpleNames && ((SimpleName) receiver).getIdentifier().equals(simple)
                            : receiver.getFullyQualifiedName().equals(qualified);
                }

                @Override
                public boolean visit(ExpressionMethodReference node) {
                    if (node.getExpression() instanceof Name receiver && onTheClass(receiver, node.getName())) {
                        found[0] = true;
                    }
                    return !found[0];
                }

                @Override
                public boolean visit(TypeMethodReference node) {
                    if (node.getType() instanceof SimpleType type && onTheClass(type.getName(), node.getName())) {
                        found[0] = true;
                    }
                    return !found[0];
                }

                @Override
                public boolean visit(MethodInvocation node) {
                    if (node.getExpression() instanceof Name receiver && onTheClass(receiver, node.getName())) {
                        found[0] = true;
                    }
                    return !found[0];
                }
            });
            if (found[0]) return true;
        }
        return false;
    }

    /** The folders of {@code startingRoot}, {@code <group>/<artifact>}, that hold a {@link #MARK}. */
    static List<Path> markedFolders(Path startingRoot) throws IOException {
        if (!Files.isDirectory(startingRoot)) return List.of();
        try (Stream<Path> walk = Files.walk(startingRoot, 3)) {
            return walk.filter(p -> p.getFileName().toString().equals(MARK) && Files.isRegularFile(p))
                    .map(p -> startingRoot.relativize(p.getParent()))
                    .filter(p -> p.getNameCount() == 2)
                    .sorted().toList();
        }
    }

    /** Removes {@code folder} from both copies, {@code params/}'s files backed up first; what it removed. */
    private static List<Path> drop(Path project, Path paramsRoot, Path folder) throws IOException {
        List<Path> removed = new ArrayList<>();
        Path mine = paramsRoot.resolve(folder);
        Path pass = project.resolve(BACKUPS).resolve("unlinked-" + System.currentTimeMillis());
        for (Path file : javaFiles(mine)) {
            Path backup = pass.resolve(paramsRoot.relativize(file));
            Files.createDirectories(backup.getParent());
            Files.copy(file, backup, StandardCopyOption.REPLACE_EXISTING);
            deleteHeard(file);
            removed.add(project.relativize(file));
        }
        Path starting = project.resolve(ParamsFitter.STARTING).resolve(folder);
        try (Stream<Path> walk = Files.walk(starting)) {
            for (Path file : walk.filter(Files::isRegularFile).toList()) {
                deleteHeard(file);
                removed.add(project.relativize(file));
            }
        }
        deleteEmpty(starting, project.resolve(ParamsFitter.STARTING));
        deleteEmpty(mine, paramsRoot);
        return removed;
    }

    /** Deletes {@code dir} and each parent up to {@code root}, excluded, while empty. */
    private static void deleteEmpty(Path dir, Path root) throws IOException {
        for (Path at = dir; at != null && !at.equals(root) && at.startsWith(root); at = at.getParent()) {
            if (!Files.isDirectory(at)) continue;
            try (Stream<Path> inside = Files.list(at)) {
                if (inside.findAny().isPresent()) return;
            }
            Files.delete(at);
        }
    }

    /** Deletes {@code file} after telling the journal what it held, so a refused together puts it back. */
    static void deleteHeard(Path file) throws IOException {
        FileJournal.heard(file, Files.readString(file), false);
        Files.delete(file);
    }

    static List<Path> writeIfDiffers(Path project, Path file, String text) throws IOException {
        if (Files.isRegularFile(file) && Files.readString(file).equals(text)) return List.of();
        SourceWriter.Result written = SourceWriter.of(null)
                .write("", List.of(new SourceWriter.Change(file, text)), SourceWriter.Check.PARSE);
        if (!written.written()) throw new IOException(String.join("; ", written.failed()));
        return List.of(project.relativize(file));
    }

    static List<Path> javaFiles(Path dir) throws IOException {
        if (!Files.isDirectory(dir)) return List.of();
        try (Stream<Path> files = Files.list(dir)) {
            return files.filter(f -> Files.isRegularFile(f) && f.toString().endsWith(".java"))
                    .sorted(Comparator.comparing(Path::toString)).toList();
        }
    }
}
