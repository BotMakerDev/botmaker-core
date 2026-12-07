// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.migrate;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.FieldModel;
import java.lang.classfile.MethodModel;
import java.lang.classfile.attribute.InnerClassInfo;
import java.lang.classfile.attribute.InnerClassesAttribute;
import java.lang.reflect.AccessFlag;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Where a type the new jars no longer have by its old name went, when it only moved package (2026-12-07: bot-api took
 * {@code Param} and {@code Facts} from the contract and the SDK): the one top-level class of the new classpath with its
 * simple name, in another package, of the same kind and declaring every public member and nested type the old one
 * did. None, or two, says no move, and the type is left as any whole type is.
 */
final class MovedTypes {

    private MovedTypes() {}

    /** The qualified name {@code old}, read off {@code oldClasspath}, moved to on {@code classpath}. */
    static Optional<String> of(List<String> classpath, List<String> oldClasspath, String old) {
        int dot = old.lastIndexOf('.');
        if (dot < 0 || old.indexOf('$') >= 0) return Optional.empty();
        Optional<Shape> was = bytes(oldClasspath, entryOf(old)).flatMap(Shape::of);
        if (was.isEmpty()) return Optional.empty();
        String file = old.substring(dot + 1) + ".class";
        Set<String> found = new LinkedHashSet<>();
        for (String entry : classpath) {
            Path path = Path.of(entry);
            if (Files.isDirectory(path)) found.addAll(inFolder(path, file));
            else if (Files.isRegularFile(path)) found.addAll(inJar(path, file));
        }
        List<String> moves = found.stream().filter(name -> !name.equals(old))
                .filter(name -> bytes(classpath, entryOf(name)).flatMap(Shape::of).filter(was.get()::within).isPresent())
                .toList();
        return moves.size() == 1 ? Optional.of(moves.getFirst()) : Optional.empty();
    }

    /** What a move must keep: its kind, and the names of its public members and nested types. */
    private record Shape(Set<AccessFlag> kind, String parent, Set<String> methods, Set<String> fields,
                         Set<String> nested) {

        private static final Set<AccessFlag> KINDS = Set.of(AccessFlag.INTERFACE, AccessFlag.ANNOTATION,
                AccessFlag.ENUM, AccessFlag.ABSTRACT, AccessFlag.FINAL);

        /** The shape of a class file; none for one that does not parse, which is no type moved. */
        static Optional<Shape> of(byte[] bytes) {
            try {
                return Optional.of(read(ClassFile.of().parse(bytes)));
            } catch (IllegalArgumentException e) {
                return Optional.empty();
            }
        }

        private static Shape read(ClassModel model) {
            Set<AccessFlag> kind = new LinkedHashSet<>(model.flags().flags());
            kind.retainAll(KINDS);
            Set<String> methods = new LinkedHashSet<>();
            for (MethodModel method : model.methods()) {
                if (method.flags().has(AccessFlag.PUBLIC)) {
                    methods.add(method.methodName().stringValue() + simpleNames(method.methodType().stringValue()));
                }
            }
            Set<String> fields = new LinkedHashSet<>();
            for (FieldModel field : model.fields()) {
                if (field.flags().has(AccessFlag.PUBLIC)) {
                    fields.add(field.fieldName().stringValue() + simpleNames(field.fieldType().stringValue()));
                }
            }
            String self = model.thisClass().asInternalName();
            Set<String> nested = new LinkedHashSet<>();
            model.findAttribute(Attributes.innerClasses()).map(InnerClassesAttribute::classes)
                    .orElse(List.of()).stream()
                    .filter(inner -> inner.outerClass().map(o -> o.asInternalName().equals(self)).orElse(false))
                    .map(InnerClassInfo::innerName).flatMap(Optional::stream)
                    .forEach(name -> nested.add(name.stringValue()));
            // A record and a class of the same members differ by what they extend.
            String parent = model.superclass().map(s -> simpleNames("L" + s.asInternalName() + ";")).orElse("");
            return new Shape(kind, parent, methods, fields, nested);
        }

        /** Whether {@code other} is this type moved: the same kind, every name of this one still there. */
        boolean within(Shape other) {
            return kind.equals(other.kind) && parent.equals(other.parent) && other.methods.containsAll(methods) && other.fields.containsAll(fields)
                    && other.nested.containsAll(nested);
        }
    }

    /**
     * A descriptor with each class named by its simple name, {@code (La/b/C;I)V} as {@code (LC;I)V}: a member keeps
     * its shape when the types it names moved with it.
     */
    private static String simpleNames(String descriptor) {
        return descriptor.replaceAll("L(?:[^;/]+/)+", "L");
    }

    /** {@code a.b.C} as the entry {@code a/b/C.class}. */
    private static String entryOf(String qualified) {
        return qualified.replace('.', '/') + ".class";
    }

    /** The class file {@code entry} on {@code classpath}, the first that has it. */
    private static Optional<byte[]> bytes(List<String> classpath, String entry) {
        for (String each : classpath) {
            Path path = Path.of(each);
            try {
                if (Files.isDirectory(path)) {
                    Path file = path.resolve(entry);
                    if (Files.isRegularFile(file)) return Optional.of(Files.readAllBytes(file));
                } else if (Files.isRegularFile(path)) {
                    try (ZipFile zip = new ZipFile(path.toFile())) {
                        ZipEntry found = zip.getEntry(entry);
                        if (found != null) return Optional.of(zip.getInputStream(found).readAllBytes());
                    }
                }
            } catch (IOException | IllegalArgumentException e) {
                // An entry that cannot be read holds nothing; a later one still may.
            }
        }
        return Optional.empty();
    }

    private static Set<String> inJar(Path jar, String file) {
        Set<String> out = new LinkedHashSet<>();
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            zip.stream().map(ZipEntry::getName)
                    .filter(name -> name.endsWith("/" + file) && !name.startsWith("META-INF/"))
                    .forEach(name -> out.add(qualified(name)));
        } catch (IOException e) {
            // A jar that cannot be read is no place a type moved to.
        }
        return out;
    }

    private static Set<String> inFolder(Path folder, String file) {
        Set<String> out = new LinkedHashSet<>();
        try (Stream<Path> walk = Files.walk(folder)) {
            walk.filter(p -> p.getFileName().toString().equals(file))
                    .forEach(p -> out.add(qualified(folder.relativize(p).toString().replace('\\', '/'))));
        } catch (IOException | UncheckedIOException e) {
            // Likewise a folder that cannot be walked.
        }
        return out;
    }

    /** {@code a/b/C.class} as {@code a.b.C}. */
    private static String qualified(String entry) {
        return entry.substring(0, entry.length() - ".class".length()).replace('/', '.');
    }
}
