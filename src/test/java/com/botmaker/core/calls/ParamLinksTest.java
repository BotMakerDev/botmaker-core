// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.calls;

import com.botmaker.java.edit.LinksFile.Entry;
import com.botmaker.java.edit.LinksFile.Ref;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Linking a called bot's parameter to one of the caller's (spec {@code 2026-11-30-linked-parameters-design.md}). */
class ParamLinksTest {

    private static final String OWN = "com.a.params.bot.Google";
    private static final String CALLED = "com.a.params.com_github_x.b.Google";
    private static final String CALLED_FACTS = "com.a.params.com_github_x.b.Seen";
    private static final ClassLoader PLUGINS = ParamLinksTest.class.getClassLoader();

    @TempDir
    Path root;

    private Path caller;

    @BeforeEach
    void twoBots() throws IOException {
        caller = BotFolders.folder(root, "com.github.x", "a", "a");
        write("starting-params/bot/Google.java", """
                package com.a.params.bot;

                import com.botmaker.bot.params.Param;

                @Param
                public class Google {
                    public String account() {
                        return "";
                    }

                    public String other() {
                        return "";
                    }

                    @Param.Shown(changes = Param.Changes.DURING_RUN)
                    public String seen() {
                        return "";
                    }
                }
                """);
        write("starting-params/com_github_x/b/" + ChainParams.MARK, "com.github.x:b\n");
        write("starting-params/com_github_x/b/Google.java", """
                package com.a.params.com_github_x.b;

                import com.botmaker.bot.params.Param;

                @Param
                public class Google {
                    public String account() {
                        return "";
                    }

                    public int count() {
                        return 0;
                    }

                    @Param.Shown(changes = Param.Changes.DURING_RUN)
                    public String during() {
                        return "";
                    }

                    public String linked() {
                        return "";
                    }
                }
                """);
        write("starting-params/com_github_x/b/Seen.java", """
                package com.a.params.com_github_x.b;

                import com.botmaker.bot.params.Param;
                import com.botmaker.core.calls.RunFacts;

                @Param
                @RunFacts
                public class Seen {
                    public String login() {
                        return "";
                    }
                }
                """);
    }

    @Test
    void candidatesAreSameTypeOutsideRunCalledParameters() throws IOException {
        ParamLinks.link(caller, own("other"), called("linked"), PLUGINS);

        assertEquals(List.of(called("account")), ParamLinks.candidates(caller, own("account"), PLUGINS));
        assertFalse(ParamLinks.candidates(caller, own("account"), PLUGINS).contains(new Ref(CALLED_FACTS, "login")));
    }

    /** The Parameters window asks for every own card at once: one read of the sources, the same answers. */
    @Test
    void candidatesOfSeveralAreEachOnesAlone() throws IOException {
        ParamLinks.link(caller, own("other"), called("linked"), PLUGINS);

        Map<Ref, List<Ref>> all = ParamLinks.candidates(caller, List.of(own("account"), own("seen")), PLUGINS);
        assertEquals(Map.of(own("account"), ParamLinks.candidates(caller, own("account"), PLUGINS),
                own("seen"), List.of()), all);
    }

    @Test
    void aLinkIsWrittenAndReadBack() throws IOException {
        List<Path> changed = ParamLinks.link(caller, own("account"), called("account"), PLUGINS);

        assertEquals(List.of(Path.of("src/main/java/com/a/calls/Links.java")), changed);
        assertEquals(List.of(new Entry(own("account"), List.of(called("account")))), ParamLinks.read(caller));
        assertEquals(List.of(called("linked")), ParamLinks.candidates(caller, own("account"), PLUGINS),
                "a linked one is no candidate");
    }

    @Test
    void aSecondLinkOfOneCalledParameterIsRefused() throws IOException {
        ParamLinks.link(caller, own("account"), called("account"), PLUGINS);

        IOException refused = assertThrows(IOException.class,
                () -> ParamLinks.link(caller, own("other"), called("account"), PLUGINS));
        assertEquals("Google.account already takes Google.account's value.", refused.getMessage());
    }

    @Test
    void aDuringRunParameterOfTheCallerHasNoCandidates() throws IOException {
        assertEquals(List.of(), ParamLinks.candidates(caller, own("seen"), PLUGINS));
        assertThrows(IOException.class, () -> ParamLinks.link(caller, own("seen"), called("account"), PLUGINS));
    }

    @Test
    void anotherTypeIsRefused() {
        IOException refused = assertThrows(IOException.class,
                () -> ParamLinks.link(caller, own("account"), called("count"), PLUGINS));
        assertTrue(refused.getMessage().contains("a link needs one type"), refused.getMessage());
    }

    @Test
    void theLastLineGoneDeletesTheFile() throws IOException {
        ParamLinks.link(caller, own("account"), called("account"), PLUGINS);
        ParamLinks.link(caller, own("other"), called("linked"), PLUGINS);

        ParamLinks.unlink(caller, own("account"), called("account"));
        assertEquals(List.of(new Entry(own("other"), List.of(called("linked")))), ParamLinks.read(caller));

        ParamLinks.unlink(caller, own("other"), called("linked"));
        assertFalse(Files.exists(ParamLinks.file(caller)));
    }

    @Test
    void unlinkingABotRemovesItsLines() throws IOException {
        ParamLinks.link(caller, own("account"), called("account"), PLUGINS);
        // the unlink's next fit drops the called bot's copy
        Files.delete(caller.resolve("starting-params/com_github_x/b/" + ChainParams.MARK));

        List<String> said = new ArrayList<>();
        ParamLinks.prune(caller, said);

        assertFalse(Files.exists(ParamLinks.file(caller)));
        assertEquals(List.of("Google.account no longer takes Google.account's value: it is gone."), said);
    }

    @Test
    void anUpdateThatDropsALinkedParameterRemovesItsLine() throws IOException {
        ParamLinks.link(caller, own("account"), called("account"), PLUGINS);
        ParamLinks.link(caller, own("account"), called("linked"), PLUGINS);
        String copy = Files.readString(caller.resolve("starting-params/com_github_x/b/Google.java"));
        write("starting-params/com_github_x/b/Google.java", copy.replace("linked()", "renamed()"));

        List<String> said = new ArrayList<>();
        ParamLinks.prune(caller, said);

        assertEquals(List.of(new Entry(own("account"), List.of(called("account")))), ParamLinks.read(caller));
        assertEquals(1, said.size(), said.toString());
    }

    @Test
    void aGroupHalfTypedPrunesNothing() throws IOException {
        ParamLinks.link(caller, own("account"), called("account"), PLUGINS);
        write("starting-params/bot/Google.java", "package com.a.params.bot;\n\npublic class Google {\n    public St");

        List<String> said = new ArrayList<>();
        assertEquals(List.of(), ParamLinks.prune(caller, said));
        assertEquals(List.of(new Entry(own("account"), List.of(called("account")))), ParamLinks.read(caller));
        assertEquals(List.of(), said);
    }

    private static Ref own(String method) {
        return new Ref(OWN, method);
    }

    private static Ref called(String method) {
        return new Ref(CALLED, method);
    }

    private void write(String relative, String text) throws IOException {
        Path file = caller.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, text);
    }
}
