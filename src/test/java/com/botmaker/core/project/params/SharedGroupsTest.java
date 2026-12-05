// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.project.params;

import com.botmaker.bot.Coordinate;
import com.botmaker.bot.params.ParamKey;
import com.botmaker.core.project.vcs.ProjectVcs;
import com.botmaker.core.run.values.BotValues;
import com.botmaker.java.grammar.JavaValue;
import com.botmaker.java.grammar.SourceParser;
import com.botmaker.java.grammar.TypeShape;
import com.botmaker.java.parse.JavaLevel;
import org.eclipse.jdt.core.dom.CompilationUnit;
import org.eclipse.jdt.core.dom.MethodDeclaration;
import org.eclipse.jdt.core.dom.TypeDeclaration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Shared plugin parameters (plan {@code 2026-12-04-params-variants.md} phase 6): a top bot and the bots it calls share
 * a plugin's parameter by its key and its type's shape, and one edit writes each of them in the top's project.
 */
class SharedGroupsTest {

    private static final Coordinate SDK = Coordinate.of("com.example", "sdk");
    private static final Coordinate FARM = Coordinate.of("com.farm", "farm");
    private static final Coordinate SIGN_IN = Coordinate.of("com.signin", "sign-in");
    private static final Coordinate SIGN_OUT = Coordinate.of("com.signout", "sign-out");
    private static final ParamKey DELAY = new ParamKey(SDK, "DELAY");
    private static final TypeShape INT = new TypeShape.Named("int");
    private static final TypeShape MODE = new TypeShape.OfEnum("com.example.sdk.Mode",
            new TreeSet<>(List.of("FAST", "SLOW")));
    private static final TypeShape MODE_WIDER = new TypeShape.OfEnum("com.example.sdk.Mode",
            new TreeSet<>(List.of("FAST", "SLOW", "IDLE")));

    @TempDir
    Path config;

    @Test
    void groupsByPluginIdShape() {
        BotValues farm = BotValues.of(config, FARM);
        List<SharedGroups.Group> groups = SharedGroups.of(List.of(bot(farm, FARM, "5", INT),
                bot(farm.calls(SIGN_IN), SIGN_IN, "5", INT), bot(farm.calls(SIGN_OUT), SIGN_OUT, "5", INT)));

        assertEquals(1, groups.size());
        assertEquals(DELAY, groups.getFirst().key());
        assertEquals(List.of(FARM, SIGN_IN, SIGN_OUT),
                groups.getFirst().members().stream().map(SharedGroups.Member::bot).toList());
    }

    @Test
    void otherShapeSplits() {
        BotValues farm = BotValues.of(config, FARM);
        List<SharedGroups.Group> groups = SharedGroups.of(List.of(bot(farm, FARM, "Mode.FAST", MODE),
                bot(farm.calls(SIGN_IN), SIGN_IN, "Mode.FAST", MODE),
                bot(farm.calls(SIGN_OUT), SIGN_OUT, "Mode.FAST", MODE_WIDER)));

        assertEquals(2, groups.size(), "a constant more in one plugin version is another card");
        assertEquals(List.of(FARM, SIGN_IN), groups.get(0).members().stream().map(SharedGroups.Member::bot).toList());
        assertEquals(List.of(SIGN_OUT), groups.get(1).members().stream().map(SharedGroups.Member::bot).toList());
        assertEquals(DELAY, groups.get(1).key());
    }

    @Test
    void mixedWhenBodiesDiffer() {
        BotValues farm = BotValues.of(config, FARM);
        SharedGroups.Bot top = bot(farm, FARM, "5", INT);
        SharedGroups.Bot signIn = bot(farm.calls(SIGN_IN), SIGN_IN, "5", INT);
        assertFalse(SharedGroups.of(List.of(top, signIn)).getFirst().mixed(), "both on the default 5");

        SharedGroups.Member called = SharedGroups.of(List.of(top, signIn)).getFirst().of(SIGN_IN).orElseThrow();
        assertEquals(Optional.empty(), called.values().write(called.declared(), "7", "Set delay"));
        assertTrue(SharedGroups.of(List.of(top, signIn)).getFirst().mixed(), "7 and 5");

        assertTrue(SharedGroups.of(List.of(top, bot(farm.calls(SIGN_IN), SIGN_IN, "8", INT))).getFirst().mixed(),
                "two authors' defaults differ too");
    }

