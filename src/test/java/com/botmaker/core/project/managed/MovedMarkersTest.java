// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.project.managed;

import com.botmaker.java.index.BotIndex;
import com.botmaker.plugin.api.source.ManagedValue;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** A mark follows the marker its plugin moved to another package, and nothing else does (2026-12-21). */
class MovedMarkersTest {

    private static final List<ManagedValue<?>> DECLARED = List.of(
            ManagedValue.method(TestValue.Id.WORDS_TOO).in(TestValue.Holder.VALUES).holds(Integer.class, 1)
                    .because("Mine."));

    private static final Path ROOT = Path.of("/bot/src/main/java").toAbsolutePath();
    private static final Path FILE = ROOT.resolve("bot/Values.java");

    private static String values(String imported) {
        return """
                package bot;

                import java.util.List;
                import %s;

                public final class Values {

                    @TestValue(TestValue.Id.WORDS_TOO)
                    public static Integer wordsToo() {
                        return 7;
                    }
                }
                """.formatted(imported);
    }

    private static Map<Path, String> followed(Map<Path, String> sources) {
        return MovedMarkers.followed(BotIndex.uncached(sources,
                List.of(System.getProperty("java.class.path").split(File.pathSeparator)), ROOT), DECLARED);
    }

    @Test
    void anImportOfAPackageTheMarkerLeftNamesItsPackageNow() {
        assertEquals(Map.of(FILE, values(TestValue.class.getCanonicalName())),
                followed(Map.of(FILE, values("com.botmaker.core.gone.TestValue"))));
    }

    @Test
    void aMarkThatReadsIsLeft() {
        assertEquals(Map.of(), followed(Map.of(FILE, values(TestValue.class.getCanonicalName()))));
    }

    @Test
    void aClassOfTheSameNameThatIsThereIsLeft() {
        assertEquals(Map.of(), followed(Map.of(FILE, values("mine.TestValue"),
                ROOT.resolve("mine/TestValue.java"), """
                        package mine;

                        public @interface TestValue {
                            Id value();
                            enum Id { WORDS_TOO }
                        }
                        """)));
    }
}
