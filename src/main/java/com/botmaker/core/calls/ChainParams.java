// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.calls;

import com.botmaker.bot.calls.CalledBot;
import com.botmaker.core.calls.CalledBots.Linked;
import com.botmaker.core.calls.CalledBots.Source;
import com.botmaker.java.edit.helpers.AstRewriteHelper;
import com.botmaker.java.grammar.BotAnnotation;
import com.botmaker.java.grammar.ParamsFitter;
import com.botmaker.java.grammar.SourceParser;
import com.botmaker.java.parse.JavaLevel;
import com.botmaker.plugin.api.PluginState;
import org.eclipse.jdt.core.dom.ASTVisitor;
import org.eclipse.jdt.core.dom.Annotation;
import org.eclipse.jdt.core.dom.CompilationUnit;
import org.eclipse.jdt.core.dom.ImportDeclaration;
import org.eclipse.jdt.core.dom.MethodDeclaration;
import org.eclipse.jdt.core.dom.Name;
import org.eclipse.jdt.core.dom.NameQualifiedType;
import org.eclipse.jdt.core.dom.PackageDeclaration;
import org.eclipse.jdt.core.dom.SimpleType;
import org.eclipse.jdt.core.dom.SingleVariableDeclaration;
import org.eclipse.jdt.core.dom.Type;
import org.eclipse.jdt.core.dom.TypeDeclaration;
import org.eclipse.jdt.core.dom.rewrite.ASTRewrite;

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

    /** A parameter of {@code bot} ({@code Group.method}) the caller's copy lacks, and why. */
    public record CopyNote(CalledBot bot, String parameter, String why) {}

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
     * base package.
     */
    public static Fitted fit(JavaLevel level, Path project, Path paramsRoot, String basePackage, CalledBots.Chain chain)
            throws IOException {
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
                    copy(level, source, pkg, linked.bot(), mine).ifPresent(text -> wanted.put(name, text)));
            if (wanted.isEmpty() && mine.isEmpty()) {
                kept.remove(folder);
                continue;
            }
            notes.addAll(mine);
            Path target = startingRoot.resolve(folder);
            Files.createDirectories(target);
            for (Map.Entry<String, String> file : wanted.entrySet()) {
                changed.addAll(writeIfDiffers(project, target.resolve(file.getKey()), file.getValue()));
            }
            for (Path old : javaFiles(target)) {
                if (wanted.containsKey(old.getFileName().toString())) continue;
                Files.delete(old);
                changed.add(project.relativize(old));
            }
            changed.addAll(writeIfDiffers(project, target.resolve(MARK), markOf(linked.bot(), mine)));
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
     * {@code @Param} group or does not parse.
     */
    static Optional<String> copy(JavaLevel level, String source, String pkg, CalledBot bot, List<CopyNote> notes) {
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
        for (Object each : unit.imports()) {
            ImportDeclaration imp = (ImportDeclaration) each;
            if (crosses(imp.getName().getFullyQualifiedName())) imports.add(imp);
            else rewrite.remove(imp, null);
        }
        for (MethodDeclaration method : group.getMethods()) {
            if (namesOnlyCrossing(method, imports)) continue;
            rewrite.remove(method, null);
            if (ParamsFitter.isParameter(method)) {
                notes.add(new CopyNote(bot, group.getName().getIdentifier() + "." + method.getName().getIdentifier(),
                        CANNOT_SET));
            }
        }
        return Optional.of(AstRewriteHelper.applyRewrite(rewrite, source));
    }

    /** Whether a qualified name is of a type a caller may set: the JDK's or bot-api's. */
    private static boolean crosses(String qualified) {
        return qualified.startsWith("java.") || qualified.startsWith("com.botmaker.bot.");
    }

    /** Whether every type {@code method}'s signature and annotations name crosses, by {@code imports}. */
    private static boolean namesOnlyCrossing(MethodDeclaration method, List<ImportDeclaration> imports) {
        List<Name> names = new ArrayList<>();
        ASTVisitor collect = new ASTVisitor() {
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
        if (method.getReturnType2() != null) method.getReturnType2().accept(collect);
        for (Object each : method.parameters()) ((SingleVariableDeclaration) each).getType().accept(collect);
        for (Object each : method.modifiers()) {
            if (each instanceof Annotation annotation) names.add(annotation.getTypeName());
        }
        for (Object each : method.thrownExceptionTypes()) ((Type) each).accept(collect);
        return names.stream().allMatch(name -> resolvesCrossing(name.getFullyQualifiedName(), imports));
    }

    /** Whether the type {@code written} in a source of {@code imports} is the JDK's or bot-api's. */
    private static boolean resolvesCrossing(String written, List<ImportDeclaration> imports) {
        String first = written.contains(".") ? written.substring(0, written.indexOf('.')) : written;
        if (Character.isLowerCase(first.charAt(0))) return crosses(written);
        for (ImportDeclaration imp : imports) {
            String name = imp.getName().getFullyQualifiedName();
            if (!imp.isOnDemand() && !imp.isStatic() && name.endsWith("." + first)) return true;
        }
        for (ImportDeclaration imp : imports) {
            if (imp.isOnDemand() && !imp.isStatic() && loads(imp.getName().getFullyQualifiedName() + "." + first)) {
                return true;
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

    private static String markOf(CalledBot bot, List<CopyNote> notes) {
        StringBuilder out = new StringBuilder(bot.coordinate()).append('\n');
        for (CopyNote note : notes) out.append(note.parameter()).append('\t').append(note.why()).append('\n');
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
            if (tab > 0) out.add(new CopyNote(bot, line.substring(0, tab), line.substring(tab + 1)));
        }
        return out;
    }

    /** The folders of {@code startingRoot}, {@code <group>/<artifact>}, that hold a {@link #MARK}. */
    private static List<Path> markedFolders(Path startingRoot) throws IOException {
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
            Files.delete(file);
            removed.add(project.relativize(file));
        }
        Path starting = project.resolve(ParamsFitter.STARTING).resolve(folder);
        try (Stream<Path> walk = Files.walk(starting)) {
            for (Path file : walk.filter(Files::isRegularFile).toList()) {
                Files.delete(file);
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

    private static List<Path> writeIfDiffers(Path project, Path file, String text) throws IOException {
        if (Files.isRegularFile(file) && Files.readString(file).equals(text)) return List.of();
        Files.createDirectories(file.getParent());
        Files.writeString(file, text);
        return List.of(project.relativize(file));
    }

    private static List<Path> javaFiles(Path dir) throws IOException {
        if (!Files.isDirectory(dir)) return List.of();
        try (Stream<Path> files = Files.list(dir)) {
            return files.filter(f -> Files.isRegularFile(f) && f.toString().endsWith(".java"))
                    .sorted(Comparator.comparing(Path::toString)).toList();
        }
    }
}
