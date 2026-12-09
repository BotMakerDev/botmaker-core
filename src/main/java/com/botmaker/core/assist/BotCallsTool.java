// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.assist;

import com.botmaker.bot.Coordinate;
import com.botmaker.bot.calls.CalledBot;
import com.botmaker.core.calls.CallCandidates;
import com.botmaker.core.calls.CalledBots;
import com.botmaker.core.project.ProjectInfo;
import com.botmaker.core.sharing.CatalogIndex;
import com.botmaker.plugin.api.assist.AgentReply;
import com.botmaker.plugin.api.assist.AssistantTool;
import com.botmaker.plugin.api.assist.Describe;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * {@code bot_calls} (plan {@code 2026-12-09-called-bot-copies.md} phase 5): the bots the open bot calls, listed, the
 * bots it could call ({@link CallCandidates}), and a link made or removed through the same requests as Studio's
 * <i>Bots it calls</i>, on the project's thread.
 */
final class BotCallsTool {

    /** {@code bot_calls}' actions. */
    sealed interface BotCalls {
        @Describe("the bots this bot calls: each link's name, the copy it pins, and where that copy is")
        record List() implements BotCalls {
        }

        @Describe("the bots this bot could call, one row each: this computer's projects (dev copies) and the "
                + "catalog's releases")
        record Candidates(@Describe(value = "words the bot's name, artifactId or owner holds", optional = true)
                          String query) implements BotCalls {
        }

        @Describe("link a copy of a bot, so this bot calls it by the link's name")
        record Link(@Describe("the bot, groupId:artifactId, as candidates gives it") String bot,
                    @Describe("the copy: a dev copy's -SNAPSHOT version or a release's tag, as candidates gives it")
                    String version,
                    @Describe(value = "the link's name, UPPER_SNAKE; by default the bot's own, with its version "
                            + "when that is taken", optional = true) String name) implements BotCalls {
        }

        @Describe("remove a link, by its name")
        record Unlink(@Describe("the link's name, as list gives it") String name) implements BotCalls {
        }
    }

    /** What the tool asks of the core. */
    interface Port {
        /** The open project the call acts on; empty with none open. */
        Optional<Path> projectDir();

        boolean devMode(Path project);

        /** Where a linked copy is looked for. */
        CalledBots.Places places();

        /** The bot list's projects. */
        List<ProjectInfo> projects();

        /** The catalog, when it was reached now. */
        Optional<CatalogIndex> catalog();

        /**
         * Links the copy {@code bot} {@code version} as {@code name} (null: the default) from the open project.
         *
         * @throws IllegalArgumentException with why not
         */
        void link(String bot, String version, String name);

        /**
         * Removes the link {@code name}.
         *
         * @throws IllegalArgumentException with why not
         */
        void unlink(String name);
    }

    static final String OFFLINE = "The catalog was not reached: published bots are not listed.";
    private static final String NEVER_CALLED = "on this bot's classpath, never called";
    private static final String LIBRARY = "library-bot: " + NEVER_CALLED;

    private BotCallsTool() {}

    /** The {@code bot_calls} tool over {@code port}. */
    static AssistantTool<AssistantTool.OneOf<BotCalls>> tool(Port port) {
        return AssistantTool.named("bot_calls").describedAs("The bots this bot calls, each by its link's name (the "
                        + "Bots constant): list them, find candidates (this computer's projects and the catalog's "
                        + "releases), link a copy, unlink one.")
                .takesOneOf(BotCalls.class).handledBy((action, context) -> reply(port, action));
    }

    private static AgentReply reply(Port port, BotCalls action) {
        try {
            Path project = port.projectDir()
                    .orElseThrow(() -> new IllegalArgumentException("No project is open: open_project opens one."));
            return AgentReply.text(switch (action) {
                case BotCalls.List ignored -> listed(port, project);
                case BotCalls.Candidates asked -> candidates(port, project, asked.query());
                case BotCalls.Link asked -> linked(port, project, asked);
                case BotCalls.Unlink asked -> {
                    port.unlink(asked.name());
                    yield "Unlinked " + asked.name() + ".";
                }
            });
        } catch (IllegalArgumentException e) {
            return AgentReply.refused("REFUSED: " + e.getMessage());
        } catch (RuntimeException e) {
            return AgentReply.refused("bot_calls failed: " + e.getMessage());
        }
    }

