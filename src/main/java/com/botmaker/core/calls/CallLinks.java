// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.calls;

import com.botmaker.bot.calls.CalledBot;
import com.botmaker.core.project.ProjectConfig;
import com.botmaker.core.project.UserLibrary;
import com.botmaker.core.services.MavenService;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

/**
 * A bot linked to call or unlinked, in the caller's pom (Studio owns it; spec {@code 2026-11-29-bot-contract-design.md}
 * §5.2): a {@code <type>bmk</type>} dependency excluding {@code *:*}, so nothing of the called bot reaches the caller's
 * classpath. A link is refused, in words, before anything is written: a bot calling itself, a cycle, a called bot
 * with the caller's base package, and a bot nobody serves at that version.
 *
 * <p>A link adds nothing to the caller (spec {@code 2026-12-03-called-bot-takes-design.md}): the called bot's
 * {@code Takes.java} is written into the caller's {@code calls/Bots.java} as a builder before each compile. Unlinking
 * removes nothing of the caller's.
 */
public final class CallLinks {

    /** What a link did. */
    public sealed interface Outcome {
        /** Written; {@code changed} is false when the pom already had that link. */
        record Linked(boolean changed) implements Outcome {}

        /** Not written, and why, as a sentence for the author. */
        record Refused(String why) implements Outcome {}
    }

    private CallLinks() {}

    /** Links {@code bot} at {@code version} from the bot in {@code caller}, looked for on this PC. */
    public static Outcome link(Path caller, CalledBot bot, String version, boolean devMode) throws IOException {
        return link(caller, bot, version, devMode, CalledBots.Places.ofThisPc());
    }

    static Outcome link(Path caller, CalledBot bot, String version, boolean devMode, CalledBots.Places places)
            throws IOException {
        Optional<CalledBot> self = CalledBots.coordinate(caller);
        if (self.filter(bot::equals).isPresent()) return new Outcome.Refused("A bot cannot call itself.");
        CalledBots.Source source = CalledBots.find(caller, bot, version, devMode, places);
        if (source instanceof CalledBots.Source.Missing missing) {
            return new Outcome.Refused("Cannot link " + bot.artifactId() + ": " + missing.why() + ".");
        }
        ProjectConfig config = ProjectConfig.forDirectory(caller);
        String base = config.mainPackage();
        if (CalledBots.basePackage(source).filter(base::equals).isPresent()) {
            return new Outcome.Refused(bot.artifactId() + " has the same base package as this bot (" + base
                    + "): their classes would be one another's.");
        }
        if (self.isPresent()) {
            CalledBots.Chain below = CalledBots.chainOf(caller, List.of(new CalledBots.Link(bot, version)), devMode,
                    places);
            boolean cycle = below.bots().stream().flatMap(linked -> CalledBots.linksOf(linked.source()).stream())
                    .anyMatch(link -> link.bot().equals(self.get()));
            if (cycle) {
                return new Outcome.Refused(bot.artifactId() + " already calls " + self.get().artifactId()
                        + ", directly or through a bot it calls: a call cannot go round.");
            }
        }
        return new Outcome.Linked(MavenService.linkBot(caller, new UserLibrary(bot.groupId(), bot.artifactId(), version)));
    }

    /** Removes the link to {@code bot}; answers whether there was one. */
    public static boolean unlink(Path caller, CalledBot bot) throws IOException {
        return MavenService.unlinkBot(caller, bot.groupId(), bot.artifactId());
    }
}
