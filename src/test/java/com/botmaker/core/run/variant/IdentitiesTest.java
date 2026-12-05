// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run.variant;

import com.botmaker.bot.Coordinate;
import com.botmaker.bot.params.Param;
import com.botmaker.bot.params.ParamKey;
import com.botmaker.core.plugin.HostFolders;
import com.botmaker.core.project.ProjectConfig;
import com.botmaker.core.project.params.BotMarker;
import com.botmaker.core.project.params.ParamDeclaration;
import com.botmaker.core.run.claims.Dealer;
import com.botmaker.core.run.claims.PoolSources;
import com.botmaker.core.run.values.BotValues;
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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Values per identity (plan {@code 2026-12-04-params-variants.md} phase 5f): a run of an identity starts on this PC's
 * values, then its identity's own edits, then its pool row; the identity's folder is a keyed hash of its value.
 */
class IdentitiesTest {

    private static final String GROUP = "com.idbot.params.bot.Game";
    private static final String ALICE = "Shapes.Player.of(\"alice\")";
    private static final String BOB = "Shapes.Player.of(\"bob\")";
    private static final Instant NOW = Instant.parse("2026-12-05T10:00:00Z");

    @TempDir
    Path root;

    /** A groupId of this test's own: the values folder is under the fork's config, shared by every test of it. */
    private final String groupId = "com.example.i" + System.nanoTime();

    @Test
    void aliceRunsHerPlan() throws Exception {
        ProjectConfig config = project();
        Variants.Base base = Variants.base(config.projectPath(), IdentitiesTest::botApi);
        RunVariants.Values values = RunVariants.Values.ofClosed(config);
        assertEquals(Optional.empty(), values().write(declared(values, "TRIES"), "7", "this PC"));
        String alice = Identities.folderOf(ALICE).orElseThrow();
        assertEquals(Optional.empty(), values().identity(alice).write(declared(values, "TRIES"), "9", "alice"));
        values = RunVariants.Values.ofClosed(config);

        RunVariants.Start hers = RunVariants.start(base, values, List.of());
        assertEquals("9", run(hers.variant().classpath()), "alice, by default, runs on her own edit");
        assertEquals(Optional.of(alice), hers.identity());

        RunVariants.Start his = RunVariants.start(base, values, List.of(row("player", BOB, values)));
        assertEquals("7", run(his.variant().classpath()), "bob has no edit: this PC's value");

        RunVariants.Start pooled = RunVariants.start(base, values, List.of(row("tries", "8", values)));
        assertEquals("8", run(pooled.variant().classpath()), "the row wins over her edit");
    }

    @Test
    void aRunsChangeOfHerEditStaysHers() throws Exception {
        ProjectConfig config = project();
        RunVariants.Values values = RunVariants.Values.ofClosed(config);
        String alice = Identities.folderOf(ALICE).orElseThrow();
        values().write(declared(values, "TRIES"), "7", "this PC");
        values().identity(alice).write(declared(values, "TRIES"), "9", "alice");

        assertEquals(Optional.empty(), RunVariants.keep(config, values.declared(), Map.of(), Map.of(),
                Optional.of(alice), key("TRIES"), "11", NOW, "Changed during run r1"));
        assertEquals(Optional.of("11"), values().identity(alice).body(key("TRIES")));
        assertEquals(Optional.of("7"), values().body(key("TRIES")), "this PC's value is not hers");

        assertEquals(Optional.empty(), RunVariants.keep(config, values.declared(), Map.of(), Map.of(),
                Optional.of(Identities.folderOf(BOB).orElseThrow()), key("TRIES"), "12", NOW, "Changed by bob"));
        assertEquals(Optional.of("12"), values().body(key("TRIES")), "bob has no edit of it: this PC's");
    }

    @Test
    void anIdentitysFolderSaysNothingOfIt() {
        String alice = Identities.folderOf(ALICE).orElseThrow();

        assertEquals(Optional.of(alice), Identities.folderOf("Shapes.Player.of( \"alice\" )"), "written one way");
        assertNotEquals(alice, Identities.folderOf(BOB).orElseThrow());
        assertFalse(alice.contains("alice"));
        assertTrue(alice.matches("[0-9a-f]{24}"), alice);
        assertEquals(Optional.empty(), Identities.folderOf("Shapes.Player.none()"), "none() is no identity");
    }

