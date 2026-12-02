// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.project;

import com.botmaker.core.config.HostBotApi;
import com.botmaker.core.services.MavenService;
import com.botmaker.java.edit.helpers.AstRewriteHelper;
import com.botmaker.java.grammar.ParamsFitter;
import com.botmaker.java.grammar.SourceParser;
import com.botmaker.java.parse.JavaLevel;
import org.eclipse.jdt.core.dom.AST;
import org.eclipse.jdt.core.dom.ASTVisitor;
import org.eclipse.jdt.core.dom.CompilationUnit;
import org.eclipse.jdt.core.dom.ImportDeclaration;
import org.eclipse.jdt.core.dom.PackageDeclaration;
import org.eclipse.jdt.core.dom.QualifiedName;
import org.eclipse.jdt.core.dom.rewrite.ASTRewrite;
import org.eclipse.jdt.core.dom.rewrite.ListRewrite;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * The open-time pass of the bot contract (2026-11-29, spec {@code 2026-11-29-bot-contract-design.md} §5.1, §5.2a): the
 * pom names {@code botmaker-bot-api}, a bot with a GitHub {@code origin} takes its coordinate, and each import of a type
 * that moved to bot-api names its new package. Nothing else of the bot changes, and a second open changes nothing.
 *
 * <p>The imports are rewritten in every {@code .java} of {@code src/} (the private {@code params/} with it) and of
 * {@code starting-params/}, through JDT: only the import's name, or a moved type's name written out in full, is
 * replaced, so every other byte stays the author's.
 */
public final class BotApiMigration {

    /** Each moved type, old binary-or-canonical name to new; a nested type or a static member follows its type. */
    static final Map<String, String> MOVED = Map.of(
            "com.botmaker.plugin.api.params.Param", "com.botmaker.bot.params.Param",
            "com.botmaker.plugin.api.params.Pools", "com.botmaker.bot.pools.Pools",
            "com.botmaker.plugin.api.params.Pool", "com.botmaker.bot.pools.Pool",
            "com.botmaker.plugin.api.params.Claims", "com.botmaker.bot.pools.Claims",
            "com.botmaker.sdk.api.params.Params", "com.botmaker.bot.params.Params",
            "com.botmaker.sdk.api.secrets.Secret", "com.botmaker.bot.secrets.Secret");

    /**
     * Each package an on-demand import ({@code .*}) may name, to what it needs instead: a package that is gone is
     * replaced by the first and the rest are added; one that stays (the SDK's {@code api.params}, which keeps
     * {@code Facts}) keeps its import and gains them all.
     */
    private static final Map<String, List<String>> ON_DEMAND = Map.of(
            "com.botmaker.plugin.api.params", List.of("com.botmaker.bot.params", "com.botmaker.bot.pools"),
            "com.botmaker.sdk.api.secrets", List.of("com.botmaker.bot.secrets"),
            "com.botmaker.sdk.api.params", List.of("com.botmaker.bot.params"));

    /** The on-demand imports whose package is still there after the move. */
    private static final Set<String> STAYS = Set.of("com.botmaker.sdk.api.params");

    /** What the pass did: one line per thing, and each rewritten file's new text. */
    public record Result(List<String> report, Map<Path, String> rewritten) {
        public Result {
            report = List.copyOf(report);
            rewritten = Map.copyOf(rewritten);
        }
    }

    private BotApiMigration() {}

