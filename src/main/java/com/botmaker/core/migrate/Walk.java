// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.migrate;

import com.botmaker.java.index.BotIndex;
import com.botmaker.java.index.nav.Refactor;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A bot carried over the releases between the ones it leaves and reaches, oldest first (2026-12-16, plan
 * {@code 2026-12-16-migration-rules-gaps.md} phase 4), so a bot that skips release N still meets N's rules: a plugin
 * ships a rule beside an element only in the release that deprecates it, and N+1 deletes both.
 *
 * <p>The bot's own rules come first, from the classpath it leaves straight to the one it reaches: its author wrote
 * them between those two. Then each release walked, and the target after them: the sources as the step before left
 * them, parsed against that classpath, and the rules the release the step leaves ships applied, unmarked. A plugin's
 * rule for an element the bot's own rule names is dropped there as anywhere ({@link Rules#resolved}). Last,
 * {@link Walked#last} is the migration from the classpath the bot leaves to the target over the sources as the walk
 * left them, which the caller finishes as a move of one step: what is broken is judged against the jars the bot
 * left, so an element a release between deleted with no rule is still seen, and seeds come only there. Nothing is
 * written: every step's files are kept in memory.
 */
public final class Walk {

    private Walk() {}

    /** One release the walk stops at: what a sentence calls it, and the bot's classpath with that release in it. */
    public record Step(String release, List<String> classpath) {

        public Step {
            classpath = List.copyOf(classpath);
        }
    }

    /**
     * What one step carried over: the uses its rules rewrote, and those they left, each with why.
     *
     * @param release the release whose rules these are, as its {@link Step} names it; {@code ""} for the bot's own
     * @param refused why none of its rewrites was kept, or {@code null} when they were or there were none
     */
    public record Carried(String release, int uses, List<Rewrite.Left> left, String refused) {

        public Carried {
            left = List.copyOf(left);
        }

        /** Whether these are the bot's own rules. */
        public boolean own() {
            return release.isEmpty();
        }
    }

    /**
     * Where a walk ends.
     *
     * @param last     the migration from the classpath the bot leaves to the target, over the sources as the walk
     *                 left them
     * @param rewrites each file the steps before {@code last} changed, its text after them
     * @param carried  what each step carried over, in order
     */
    public record Walked(Migration last, Map<Path, String> rewrites, List<Carried> carried) {

        public Walked {
            rewrites = Map.copyOf(rewrites);
            carried = List.copyOf(carried);
        }
    }

    /**
     * {@code now}, the bot over the classpath it leaves, which {@code leaving} names, walked through {@code between}
     * to {@code target}. With no release between, nothing is applied before {@link Walked#last}: the move of one step
     * it always was. May download a plugin's sources jar: off the FX thread.
     *
     * @param markable whether a use the bot's own rules leave has its function marked, as {@link Migration#plan} does
     */
    public static Walked over(BotIndex now, String leaving, List<Step> between, List<String> target,
                              boolean markable) {
        return over(now, leaving, between, target, markable, PluginRules.shared());
    }

    static Walked over(BotIndex now, String leaving, List<Step> between, List<String> target, boolean markable,
                       PluginRules shipping) {
        Migration last = Migration.of(now.against(target), now.classpath(), shipping);
        if (between.isEmpty()) return new Walked(last, Map.of(), List.of());
        Map<Path, String> sources = new LinkedHashMap<>(now.sources());
        Map<Path, String> rewrites = new LinkedHashMap<>();
        List<Carried> carried = new ArrayList<>();
        step("", last.own(markable), sources, rewrites, carried);
        List<Step> stops = new ArrayList<>(between);
        stops.add(new Step("", target));
        Step from = new Step(leaving, now.classpath());
        for (Step to : stops) {
            Migration at = Migration.of(now.replacing(sources).against(to.classpath()), from.classpath(), shipping);
            step(from.release(), at.carried(), sources, rewrites, carried);
            from = to;
        }
        return new Walked(Migration.of(now.replacing(sources).against(target), now.classpath(), shipping), rewrites,
                carried);
    }

    /** {@code result} kept: its files over {@code sources} and {@code rewrites}, and what it did, when it did any. */
    private static void step(String release, Rewrite.Result result, Map<Path, String> sources,
                             Map<Path, String> rewrites, List<Carried> carried) {
        int uses = 0;
        String refused = null;
        if (result.outcome() instanceof Refactor.Planned planned) {
            sources.putAll(planned.rewrites());
            rewrites.putAll(planned.rewrites());
            uses = result.applied().size();
        } else if (result.outcome() instanceof Refactor.Refused no
                && (!result.applied().isEmpty() || !result.left().isEmpty())) {
            // Nothing ready is no refusal; a plan that would break the bot is, and is said.
            refused = no.reason();
        }
        if (uses > 0 || !result.left().isEmpty() || refused != null) {
            carried.add(new Carried(release, uses, result.left(), refused));
        }
    }
}
