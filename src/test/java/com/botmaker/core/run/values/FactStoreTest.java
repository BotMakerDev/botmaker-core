// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run.values;

import com.botmaker.bot.Coordinate;
import com.botmaker.bot.params.ParamKey;
import com.botmaker.core.project.params.BotMarks;
import com.botmaker.core.project.params.GroupName;
import com.botmaker.core.project.params.ParamDeclaration;
import com.botmaker.core.project.params.ParamIds;
import com.botmaker.java.grammar.SourceParser;
import com.botmaker.java.parse.JavaLevel;
import org.eclipse.jdt.core.dom.CompilationUnit;
import org.eclipse.jdt.core.dom.MethodDeclaration;
import org.eclipse.jdt.core.dom.TypeDeclaration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Facts shared across bots (plan {@code 2026-12-04-params-variants.md} phase 5h): a library-bot's facts are kept under
 * its coordinate, whichever bot read them, a bot's own under its own, and the newest version of the library that asked
 * serves and repairs its store.
 */
class FactStoreTest {

    private static final Coordinate MARKET = Coordinate.of("com.example", "market");
    private static final Coordinate FARM = Coordinate.of("com.example", "farm");
    private static final Coordinate QUESTS = Coordinate.of("com.example", "quests");
    private static final List<String> PACKAGE = List.of("com", "market", "params", "bot");
    private static final GroupName PRICES = new GroupName(PACKAGE, "Prices");
    private static final String FOLDER = "a".repeat(24);
    private static final Instant READ = Instant.parse("2026-12-05T10:00:00Z");

    private static final CompilationUnit MARKER = SourceParser.parse(JavaLevel.LATEST, """
            package com.market.params.bot;

            import com.botmaker.bot.params.Param;

            @Param.Marker
            public @interface MarketParam {
                Id value();

                enum Id { PRICE, STOCK }
            }
            """);

    @TempDir
    Path config;

    @Test
    void twoBotsOneLibraryShare() {
        BotMarks.Declared farm = declared(FARM, "int price() { return 0; }");
        BotMarks.Declared quests = declared(QUESTS, "int price() { return 0; }");
        ParamKey price = new ParamKey(MARKET, "PRICE");
        assertEquals(farm.keys(), quests.keys(), "one id in both bots");

        FactScope scope = new FactScope(MARKET, FOLDER, false);
        assertEquals(Optional.empty(), FactStore.of(config, MARKET).at(Optional.of("1.0"))
                .keep(scope, farm.of(price).orElseThrow(), "12", READ));

        Map<ParamKey, FactStore.Fact> read = FactStore.of(config, MARKET).at(Optional.of("1.0"))
                .facts(FOLDER, quests);
        assertEquals(new FactStore.Fact("12", READ), read.get(price), "Quests reads what Farm kept");
    }

    @Test
    void ownFactsStayApart() {
        BotMarks.Declared farm = declaredOwn(FARM);
        BotMarks.Declared quests = declaredOwn(QUESTS);
        ParamKey farmGold = new ParamKey(FARM, "GOLD");

        assertEquals(Optional.empty(), FactStore.of(config, FARM)
                .keep(new FactScope(FARM, FOLDER, false), farm.of(farmGold).orElseThrow(), "5", READ));

        assertEquals(Map.of(), FactStore.of(config, QUESTS).facts(FOLDER, quests), "the same scope, another bot");
        assertTrue(Files.isDirectory(FactStore.folder(config, FARM).resolve(FOLDER)));
        assertTrue(Files.notExists(FactStore.folder(config, QUESTS)));
    }

