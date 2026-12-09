// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.calls;

import com.botmaker.bot.Coordinate;
import com.botmaker.bot.calls.CalledBot;
import com.botmaker.cli.catalog.Catalog;
import com.botmaker.core.project.ProjectInfo;
import com.botmaker.core.sharing.CatalogIndex;
import com.botmaker.core.sharing.GalleryEntry;
import com.botmaker.core.sharing.PublisherRank;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * The bots a caller could link (spec {@code 2026-12-09-called-bot-copies-design.md}): this PC's projects, each its
 * pom's coordinate and version, and the catalog's bots, each release not yanked. One candidate per coordinate, its dev
 * copy first, then its releases newest first, as the catalog lists them. Studio's picker and the {@code bot_calls}
 * tool read the same list.
 */
public final class CallCandidates {

    private CallCandidates() {}

    /** Where a copy comes from: a project of this PC, or a release the catalog lists. */
    public enum Kind { DEV, RELEASE }

    /**
     * One copy a link may name: its version is the pom's for a dev copy, the release's tag for a release (the
     * version JitPack serves the tag's {@code .bmk} at).
     */
    public record Copy(CalledBot bot, Kind kind, Optional<Path> folder, Optional<String> publishedAt) {}

    /** A bot, by coordinate, and every copy of it found. */
    public record Candidate(Coordinate coordinate, String name, String owner, String description, PublisherRank rank,
                            List<Copy> copies) {
        public Candidate {
            copies = List.copyOf(copies);
        }
    }

    /** The candidates, and whether the catalog was read: offline, only this PC's projects are listed. */
    public record Found(List<Candidate> bots, boolean catalogReached) {
        public Found {
            bots = List.copyOf(bots);
        }
    }

    /**
     * The candidates of {@code projects} and {@code catalog} (empty: not reached) whose name, artifactId or owner
     * holds {@code query}, case ignored; never {@code caller} itself.
     */
    public static Found of(Path caller, List<ProjectInfo> projects, Optional<CatalogIndex> catalog, String query) {
        Optional<Coordinate> self = CalledBots.coordinate(caller);
        Path callerDir = caller.toAbsolutePath().normalize();
        Map<Coordinate, Building> found = new LinkedHashMap<>();
        for (ProjectInfo project : projects) {
            Path dir = project.projectPath();
            if (dir.toAbsolutePath().normalize().equals(callerDir)) continue;
            CalledBots.ownCopy(dir).filter(copy -> self.filter(copy.coordinate()::equals).isEmpty())
                    .ifPresent(copy -> found.computeIfAbsent(copy.coordinate(), c -> Building.dev(c, project))
                            .dev(new Copy(copy, Kind.DEV, Optional.of(dir), Optional.empty())));
        }
        catalog.ifPresent(index -> index.bots().forEach(entry -> {
            Coordinate coordinate;
            try {
                coordinate = Coordinate.of("com.github." + entry.owner(), entry.repo());
            } catch (IllegalArgumentException unlisted) {
                return;
            }
            if (self.filter(coordinate::equals).isPresent()) return;
            found.computeIfAbsent(coordinate, Building::new).listed(entry);
        }));
        String wanted = query == null ? "" : query.strip().toLowerCase(Locale.ROOT);
        List<Candidate> bots = new ArrayList<>();
        for (Building each : found.values()) {
            Candidate candidate = each.done();
            if (candidate.copies().isEmpty() || !matches(candidate, wanted)) continue;
            bots.add(candidate);
        }
        return new Found(bots, catalog.isPresent());
    }

    private static boolean matches(Candidate bot, String query) {
        if (query.isEmpty()) return true;
        return bot.name().toLowerCase(Locale.ROOT).contains(query)
                || bot.coordinate().artifactId().toLowerCase(Locale.ROOT).contains(query)
                || bot.owner().toLowerCase(Locale.ROOT).contains(query);
    }

    /** A candidate while its sources are read: the catalog's words win over a project's. */
    private static final class Building {
        private final Coordinate coordinate;
        private String name;
        private String owner;
        private String description = "";
        private PublisherRank rank = PublisherRank.COMMUNITY;
        private final List<Copy> devs = new ArrayList<>();
        private final List<Copy> releases = new ArrayList<>();

        Building(Coordinate coordinate) {
            this.coordinate = coordinate;
            this.name = coordinate.artifactId();
            this.owner = ownerOf(coordinate);
        }

        static Building dev(Coordinate coordinate, ProjectInfo project) {
            Building building = new Building(coordinate);
            if (project.name() != null && !project.name().isBlank()) building.name = project.name();
            return building;
        }

        /** A second folder of the same coordinate and version is one copy: the first listed is the one a link finds. */
        void dev(Copy copy) {
            if (devs.stream().noneMatch(seen -> seen.bot().equals(copy.bot()))) devs.add(copy);
        }

        void listed(GalleryEntry entry) {
            if (!entry.name().isBlank()) name = entry.name();
            if (!entry.owner().isBlank()) owner = entry.owner();
            description = entry.description();
            rank = entry.rank();
            for (Catalog.Bot.Release release : entry.releases()) {
                if (release.yanked() != null || release.tag() == null || release.tag().isBlank()) continue;
                CalledBot bot;
                try {
                    bot = CalledBot.of(coordinate, release.tag());
                } catch (IllegalArgumentException noVersion) {
                    continue; // a tag no link could name costs that release only
                }
                releases.add(new Copy(bot, Kind.RELEASE, Optional.empty(),
                        Optional.ofNullable(release.publishedAt()).filter(at -> !at.isBlank())));
            }
        }

        Candidate done() {
            List<Copy> copies = new ArrayList<>(devs);
            copies.addAll(releases);
            return new Candidate(coordinate, name, owner, description, rank, copies);
        }

        private static String ownerOf(Coordinate coordinate) {
            String group = coordinate.groupId();
            return group.startsWith("com.github.") ? group.substring("com.github.".length()) : group;
        }
    }
}
