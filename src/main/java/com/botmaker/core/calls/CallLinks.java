// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.calls;

import com.botmaker.bot.calls.CalledBot;
import com.botmaker.bot.params.Param;
import com.botmaker.core.calls.CallInputs.Input;
import com.botmaker.core.plugin.PluginHost;
import com.botmaker.core.project.ProjectConfig;
import com.botmaker.core.project.RunWritten;
import com.botmaker.core.project.UserLibrary;
import com.botmaker.core.project.params.JavaParameters;
import com.botmaker.core.services.MavenService;
import com.botmaker.java.grammar.ParamValues;
import com.botmaker.java.grammar.TypeNodes;
import com.botmaker.java.grammar.ValueGrammar;
import com.botmaker.java.parse.JavaLevel;
import org.eclipse.jdt.core.dom.TypeDeclaration;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * A bot linked to call or unlinked, in the caller's pom (Studio owns it; spec {@code 2026-11-29-bot-contract-design.md}
 * §5.2): a {@code <type>bmk</type>} dependency excluding {@code *:*}, so nothing of the called bot reaches the caller's
 * classpath. A link is refused, in words, before anything is written: a bot calling itself, a cycle, a called bot
 * with the caller's base package, a bot nobody serves at that version, and one whose {@code @Param.FromCaller}
 * parameters the caller could not hand it (spec {@code 2026-12-03-called-bot-inputs-design.md}).
 *
 * <p>For each type the called bot takes from its caller that the caller has no parameter of, the link adds one to the
 * caller's own group of the called bot's group's name, both copies, its value the type's blank. Unlinking removes
 * nothing of the caller's.
 */
public final class CallLinks {

    /** What a link did. */
    public sealed interface Outcome {
        /**
         * Written; {@code changed} is false when the pom already had that link and nothing was added. {@code added}
         * names, as {@code Group.method}, each parameter the caller gained for a type the called bot takes.
         */
        record Linked(boolean changed, List<String> added) implements Outcome {
            public Linked {
                added = List.copyOf(added);
            }

            /** Nothing added. */
            public static Linked of(boolean changed) {
                return new Linked(changed, List.of());
            }
        }

        /** Not written, and why, as a sentence for the author. */
        record Refused(String why) implements Outcome {}
    }

    /** What a link would add to the caller. */
    sealed interface Adding {
        /** Each parameter to add. */
        record Adds(List<Wanted> wanted) implements Adding {
            /** Each as {@code Group.method}. */
            List<String> names() {
                return wanted.stream().map(Wanted::words).toList();
            }
        }

        /** The called bot cannot be linked, and why. */
        record Refused(String why) implements Adding {}
    }

    /** A parameter the caller gains: in its own group {@code group}, the method {@code method} of {@code type}. */
    record Wanted(String group, String method, Class<?> type) {
        String words() {
            return group + "." + method;
        }
    }

    /** The folder of a bot's own groups in its {@code params} package. */
    private static final String OWN = "bot";

    private CallLinks() {}

    /** Links {@code bot} at {@code version} from the bot in {@code caller}, looked for on this PC. */
    public static Outcome link(Path caller, CalledBot bot, String version, boolean devMode) throws IOException {
        return link(caller, bot, version, devMode, CalledBots.Places.ofThisPc());
    }

    static Outcome link(Path caller, CalledBot bot, String version, boolean devMode, CalledBots.Places places)
            throws IOException {
        return link(caller, bot, version, devMode, places, PluginHost.grammar());
    }

    /** {@code grammar} writes the blank value of each parameter added. */
    static Outcome link(Path caller, CalledBot bot, String version, boolean devMode, CalledBots.Places places,
                        ValueGrammar grammar) throws IOException {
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
        Adding adding = adding(caller, bot, source, grammar);
        if (adding instanceof Adding.Refused(String why)) return new Outcome.Refused(why);
        // The parameters first, the pom last: a parameter that could not be written leaves the bot unlinked.
        List<String> added = new ArrayList<>();
        for (Wanted each : ((Adding.Adds) adding).wanted()) {
            if (JavaParameters.add(config, null, each.group(), each.method(), each.type(), null, "",
                    Param.Changes.OUTSIDE_RUN, grammar).isEmpty()) {
                return new Outcome.Refused("Cannot link " + bot.artifactId() + ": " + each.words()
                        + " could not be added" + (added.isEmpty() ? "" : " (" + String.join(", ", added)
                        + " was)") + ". Add a parameter of type " + each.type().getSimpleName()
                        + " by hand, then link again.");
            }
            added.add(each.words());
        }
        boolean changed = MavenService.linkBot(caller, new UserLibrary(bot.groupId(), bot.artifactId(), version));
        return new Outcome.Linked(changed || !added.isEmpty(), added);
    }

