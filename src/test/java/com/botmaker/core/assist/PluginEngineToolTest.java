// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.assist;

import com.botmaker.cli.PluginEngine;
import com.botmaker.cli.engine.PluginModel;
import com.botmaker.plugin.api.assist.AgentReply;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * {@code plugin_engine} on a copy of the archetype's greeter and greeter-plugin: its library compiled by javac and the
 * model read as the cli reads it, Maven left out. A shape removed is a gap; {@code fix} writes it back.
 */
class PluginEngineToolTest {

    private static final Path ARCHETYPE = Path.of("..", "botmaker-plugin-archetype");
    private static final Path TOOLKIT = Path.of("..", "botmaker-plugin-toolkit", "target", "classes");

    @TempDir
    Path work;

    private static String text(AgentReply reply) {
        return reply.parts().getFirst().text();
    }

    @Test
    void checkThenFixOneGapThenCheckAgain() throws IOException {
        Path module = archetypeCopy();
        Path types = module.resolve("src/main/java/com/example/greetings/plugin/types/ExampleTypes.java");
        Files.writeString(types, Files.readString(types).replace(".writtenAs(Greeting::to)", ""));
        PluginEngine engine = new PluginEngine(dir -> model(module));
        var tool = PluginEngineTool.tool(engine);
        String path = module.toString();

        AgentReply checked = tool.invoke(Map.of("action", "check", "path", path), null);
        assertFalse(checked.isRefused(), () -> text(checked));
        assertTrue(text(checked).endsWith("1 gap(s), 0 stale dismissal(s). Dismiss a gap in src/main/botmaker/check.txt:"
                + " `<member> <reason>`."), () -> text(checked));
        String member = engine.result(module).gaps().getFirst().member().toString();
        assertTrue(text(checked).contains(member), () -> text(checked));

        AgentReply unknown = tool.invoke(Map.of("action", "fix", "path", path, "gaps", List.of("x.Nope#no()V")), null);
        assertTrue(unknown.isRefused());
        assertEquals("REFUSED: no gap of x.Nope#no()V: check lists them", text(unknown));

        AgentReply fixed = tool.invoke(Map.of("action", "fix", "path", path, "gaps", List.of(member)), null);
        assertFalse(fixed.isRefused(), () -> text(fixed));
        assertTrue(text(fixed).startsWith("Wrote "), () -> text(fixed));
        assertTrue(text(fixed).endsWith("No gap."), () -> text(fixed));
        assertTrue(Files.readString(types).contains("Greeting::to"), "the shape is written back");

        assertEquals("No gap.", text(tool.invoke(Map.of("action", "check", "path", path), null)));
        assertTrue(tool.invoke(Map.of("action", "check", "path", work.resolve("none").toString()), null)
                .isRefused());
        AgentReply noCalls = tool.invoke(Map.of("action", "point", "path", path, "kind", "converts", "type",
                "Greeting", "calls", List.of()), null);
        assertEquals("REFUSED: a point names its kind, its type and its calls", text(noCalls));
        AgentReply oneCall = tool.invoke(Map.of("action", "point", "path", path, "kind", "converts", "type",
                "Greeting", "calls", List.of("Greeting::to")), null);
        assertTrue(oneCall.isRefused(), () -> text(oneCall));
        assertTrue(text(oneCall).startsWith("REFUSED: "), () -> text(oneCall));

        Path palette = module.resolve("src/main/java/com/example/greetings/plugin/ExamplePalette.java");
        AgentReply labelled = tool.invoke(Map.of("action", "edit", "path", path, "kind", "label",
                "words", List.of("ExampleApi::greet", "Say", "hello")), null);
        assertFalse(labelled.isRefused(), () -> text(labelled));
        assertTrue(text(labelled).startsWith("Wrote label(ExampleApi::greet)"), () -> text(labelled));
        assertTrue(Files.readString(palette).contains("\"Say hello\""), "the label is written");
        AgentReply again = tool.invoke(Map.of("action", "edit", "path", path, "kind", "label",
                "words", List.of("ExampleApi::greet", "Say", "hello")), null);
        assertTrue(text(again).startsWith("label ExampleApi::greet Say hello: so already."), () -> text(again));
        AgentReply noWords = tool.invoke(Map.of("action", "edit", "path", path, "kind", "show", "words", List.of()),
                null);
        assertEquals("REFUSED: an edit names its kind and its words", text(noWords));
        AgentReply unknownKind = tool.invoke(Map.of("action", "edit", "path", path, "kind", "rename",
                "words", List.of("x")), null);
        assertTrue(text(unknownKind).startsWith("REFUSED: no edit 'rename'"), () -> text(unknownKind));
    }

    /** The archetype's two modules copied into {@link #work}, the library compiled: the plugin module's folder. */
    private Path archetypeCopy() throws IOException {
        assumeTrue(Files.isDirectory(ARCHETYPE.resolve("greeter-plugin")) && Files.isDirectory(TOOLKIT),
                "the archetype and a built toolkit are read beside this module; run from the umbrella checkout");
        JavaCompiler javac = ToolProvider.getSystemJavaCompiler();
        assumeTrue(javac != null, "no javac in this JRE");
        for (String name : List.of("greeter", "greeter-plugin")) {
            copy(ARCHETYPE.resolve(name).resolve("src"), work.resolve(name).resolve("src"));
        }
        Path classes = Files.createDirectories(work.resolve("greeter/target/classes"));
        List<String> arguments = new ArrayList<>(List.of("-parameters", "-proc:none", "-cp",
                System.getProperty("java.class.path"), "-d", classes.toString()));
        javaFiles(work.resolve("greeter/src/main/java")).forEach(p -> arguments.add(p.toString()));
        assertEquals(0, javac.run(null, null, null, arguments.toArray(String[]::new)));
        return work.resolve("greeter-plugin");
    }

    private PluginModel model(Path module) {
        List<Path> classpath = new ArrayList<>(Arrays.stream(System.getProperty("java.class.path")
                .split(File.pathSeparator)).map(Path::of).toList());
        classpath.add(TOOLKIT);
        return PluginModel.read(module, work.resolve("greeter/target/classes"), classpath);
    }

    private static void copy(Path from, Path to) throws IOException {
        try (Stream<Path> walk = Files.walk(from)) {
            for (Path source : walk.toList()) {
                Path target = to.resolve(from.relativize(source).toString());
                if (Files.isDirectory(source)) {
                    Files.createDirectories(target);
                } else {
                    Files.copy(source, target);
                }
            }
        }
    }

    private static List<Path> javaFiles(Path root) throws IOException {
        try (Stream<Path> walk = Files.walk(root)) {
            return walk.filter(p -> p.toString().endsWith(".java")).toList();
        }
    }
}
