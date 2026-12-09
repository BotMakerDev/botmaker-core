// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.calls;

import com.botmaker.bot.Coordinate;
import com.botmaker.bot.calls.CalledBot;
import com.botmaker.core.project.ProjectConfig;
import com.botmaker.core.project.UserLibrary;
import com.botmaker.core.services.MavenService;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * A copy of a bot linked to call or unlinked, in the caller's pom (Studio owns it; spec
 * {@code 2026-12-09-called-bot-copies-design.md}): a property {@code botmaker.call.<NAME>} =
 * {@code groupId:artifactId:version}, so nothing of the called bot reaches the caller's classpath, and several versions
 * of one bot are several links. A library-bot is linked as a {@code <type>bmk</type>} dependency, one version only,
 * its name ignored. A link is refused, in words, before anything is written: a bot calling itself, a cycle, a called
 * bot with the caller's base package, a bot nobody serves at that version, a copy linked already, and a name taken.
 *
 * <p>A link adds nothing to the caller (spec {@code 2026-12-03-called-bot-takes-design.md}): the called bot's
 * parameters are written into the caller's {@code calls/Bots.java} as a builder before each compile. Unlinking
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

    /** Links the copy {@code bot} from the bot in {@code caller}, as {@code name} or the next free default. */
    public static Outcome link(Path caller, CalledBot bot, Optional<String> name, boolean devMode) throws IOException {
        return link(caller, bot, name, devMode, CalledBots.Places.ofThisPc());
    }

    /** Links the copy {@code bot} from the bot in {@code caller}, looked for in {@code places}. */
    public static Outcome link(Path caller, CalledBot bot, Optional<String> name, boolean devMode,
                               CalledBots.Places places) throws IOException {
        Optional<Coordinate> self = CalledBots.coordinate(caller);
        if (self.filter(bot.coordinate()::equals).isPresent()) return new Outcome.Refused("A bot cannot call itself.");
        if (name.isPresent() && !LinkNames.valid(name.get())) {
            return new Outcome.Refused(name.get() + " is no link name: UPPER_SNAKE, a letter first.");
        }
        CalledBots.Source source = CalledBots.find(caller, bot, devMode, places);
        if (source instanceof CalledBots.Source.Missing missing) {
            return new Outcome.Refused("Cannot link " + bot.artifactId() + ": " + missing.why() + ".");
        }
        Optional<Outcome> twin = samePackage(caller, bot, source);
        if (twin.isPresent()) return twin.get();
        if (LinkedLibraries.isLibrary(source)) return linkLibrary(caller, bot);
        return linkCall(caller, bot, name, devMode, places, CalledBots.links(caller));
    }

    /**
     * Moves the link {@code name} to {@code version}, with a link's checks; a library-bot's link, named by its
     * default name, moves its one version. Refused when no link has that name.
     */
    public static Outcome update(Path caller, String name, String version, boolean devMode) throws IOException {
        return update(caller, name, version, devMode, CalledBots.Places.ofThisPc());
    }

    static Outcome update(Path caller, String name, String version, boolean devMode, CalledBots.Places places)
            throws IOException {
        List<CalledBots.Link> existing = CalledBots.links(caller);
        Optional<CalledBots.Link> call = existing.stream().filter(link -> link.name().equals(name)).findFirst();
        Optional<CalledBots.Link> library = call.isPresent() ? Optional.empty()
                : CalledBots.libraryLinks(caller).stream().filter(link -> link.name().equals(name)).findFirst();
        Optional<CalledBots.Link> old = call.or(() -> library);
        if (old.isEmpty()) return new Outcome.Refused(name + " is no link of this bot.");
        CalledBot bot;
        try {
            bot = CalledBot.of(old.get().bot().coordinate(), version);
        } catch (IllegalArgumentException bad) {
            return new Outcome.Refused(version + " is no version.");
        }
        if (bot.equals(old.get().bot())) return new Outcome.Linked(false);
        CalledBots.Source source = CalledBots.find(caller, bot, devMode, places);
        if (source instanceof CalledBots.Source.Missing missing) {
            return new Outcome.Refused("Cannot link " + bot.artifactId() + ": " + missing.why() + ".");
        }
        Optional<Outcome> twin = samePackage(caller, bot, source);
        if (twin.isPresent()) return twin.get();
        if (LinkedLibraries.isLibrary(source) != library.isPresent()) {
            return new Outcome.Refused(bot.artifactId() + " " + version + (library.isPresent()
                    ? " is no library-bot, as the linked version is: unlink it and link this one."
                    : " is a library-bot, which is never called: unlink " + name + " and link this one."));
        }
        if (library.isPresent()) {
            return new Outcome.Linked(MavenService.linkLibraryBot(caller,
                    new UserLibrary(bot.groupId(), bot.artifactId(), bot.version())));
        }
        List<CalledBots.Link> others = existing.stream().filter(link -> !link.name().equals(name)).toList();
        return linkCall(caller, bot, Optional.of(name), devMode, places, others);
    }

    private static Outcome linkCall(Path caller, CalledBot bot, Optional<String> name, boolean devMode,
                                    CalledBots.Places places, List<CalledBots.Link> existing) throws IOException {
        Optional<Coordinate> self = CalledBots.coordinate(caller);
        Optional<CalledBots.Link> same = existing.stream().filter(link -> link.bot().equals(bot)).findFirst();
        if (same.isPresent() && name.filter(n -> !n.equals(same.get().name())).isPresent()) {
            return new Outcome.Refused(bot.artifactId() + " " + bot.version() + " is already linked as "
                    + same.get().name() + ".");
        }
        if (same.isPresent()) return new Outcome.Linked(false);
        // A library-bot's link is named too (unlink, update): its name is taken as well, but for this bot's own old
        // dependency, which the link drops.
        List<CalledBots.Link> taken = new ArrayList<>(existing);
        CalledBots.libraryLinks(caller).stream().filter(link -> !link.bot().coordinate().equals(bot.coordinate()))
                .forEach(taken::add);
        String chosen = name.orElseGet(() -> LinkNames.next(bot, taken));
        if (taken.stream().anyMatch(link -> link.name().equals(chosen))) {
            return new Outcome.Refused(chosen + " already names another linked bot.");
        }
        if (self.isPresent()) {
            CalledBots.Chain below = CalledBots.chainOf(caller, List.of(new CalledBots.Link(chosen, bot)), devMode,
                    places);
            boolean cycle = below.bots().stream().flatMap(linked -> CalledBots.linksOf(linked.source()).stream())
                    .anyMatch(link -> link.bot().coordinate().equals(self.get()));
            if (cycle) {
                return new Outcome.Refused(bot.artifactId() + " already calls " + self.get().artifactId()
                        + ", directly or through a bot it calls: a call cannot go round.");
            }
        }
        return new Outcome.Linked(MavenService.linkCall(caller, chosen, bot.groupId(), bot.artifactId(),
                bot.version()));
    }

    /** A refusal when {@code bot}, found at {@code source}, has the caller's base package. */
    private static Optional<Outcome> samePackage(Path caller, CalledBot bot, CalledBots.Source source) {
        String base = ProjectConfig.forDirectory(caller).mainPackage();
        return CalledBots.basePackage(source).filter(base::equals).map(same -> new Outcome.Refused(bot.artifactId()
                + " has the same base package as this bot (" + base + "): their classes would be one another's."));
    }

    private static Outcome linkLibrary(Path caller, CalledBot bot) throws IOException {
        boolean other = CalledBots.libraryLinks(caller).stream()
                .anyMatch(link -> link.bot().coordinate().equals(bot.coordinate()) && !link.bot().equals(bot));
        if (other) {
            return new Outcome.Refused(bot.artifactId()
                    + " is a library-bot on this bot's classpath: one version only. Unlink the other first.");
        }
        return new Outcome.Linked(MavenService.linkLibraryBot(caller,
                new UserLibrary(bot.groupId(), bot.artifactId(), bot.version())));
    }

    /**
     * Removes the call link {@code name}, else the library-bot link of that default name; answers whether there was
     * one.
     */
    public static boolean unlink(Path caller, String name) throws IOException {
        if (MavenService.unlinkCall(caller, name)) return true;
        Optional<CalledBot> library = CalledBots.libraryLinks(caller).stream()
                .filter(link -> link.name().equals(name)).map(CalledBots.Link::bot).findFirst();
        return library.isPresent()
                && MavenService.unlinkLibraryBot(caller, library.get().groupId(), library.get().artifactId());
    }
}
