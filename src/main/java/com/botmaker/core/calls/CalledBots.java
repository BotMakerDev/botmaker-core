// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.calls;

import com.botmaker.bot.calls.CalledBot;
import com.botmaker.core.config.AppPaths;
import com.botmaker.core.project.ProjectConfig;
import com.botmaker.core.services.MavenService;
import com.botmaker.java.edit.helpers.BotEntry;
import org.apache.maven.model.Dependency;
import org.apache.maven.model.Model;
import org.apache.maven.model.io.xpp3.MavenXpp3Reader;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * The bots a bot calls, found on this PC (spec {@code 2026-11-29-bot-contract-design.md} §5.2, §5.5 (3)): each link
 * of its pom ({@code <type>bmk</type>}) and, through each found bot's own pom, theirs, the nearest link to the caller
 * winning a bot's version as Maven's nearest-wins would. A link is found, first that has it:
 * <ol>
 *   <li>dev mode and a {@code -SNAPSHOT}: the bot list's project whose pom has the coordinate, its folder as it is;</li>
 *   <li>the caller's own run copy, {@code calls/<groupId>/<artifactId>-<version>.bmk} (plan 2 fills it);</li>
 *   <li>{@code ~/.m2}, then the repositories every bot names (JitPack), the {@code .bmk} of that version.</li>
 * </ol>
 * Maven is never asked for a {@code -SNAPSHOT} link.
 */
public final class CalledBots {

    /** Where a run copy keeps the {@code .bmk}s of its chain. */
    public static final String RUN_COPY_CALLS = "calls";

    /** Where a linked bot was found. */
    public sealed interface Source {
        /** The bot list's project, in dev mode: its sources as they are now. */
        record Folder(Path dir) implements Source {}

        /** A {@code .bmk} the caller's run copy carries. */
        record RunCopy(Path bmk) implements Source {}

        /** A {@code .bmk} of {@code ~/.m2}, fetched there from a repository if need be. */
        record Bmk(Path bmk) implements Source {}

        /** Nowhere: the words say why. */
        record Missing(String why) implements Source {}
    }

    /** A link of a pom: the bot and the version it pins. */
    public record Link(CalledBot bot, String version) {}

    /** A bot of the chain, where it was found and the bots it calls in turn, each at the chain's version. */
    public record Linked(CalledBot bot, String version, Source source, List<Linked> calls) {
        public Linked {
            calls = List.copyOf(calls);
        }
    }

    /** What a caller's links resolve to. */
    public record Chain(List<Linked> links) {
        public Chain {
            links = List.copyOf(links);
        }

        /** Every bot of the chain once, nearest first. */
        public List<Linked> bots() {
            Map<CalledBot, Linked> seen = new LinkedHashMap<>();
            Deque<Linked> queue = new ArrayDeque<>(links);
            while (!queue.isEmpty()) {
                Linked next = queue.poll();
                if (seen.putIfAbsent(next.bot(), next) == null) queue.addAll(next.calls());
            }
            return List.copyOf(seen.values());
        }
    }

    /** A repository asked for a {@code .bmk} this PC lacks. */
    public interface Remote {
        Optional<Path> fetch(CalledBot bot, String version);
    }

    /** Where bots are looked for: the bot list's folder, the local repository and the remote one. */
    public record Places(Path projects, Path localRepository, Remote remote) {
        public static Places ofThisPc() {
            return new Places(AppPaths.projectsRoot(), Path.of(System.getProperty("user.home"), ".m2", "repository"),
                    (bot, version) -> MavenService.fetchBotFile(bot.groupId(), bot.artifactId(), version));
        }

        /** This PC's places without the network: what a compile resolves with, a link having fetched what it needs. */
        public static Places ofThisPcOffline() {
            Places online = ofThisPc();
            return new Places(online.projects(), online.localRepository(), (bot, version) -> Optional.empty());
        }
    }

    private CalledBots() {}

    /** The chain of the bot in {@code caller}, looked for on this PC. */
    public static Chain resolve(Path caller, boolean devMode) {
        return resolve(caller, devMode, Places.ofThisPc());
    }

    /** The chain of the bot in {@code caller}, looked for in {@code places}. */
    public static Chain resolve(Path caller, boolean devMode, Places places) {
        return chainOf(caller, links(caller), devMode, places);
    }

