// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.calls;

import com.botmaker.java.parse.JavaLevel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What a called bot takes from its caller, matched by type (spec {@code 2026-12-03-called-bot-inputs-design.md}). */
class CallInputsTest {

    private static final JavaLevel LEVEL = JavaLevel.LATEST;

    @TempDir
    Path root;

    @Test
    void oneOfTheTypeIsHanded() throws IOException {
        Path called = called("@Param.FromCaller public GoogleAccount account() { return null; }");
        Path caller = caller("public GoogleAccount mine() { return null; }");

        assertEquals(Map.of("com.b.params.bot.Google#account", "com.a.params.bot.Google#mine"),
                matched(called, caller, List.of()));
    }

    @Test
    void withPicksAmongSeveral() throws IOException {
        Path called = called("@Param.FromCaller public GoogleAccount account() { return null; }");
        Path caller = caller("public GoogleAccount work() { return null; }",
                "public GoogleAccount home() { return null; }");

        assertEquals(Map.of("com.b.params.bot.Google#account", "com.a.params.bot.Google#work"),
                matched(called, caller, List.of("com.a.params.bot.Google#work")));
    }

    @Test
    void severalWithoutWithIsRefused() throws IOException {
        Path called = called("@Param.FromCaller public GoogleAccount account() { return null; }");
        Path caller = caller("public GoogleAccount work() { return null; }",
                "public GoogleAccount home() { return null; }");

        String why = refused(called, caller, List.of());
        assertTrue(why.contains("Google.work") && why.contains("Google.home"), why);
    }

    @Test
    void noneOfTheTypeIsRefused() throws IOException {
        Path called = called("@Param.FromCaller public GoogleAccount account() { return null; }");
        Path caller = caller("public String name() { return \"\"; }");

        String why = refused(called, caller, List.of());
        assertTrue(why.contains("GoogleAccount") && why.contains("Google.account"), why);
    }

    @Test
    void aWithOfATypeNotTakenIsRefused() throws IOException {
        Path called = called("@Param.FromCaller public GoogleAccount account() { return null; }");
        Path caller = caller("public GoogleAccount mine() { return null; }", "public String name() { return \"\"; }");

        String why = refused(called, caller, List.of("com.a.params.bot.Google#name"));
        assertTrue(why.contains("Google.name") && why.contains("String"), why);
    }

    @Test
    void anUnmarkedParameterIsNotTaken() throws IOException {
        Path called = called("public GoogleAccount account() { return null; }",
                "@com.botmaker.bot.params.Param.FromCaller public String name() { return \"\"; }");

        List<CallInputs.Input> taken = CallInputs.taken(LEVEL, called);
        assertEquals(List.of("com.b.params.bot.Google#name"),
                taken.stream().map(input -> input.owner() + "#" + input.method()).toList());
    }

    @Test
    void aPluginsParameterIsNotTheCallersOwn() throws IOException {
        Path caller = caller("public GoogleAccount mine() { return null; }");
        Path plugin = caller.resolve("starting-params/com_github_p/q/Running.java");
        Files.createDirectories(plugin.getParent());
        Files.writeString(plugin, """
                package com.a.params.com_github_p.q;

                import com.botmaker.bot.params.Param;
                import com.x.signin.GoogleAccount;

                @Param
                public class Running {
                    public GoogleAccount other() { return null; }
                }
                """);

        assertEquals(List.of("com.a.params.bot.Google#mine"),
                CallInputs.own(LEVEL, caller).stream().map(CallInputs.Input::key).toList());
    }

    @Test
    void aWithToABotThatTakesNothingIsRefused() throws IOException {
        Path called = called("public String name() { return \"\"; }");
        Path caller = caller("public GoogleAccount mine() { return null; }");

        String why = refused(called, caller, List.of("com.a.params.bot.Google#mine"));
        assertTrue(why.contains("Google.mine"), why);
    }

    @Test
    void twoWithsOfOneTypeAreRefused() throws IOException {
        Path called = called("@Param.FromCaller public GoogleAccount account() { return null; }");
        Path caller = caller("public GoogleAccount work() { return null; }",
                "public GoogleAccount home() { return null; }");

        String why = refused(called, caller, List.of("com.a.params.bot.Google#work", "com.a.params.bot.Google#home"));
        assertTrue(why.contains("Google.work") && why.contains("Google.home"), why);
    }

    @Test
    void aTypeOfAnOnDemandImportIsNamedByItsPackage() throws IOException {
        Path called = called("@Param.FromCaller public Duration wait() { return null; }");
        Path file = called.resolve("starting-params/bot/Google.java");
        Files.writeString(file, Files.readString(file).replace("import com.x.signin.GoogleAccount;",
                "import java.time.*;"));

        assertTrue(CallInputs.taken(LEVEL, called).getFirst().typeNames().contains("java.time.Duration"),
                CallInputs.taken(LEVEL, called).getFirst().typeNames().toString());
    }

    private Map<String, String> matched(Path called, Path caller, List<String> with) throws IOException {
        CallInputs.Match match = CallInputs.match(CallInputs.taken(LEVEL, called), CallInputs.own(LEVEL, caller), with);
        return assertInstanceOf(CallInputs.Matched.class, match, match.toString()).theirsToMine().entrySet().stream()
                .collect(Collectors.toMap(each -> each.getKey().owner() + "#" + each.getKey().method(),
                        each -> each.getValue().owner() + "#" + each.getValue().method()));
    }

    private String refused(Path called, Path caller, List<String> with) throws IOException {
        CallInputs.Match match = CallInputs.match(CallInputs.taken(LEVEL, called), CallInputs.own(LEVEL, caller), with);
        return assertInstanceOf(CallInputs.Refused.class, match, match.toString()).why();
    }

    private Path called(String... methods) throws IOException {
        return bot("b", methods);
    }

    private Path caller(String... methods) throws IOException {
        return bot("a", methods);
    }

    private Path bot(String pkg, String... methods) throws IOException {
        Path dir = BotFolders.folder(root, "com.github.x", pkg, pkg);
        Path file = dir.resolve("starting-params/bot/Google.java");
        Files.createDirectories(file.getParent());
        Files.writeString(file, """
                package com.%s.params.bot;

                import com.botmaker.bot.params.Param;
                import com.x.signin.GoogleAccount;

                @Param
                public class Google {
                    %s
                }
                """.formatted(pkg, String.join("\n    ", methods)));
        return dir;
    }
}
