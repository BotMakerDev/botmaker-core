// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run.variant;

import com.botmaker.bot.Coordinate;
import com.botmaker.bot.params.Param;
import com.botmaker.bot.params.ParamKey;
import com.botmaker.core.plugin.HostFolders;
import com.botmaker.core.project.ProjectConfig;
import com.botmaker.core.project.params.BotMarks;
import com.botmaker.core.project.params.JavaParameter;
import com.botmaker.core.project.params.JavaParameters;
import com.botmaker.core.project.params.ParamDeclaration;
import com.botmaker.core.project.params.TestValues;
import com.botmaker.core.run.claims.Dealer;
import com.botmaker.core.run.claims.PoolSources;
import com.botmaker.core.run.claims.SeveralAsk;
import com.botmaker.core.run.values.BotValues;
import com.botmaker.java.grammar.JavaValue;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A run starts on its variant (plan {@code 2026-12-04-params-variants.md} phase 3): the values on this PC, then its
 * pool row, compiled over the bot's base; a change during the run goes to the values on this PC, never the bot.
 */
class RunOnVariantTest {

    private static final String GROUP = "com.refbot.params.bot.RunChoices";
    private static final Instant NOW = Instant.parse("2026-12-04T10:00:00Z");

    @TempDir
    Path root;

    /** A groupId of this test's own: the values folder is under the fork's config, shared by every test of it. */
    private final String groupId = "com.example.r" + System.nanoTime();

    @Test
    void loneRunGetsPrivateEdit() throws Exception {
        ProjectConfig config = project();
        edit(config, "7");
        Variants.Base base = Variants.base(config.projectPath(), RunOnVariantTest::botApi);

        Variants.Variant variant = RunVariants.forRun(base, RunVariants.Values.ofClosed(config));

        assertEquals("5", run(base.classpath()), "the base is the author's default");
        assertEquals("7", run(variant.classpath()));
    }

    @Test
    void twoPooledRunsTwoVariantsOneBase() throws Exception {
        ProjectConfig config = project();
        Variants.Base base = Variants.base(config.projectPath(), RunOnVariantTest::botApi);
        RunVariants.Values values = RunVariants.Values.ofClosed(config);

        Variants.Variant first = RunVariants.forRun(base, values, List.of(row(0, "8", values)));
        Variants.Variant second = RunVariants.forRun(base, values, List.of(row(1, "9", values)));

        assertEquals("8", run(first.classpath()));
        assertEquals("9", run(second.classpath()));
        assertNotEquals(first.classes(), second.classes());
        assertEquals(first.base().classes(), second.base().classes());
    }

    @Test
    void thirdRunSameRowReusesVariant() throws Exception {
        ProjectConfig config = project();
        Variants.Base base = Variants.base(config.projectPath(), RunOnVariantTest::botApi);
        RunVariants.Values values = RunVariants.Values.ofClosed(config);
        Path first = RunVariants.forRun(base, values, List.of(row(0, "8", values))).classes();
        int before = Variants.COMPILES.get();

        Path again = RunVariants.forRun(base, values, List.of(row(2, "8", values))).classes();

        assertEquals(first, again);
        assertEquals(before, Variants.COMPILES.get());
    }

    @Test
    void theRowWinsOverThisPc() throws Exception {
        ProjectConfig config = project();
        edit(config, "7");
        Variants.Base base = Variants.base(config.projectPath(), RunOnVariantTest::botApi);
        RunVariants.Values values = RunVariants.Values.ofClosed(config);

        assertEquals("8", run(RunVariants.forRun(base, values, List.of(row(0, "8", values))).classpath()));
    }

    @Test
    void duringRunSetWritesPrivateProject() throws Exception {
        ProjectConfig config = project();
        Path declaration = only(config).file();
        String before = Files.readString(declaration);
        BotMarks.Declared declared = RunVariants.Values.ofClosed(config).declared();

        Optional<String> kept = RunVariants.keep(config, declared, Map.of(), Map.of(), key(), "11", NOW,
                "Changed during run r1");

        assertEquals(Optional.empty(), kept);
        assertEquals(Optional.of("11"), values().body(key()));
        assertEquals(before, Files.readString(declaration), "the bot's folder is not touched");

        assertEquals(Optional.empty(),
                RunVariants.keep(config, declared, Map.of(), Map.of(), key(), "", NOW, "Forgot during run r1"));
        assertEquals(Optional.empty(), values().body(key()));
    }

