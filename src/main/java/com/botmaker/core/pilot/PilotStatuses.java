// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.pilot;

import com.botmaker.core.event.CoreEvent;
import com.botmaker.core.run.AskAnswers;
import com.botmaker.core.run.claims.StoredStatus;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

/**
 * The {@code status} message of each run a phone may see (spec {@code 2026-11-29-run-waits-on-you-design.md}): every
 * plugin's card of the run, as the registry keeps it, with its first picture read from the registry's folder, and the
 * run's open question (the first, when a run asks several at once; the next shows once it is answered). A picture's
 * file never changes once written (its name is random), so each is read once and kept while a card still names it; a
 * read that failed is tried again. Not thread-safe: the pilot builds them under its runs' lock.
 */
final class PilotStatuses {

    /** A picture bigger than a status may carry (512 KB, spec § Contract) is a file another process wrote wrong. */
    static final long PICTURE_MAX = 512 * 1024;

    private final Map<String, Optional<PilotMessages.Picture>> read = new HashMap<>();
    private PilotWakes.NeedsUser shown = PilotWakes.NeedsUser.NOTHING;

    /** What the last {@link #messages} put in a message that needs the user. */
    PilotWakes.NeedsUser needsUser() {
        return shown;
    }

    /**
     * Each run's {@code status} message by run id: the listed runs that tell a status or ask, then an ask of a run the
     * list does not hold. An ask with no run id is the open project's own run's: {@code viewed} when listed, else "".
     *
     * @param statuses each run's status per plugin coordinate
     * @param folder   where the statuses' pictures are files; empty sends no picture
     */
    Map<String, String> messages(List<PilotRuns.Listed> live, String viewed,
                                 Map<String, Map<String, StoredStatus>> statuses, Optional<Path> folder,
                                 List<CoreEvent.InputAsked> asks) {
        Map<String, CoreEvent.InputAsked> askOf = new LinkedHashMap<>();
        for (CoreEvent.InputAsked ask : asks) {
            String run = ask.runId().isEmpty() ? (viewed == null ? "" : viewed) : ask.runId();
            askOf.putIfAbsent(run, ask);
        }
        Set<String> used = new HashSet<>();
        Set<Long> drawn = new HashSet<>();
        Map<PilotWakes.Wait, String> waits = new HashMap<>();
        Map<String, String> messages = new LinkedHashMap<>();
        for (PilotRuns.Listed run : live) {
            Map<String, StoredStatus> told = statuses.getOrDefault(run.id(), Map.of());
            List<PilotMessages.Card> cards = cards(told, folder, used);
            told.forEach((plugin, status) -> {
                if (!status.waits() || status.headline().isEmpty()) return;
                waits.put(PilotWakes.Wait.of(run.id(), plugin, status),
                        status.pictures().isEmpty() ? "" : status.pictures().getFirst().caption());
            });
            CoreEvent.InputAsked ask = askOf.remove(run.id());
            if (cards.isEmpty() && ask == null) continue;
            messages.put(run.id(), PilotMessages.statusJson(run.id(), cards, wire(ask, drawn)));
        }
        askOf.forEach((run, ask) -> messages.put(run, PilotMessages.statusJson(run, List.of(), wire(ask, drawn))));
        read.keySet().retainAll(used);
        shown = new PilotWakes.NeedsUser(Set.copyOf(drawn), Map.copyOf(waits));
        return messages;
    }

    /** The cards of one run, by plugin coordinate so a phone's order holds between reads. */
    private List<PilotMessages.Card> cards(Map<String, StoredStatus> of, Optional<Path> folder, Set<String> used) {
        List<PilotMessages.Card> cards = new ArrayList<>();
        new TreeMap<>(of).forEach((plugin, status) -> {
            if (status.headline().isEmpty()) return;
            PilotMessages.Picture picture = status.pictures().isEmpty() || folder.isEmpty() ? null
                    : picture(status.pictures().getFirst(), folder.get(), used).orElse(null);
            cards.add(new PilotMessages.Card(plugin, status.headline(), status.done(), status.total(),
                    status.facts().stream().map(fact -> new PilotMessages.Fact(fact.name(), fact.value())).toList(),
                    picture, status.waits()));
        });
        return cards;
    }

    private Optional<PilotMessages.Picture> picture(StoredStatus.Shot shot, Path folder, Set<String> used) {
        used.add(shot.file());
        Optional<PilotMessages.Picture> known = read.get(shot.file());
        if (known != null) return known;
        Optional<Path> path = shot.in(folder);
        try {
            Optional<PilotMessages.Picture> got = path.isEmpty() ? Optional.empty() : load(path.get(), shot.caption());
            read.put(shot.file(), got);
            return got;
        } catch (IOException notYet) {
            // Not written yet, or swept with its run: the card shows without it, and the next read tries again.
            return Optional.empty();
        }
    }

    private static Optional<PilotMessages.Picture> load(Path path, String caption) throws IOException {
        String name = path.getFileName().toString().toLowerCase();
        String mime = name.endsWith(".png") ? "image/png"
                : name.endsWith(".jpg") || name.endsWith(".jpeg") ? "image/jpeg" : null;
        if (mime == null || Files.size(path) > PICTURE_MAX) return Optional.empty();
        return Optional.of(new PilotMessages.Picture(Base64.getEncoder().encodeToString(Files.readAllBytes(path)),
                mime, caption));
    }

    /**
     * The ask as the phone draws it: a newer kind as the older one it answers by label or text
     * ({@link AskAnswers#drawnAs}); none for a value only the PC's window asks, whose card still shows the run waits.
     */
    private static PilotMessages.Ask wire(CoreEvent.InputAsked ask, Set<Long> drawn) {
        if (ask == null) return null;
        PilotMessages.Ask wired = AskAnswers.drawnAs(ask)
                .map(kind -> new PilotMessages.Ask(ask.id(), kind, ask.prompt(), ask.choices()))
                .orElse(null);
        if (wired != null) drawn.add(ask.id());
        return wired;
    }
}