    /** The whole pass over the project of {@code config}; best-effort per step, as every open-time pass. */
    public static Result run(ProjectConfig config) {
        Path project = config.projectPath();
        List<String> report = new ArrayList<>();
        Map<Path, String> rewritten = new LinkedHashMap<>();
        if (Files.isRegularFile(project.resolve("pom.xml"))) {
            try {
                if (MavenService.declareIfAbsent(project, botApi(project))) {
                    report.add("The build file names botmaker-bot-api, the library every bot uses.");
                } else {
                    refitPin(project).ifPresent(report::add);
                }
            } catch (IOException | RuntimeException e) {
                System.err.println("Could not declare botmaker-bot-api in this project's build file: " + e.getMessage());
            }
            try {
                Optional<BotIdentity> origin = BotIdentity.origin(project);
                if (origin.isPresent() && MavenService.setIdentity(project, origin.get())) {
                    report.add("The build file names this bot " + origin.get() + ", after its GitHub repository.");
                }
            } catch (IOException | RuntimeException e) {
                System.err.println("Could not give this project's build file its GitHub coordinate: " + e.getMessage());
            }
        }
        Map<Path, String> planned = new LinkedHashMap<>();
        for (Path root : List.of(project.resolve("src"), project.resolve(ParamsFitter.STARTING))) {
            for (Path file : javaFiles(root)) {
                try {
                    String source = Files.readString(file);
                    // A file that does not parse now is not this pass's to judge: it is left as it is.
                    if (SourceParser.firstSyntaxError(SourceParser.parse(JavaLevel.LATEST, source)) != null) continue;
                    String updated = rewriteImports(source);
                    if (!updated.equals(source)) planned.put(file, updated);
                } catch (IOException | RuntimeException e) {
                    System.err.println("Could not move the imports of " + file.getFileName() + ": " + e.getMessage());
                }
            }
        }
        // One batch: every file moves or none does, so a bot never half-names the library it compiles against.
        SourceWriter.Result written = SourceWriter.of(config).write("Before moving the imports to botmaker-bot-api",
                planned.entrySet().stream().map(e -> new SourceWriter.Change(e.getKey(), e.getValue())).toList(),
                SourceWriter.Check.PARSE);
        if (written.written()) rewritten.putAll(planned);
        else System.err.println("Could not move the imports to botmaker-bot-api: " + String.join("; ", written.failed()));
        if (!rewritten.isEmpty()) {
            report.add("Moved the imports of " + rewritten.size() + " file" + (rewritten.size() == 1 ? "" : "s")
                    + " to botmaker-bot-api, where @Param, Params, Pool, Pools, Claims and Secret now live.");
        }
        return new Result(report, rewritten);
    }

    /**
     * The bot-api pin moved where dev mode says (2026-12-02): in dev mode to the host's own build, as its plugins are, so
     * the bot compiles against what the editor offers; out of it, a {@code -SNAPSHOT} pin back to the release. A
     * released pin outside dev mode is the author's and stays. Says what moved, if anything.
     */
    static Optional<String> refitPin(Path project) throws IOException {
        String wanted = botApi(project).version();
        Optional<String> pinned = MavenService.readDependencyVersion(project, HostBotApi.GROUP_ID, HostBotApi.ARTIFACT_ID);
        if (pinned.isEmpty() || pinned.get().equals(wanted)) return Optional.empty();
        if (!StudioProjectSettings.devModeIn(project) && !pinned.get().endsWith("-SNAPSHOT")) return Optional.empty();
        MavenService.setDependencyVersions(project, Map.of(HostBotApi.GROUP_ID + ":" + HostBotApi.ARTIFACT_ID, wanted));
        return Optional.of("botmaker-bot-api moved from " + pinned.get() + " to " + wanted + ".");
    }

    /** The coordinate the project is given: dev mode's SNAPSHOT, else the released bot-api. */
    static UserLibrary botApi(Path project) {
        String version = StudioProjectSettings.devModeIn(project) ? HostBotApi.devVersion() : HostBotApi.version();
        return new UserLibrary(HostBotApi.GROUP_ID, HostBotApi.ARTIFACT_ID, version);
    }

