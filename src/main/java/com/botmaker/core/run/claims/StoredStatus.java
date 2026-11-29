// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run.claims;

import com.botmaker.shared.ipc.TelemetryEvent;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * One plugin's status of a live run as the registry keeps it (spec {@code 2026-11-29-run-waits-on-you-design.md}):
 * the plugin's headline, progress, facts and whether the run waits on its user, its pictures as files beside the run's
 * entry, named here. Any process reads it; the run's own writer (the core for a run it relays, else the run's agent)
 * replaces it.
 *
 * @param pictures each picture's file, by name in the registry's folder, and caption
 * @param atMillis when it was told, epoch millis
 */
public record StoredStatus(String headline, int done, int total, List<Fact> facts, List<Shot> pictures,
                           boolean waits, long atMillis) {

    public StoredStatus {
        headline = headline == null ? "" : headline;
        facts = facts == null ? List.of() : List.copyOf(facts);
        pictures = pictures == null ? List.of() : List.copyOf(pictures);
    }

    /** {@code status} as kept, its pictures the files {@code pictures} name; told now. */
    public static StoredStatus of(TelemetryEvent.Status status, List<Shot> pictures) {
        return new StoredStatus(status.headline(), status.done(), status.total(), status.facts().stream()
                .map(fact -> new Fact(fact.name(), fact.value())).toList(), pictures, status.waits(),
                System.currentTimeMillis());
    }

    /** The headline, then each fact as {@code name: value}, joined by {@code " · "}: a surface of text only. */
    public String words() {
        StringBuilder line = new StringBuilder(headline);
        for (Fact fact : facts) {
            line.append(" · ").append(fact.name());
            if (!fact.value().isEmpty()) line.append(": ").append(fact.value());
        }
        return line.toString();
    }

    /** One fact: a name and what it says. */
    public record Fact(String name, String value) {
        public Fact {
            name = name == null ? "" : name;
            value = value == null ? "" : value;
        }
    }

    /**
     * One picture: its file's name in the registry's folder ({@code <run id>~<random>.png}) and its caption.
     *
     * @param file a bare file name, never a path: one read from an entry another process wrote resolves only there
     */
    public record Shot(String file, String caption) {
        public Shot {
            Objects.requireNonNull(file, "file");
            caption = caption == null ? "" : caption;
        }

        /** Its file in {@code folder}, the registry's; empty-named or a path that leaves it resolves to nothing. */
        public Optional<Path> in(Path folder) {
            Path resolved = folder.resolve(file).normalize();
            boolean bare = !file.isEmpty() && resolved.getParent() != null && resolved.getParent().equals(folder
                    .normalize());
            return bare ? Optional.of(resolved) : Optional.empty();
        }
    }
}