    @Test
    void newestVersionRepairs() {
        ParamKey price = new ParamKey(MARKET, "PRICE");
        ParamKey stock = new ParamKey(MARKET, "STOCK");
        FactScope scope = new FactScope(MARKET, FOLDER, false);
        BotMarks.Declared v1 = declared(FARM, "int price() { return 0; }");
        BotMarks.Declared v2 = declared(QUESTS, """
                long price() { return 0; }

                    @MarketParam(MarketParam.Id.STOCK)
                    public static int stock() { return 0; }""");
        FactStore old = FactStore.of(config, MARKET).at(Optional.of("1.2"));
        FactStore newest = FactStore.of(config, MARKET).at(Optional.of("1.3"));
        assertEquals(Optional.empty(), old.keep(scope, v1.of(price).orElseThrow(), "12", READ));

        assertEquals(Map.of(), newest.facts(FOLDER, v2), "1.3 reshaped the price: its reading of 1.2 is dropped");
        assertEquals(Map.of(), old.facts(FOLDER, v1), "and gone from the store, not only from 1.3's reading");
        assertEquals("1.3", read(FactStore.folder(config, MARKET).resolve(FactStore.NEWEST)));

        assertEquals(Optional.empty(), newest.keep(scope, v2.of(price).orElseThrow(), "40L", READ));
        assertEquals(Optional.empty(), newest.keep(scope, v2.of(stock).orElseThrow(), "3", READ));
        Optional<String> refused = old.keep(scope, v1.of(price).orElseThrow(), "13", READ.plusSeconds(1));
        assertTrue(refused.isPresent() && refused.get().contains("newer version"), refused.toString());

        assertEquals(Set.of(), old.facts(FOLDER, v1).keySet(), "1.2 reads no price of another type");
        assertEquals(Set.of(price, stock), newest.facts(FOLDER, v2).keySet(), "and repairs nothing of 1.3's");
        newest.facts(FOLDER, declared(QUESTS, "long price() { return 0; }"));
        assertEquals(Set.of(price, stock), newest.facts(FOLDER, v2).keySet(),
                "1.3 half read (a library mid-edit) at its own version repairs nothing");
    }

    /** {@code bot}'s declarations of the market library's {@code Prices}, its one fact {@code price} as given. */
    private static BotMarks.Declared declared(Coordinate bot, String price) {
        CompilationUnit prices = SourceParser.parse(JavaLevel.LATEST, """
                package com.market.params.bot;

                import com.botmaker.bot.params.Param;

                @Param
                public class Prices {
                    @MarketParam(MarketParam.Id.PRICE)
                    public static %s
                }
                """.formatted(price));
        ParamIds.Owners owners = new ParamIds.Owners(bot, Set.of(), Map.of()).withLibrary(MARKET,
                List.of(MARKER, prices));
        List<ParamDeclaration> out = new ArrayList<>();
        for (MethodDeclaration method : ((TypeDeclaration) prices.types().getFirst()).getMethods()) {
            ParamIds.Mark mark = ParamIds.marks(method, owners).getFirst();
            out.add(new ParamDeclaration(mark.key(), mark.marker(), PRICES, method));
        }
        return new BotMarks.Declared(out, Map.of());
    }

    /** {@code bot}'s own fact {@code gold}, its marker its own. */
    private static BotMarks.Declared declaredOwn(Coordinate bot) {
        CompilationUnit marker = SourceParser.parse(JavaLevel.LATEST, """
                package com.own.params.bot;

                import com.botmaker.bot.params.Param;

                @Param.Marker
                public @interface Own {
                    Id value();

                    enum Id { GOLD }
                }
                """);
        CompilationUnit seen = SourceParser.parse(JavaLevel.LATEST, """
                package com.own.params.bot;

                import com.botmaker.bot.params.Param;

                @Param
                public class Seen {
                    @Own(Own.Id.GOLD)
                    public static int gold() { return 0; }
                }
                """);
        ParamIds.Owners owners = new ParamIds.Owners(bot, ParamIds.botMarkers(List.of(marker)), Map.of());
        MethodDeclaration gold = ((TypeDeclaration) seen.types().getFirst()).getMethods()[0];
        ParamIds.Mark mark = ParamIds.marks(gold, owners).getFirst();
        return new BotMarks.Declared(List.of(new ParamDeclaration(mark.key(), mark.marker(),
                new GroupName(List.of("com", "own", "params", "bot"), "Seen"), gold)), Map.of());
    }

    private static String read(Path file) {
        try {
            return Files.readString(file).strip();
        } catch (IOException e) {
            throw new AssertionError(e);
        }
    }
}
