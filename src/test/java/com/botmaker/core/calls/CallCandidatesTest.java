// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.calls;

import com.botmaker.cli.catalog.ApprovedRelease;
import com.botmaker.cli.catalog.Catalog;
import com.botmaker.core.project.ProjectInfo;
import com.botmaker.core.sharing.CatalogIndex;
import com.botmaker.core.sharing.GalleryEntry;
import com.botmaker.core.sharing.PublisherRank;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CallCandidatesTest {

    private static final String GROUP = "com.github.BotMakerDev";

    @TempDir
    Path root;

    @Test
    void devAndReleaseOneRow() throws Exception {
        Path caller = BotFolders.folder(root, GROUP, "Farm", "farm");
        Path signIn = BotFolders.folder(root, GROUP, "GoogleSignIn", "signin");
        CallCandidates.Found found = CallCandidates.of(caller, projects(caller, signIn), Optional.of(catalog(
                entry("GoogleSignIn", release("v0.2.0", null), release("v0.1.5", yanked()),
                        release("v0.1.0", null)))), "");

        assertTrue(found.catalogReached());
        assertEquals(1, found.bots().size());
        CallCandidates.Candidate bot = found.bots().getFirst();
        assertEquals(GROUP + ":GoogleSignIn", bot.coordinate().toString());
        assertEquals("Google sign-in", bot.name());
        assertEquals(PublisherRank.ADMIN, bot.rank());
        assertEquals(List.of("1.0.0-SNAPSHOT", "v0.2.0", "v0.1.0"),
                bot.copies().stream().map(copy -> copy.bot().version()).toList());
        CallCandidates.Copy dev = bot.copies().getFirst();
        assertEquals(CallCandidates.Kind.DEV, dev.kind());
        assertEquals(Optional.of(signIn), dev.folder());
        CallCandidates.Copy release = bot.copies().get(1);
        assertEquals(CallCandidates.Kind.RELEASE, release.kind());
        assertEquals(Optional.of("2026-12-01T10:00:00Z"), release.publishedAt());
    }

    @Test
    void callerExcluded() throws Exception {
        Path caller = BotFolders.folder(root, GROUP, "Farm", "farm");
        CallCandidates.Found found = CallCandidates.of(caller, projects(caller), Optional.of(catalog(
                entry("Farm", release("v1.0.0", null)))), "");

        assertTrue(found.bots().isEmpty());
    }

    @Test
    void queryFilters() throws Exception {
        Path caller = BotFolders.folder(root, GROUP, "Farm", "farm");
        Path signIn = BotFolders.folder(root, GROUP, "GoogleSignIn", "signin");
        Path miner = BotFolders.folder(root, "com.github.someone", "Miner", "miner");

        assertEquals(List.of("GoogleSignIn"), artifacts(CallCandidates.of(caller, projects(caller, signIn, miner),
                Optional.empty(), "googlesign")));
        assertEquals(List.of("Miner"), artifacts(CallCandidates.of(caller, projects(caller, signIn, miner),
                Optional.empty(), "SOMEONE")));
        assertEquals(List.of("GoogleSignIn"), artifacts(CallCandidates.of(caller, projects(caller, signIn, miner),
                Optional.of(catalog(entry("GoogleSignIn", release("v0.1.0", null)))), "sign-in")));
    }

    @Test
    void oddTagCostsItsReleaseOnly() throws Exception {
        Path caller = BotFolders.folder(root, GROUP, "Farm", "farm");
        CallCandidates.Found found = CallCandidates.of(caller, projects(caller), Optional.of(catalog(
                entry("GoogleSignIn", release("v1.0 rc", null), release("v0.1.0", null)))), "");

        assertEquals(List.of("v0.1.0"),
                found.bots().getFirst().copies().stream().map(copy -> copy.bot().version()).toList());
    }

    @Test
    void twoFoldersOfOneCopyListOnce() throws Exception {
        Path caller = BotFolders.folder(root, GROUP, "Farm", "farm");
        Path copy = Files.move(BotFolders.folder(root, GROUP, "GoogleSignIn", "signin"),
                root.resolve("projects/GoogleSignIn-copy"));
        Path signIn = BotFolders.folder(root, GROUP, "GoogleSignIn", "signin");
        CallCandidates.Found found = CallCandidates.of(caller, projects(caller, signIn, copy), Optional.empty(), "");

        assertEquals(1, found.bots().getFirst().copies().size());
        assertEquals(Optional.of(signIn), found.bots().getFirst().copies().getFirst().folder());
    }

    @Test
    void offlineListsDevOnly() throws Exception {
        Path caller = BotFolders.folder(root, GROUP, "Farm", "farm");
        Path signIn = BotFolders.folder(root, GROUP, "GoogleSignIn", "signin");
        CallCandidates.Found found = CallCandidates.of(caller, projects(caller, signIn), Optional.empty(), "");

        assertFalse(found.catalogReached());
        assertEquals(List.of("GoogleSignIn"), artifacts(found));
        CallCandidates.Candidate bot = found.bots().getFirst();
        assertEquals("GoogleSignIn", bot.name());
        assertEquals("BotMakerDev", bot.owner());
        assertEquals(List.of(CallCandidates.Kind.DEV), bot.copies().stream().map(CallCandidates.Copy::kind).toList());
    }

    private static List<String> artifacts(CallCandidates.Found found) {
        return found.bots().stream().map(bot -> bot.coordinate().artifactId()).toList();
    }

    private static List<ProjectInfo> projects(Path... dirs) {
        return Arrays.stream(dirs)
                .map(dir -> new ProjectInfo(dir.getFileName().toString(), dir, LocalDateTime.now())).toList();
    }

    private static CatalogIndex catalog(GalleryEntry... bots) {
        return new CatalogIndex(List.of(), List.of(bots));
    }

    private static GalleryEntry entry(String repo, Catalog.Bot.Release... releases) {
        String name = repo.equals("GoogleSignIn") ? "Google sign-in" : repo;
        return new GalleryEntry(name, "BotMakerDev", repo, "Signs a device in.", List.of(), "",
                releases[0].tag(), PublisherRank.ADMIN, 0, List.of(), PublisherRank.ADMIN, List.of(releases));
    }

    private static Catalog.Bot.Release release(String tag, ApprovedRelease.Yanked yanked) {
        return new Catalog.Bot.Release(tag, "abc1234", List.of(), "", "2026-12-01T10:00:00Z", null, List.of(),
                yanked);
    }

    private static ApprovedRelease.Yanked yanked() {
        return new ApprovedRelease.Yanked("broke sign-in", "2026-12-02T10:00:00Z");
    }
}