    @Test
    void editWritesNInOneCommit() throws IOException {
        BotValues farm = BotValues.of(config, FARM);
        List<SharedGroups.Bot> bots = List.of(bot(farm, FARM, "5", INT), bot(farm.calls(SIGN_IN), SIGN_IN, "5", INT),
                bot(farm.calls(SIGN_OUT), SIGN_OUT, "5", INT));
        assertEquals(Optional.empty(), farm.write(bots.getFirst().declared().parameters().getFirst(), "6", "first"));
        int before = new ProjectVcs(farm.folder()).history().size();

        SharedGroups.Group group = SharedGroups.of(bots).getFirst();
        assertEquals(Optional.empty(), group.set(JavaValue.parse("9").orElseThrow(), "Set delay for 3 bots"));

        assertEquals(before + 1, new ProjectVcs(farm.folder()).history().size(), "one commit");
        assertEquals(Optional.of("9"), farm.body(DELAY));
        assertEquals(Optional.of("9"), farm.calls(SIGN_IN).body(DELAY));
        assertEquals(Optional.of("9"), farm.calls(SIGN_OUT).body(DELAY));
        assertFalse(SharedGroups.of(bots).getFirst().mixed());

        farm.history().undo();
        assertEquals(Optional.of("6"), farm.body(DELAY), "one undo takes all three back");
        assertEquals(Optional.empty(), farm.calls(SIGN_IN).body(DELAY));
        assertEquals(Optional.empty(), farm.calls(SIGN_OUT).body(DELAY));
    }

    @Test
    void ownParametersNeverShared() {
        BotValues farm = BotValues.of(config, FARM);
        SharedGroups.Bot top = own(farm, FARM);
        SharedGroups.Bot called = own(farm.calls(SIGN_IN), SIGN_IN);

        assertEquals(List.of(), SharedGroups.of(List.of(top, called)), "each bot's GOLD is its own key");

        SharedGroups.Member gold = SharedGroups.own(called).getFirst();
        assertEquals(Optional.of("0"), gold.java(), "its author's default");
        assertEquals(Optional.empty(), gold.set("4", "Set gold"));
        assertEquals(Optional.of("4"), farm.calls(SIGN_IN).body(new ParamKey(SIGN_IN, "GOLD")));
        assertEquals(Optional.of("4"), SharedGroups.own(called).getFirst().java(), "kept for this bot alone");
        assertEquals(Optional.empty(), farm.body(new ParamKey(FARM, "GOLD")));
    }

    @Test
    void memberSetApartAndBack() {
        BotValues farm = BotValues.of(config, FARM);
        List<SharedGroups.Bot> bots = List.of(bot(farm, FARM, "5", INT), bot(farm.calls(SIGN_IN), SIGN_IN, "5", INT));
        SharedGroups.Member signIn = SharedGroups.of(bots).getFirst().of(SIGN_IN).orElseThrow();
        assertEquals(Optional.of("1.4"), signIn.pluginVersion());

        assertEquals(Optional.empty(), signIn.set("2", "Set apart"));
        assertTrue(SharedGroups.of(bots).getFirst().mixed());
        assertEquals(Optional.empty(), signIn.follow("Follow its author"));
        assertFalse(SharedGroups.of(bots).getFirst().mixed(), "back on the default 5");
    }

