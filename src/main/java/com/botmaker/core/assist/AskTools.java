// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.assist;

import com.botmaker.bot.secrets.Secret;
import com.botmaker.core.event.CoreEvent;
import com.botmaker.core.run.AskAnswers;
import com.botmaker.plugin.api.ask.Question;
import com.botmaker.plugin.api.assist.AssistantTool;
import com.botmaker.plugin.api.assist.Describe;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static com.botmaker.core.assist.McpTools.said;

/**
 * What the run asks its user, by tool (2026-12-18, plan {@code 2026-12-12-ask-once-choices.md} phase 2): {@code
 * run_state} lists each open question, {@code answer} answers one by id. The first answer wins, whichever client gives
 * it. A secret is never answered here, only on the PC that asks.
 */
final class AskTools {

    private AskTools() {}

    record Answer(@Describe("its id from run_state") Long ask,
                  @Describe(value = "a choice's label; ordered: labels, most wanted first", optional = true)
                  List<String> picks,
                  @Describe(value = "a value: as typed if plain (12, true, text), else as a slot takes it",
                          optional = true) String value) {
    }

    static AssistantTool<?> tool(BotRuns runs) {
        return said("answer", "Answer what the run asks, by run_state's id.",
                Answer.class, call -> answered(runs, call));
    }

    /** {@code asks} as run_state lists them after its state; empty with none. */
    static String listed(List<CoreEvent.InputAsked> asks) {
        if (asks.isEmpty()) return "";
        StringBuilder out = new StringBuilder(asks.size() == 1 ? "It asks:" : "It asks " + asks.size() + " questions:");
        for (CoreEvent.InputAsked ask : asks) out.append("\n- ").append(line(ask));
        return out.append("\nanswer gives one.").toString();
    }

    /** One question: its id, kind, prompt, and its labels or its type. */
    static String line(CoreEvent.InputAsked ask) {
        Optional<Question> question = AskAnswers.question(ask);
        String kind = question.map(q -> q.kind().id()).orElse(ask.kind());
        StringBuilder out = new StringBuilder("ask ").append(ask.id()).append(", ").append(kind).append(": \"")
                .append(ask.prompt()).append('"');
        if (!ask.choices().isEmpty()) {
            out.append(", choices ").append(String.join(", ", ask.choices().stream().map(c -> "\"" + c + "\"")
                    .toList()));
        }
        if (!ask.type().isBlank()) {
            out.append(", type ").append(ask.type());
            // A secret's start is never shown.
            if (secret(ask)) out.append(" (a secret: answered only on the PC that asks)");
            else if (!ask.start().isBlank()) out.append(", starting at ").append(ask.start());
        }
        if (!ask.runId().isEmpty()) out.append(", run ").append(ask.runId());
        return out.toString();
    }

    static String answered(BotRuns runs, Answer call) {
        if (call.ask() == null) throw new IllegalArgumentException("Give the question's id, from run_state.");
        CoreEvent.InputAsked ask = runs.asks().stream().filter(open -> open.id() == call.ask()).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Question " + call.ask()
                        + " is not asked now: answered already, or its run ended. run_state lists those asked."));
        if (secret(ask)) {
            throw new IllegalArgumentException("A secret is never answered by tool: the user answers it on the PC "
                    + "that asks.");
        }
        String given = given(ask, call);
        if (AskAnswers.wire(ask, given).isEmpty()) {
            throw new IllegalArgumentException("That does not answer \"" + ask.prompt() + "\": " + line(ask) + ".");
        }
        Optional<String> refused = runs.answer(ask.id(), given);
        if (refused.isPresent()) throw new IllegalArgumentException(refused.get());
        return "Answered \"" + ask.prompt() + "\".";
    }

    /** What {@code call} answers {@code ask} with, as {@link AskAnswers#wire} reads it. */
    private static String given(CoreEvent.InputAsked ask, Answer call) {
        List<String> picks = call.picks() == null ? List.of() : new ArrayList<>(call.picks());
        boolean choice = !ask.choices().isEmpty();
        if (choice) {
            if (picks.isEmpty() && call.value() != null) picks.add(call.value());
            if (picks.isEmpty()) throw new IllegalArgumentException("Give picks: one of " + line(ask) + ".");
            return AskAnswers.picked(picks);
        }
        if (call.value() == null) {
            if (picks.size() == 1) return picks.getFirst();
            throw new IllegalArgumentException("Give value: " + line(ask) + ".");
        }
        return call.value();
    }

    /** Whether {@code ask} asks a secret, which no tool answers. */
    private static boolean secret(CoreEvent.InputAsked ask) {
        return ask.type().equals(Secret.class.getName());
    }
}
