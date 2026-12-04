// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.project.params;

import com.botmaker.java.grammar.SourceParser;
import com.botmaker.java.parse.JavaLevel;
import org.eclipse.jdt.core.dom.CompilationUnit;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The bot's parameter marker as source: written, given constants, a constant renamed with its rule. */
class BotMarkerTest {

    private static final String PKG = "com.example.params.bot";

    @Test
    void markerNameAvoidsPluginClash() {
        assertEquals("FarmParam", BotMarker.nameFor("Farm", Set.of()));
        assertEquals("FarmBotParam", BotMarker.nameFor("Farm", Set.of("FarmParam")));
        assertEquals("FarmBotParam2", BotMarker.nameFor("Farm", Set.of("FarmParam", "FarmBotParam")));
    }

    @Test
    void aConstantIsTheMethodInUpperSnakeMadeUnique() {
        assertEquals("GOOGLE_ACCOUNT", BotMarker.constantFor("googleAccount", Set.of()));
        assertEquals("GOLD_2", BotMarker.constantFor("gold", Set.of("GOLD")));
    }

    @Test
    void aWrittenMarkerIsOneTheIdsReadAndTakesConstants() {
        String source = BotMarker.withConstants(BotMarker.source(PKG, "FarmParam"), "FarmParam",
                List.of("ACCOUNT", "GOLD"));

        CompilationUnit unit = SourceParser.parse(JavaLevel.LATEST, source);
        assertEquals(Set.of(PKG + ".FarmParam"), ParamIds.botMarkers(List.of(unit)), source);
        assertEquals(Optional.of("FarmParam"), BotMarker.declaredIn(unit));
        assertEquals(Set.of("ACCOUNT", "GOLD"), BotMarker.constants(source, "FarmParam"));
        assertTrue(source.contains("@Retention(RetentionPolicy.RUNTIME)") && source.contains("Id value();"), source);
        assertEquals(source, BotMarker.withConstants(source, "FarmParam", List.of("GOLD")), "kept, not added twice");
    }

    @Test
    void constantRenameWritesRule() {
        String source = BotMarker.withConstants(BotMarker.source(PKG, "FarmParam"), "FarmParam",
                List.of("ACCOUNT", "GOLD"));

        String renamed = BotMarker.renamedConstant(source, "FarmParam", "GOLD", "COINS");

        assertEquals(Set.of("ACCOUNT", "COINS"), BotMarker.constants(renamed, "FarmParam"));
        String flat = renamed.replaceAll("\\s+", " ");
        assertTrue(flat.contains("import com.botmaker.plugin.api.meta.Migrate;"), renamed);
        assertTrue(flat.contains("@Migrate(value = Id.class, kind = Migrate.Kind.FIELD) static Id GOLD() { return Id.COINS; }"),
                renamed);
        CompilationUnit unit = SourceParser.parse(JavaLevel.LATEST, renamed);
        assertTrue(unit.getProblems().length == 0, renamed);

        String twice = BotMarker.renamedConstant(renamed, "FarmParam", "COINS", "MONEY").replaceAll("\\s+", " ");
        assertTrue(twice.contains("static Id GOLD() { return Id.MONEY; }"), "an earlier rule follows: " + twice);
        assertTrue(twice.contains("static Id COINS() { return Id.MONEY; }"), twice);
        assertEquals(source, BotMarker.renamedConstant(source, "FarmParam", "GOLD", "ACCOUNT"), "a taken name");
    }

    @Test
    void aParameterIsMarkedAndItsMarkRenamed() {
        String group = """
                package com.example.params.bot;

                import com.botmaker.bot.params.Param;

                @Param
                public class Farm {
                    @Param.Shown(description = "Gold")
                    public int gold() { return 0; }
                }
                """;

        String marked = BotMarker.marked(group, "Farm", "gold", PKG + ".FarmParam", "GOLD");

        assertTrue(marked.contains("@Param.Shown(description = \"Gold\")\n    @FarmParam(FarmParam.Id.GOLD)\n    public int gold()"),
                marked);
        assertTrue(!marked.contains("import com.example.params.bot.FarmParam;"), "same package: " + marked);
        String other = BotMarker.marked(group.replace("package com.example.params.bot;", "package com.example.params.g;"),
                "Farm", "gold", PKG + ".FarmParam", "GOLD");
        assertTrue(other.contains("import com.example.params.bot.FarmParam;"), other);
        assertTrue(BotMarker.remarked(marked, "FarmParam", "GOLD", "COINS").contains("@FarmParam(FarmParam.Id.COINS)"));
    }
}