    @Test
    void newLinkSeededFromShared() {
        BotValues farm = BotValues.of(config, FARM);
        SharedGroups.Bot top = bot(farm, FARM, "5", INT);
        SharedGroups.Bot signIn = bot(farm.calls(SIGN_IN), SIGN_IN, "5", INT);
        SharedGroups.of(List.of(top, signIn)).getFirst().set(JavaValue.parse("9").orElseThrow(), "Set delay");

        SharedGroups.Bot joined = bot(farm.calls(SIGN_OUT), SIGN_OUT, "5", INT);
        assertEquals(Optional.empty(), SharedGroups.seed(SharedGroups.of(List.of(top, signIn, joined)), SIGN_OUT,
                "Linked sign-out"));
        assertEquals(Optional.of("9"), farm.calls(SIGN_OUT).body(DELAY), "the tree's one edit");

        Coordinate later = Coordinate.of("com.later", "later");
        SharedGroups.Member called = SharedGroups.of(List.of(top, signIn)).getFirst().of(SIGN_IN).orElseThrow();
        called.values().write(called.declared(), "3", "Set apart");
        SharedGroups.Bot other = bot(farm.calls(later), later, "5", INT);
        SharedGroups.seed(SharedGroups.of(List.of(top, signIn, other)), later, "Linked later");
        assertEquals(Optional.empty(), farm.calls(later).body(DELAY), "set apart: it follows its author");
    }

    @Test
    void pluginVersionFromRepositoryLayout() {
        Coordinate sdk = Coordinate.of("com.github.BotMakerDev", "botmaker-sdk");
        assertEquals(Optional.of("1.2.0"), SharedGroups.repositoryVersion(
                Path.of("/m2/com/github/BotMakerDev/botmaker-sdk/1.2.0/botmaker-sdk-1.2.0.jar"), sdk));
        assertEquals(Optional.empty(), SharedGroups.repositoryVersion(
                Path.of("/src/botmaker-sdk/target/botmaker-sdk-1.3.0-SNAPSHOT.jar"), sdk), "a module's own build");
    }

    /** {@code bot}'s one group, holding the SDK's {@code DELAY}, its default {@code body}, its type as {@code shape}. */
    private static SharedGroups.Bot bot(BotValues values, Coordinate bot, String body, TypeShape shape) {
        String type = shape instanceof TypeShape.OfEnum ? "Mode" : "int";
        CompilationUnit group = SourceParser.parse(JavaLevel.LATEST, """
                package %s.params.sdk;

                import com.botmaker.bot.params.Param;
                import com.example.sdk.Mode;
                import com.example.sdk.SdkValue;

                @Param
                public class Running {
                    @SdkValue(SdkValue.Id.DELAY)
                    public static %s delay() { return %s; }
                }
                """.formatted(bot.groupId(), type, body));
        ParamIds.Owners owners = new ParamIds.Owners(bot, Set.of(), Map.of("com.example.sdk.SdkValue", SDK));
        BotMarks.Declared declared = declared(group, owners);
        return new SharedGroups.Bot(bot, "1.0", declared, Map.of(DELAY, shape), values, Map.of(SDK, "1.4"));
    }

    /** {@code bot}'s own {@code GOLD}, its marker its own; shaped as if foreign, which must not share it. */
    private static SharedGroups.Bot own(BotValues values, Coordinate bot) {
        CompilationUnit marker = SourceParser.parse(JavaLevel.LATEST, """
                package %s.params.bot;

                import com.botmaker.bot.params.Param;

                @Param.Marker
                public @interface Own {
                    Id value();

                    enum Id { GOLD }
                }
                """.formatted(bot.groupId()));
        CompilationUnit group = SourceParser.parse(JavaLevel.LATEST, """
                package %s.params.bot;

                import com.botmaker.bot.params.Param;

                @Param
                public class Seen {
                    @Own(Own.Id.GOLD)
                    public static int gold() { return 0; }
                }
                """.formatted(bot.groupId()));
        ParamIds.Owners owners = new ParamIds.Owners(bot, ParamIds.botMarkers(List.of(marker)), Map.of());
        return new SharedGroups.Bot(bot, "1.0", declared(group, owners),
                Map.of(new ParamKey(bot, "GOLD"), INT), values, Map.of());
    }

    private static BotMarks.Declared declared(CompilationUnit group, ParamIds.Owners owners) {
        List<ParamDeclaration> out = new ArrayList<>();
        TypeDeclaration type = (TypeDeclaration) group.types().getFirst();
        for (MethodDeclaration method : type.getMethods()) {
            ParamIds.Mark mark = ParamIds.marks(method, owners).getFirst();
            out.add(new ParamDeclaration(mark.key(), mark.marker(), GroupName.of(type), method));
        }
        return new BotMarks.Declared(out, Map.of());
    }
}
