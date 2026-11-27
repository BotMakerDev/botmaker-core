// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.project.managed;

import com.botmaker.java.index.BotIndex;
import com.botmaker.java.index.nav.Refactor;
import com.botmaker.java.parse.BotParser;
import com.botmaker.plugin.api.source.ManagedValue;
import com.botmaker.plugin.api.source.PluginValues.Component;
import com.botmaker.plugin.api.source.PluginValues.RecordOf;
import org.eclipse.jdt.core.dom.CompilationUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URISyntaxException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A set of records (2026-11-27): a record is declared in the holder, after its last, a {@code List} component
 * importing {@code java.util.List}; and the holder's records read back with their components as the contract says
 * them.
 */
class NestedRecordsTest {

    private static final String SHAPES = """
            package com.bot.plugins.sdk;

            public final class Shapes {
            }
            """;

    @Test
    void aRecordIsDeclaredAndReadBackWithItsComponents() {
        String one = NestedRecords.added(SHAPES, "Shapes", "Badge", List.of(Component.of("label", String.class)))
                .source();
        String two = NestedRecords.added(one, "Shapes", "RecentApp", List.of(Component.of("name", String.class),
                Component.ofRecord("badges", "Badge").listed(), Component.ofRecord("pinned", "Badge"))).source();

        assertTrue(two.contains("public record Badge(String label)"), two);
        assertTrue(two.contains("public record RecentApp(String name, List<Badge> badges, Badge pinned)"), two);
        assertTrue(two.contains("import java.util.List;"), two);
        assertTrue(two.indexOf("Badge(") < two.indexOf("RecentApp("), "after the last record: " + two);
        assertEquals(List.of(RecordOf.of("Badge", List.of(Component.of("label", String.class))),
                RecordOf.of("RecentApp", List.of(Component.of("name", String.class),
                        Component.ofRecord("badges", "Badge").listed(), Component.ofRecord("pinned", "Badge")))),
                read(two));
    }

    @Test
    void aJdkClassOutsideJavaLangIsImported() {
        String written = NestedRecords.added(SHAPES, "Shapes", "Seen",
                List.of(Component.of("at", Instant.class))).source();

        assertTrue(written.contains("import java.time.Instant;"), written);
        assertEquals(List.of(RecordOf.of("Seen", List.of(Component.of("at", Instant.class)))),
                read(written));
    }

    @Test
    void aTakenNameOrARecordTheSetLacksIsRefused() {
        String one = NestedRecords.added(SHAPES, "Shapes", "Badge", List.of(Component.of("label", String.class)))
                .source();

        NestedRecords.Written taken = NestedRecords.added(one, "Shapes", "Badge",
                List.of(Component.of("label", String.class)));
        assertNull(taken.source());
        assertEquals("Shapes already has Badge.", taken.refusal());
        NestedRecords.Written lacking = NestedRecords.added(one, "Shapes", "RecentApp",
                List.of(Component.ofRecord("owner", "Person")));
        assertEquals("Shapes has no record Person for RecentApp.owner.", lacking.refusal());
        assertEquals("No class Elements to add Badge to.", NestedRecords.added(one, "Elements", "Badge",
                List.of(Component.of("label", String.class))).refusal());
    }

    @Test
    void aRecordWithAComponentOfAnotherKindIsLeftOutWhole() {
        String source = """
                package com.bot.plugins.sdk;

                import java.util.List;
                import java.util.Map;

                public final class Shapes {
                    public record Mapped(String name, Map<String, String> tags) {}
                    public record Foreign(String name, com.example.Thing thing) {}
                    public record Counted(String name, int count) {}
                    public record Raw(String name, List items) {}
                    public record Plain(String name) {}
                }
                """;

        assertEquals(List.of(RecordOf.of("Plain", List.of(Component.of("name", String.class)))), read(source));
    }

    @Test
    void aClassImportedByNameShadowsOneImportedOnDemand() {
        String source = """
                package com.bot.plugins.sdk;

                import java.awt.*;
                import java.util.List;

                public final class Shapes {
                    public record Names(List<String> names) {}
                }
                """;

        assertEquals(List.of(RecordOf.of("Names", List.of(Component.of("names", String.class).listed()))),
                read(source));
    }

    @Test
    void aGenericJdkClassIsNoComponentButAList() {
        assertThrows(IllegalArgumentException.class, () -> Component.of("items", List.class));
    }

    @Test
    void aRecordIsAddedToTheClassMarkedWithTheSetAndCompiled(@TempDir Path root) {
        Path file = root.resolve("com/bot/plugins/sdk/Shapes.java");
        BotIndex index = BotIndex.over(Map.of(file, """
                package com.bot.plugins.sdk;

                import com.botmaker.core.project.managed.TestValue;

                @TestValue(TestValue.Id.SHAPES)
                public final class Shapes {
                    public record Badge(String label) {}
                }
                """), List.of(locationOf(com.botmaker.plugin.api.meta.Refactor.class), locationOf(TestValue.class)),
                root);
        String id = ManagedValue.idOf(TestValue.Id.SHAPES);

        assertEquals(List.of(RecordOf.of("Badge", List.of(Component.of("label", String.class)))),
                NestedRecords.all(index, id));
        String added = assertInstanceOf(Refactor.Planned.class, NestedRecords.add(index, id, "RecentApp",
                List.of(Component.of("name", String.class), Component.ofRecord("badges", "Badge").listed())))
                .rewrites().get(file);
        assertTrue(added.contains("public record RecentApp(String name, List<Badge> badges)"), added);
        assertInstanceOf(Refactor.Refused.class, NestedRecords.add(index, id, "Twice",
                List.of(Component.of("name", String.class), Component.of("name", String.class))));
        assertInstanceOf(Refactor.Refused.class, NestedRecords.add(index, id, "Empty", List.of()));
        assertInstanceOf(Refactor.Refused.class, NestedRecords.add(index, id, "no good",
                List.of(Component.of("name", String.class))));
        assertInstanceOf(Refactor.Refused.class, NestedRecords.add(index, ManagedValue.idOf(TestValue.Id.PICTURES),
                "RecentApp", List.of(Component.of("name", String.class))), "no class carries that set");
    }

    private static String locationOf(Class<?> type) {
        try {
            return Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
        } catch (URISyntaxException e) {
            throw new IllegalStateException(e);
        }
    }

    private static List<RecordOf> read(String source) {
        CompilationUnit unit = BotParser.syntax(source);
        return NestedRecords.of(unit, ManagedSets.topLevel(unit, "Shapes"));
    }
}
