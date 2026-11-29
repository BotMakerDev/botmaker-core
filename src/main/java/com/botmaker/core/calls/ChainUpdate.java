// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.calls;

import com.botmaker.bot.calls.CalledBot;
import com.botmaker.core.calls.CalledBots.Source;
import com.botmaker.core.calls.ChainParams.Decision;
import com.botmaker.java.grammar.ParamsFitter;
import com.botmaker.java.grammar.SourceParser;
import com.botmaker.java.grammar.TypeNodes;
import com.botmaker.java.parse.JavaLevel;
import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import org.eclipse.jdt.core.dom.CompilationUnit;
import org.eclipse.jdt.core.dom.MethodDeclaration;
import org.eclipse.jdt.core.dom.Type;
import org.eclipse.jdt.core.dom.TypeDeclaration;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Updating a called bot to another version (spec {@code 2026-11-29-bot-contract-design.md} §5.6): the pin moves, and the
 * caller's copy of its parameters refits at the next compile. A parameter the new version adds comes with its starting
 * value; one it renamed by its own {@code @Migrate} rule keeps the caller's value. One gone with no rule is asked:
 * {@link Choice.Becomes} keeps the caller's rename rule in its copy, which wins over the bot's; {@link Choice.Drop}
 * lets it go, value and all; left unanswered, the method stays in the caller's copy while the caller's code names it,
 * noted {@code no longer used by <bot> <version>}. Code naming a parameter gone fails to compile, and is repaired as any
 * other.
 *
 * <p>Each parameter is {@code Group.method}, a group being a class of the bot's {@code starting-params/bot/}.
 */
public final class ChainUpdate {

    /** What the update does to one parameter of the caller's copy. */
    public sealed interface Change {
        String parameter();

        /** A parameter the new version adds, at its starting value. */
        record Added(String parameter) implements Change {}

        /** {@code from} renamed {@code parameter} by the bot's own rule: the caller's value moves with it. */
        record Carried(String from, String parameter) implements Change {}

        /** A parameter the new version lacks, with no rule; {@code candidates} the added ones it may have become. */
        record Gone(String parameter, List<String> candidates) implements Change {
            public Gone {
                candidates = List.copyOf(candidates);
            }
        }
    }

    /** An update of {@code bot} from {@code fromVersion}, its pin now, to {@code toVersion}. */
    public record Update(CalledBot bot, String fromVersion, String toVersion, List<Change> changes) {
        public Update {
            changes = List.copyOf(changes);
        }

        /** The parameters the update asks about. */
        public List<Change.Gone> gone() {
            return changes.stream().filter(Change.Gone.class::isInstance).map(Change.Gone.class::cast).toList();
        }
    }

