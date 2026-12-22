// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.server;

import com.botmaker.core.event.CoreEvent;
import com.botmaker.core.pilot.PilotRuns;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

/**
 * What the runs of every open bot ask, for the Remote Pilot (plan {@code 2026-12-22-botmaker-phone-app.md} phase 4): a
 * phone starts a bot beside the one the pilot was started on, and answers it too. Each run numbers its questions from
 * 1, so each is given a number of its own here, the same for as long as it is open.
 */
final class OpenAsks implements PilotRuns.Asks {

    /** One bot's questions, and whether it is the bot the pilot was started on. */
    record Bot(Path directory, PilotRuns.Asks asks, boolean served) {}

    /** A question by where it came from. */
    private record Source(Path directory, String runId, long id) {}

    private final Supplier<Collection<Bot>> bots;
    private final Map<Source, Long> numbers = new HashMap<>();
    private long last;

    OpenAsks(Supplier<Collection<Bot>> bots) {
        this.bots = bots;
    }

    @Override
    public synchronized List<CoreEvent.InputAsked> open() {
        List<CoreEvent.InputAsked> out = new ArrayList<>();
        Set<Source> now = new HashSet<>();
        for (Bot bot : bots.get()) {
            for (CoreEvent.InputAsked ask : bot.asks().open()) {
                // A question with no run id is taken for the served bot's own run: another's would be shown on it.
                if (ask.runId().isEmpty() && !bot.served()) continue;
                Source source = new Source(bot.directory(), ask.runId(), ask.id());
                now.add(source);
                out.add(new CoreEvent.InputAsked(numbers.computeIfAbsent(source, any -> ++last), ask.kind(),
                        ask.prompt(), ask.choices(), ask.line(), ask.runId(), ask.plugin(), ask.card(), ask.type(),
                        ask.start()));
            }
        }
        numbers.keySet().retainAll(now);
        return out;
    }

    @Override
    public Optional<String> answer(long id, String value) {
        Source asked;
        synchronized (this) {
            asked = numbers.entrySet().stream().filter(each -> each.getValue() == id).map(Map.Entry::getKey)
                    .findFirst().orElse(null);
        }
        if (asked == null) return Optional.of(OpenProject.ANSWERED_ELSEWHERE);
        for (Bot bot : bots.get()) {
            if (bot.directory().equals(asked.directory())) return bot.asks().answer(asked.id(), value);
        }
        return Optional.of("That bot is not running any more.");
    }
}
