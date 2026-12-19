// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
package com.botmaker.core.server;

import com.botmaker.core.plugin.TestPlugins;
import com.botmaker.core.project.ProjectConfig;
import com.botmaker.core.project.params.TestValues;
import com.botmaker.java.grammar.BotNames;
import com.botmaker.plugin.api.Showcase;
import com.botmaker.plugin.api.ShowcaseHolder;
import com.botmaker.plugin.api.StudioPlugin;
import com.botmaker.plugin.api.TypeHolder;
import com.botmaker.plugin.api.slot.ValueContext;
import com.botmaker.plugin.api.source.ManagedValue;
import com.botmaker.plugin.api.source.PluginValues;
import com.botmaker.plugin.api.value.Expr;
import com.botmaker.plugin.api.value.PluginType;
import com.botmaker.plugin.api.value.Ref;
import com.botmaker.plugin.host.LoadedPlugin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What a showcase bot is filled with (plan {@code 2026-12-19-plugin-window-guidance.md} phase 7). */
public class ShowcaseFillTest {

    /** The greeter's type, as the archetype's library has it. */
    public record Greeting(String to) {
        public static Greeting to(String to) {
            return new Greeting(to);
        }
    }

    /** A type of the plugin with neither a sample nor a fresh value. */
    public record Silent(int never) {
    }

    private static final Ref.Of1<String, Greeting> TO = Greeting::to;

    /** The showcase the test plugin declares, set by each test before it fills. */
    private static Showcase declared = Showcase.of();

    public static final class Samples implements ShowcaseHolder {
        @Override
        public Showcase showcase() {
            return declared;
        }
    }

    private record Leaf<T>(Class<T> type, T fresh) implements PluginType<T> {
    }

    public static final class Types implements TypeHolder {
        @Override
        public List<PluginType<?>> types() {
            return List.of(new Leaf<>(Greeting.class, null), new Leaf<>(String.class, "hello"),
                    new Leaf<>(Silent.class, null));
        }
    }

    /** Values that write nothing: a fill's steps are the host's writes, tested where they are made. */
    private static final PluginValues NO_VALUES = new PluginValues() {
        @Override
        public List<String> ids() {
            return List.of();
        }

        @Override
        public Optional<ValueContext> open(ManagedValue<?> value) {
            return Optional.empty();
        }
    };

    private static LoadedPlugin plugin(Path jar) {
        StudioPlugin plugin = TestPlugins.plugin(StudioPlugin.declare().types(Types.class).showcase(Samples.class));
        return new LoadedPlugin(TestPlugins.coordinate("greeter-plugin"), "greeter", jar, plugin);
    }

    private static ShowcaseFill.Filled fill(Path showcase, Path jar, boolean steps) throws IOException {
        Files.createDirectories(showcase);
        ShowcaseFill fill = new ShowcaseFill(ProjectConfig.forDirectory(showcase), plugin(jar),
                expr -> TestValues.GRAMMAR.write(expr, null, BotNames.NONE));
        LoadedPlugin loaded = plugin(jar);
        return fill.fill(loaded.plugin().showcase(), steps, NO_VALUES, null);
    }

    @Test
    void eachTypeGetsAMethodHoldingItsSampleElseItsFreshValue(@TempDir Path dir) throws IOException {
        declared = Showcase.of().sample(Greeting.class, services -> Expr.call(TO, Expr.of("World")));
        Path showcase = dir.resolve("showcase");
        ShowcaseFill.Filled filled = fill(showcase, dir.resolve("plugin.jar"), false);

        assertEquals(List.of("No sample of Silent: the plugin declares none, and the type has no fresh value."),
                filled.said());
        String looks = Files.readString(ShowcaseFill.looksFile(showcase));
        assertTrue(looks.contains("package com.showcase;"), looks);
        assertTrue(looks.contains("import " + ShowcaseFillTest.class.getName() + ";"), looks);
        assertTrue(looks.contains("static void greeting()"), looks);
        assertTrue(looks.contains("ShowcaseFillTest.Greeting greeting = ShowcaseFillTest.Greeting.to(\"World\");"),
                "the declared sample:\n" + looks);
        assertTrue(looks.contains("String string = \"hello\";"), "the fresh value, java.lang unimported:\n" + looks);
        assertFalse(looks.contains("silent"), looks);
    }

    @Test
    void stepsAreWrittenOnlyWhenMadeAndAFailedOneIsLeftOutAndSaid(@TempDir Path dir) throws IOException {
        Path jar = Files.createDirectories(dir.resolve("classes"));
        Files.createDirectories(jar.resolve("showcase/images"));
        Files.writeString(jar.resolve("showcase/images/camp.png"), "png");
        declared = Showcase.of().resources("showcase").resources("absent")
                .sample(Greeting.class, services -> {
                    throw new IllegalStateException("no greeting here");
                });

        Path reused = dir.resolve("reused");
        fill(reused, jar, false);
        assertFalse(Files.exists(reused.resolve("src/main/resources/images/camp.png")), "a reused showcase keeps its own");

        Path made = dir.resolve("made");
        ShowcaseFill.Filled filled = fill(made, jar, true);
        assertEquals("png", Files.readString(made.resolve("src/main/resources/images/camp.png")),
                "the plugin's files copied below the folder named");
        assertTrue(filled.said().stream().anyMatch(l -> l.startsWith("Left out of the showcase: the files under absent")),
                filled.said()::toString);
        assertTrue(filled.said().contains("Left out of the showcase: the sample of Greeting: no greeting here"),
                filled.said()::toString);
        assertTrue(Files.readString(ShowcaseFill.looksFile(made)).contains("String string"),
                "the rest still written");
    }

    @Test
    void methodNamesAreJavaNamesEachOnce() {
        Set<String> taken = new HashSet<>(Set.of("main"));
        assertEquals("greeting", ShowcaseFill.methodName(Greeting.class, taken));
        assertEquals("greeting2", ShowcaseFill.methodName(Greeting.class, taken));
        assertEquals("intSample", ShowcaseFill.methodName(int.class, taken));
    }
}