    /** {@code source} with each moved import renamed; {@code source} itself when it imports nothing that moved. */
    static String rewriteImports(String source) {
        if (!source.contains("com.botmaker.plugin.api.params") && !source.contains("com.botmaker.sdk.api.params")
                && !source.contains("com.botmaker.sdk.api.secrets")) {
            return source;
        }
        CompilationUnit cu = SourceParser.parse(JavaLevel.LATEST, source);
        AST ast = cu.getAST();
        ASTRewrite rewrite = ASTRewrite.create(ast);
        ListRewrite imports = rewrite.getListRewrite(cu, CompilationUnit.IMPORTS_PROPERTY);
        Set<String> present = ((List<?>) cu.imports()).stream()
                .map(ImportDeclaration.class::cast)
                .map(BotApiMigration::spelled)
                .collect(Collectors.toCollection(HashSet::new));
        boolean changed = false;
        for (Object o : cu.imports()) {
            ImportDeclaration imp = (ImportDeclaration) o;
            String name = imp.getName().getFullyQualifiedName();
            if (imp.isOnDemand() && !imp.isStatic() && ON_DEMAND.containsKey(name)) {
                List<String> wanted = ON_DEMAND.get(name);
                boolean stays = STAYS.contains(name);
                for (int i = 0; i < wanted.size(); i++) {
                    String pkg = wanted.get(i);
                    if (present.contains(pkg + ".*")) {
                        // Already imported: an old package that is gone still has to go.
                        if (i == 0 && !stays) {
                            imports.remove(imp, null);
                            changed = true;
                        }
                        continue;
                    }
                    if (i == 0 && !stays) {
                        rewrite.set(imp, ImportDeclaration.NAME_PROPERTY, ast.newName(pkg), null);
                    } else {
                        ImportDeclaration added = ast.newImportDeclaration();
                        added.setName(ast.newName(pkg));
                        added.setOnDemand(true);
                        imports.insertAfter(added, imp, null);
                    }
                    present.add(pkg + ".*");
                    changed = true;
                }
                continue;
            }
            Optional<String> moved = moved(name);
            if (moved.isEmpty()) continue;
            String spelled = (imp.isStatic() ? "static " : "") + moved.get() + (imp.isOnDemand() ? ".*" : "");
            if (present.contains(spelled)) {
                imports.remove(imp, null);
            } else {
                rewrite.set(imp, ImportDeclaration.NAME_PROPERTY, ast.newName(moved.get()), null);
                present.add(spelled);
            }
            changed = true;
        }
        // A moved type written out in full in the code (an annotation, a cast, a constant), never in an import.
        boolean[] spelledOut = {false};
        cu.accept(new ASTVisitor() {
            @Override
            public boolean visit(ImportDeclaration node) {
                return false;
            }

            @Override
            public boolean visit(PackageDeclaration node) {
                return false;
            }

            @Override
            public boolean visit(QualifiedName node) {
                Optional<String> moved = moved(node.getFullyQualifiedName());
                if (moved.isEmpty()) return true;
                rewrite.replace(node, ast.newName(moved.get()), null);
                spelledOut[0] = true;
                return false;
            }
        });
        return changed || spelledOut[0] ? AstRewriteHelper.applyRewrite(rewrite, source) : source;
    }

    /** {@code name}'s new spelling, when it is a moved type or a member or nested type of one. */
    private static Optional<String> moved(String name) {
        for (Map.Entry<String, String> move : MOVED.entrySet()) {
            String old = move.getKey();
            if (name.equals(old)) return Optional.of(move.getValue());
            if (name.startsWith(old + ".")) return Optional.of(move.getValue() + name.substring(old.length()));
        }
        return Optional.empty();
    }

    /** An import as one string: {@code static} first, {@code .*} last. */
    private static String spelled(ImportDeclaration imp) {
        return (imp.isStatic() ? "static " : "") + imp.getName().getFullyQualifiedName() + (imp.isOnDemand() ? ".*" : "");
    }

    private static List<Path> javaFiles(Path root) {
        if (!Files.isDirectory(root)) return List.of();
        try (Stream<Path> walk = Files.walk(root)) {
            return walk.filter(p -> p.toString().endsWith(".java") && Files.isRegularFile(p)).sorted().toList();
        } catch (IOException e) {
            return List.of();
        }
    }
}
