// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.project;

import com.botmaker.bot.params.Facts;
import com.botmaker.java.grammar.SourceParser;
import com.botmaker.java.parse.JavaLevel;
import org.eclipse.jdt.core.dom.AbstractTypeDeclaration;
import org.eclipse.jdt.core.dom.Annotation;
import org.eclipse.jdt.core.dom.CompilationUnit;
import org.eclipse.jdt.core.dom.IAnnotationBinding;
import org.eclipse.jdt.core.dom.ITypeBinding;
import org.eclipse.jdt.core.dom.ImportDeclaration;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Whether a class of the bot is a group only a run writes: it carries bot-api's {@link Facts} (2026-12-05; a plugin's
 * annotation meta-annotated {@code @Param.WrittenByRun} until then). Such a class is locked on the canvas whole, and so
 * is the file that declares it.
 *
 * <p>A binding first: a unit parsed against the classpath says what the annotation is. Without one, the annotation's
 * name is resolved through the unit's imports and its package (never a suffix match).
 */
public final class RunWritten {

    /** What the canvas says of a locked group. */
    public static final String REASON = "Facts are written by the run. The Parameters window shows them.";

    /** The status-line badge of a file that declares one. */
    public static final String BADGE = "Facts - Read Only";

    private static final String FACTS = Facts.class.getName();

    // A file's verdict until it changes on disk.
    private record Seen(long modified, long size, boolean marked) {}

    private static final Map<Path, Seen> FILES = new ConcurrentHashMap<>();

    private RunWritten() {}

    /** Whether {@code type} carries {@link Facts}. */
    public static boolean marks(AbstractTypeDeclaration type) {
        if (type == null) return false;
        for (Object modifier : type.modifiers()) {
            if (modifier instanceof Annotation annotation && marks(annotation)) return true;
        }
        return false;
    }

    /**
     * Whether the Java file at {@code file} declares, at its top level, a group only a run writes: parsed without
     * bindings, then kept until the file changes. A file that cannot be read is not one.
     */
    public static boolean declaredIn(Path file) {
        if (file == null || !file.toString().endsWith(".java")) return false;
        Path key = file.toAbsolutePath().normalize();
        long modified;
        long size;
        try {
            modified = Files.getLastModifiedTime(key).toMillis();
            size = Files.size(key);
        } catch (IOException e) {
            return false;
        }
        Seen seen = FILES.get(key);
        if (seen != null && seen.modified() == modified && seen.size() == size) return seen.marked();
        boolean marked = false;
        try {
            CompilationUnit unit = SourceParser.parse(JavaLevel.LATEST, Files.readString(key));
            if (unit != null) {
                for (Object type : unit.types()) {
                    if (marks((AbstractTypeDeclaration) type)) marked = true;
                }
            }
        } catch (IOException | UncheckedIOException e) {
            marked = false;
        }
        FILES.put(key, new Seen(modified, size, marked));
        return marked;
    }

    private static boolean marks(Annotation annotation) {
        IAnnotationBinding binding = annotation.resolveAnnotationBinding();
        ITypeBinding type = binding == null ? null : binding.getAnnotationType();
        if (type != null && !type.isRecovered()) return FACTS.equals(type.getBinaryName());
        return candidates(annotation).contains(FACTS);
    }

    /**
     * The source names {@code annotation}'s written name may stand for in its unit: a single-type import of its first
     * segment alone, as Java lets it shadow the rest; else the name as written when qualified, each on-demand import
     * and the unit's package.
     */
    static List<String> candidates(Annotation annotation) {
        String written = annotation.getTypeName().getFullyQualifiedName();
        int dot = written.indexOf('.');
        String first = dot < 0 ? written : written.substring(0, dot);
        String rest = dot < 0 ? "" : written.substring(dot);
        List<String> out = new ArrayList<>();
        if (!(annotation.getRoot() instanceof CompilationUnit unit)) {
            if (dot >= 0) out.add(written);
            return out;
        }
        for (Object each : unit.imports()) {
            ImportDeclaration declaration = (ImportDeclaration) each;
            if (declaration.isStatic() || declaration.isOnDemand()) continue;
            String name = declaration.getName().getFullyQualifiedName();
            if (name.endsWith("." + first)) return List.of(name + rest);
        }
        if (dot >= 0) out.add(written);
        for (Object each : unit.imports()) {
            ImportDeclaration declaration = (ImportDeclaration) each;
            if (declaration.isStatic() || !declaration.isOnDemand()) continue;
            out.add(declaration.getName().getFullyQualifiedName() + "." + written);
        }
        if (unit.getPackage() != null) out.add(unit.getPackage().getName().getFullyQualifiedName() + "." + written);
        return out;
    }
}
