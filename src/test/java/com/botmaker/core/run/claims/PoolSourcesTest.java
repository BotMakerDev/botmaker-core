// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run.claims;

import com.botmaker.bot.params.Param;
import com.botmaker.core.project.params.JavaParameter;
import com.botmaker.core.project.params.ParameterRow;
import com.botmaker.core.run.claims.Dealer.Dealing;
import com.botmaker.core.run.claims.Dealer.Request;
import com.botmaker.core.run.claims.Dealer.Row;
import com.botmaker.core.run.claims.RunRegistry.Hold;
import com.botmaker.java.grammar.JavaValue;
import com.botmaker.java.grammar.ValueGrammar;
import com.botmaker.java.index.PoolReader;
import com.botmaker.plugin.api.run.PluginPool;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A plugin's pool for a type (spec {@code 2026-11-30-linked-parameters-design.md}): each own parameter of it. */
class PoolSourcesTest {

    private static final String SDK = "com.example:sdk";
    private static final String STRINGS = "type:java.lang.String";

    @TempDir
    Path root;

    private Path sources;
    private Path classes;

    @Test
    void aTypePoolFillsEachOwnParameterOfItsType() throws IOException {
        Function<Class<?>, List<PoolSources.Target>> ofType = compiled();
        assertEquals(List.of(own("main"), own("spare")), ofType.apply(String.class),
                "a plugin group's, a called copy's, a during-a-run one and another type's are not");
        assertEquals(List.of(), ofType.apply(Long.class));

        PoolSources.Read read = PoolSources.of(List.of(strings("a", "b", "c")), id -> Optional.empty(), ofType,
                ValueGrammar.empty(), null, "farm", List.of());
        assertEquals(List.of(STRINGS), read.pools().stream().map(Dealer.Source::parameter).toList());
        Dealing dealing = Dealer.deal(Request.of(read.pools(), 1, List.of()));
        assertEquals(List.of("\"a\"", "\"b\""), dealing.rows().getFirst().picks().get(STRINGS));
    }

    @Test
    void twoParametersOfOneTypeAreDealtDifferentElements() throws IOException {
        PoolSources.Read read = PoolSources.of(List.of(strings("a", "b", "c")), id -> Optional.empty(), compiled(),
                ValueGrammar.empty(), null, "farm", List.of());

        Dealing dealing = Dealer.deal(Request.of(read.pools(), 2, List.of()));
        assertEquals(1, dealing.rows().size(), "three candidates fill one run of two parameters");
        Row row = dealing.rows().getFirst();
        List<String> values = row.picks().get(STRINGS);
        assertNotEquals(values.get(0), values.get(1));

        // Held under the type, so a live run of another bot holding "a" for one parameter keeps it from the other.
        Set<Hold> holds = new HashSet<>(row.holds(read.pools()));
        assertTrue(holds.contains(Hold.plugin(SDK, STRINGS, "\"a\"")), holds.toString());
        RunRegistry.LiveRun other = RunRegistry.LiveRun.ofThisProcess("r1", "other",
                List.of(Hold.plugin(SDK, STRINGS, "\"a\"")), List.of());
        Dealing beside = Dealer.deal(Request.of(read.pools(), 1, List.of(other)));
        assertEquals(List.of("\"b\"", "\"c\""), beside.rows().getFirst().picks().get(STRINGS));
    }

    /** One candidate only (a book with no account offers "none"): the run still deals; the rest keep their value. */
    @Test
    void fewerCandidatesThanParametersDealTheFirstOnes() throws IOException {
        PoolSources.Read read = PoolSources.of(List.of(strings("")), id -> Optional.empty(), compiled(),
                ValueGrammar.empty(), null, "farm", List.of());

        Dealing dealing = Dealer.deal(Request.of(read.pools(), 1, List.of()));
        assertEquals(1, dealing.rows().size(), dealing.words());
        assertEquals(List.of("\"\""), dealing.rows().getFirst().picks().get(STRINGS));
    }