    private static String listed(Port port, Path project) {
        List<CalledBots.Link> links = CalledBots.links(project);
        List<CalledBots.Link> libraries = CalledBots.libraryLinks(project);
        if (links.isEmpty() && libraries.isEmpty()) return "This bot calls no bot.";
        List<CalledBots.Linked> chain = links.isEmpty() ? List.of()
                : CalledBots.resolve(project, port.devMode(project), port.places()).links();
        List<String> lines = new ArrayList<>();
        for (CalledBots.Link link : links) {
            CalledBot bot = link.bot();
            String where = chain.stream().filter(linked -> linked.bot().equals(bot)).findFirst()
                    .map(linked -> where(linked.source()))
                    .orElse("not called: its copy is a library-bot, or this bot itself");
            lines.add(line(link, where));
        }
        for (CalledBots.Link library : libraries) lines.add(line(library, LIBRARY));
        return String.join("\n", lines);
    }

    private static String line(CalledBots.Link link, String where) {
        return link.name() + "  " + link.bot().coordinate() + " " + link.version() + "  " + where;
    }

    private static String where(CalledBots.Source source) {
        return switch (source) {
            case CalledBots.Source.Folder folder -> "folder " + folder.dir();
            case CalledBots.Source.RunCopy copy -> "release " + copy.bmk();
            case CalledBots.Source.Bmk bmk -> "release " + bmk.bmk();
            case CalledBots.Source.Missing missing -> "not found: " + missing.why();
        };
    }

    private static String candidates(Port port, Path project, String query) {
        String words = query == null ? "" : query.strip();
        CallCandidates.Found found = CallCandidates.of(project, port.projects(), port.catalog(), words);
        List<String> lines = new ArrayList<>();
        boolean devMode = port.devMode(project);
        for (CallCandidates.Candidate bot : found.bots()) lines.add(row(bot, devMode));
        if (lines.isEmpty()) lines.add(words.isEmpty() ? "No bot to call." : "No bot matches " + words + ".");
        if (!found.catalogReached()) lines.add(OFFLINE);
        return String.join("\n", lines);
    }

    /**
     * {@code <name> (<g>:<a>) — dev <v> (<folder>); releases <tag>, <tag>}; a dev copy links in dev mode only
     * ({@link CalledBots#resolve}), which the row says when it is off.
     */
    private static String row(CallCandidates.Candidate bot, boolean devMode) {
        List<String> dev = new ArrayList<>();
        List<String> releases = new ArrayList<>();
        for (CallCandidates.Copy copy : bot.copies()) {
            if (copy.kind() == CallCandidates.Kind.DEV) {
                dev.add(copy.bot().version() + copy.folder().map(folder -> " (" + folder + ")").orElse(""));
            } else {
                releases.add(copy.bot().version());
            }
        }
        List<String> parts = new ArrayList<>();
        if (!dev.isEmpty()) {
            parts.add("dev " + String.join(", ", dev) + (devMode ? "" : ", linked in dev mode only"));
        }
        if (!releases.isEmpty()) parts.add("releases " + String.join(", ", releases));
        return bot.name() + " (" + bot.coordinate() + ") — " + String.join("; ", parts);
    }

    private static String linked(Port port, Path project, BotCalls.Link asked) {
        String name = Optional.ofNullable(asked.name()).map(String::strip).filter(n -> !n.isEmpty()).orElse(null);
        port.link(asked.bot(), asked.version(), name);
        // Linked, so the copy reads.
        CalledBot bot = CalledBot.of(Coordinate.parse(asked.bot()), asked.version());
        Optional<String> called = CalledBots.links(project).stream().filter(link -> link.bot().equals(bot))
                .findFirst().map(link -> "Linked as " + link.name() + ".");
        if (called.isPresent()) return called.get();
        return CalledBots.libraryLinks(project).stream()
                .filter(link -> link.bot().coordinate().equals(bot.coordinate())).findFirst()
                .map(link -> "Linked " + bot.artifactId() + " as a library-bot, named " + link.name() + ": "
                        + NEVER_CALLED + ".")
                .orElse("Linked " + bot.artifactId() + ".");
    }
}
