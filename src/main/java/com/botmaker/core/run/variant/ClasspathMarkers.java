// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
package com.botmaker.core.run.variant;

import com.botmaker.bot.Coordinate;
import com.botmaker.plugin.api.managed.ManagedMarker;

import java.io.IOException;
import java.io.InputStream;
import java.lang.classfile.Annotation;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.MethodModel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * The plugins' markers a compiled bot uses, each with the plugin that ships it, read from the bot's own class path as
 * a run's {@code ParamKey.of} reads it: the jar holding the marker, its {@code META-INF/maven/<g>/<a>/pom.xml} that
 * declares {@code <botmaker.plugin>}, else its only pom. A bot that is not open knows its plugins' marks by this, so a
 * bot that never kept a value on this PC (no {@code owners.properties}) still has its plugins' parameters: a caller's
 * pool row reaches them.
 */
public final class ClasspathMarkers {

    private static final String MANAGED_MARKER = ManagedMarker.class.descriptorString();

    private ClasspathMarkers() {}

    /**
     * Canonical marker name to its plugin's coordinate, for each annotation on a method of {@code base}'s classes that
     * a plugin jar of its class path holds and that is meta-annotated {@code @ManagedMarker}. A class or jar that cannot
     * be read is skipped: its parameters are then known only by the values' own owners.
     */
    public static Map<String, Coordinate> of(Variants.Base base) {
        // Each class path element is opened once, for every annotation not found yet; the first that holds one wins.
        Set<String> left = annotationsOnMethods(base.classes());
        left.removeIf(ClasspathMarkers::isJdk);
        Map<String, Coordinate> out = new LinkedHashMap<>();
        for (String element : base.classpath()) {
            if (left.isEmpty()) break;
            Path where;
            try {
                where = Path.of(element);
            } catch (InvalidPathException unreadable) {
                continue;
            }
            if (where.equals(base.classes())) continue;
            look(where, left, out);
        }
        return out;
    }

    /** An annotation of the JDK's own, which no plugin ships. */
    private static boolean isJdk(String descriptor) {
        return descriptor.startsWith("Ljava/") || descriptor.startsWith("Ljavax/") || descriptor.startsWith("Ljdk/");
    }

    /** The descriptors of every runtime annotation on a method of the classes under {@code classes}. */
    private static Set<String> annotationsOnMethods(Path classes) {
        Set<String> out = new LinkedHashSet<>();
        if (!Files.isDirectory(classes)) return out;
        try (Stream<Path> files = Files.walk(classes)) {
            for (Path file : files.filter(path -> path.toString().endsWith(".class")).toList()) {
                try {
                    ClassModel model = ClassFile.of().parse(Files.readAllBytes(file));
                    for (MethodModel method : model.methods()) {
                        method.findAttribute(Attributes.runtimeVisibleAnnotations()).ifPresent(annotations -> {
                            for (Annotation annotation : annotations.annotations()) {
                                out.add(annotation.className().stringValue());
                            }
                        });
                    }
                } catch (IOException | RuntimeException unreadable) {
                    // A stale or truncated class: its annotations are skipped.
                }
            }
        } catch (IOException | RuntimeException unreadable) {
            return out;
        }
        return out;
    }

