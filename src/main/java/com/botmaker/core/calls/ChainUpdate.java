// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.calls;

import com.botmaker.bot.calls.CalledBot;
import com.botmaker.core.calls.CalledBots.Source;
import com.botmaker.core.plugin.PluginHost;
import com.botmaker.java.grammar.ValueGrammar;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

/**
 * Updating a called bot to another version (spec {@code 2026-12-03-called-bot-inputs-design.md}): the pin moves, and
 * the caller gains a parameter of each type the new version takes from its caller ({@code @Param.FromCaller}) that it
 * has none of, as a link adds one ({@link CallLinks}). Nothing of the called bot's own parameters is the caller's.
 */
public final class ChainUpdate {

    /**
     * An update of {@code bot} from {@code fromVersion}, its pin now, to {@code toVersion}; {@code adds} names, as
     * {@code Group.method}, each parameter the caller would gain.
     */
    public record Update(CalledBot bot, String fromVersion, String toVersion, List<String> adds) {
        public Update {
            adds = List.copyOf(adds);
        }
    }

    private ChainUpdate() {}

    /** What updating {@code bot} to {@code newVersion} adds to the caller, the version looked for on this PC. */
    public static Update plan(Path caller, CalledBot bot, String newVersion, boolean devMode) throws IOException {
        return plan(caller, bot, newVersion, devMode, CalledBots.Places.ofThisPc(), PluginHost.grammar());
    }

    /** Thrown with why when {@code bot} is not linked, the version is not found, or the caller could not take it. */
    static Update plan(Path caller, CalledBot bot, String newVersion, boolean devMode, CalledBots.Places places,
                       ValueGrammar grammar) throws IOException {
        String from = CalledBots.links(caller).stream().filter(link -> link.bot().equals(bot))
                .map(CalledBots.Link::version).findFirst()
                .orElseThrow(() -> new IOException(bot.artifactId() + " is not a bot this one calls."));
        Source source = CalledBots.find(caller, bot, newVersion, devMode, places);
        if (source instanceof Source.Missing missing) {
            throw new IOException("Cannot update " + bot.artifactId() + ": " + missing.why() + ".");
        }
        CallLinks.Adding adding = CallLinks.adding(caller, bot, source, grammar);
        if (adding instanceof CallLinks.Adding.Refused(String why)) throw new IOException(why);
        return new Update(bot, from, newVersion, ((CallLinks.Adding.Adds) adding).names());
    }

    /** Makes {@code update}: links the new version, which adds what it takes that the caller lacks. */
    public static CallLinks.Outcome apply(Path caller, Update update, boolean devMode) throws IOException {
        return apply(caller, update, devMode, CalledBots.Places.ofThisPc(), PluginHost.grammar());
    }

    static CallLinks.Outcome apply(Path caller, Update update, boolean devMode, CalledBots.Places places,
                                   ValueGrammar grammar) throws IOException {
        return CallLinks.link(caller, update.bot(), update.toVersion(), devMode, places, grammar);
    }
}
