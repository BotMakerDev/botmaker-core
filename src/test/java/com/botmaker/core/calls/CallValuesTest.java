// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.calls;

import com.botmaker.bot.calls.CalledBot;
import com.botmaker.core.project.ProjectConfig;
import com.botmaker.core.run.SideRunner.CallBuild;
import com.botmaker.core.run.agent.RunPlan;
import com.botmaker.core.run.claims.PoolSources;
import com.botmaker.java.edit.LinksFile.Ref;
import com.botmaker.java.parse.JavaLevel;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What a call hands the called bot, links and followed parameters included (spec 2026-11-30). */
class CallValuesTest {

    private static final JavaLevel LEVEL = JavaLevel.LATEST;
    private static final CalledBot B = CalledBot.from("com.github.x:b");
    private static final ClassLoader PLUGINS = CallValuesTest.class.getClassLoader();
    private static final Ref MINE = new Ref("com.a.params.bot.Google", "account");
    private static final Ref THEIRS = new Ref("com.a.params.com_github_x.b.Google", "account");
    private static final String CALLED = "com.b.params.bot.Google";

    @TempDir
    Path root;

    private Path caller;
    private CallBuild build;

    @BeforeEach
    void twoBots() throws IOException {
        caller = BotFolders.folder(root, "com.github.x", "a", "a");
        write(caller, "starting-params/bot/Google.java", own("String", "\"start\""));
        write(caller, "starting-params/com_github_x/b/" + ChainParams.MARK, "com.github.x:b\n");
        write(caller, "starting-params/com_github_x/b/Google.java", """
                package com.a.params.com_github_x.b;

                import com.botmaker.bot.params.Param;

                @Param
                public class Google {
                    public String account() {
                        return "copy";
                    }

                    public String other() {
                        return "other";
                    }
                }
                """);
        Path called = BotFolders.folder(root, "com.github.x", "b", "b");
        Path classes = root.resolve("b-classes");
        compiled(classes, CALLED, "account", "other");
        compiled(classes, "com.b.params.com_github_p.q.Running", "place");
        build = new CallBuild(ProjectConfig.forDirectory(called), classes, List.of());
    }

    @Test
    void withNoLinkTheCallersCopyGoes() throws IOException {
        assertEquals(Optional.of("\"copy\""), value(pooled(CallValues.CallerRun.NONE), CALLED, "account"));
    }

    @Test
    void aLinkWinsOverTheCallersCopy() throws IOException {
        ParamLinks.link(caller, MINE, THEIRS, PLUGINS);

        List<RunPlan.Pooled> values = pooled(CallValues.CallerRun.NONE);
        assertEquals(Optional.of("\"start\""), value(values, CALLED, "account"));
        assertEquals(Optional.of("\"other\""), value(values, CALLED, "other"), "an unlinked one keeps the copy's");
    }

    @Test
    void aLinkedParameterTakesTheCallersFileValueWhenNotDealt() throws IOException {
        ParamLinks.link(caller, MINE, THEIRS, PLUGINS);
        write(caller, "src/main/java/com/a/params/bot/Google.java", own("String", "\"mine\""));

        assertEquals(Optional.of("\"mine\""), value(pooled(CallValues.CallerRun.NONE), CALLED, "account"));
    }

    @Test
    void aLinkedParameterTakesTheCallersDealtValue() throws IOException {
        ParamLinks.link(caller, MINE, THEIRS, PLUGINS);
        write(caller, "src/main/java/com/a/params/bot/Google.java", own("String", "\"mine\""));
        RunPlan.Pooled dealt = new RunPlan.Pooled(MINE.owner(), "account", "()Ljava/lang/String;", "\"dealt\"", "",
                List.of());

        assertEquals(Optional.of("\"dealt\""),
                value(pooled(new CallValues.CallerRun(List.of(dealt), List.of())), CALLED, "account"));
    }

    @Test
    void aFollowedPluginParameterTakesTheCallersValue() throws IOException {
        write(caller, "starting-params/com_github_p/q/Running.java", """
                package com.a.params.com_github_p.q;

                import com.botmaker.bot.params.Param;

                @Param
                public class Running {
                    public String place() {
                        return "Waydroid";
                    }
                }
                """);
        CallValues.BoundPair pair = new CallValues.BoundPair(
                new PoolSources.Target("com.a.params.com_github_p.q.Running", "place", "()Ljava/lang/String;", ""),
                new PoolSources.Target("com.b.params.com_github_p.q.Running", "place", "()Ljava/lang/String;", ""));

        List<RunPlan.Pooled> values = pooled(new CallValues.CallerRun(List.of(), List.of(pair)));
        assertEquals(Optional.of("\"Waydroid\""), value(values, "com.b.params.com_github_p.q.Running", "place"));
        assertEquals(Optional.empty(), value(pooled(CallValues.CallerRun.NONE), "com.b.params.com_github_p.q.Running",
                "place"), "one not followed stays at its starting value");
    }

