// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.project;

import com.botmaker.bot.Coordinate;
import com.botmaker.core.project.vcs.ProjectVcs;
import com.botmaker.core.project.vcs.Remote;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A bot's coordinate, the one other bots link it by (spec {@code 2026-11-29-bot-contract-design.md} §5.2a, the user's
 * call): the JitPack one, {@code com.github.<owner>:<repo>}. The base package does not follow it: renaming a bot's
 * groupId moves no code.
 */
public record BotIdentity(String groupId, String artifactId) {

    /** {@code github.com/<owner>/<repo>}, over https, ssh or scp-like git syntax, with or without {@code .git}. */
    private static final Pattern GITHUB = Pattern.compile(
            "^(?:https?://|ssh://)?(?:[^@/]+@)?github\\.com[:/]([A-Za-z0-9-]+)/([A-Za-z0-9._-]+?)(?:\\.git)?/?$");

    /**
     * The coordinate {@code project} is given: {@code com.github.<owner>:<repo>} from its {@code origin} on GitHub;
     * without one, {@code com.github.<login>:<folder>} for the GitHub account signed in on this PC, else
     * {@code local.<folder>:<folder>} until a sign-in or the first Publish gives it one. {@code upstream}, a cloned
     * bot's author, decides nothing.
     */
    public static BotIdentity coordinate(Path project, Optional<String> gitHubLogin) {
        Optional<BotIdentity> origin = origin(project);
        if (origin.isPresent()) return origin.get();
        String folder = artifactOf(project.getFileName().toString());
        return gitHubLogin.filter(login -> !login.isBlank())
                .map(login -> new BotIdentity("com.github." + login.trim(), folder))
                .orElseGet(() -> new BotIdentity("local." + folder, folder));
    }

    /** The coordinate {@code project}'s {@code origin} gives, when it is a GitHub repository. */
    public static Optional<BotIdentity> origin(Path project) {
        if (!Files.exists(project.resolve(".git"))) return Optional.empty();
        try {
            return ofOrigin(new ProjectVcs(project).remoteUrl(Remote.MINE));
        } catch (RuntimeException unreadable) {
            return Optional.empty();
        }
    }

    /** {@code url} as a coordinate, when it names a repository on GitHub. */
    static Optional<BotIdentity> ofOrigin(String url) {
        if (url == null) return Optional.empty();
        Matcher m = GITHUB.matcher(url.trim());
        return m.matches() ? Optional.of(new BotIdentity("com.github." + m.group(1), m.group(2))) : Optional.empty();
    }

    /** A folder's name as a Maven id: what Maven refuses in one becomes {@code -}. */
    private static String artifactOf(String folder) {
        return folder.replaceAll("[^A-Za-z0-9_.-]", "-");
    }

    /**
     * This identity as the {@link Coordinate} a parameter's key and a values folder are owned by; empty when a part is
     * none ({@code ${project.groupId}} left unresolved in a pom, a path segment).
     */
    public Optional<Coordinate> toCoordinate() {
        try {
            return Optional.of(Coordinate.of(groupId, artifactId));
        } catch (IllegalArgumentException notOne) {
            return Optional.empty();
        }
    }

    /** {@code groupId:artifactId}. */
    @Override
    public String toString() {
        return groupId + ":" + artifactId;
    }
}
