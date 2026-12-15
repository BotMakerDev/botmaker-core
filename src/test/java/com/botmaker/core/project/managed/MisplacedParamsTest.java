// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.project.managed;

import com.botmaker.core.project.ProjectConfig;
import com.botmaker.java.index.BotIndex;
import com.botmaker.bot.params.Param;
import com.botmaker.plugin.api.source.ManagedValue;
import com.botmaker.plugin.host.PluginCoordinate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URISyntaxException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A plugin's parameter written in another group than its holder's moves there whole on bind (2026-11-05): its
 * method, comments and value included.
 */
class MisplacedParamsTest {

    private static final PluginCoordinate TEST = new PluginCoordinate("com.github.BotMakerDev", "botmaker-test");

    static final ManagedValue<Boolean> SETUP = ManagedValue.param(TestValue.Id.DO_SETUP).in(TestValue.Holder.VALUES)
            .startsAs(MisplacedParamsTest::setup).shown("Setup").because("New.");
    static final ManagedValue<Integer> PAUSE = ManagedValue.param(TestValue.Id.PAUSE).in(TestValue.Holder.SDK)
            .startsAs(MisplacedParamsTest::pause).shown("Pause").because("New.");

    private static final Map<PluginCoordinate, List<ManagedValue<?>>> BY_PLUGIN = Map.of(TEST, List.of(SETUP, PAUSE));

    public static boolean setup() {
        return true;
    }

    public static int pause() {
        return 1;
    }

    /** A group holding {@code doSetup}, whose value is {@code setUp}, and {@code pause} when {@code withPause}. */
    private static String group(ProjectConfig config, String pkg, String className, String setUp, boolean withPause) {
        String pause = withPause ? """

                    @TestValue(TestValue.Id.PAUSE)
                    public static int pause() {
                        return 2;
                    }
                """ : "";
        return """
                package %s.params.%s;

                import %s;
                import %s;

                @Param
                public class %s {
                    @TestValue(TestValue.Id.DO_SETUP)
                    public static boolean doSetup() {
                        // ask once
                        return %s;
                    }
                %s}
                """.formatted(config.mainPackage(), pkg, TestValue.class.getCanonicalName(),
                Param.class.getCanonicalName(), className, setUp, pause);
    }

    private static String segment() {
        return ManagedHolders.segment(TEST);
    }

    private static Path params(ProjectConfig config, String folder, String className) {
        return config.parametersPackageDir().resolve(folder.replace('.', '/')).resolve(className + ".java")
                .toAbsolutePath().normalize();
    }

    @Test
    void aParamMovesToItsHoldersGroupWithItsBody(@TempDir Path dir) {
        ProjectConfig config = ProjectConfig.forDirectory(dir.resolve("bot"));
        Path sdk = params(config, segment(), "Sdk");

        MisplacedParams.Moves moves = MisplacedParams.plan(config,
                index(config, Map.of(sdk, group(config, segment(), "Sdk", "false", true))), BY_PLUGIN);

        String values = moves.rewrites().get(params(config, segment(), "Values"));
        assertTrue(values != null && values.contains("// ask once") && values.contains("return false;")
                && values.contains("@TestValue(TestValue.Id.DO_SETUP)") && values.contains("class Values"),
                moves.left() + "\n" + values);
        String left = moves.rewrites().get(sdk);
        assertTrue(left != null && !left.contains("doSetup") && left.contains("pause()"), left);
        assertTrue(moves.deleted().isEmpty(), moves.deleted().toString());
        assertEquals(1, moves.moved().size(), moves.moved().toString());
    }

    @Test
    void theEmptiedGroupIsDeleted(@TempDir Path dir) {
        ProjectConfig config = ProjectConfig.forDirectory(dir.resolve("bot"));
        Path sdk = params(config, segment(), "Sdk");

        MisplacedParams.Moves moves = MisplacedParams.plan(config,
                index(config, Map.of(sdk, group(config, segment(), "Sdk", "false", false))), BY_PLUGIN);

        assertEquals(Set.of(sdk), moves.deleted(), moves.left().toString());
        assertTrue(moves.rewrites().containsKey(params(config, segment(), "Values")));
        assertFalse(moves.rewrites().containsKey(sdk));
    }

    @Test
    void aGroupInAnotherPackageIsFoundByItsMarks(@TempDir Path dir) {
        ProjectConfig config = ProjectConfig.forDirectory(dir.resolve("bot"));
        Path old = params(config, "test", "Old");

        MisplacedParams.Moves moves = MisplacedParams.plan(config,
                index(config, Map.of(old, group(config, "test", "Old", "false", false))), BY_PLUGIN);

        assertTrue(moves.rewrites().get(params(config, segment(), "Values")).contains("return false;"),
                moves.left().toString());
        assertEquals(Set.of(old), moves.deleted());
    }