    @Test
    void aBotPoolOnTheSameMethodWinsNothing() throws IOException {
        Function<Class<?>, List<PoolSources.Target>> ofType = compiled();
        PoolReader.Reading mine = new PoolReader.Reading("params.bot.GooglePools", "mains",
                Optional.of(new PoolReader.Filled("params.bot.Google", "main", "()Ljava/lang/String;", String.class,
                        String.class)), Optional.empty(), List.of(JavaValue.parse("\"x\"").orElseThrow()), 0, 1, false,
                "");
        Dealer.Failed failed = assertThrows(Dealer.Failed.class, () -> PoolSources.of(List.of(strings("a", "b")),
                id -> Optional.empty(), ofType, ValueGrammar.empty(), null, "farm", List.of(mine)));
        assertEquals("farm", failed.owner());
        assertTrue(failed.getMessage().contains("Google::main"), failed.getMessage());
    }

    @Test
    void aTypePoolIsNeverLentToCalls() throws IOException {
        PoolSources.Declared lent = new PoolSources.Declared(SDK, List.of(PluginPool.fills(String.class)
                .from(services -> List.of("a", "b", "c")).lentToCalls()));
        PoolSources.Read read = PoolSources.of(List.of(lent), id -> Optional.empty(), compiled(),
                ValueGrammar.empty(), null, "farm", List.of());
        assertEquals(List.of(STRINGS), read.pools().stream().map(Dealer.Source::parameter).toList(), "still dealt");
        assertEquals(Set.of(), read.lent(), "a called bot's own parameters of the type are dealt by byType");
    }

    private static PoolSources.Declared strings(String... candidates) {
        return new PoolSources.Declared(SDK, List.of(PluginPool.fills(String.class)
                .from(services -> List.of(candidates))));
    }

    private static PoolSources.Target own(String method) {
        return new PoolSources.Target("params.bot.Google", method, "()Ljava/lang/String;", "");
    }

    /** The bot's groups compiled, and the targets each type pool would fill. */
    private Function<Class<?>, List<PoolSources.Target>> compiled() throws IOException {
        sources = root.resolve("src");
        classes = root.resolve("classes");
        Path google = write("params/bot/Google.java", """
                package params.bot;
                public final class Google {
                    public static String main() { return ""; }
                    public static String seen() { return ""; }
                    public static int tries() { return 1; }
                    public static String spare() { return ""; }
                }
                """);
        Path plugin = write("params/g/a/Sdk.java", """
                package params.g.a;
                public final class Sdk {
                    public static String account() { return ""; }
                }
                """);
        Path called = write("params/com_x/called/Login.java", """
                package params.com_x.called;
                public final class Login {
                    public static String name() { return ""; }
                }
                """);
        Files.createDirectories(classes);
        JavaCompiler javac = ToolProvider.getSystemJavaCompiler();
        assertEquals(0, javac.run(null, null, null, "-d", classes.toString(), google.toString(), plugin.toString(),
                called.toString()));
        List<JavaParameter> parameters = List.of(
                parameter(google, "Google", "main", "String", Param.Changes.OUTSIDE_RUN, ""),
                parameter(google, "Google", "seen", "String", Param.Changes.DURING_RUN, ""),
                parameter(google, "Google", "tries", "int", Param.Changes.OUTSIDE_RUN, ""),
                parameter(plugin, "Sdk", "account", "String", Param.Changes.OUTSIDE_RUN, "A parameter of g:a"),
                parameter(called, "Login", "name", "String", Param.Changes.OUTSIDE_RUN, "A parameter of called"),
                parameter(google, "Google", "spare", "String", Param.Changes.OUTSIDE_RUN, ""));
        return BoundMethods.ofType(parameters, sources, classes);
    }

    private Path write(String path, String source) throws IOException {
        Path file = sources.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, source);
        return file;
    }

    private static JavaParameter parameter(Path file, String group, String name, String type, Param.Changes changes,
                                           String owner) {
        return new JavaParameter(file, group, ParameterRow.named(name, type).changes(changes).build(), null, "", true,
                "", owner, "", true);
    }
}