    @Test
    void thePickerListsTheIdentityNowThenItsPoolOnce() throws Exception {
        ProjectConfig config = project();
        Variants.Base base = Variants.base(config.projectPath(), IdentitiesTest::botApi);
        RunVariants.Values values = RunVariants.Values.ofClosed(config);
        ParamDeclaration player = declared(values, "PLAYER");
        assertEquals(Optional.of(player.key()), Identities.parameter(base.classpath(), values.declared()));
        PoolSources.Read read = new PoolSources.Read(
                List.of(Dealer.Source.bot("idbot", GROUP + "#player", "player",
                        List.of(BOB, ALICE, "Shapes.Player.none()"))),
                Map.of(GROUP + "#player", new PoolSources.Target(GROUP, "player", "()Lcom/idbot/Shapes$Player;", "")),
                List.of());

        Identities.Picker picker = Identities.picker(player,
                Identities.current(Optional.of(values()), player), Optional.of(read));

        assertEquals(player.key(), picker.parameter());
        assertEquals(List.of(ALICE, BOB), picker.choices().stream().map(Identities.Choice::java).toList());
        assertEquals(Identities.folderOf(BOB).orElseThrow(), picker.choices().get(1).folder());
    }

    private static VariantSource.Layer row(String method, String pick, RunVariants.Values values)
            throws IOException {
        String descriptor = method.equals("tries") ? "()I" : "()Lcom/idbot/Shapes$Player;";
        PoolSources.Read read = new PoolSources.Read(List.of(),
                Map.of(GROUP + "#" + method, new PoolSources.Target(GROUP, method, descriptor, "")), List.of());
        return RunVariants.row(new Dealer.Row(0, Map.of(GROUP + "#" + method, List.of(pick))), read,
                values.declared());
    }

    private ParamDeclaration declared(RunVariants.Values values, String id) {
        return values.declared().of(key(id)).orElseThrow();
    }

    private ParamKey key(String id) {
        return new ParamKey(Coordinate.of(groupId, "idbot"), id);
    }

    private BotValues values() {
        return BotValues.of(HostFolders.root(), Coordinate.of(groupId, "idbot"));
    }

    /** bot-api's jar or classes: what {@code Key} and the group's marks compile against. */
    private static List<String> botApi(Path dir) throws IOException {
        try {
            return List.of(Path.of(Param.class.getProtectionDomain().getCodeSource().getLocation().toURI())
                    .toString());
        } catch (URISyntaxException e) {
            throw new IOException(e);
        }
    }

    /** What {@code com.idbot.Main} prints on {@code classpath}: the run's {@code tries()}. */
    private static String run(List<String> classpath) throws IOException, InterruptedException {
        Process java = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", String.join(File.pathSeparator, classpath), "com.idbot.Main").redirectErrorStream(true)
                .start();
        String said = new String(java.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
        assertTrue(java.waitFor(30, TimeUnit.SECONDS));
        return said;
    }

    /** A bot {@code idbot} whose group {@code Game} holds {@code player()}, alice by default, and {@code tries()}, 5. */
    private ProjectConfig project() throws IOException {
        ProjectConfig config = ProjectConfig.forProject("idbot", root.resolve("bot"));
        Path dir = config.projectPath();
        Path params = config.mainPackageDir().resolve("params").resolve("bot");
        Files.createDirectories(params);
        Files.writeString(dir.resolve("pom.xml"), """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                    <modelVersion>4.0.0</modelVersion>
                    <groupId>%s</groupId>
                    <artifactId>idbot</artifactId>
                    <version>1.0.0</version>
                </project>
                """.formatted(groupId));
        Files.writeString(config.mainPackageDir().resolve("Shapes.java"), """
                package com.idbot;

                import com.botmaker.bot.keys.Key;

                public final class Shapes {
                    public record Player(String login) implements Key.Identity {
                        public static Player of(String login) {
                            return new Player(login);
                        }

                        public static Player none() {
                            return new Player("");
                        }
                    }

                    private Shapes() {}
                }
                """);
        Files.writeString(config.mainPackageDir().resolve("Main.java"), """
                package com.idbot;

                import com.idbot.params.bot.Game;

                public class Main {
                    public static void main(String[] args) {
                        System.out.println(new Game().tries());
                    }
                }
                """);
        Files.writeString(params.resolve("IdbotParam.java"), BotMarker.withConstants(
                BotMarker.source("com.idbot.params.bot", "IdbotParam"), "IdbotParam", List.of("PLAYER", "TRIES")));
        Files.writeString(params.resolve("Game.java"), """
                package com.idbot.params.bot;

                import com.botmaker.bot.params.Param;
                import com.idbot.Shapes;

                @Param
                public class Game {

                    @IdbotParam(IdbotParam.Id.PLAYER)
                    public Shapes.Player player() {
                        return Shapes.Player.of("alice");
                    }

                    @IdbotParam(IdbotParam.Id.TRIES)
                    public int tries() {
                        return 5;
                    }
                }
                """);
        return ProjectConfig.forDirectory(dir);
    }
}
