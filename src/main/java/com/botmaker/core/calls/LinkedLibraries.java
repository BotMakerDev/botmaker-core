// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.calls;

import com.botmaker.bot.Coordinate;
import com.botmaker.core.project.ProjectConfig;
import com.botmaker.core.project.StudioProjectSettings;
import com.botmaker.core.run.variant.Variants;
import com.botmaker.java.parse.BotParser;
import com.botmaker.shared.tools.UserDirs;
import org.apache.maven.model.Model;
import org.apache.maven.model.io.xpp3.MavenXpp3Reader;
import org.codehaus.plexus.util.xml.pull.XmlPullParserException;
import org.eclipse.jdt.core.dom.CompilationUnit;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * The library-bots a bot links (plan {@code 2026-12-04-params-variants.md} phase 5h): a bot with no plan, holding a
 * game's key types, facts and screens, linked as a called bot is ({@code <type>bmk</type>}) and told apart by its pom's
 * {@code <botmaker.library>true</botmaker.library>}. Its sources are compiled against the linking bot's jars and put on
 * its classpath, with its pom as {@code META-INF/maven/<g>/<a>/pom.xml} so a run knows the library owns its ids
 * ({@code ParamKey.of}). A library is never called: {@link CalledBots} leaves it out of the chain.
 */
public final class LinkedLibraries {

    /** The pom property that makes a bot a library. */
    public static final String PROPERTY = "botmaker.library";

    /** Where a library's {@code .bmk} is unpacked, below the user's cache. */
    private static final String UNPACKED = "bot-libraries";

    /** Each project's libraries, by what they were read from: its pom and settings as they were. */
    private static final Map<Path, Cached> CACHE = new ConcurrentHashMap<>();

    private record Cached(String stamp, List<Library> libraries) {}

    private LinkedLibraries() {}

    /**
     * One linked library on this PC.
     *
     * @param owner   its coordinate, which owns its ids and its facts' store
     * @param version the version the bot links
     * @param dir     its project: the bot list's folder in dev mode, else its {@code .bmk} unpacked
     */
    public record Library(Coordinate owner, String version, Path dir) {

        /** Its Java sources' root. */
        public Path sourceRoot() {
            return dir.resolve("src").resolve("main").resolve("java");
        }

        /**
         * The units of its {@code params/} packages, its parameter and fact groups among them; parsed again only when
         * a file of them changed. Read-only: one parse is shared by every caller.
         */
        public List<CompilationUnit> paramsUnits() {
            Path root = sourceRoot();
            if (!Files.isDirectory(root)) return List.of();
            try {
                List<Path> files;
                try (Stream<Path> each = Files.walk(root)) {
                    files = each.filter(path -> path.toString().endsWith(".java"))
                            .filter(path -> ("/" + root.relativize(path).toString().replace('\\', '/'))
                                    .contains("/params/"))
                            .sorted().toList();
                }
                StringBuilder stamp = new StringBuilder();
                for (Path file : files) stamp.append(file).append('@').append(modified(file)).append('\n');
                Parsed parsed = UNITS.get(root);
                if (parsed != null && parsed.stamp().contentEquals(stamp)) return parsed.units();
                List<CompilationUnit> out = new ArrayList<>();
                for (Path file : files) out.add(BotParser.syntax(Files.readString(file)));
                UNITS.put(root, new Parsed(stamp.toString(), List.copyOf(out)));
                return List.copyOf(out);
            } catch (IOException e) {
                System.err.println("[BotMaker] " + owner + "'s parameters could not be read: " + e.getMessage());
                return List.of();
            }
        }
    }

    /** Each library's parsed {@code params/}, by its source root, with the files' times they were parsed at. */
    private static final Map<Path, Parsed> UNITS = new ConcurrentHashMap<>();

    private record Parsed(String stamp, List<CompilationUnit> units) {}

    /** The libraries the bot in {@code project} links and this PC has, in pom order; never the network. */
    public static List<Library> of(Path project) {
        Path dir = project.toAbsolutePath().normalize();
        boolean devMode = StudioProjectSettings.devModeIn(dir);
        String stamp = modified(dir.resolve("pom.xml")) + "/" + devMode;
        Cached cached = CACHE.get(dir);
        if (cached != null && cached.stamp().equals(stamp)) return cached.libraries();
        List<Library> out = new ArrayList<>();
        // A link not found yet may be a library once its .bmk comes: such a read is not kept.
        boolean whole = true;
        for (CalledBots.Link link : CalledBots.links(dir)) {
            CalledBots.Source source = CalledBots.find(dir, link.bot(), link.version(), devMode,
                    CalledBots.Places.ofThisPcOffline());
            if (source instanceof CalledBots.Source.Missing) whole = false;
            if (!isLibrary(source)) continue;
            try {
                out.add(new Library(link.bot().coordinate(), link.version(), dirOf(source)));
            } catch (IOException e) {
                whole = false;
                System.err.println("[BotMaker] The library " + link.bot() + " could not be unpacked: "
                        + e.getMessage());
            }
        }
        List<Library> libraries = List.copyOf(out);
        if (whole) CACHE.put(dir, new Cached(stamp, libraries));
        else CACHE.remove(dir);
        return libraries;
    }

    /** The source roots of the libraries {@code project} links, where a group of theirs is read. */
    public static List<Path> sourceRoots(Path project) {
        return of(project).stream().map(Library::sourceRoot).toList();
    }

