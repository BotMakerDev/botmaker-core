// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run.variant;

import com.botmaker.bot.params.Param;
import com.botmaker.bot.params.ParamKey;
import com.botmaker.core.project.ProjectConfig;
import com.botmaker.core.project.params.BotMarker;
import com.botmaker.core.project.params.GroupName;
import com.botmaker.core.run.claims.PoolSources;
import com.botmaker.core.run.locks.RunKeys;
import com.botmaker.core.run.locks.ScopeKey;
import com.botmaker.core.run.locks.TakenLock;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A run's keys (plan {@code 2026-12-04-params-variants.md} phase 5d): a parameter whose type implements bot-api's
 * {@code Key} gives the run a value of that type, which fills a lock's key part; a lock naming a key the run lacks is
 * not taken.
 */
class RunKeysTest {

    private static final String SERVER = "com.keybot.Shapes$Server";
    private static final String PLAYER = "com.keybot.Shapes$Player";
    private static final String IDENTITY = "com.botmaker.bot.keys.Key$Identity";
    private static final ScopeKey.Part WORLD = new ScopeKey.Part("sdk.GameAxis", "WORLD", "w1");
    private static final GroupName GAME = new GroupName(List.of("com", "keybot", "params", "bot"), "Game");

    @TempDir
    Path root;

    @Test
    void keyParamBecomesAPart() throws Exception {
        RunKeys s12 = keysOf("s12");
        RunKeys s13 = keysOf("s13");

        assertTrue(s12.of(SERVER).isPresent(), s12.toString());
        assertEquals(s12, keysOf("s12"), "one value, one key");
        assertNotEquals(s12.of(SERVER), s13.of(SERVER));
        assertFalse(s12.of(SERVER).orElseThrow().contains("s12"), "the value is hashed");

        PoolSources.Start session = new PoolSources.Start(new ScopeKey(List.of(WORLD)), List.of(
                new TakenLock(new ScopeKey(List.of(WORLD, ScopeKey.Part.key(SERVER, ""))), 1)));
        PoolSources.Start filled = session.filled(s12);
        ScopeKey.Part server = ScopeKey.Part.key(SERVER, s12.of(SERVER).orElseThrow());
        assertEquals(List.of(new TakenLock(new ScopeKey(List.of(WORLD, server)), 1)), filled.locks());
        assertEquals(new ScopeKey(List.of(WORLD, server)), filled.scope(), "the run's keys join its scope");
    }

    @Test
    void anIdentityKeysTheRunAndItsNoneKeysNothing() throws Exception {
        RunKeys playing = keysOf("s12", "Shapes.Player.of(\"alice\")");
        RunKeys nobody = keysOf("s13", "Shapes.Player.none()");

        assertTrue(playing.of(PLAYER).isPresent(), playing.toString());
        assertTrue(playing.of(IDENTITY).isPresent(), "the first identity keys the run under Key.Identity's name too");
        assertNotEquals(playing.of(IDENTITY), keysOf("s14", "Shapes.Player.of(\"bob\")").of(IDENTITY));
        assertTrue(nobody.of(IDENTITY).isEmpty(), "none() is no identity: " + nobody);
        assertTrue(nobody.of(PLAYER).isEmpty());
        assertTrue(nobody.of(SERVER).isPresent(), "the other keys stay");
    }

