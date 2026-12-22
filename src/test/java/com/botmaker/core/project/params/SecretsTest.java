// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.project.params;

import com.botmaker.bot.secrets.Secret;
import com.botmaker.java.grammar.JavaValue;
import com.botmaker.java.grammar.ValueGrammar;
import com.botmaker.java.grammar.ValueTypes;
import com.botmaker.plugin.api.value.ComponentType;
import com.botmaker.plugin.api.value.PluginType;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Type;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A secret is found wherever a type holds one: a phone is never shown an editor of it. */
class SecretsTest {

    /** A plugin's own type with a list of secrets, which its component type names as {@code List} alone. */
    public record Vault(String name, List<Secret> keys) {}

    /** A plugin's own type with none. */
    public record Spot(String name, int x) {}

    public interface Way {}

    /** A plugin's own type written by two factories, the first of which takes no secret. */
    public record Entry(String user, Secret key) implements Way {
        public static Entry guest(String user) {
            return new Entry(user, null);
        }

        public static Entry of(String user, Secret key) {
            return new Entry(user, key);
        }
    }

    private static final String BOT = """
            package com.example.bot;

            import com.botmaker.bot.secrets.Secret;
            import java.util.List;

            public record Login(String user, Secret key) {}
            record Team(List<Login> members, Team parent) {}
            record Point(int x, Point next) {}
            """;

    private static final ValueGrammar GRAMMAR = ValueGrammar.of(
            List.of(PluginType.value(String.class).fresh(() -> "").editor(() -> null).writtenAsLiteral()),
            List.of(ComponentType.part(Vault.class).writtenAsRecord(), ComponentType.part(Spot.class).writtenAsRecord(),
                    ComponentType.part(Entry.class).writtenAs(Entry::guest),
                    ComponentType.part(Entry.class).writtenAs(Entry::of)));

    private static final BotRecords RECORDS = BotRecords.of(GRAMMAR, List.of(BOT));

    private static boolean held(Type type) {
        return Secrets.in(type, RECORDS, GRAMMAR);
    }

    private static Type bot(String name) {
        return new ValueTypes.BotClass("com.example.bot." + name, List.of());
    }

    @Test
    void aSecretIsFoundAtAnyDepth() {
        assertTrue(held(Secret.class));
        assertTrue(held(Secret[].class));
        assertTrue(held(ValueTypes.listOf(Secret.class)));
        assertTrue(held(ValueTypes.mapOf(String.class, ValueTypes.listOf(Secret.class))));
        assertTrue(held(Vault.class), "in a list of a plugin's own type");
        assertTrue(held(Entry.class), "in a factory that is not the first");
        assertTrue(held(Way.class), "in a type a place of this one takes");
        assertTrue(held(bot("Login")), "in the bot's own record");
        assertTrue(held(ValueTypes.listOf(bot("Team"))), "in a record of a record of the bot's");
        assertTrue(held(new ValueTypes.Unknown("com.botmaker.bot.secrets.Secret")), "of a type that did not load");
        assertTrue(held(new ValueTypes.Unknown("List<Secret>")));
    }

    @Test
    void aTypeWithNoneHoldsNone() {
        assertFalse(held(String.class));
        assertFalse(held(Spot.class));
        assertFalse(held(bot("Point")), "a record of itself ends");
        assertFalse(held(ValueTypes.listOf(bot("Point"))));
        assertFalse(held(new ValueTypes.Unknown("SecretSanta")), "another type's name");
        assertFalse(held(null));
    }

    @Test
    void aValueNamesOneAsItIsWritten() {
        assertTrue(Secrets.named(JavaValue.parse("Secret.named(\"mail\")").orElseThrow().node()));
        assertFalse(Secrets.named(JavaValue.parse("\"Secret\"").orElseThrow().node()));
    }
}
