// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.plugin;

import com.botmaker.plugin.api.Dialogs;
import com.botmaker.plugin.api.StudioPlugin;
import com.botmaker.plugin.api.StudioServices;
import com.botmaker.plugin.api.Theme;
import com.botmaker.plugin.host.LoadedPlugin;
import com.botmaker.plugin.host.PluginCoordinate;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator.ReplaceUnderscores;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * A plugin's window across a rebind, over a real jar and a real loader (2026-11-28): the loader closed under an open
 * window, whose next lazy class load failed ({@code NoClassDefFoundError: GoalsView}, 2026-11-24). The window is a
 * stand-in, its key a supplier of the plugin's own code that loads a class only when asked, as a window's handlers do.
 */
@DisplayNameGeneration(ReplaceUnderscores.class)
class RebindWindowsTest {

    @TempDir
    Path dir;

    private final Keeper keeper = new Keeper();

    @AfterEach
    void unbind() {
        PluginHost.unbind();
        PluginHost.windows(null);
    }

    @Test
    void a_window_open_across_a_rebind_of_its_project_is_closed_on_the_old_classes_and_reopened_on_the_new() throws Exception {
        Path jar = pluginJar();
        Path project = Files.createDirectories(dir.resolve("bot"));
        PluginHost.windows(keeper);
        PluginHost.bind(List.of(jar.toString()), services(project));
        keeper.open();

        PluginHost.bind(List.of(jar.toString()), services(project));

        assertEquals(List.of("map:Home"), keeper.asked, "the key was asked while the old classes still loaded");
        assertEquals("map:Home", Files.readString(project.resolve("reopened")), "the new copy reopened it");
    }

    /** Two reloads before the UI thread came round: the second takes the first's windows over, and reopens them once. */
    @Test
    void a_window_owed_by_a_rebind_is_reopened_by_the_next_one_when_it_comes_first() throws Exception {
        Path jar = pluginJar();
        Path project = Files.createDirectories(dir.resolve("bot"));
        keeper.deferred = true;
        PluginHost.windows(keeper);
        PluginHost.bind(List.of(jar.toString()), services(project));
        keeper.open();

        PluginHost.bind(List.of(jar.toString()), services(project));
        PluginHost.bind(List.of(jar.toString()), services(project));
        keeper.queued.forEach(Runnable::run);

        assertEquals("map:Home", Files.readString(project.resolve("reopened")));
        assertEquals(1, keeper.reopens(project), "reopened once, by the bind that is bound");
    }

    @Test
    void a_window_of_a_project_switched_away_from_is_closed_and_not_reopened() throws Exception {
        Path jar = pluginJar();
        Path first = Files.createDirectories(dir.resolve("first"));
        Path second = Files.createDirectories(dir.resolve("second"));
        PluginHost.windows(keeper);
        PluginHost.bind(List.of(jar.toString()), services(first));
        keeper.open();

        PluginHost.bind(List.of(jar.toString()), services(second));

        assertEquals(List.of("map:Home"), keeper.asked);
        assertFalse(Files.exists(first.resolve("reopened")));
        assertFalse(Files.exists(second.resolve("reopened")));
    }

    @Test
    void a_window_is_closed_when_the_project_closes() throws Exception {
        Path project = Files.createDirectories(dir.resolve("bot"));
        PluginHost.windows(keeper);
        PluginHost.bind(List.of(pluginJar().toString()), services(project));
        keeper.open();

        PluginHost.unbind();

        assertEquals(List.of("map:Home"), keeper.asked);
        assertTrue(keeper.windows.isEmpty());
        assertFalse(Files.exists(project.resolve("reopened")));
    }

    /** Windows as Studio keeps them, with no screen: each a key of the plugin's code, asked as it closes. */
    private static final class Keeper implements PluginWindows {
        private final List<Map.Entry<PluginCoordinate, Supplier<String>>> windows = new ArrayList<>();
        private final List<String> asked = new ArrayList<>();

        /** The bound plugin opens its window, under the key its own class {@code w.Window} gives. */
        @SuppressWarnings("unchecked")
        void open() throws ReflectiveOperationException {
            LoadedPlugin plugin = PluginHost.plugins().getFirst();
            Class<?> window = plugin.plugin().getClass().getClassLoader().loadClass("w.Window");
            windows.add(Map.entry(plugin.coordinate(), (Supplier<String>) window.getMethod("key").invoke(null)));
        }