    /** The links of the pom in {@code project}, in pom order. */
    public static List<Link> links(Path project) {
        return MavenService.readBotLinks(project).stream()
                .map(l -> new Link(CalledBot.from(l.groupId() + ":" + l.artifactId()), l.version()))
                .toList();
    }

    /** The chain below {@code roots}, the links of the bot in {@code caller}. */
    static Chain chainOf(Path caller, List<Link> roots, boolean devMode, Places places) {
        Optional<CalledBot> self = coordinate(caller);
        // Breadth first: the first link of a bot met is the nearest, and its version wins.
        Map<CalledBot, Found> found = new LinkedHashMap<>();
        Deque<Link> queue = new ArrayDeque<>(roots);
        while (!queue.isEmpty()) {
            Link link = queue.poll();
            if (found.containsKey(link.bot()) || self.filter(link.bot()::equals).isPresent()) continue;
            Source source = find(caller, link.bot(), link.version(), devMode, places);
            // A library-bot is on the caller's classpath, never called (LinkedLibraries).
            if (LinkedLibraries.isLibrary(source)) continue;
            List<Link> below = linksOf(source);
            found.put(link.bot(), new Found(link.version(), source, below));
            queue.addAll(below);
        }
        List<Linked> tree = new ArrayList<>();
        for (Link root : roots) {
            Optional<Linked> built = build(root.bot(), found, new HashSet<>());
            built.ifPresent(tree::add);
        }
        return new Chain(tree);
    }

    private record Found(String version, Source source, List<Link> below) {}

    private static Optional<Linked> build(CalledBot bot, Map<CalledBot, Found> found, Set<CalledBot> above) {
        Found at = found.get(bot);
        if (at == null || !above.add(bot)) return Optional.empty();
        List<Linked> calls = new ArrayList<>();
        for (Link below : at.below()) build(below.bot(), found, above).ifPresent(calls::add);
        above.remove(bot);
        return Optional.of(new Linked(bot, at.version(), at.source(), calls));
    }

    /** Where {@code bot} at {@code version} is, for the bot in {@code caller}: the first place that has it. */
    static Source find(Path caller, CalledBot bot, String version, boolean devMode, Places places) {
        boolean snapshot = version != null && version.endsWith("-SNAPSHOT");
        if (version == null || version.isBlank()) return new Source.Missing(bot + " has no version in the pom");
        if (snapshot && devMode) {
            Optional<Path> folder = folderOf(bot, caller, places.projects());
            if (folder.isPresent()) return new Source.Folder(folder.get());
        }
        Path carried = caller.resolve(RUN_COPY_CALLS).resolve(bot.groupId())
                .resolve(bot.artifactId() + "-" + version + ".bmk");
        if (Files.isRegularFile(carried)) return new Source.RunCopy(carried);
        Path local = places.localRepository().resolve(bot.groupId().replace('.', '/')).resolve(bot.artifactId())
                .resolve(version).resolve(bot.artifactId() + "-" + version + ".bmk");
        if (Files.isRegularFile(local)) return new Source.Bmk(local);
        if (snapshot) {
            return new Source.Missing(devMode
                    ? "no project in " + places.projects() + " is " + bot
                    : bot + " " + version + " is a bot in development: a -SNAPSHOT link runs its folder in dev mode only");
        }
        Optional<Path> fetched = places.remote().fetch(bot, version);
        return fetched.<Source>map(Source.Bmk::new).orElseGet(() -> new Source.Missing("nobody serves " + bot + " " + version));
    }

    /** The bot list's project whose pom has {@code bot}'s coordinate, never {@code caller} itself. */
    private static Optional<Path> folderOf(CalledBot bot, Path caller, Path projects) {
        if (!Files.isDirectory(projects)) return Optional.empty();
        Path self = caller.toAbsolutePath().normalize();
        try (Stream<Path> dirs = Files.list(projects)) {
            return dirs.filter(Files::isDirectory)
                    .filter(dir -> !dir.toAbsolutePath().normalize().equals(self))
                    .filter(dir -> coordinate(dir).filter(bot::equals).isPresent())
                    .sorted()
                    .findFirst();
        } catch (IOException | UncheckedIOException e) {
            return Optional.empty();
        }
    }

