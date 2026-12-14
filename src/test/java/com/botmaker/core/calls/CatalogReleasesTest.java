// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.calls;

import com.botmaker.bot.calls.CalledBot;
import com.botmaker.cli.catalog.Catalog;
import com.botmaker.core.sharing.CatalogIndex;
import com.botmaker.core.sharing.GalleryEntry;
import com.botmaker.core.sharing.PublisherRank;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CatalogReleasesTest {

    @TempDir
    Path dir;

    private final List<String> asked = new ArrayList<>();

    private static final CatalogIndex INDEX = new CatalogIndex(List.of(), List.of(new GalleryEntry("GoogleSignIn",
            "LiQiyeDev", "GoogleSignIn", "", List.of(), "", "v0.2.1", PublisherRank.ADMIN, 0, List.of(),
            PublisherRank.ADMIN, List.of(new Catalog.Bot.Release("v0.2.1", "abc", List.of(), "0".repeat(64)),
            new Catalog.Bot.Release("v0.2.0", "def", List.of(), "1".repeat(64))))));

    private CatalogReleases releases(Optional<CatalogIndex> index) {
        return new CatalogReleases(() -> index, dir.resolve("m2"), (entry, tag) -> {
            asked.add(entry.slug() + "@" + tag);
            Path got = Files.createDirectories(dir.resolve("cache")).resolve(entry.repo() + "-" + tag + ".bmk");
            return Files.writeString(got, "bmk of " + tag);
        });
    }

    /** A listed release's pinned .bmk is fetched and kept where the local repository has it, for offline compiles. */
    @Test
    void a_listed_release_is_fetched_into_the_local_repository() throws IOException {
        Optional<Path> got = releases(Optional.of(INDEX)).fetch(CalledBot.from("com.github.LiQiyeDev:GoogleSignIn:v0.2.0"));
        Path kept = dir.resolve("m2/com/github/LiQiyeDev/GoogleSignIn/v0.2.0/GoogleSignIn-v0.2.0.bmk");
        assertEquals(Optional.of(kept), got);
        assertEquals("bmk of v0.2.0", Files.readString(kept));
        assertEquals(List.of("LiQiyeDev/GoogleSignIn@v0.2.0"), asked);
    }

    @Test
    void a_tag_the_catalog_never_approved_is_not_fetched() {
        assertEquals(Optional.empty(), releases(Optional.of(INDEX))
                .fetch(CalledBot.from("com.github.LiQiyeDev:GoogleSignIn:v9.9.9")));
        assertEquals(List.of(), asked);
    }

    @Test
    void a_bot_the_catalog_lists_not_or_no_catalog_is_not_fetched() {
        assertEquals(Optional.empty(), releases(Optional.of(INDEX))
                .fetch(CalledBot.from("com.github.Someone:Other:v1.0.0")));
        assertEquals(Optional.empty(), releases(Optional.of(INDEX))
                .fetch(CalledBot.from("org.example:GoogleSignIn:v0.2.1")));
        assertEquals(Optional.empty(), releases(Optional.empty())
                .fetch(CalledBot.from("com.github.LiQiyeDev:GoogleSignIn:v0.2.1")));
        assertEquals(List.of(), asked);
    }

    @Test
    void a_download_that_fails_leaves_nothing() {
        CatalogReleases failing = new CatalogReleases(() -> Optional.of(INDEX), dir.resolve("m2"), (entry, tag) -> {
            throw new IOException("replaced since");
        });
        assertEquals(Optional.empty(), failing.fetch(CalledBot.from("com.github.LiQiyeDev:GoogleSignIn:v0.2.1")));
        assertFalse(Files.exists(dir.resolve("m2")));
        assertTrue(asked.isEmpty());
    }
}
