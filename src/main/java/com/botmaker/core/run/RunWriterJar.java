// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run;

import com.botmaker.bot.params.ValueSpeller;
import com.botmaker.plugin.host.RunSpeller;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.JarURLConnection;
import java.net.URISyntaxException;
import java.net.URL;
import java.net.URLConnection;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;
import java.util.stream.Stream;

/**
 * The value speller of a run whose bot brings none (2026-12-03): bot-api's {@link ValueSpeller} as plugin-host
 * implements it, with the value grammar, JDT and the contract, in one jar written from the host's own classpath.
 *
 * <p>It goes <b>last</b> on a run's classpath, so a bot's own versions of anything in it win, and only on a classpath
 * with no speller: an SDK bot already has one. Nothing is compiled against it.
 */
public final class RunWriterJar {

    private static final String SERVICE = "META-INF/services/" + ValueSpeller.class.getName();

    /** What the writer is made of; a package tree, resources included (JDT reads its parser tables). */
    private static final List<String> TREES = List.of(
            "com/botmaker/bot/", "com/botmaker/plugin/api/", "com/botmaker/plugin/host/", "com/botmaker/java/",
            "org/apache/maven/model/", "org/codehaus/plexus/util/",
            "org/eclipse/jdt/", "org/eclipse/core/", "org/eclipse/text/", "org/eclipse/jface/",
            "org/eclipse/equinox/", "org/eclipse/osgi/", "org/osgi/");

    private static Path written;

    private RunWriterJar() {}

    /** {@code classpath}, and this jar after it when no entry brings a writer. */
    public static List<String> after(List<String> classpath) {
        if (classpath.stream().anyMatch(RunWriterJar::brings)) return classpath;
        try {
            List<String> out = new ArrayList<>(classpath);
            out.add(jar().toString());
            return out;
        } catch (IOException | RuntimeException unwritable) {
            System.err.println("This run can write no value: " + unwritable.getMessage());
            return classpath;
        }
    }

    /** {@link #after(List)} for a classpath already joined by the path separator. */
    public static String after(String classpath) {
        return String.join(File.pathSeparator, after(List.of(classpath.split(File.pathSeparator))));
    }

    private static boolean brings(String entry) {
        Path path = Path.of(entry);
        if (Files.isDirectory(path)) return Files.isRegularFile(path.resolve(SERVICE));
        if (!entry.endsWith(".jar") || !Files.isRegularFile(path)) return false;
        try (JarFile jar = new JarFile(path.toFile())) {
            return jar.getEntry(SERVICE) != null;
        } catch (IOException unreadable) {
            return false;
        }
    }

    /** The jar, written once per host process into a temporary directory. */
    static synchronized Path jar() throws IOException {
        if (written != null && Files.isRegularFile(written)) return written;
        Path dir = Files.createTempDirectory("botmaker-run-writer");
        dir.toFile().deleteOnExit();
        Path jar = dir.resolve("botmaker-run-writer.jar");
        jar.toFile().deleteOnExit();
        Set<String> entries = new HashSet<>();
        try (OutputStream file = Files.newOutputStream(jar); JarOutputStream out = new JarOutputStream(file)) {
            for (String tree : TREES) {
                copy(out, tree, entries);
                if (entries.stream().noneMatch(name -> name.startsWith(tree))) {
                    throw new IOException("the host is missing " + tree);
                }
            }
            out.putNextEntry(new JarEntry(SERVICE));
            out.write((RunSpeller.class.getName() + "\n").getBytes());
            out.closeEntry();
        }
        written = jar;
        return jar;
    }

    /** Every file under {@code tree} wherever the host's classpath has one: jars, class folders or a shaded jar. */
    private static void copy(JarOutputStream out, String tree, Set<String> entries) throws IOException {
        for (URL root : Collections.list(RunWriterJar.class.getClassLoader().getResources(tree))) {
            URLConnection connection = root.openConnection();
            if (connection instanceof JarURLConnection inJar) {
                inJar.setUseCaches(false);
                try (JarFile jar = inJar.getJarFile()) {
                    for (JarEntry entry : Collections.list(jar.entries())) {
                        String name = entry.getName();
                        if (entry.isDirectory() || !name.startsWith(tree) || !entries.add(name)) continue;
                        try (InputStream in = jar.getInputStream(entry)) {
                            put(out, name, in);
                        }
                    }
                }
            } else if ("file".equals(root.getProtocol())) {
                Path folder;
                try {
                    folder = Path.of(root.toURI());
                } catch (URISyntaxException unreadable) {
                    throw new IOException("cannot read " + root, unreadable);
                }
                try (Stream<Path> files = Files.walk(folder)) {
                    for (Path found : files.filter(Files::isRegularFile).toList()) {
                        String name = tree + folder.relativize(found).toString().replace('\\', '/');
                        if (!entries.add(name)) continue;
                        try (InputStream in = Files.newInputStream(found)) {
                            put(out, name, in);
                        }
                    }
                }
            }
        }
    }

    private static void put(JarOutputStream out, String name, InputStream in) throws IOException {
        out.putNextEntry(new JarEntry(name));
        in.transferTo(out);
        out.closeEntry();
    }
}
