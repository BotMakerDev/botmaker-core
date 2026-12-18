// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.project.params;

import com.botmaker.core.TestSources;
import com.botmaker.java.index.BotIndex;
import com.botmaker.java.index.ChoiceReader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A choice and a facts mark written by the assistant's params tool read back as the run reads them (2026-12-18). */
class ChoiceEditsTest {

    private static final String SIGN_IN = """
            package com.refbot.params.bot;

            import com.botmaker.bot.params.Param;
            import java.util.List;

            @Param
            public class SignIn {
                @Param.Shown(changes = Param.Changes.DURING_RUN)
                public List<String> codeDevices() { return List.of(); }
            }
            """;

    private static final String SEEN = """
            package com.refbot.params.bot;

            import com.botmaker.bot.params.Param;
            import java.util.List;

            @Param
            public class Seen {
                @Param.Shown(changes = Param.Changes.DURING_RUN)
                public List<String> devices() { return List.of(); }
            }
            """;

    @Test
    void aChoicePutReadsBackRankingItsParameterFromItsFact(@TempDir Path root) {
        String seen = JavaParameters.withFacts(SEEN, "Seen");
        assertTrue(seen.contains("@Facts"), seen);
        assertEquals(seen, JavaParameters.withFacts(seen, "Seen"), "marked once");

        String offered = ChoiceEdits.put(ChoiceEdits.emptyClass("com.refbot.params.bot", "Offered"),
                new ChoiceEdits.Shape("Offered", "devices", String.class, "Seen", "devices", "SignIn",
                        "codeDevices"));
        assertTrue(offered.contains("Choice.from(Seen::devices).ranks(SignIn::codeDevices)"), offered);

        List<ChoiceReader.Reading> read = read(root, seen, offered);
        assertEquals(1, read.size());
        assertTrue(read.getFirst().reads(), read.getFirst().problem());
        assertEquals("com.refbot.params.bot.SignIn", read.getFirst().ranks().orElseThrow().owner());
    }

    @Test
    void aSecondPutReplacesTheChoiceOfThatName() {
        ChoiceEdits.Shape shape = new ChoiceEdits.Shape("Offered", "devices", String.class, "Seen", "devices",
                "SignIn", "codeDevices");
        String once = ChoiceEdits.put(ChoiceEdits.emptyClass("com.refbot.params.bot", "Offered"), shape);
        String twice = ChoiceEdits.put(once, shape);
        assertEquals(once.indexOf("devices()"), twice.indexOf("devices()"));
        assertEquals(once.lastIndexOf("devices()"), twice.lastIndexOf("devices()"), twice);
    }

    @Test
    void aChoicesClassOrAMarkerIsNoGroupOfTheParametersWindow(@TempDir Path root) throws Exception {
        Path choices = Files.writeString(root.resolve("Offered.java"),
                ChoiceEdits.emptyClass("com.refbot.params.bot", "Offered"));
        Path marker = Files.writeString(root.resolve("BotParam.java"),
                "package com.refbot.params.bot;\npublic @interface BotParam {}\n");
        Path group = Files.writeString(root.resolve("SignIn.java"), SIGN_IN);

        assertFalse(JavaParameters.holdsGroup(choices));
        assertFalse(JavaParameters.holdsGroup(marker));
        assertTrue(JavaParameters.holdsGroup(group));
        Path withEnum = Files.writeString(root.resolve("Farm.java"), "package com.refbot.params.bot;\n"
                + "@com.botmaker.bot.params.Param public class Farm { }\nenum Crop { WHEAT }\n");
        assertTrue(JavaParameters.holdsGroup(withEnum), "an enum beside the group decides nothing");
    }

    private static List<ChoiceReader.Reading> read(Path root, String seen, String offered) {
        Map<Path, String> sources = new LinkedHashMap<>();
        sources.put(root.resolve("com/refbot/params/bot/SignIn.java"), SIGN_IN);
        sources.put(root.resolve("com/refbot/params/bot/Seen.java"), seen);
        sources.put(root.resolve("com/refbot/params/bot/Offered.java"), offered);
        BotIndex index = BotIndex.uncached(sources, TestSources.contractAndBotApi(), root);
        return index.read(units -> {
            List<ChoiceReader.Reading> out = new ArrayList<>();
            units.forEach((file, unit) -> out.addAll(ChoiceReader.read(unit, index.sources().get(file))));
            return out;
        });
    }
}