    /** The coordinate the pom in {@code project} gives itself, its parent's groupId when it names none. */
    public static Optional<CalledBot> coordinate(Path project) {
        Path pom = project.resolve("pom.xml");
        if (!Files.isRegularFile(pom)) return Optional.empty();
        try (InputStream in = Files.newInputStream(pom)) {
            return coordinate(new MavenXpp3Reader().read(in));
        } catch (Exception unreadable) {
            return Optional.empty();
        }
    }

    private static Optional<CalledBot> coordinate(Model model) {
        String group = model.getGroupId() != null ? model.getGroupId()
                : model.getParent() != null ? model.getParent().getGroupId() : null;
        if (group == null || group.isBlank() || model.getArtifactId() == null) return Optional.empty();
        return Optional.of(CalledBot.from(group + ":" + model.getArtifactId()));
    }

    /** The links of the bot {@code source} holds; none for a bot that is missing or unreadable. */
    static List<Link> linksOf(Source source) {
        return switch (source) {
            case Source.Folder folder -> links(folder.dir());
            case Source.RunCopy copy -> linksIn(copy.bmk());
            case Source.Bmk bmk -> linksIn(bmk.bmk());
            case Source.Missing ignored -> List.of();
        };
    }

    private static List<Link> linksIn(Path bmk) {
        try (ZipFile zip = new ZipFile(bmk.toFile())) {
            ZipEntry pom = zip.getEntry("pom.xml");
            if (pom == null) return List.of();
            try (InputStream in = zip.getInputStream(pom)) {
                return linksOf(new MavenXpp3Reader().read(in));
            }
        } catch (Exception unreadable) {
            return List.of();
        }
    }

    /**
     * The bots the plugin in {@code jar} links, in pom order: the {@code <type>bmk</type>} dependencies of the one pom
     * in it that declares the plugin ({@code botmaker.plugin}); none for a jar that is unreadable or declares none.
     */
    public static List<Link> pluginLinks(Path jar) {
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            List<? extends ZipEntry> poms = zip.stream()
                    .filter(entry -> entry.getName().startsWith("META-INF/maven/") && entry.getName().endsWith("/pom.xml"))
                    .toList();
            for (ZipEntry pom : poms) {
                try (InputStream in = zip.getInputStream(pom)) {
                    Model model = new MavenXpp3Reader().read(in);
                    if (model.getProperties().getProperty("botmaker.plugin") != null) return linksOf(model);
                }
            }
            return List.of();
        } catch (Exception unreadable) {
            return List.of();
        }
    }

    private static List<Link> linksOf(Model model) {
        List<Link> links = new ArrayList<>();
        for (Dependency d : model.getDependencies()) {
            if (!"bmk".equals(d.getType())) continue;
            String version = d.getVersion();
            if (version != null && version.startsWith("${") && version.endsWith("}")) {
                version = model.getProperties().getProperty(version.substring(2, version.length() - 1));
            }
            links.add(new Link(CalledBot.from(d.getGroupId() + ":" + d.getArtifactId()), version));
        }
        return links;
    }

    /** The base package of the bot {@code source} holds: the package of its {@code main}, as a project's is found. */
    static Optional<String> basePackage(Source source) {
        return switch (source) {
            case Source.Folder folder -> Optional.of(ProjectConfig.forDirectory(folder.dir()).mainPackage());
            case Source.RunCopy copy -> basePackageIn(copy.bmk());
            case Source.Bmk bmk -> basePackageIn(bmk.bmk());
            case Source.Missing ignored -> Optional.empty();
        };
    }

    private static Optional<String> basePackageIn(Path bmk) {
        TreeSet<String> packages = new TreeSet<>(
                Comparator.comparingInt(String::length).thenComparing(Comparator.naturalOrder()));
        try (ZipFile zip = new ZipFile(bmk.toFile())) {
            for (ZipEntry entry : zip.stream().toList()) {
                if (!entry.getName().startsWith("src/main/java/") || !entry.getName().endsWith(".java")) continue;
                try (InputStream in = zip.getInputStream(entry)) {
                    BotEntry.of(new String(in.readAllBytes(), StandardCharsets.UTF_8)).map(BotEntry::packageName)
                            .filter(p -> !p.isEmpty()).ifPresent(packages::add);
                }
            }
        } catch (IOException unreadable) {
            return Optional.empty();
        }
        if (packages.isEmpty()) return Optional.empty();
        String root = packages.first();
        return packages.stream().allMatch(p -> p.equals(root) || p.startsWith(root + "."))
                ? Optional.of(root) : Optional.empty();
    }
}
