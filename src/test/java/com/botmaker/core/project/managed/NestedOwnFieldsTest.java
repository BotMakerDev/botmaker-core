// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.project.managed;

import com.botmaker.core.TestImports;

import com.botmaker.java.grammar.JavaValue;
import com.botmaker.java.grammar.ValueGrammar;
import com.botmaker.java.parse.BotParser;
import org.eclipse.jdt.core.dom.TypeDeclaration;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A field of a nested class naming another field of the same class's instance is written bare: {@code
 * Screens.HOME.ore} in {@code Home}'s own initialiser reads {@code HOME} while it is still being built, null
 * (2026-11-29, GoogleSignIn's {@code signIn = Do.press(Screens.GOOGLE_SERVICES.accept)} failed its class's init).
 */
class NestedOwnFieldsTest {

    private static final String SCREENS = """
            package com.bot;

            public final class Screens {

                public static final class Home {
                    public final String ore = "ore";
                }

                public static final Home HOME = new Home();

                public static final class Shop {
                    public final String buy = "buy";
                }

                public static final Shop SHOP = new Shop();
            }
            """;

    @Test
    void aNewFieldNamesItsOwnClassesFieldsBare() {
        String added = NestedClasses.addedField(SCREENS, "Screens", "HOME", "take", String.class,
                JavaValue.parse("String.join(Screens.HOME.ore, Screens.SHOP.buy)").orElseThrow());
        assertTrue(added.contains("take = String.join(ore, Screens.SHOP.buy)"), added);
        assertFalse(added.contains("Screens.HOME.ore"), added);
    }

    /** What was written bare is read qualified: no reader knows which class a bare name was written in. */
    @Test
    void aFieldsBareNamesAreReadQualified() {
        String source = SCREENS.replace("public final String buy = \"buy\";",
                "public final String buy = \"buy\";\n"
                        + "public final String both = String.join(buy, buy.trim(), Screens.HOME.ore);");
        TypeDeclaration screens = (TypeDeclaration) ManagedSets.topLevel(BotParser.syntax(source), "Screens");
        List<String> read = NestedClasses.of(null, source, screens, ValueGrammar.empty(), null).stream()
                .flatMap(nested -> nested.fields().stream())
                .map(ManagedSets.Member::initializer)
                .toList();

        assertEquals(List.of("\"ore\"", "\"buy\"",
                "String.join(Screens.SHOP.buy,Screens.SHOP.buy.trim(),Screens.HOME.ore)"), read);
    }

    @Test
    void aSetInitialiserNamesItsOwnClassesFieldsBare() {
        String set = NestedClasses.fieldSet(SCREENS, "Screens", "SHOP", "buy",
                JavaValue.parse("Screens.SHOP.buy.trim()").orElseThrow());
        assertTrue(set.contains("buy = buy.trim()"), set);
    }

    /**
     * A class the value imports under a name one of the holder's classes has is written in full (2026-12-01:
     * GoogleSignOut's {@code Account} screen hid the SDK's {@code Account}, and {@code Account::login} named the screen).
     */
    @Test
    void aNameAHoldersClassHidesIsWrittenInFull() {
        String source = SCREENS.replace("class Shop", "class Account").replace("Shop SHOP = new Shop()",
                "Account ACCOUNT = new Account()");
        JavaValue value = JavaValue.parse("String.valueOf(Account::login)").orElseThrow();
        String set = NestedClasses.fieldSet(source, "Screens", "HOME", "ore", new JavaValue(value.node(),
                TestImports.nodes("com.botmaker.sdk.api.signin.Account"), value.source()));
        assertTrue(set.contains("ore = String.valueOf(com.botmaker.sdk.api.signin.Account::login)"), set);
        assertFalse(set.contains("import com.botmaker.sdk.api.signin.Account;"), set);
    }
}