    /** A caller's set of the called bot's identity keys the called run, so its facts are that account's. */
    @Test
    void aCallsSetKeysTheCalledRun() throws Exception {
        ProjectConfig config = project(root.resolve("called"), "s12", "Shapes.Player.none()");
        Variants.Base base = Variants.base(config.projectPath(), RunKeysTest::botApi);
        RunVariants.Values values = RunVariants.Values.ofClosed(config);
        ParamKey player = values.declared().at(GAME, "player").orElseThrow().key();

        RunKeys alice = RunVariants.called(base, values, List.of(), new VariantSource.Layer("the call's sets",
                Map.of(player, "Shapes.Player.of(\"alice\")"))).keys();
        RunKeys bob = RunVariants.called(base, values, List.of(), new VariantSource.Layer("the call's sets",
                Map.of(player, "Shapes.Player.of(\"bob\")"))).keys();

        assertTrue(alice.of(IDENTITY).isPresent(), alice.toString());
        assertNotEquals(alice.of(IDENTITY), bob.of(IDENTITY));
        assertEquals(keysOf("s12", "Shapes.Player.of(\"alice\")").of(IDENTITY), alice.of(IDENTITY),
                "set or default, one account is one key");
    }

    @Test
    void lockMissingAKeyIsNotTaken() {
        TakenLock pc = new TakenLock(new ScopeKey(List.of(new ScopeKey.Part("sdk.HostAxis", "POINTER", "pc"))), 1);
        PoolSources.Start session = new PoolSources.Start(new ScopeKey(List.of(WORLD)), List.of(
                new TakenLock(new ScopeKey(List.of(WORLD, ScopeKey.Part.key(SERVER, ""))), 1), pc));

        PoolSources.Start filled = session.filled(RunKeys.NONE);

        assertEquals(List.of(pc), filled.locks());
        assertEquals(new ScopeKey(List.of(WORLD)), filled.scope());
        assertTrue(RunKeys.of(Map.of()).values().isEmpty());
    }

    /** The keys of a bot whose {@code server()} is {@code new Server("<server>")} by default. */
    private RunKeys keysOf(String server) throws IOException {
        return keysOf(server, "Shapes.Player.none()");
    }

    /** {@link #keysOf(String)} with {@code player()} returning {@code player}. */
    private RunKeys keysOf(String server, String player) throws IOException {
        ProjectConfig config = project(root.resolve(server + player.length()), server, player);
        Variants.Base base = Variants.base(config.projectPath(), RunKeysTest::botApi);
        return RunVariants.keys(base, RunVariants.Values.ofClosed(config), List.of());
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

    /** A bot {@code keybot} with a key record {@code Shapes.Server} and a group holding {@code server()}. */
    private static ProjectConfig project(Path projects, String server, String player) throws IOException {
        ProjectConfig config = ProjectConfig.forProject("keybot", projects);
        Path dir = config.projectPath();
        Files.createDirectories(config.mainPackageDir().resolve("params").resolve("bot"));
        Files.writeString(dir.resolve("pom.xml"), """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                    <modelVersion>4.0.0</modelVersion>
                    <groupId>com.example.keys</groupId>
                    <artifactId>keybot</artifactId>
                    <version>1.0.0</version>
                </project>
                """);
        Files.writeString(config.mainPackageDir().resolve("Shapes.java"), """
                package com.keybot;

                import com.botmaker.bot.keys.Key;

                public final class Shapes {
                    public record Server(String name) implements Key {}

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
        Path params = config.mainPackageDir().resolve("params").resolve("bot");
        Files.writeString(params.resolve("KeybotParam.java"), BotMarker.withConstants(
                BotMarker.source("com.keybot.params.bot", "KeybotParam"), "KeybotParam",
                List.of("SERVER", "PLAYER", "TRIES")));
        Files.writeString(params.resolve("Game.java"), """
                package com.keybot.params.bot;

                import com.botmaker.bot.params.Param;
                import com.keybot.Shapes;

                @Param
                public class Game {

                    @KeybotParam(KeybotParam.Id.SERVER)
                    public Shapes.Server server() {
                        return new Shapes.Server("%s");
                    }

                    @KeybotParam(KeybotParam.Id.PLAYER)
                    public Shapes.Player player() {
                        return %s;
                    }

                    @KeybotParam(KeybotParam.Id.TRIES)
                    public int tries() {
                        return 5;
                    }
                }
                """.formatted(server, player));
        return ProjectConfig.forDirectory(dir);
    }
}
