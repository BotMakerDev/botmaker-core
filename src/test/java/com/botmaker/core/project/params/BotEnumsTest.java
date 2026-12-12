// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.project.params;

import com.botmaker.bot.params.Param;
import com.botmaker.core.assist.SignatureNames;
import com.botmaker.core.plugin.PluginHost;
import com.botmaker.core.project.ProjectConfig;
import com.botmaker.java.grammar.JavaValue;
import com.botmaker.java.grammar.ValueGrammar;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.lang.reflect.Type;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The bot's own enum in params/bot/ and a parameter of it, as {@code add_enum} and {@code params add} write them:
 * GoogleSignIn's {@code TwoStepWay} and {@code List<TwoStepWay> twoStepWays()} (2026-12-12).
 */
class BotEnumsTest {

    @Test
    void anEnumIsWrittenInTheBotsOwnParams(@TempDir Path root) throws IOException {
        ProjectConfig config = project(root);

        Path file = BotEnums.add(config, null, "TwoStepWay", List.of("TAP_YES", "SMS_CODE"));

        String source = Files.readString(file);
        assertEquals(config.parametersPackageDir().resolve("bot").resolve("TwoStepWay.java"), file);
        assertTrue(source.startsWith("package com.refbot.params.bot;"), source);
        assertTrue(source.contains("public enum TwoStepWay {"), source);
        assertTrue(source.contains("TAP_YES, SMS_CODE"), source);
    }

    @Test
    void aWrongNameATwiceNamedConstantOrAnExistingFileIsRefused(@TempDir Path root) throws IOException {
        ProjectConfig config = project(root);
        BotEnums.add(config, null, "TwoStepWay", List.of("TAP_YES"));

        assertThrows(IllegalArgumentException.class,
                () -> BotEnums.add(config, null, "TwoStepWay", List.of("SMS_CODE")));
        assertThrows(IllegalArgumentException.class, () -> BotEnums.add(config, null, "Ways", List.of("A", "A")));
        assertThrows(IllegalArgumentException.class, () -> BotEnums.add(config, null, "Ways", List.of("class")));
        assertThrows(IllegalArgumentException.class, () -> BotEnums.add(config, null, "two ways", List.of("A")));
        assertThrows(IllegalArgumentException.class, () -> BotEnums.add(config, null, "Ways", List.of()));
    }

    @Test
    void aParameterOfItsListStartsAtTheGivenConstants(@TempDir Path root) throws IOException {
        ProjectConfig config = project(root);
        BotEnums.add(config, null, "TwoStepWay", List.of("TAP_YES", "SMS_CODE"));
        ValueGrammar grammar = PluginHost.grammar();

        Type form = SignatureNames.valueType("List<TwoStepWay>", () -> SignatureNames.botTypes(config, null));
        JavaValue starting = BotEnums.starting(config, null, form,
                "List.of(TwoStepWay.SMS_CODE, TwoStepWay.TAP_YES)", grammar).orElseThrow();

        assertTrue(JavaParameters.add(config, null, "Google", "twoStepWays", form, starting, "",
                Param.Changes.OUTSIDE_RUN, grammar).isPresent());
        String source = Files.readString(config.parametersPackageDir().resolve("bot").resolve("Google.java"));
        assertTrue(source.contains("public List<TwoStepWay> twoStepWays()"), source);
        assertTrue(source.contains("return List.of(TwoStepWay.SMS_CODE, TwoStepWay.TAP_YES);"), source);
    }

    /** A parameter of the bot's enum is set like any other: its row is editable, not "not a known value type". */
    @Test
    void aParameterOfItsListIsEditable(@TempDir Path root) throws IOException {
        ProjectConfig config = project(root);
        BotEnums.add(config, null, "TwoStepWay", List.of("TAP_YES", "SMS_CODE"));
        ValueGrammar grammar = PluginHost.grammar();
        Type form = SignatureNames.valueType("List<TwoStepWay>", () -> SignatureNames.botTypes(config, null));
        JavaParameters.add(config, null, "Google", "twoStepWays", form,
                BotEnums.starting(config, null, form, "List.of(TwoStepWay.TAP_YES)", grammar).orElseThrow(), "",
                Param.Changes.OUTSIDE_RUN, grammar).orElseThrow();

        JavaParameter row = JavaParameters.scan(config, null, grammar).stream()
                .filter(p -> p.name().equals("twoStepWays")).findFirst().orElseThrow();
        assertTrue(row.editable(), row.note());
    }

    @Test
    void anUnknownConstantDoesNotRead(@TempDir Path root) throws IOException {
        ProjectConfig config = project(root);
        BotEnums.add(config, null, "TwoStepWay", List.of("TAP_YES"));
        Type form = SignatureNames.valueType("List<TwoStepWay>", () -> SignatureNames.botTypes(config, null));

        assertTrue(BotEnums.starting(config, null, form, "List.of(TwoStepWay.EMAIL)", PluginHost.grammar())
                .isEmpty());
    }

    @Test
    void anotherEnumsConstantIsRefused(@TempDir Path root) throws IOException {
        ProjectConfig config = project(root);
        BotEnums.add(config, null, "TwoStepWay", List.of("TAP_YES"));
        BotEnums.add(config, null, "OtherWay", List.of("TAP_YES"));
        Type form = SignatureNames.valueType("List<TwoStepWay>", () -> SignatureNames.botTypes(config, null));

        assertTrue(BotEnums.starting(config, null, form, "List.of(OtherWay.TAP_YES)", PluginHost.grammar())
                .isEmpty());
    }

    /** The enum is a choice, no group: the Parameters window lists no heading for it, and it takes no parameter. */
    @Test
    void theEnumIsNoGroup(@TempDir Path root) throws IOException {
        ProjectConfig config = project(root);
        Path file = BotEnums.add(config, null, "TwoStepWay", List.of("TAP_YES"));
        String before = Files.readString(file);
        ValueGrammar grammar = PluginHost.grammar();

        assertTrue(JavaParameters.ownGroups(config).isEmpty(), JavaParameters.ownGroups(config).toString());
        assertTrue(JavaParameters.add(config, null, "TwoStepWay", "count", int.class, null, "",
                Param.Changes.OUTSIDE_RUN, grammar).isEmpty());
        assertEquals(before, Files.readString(file));
    }

    private static ProjectConfig project(Path root) throws IOException {
        ProjectConfig config = ProjectConfig.forProject("refbot", root);
        Files.createDirectories(config.mainPackageDir());
        return config;
    }
}
