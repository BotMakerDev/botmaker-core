// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.calls;

import com.botmaker.bot.calls.CalledBot;
import com.botmaker.core.services.MavenService;
import com.botmaker.core.services.ProgressReporter;
import com.botmaker.core.sharing.BmkOpen;
import com.botmaker.core.sharing.CatalogIndex;
import com.botmaker.core.sharing.UnpackedBots;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * The bots a top bot's run may call (spec {@code 2026-12-04-params-variants-design.md} § Calls and the tree): every bot
 * its pom links, and theirs, flattened to one entry per coordinate, the nearest link's version winning. Farm → A → C
 * and Farm → B → C is one {@code C}.
 *
 * @param nodes each bot of the tree once, nearest first
 */
public record CallTree(List<Node> nodes) {

    public CallTree {
        nodes = List.copyOf(nodes);
    }

    /**
     * One bot of the tree.
     *
     * @param bot     its coordinate
     * @param version the version the tree runs
     * @param source  where it was found
     */
    public record Node(CalledBot bot, String version, CalledBots.Source source) {

        /**
         * Where its sources are: its linked folder, or its {@code .bmk} unpacked once under {@link UnpackedBots#root()}
         * (the caller's pom linked it, which is its yes).
         *
         * @throws IOException saying why when it was not found, or its {@code .bmk} does not open
         */
        public Path folder() throws IOException {
            return switch (source) {
                case CalledBots.Source.Folder folder -> folder.dir();
                case CalledBots.Source.RunCopy copy -> unpacked(copy.bmk());
                case CalledBots.Source.Bmk bmk -> unpacked(bmk.bmk());
                case CalledBots.Source.Missing missing -> throw new IOException(missing.why());
            };
        }
    }

    /** The tree of the bot in {@code top}, its links looked for in {@code places}. */
    public static CallTree of(Path top, boolean devMode, CalledBots.Places places) {
        return of(CalledBots.resolve(top, devMode, places));
    }

    /** The tree of {@code chain}. */
    public static CallTree of(CalledBots.Chain chain) {
        return new CallTree(chain.bots().stream()
                .map(linked -> new Node(linked.bot(), linked.version(), linked.source())).toList());
    }

    /** {@code bot}'s entry; empty when the tree has none. */
    public Optional<Node> node(CalledBot bot) {
        return nodes.stream().filter(node -> node.bot().equals(bot)).findFirst();
    }

    private static Path unpacked(Path bmk) throws IOException {
        BmkOpen.Result result = BmkOpen.open(bmk, CatalogIndex.EMPTY, Set.of(), true, UnpackedBots.root(),
                coordinates -> MavenService.fetch(coordinates, ProgressReporter.NONE));
        return switch (result) {
            case BmkOpen.Opened opened -> opened.dir();
            case BmkOpen.Refused refused -> throw new IOException(refused.why());
            case BmkOpen.NeedsTrust ignored -> throw new IOException(bmk.getFileName() + " was not trusted");
        };
    }
}
