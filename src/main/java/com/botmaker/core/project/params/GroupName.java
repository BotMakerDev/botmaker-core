// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.project.params;

import org.eclipse.jdt.core.dom.CompilationUnit;
import org.eclipse.jdt.core.dom.Name;
import org.eclipse.jdt.core.dom.QualifiedName;
import org.eclipse.jdt.core.dom.SimpleName;
import org.eclipse.jdt.core.dom.TypeDeclaration;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * A parameter group's class, top level in its file: its package's segments and its simple name, read off a tree or a
 * folder, never split out of a dotted string. {@link #canonical} is its name in Java text, for javac and for words.
 *
 * @param packagePath its package's segments, outermost first; empty in the default package
 * @param simpleName  the class's simple name
 */
public record GroupName(List<String> packagePath, String simpleName) implements Comparable<GroupName> {

    private static final Comparator<GroupName> ORDER = Comparator.comparing(GroupName::canonical);

    public GroupName {
        packagePath = List.copyOf(packagePath);
        Objects.requireNonNull(simpleName, "simpleName");
        if (simpleName.isBlank()) throw new IllegalArgumentException("A group has a name");
    }

    /** The name of {@code type}, a top-level class of its unit. */
    public static GroupName of(TypeDeclaration type) {
        List<String> path = new ArrayList<>();
        if (type.getRoot() instanceof CompilationUnit unit && unit.getPackage() != null) {
            path = segments(unit.getPackage().getName());
        }
        return new GroupName(path, type.getName().getIdentifier());
    }

    /** The class {@code simpleName} of the file in {@code relativeFolder}, a folder below a source root. */
    public static GroupName inFolder(Path relativeFolder, String simpleName) {
        List<String> path = new ArrayList<>();
        if (relativeFolder != null) {
            for (Path part : relativeFolder) path.add(part.toString());
        }
        return new GroupName(path, simpleName);
    }

    /**
     * The group a class file names, by its binary name ({@code com.farm.params.bot.Login}): the one edge where a group
     * comes as text, a method reference read off bytecode or a class a run's reflection gives. Empty for a nested class
     * ({@code $}), which is no group.
     */
    public static Optional<GroupName> ofBinaryName(String binary) {
        if (binary == null || binary.isBlank() || binary.indexOf('$') >= 0) return Optional.empty();
        List<String> parts = new ArrayList<>(List.of(binary.split("\\.", -1)));
        if (parts.stream().anyMatch(String::isEmpty)) return Optional.empty();
        String simple = parts.removeLast();
        return Optional.of(new GroupName(parts, simple));
    }

    /** {@code name}'s segments, outermost first. */
    static List<String> segments(Name name) {
        List<String> out = new ArrayList<>();
        Name at = name;
        while (at instanceof QualifiedName qualified) {
            out.add(qualified.getName().getIdentifier());
            at = qualified.getQualifier();
        }
        if (at instanceof SimpleName simple) out.add(simple.getIdentifier());
        Collections.reverse(out);
        return out;
    }

    /** {@code com.farm.params.bot.Login}: the name Java text gives it. */
    public String canonical() {
        return packagePath.isEmpty() ? simpleName : String.join(".", packagePath) + "." + simpleName;
    }

    /** Its package's name in Java text, {@code com.farm.params.bot}; empty in the default package. */
    public String packageName() {
        return String.join(".", packagePath);
    }

    /** The folder of its package under {@code root}. */
    public Path folder(Path root) {
        Path out = root;
        for (String part : packagePath) out = out.resolve(part);
        return out;
    }

    /** Its file under {@code root}: {@code <package folders>/<Simple>.java}. */
    public Path file(Path root) {
        return folder(root).resolve(simpleName + ".java");
    }

    @Override
    public int compareTo(GroupName other) {
        return ORDER.compare(this, other);
    }

    @Override
    public String toString() {
        return canonical();
    }
}