    /**
     * Each annotation of {@code left} that {@code where} holds, taken out of {@code left}, and put in {@code out} under its
     * canonical name with its plugin when it is a marker. An element that cannot be read holds none.
     */
    private static void look(Path where, Set<String> left, Map<String, Coordinate> out) {
        try {
            if (Files.isDirectory(where)) {
                List<Pom> poms = null;
                for (String descriptor : List.copyOf(left)) {
                    Path file = where.resolve(entry(descriptor));
                    if (!Files.isRegularFile(file)) continue;
                    left.remove(descriptor);
                    if (!isMarker(Files.readAllBytes(file))) continue;
                    if (poms == null) poms = folderPoms(where);
                    put(descriptor, poms, out);
                }
                return;
            }
            if (!Files.isRegularFile(where) || !where.toString().endsWith(".jar")) return;
            try (ZipFile zip = new ZipFile(where.toFile())) {
                List<Pom> poms = null;
                for (String descriptor : List.copyOf(left)) {
                    ZipEntry found = zip.getEntry(entry(descriptor));
                    if (found == null) continue;
                    left.remove(descriptor);
                    byte[] bytes;
                    try (InputStream in = zip.getInputStream(found)) {
                        bytes = in.readAllBytes();
                    }
                    if (!isMarker(bytes)) continue;
                    if (poms == null) poms = jarPoms(zip);
                    put(descriptor, poms, out);
                }
            }
        } catch (IOException | RuntimeException unreadable) {
            // Unreadable: what it holds stays unknown.
        }
    }

    private static String entry(String descriptor) {
        return descriptor.substring(1, descriptor.length() - 1) + ".class";
    }

    private static void put(String descriptor, List<Pom> poms, Map<String, Coordinate> out) {
        owner(poms).ifPresent(plugin -> out.put(
                descriptor.substring(1, descriptor.length() - 1).replace('/', '.').replace('$', '.'), plugin));
    }

    private static boolean isMarker(byte[] annotationClass) {
        ClassModel model = ClassFile.of().parse(annotationClass);
        return model.findAttribute(Attributes.runtimeVisibleAnnotations())
                .map(annotations -> annotations.annotations().stream()
                        .anyMatch(meta -> meta.className().stringValue().equals(MANAGED_MARKER)))
                .orElse(false);
    }

    /** The plugin a jar's poms name: the one declaring {@code <botmaker.plugin>}, else the only one. */
    private static Optional<Coordinate> owner(List<Pom> poms) {
        Optional<Pom> declaring = poms.stream().filter(Pom::declaresPlugin).findFirst();
        if (declaring.isPresent()) return Optional.of(declaring.get().coordinate());
        return poms.size() == 1 ? Optional.of(poms.getFirst().coordinate()) : Optional.empty();
    }

    /** One {@code META-INF/maven/<g>/<a>/pom.xml}. */
    private record Pom(String group, String artifact, String text) {

        static Optional<Pom> at(String path, String text) {
            String[] parts = path.split("/");
            if (parts.length != 5 || !parts[0].equals("META-INF") || !parts[1].equals("maven")
                    || !parts[4].equals("pom.xml")) {
                return Optional.empty();
            }
            return Optional.of(new Pom(parts[2], parts[3], text));
        }

        Coordinate coordinate() {
            return Coordinate.of(group, artifact);
        }

        boolean declaresPlugin() {
            return text.contains("<botmaker.plugin>");
        }
    }

    private static List<Pom> jarPoms(ZipFile zip) throws IOException {
        List<Pom> out = new ArrayList<>();
        for (ZipEntry entry : zip.stream().toList()) {
            if (!entry.getName().startsWith("META-INF/maven/") || !entry.getName().endsWith("/pom.xml")) continue;
            try (InputStream in = zip.getInputStream(entry)) {
                Pom.at(entry.getName(), new String(in.readAllBytes(), StandardCharsets.UTF_8)).ifPresent(out::add);
            }
        }
        return out;
    }

    private static List<Pom> folderPoms(Path folder) throws IOException {
        Path maven = folder.resolve("META-INF/maven");
        if (!Files.isDirectory(maven)) return List.of();
        List<Pom> out = new ArrayList<>();
        try (Stream<Path> files = Files.walk(maven, 3)) {
            for (Path pom : files.filter(path -> path.getFileName().toString().equals("pom.xml")).toList()) {
                String relative = folder.relativize(pom).toString().replace('\\', '/');
                Pom.at(relative, Files.readString(pom)).ifPresent(out::add);
            }
        }
        return out;
    }
}