        @Override
        public List<Kept> closeAll(PluginSet set) {
            List<Kept> kept = new ArrayList<>();
            for (Map.Entry<PluginCoordinate, Supplier<String>> window : windows) {
                String key = window.getValue().get();
                asked.add(key);
                kept.add(new Kept(window.getKey(), key));
            }
            windows.clear();
            return kept;
        }

        private final List<Runnable> queued = new ArrayList<>();
        private boolean deferred;

        @Override
        public void later(Runnable task) {
            if (deferred) queued.add(task);
            else task.run();
        }

        /** How many times the plugin wrote its reopen mark: once a reopen, each a new line. */
        long reopens(Path project) throws IOException {
            return Files.readAllLines(project.resolve("reopens")).size();
        }
    }

    private static StudioServices services(Path project) {
        return new StudioServices() {
            @Override public Path projectDir() { return project; }
            @Override public Path resourcesDir() { return project.resolve("resources"); }
            @Override public Theme theme() { return Theme.PLAIN; }
            @Override public Dialogs dialogs() { return Dialogs.NONE; }
        };
    }

    /** The plugin: a window whose key loads {@code w.Lazy} only when asked, and a holder reopening it. */
    private Path pluginJar() throws IOException {
        Map<String, String> sources = Map.of(
                "w/Windowed.java", "package w; import com.botmaker.plugin.api.*;"
                        + " public final class Windowed extends DeclaredPlugin {"
                        + " public Windowed() { super(StudioPlugin.declare().reopen(Reopens.class)); } }",
                "w/Reopens.java", "package w; import com.botmaker.plugin.api.*; import java.nio.file.*;"
                        + " public final class Reopens implements ReopenHolder {"
                        + " public boolean reopen(String key, StudioServices services) {"
                        + " try { Files.writeString(services.projectDir().resolve(\"reopened\"), key);"
                        + " Files.writeString(services.projectDir().resolve(\"reopens\"), key + \"\\n\","
                        + " StandardOpenOption.CREATE, StandardOpenOption.APPEND); }"
                        + " catch (java.io.IOException e) { throw new java.io.UncheckedIOException(e); }"
                        + " return true; } }",
                "w/Window.java", "package w; import java.util.function.Supplier;"
                        + " public final class Window { public static Supplier<String> key() {"
                        + " return () -> new Lazy().key(); } }",
                "w/Lazy.java", "package w; final class Lazy { String key() { return \"map:Home\"; } }");
        JavaCompiler javac = ToolProvider.getSystemJavaCompiler();
        assumeTrue(javac != null, "no javac in this JRE");
        Path src = dir.resolve("src");
        Path classes = Files.createDirectories(dir.resolve("classes"));
        List<String> args = new ArrayList<>(List.of("-cp",
                StudioPlugin.class.getProtectionDomain().getCodeSource().getLocation().getPath(),
                "-d", classes.toString()));
        for (Map.Entry<String, String> source : sources.entrySet()) {
            Path file = src.resolve(source.getKey());
            Files.createDirectories(file.getParent());
            Files.writeString(file, source.getValue());
            args.add(file.toString());
        }
        assertEquals(0, javac.run(null, null, null, args.toArray(String[]::new)), "the fixture compiles");
        Path pom = classes.resolve("META-INF/maven/test/windowed/pom.xml");
        Files.createDirectories(pom.getParent());
        Files.writeString(pom, "<project xmlns=\"http://maven.apache.org/POM/4.0.0\"><groupId>test</groupId>"
                + "<artifactId>windowed</artifactId><name>Windowed</name>"
                + "<properties><botmaker.plugin>w.Windowed</botmaker.plugin></properties></project>");
        Path jar = dir.resolve("windowed.jar");
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar));
             Stream<Path> walk = Files.walk(classes)) {
            for (Path file : walk.filter(Files::isRegularFile).toList()) {
                out.putNextEntry(new JarEntry(classes.relativize(file).toString().replace('\\', '/')));
                out.write(Files.readAllBytes(file));
                out.closeEntry();
            }
        }
        return jar;
    }
}
