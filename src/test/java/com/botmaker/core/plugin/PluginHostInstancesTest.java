// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.plugin;

import com.botmaker.plugin.api.StudioPlugin;
import com.botmaker.plugin.host.LoadedPlugin;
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
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Two projects' plugins in one process (2026-11-29, plan {@code 2026-11-29-run-page-and-open-bots.md} phase 0a): each
 * {@link PluginSet} keeps its own, and {@link PluginHost}'s statics answer for the set the work in hand bound, else the
 * shown one. Over real jars and real loaders, as a bind is.
 */
@DisplayNameGeneration(ReplaceUnderscores.class)
class PluginHostInstancesTest {

    @TempDir
    Path dir;

    private final PluginSet first = new PluginSet();
    private final PluginSet second = new PluginSet();

    @AfterEach
    void unbind() {
        PluginHost.show(null);
        first.unbind();
        second.unbind();
    }

    @Test
    void two_sets_keep_their_own_plugins() throws IOException {
        first.bind(List.of(pluginJar("alpha").toString()), null, false);
        second.bind(List.of(pluginJar("beta").toString()), null, false);

        assertEquals(List.of("alpha"), artifacts(first.plugins()));
        assertEquals(List.of("beta"), artifacts(second.plugins()));
        assertEquals(List.of("alpha"), PluginHost.in(first, () -> artifacts(PluginHost.plugins())));
        assertEquals(List.of("beta"), PluginHost.in(second, () -> artifacts(PluginHost.plugins())));
        assertTrue(PluginHost.plugins().isEmpty(), "the process's own set bound neither");
    }

    @Test
    void the_statics_answer_for_the_shown_set_where_no_work_bound_one() throws IOException {
        first.bind(List.of(pluginJar("alpha").toString()), null, false);
        second.bind(List.of(pluginJar("beta").toString()), null, false);

        PluginHost.show(first);

        assertSame(first, PluginHost.current());
        assertEquals(List.of("alpha"), artifacts(PluginHost.plugins()));
        assertEquals(List.of("beta"), PluginHost.in(second, () -> artifacts(PluginHost.plugins())),
                "the work's own set wins over the shown one");
        PluginHost.show(null);
        assertTrue(PluginHost.plugins().isEmpty());
    }

    @Test
    void unbinding_one_set_leaves_the_other_bound() throws IOException {
        first.bind(List.of(pluginJar("alpha").toString()), null, false);
        second.bind(List.of(pluginJar("beta").toString()), null, false);

        first.unbind();

        assertTrue(first.plugins().isEmpty());
        assertEquals(List.of("beta"), artifacts(second.plugins()));
        assertTrue(second.classLoader() != PluginHost.class.getClassLoader(), "its loader is still open");
    }

    private static List<String> artifacts(List<LoadedPlugin> plugins) {
        return plugins.stream().map(plugin -> plugin.coordinate().artifactId()).toList();
    }

    /** A plugin of its own artifact, in a jar whose pom declares it. */
    private Path pluginJar(String artifact) throws IOException {
        String type = "p" + artifact + ".Plugin";
        Path src = dir.resolve(artifact + "-src/p" + artifact + "/Plugin.java");
        Files.createDirectories(src.getParent());
        Files.writeString(src, "package p" + artifact + "; import com.botmaker.plugin.api.*;"
                + " public final class Plugin extends DeclaredPlugin { public Plugin() { super(StudioPlugin.declare()); } }");
        JavaCompiler javac = ToolProvider.getSystemJavaCompiler();
        assumeTrue(javac != null, "no javac in this JRE");
        Path classes = Files.createDirectories(dir.resolve(artifact + "-classes"));
        assertEquals(0, javac.run(null, null, null, "-cp",
                StudioPlugin.class.getProtectionDomain().getCodeSource().getLocation().getPath(),
                "-d", classes.toString(), src.toString()), "the fixture compiles");
        Path pom = classes.resolve("META-INF/maven/test/" + artifact + "/pom.xml");
        Files.createDirectories(pom.getParent());
        Files.writeString(pom, "<project xmlns=\"http://maven.apache.org/POM/4.0.0\"><groupId>test</groupId>"
                + "<artifactId>" + artifact + "</artifactId><name>" + artifact + "</name>"
                + "<properties><botmaker.plugin>" + type + "</botmaker.plugin></properties></project>");
        Path jar = dir.resolve(artifact + ".jar");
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
