// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run.agent;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Properties;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * What the trace agent rewrites, read from the file Studio names on the agent's command line: where the bot's own
 * classes are, which plugin classes a call into is traced, and which classes and methods the user hid.
 *
 * <p>A file rather than the agent argument itself: a project's offered classes run to dozens of names, and a
 * command line is shown in process lists and has a length limit. The format is a {@link Properties} file
 * ({@code classes}, {@code traced}, {@code hidden}, {@code untraced}, {@code readsScreen}), so a path with any
 * character in it is escaped for us.
 *
 * <p>A method is named by its {@link #key}: its declaring class's binary name, {@code #}, its name and its JVM
 * descriptor, the way the plugins' palettes name it ({@code MemberId}) and a call site can find it.
 *
 * @param botClasses  the bot's class directories (or jars); only classes loaded from one of them are rewritten
 * @param traced      binary names of the plugin classes a call into is traced
 * @param hidden      keys the Trace tab hides: a class's binary name, or {@code class#method}
 * @param untraced    the methods a palette leaves out of the trace (the SDK's {@code Bot.run}, which holds the whole
 *                    run), by {@link #key}
 * @param readsScreen the methods whose result was read off the screen, marked so a report hides it, by {@link #key}
 */
public record TracePlan(Set<Path> botClasses, Set<String> traced, Set<String> hidden, Set<String> untraced,
                        Set<String> readsScreen) {

    private static final String CLASSES = "classes";
    private static final String TRACED = "traced";
    private static final String HIDDEN = "hidden";
    private static final String UNTRACED = "untraced";
    private static final String READS_SCREEN = "readsScreen";
    private static final String SEPARATOR = ",";

    public TracePlan {
        botClasses = botClasses.stream().map(p -> p.toAbsolutePath().normalize())
                .collect(Collectors.toUnmodifiableSet());
        traced = Set.copyOf(traced);
        hidden = Set.copyOf(hidden);
        untraced = Set.copyOf(untraced);
        readsScreen = Set.copyOf(readsScreen);
    }

    /** A plan that marks no method. */
    public TracePlan(Set<Path> botClasses, Set<String> traced, Set<String> hidden) {
        this(botClasses, traced, hidden, Set.of(), Set.of());
    }

    /** How this plan names {@code method}: {@code declaringClass#name} and its JVM descriptor. */
    public static String key(Class<?> declaringClass, String name, String descriptor) {
        return declaringClass.getName() + "#" + name + descriptor;
    }

    /** Whether a call to {@code method} of {@code className} is traced: the class is, and neither it nor the method is hidden. */
    public boolean traces(String className, String method) {
        return traced.contains(className) && !hidden.contains(className)
                && !hidden.contains(className + "#" + method);
    }

    /**
     * Where a run exploring on its own compiles the bot again, beside its class folder ({@code target/classes}):
     * the SDK's {@code Generation.FOLDER}, one {@code gen-<n>} folder a reload.
     */
    static final String GENERATIONS = "botmaker-explore";

    /** Whether a class from {@code location} is the bot's own, or a reload's of it, so its calls are rewritten. */
    public boolean isBotClass(URL location) {
        if (location == null) return false;
        try {
            Path from = Path.of(location.toURI()).toAbsolutePath().normalize();
            return botClasses.contains(from) || from.getParent() != null && botClasses.stream()
                    .anyMatch(folder -> folder.getParent() != null
                            && from.getParent().equals(folder.getParent().resolve(GENERATIONS)));
        } catch (URISyntaxException | IllegalArgumentException | java.nio.file.FileSystemNotFoundException e) {
            return false;
        }
    }

    public void write(Path file) throws IOException {
        Properties properties = new Properties();
        into(properties);
        store(properties, file);
    }

    public static TracePlan read(Path file) throws IOException {
        return from(load(file));
    }

    /** Puts this plan's keys in {@code properties}, beside the run plan's own ({@link RunPlan}). */
    void into(Properties properties) {
        properties.setProperty(CLASSES, botClasses.stream().map(Path::toString)
                .collect(Collectors.joining(java.io.File.pathSeparator)));
        properties.setProperty(TRACED, String.join(SEPARATOR, traced));
        properties.setProperty(HIDDEN, String.join(SEPARATOR, hidden));
        properties.setProperty(UNTRACED, String.join(SEPARATOR, untraced));
        properties.setProperty(READS_SCREEN, String.join(SEPARATOR, readsScreen));
    }

    static void store(Properties properties, Path file) throws IOException {
        try (Writer out = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
            properties.store(out, "BotMaker run agent: this run's plan");
        }
    }

    static Properties load(Path file) throws IOException {
        Properties properties = new Properties();
        try (Reader in = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            properties.load(in);
        }
        return properties;
    }

    /** The plan {@code properties} hold; a key left out is empty. */
    static TracePlan from(Properties properties) {
        Set<Path> classes = new LinkedHashSet<>();
        for (String path : split(properties.getProperty(CLASSES, ""), java.io.File.pathSeparator)) {
            classes.add(Path.of(path));
        }
        return new TracePlan(classes, split(properties.getProperty(TRACED, ""), SEPARATOR),
                split(properties.getProperty(HIDDEN, ""), SEPARATOR),
                split(properties.getProperty(UNTRACED, ""), SEPARATOR),
                split(properties.getProperty(READS_SCREEN, ""), SEPARATOR));
    }

    private static Set<String> split(String joined, String separator) {
        return Arrays.stream(joined.split(java.util.regex.Pattern.quote(separator)))
                .map(String::strip)
                .filter(s -> !s.isEmpty())
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    /** A plan over {@code botClasses} and {@code traced}, nothing hidden. */
    public static TracePlan of(Collection<Path> botClasses, Collection<String> traced) {
        return new TracePlan(Set.copyOf(botClasses), Set.copyOf(traced), Set.of());
    }
}
