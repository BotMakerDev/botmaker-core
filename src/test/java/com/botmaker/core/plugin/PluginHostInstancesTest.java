// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.plugin;

import com.botmaker.core.CoreJson;
import com.botmaker.core.assist.PluginTools;
import com.botmaker.core.edit.CanvasEdit;
import com.botmaker.core.edit.Edit;
import com.botmaker.java.edit.palette.BlockCategory;
import com.botmaker.java.edit.palette.BlockType;
import com.botmaker.core.project.ProjectConfig;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.json.jackson2.JacksonMcpJsonMapper;
import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.spec.McpSchema;
import com.botmaker.plugin.api.Runs;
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
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.function.Supplier;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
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
        PluginHost.in(first, HostRuns::clear);
        PluginHost.in(second, HostRuns::clear);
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
    void a_rebuildable_jar_is_bound_from_a_copy_and_still_known_by_its_path() throws IOException {
        Path jar = Files.move(pluginJar("alpha"), dir.resolve("alpha-1.0-SNAPSHOT.jar"));

        first.bind(List.of(jar.toString()), null, false);

        LoadedPlugin alpha = first.plugins().getFirst();
        assertNotEquals(jar.toUri().toURL(),
                alpha.plugin().getClass().getProtectionDomain().getCodeSource().getLocation(),
                "loaded from a copy, so a rebuild leaves it whole");
        assertEquals(jar, alpha.jar());
        assertEquals(List.of(jar.toString()), first.admitted());
        assertEquals(Optional.of(alpha), first.pluginOwning(alpha.plugin().getClass()));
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
    void a_palette_pick_on_a_class_only_a_plugin_ships_reaches_the_core() throws IOException {
        first.bind(List.of(pluginJar("alpha").toString()), null, false);
        Class<?> facade = first.plugins().getFirst().plugin().getClass();
        assertThrows(ClassNotFoundException.class, () -> Class.forName(facade.getName()),
                "the core's own loader does not know the plugin's class");
        BlockType pick = new BlockType.LibraryCall("SDK_Plugin_run", "Plugin.run", BlockCategory.UTILITY, facade,
                "run", List.of());

        Edit read = PluginHost.in(first, () -> CoreJson.read(
                CoreJson.write(new CanvasEdit.InsertBlock("types[0]/body", 0, pick)), Edit.class));

        BlockType.LibraryCall call = (BlockType.LibraryCall) ((CanvasEdit.InsertBlock) read).block();
        assertSame(facade, call.facade(), "named by the bound plugin's loader");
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

    @Test
    void unbinding_one_set_closes_only_its_own_windows() throws IOException {
        List<PluginSet> asked = new ArrayList<>();
        PluginHost.windows(new PluginWindows() {
            @Override
            public List<Kept> closeAll(PluginSet set) {
                asked.add(set);
                return List.of();
            }

            @Override
            public void later(Runnable task) {
            }
        });
        try {
            first.bind(List.of(pluginJar("alpha").toString()), null, false);
            second.bind(List.of(pluginJar("beta").toString()), null, false);
            asked.clear();

            first.unbind();

            assertTrue(!asked.isEmpty() && asked.stream().allMatch(set -> set == first), "asked: " + asked);
        } finally {
            PluginHost.windows(null);
        }
    }

    @Test
    void closing_one_project_clears_only_its_own_run_channel() {
        PluginHost.in(first, () -> HostRuns.install(ASKS, OptionalLong::empty, null));
        PluginHost.in(second, () -> HostRuns.install(ASKS, OptionalLong::empty, null));

        PluginHost.in(first, HostRuns::clear);

        assertSame(Runs.NONE, PluginHost.in(first, HostRuns::live));
        assertNotSame(Runs.NONE, PluginHost.in(second, HostRuns::live), "the other project keeps its channel");
        assertSame(Runs.NONE, HostRuns.live(), "the process's own set installed none");
    }

    @Test
    void a_projects_services_answer_for_its_set_on_any_thread() {
        Runs installed = PluginHost.in(first, () -> HostRuns.install(ASKS, OptionalLong::empty, null));
        HostServices services = PluginHost.in(first, () -> HostServices.forProject(ProjectConfig.forDirectory(dir)));

        assertNotSame(Runs.NONE, services.runs(), "asked off the project's threads, where the process's set is current");
        assertNotSame(installed, services.runs(), "handed out bound to its set");
        assertSame(Runs.NONE, HostRuns.live());
    }

    @Test
    void an_object_bound_to_a_set_answers_for_it_when_called_later_from_anywhere() {
        Supplier<PluginSet> held = HostServices.boundTo(first, Supplier.class, PluginHost::current);

        assertSame(first, held.get());
        assertSame(first, PluginHost.in(second, held::get), "its own set, not the caller's");
    }

    @Test
    void a_bound_call_throws_what_the_object_threw() {
        Supplier<Object> held = HostServices.boundTo(first, Supplier.class, () -> {
            throw new IllegalArgumentException("as it was");
        });

        IllegalArgumentException thrown = assertThrows(IllegalArgumentException.class, held::get);
        assertEquals("as it was", thrown.getMessage());
    }

    /** Asks that go nowhere: the channels are told apart by identity only. */
    private static final HostRuns.Requests ASKS = new HostRuns.Requests() {
        @Override
        public void start() {
        }

        @Override
        public void startEntry(String title, String mainClass, String arguments, List<String> pins) {
        }

        @Override
        public void stop() {
        }

        @Override
        public void status(String message) {
        }
    };

    private static List<String> artifacts(List<LoadedPlugin> plugins) {
        return plugins.stream().map(plugin -> plugin.coordinate().artifactId()).toList();
    }

    /** A plugin of its own artifact, in a jar whose pom declares it. */
    @Test
    void a_projects_plugin_tool_is_its_own_sets_whichever_is_shown() throws IOException {
        // Two bots on one SDK: the same tool name in both sets, each answering its own bot (2026-12-02, which_screen
        // on GoogleSignIn read GoogleSignOut's map while GoogleSignOut's set was the shown one).
        first.bind(List.of(toolJar("first").toString()), null, false);
        second.bind(List.of(toolJar("second").toString()), null, false);
        PluginHost.show(second);

        McpJsonMapper json = new JacksonMcpJsonMapper(new ObjectMapper());
        SyncToolSpecification who = PluginTools.headless(json, () -> first, () -> null).stream()
                .filter(tool -> tool.tool().name().equals("dup_who")).findFirst().orElseThrow();
        McpSchema.CallToolResult answer = who.callHandler()
                .apply(null, McpSchema.CallToolRequest.builder().name("dup_who").arguments(Map.of("nothing", "-")).build());

        assertEquals("first", ((McpSchema.TextContent) answer.content().getFirst()).text());
    }

    /** A plugin {@code test:dup} whose one tool, {@code who}, answers {@code answer}. */
    private Path toolJar(String answer) throws IOException {
        Path src = dir.resolve(answer + "-src/pdup/Plugin.java");
        Files.createDirectories(src.getParent());
        Files.writeString(src, "package pdup; import com.botmaker.plugin.api.*; import com.botmaker.plugin.api.assist.*;"
                + " import java.util.List;"
                + " public final class Plugin extends DeclaredPlugin {"
                + " public Plugin() { super(StudioPlugin.declare().assistant(Tools.class)); }"
                + " public record Who(String nothing) {}"
                + " public static final class Tools implements AssistantHolder {"
                + " public List<AssistantTool<?>> tools() { return List.of(AssistantTool.named(\"who\")"
                + ".describedAs(\"Says whose\").takes(Who.class).handledBy(Tools::who)); }"
                + " static AgentReply who(Who who, AgentContext context) { return AgentReply.text(\"" + answer + "\"); }"
                + " } }");
        JavaCompiler javac = ToolProvider.getSystemJavaCompiler();
        assumeTrue(javac != null, "no javac in this JRE");
        Path classes = Files.createDirectories(dir.resolve(answer + "-classes"));
        assertEquals(0, javac.run(null, null, null, "-cp",
                StudioPlugin.class.getProtectionDomain().getCodeSource().getLocation().getPath(),
                "-d", classes.toString(), src.toString()), "the fixture compiles");
        Path pom = classes.resolve("META-INF/maven/test/dup/pom.xml");
        Files.createDirectories(pom.getParent());
        Files.writeString(pom, "<project xmlns=\"http://maven.apache.org/POM/4.0.0\"><groupId>test</groupId>"
                + "<artifactId>dup</artifactId><name>dup</name>"
                + "<properties><botmaker.plugin>pdup.Plugin</botmaker.plugin></properties></project>");
        Path jar = dir.resolve(answer + ".jar");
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