    /** One move empties a group another move then fills: the group is rewritten, not deleted. */
    @Test
    void aGroupOneMoveEmptiesAnotherFills(@TempDir Path dir) {
        ProjectConfig config = ProjectConfig.forDirectory(dir.resolve("bot"));
        Path sdk = params(config, segment(), "Sdk");
        Path old = params(config, "test", "Old");
        String oldPause = """
                package %s.params.test;

                import %s;
                import %s;

                @Param
                public class Old {
                    @TestValue(TestValue.Id.PAUSE)
                    public static int pause() {
                        return 2;
                    }
                }
                """.formatted(config.mainPackage(), TestValue.class.getCanonicalName(), Param.class.getCanonicalName());

        MisplacedParams.Moves moves = MisplacedParams.plan(config, index(config,
                Map.of(sdk, group(config, segment(), "Sdk", "false", false), old, oldPause)), BY_PLUGIN);

        String paramsSdk = moves.rewrites().get(sdk);
        assertTrue(paramsSdk != null && paramsSdk.contains("pause()") && !paramsSdk.contains("doSetup"), paramsSdk);
        assertEquals(Set.of(old), moves.deleted());
    }

    static final ManagedValue<String> GREETING = ManagedValue.method(TestValue.Id.GREETING).in(TestValue.Holder.SDK)
            .holds(String.class, null).because("Mine.");

    /** A params/ group holding {@code greeting} as a parameter, from before the plugin made it a value. */
    private static String leftoverGroup(ProjectConfig config) {
        return """
                package %s.params.%s;

                import %s;
                import %s;

                @Param
                public class Settings {
                    @TestValue(TestValue.Id.GREETING)
                    @Param.Shown(description = "Hello")
                    public String greeting() {
                        return "hi there";
                    }

                    public int other() {
                        return 1;
                    }
                }
                """.formatted(config.mainPackage(), segment(), TestValue.class.getCanonicalName(),
                Param.class.getCanonicalName());
    }

    private static String holder(ProjectConfig config, String members) {
        return """
                package %s.plugins.%s;

                import %s;

                public final class Sdk {
                %s}
                """.formatted(config.mainPackage(), segment(), TestValue.class.getCanonicalName(), members);
    }

    private static Path holderFile(ProjectConfig config) {
        return config.mainPackageDir().resolve("plugins").resolve(segment().replace('.', '/')).resolve("Sdk.java")
                .toAbsolutePath().normalize();
    }

    /** A parameter its plugin now declares as a method value goes to the holder class, static, its value kept. */
    @Test
    void aParamThatIsAValueNowMovesToTheHolderClass(@TempDir Path dir) {
        ProjectConfig config = ProjectConfig.forDirectory(dir.resolve("bot"));
        Path group = params(config, segment(), "Settings");
        Path sdk = holderFile(config);

        MisplacedParams.Moves moves = MisplacedParams.plan(config,
                index(config, Map.of(group, leftoverGroup(config), sdk, holder(config, ""))),
                Map.of(TEST, List.of(GREETING)));

        String held = moves.rewrites().get(sdk);
        assertTrue(held != null && held.contains("public static String greeting()")
                && held.contains("return \"hi there\";") && held.contains("@TestValue(TestValue.Id.GREETING)")
                && !held.contains("Shown"), moves.left() + "\n" + held);
        // Laid out as written: the method at the member column, its body one level in.
        assertTrue(held.contains("\n    public static String greeting() {\n        return \"hi there\";\n    }"), held);
        String left = moves.rewrites().get(group);
        assertTrue(left != null && !left.contains("greeting") && left.contains("other()"), left);
        assertEquals(1, moves.moved().size(), moves.moved().toString());
    }

    /** The holder has the value already: the group's leftover copy goes, the holder's stays as it is. */
    @Test
    void aLeftoverCopyGoesWhenTheHolderHasTheValue(@TempDir Path dir) {
        ProjectConfig config = ProjectConfig.forDirectory(dir.resolve("bot"));
        Path group = params(config, segment(), "Settings");
        Path sdk = holderFile(config);
        String members = """
                    @TestValue(TestValue.Id.GREETING)
                    public static String greeting() {
                        return "hello";
                    }
                """;

        MisplacedParams.Moves moves = MisplacedParams.plan(config,
                index(config, Map.of(group, leftoverGroup(config), sdk, holder(config, members))),
                Map.of(TEST, List.of(GREETING)));

        assertFalse(moves.rewrites().containsKey(sdk), moves.rewrites().toString());
        String left = moves.rewrites().get(group);
        assertTrue(left != null && !left.contains("greeting"), moves.left() + "\n" + left);
    }

    private static BotIndex index(ProjectConfig config, Map<Path, String> sources) {
        return BotIndex.over(sources, List.of(locationOf(Param.class), locationOf(TestValue.class)),
                config.sourceRoot());
    }

    private static String locationOf(Class<?> type) {
        try {
            return Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
        } catch (URISyntaxException e) {
            throw new IllegalStateException(e);
        }
    }
}
