// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.calls;

import com.botmaker.bot.calls.CalledBot;
import com.botmaker.core.sharing.BmkDownload;
import com.botmaker.core.sharing.CatalogClient;
import com.botmaker.core.sharing.CatalogIndex;
import com.botmaker.core.sharing.GalleryEntry;
import com.botmaker.shared.tools.UserDirs;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * A called bot's release fetched as the catalog lists it (2026-12-14, the user's call): the {@code .bmk} the signed
 * catalog pins for that tag, downloaded from the author's GitHub release and checked against its sha256 as
 * {@link BmkDownload} does for Get more bots. No Maven repository serves a bot's {@code .bmk}, so this is how a link
 * to a published bot is found. The file is kept where {@link CalledBots#find} looks in the local repository, so a
 * compile, which never goes online, finds it there afterwards.
 */
final class CatalogReleases implements CalledBots.Remote {

    private static final Logger LOG = Logger.getLogger(CatalogReleases.class.getName());
    private static final String GITHUB_GROUP = "com.github.";
    private static final long CATALOG_WAIT_SECONDS = 30;

    /** Downloads {@code entry}'s release {@code tag}, checked, and answers where it is. */
    @FunctionalInterface
    interface Download {
        Path fetch(GalleryEntry entry, String tag) throws IOException;
    }

    private final Supplier<Optional<CatalogIndex>> catalog;
    private final Path localRepository;
    private final Download download;

    CatalogReleases(Supplier<Optional<CatalogIndex>> catalog, Path localRepository, Download download) {
        this.catalog = catalog;
        this.localRepository = localRepository;
        this.download = download;
    }

    /** This PC's: the session's catalog, asked again, else the copy it kept; downloads into the cache. */
    static CatalogReleases ofThisPc(Path localRepository) {
        return new CatalogReleases(CatalogReleases::sessionCatalog, localRepository,
                (entry, tag) -> new BmkDownload(null).fetch(entry, tag, UserDirs.cache(), BmkDownload.Progress.NONE));
    }

    @Override
    public Optional<Path> fetch(CalledBot bot) {
        // A catalog bot's coordinate is its JitPack one: com.github.<owner>:<repo>.
        if (!bot.groupId().startsWith(GITHUB_GROUP)) return Optional.empty();
        String slug = bot.groupId().substring(GITHUB_GROUP.length()) + "/" + bot.artifactId();
        Optional<GalleryEntry> entry = catalog.get().flatMap(index -> index.botAt(slug))
                .filter(listed -> listed.bmkShaOf(bot.version()).isPresent());
        if (entry.isEmpty()) return Optional.empty();
        try {
            Path got = download.fetch(entry.get(), bot.version());
            Path kept = localRepository.resolve(bot.groupId().replace('.', '/')).resolve(bot.artifactId())
                    .resolve(bot.version()).resolve(bot.artifactId() + "-" + bot.version() + ".bmk");
            Files.createDirectories(kept.getParent());
            return Optional.of(Files.move(got, kept, StandardCopyOption.REPLACE_EXISTING));
        } catch (IOException e) {
            LOG.log(Level.WARNING, "Could not fetch " + slug + " " + bot.version() + " as the catalog lists it: "
                    + e.getMessage());
            return Optional.empty();
        }
    }

    private static Optional<CatalogIndex> sessionCatalog() {
        CatalogClient client = CatalogClient.session();
        try {
            CatalogClient.Reply reply = client.refresh().get(CATALOG_WAIT_SECONDS, TimeUnit.SECONDS);
            return Optional.of(reply.index());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Optional.empty();
        } catch (ExecutionException | TimeoutException e) {
            CatalogIndex kept = client.kept();
            return kept.isEmpty() ? Optional.empty() : Optional.of(kept);
        }
    }
}