    /**
     * What the libraries of {@code project} add to its classpath: each compiled against {@code jars} (the bot's own,
     * which bring the plugins a library uses too), its classes then its resources.
     *
     * @throws IOException naming the library that does not compile
     */
    public static List<String> classpath(Path project, List<String> jars) throws IOException {
        List<String> out = new ArrayList<>();
        for (Library library : of(project)) {
            Variants.Base base;
            try {
                base = Variants.base(library.dir(), any -> jars);
            } catch (IOException e) {
                throw new IOException("The library " + library.owner() + " does not compile: " + e.getMessage(), e);
            }
            withPom(library, base.classes());
            out.add(base.classes().toString());
            out.add(ProjectConfig.forDirectory(library.dir()).resourcesRoot().toString());
        }
        return out;
    }

    /** Whether the bot {@code source} holds is a library: its pom says so. */
    public static boolean isLibrary(CalledBots.Source source) {
        try {
            Optional<Model> pom = switch (source) {
                case CalledBots.Source.Folder folder -> pomOf(folder.dir());
                case CalledBots.Source.RunCopy copy -> pomIn(copy.bmk());
                case CalledBots.Source.Bmk bmk -> pomIn(bmk.bmk());
                case CalledBots.Source.Missing ignored -> Optional.empty();
            };
            return pom.map(model -> Boolean.parseBoolean(model.getProperties().getProperty(PROPERTY))).orElse(false);
        } catch (IOException | RuntimeException unreadable) {
            return false;
        }
    }

    /** Whether the bot in {@code project} is a library itself. */
    public static boolean isLibrary(Path project) {
        return isLibrary(new CalledBots.Source.Folder(project));
    }

    private static Optional<Model> pomOf(Path dir) throws IOException {
        Path pom = dir.resolve("pom.xml");
        if (!Files.isRegularFile(pom)) return Optional.empty();
        try (InputStream in = Files.newInputStream(pom)) {
            return Optional.of(new MavenXpp3Reader().read(in));
        } catch (XmlPullParserException e) {
            return Optional.empty();
        }
    }

    private static Optional<Model> pomIn(Path bmk) throws IOException {
        try (ZipFile zip = new ZipFile(bmk.toFile())) {
            ZipEntry entry = zip.getEntry("pom.xml");
            if (entry == null) return Optional.empty();
            try (InputStream in = zip.getInputStream(entry)) {
                return Optional.of(new MavenXpp3Reader().read(in));
            } catch (XmlPullParserException e) {
                return Optional.empty();
            }
        }
    }

    /** The project {@code source} is: a folder as it is, a {@code .bmk}'s pom and sources unpacked once. */
    private static Path dirOf(CalledBots.Source source) throws IOException {
        return switch (source) {
            case CalledBots.Source.Folder folder -> folder.dir();
            case CalledBots.Source.RunCopy copy -> unpacked(copy.bmk());
            case CalledBots.Source.Bmk bmk -> unpacked(bmk.bmk());
            case CalledBots.Source.Missing missing -> throw new IOException(missing.why());
        };
    }

    /** {@code bmk}'s {@code pom.xml} and {@code src/} below the cache, in a folder named by its bytes' hash. */
    static Path unpacked(Path bmk) throws IOException {
        Path dir = UserDirs.cache().resolve(UNPACKED).resolve(sha(bmk));
        if (Files.isDirectory(dir)) return dir;
        // Unpacked beside it, then moved in at once: a reader never sees half of it, two unpackers keep one.
        Files.createDirectories(dir.getParent());
        Path root = Files.createTempDirectory(dir.getParent(), ".unpacking-").toAbsolutePath().normalize();
        try (ZipFile zip = new ZipFile(bmk.toFile())) {
            for (ZipEntry entry : zip.stream().toList()) {
                String name = entry.getName();
                if (entry.isDirectory() || !(name.equals("pom.xml") || name.startsWith("src/"))) continue;
                Path target = root.resolve(name).normalize();
                if (!target.startsWith(root)) throw new IOException(bmk + " names a file outside itself: " + name);
                Files.createDirectories(target.getParent());
                try (InputStream in = zip.getInputStream(entry)) {
                    Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
        try {
            Files.move(root, dir, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException taken) {
            // Another unpacker moved its copy in first: keep that one.
            if (!Files.isDirectory(dir)) throw taken;
            deleteTree(root);
        }
        return dir;
    }

    private static void deleteTree(Path dir) throws IOException {
        try (Stream<Path> each = Files.walk(dir)) {
            for (Path path : each.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
        }
    }

    /** Writes {@code library}'s pom where a run reads its owner: {@code META-INF/maven/<g>/<a>/pom.xml}. */
    private static void withPom(Library library, Path classes) throws IOException {
        Path pom = classes.resolve("META-INF").resolve("maven").resolve(library.owner().groupId())
                .resolve(library.owner().artifactId()).resolve("pom.xml");
        byte[] text = Files.readAllBytes(library.dir().resolve("pom.xml"));
        if (Files.isRegularFile(pom) && Arrays.equals(Files.readAllBytes(pom), text)) return;
        Files.createDirectories(pom.getParent());
        // Whole or not at all: a run reading half a pom would take its marker for the bot's for its life.
        Path written = Files.createTempFile(pom.getParent(), ".pom-", ".xml");
        Files.write(written, text);
        Files.move(written, pom, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    private static String modified(Path file) {
        try {
            return Files.isRegularFile(file) ? Files.getLastModifiedTime(file).toString() : "none";
        } catch (IOException e) {
            return "unread";
        }
    }

    private static String sha(Path file) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (InputStream in = Files.newInputStream(file)) {
                byte[] buffer = new byte[1 << 16];
                for (int read; (read = in.read(buffer)) > 0; ) digest.update(buffer, 0, read);
            }
            return HexFormat.of().formatHex(digest.digest()).substring(0, 24);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
