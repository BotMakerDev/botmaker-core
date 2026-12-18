// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.plugin;

import com.botmaker.core.project.vcs.VersionOrigin;
import com.botmaker.java.edit.helpers.AstRewriteHelper;
import com.botmaker.java.parse.BotParser;
import com.botmaker.plugin.host.PluginCoordinate;
import org.eclipse.jdt.core.dom.AST;
import org.eclipse.jdt.core.dom.CompilationUnit;
import org.eclipse.jdt.core.dom.PackageDeclaration;
import org.eclipse.jdt.core.dom.rewrite.ASTRewrite;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * This PC's values of a plugin published under a new coordinate (2026-12-19, spec
 * {@code 2026-12-19-library-to-plugin-design.md} decision 6): the first bind of the new coordinate whose folder is
 * absent starts it as a copy of the newest-listed former folder that is a project, its holder classes moved into the
 * new coordinate's package and its pom naming the new coordinate, one commit. A copy, not a move: a bot of this PC
 * that still names the former coordinate keeps reading its own folder until its upgrade.
 */
final class HostFolderRename {

    /** What a copy records as the version that wrote it: older than any, so {@link HostValues} repairs it once. */
    static final String BEFORE_ANY_RELEASE = "0.0.0";

    private HostFolderRename() {}

    /**
     * Starts {@code now}'s folder under {@code root} from the first of {@code formerly} that has one, when {@code now}
     * has none. Empty when it did, or when there was nothing to do; else why not, nothing then made.
     */
    static Optional<String> adopt(Path root, PluginCoordinate now, List<PluginCoordinate> formerly) {
        Path target = HostValues.folder(root, now);
        if (formerly.isEmpty() || Files.exists(target)) return Optional.empty();
        for (PluginCoordinate former : formerly) {
            Path source = HostValues.folder(root, former);
            if (!new HostProject(source, former).isProject()) continue;
            // Made beside the target and moved in whole, so a failure never leaves a half folder a bind would read.
            Path making = target.resolveSibling(target.getFileName() + ".adopting");
            try {
                deleteTree(making);
                copy(source, making);
                HostProject from = new HostProject(making, former);
                HostProject to = new HostProject(making, now);
                moveClasses(from.sources(), to.sources(), to.sourceRoot(), HostValues.packageOf(now));
                // The former's version is not the new coordinate's: recorded as older than any release, the first
                // bind repairs the classes for the new plugin and records its own version.
                to.record(BEFORE_ANY_RELEASE);
                Files.move(making, target, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException | UncheckedIOException | AstRewriteHelper.RewriteFailed e) {
                deleteTree(making);
                return Optional.of("Could not start this PC's values of " + now + " from those of " + former + ": "
                        + e.getMessage());
            }
            return new HostProject(target, now).commit(VersionOrigin.SAVE, "Copied from this PC's values of "
                    + former + ", the plugin's former coordinate");
        }
        return Optional.empty();
    }

    /** {@code source}'s whole tree, its git history too, into {@code target}, but its lock. */
    private static void copy(Path source, Path target) throws IOException {
        try (Stream<Path> walk = Files.walk(source)) {
            for (Path each : walk.toList()) {
                Path to = target.resolve(source.relativize(each).toString());
                // The former folder's lock is its own writers'.
                if (each.getFileName().toString().equals(HostValues.LOCK_FILE) && each.getParent().equals(source)) {
                    continue;
                }
                if (Files.isDirectory(each)) {
                    Files.createDirectories(to);
                } else {
                    Files.copy(each, to);
                }
            }
        }
    }

    /**
     * Each holder class in {@code from} moved to {@code to}, its package declaration {@code pkg}; the folders it left
     * empty below {@code sourceRoot} gone.
     */
    private static void moveClasses(Path from, Path to, Path sourceRoot, String pkg) throws IOException {
        if (!Files.isDirectory(from) || from.equals(to)) return;
        Files.createDirectories(to);
        try (Stream<Path> files = Files.list(from)) {
            for (Path file : files.filter(each -> each.toString().endsWith(".java")).toList()) {
                Files.writeString(to.resolve(file.getFileName()), repackaged(Files.readString(file), pkg));
                Files.delete(file);
            }
        }
        for (Path dir = from; !dir.equals(sourceRoot) && dir.startsWith(sourceRoot) && isEmptyDir(dir);
             dir = dir.getParent()) {
            Files.delete(dir);
        }
    }

    /** {@code source} with its package declaration naming {@code pkg}; a class with none is left as written. */
    static String repackaged(String source, String pkg) {
        CompilationUnit unit = BotParser.syntax(source);
        PackageDeclaration declaration = unit.getPackage();
        if (declaration == null || declaration.getName().getFullyQualifiedName().equals(pkg)) return source;
        AST ast = unit.getAST();
        ASTRewrite rewrite = ASTRewrite.create(ast);
        rewrite.replace(declaration.getName(), ast.newName(pkg), null);
        return AstRewriteHelper.applyRewrite(rewrite, source);
    }

    private static boolean isEmptyDir(Path dir) throws IOException {
        if (!Files.isDirectory(dir)) return false;
        try (Stream<Path> inside = Files.list(dir)) {
            return inside.findAny().isEmpty();
        }
    }

    private static void deleteTree(Path dir) {
        if (!Files.exists(dir)) return;
        try (Stream<Path> walk = Files.walk(dir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(each -> {
                try {
                    Files.delete(each);
                } catch (IOException ignored) {
                    // a half copy beside the target, which no bind reads and the next adopt deletes first
                }
            });
        } catch (IOException ignored) {
            // nothing more to delete
        }
    }
}
