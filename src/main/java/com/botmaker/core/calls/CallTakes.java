// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.calls;

import com.botmaker.core.calls.CallInputs.Input;
import com.botmaker.java.grammar.TypeNodes;
import com.botmaker.java.parse.JavaLevel;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * What a called bot takes from its caller, as a client shows it (spec {@code 2026-12-03-called-bot-inputs-design.md}
 * § Studio): each parameter it marks {@code @Param.FromCaller}, with the caller's parameters of its type. Read off both
 * bots' {@code starting-params/}, never run; a call's own {@code .with} is the code's, so several fits stay several.
 */
public final class CallTakes {

    private CallTakes() {}

    /**
     * One parameter the called bot takes.
     *
     * @param name its method's name in the called bot
     * @param type its type as written
     * @param fits the caller's parameters of that type, {@code Group.method}, in the caller's order
     */
    public record Taken(String name, String type, List<String> fits) {

        public Taken {
            fits = List.copyOf(fits);
        }

        /** {@code account · GoogleAccount ← Google.account}, or what is missing for a call to hand it one. */
        public String words() {
            String head = name + " · " + type;
            return switch (fits.size()) {
                case 0 -> head + " — this bot has none: add a parameter of that type";
                case 1 -> head + " ← " + fits.getFirst();
                default -> head + " — pick one with .with(…): " + String.join(", ", fits);
            };
        }
    }

    /** What the bot at {@code source} takes from {@code caller}; empty when either cannot be read. */
    public static List<Taken> of(Path caller, CalledBots.Source source) {
        try {
            List<Input> mine = CallInputs.own(JavaLevel.LATEST, caller);
            List<Taken> out = new ArrayList<>();
            for (Input taken : CallInputs.taken(JavaLevel.LATEST, source)) {
                out.add(new Taken(taken.method(), taken.typeWords(), mine.stream()
                        .filter(input -> TypeNodes.same(taken.type(), input.type())).map(Input::words).toList()));
            }
            return out;
        } catch (IOException | RuntimeException e) {
            return List.of();
        }
    }
}
