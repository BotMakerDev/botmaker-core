// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.assist;

import com.botmaker.bot.Coordinate;
import com.botmaker.bot.calls.CalledBot;
import com.botmaker.core.calls.CallLinks;
import com.botmaker.core.calls.CalledBots;
import com.botmaker.core.project.ProjectInfo;
import com.botmaker.core.project.ProjectManager;
import com.botmaker.core.sharing.CatalogIndex;
import com.botmaker.plugin.api.assist.AgentReply;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BotCallsToolTest {

    private static final String SNAPSHOT = "1.0.0-SNAPSHOT";

    @TempDir
    Path root;

    @Test
    void listsLinks() throws IOException {
        Path a = folder("A", "a", "com.github.x:B:" + SNAPSHOT, "com.github.x:Gone:0.3.0");
        Path b = folder("B", "b");
        var tool = BotCallsTool.tool(port(a, Optional.empty()));

        String listed = text(tool.invoke(Map.of("action", "list"), null));
        assertEquals("B  com.github.x:B " + SNAPSHOT + "  folder " + b + "\n"
                + "GONE  com.github.x:Gone 0.3.0  not found: nobody serves com.github.x:Gone 0.3.0", listed);

        Path lone = folder("Lone", "lone");
        assertEquals("This bot calls no bot.",
                text(BotCallsTool.tool(port(lone, Optional.empty())).invoke(Map.of("action", "list"), null)));
    }

    @Test
    void linkThenList() throws IOException {
        Path a = folder("A", "a");
        Path b = folder("B", "b");
        var tool = BotCallsTool.tool(port(a, Optional.empty()));

        assertEquals("Linked as B.", text(tool.invoke(Map.of("action", "link", "bot", "com.github.x:B",
                "version", SNAPSHOT), null)));
        AgentReply twice = tool.invoke(Map.of("action", "link", "bot", "com.github.x:B", "version", SNAPSHOT,
                "name", "SECOND"), null);
        assertTrue(twice.isRefused() && text(twice).contains("already linked as B"), text(twice));

        assertEquals("B  com.github.x:B " + SNAPSHOT + "  folder " + b,
                text(tool.invoke(Map.of("action", "list"), null)));
    }

    @Test
    void refusalWords() throws IOException {
        Path a = folder("A", "a");
        folder("B", "b");
        var tool = BotCallsTool.tool(port(a, Optional.empty()));

        AgentReply self = tool.invoke(Map.of("action", "link", "bot", "com.github.x:A", "version", SNAPSHOT), null);
        assertTrue(self.isRefused());
        assertEquals("REFUSED: A bot cannot call itself.", text(self));

        AgentReply odd = tool.invoke(Map.of("action", "link", "bot", "nonsense", "version", SNAPSHOT), null);
        assertTrue(odd.isRefused());
        assertTrue(text(odd).startsWith("REFUSED: nonsense " + SNAPSHOT + " is no bot copy: "), text(odd));

        AgentReply unknown = tool.invoke(Map.of("action", "unlink", "name", "NOPE"), null);
        assertTrue(unknown.isRefused());
        assertEquals("REFUSED: NOPE is no link of this bot.", text(unknown));

        tool.invoke(Map.of("action", "link", "bot", "com.github.x:B", "version", SNAPSHOT), null);
        assertEquals("Unlinked B.", text(tool.invoke(Map.of("action", "unlink", "name", "B"), null)));

        AgentReply none = BotCallsTool.tool(port(null, Optional.empty())).invoke(Map.of("action", "list"), null);
        assertTrue(none.isRefused());
        assertEquals("REFUSED: No project is open: open_project opens one.", text(none));
    }

    @Test
    void candidatesOffline() throws IOException {
        Path a = folder("A", "a");
        Path b = folder("B", "b");
        folder("Other", "other");
        var tool = BotCallsTool.tool(port(a, Optional.empty()));

        assertEquals("B (com.github.x:B) — dev " + SNAPSHOT + " (" + b + ")\n"
                        + "The catalog was not reached: published bots are not listed.",
                text(tool.invoke(Map.of("action", "candidates", "query", "b"), null)));
        assertEquals("No bot matches nope.\nThe catalog was not reached: published bots are not listed.",
                text(tool.invoke(Map.of("action", "candidates", "query", "nope"), null)));
    }

    @Test
    void libraryBotListedByItsName() throws IOException {
        Path a = folder("A", "a");
        folder("Lib", "lib", "<botmaker.library>true</botmaker.library>");
        var tool = BotCallsTool.tool(port(a, Optional.empty()));

        assertEquals("Linked Lib as a library-bot, named LIB: on this bot's classpath, never called.",
                text(tool.invoke(Map.of("action", "link", "bot", "com.github.x:Lib", "version", SNAPSHOT), null)));
        assertEquals("LIB  com.github.x:Lib " + SNAPSHOT + "  library-bot: on this bot's classpath, never called",
                text(tool.invoke(Map.of("action", "list"), null)));
    }

    @Test
    void devCopyNeedsDevMode() throws IOException {
        Path a = folder("A", "a");
        Path b = folder("B", "b");
        var tool = BotCallsTool.tool(port(a, Optional.empty(), false));

        assertEquals("B (com.github.x:B) — dev " + SNAPSHOT + " (" + b + "), linked in dev mode only\n"
                        + "The catalog was not reached: published bots are not listed.",
                text(tool.invoke(Map.of("action", "candidates", "query", "b"), null)));
    }

    private BotCallsTool.Port port(Path project, Optional<CatalogIndex> catalog) {
        return port(project, catalog, true);
    }

    private BotCallsTool.Port port(Path project, Optional<CatalogIndex> catalog, boolean devMode) {
        CalledBots.Places places = new CalledBots.Places(root.resolve("projects"), root.resolve("m2"),
                bot -> Optional.empty());
        return new BotCallsTool.Port() {
            @Override
            public Optional<Path> projectDir() {
                return Optional.ofNullable(project);
            }

            @Override
            public boolean devMode(Path dir) {
                return devMode;
            }

            @Override
            public CalledBots.Places places() {
                return places;
            }

            @Override
            public List<ProjectInfo> projects() {
                return new ProjectManager(root.resolve("projects"), root.resolve("archive")).listProjects();
            }

            @Override
            public Optional<CatalogIndex> catalog() {
                return catalog;
            }

            // As OpenProject answers LinkBot and UnlinkBot.
            @Override
            public void link(String bot, String version, String name) {
                CalledBot copy;
                try {
                    copy = CalledBot.of(Coordinate.parse(bot), version);
                } catch (IllegalArgumentException bad) {
                    throw new IllegalArgumentException(bot + " " + version + " is no bot copy: " + bad.getMessage());
                }
                try {
                    if (CallLinks.link(project, copy, Optional.ofNullable(name), devMode, places)
                            instanceof CallLinks.Outcome.Refused refused) {
                        throw new IllegalArgumentException(refused.why());
                    }
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            }

            @Override
            public void unlink(String name) {
                try {
                    if (!CallLinks.unlink(project, name)) {
                        throw new IllegalArgumentException(name + " is no link of this bot.");
                    }
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            }
        };
    }

    /**
     * {@code projects/<name>} of {@code com.github.x:<name>}, its main in {@code com.<pkg>}, linking each link; an
     * entry starting with {@code <} is a property as written.
     */
    private Path folder(String name, String pkg, String... links) throws IOException {
        Path dir = root.resolve("projects").resolve(name);
        Files.createDirectories(dir.resolve("src/main/java/com/" + pkg));
        StringBuilder properties = new StringBuilder();
        for (String link : links) {
            if (link.startsWith("<")) {
                properties.append("    ").append(link).append('\n');
                continue;
            }
            String linkName = CalledBot.from(link).artifactId().toUpperCase();
            properties.append("    <botmaker.call.%s>%s</botmaker.call.%s>\n".formatted(linkName, link, linkName));
        }
        Files.writeString(dir.resolve("pom.xml"), """
                <?xml version="1.0" encoding="UTF-8"?>
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>com.github.x</groupId>
                  <artifactId>%s</artifactId>
                  <version>%s</version>
                  <properties>
                %s  </properties>
                </project>
                """.formatted(name, SNAPSHOT, properties));
        Files.writeString(dir.resolve("src/main/java/com/" + pkg + "/Main.java"),
                "package com." + pkg + ";\n\npublic class Main {\n    public static void main(String[] args) {}\n}\n");
        return dir;
    }

    private static String text(AgentReply reply) {
        return reply.parts().getFirst().text();
    }
}
