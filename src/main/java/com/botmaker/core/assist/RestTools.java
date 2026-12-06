// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.assist;

import com.botmaker.core.run.claims.RunRegistry;
import com.botmaker.plugin.api.assist.AgentReply;
import com.botmaker.plugin.api.assist.AssistantTool;
import com.botmaker.plugin.api.assist.Describe;

import java.util.List;
import java.util.Optional;

/**
 * {@code rests} (2026-12-06, spec {@code 2026-12-06-tool-walks-and-rests-design.md} § Rests): the pool candidates a run
 * rested, which no run of any bot on this PC is dealt until their time, listed and cleared. A rest's words name its
 * element as a run's row holds it, an e-mail address masked ({@link RunRegistry.Rest#words}).
 */
final class RestTools {

    /** {@code rests}' actions. */
    sealed interface Rests {
        @Describe("every rest not past its time: its id, the bot whose run rested it, and its words")
        record List() implements Rests {
        }

        @Describe("end a rest now, so the next start may deal its candidate; no id ends every rest")
        record Clear(@Describe(value = "the rest's id, as list gives it", optional = true) String id)
                implements Rests {
        }
    }

    private RestTools() {}

    /** The {@code rests} tool over {@code registry}. */
    static AssistantTool<AssistantTool.OneOf<Rests>> tool(RunRegistry registry) {
        return AssistantTool.named("rests").describedAs("The pool candidates a run rested (an account Google locked "
                        + "for hours): no run of any bot on this computer is dealt one until its time. list, clear.")
                .takesOneOf(Rests.class).handledBy((action, context) -> reply(registry, action));
    }

    private static AgentReply reply(RunRegistry registry, Rests action) {
        try {
            return AgentReply.text(switch (action) {
                case Rests.List ignored -> listed(registry.rests(), "Nothing rests.");
                case Rests.Clear clear -> {
                    Optional<String> id = Optional.ofNullable(clear.id()).map(String::strip)
                            .filter(text -> !text.isEmpty());
                    List<RunRegistry.Rest> ended = registry.clear(id);
                    if (ended.isEmpty()) {
                        throw new IllegalArgumentException(id.map(one -> "no rest " + one + "; list names them")
                                .orElse("nothing rests"));
                    }
                    yield "Ended:\n" + listed(ended, "");
                }
            });
        } catch (IllegalArgumentException e) {
            return AgentReply.refused("REFUSED: " + e.getMessage());
        } catch (RuntimeException e) {
            return AgentReply.refused("the rests could not be read: " + e.getMessage());
        }
    }

    private static String listed(List<RunRegistry.Rest> rests, String none) {
        if (rests.isEmpty()) return none;
        return String.join("\n", rests.stream()
                .map(rest -> rest.id() + "  " + rest.bot() + "  " + rest.words()).toList());
    }
}