    @Test
    void aRunsForgetPutsBackTheValueItStartedOn() throws Exception {
        ProjectConfig config = project();
        BotMarks.Declared declared = RunVariants.Values.ofClosed(config).declared();
        Map<ParamKey, String> started = Map.of(key(), "5");

        RunVariants.keep(config, declared, started, Map.of(), key(), "11", NOW, "Changed during run r1");
        assertEquals(Optional.empty(),
                RunVariants.keep(config, declared, started, Map.of(), key(), "", NOW, "Forgot during run r1"));

        assertEquals(Optional.of("5"), values().body(key()), "the run's forget is not the user's");
    }

    @Test
    void badEditRefusesRunNamingParameter() throws Exception {
        ProjectConfig config = project();
        edit(config, "\"many\"");
        Variants.Base base = Variants.base(config.projectPath(), RunOnVariantTest::botApi);

        IOException refused = assertThrows(IOException.class,
                () -> RunVariants.forRun(base, RunVariants.Values.ofClosed(config)));

        assertTrue(refused.getMessage().contains("RunChoices"), refused.getMessage());
    }

    @Test
    void aPoolOfAnUnmarkedParameterIsRefused() throws Exception {
        ProjectConfig config = project();
        RunVariants.Values values = RunVariants.Values.ofClosed(config);
        PoolSources.Read read = new PoolSources.Read(List.of(),
                Map.of("p", new PoolSources.Target(GROUP, "gone", "()I", "")), List.of());

        IOException refused = assertThrows(IOException.class, () -> RunVariants.row(
                new Dealer.Row(0, Map.of("p", List.of("1"))), read, values.declared()));

        assertTrue(refused.getMessage().contains("gone() of com.refbot.params.bot.RunChoices"), refused.getMessage());
    }

    @Test
    void aPinOfAParameterNoPoolFillsSetsItForThatRunOnly() throws Exception {
        ProjectConfig config = project();
        edit(config, "7");
        Variants.Base base = Variants.base(config.projectPath(), RunOnVariantTest::botApi);
        RunVariants.Values values = RunVariants.Values.ofClosed(config);
        ParamDeclaration tries = values.declared().of(key()).orElseThrow();
        String named = tries.marker() + "$Id." + tries.key().id();

        RunVariants.Pinned pinned = RunVariants.split(List.of(named + "=9", "other=x"),
                new PoolSources.Read(List.of(), Map.of(), List.of()), values.declared());

        assertEquals(List.of("other=x"), pinned.written(), "a pin naming no parameter stays the dealer's to refuse");
        assertEquals("9", run(RunVariants.forRun(base, values, List.of(pinned.set())).classpath()));
        assertEquals(Optional.of("7"), values().body(key()), "the value on this PC is not touched");
    }

    @Test
    void severalRunsEachSetWhatTheirRowPins() throws Exception {
        ProjectConfig config = project();
        RunVariants.Values values = RunVariants.Values.ofClosed(config);
        ParamDeclaration tries = values.declared().of(key()).orElseThrow();
        String named = tries.marker() + "$Id." + tries.key().id();
        SeveralAsk ask = SeveralAsk.pinned(2, SeveralAsk.How.START, List.of("2:" + named + "=9", "1:other=x"));

        RunVariants.SeveralPinned pinned = RunVariants.split(ask,
                new PoolSources.Read(List.of(), Map.of(), List.of()), values.declared());

        assertEquals(Map.of(0, Map.of("other", List.of("x"))), pinned.ask().pins());
        assertEquals(Map.of(), pinned.set(0).bodies());
        assertEquals(Map.of(key(), "9"), pinned.set(1).bodies());
    }