    /** The caller's answer for a parameter gone; crosses to the core in {@code Request.ApplyUpdate}. */
    @JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "choice")
    @JsonSubTypes({
            @JsonSubTypes.Type(value = Choice.Becomes.class, name = "becomes"),
            @JsonSubTypes.Type(value = Choice.Drop.class, name = "drop")})
    public sealed interface Choice {
        /** It became {@code newParameter}, one of its {@link Change.Gone#candidates}. */
        record Becomes(String newParameter) implements Choice {}

        /** It goes, value and all. */
        record Drop() implements Choice {}
    }

    private ChainUpdate() {}

    /** What updating {@code bot} to {@code newVersion} does to the caller's copy, the version looked for on this PC. */
    public static Update plan(Path caller, CalledBot bot, String newVersion, boolean devMode) throws IOException {
        return plan(caller, bot, newVersion, devMode, CalledBots.Places.ofThisPc());
    }

    static Update plan(Path caller, CalledBot bot, String newVersion, boolean devMode, CalledBots.Places places)
            throws IOException {
        String from = CalledBots.links(caller).stream().filter(link -> link.bot().equals(bot))
                .map(CalledBots.Link::version).findFirst()
                .orElseThrow(() -> new IOException(bot.artifactId() + " is not a bot this one calls."));
        Source source = CalledBots.find(caller, bot, newVersion, devMode, places);
        if (source instanceof Source.Missing missing) {
            throw new IOException("Cannot update " + bot.artifactId() + ": " + missing.why() + ".");
        }
        Map<String, Type> had = new LinkedHashMap<>();
        Path copy = caller.resolve(ParamsFitter.STARTING).resolve(ChainParams.folderOf(bot));
        try (Stream<Path> files = Files.isDirectory(copy) ? Files.list(copy) : Stream.empty()) {
            for (Path file : files.filter(f -> f.toString().endsWith(".java")).sorted().toList()) {
                readGroup(Files.readString(file), had, new LinkedHashMap<>());
            }
        }
        Map<String, Type> now = new LinkedHashMap<>();
        Map<String, Rule> rules = new LinkedHashMap<>();
        for (String text : ChainParams.groupsOf(source).values()) {
            ChainParams.copy(JavaLevel.LATEST, text, "copy", bot, new ArrayList<>())
                    .ifPresent(copied -> readGroup(copied, now, rules));
        }
        List<Change> changes = new ArrayList<>();
        Set<String> carried = new HashSet<>();
        for (Map.Entry<String, Type> each : now.entrySet()) {
            String name = each.getKey();
            if (had.containsKey(name)) continue;
            Rule rule = rules.values().stream()
                    .filter(r -> r.to().equals(name) && had.containsKey(r.from()) && !now.containsKey(r.from())
                            && !carried.contains(r.from()) && TypeNodes.same(r.type(), had.get(r.from()))
                            && TypeNodes.same(r.type(), each.getValue()))
                    .findFirst().orElse(null);
            if (rule != null) {
                carried.add(rule.from());
                changes.add(new Change.Carried(rule.from(), name));
            } else {
                changes.add(new Change.Added(name));
            }
        }
        for (Map.Entry<String, Type> each : had.entrySet()) {
            String name = each.getKey();
            if (now.containsKey(name) || carried.contains(name)) continue;
            String group = groupOf(name);
            List<String> candidates = changes.stream().filter(Change.Added.class::isInstance)
                    .map(Change::parameter)
                    .filter(added -> groupOf(added).equals(group) && TypeNodes.same(now.get(added), each.getValue()))
                    .toList();
            changes.add(new Change.Gone(name, candidates));
        }
        return new Update(bot, from, newVersion, changes);
    }

    /**
     * Makes {@code update}: moves the pin, and keeps each answer of {@code choices}, by gone parameter, for the next
     * fit; a gone parameter not answered is kept while named. Refused, and nothing written, when an answer is about no
     * gone parameter, names a parameter it cannot have become or one another answer became, when a parameter is gone
     * but the caller holds no copy to keep the answers in, or when the link is refused.
     */
    public static CallLinks.Outcome apply(Path caller, Update update, Map<String, Choice> choices, boolean devMode)
            throws IOException {
        return apply(caller, update, choices, devMode, CalledBots.Places.ofThisPc());
    }

    static CallLinks.Outcome apply(Path caller, Update update, Map<String, Choice> choices, boolean devMode,
                                   CalledBots.Places places) throws IOException {
        Map<String, Change.Gone> gone = new LinkedHashMap<>();
        update.gone().forEach(g -> gone.put(g.parameter(), g));
        if (!gone.isEmpty() && !ChainParams.holdsCopy(caller, update.bot())) {
            return new CallLinks.Outcome.Refused("This bot keeps no copy of " + update.bot().artifactId()
                    + "'s parameters to keep the answers in: compile it once, then update.");
        }
        Set<String> becoming = new HashSet<>();
        for (Map.Entry<String, Choice> answer : choices.entrySet()) {
            if (answer.getValue() instanceof Choice.Becomes(String to) && !becoming.add(to)) {
                return new CallLinks.Outcome.Refused("Two parameters cannot both become " + to + ".");
            }
        }
        for (Map.Entry<String, Choice> answer : choices.entrySet()) {
            Change.Gone asked = gone.get(answer.getKey());
            if (asked == null) {
                return new CallLinks.Outcome.Refused(answer.getKey() + " is not a parameter this update removes.");
            }
            if (answer.getValue() instanceof Choice.Becomes(String to) && !asked.candidates().contains(to)) {
                return new CallLinks.Outcome.Refused(answer.getKey() + " cannot become " + to
                        + ": it is no parameter " + update.bot().artifactId() + " " + update.toVersion()
                        + " adds to its group at its type.");
            }
        }
        CallLinks.Outcome linked = CallLinks.link(caller, update.bot(), update.toVersion(), devMode, places);
        if (linked instanceof CallLinks.Outcome.Refused) return linked;
        List<Decision> decisions = new ArrayList<>();
        Set<String> forgotten = new HashSet<>();
        String why = "no longer used by " + update.bot().artifactId() + " " + update.toVersion();
        for (Change.Gone asked : gone.values()) {
            switch (choices.get(asked.parameter())) {
                case null -> decisions.add(new Decision(Decision.Decided.KEPT, asked.parameter(), why));
                case Choice.Becomes(String to) -> decisions.add(new Decision(Decision.Decided.BECOMES, asked.parameter(), to));
                case Choice.Drop() -> forgotten.add(asked.parameter());
            }
        }
        ChainParams.decide(caller, update.bot(), decisions, forgotten);
        return linked;
    }

    /** A rename rule of a group: {@code from} became {@code to}, at {@code type}. */
    private record Rule(String from, String to, Type type) {}

    /** Each parameter of the group in {@code text} into {@code parameters}, each rename rule into {@code rules}. */
    private static void readGroup(String text, Map<String, Type> parameters, Map<String, Rule> rules) {
        CompilationUnit unit = SourceParser.parse(JavaLevel.LATEST, text);
        for (Object each : unit.types()) {
            if (!(each instanceof TypeDeclaration group) || group.isInterface()) continue;
            String name = group.getName().getIdentifier();
            for (MethodDeclaration method : group.getMethods()) {
                String parameter = name + "." + method.getName().getIdentifier();
                if (ParamsFitter.isParameter(method)) parameters.put(parameter, method.getReturnType2());
                ParamsFitter.renameTarget(method).ifPresent(to ->
                        rules.putIfAbsent(parameter, new Rule(parameter, name + "." + to, method.getReturnType2())));
            }
            return;
        }
    }

    private static String groupOf(String parameter) {
        return parameter.substring(0, parameter.indexOf('.'));
    }
}
