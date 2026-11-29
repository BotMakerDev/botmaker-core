// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.project.managed;

import com.botmaker.java.grammar.JavaValue;
import org.junit.jupiter.api.Test;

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

    @Test
    void aSetInitialiserNamesItsOwnClassesFieldsBare() {
        String set = NestedClasses.fieldSet(SCREENS, "Screens", "SHOP", "buy",
                JavaValue.parse("Screens.SHOP.buy.trim()").orElseThrow());
        assertTrue(set.contains("buy = buy.trim()"), set);
    }
}