    /** Removes the link to {@code bot}; answers whether there was one. */
    public static boolean unlink(Path caller, CalledBot bot) throws IOException {
        return MavenService.unlinkBot(caller, bot.groupId(), bot.artifactId());
    }

    /**
     * What linking {@code bot}, found as {@code source}, would add to {@code caller}, the types known by
     * {@code grammar}.
     *
     * <p>
     * Refused when a marked parameter changes during a run or is a run-written group's, when two take one type (no
     * name decides between them, so a rename never changes what is handed), when the caller's group already has a
     * method of that name, or when no bound plugin knows the type the caller would need.
     */
    static Adding adding(Path caller, CalledBot bot, CalledBots.Source source, ValueGrammar grammar) {
        List<Input> taken;
        List<Input> mine;
        List<Input> named;
        try {
            taken = CallInputs.taken(JavaLevel.LATEST, source);
            mine = CallInputs.own(JavaLevel.LATEST, caller);
            // A name the private copy alone holds still takes the method: JavaParameters.add would refuse it.
            named = new ArrayList<>(mine);
            named.addAll(CallInputs.in(JavaLevel.LATEST,
                    ProjectConfig.forDirectory(caller).parametersPackageDir().resolve(OWN)));
        } catch (IOException e) {
            return new Adding.Refused("Cannot read the parameters " + bot.artifactId() + " takes: " + e.getMessage());
        }
        String theirs = bot.artifactId() + "'s ";
        for (Input input : taken) {
            TypeDeclaration group = (TypeDeclaration) input.declaration().getParent();
            if (ParamValues.changesOf(input.declaration()) == Param.Changes.DURING_RUN
                    || RunWritten.marks(group, PluginHost.classLoader())) {
                return new Adding.Refused(theirs + input.words() + " changes during its run: a parameter it takes"
                        + " from its caller cannot. Its author unmarks one of them.");
            }
        }
        for (int i = 0; i < taken.size(); i++) {
            for (int j = i + 1; j < taken.size(); j++) {
                if (TypeNodes.same(taken.get(i).type(), taken.get(j).type())) {
                    return new Adding.Refused(theirs + taken.get(i).words() + " and " + taken.get(j).words()
                            + " both take a " + taken.get(i).typeWords() + " from its caller: its author must give"
                            + " them distinct types.");
                }
            }
        }
        List<Wanted> wanted = new ArrayList<>();
        for (Input input : taken) {
            if (mine.stream().anyMatch(own -> TypeNodes.same(own.type(), input.type()))) continue;
            Optional<Input> clash = named.stream()
                    .filter(own -> own.group().equals(input.group()) && own.method().equals(input.method()))
                    .findFirst();
            if (clash.isPresent()) {
                return new Adding.Refused("This bot's " + clash.get().words() + " is a " + clash.get().typeWords()
                        + ", but " + theirs + input.words() + " takes a " + input.typeWords()
                        + ": add a parameter of that type, then link again.");
            }
            Optional<Class<?>> type = input.typeNames().stream().map(grammar::named).flatMap(Optional::stream)
                    .findFirst();
            if (type.isEmpty() || grammar.freshSpelling(type.get()).isEmpty()) {
                return new Adding.Refused(theirs + input.words() + " takes a " + input.typeWords()
                        + ", which no plugin of this bot writes: add the plugin, or a parameter of that type, then"
                        + " link again.");
            }
            wanted.add(new Wanted(input.group(), input.method(), type.get()));
        }
        return new Adding.Adds(wanted);
    }
}
