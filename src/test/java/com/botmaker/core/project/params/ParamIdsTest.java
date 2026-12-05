// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.project.params;

import com.botmaker.bot.Coordinate;
import com.botmaker.bot.params.ParamKey;
import com.botmaker.java.grammar.SourceParser;
import com.botmaker.java.parse.JavaLevel;
import org.eclipse.jdt.core.dom.CompilationUnit;
import org.eclipse.jdt.core.dom.MethodDeclaration;
import org.eclipse.jdt.core.dom.TypeDeclaration;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A parameter's id read off the bot's source: its one mark, owned by the bot or by a plugin. */
class ParamIdsTest {

    private static final Coordinate BOT = Coordinate.of("com.example", "farm");
    private static final Coordinate SDK = Coordinate.of("com.github.BotMakerDev", "botmaker-sdk");

    private static final CompilationUnit MARKER = SourceParser.parse(JavaLevel.LATEST, """
            package com.example.params.bot;

            import com.botmaker.bot.params.Param;

            @Param.Marker
            public @interface FarmParam {
                Id value();

                enum Id { ACCOUNT, GOLD }
            }
            """);

    private static CompilationUnit group(String body) {
        return SourceParser.parse(JavaLevel.LATEST, """
                package com.example.params.bot;

                import com.botmaker.bot.params.Param;
                import com.botmaker.sdk.api.SdkValue;

                @Param
                public class Farm {
                %s
                }
                """.formatted(body));
    }

    private static Map<String, Coordinate> plugins() {
        return Map.of("com.botmaker.sdk.api.SdkValue", SDK);
    }

    private static ParamIds.Owners owners(CompilationUnit... units) {
        return new ParamIds.Owners(BOT, ParamIds.botMarkers(List.of(units)), plugins());
    }

    private static MethodDeclaration method(CompilationUnit unit, String name) {
        for (MethodDeclaration method : ((TypeDeclaration) unit.types().getFirst()).getMethods()) {
            if (method.getName().getIdentifier().equals(name)) return method;
        }
        throw new AssertionError(name);
    }

    @Test
    void theBotsMarkerIsFoundByItsMetaAnnotation() {
        assertEquals(Set.of("com.example.params.bot.FarmParam"), ParamIds.botMarkers(List.of(MARKER)));
    }

    @Test
    void aBotMarkIsOwnedByTheBotAndAPluginMarkByThePlugin() {
        CompilationUnit farm = group("""
                    @FarmParam(FarmParam.Id.ACCOUNT)
                    public String account() { return ""; }

                    @SdkValue(SdkValue.Id.SETTINGS)
                    public int settings() { return 1; }
                """);
        ParamIds.Owners owners = owners(MARKER, farm);
        assertEquals(Optional.of(new ParamKey(BOT, "ACCOUNT")), ParamIds.keyOf(method(farm, "account"), owners));
        assertEquals(Optional.of(new ParamKey(SDK, "SETTINGS")), ParamIds.keyOf(method(farm, "settings"), owners));
        assertEquals(List.of(), ParamIds.check(List.of(MARKER, farm), owners));
    }

    @Test
    void anUnmarkedTwiceMarkedOrRepeatedIdIsRefused() {
        CompilationUnit farm = group("""
                    public String account() { return ""; }

                    @FarmParam(FarmParam.Id.GOLD)
                    @SdkValue(SdkValue.Id.SETTINGS)
                    public int gold() { return 1; }

                    @FarmParam(value = FarmParam.Id.ACCOUNT)
                    public String login() { return ""; }

                    @FarmParam(FarmParam.Id.ACCOUNT)
                    public String user() { return ""; }
                """);
        List<ParamIds.Refusal> refusals = ParamIds.check(List.of(MARKER, farm), owners(MARKER, farm));
        assertEquals(List.of(ParamIds.Kind.UNMARKED, ParamIds.Kind.TWO_MARKS, ParamIds.Kind.SAME_ID),
                refusals.stream().map(ParamIds.Refusal::kind).toList());
        assertEquals(List.of("account", "gold", "user"), refusals.stream().map(ParamIds.Refusal::method).toList());
        assertEquals(Optional.empty(), ParamIds.keyOf(method(farm, "gold"), owners(MARKER, farm)));
    }

    /** A library-bot's marker owns its ids in every bot that links it: the library's coordinate, never the bot's. */
    @Test
    void libraryMarkerOwnsIds() {
        Coordinate library = Coordinate.of("com.example", "market");
        CompilationUnit marker = SourceParser.parse(JavaLevel.LATEST, """
                package com.market.params.bot;

                import com.botmaker.bot.params.Param;

                @Param.Marker
                public @interface MarketParam {
                    Id value();

                    enum Id { PRICE }
                }
                """);
        CompilationUnit prices = SourceParser.parse(JavaLevel.LATEST, """
                package com.market.params.bot;

                import com.botmaker.bot.params.Param;

                @Param
                public class Prices {
                    @MarketParam(MarketParam.Id.PRICE)
                    public static int price() { return 0; }
                }
                """);
        Coordinate quests = Coordinate.of("com.example", "quests");
        ParamIds.Owners farm = owners(MARKER).withLibrary(library, List.of(marker, prices));
        ParamIds.Owners other = new ParamIds.Owners(quests, Set.of(), plugins())
                .withLibrary(library, List.of(marker, prices));

        ParamKey price = new ParamKey(library, "PRICE");
        assertEquals(Optional.of(price), ParamIds.keyOf(method(prices, "price"), farm));
        assertEquals(Optional.of(price), ParamIds.keyOf(method(prices, "price"), other), "one id in both bots");
        CompilationUnit own = group("""
                    @FarmParam(FarmParam.Id.GOLD)
                    public int gold() { return 1; }
                """);
        assertEquals(Optional.of(new ParamKey(BOT, "GOLD")), ParamIds.keyOf(method(own, "gold"), farm),
                "the bot's own marker stays the bot's");
    }

    @Test
    void aBotWhoseCoordinateIsAPluginsIsRefused() {
        CompilationUnit farm = group("");
        ParamIds.Owners owners = new ParamIds.Owners(SDK, Set.of(), plugins());
        List<ParamIds.Refusal> refusals = ParamIds.check(List.of(farm), owners);
        assertEquals(1, refusals.size());
        assertEquals(ParamIds.Kind.PLUGIN_COORDINATE, refusals.getFirst().kind());
        assertTrue(refusals.getFirst().words().contains(SDK.toString()), refusals.getFirst().words());
    }
}
