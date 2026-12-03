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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A call whose called bot's inputs the caller cannot hand is a compile error at the call. */
class CallChecksTest {

    @TempDir
    Path root;

    @Test
    void anAmbiguousCallIsACompileError() throws IOException {
        Path a = caller("public String work() { return \"\"; }", "public String home() { return \"\"; }");
        calledTakesAString();
        Path main = callFrom(a, "Calls.call(Bots.B);");

        List<CallChecks.Problem> problems = check(a);

        assertEquals(1, problems.size(), problems.toString());
        CallChecks.Problem problem = problems.getFirst();
        assertEquals(main, problem.file());
        assertEquals(8, problem.line());
        assertTrue(problem.why().contains("Google.work") && problem.why().contains("Google.home"), problem.why());
    }

    @Test
    void aWithPickingOneIsNoError() throws IOException {
        Path a = caller("public String work() { return \"\"; }", "public String home() { return \"\"; }");
        calledTakesAString();
        callFrom(a, "Calls.bot(Bots.B).with(Google::work).run();");

        assertEquals(List.of(), check(a));
    }

    @Test
    void aWithOfAMethodTheCallerLacksIsAnError() throws IOException {
        Path a = caller("public String work() { return \"\"; }");
        calledTakesAString();
        callFrom(a, "Calls.bot(Bots.B).with(Google::gone).run();");

        List<CallChecks.Problem> problems = check(a);
        assertEquals(1, problems.size(), problems.toString());
        assertTrue(problems.getFirst().why().contains("Google.gone"), problems.getFirst().why());
    }

    private List<CallChecks.Problem> check(Path caller) throws IOException {
        return CallChecks.check(JavaLevel.LATEST, caller, true, BotFolders.places(root));
    }

    private Path caller(String... methods) throws IOException {
        Path a = BotFolders.folder(root, "com.github.x", "A", "a", "com.github.x:B:1.0.0-SNAPSHOT");
        group(a, "a", methods);
        Path bots = a.resolve("src/main/java/com/a/calls/Bots.java");
        Files.createDirectories(bots.getParent());
        Files.writeString(bots, """
                package com.a.calls;

                import com.botmaker.bot.calls.CalledBot;

                public final class Bots {
                    public static final CalledBot B = CalledBot.from("com.github.x:B");
                }
                """);
        return a;
    }

    private void calledTakesAString() throws IOException {
        group(BotFolders.folder(root, "com.github.x", "B", "b"), "b",
                "@Param.FromCaller public String account() { return \"\"; }");
    }

    private static Path callFrom(Path caller, String statement) throws IOException {
        Path file = caller.resolve("src/main/java/com/a/Work.java");
        Files.writeString(file, """
                package com.a;

                import com.a.calls.Bots;
                import com.a.params.bot.Google;
                import com.botmaker.bot.calls.Calls;

                public class Work {
                    void go() { %s }
                }
                """.formatted(statement));
        return file;
    }

    private static void group(Path bot, String pkg, String... methods) throws IOException {
        Path file = bot.resolve("starting-params/bot/Google.java");
        Files.createDirectories(file.getParent());
        Files.writeString(file, """
                package com.%s.params.bot;

                import com.botmaker.bot.params.Param;

                @Param
                public class Google {
                    %s
                }
                """.formatted(pkg, String.join("\n    ", methods)));
    }
}