    @Test
    void aPinOfAParameterAPoolFillsIsRefused() throws Exception {
        ProjectConfig config = project();
        RunVariants.Values values = RunVariants.Values.ofClosed(config);
        ParamDeclaration tries = values.declared().of(key()).orElseThrow();
        PoolSources.Read read = new PoolSources.Read(List.of(),
                Map.of(GROUP + "#tries", new PoolSources.Target(GROUP, "tries", "()I", "")), List.of());

        IllegalArgumentException refused = assertThrows(IllegalArgumentException.class, () -> RunVariants.split(
                List.of(tries.marker() + "$Id." + tries.key().id() + "=9"), read, values.declared()));

        assertTrue(refused.getMessage().contains("pool " + GROUP + "#tries"), refused.getMessage());
    }

    private static VariantSource.Layer row(int index, String pick, RunVariants.Values values) throws IOException {
        PoolSources.Read read = new PoolSources.Read(List.of(),
                Map.of(GROUP + "#tries", new PoolSources.Target(GROUP, "tries", "()I", "")), List.of());
        return RunVariants.row(new Dealer.Row(index, Map.of(GROUP + "#tries", List.of(pick))), read,
                values.declared());
    }

    private void edit(ProjectConfig config, String java) {
        JavaParameter tries = only(config);
        BotMarks.Declared declared = RunVariants.Values.ofClosed(config).declared();
        assertEquals(Optional.empty(), values().write(declared.parameters().getFirst(), java, "edit"),
                "the value is written");
        assertEquals(tries.file(), only(config).file());
    }

    private ParamKey key() {
        return new ParamKey(Coordinate.of(groupId, "refbot"), "TRIES");
    }

    private BotValues values() {
        return BotValues.of(HostFolders.root(), Coordinate.of(groupId, "refbot"));
    }

    private static JavaParameter only(ProjectConfig config) {
        List<JavaParameter> all = JavaParameters.scan(config, null, TestValues.GRAMMAR);
        assertEquals(1, all.size(), all.toString());
        return all.getFirst();
    }

    /** bot-api's jar or classes: what the group's marks compile against. */
    private static List<String> botApi(Path dir) throws IOException {
        try {
            return List.of(Path.of(Param.class.getProtectionDomain().getCodeSource().getLocation().toURI())
                    .toString());
        } catch (URISyntaxException e) {
            throw new IOException(e);
        }
    }

    /** What {@code com.refbot.Main} prints on {@code classpath}. */
    private static String run(List<String> classpath) throws IOException, InterruptedException {
        Process java = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", String.join(File.pathSeparator, classpath), "com.refbot.Main").redirectErrorStream(true)
                .start();
        String said = new String(java.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
        assertTrue(java.waitFor(30, TimeUnit.SECONDS));
        return said;
    }

    /** A bot {@code refbot} whose group {@code RunChoices} declares {@code tries}, an int, 5 by default. */
    private ProjectConfig project() throws IOException {
        ProjectConfig config = ProjectConfig.forProject("refbot", root.resolve("bot"));
        Path dir = config.projectPath();
        Files.createDirectories(config.mainPackageDir());
        Files.writeString(dir.resolve("pom.xml"), """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                    <modelVersion>4.0.0</modelVersion>
                    <groupId>%s</groupId>
                    <artifactId>refbot</artifactId>
                    <version>1.0.0</version>
                </project>
                """.formatted(groupId));
        Files.writeString(config.mainPackageDir().resolve("Main.java"), """
                package com.refbot;

                import com.refbot.params.bot.RunChoices;
                import java.lang.reflect.Method;
                import java.lang.reflect.Modifier;

                public class Main {
                    public static void main(String[] args) throws Exception {
                        Method tries = RunChoices.class.getDeclaredMethod("tries");
                        tries.setAccessible(true);
                        Object group = Modifier.isStatic(tries.getModifiers()) ? null
                                : RunChoices.class.getDeclaredConstructor().newInstance();
                        System.out.println(tries.invoke(group));
                    }
                }
                """);
        JavaParameters.add(config, null, "RunChoices", "tries", TestValues.WHOLE_NUMBER,
                JavaValue.parse("5").orElseThrow(), "", Param.Changes.DURING_RUN, TestValues.GRAMMAR).orElseThrow();
        return ProjectConfig.forDirectory(dir);
    }
}