    @Test
    void aLineWithNoSuchParameterIsSaidAndSkipped() throws IOException {
        ParamLinks.link(caller, MINE, new Ref(THEIRS.owner(), "other"), PLUGINS);
        String copy = Files.readString(caller.resolve("starting-params/com_github_x/b/Google.java"));
        write(caller, "starting-params/com_github_x/b/Google.java", copy.replace("other()", "renamed()"));

        List<RunPlan.Pooled> values = pooled(CallValues.CallerRun.NONE);
        assertEquals(Optional.of("\"copy\""), value(values, CALLED, "account"));
        assertEquals(Optional.empty(), value(values, CALLED, "other"));
    }

    @Test
    void anUnreadableLinkedValueLeavesStarting() throws IOException {
        ParamLinks.link(caller, MINE, THEIRS, PLUGINS);
        write(caller, "starting-params/bot/Google.java", own("String", "\"a\" + \"b\""));

        assertEquals(Optional.empty(), value(pooled(CallValues.CallerRun.NONE), CALLED, "account"),
                "neither the copy's nor a guess: the called bot's own");
    }

    @Test
    void aTypeMismatchFailsTheCall() throws IOException {
        ParamLinks.link(caller, MINE, THEIRS, PLUGINS);
        write(caller, "starting-params/bot/Google.java", own("int", "3"));

        IOException failed = assertThrows(IOException.class, () -> pooled(CallValues.CallerRun.NONE));
        assertTrue(failed.getMessage().contains("Google.account is a int but b's Google.account is a java.lang.String"),
                failed.getMessage());
    }

    @Test
    void theRunningCallersOwnLinksDecide() throws IOException {
        ParamLinks.link(caller, MINE, THEIRS, PLUGINS);
        Path other = BotFolders.folder(root, "com.github.x", "c", "c");
        write(other, "starting-params/bot/Google.java", own("String", "\"c\"").replace("com.a.", "com.c."));
        write(other, "starting-params/com_github_x/b/" + ChainParams.MARK, "com.github.x:b\n");
        write(other, "starting-params/com_github_x/b/Google.java",
                Files.readString(caller.resolve("starting-params/com_github_x/b/Google.java"))
                        .replace("com.a.", "com.c.").replace("\"copy\"", "\"c-copy\""));

        List<RunPlan.Pooled> values = CallValues.pooled(LEVEL, other, B, build, List.of(), CallValues.CallerRun.NONE);
        assertEquals(Optional.of("\"c-copy\""), value(values, CALLED, "account"), "a's link is not c's");
    }

    private List<RunPlan.Pooled> pooled(CallValues.CallerRun run) throws IOException {
        return CallValues.pooled(LEVEL, caller, B, build, List.of(), run);
    }

    private static Optional<String> value(List<RunPlan.Pooled> values, String owner, String method) {
        Map<String, String> byKey = values.stream()
                .collect(Collectors.toMap(each -> each.owner() + "#" + each.method(), RunPlan.Pooled::value));
        assertFalse(values.size() > byKey.size());
        return Optional.ofNullable(byKey.get(owner + "#" + method));
    }

    private static String own(String type, String body) {
        return """
                package com.a.params.bot;

                import com.botmaker.bot.params.Param;

                @Param
                public class Google {
                    public %s account() {
                        return %s;
                    }
                }
                """.formatted(type, body);
    }

    /** A class file of {@code owner} with each of {@code methods}, taking nothing and giving a String. */
    private static void compiled(Path classes, String owner, String... methods) throws IOException {
        byte[] bytes = ClassFile.of().build(ClassDesc.of(owner), shape -> {
            for (String method : methods) {
                shape.withMethodBody(method, MethodTypeDesc.of(ConstantDescs.CD_String), ClassFile.ACC_PUBLIC,
                        code -> code.aconst_null().areturn());
            }
        });
        Path file = classes.resolve(owner.replace('.', '/') + ".class");
        Files.createDirectories(file.getParent());
        Files.write(file, bytes);
    }

    private static void write(Path project, String relative, String text) throws IOException {
        Path file = project.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, text);
    }
}
