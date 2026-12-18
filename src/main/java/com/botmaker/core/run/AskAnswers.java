// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run;

import com.botmaker.plugin.api.ask.Answer;
import com.botmaker.plugin.api.ask.Question;
import com.botmaker.core.event.CoreEvent;

import java.util.List;
import java.util.Optional;

/**
 * What a client's answer to an open ask sends the run (2026-12-18, spec {@code 2026-12-12-ask-once-choices-design.md}):
 * a client answers a choice by its label and a plain value by the text typed, as it always has, and the core turns
 * that into what the contract's {@link Answer} reads, the label's position or the value's Java. An ask of an older kind
 * goes as given.
 */
public final class AskAnswers {
    private AskAnswers() {}

    /** The question {@code ask} carries, or empty for an ask of an older kind. */
    public static Optional<Question> question(CoreEvent.InputAsked ask) {
        Question.Kind kind = Question.Kind.fromId(ask.kind());
        if (kind == Question.Kind.UNKNOWN) return Optional.empty();
        return Optional.of(Question.of(kind, ask.prompt(), ask.choices(), ask.type(), Optional.of(ask.start())));
    }

    /**
     * The older kind a client draws {@code ask} as, which it answers by label or typed text: {@code choice} for a
     * choice (ordering several is the ask window's), {@code yes-no}, {@code whole}, {@code number} or {@code text} for
     * a plain value; {@code ask}'s own kind for an older one. Empty for a value no line of text answers: only the run's
     * window on its PC asks that.
     */
    public static Optional<String> drawnAs(CoreEvent.InputAsked ask) {
        Optional<Question> asked = question(ask);
        if (asked.isEmpty()) return Optional.of(ask.kind());
        Question question = asked.get();
        return switch (question.kind()) {
            case ONE, ORDERED -> Optional.of("choice");
            case VALUE -> !question.plain() ? Optional.empty() : Optional.of(switch (question.type()) {
                case "boolean", "java.lang.Boolean" -> "yes-no";
                case "int", "java.lang.Integer", "long", "java.lang.Long" -> "whole";
                case "double", "java.lang.Double" -> "number";
                default -> "text";
            });
            case UNKNOWN -> Optional.of(ask.kind());
        };
    }

    /**
     * What {@code given} sends the run asking {@code ask}: for a choice, the position of the label it equals (a single
     * pick; ordering several is the ask window's); for a plain value, its Java literal; for any other value, the Java
     * given; for an older kind, {@code given} itself. Empty when it does not answer the question.
     */
    public static Optional<String> wire(CoreEvent.InputAsked ask, String given) {
        if (given == null) return Optional.empty();
        Optional<Question> asked = question(ask);
        if (asked.isEmpty()) return Optional.of(given);
        Question question = asked.get();
        return switch (question.kind()) {
            case ONE, ORDERED -> {
                int position = question.labels().indexOf(given);
                yield position < 0 ? Optional.empty() : Optional.of(Answer.picks(List.of(position)).wire());
            }
            case VALUE -> question.plain() ? question.typed(given).map(Answer::wire)
                    : given.isBlank() ? Optional.empty() : Optional.of(given);
            case UNKNOWN -> Optional.of(given);
        };
    }
}
