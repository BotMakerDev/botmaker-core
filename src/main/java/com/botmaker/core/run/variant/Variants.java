// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run.variant;

import com.botmaker.core.calls.LinkedLibraries;
import com.botmaker.core.project.ProjectConfig;
import com.botmaker.core.project.params.GroupName;
import com.botmaker.core.runtime.JavacRelease;
import com.botmaker.core.run.TreeCompile;
import com.botmaker.core.services.MavenService;
import com.botmaker.core.services.ProgressReporter;
import com.botmaker.core.sharing.UnpackedBots;
import com.botmaker.core.util.ClassPathManager;

import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Stream;

/**
 * A bot compiled to run outside the open project's own compile (spec {@code 2026-12-04-params-variants-design.md}
 * § Variant): its {@link Base}, every source compiled once per source hash, and a {@link Variant} over it, only the
 * parameter groups some values change, compiled against the base and put first on the run's class path, so each shadows
 * its default. Both live below the bot's {@code target/botmaker-variants/}, each in a folder named by its hash
 * ({@code base-<hash>}, {@code var-<hash>}): the same sources compile once, one compile of a folder at a time.
 * {@code target/classes} and the bot's sources are never touched. A folder nothing started on for a day is removed at
 * the next compile, never while a live run {@link #use}s it.
 */
public final class Variants {

    /** Where bases and variants are compiled to, below a bot's {@code target/}. */
    public static final String FOLDER = "botmaker-variants";
    private static final String BUILT = "built";
    private static final Duration KEPT = Duration.ofDays(1);
    private static final Map<Path, ReentrantLock> LOCKS = new ConcurrentHashMap<>();
    /** Each folder a live run uses, and how many: never pruned, however old its last start. */
    private static final Map<Path, Integer> IN_USE = new ConcurrentHashMap<>();
    /** How many compiles ran in this JVM, base and variant: what a test reads to see two starts compile once. */
    static final AtomicInteger COMPILES = new AtomicInteger();

    private Variants() {}

    /** Where a bot's jars come from: Maven's resolve, or a test's own. */
    @FunctionalInterface
    public interface Libraries {

        /** Maven's resolve of the bot's pom. */
        Libraries MAVEN = dir -> {
            MavenService.Resolution resolved = MavenService.resolve(dir, ProgressReporter.NONE);
            if (!resolved.problems().isEmpty()) {
                throw new IOException("Its libraries did not resolve: " + resolved.problems().getFirst());
            }
            // The library-bots it links, compiled against its jars (plan params-variants phase 5h).
            List<String> jars = new ArrayList<>(resolved.jars());
            jars.addAll(LinkedLibraries.classpath(dir, resolved.jars()));
            return jars;
        };

        List<String> jars(Path dir) throws IOException;
    }

    /**
     * Every source of a bot compiled, its {@code params/} declarations with them: the authors' defaults.
     *
     * @param classes   the compiled classes
     * @param classpath the classes, the resources, then the bot's jars
     * @param hash      what the classes were compiled from
     */
    public record Base(ProjectConfig config, Path classes, List<String> classpath, String hash) {

        public Base {
            classpath = List.copyOf(classpath);
        }

        /** The folder {@link #use} holds. */
        public Path folder() {
            return classes.getParent();
        }
    }

    /**
     * A base with some parameter groups compiled anew over it.
     *
     * @param classes   the groups' classes; the base's own when no group changed
     * @param classpath {@code classes} first, then the base's class path
     * @param hash      what it was compiled from, the base's included
     */
    public record Variant(Base base, Path classes, List<String> classpath, String hash) {

        public Variant {
            classpath = List.copyOf(classpath);
        }

        /** The folder {@link #use} holds. */
        public Path folder() {
            return classes.getParent();
        }
    }

    /**
     * {@code bot} compiled whole. Two starts of one folder compile once, one at a time.
     *
     * @throws NotCompiled when javac refuses it
     * @throws IOException when it cannot be built otherwise
     */
    public static Base base(Path bot, Libraries libraries) throws IOException {
        Path dir = bot.toAbsolutePath().normalize();
        if (!Files.isRegularFile(dir.resolve("pom.xml")) && UnpackedBots.at(dir).isEmpty()) {
            throw new IOException("There is no bot in " + ProjectConfig.displayDirectory(dir) + ".");
        }
        ProjectConfig config = ProjectConfig.forDirectory(dir);
        List<String> jars = libraries.jars(dir);
        List<String> sources = sources(config);
        if (sources.isEmpty()) throw new IOException("The bot has no sources.");
        List<String> deps = new ArrayList<>(List.of(config.resourcesRoot().toString()));
        deps.addAll(jars);
        String stamped = config.javacExecutable() + ' ' + JavacRelease.args(config.projectPath()) + '\n'
                + stamp(sources, deps);
        String hash = hash(stamped);
        Path build = folder(config).resolve("base-" + hash);
        Path classes = build.resolve("classes");
        compiled(build, stamped, () -> javac(config, deps, classes, sources));
        List<String> classpath = new ArrayList<>(List.of(classes.toString()));
        classpath.addAll(deps);
        return new Base(config, classes, classpath, hash);
    }

    /**
     * The open project's own compile as a base: {@code classes}, compiled by the core's run from the bot's sources
     * against {@code jars}. Its hash follows the sources and jars as {@link #base}'s does, so a variant over it is
     * compiled again once a source changes.
     */
    public static Base over(ProjectConfig config, Path classes, List<String> jars) throws IOException {
        List<String> deps = new ArrayList<>(List.of(config.resourcesRoot().toString()));
        deps.addAll(jars);
        String hash = hash(classes.toAbsolutePath() + "\n" + config.javacExecutable() + ' '
                + JavacRelease.args(config.projectPath()) + '\n' + stamp(sources(config), deps));
        List<String> classpath = new ArrayList<>(List.of(classes.toString()));
        classpath.addAll(deps);
        return new Base(config, classes, classpath, hash);
    }

    /**
     * {@code sources} (each group's Java, {@link VariantSource#merge}) compiled against {@code base}; {@code base}
     * itself when there is none. The same sources over the same base compile once.
     *
     * @throws IOException naming the bot and the group when javac refuses a source
     */
    public static Variant variant(Base base, Map<GroupName, String> sources) throws IOException {
        if (sources.isEmpty()) return new Variant(base, base.classes(), base.classpath(), base.hash());
        StringBuilder stamped = new StringBuilder(base.hash()).append('\n');
        new TreeMap<>(sources).forEach((group, java) -> stamped.append(group.canonical()).append('\n').append(java)
                .append('\n'));
        String hash = hash(stamped.toString());
        Path build = folder(base.config()).resolve("var-" + hash);
        Path classes = build.resolve("classes");
        compiled(build, stamped.toString(), () -> {
            Path root = build.resolve("src");
            List<Path> files = new ArrayList<>();
            for (Map.Entry<GroupName, String> each : sources.entrySet()) {
                Path file = each.getKey().file(root);
                Files.createDirectories(file.getParent());
                Files.writeString(file, each.getValue());
                files.add(file);
            }
            compileVariant(base, classes, files);
        });
        List<String> classpath = new ArrayList<>(List.of(classes.toString()));
        classpath.addAll(base.classpath());
        return new Variant(base, classes, classpath, hash);
    }

    /** Keeps {@code folder} from pruning until {@code until} completes: a live run loads its classes lazily. */
    public static void use(Path folder, CompletableFuture<?> until) {
        IN_USE.merge(folder, 1, Integer::sum);
        until.whenComplete((any, error) -> release(folder));
    }

    /** {@link #use} for a variant and its base. */
    public static void use(Variant variant, CompletableFuture<?> until) {
        use(variant.base().folder(), until);
        if (!variant.folder().equals(variant.base().folder())) use(variant.folder(), until);
    }

    private static void release(Path folder) {
        IN_USE.computeIfPresent(folder, (path, count) -> count > 1 ? count - 1 : null);
    }

    /** The bot's sources: its declarations of parameters are among them, committed with the rest (2026-12-04). */
    public static List<String> sources(ProjectConfig config) {
        return new ArrayList<>(ClassPathManager.findJavaFiles(config.sourceRoot()));
    }

    // ── compiling ───────────────────────────────────────────────────────────────────────────────────────────

    @FunctionalInterface
    private interface Compile {
        void into() throws IOException, InterruptedException;
    }

    /** Runs {@code compile} into {@code build} unless it holds {@code stamped} already; one at a time per folder. */
    private static void compiled(Path build, String stamped, Compile compile) throws IOException {
        ReentrantLock lock = LOCKS.computeIfAbsent(build, any -> new ReentrantLock());
        lock.lock();
        try {
            Path built = build.resolve(BUILT);
            if (Files.isRegularFile(built) && Files.readString(built).equals(stamped)) {
                Files.setLastModifiedTime(built, FileTime.from(Instant.now()));
                return;
            }
            clear(build);
            Files.createDirectories(build.resolve("classes"));
            try {
                compile.into();
            } catch (IOException refused) {
                clear(build);
                throw refused;
            }
            COMPILES.incrementAndGet();
            Files.writeString(built, stamped);
            prune(build.getParent(), build);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Stopped while it compiled.");
        } finally {
            lock.unlock();
        }
    }

    private static void javac(ProjectConfig config, List<String> classpath, Path classes, List<String> sources)
            throws IOException, InterruptedException {
        List<String> command = new ArrayList<>(List.of(config.javacExecutable(),
                "-cp", String.join(File.pathSeparator, classpath),
                "-d", classes.toString(), "-encoding", "UTF-8", "-nowarn"));
        command.addAll(JavacRelease.args(config.projectPath()));
        command.addAll(sources);
        Process javac = new ProcessBuilder(command).directory(config.projectPath().toFile())
                .redirectErrorStream(true).start();
        String output = new String(javac.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        if (javac.waitFor() != 0) {
            List<String> errors = TreeCompile.errorLines(output, config.projectPath());
            throw new NotCompiled(errors.isEmpty() ? output.strip() : errors.getFirst());
        }
    }

    /** javac refused the bot's own sources: {@link #firstError} is its first error line, as javac said it. */
    public static final class NotCompiled extends IOException {
        private final String firstError;

        NotCompiled(String firstError) {
            super("The bot does not compile: " + firstError);
            this.firstError = firstError;
        }

        public String firstError() {
            return firstError;
        }
    }

    /**
     * The variant's groups compiled in this JVM ({@code javax.tools}), at the bot's release, against the base; the
     * bot's own {@code javac} when this JVM has no compiler.
     */
    private static void compileVariant(Base base, Path classes, List<Path> files)
            throws IOException, InterruptedException {
        ProjectConfig config = base.config();
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) {
            javac(config, base.classpath(), classes, files.stream().map(Path::toString).toList());
            return;
        }
        List<String> arguments = new ArrayList<>(List.of("-cp", String.join(File.pathSeparator, base.classpath()),
                "-d", classes.toString(), "-encoding", "UTF-8", "-nowarn", "-proc:none"));
        arguments.addAll(JavacRelease.args(config.projectPath()));
        files.forEach(file -> arguments.add(file.toString()));
        ByteArrayOutputStream said = new ByteArrayOutputStream();
        int status = compiler.run(null, said, said, arguments.toArray(String[]::new));
        if (status != 0) {
            String output = said.toString(StandardCharsets.UTF_8);
            List<String> errors = TreeCompile.errorLines(output, classes.getParent().resolve("src"));
            String bot = config.projectPath().getFileName().toString();
            throw new IOException(bot + ": its parameters' values do not compile: "
                    + (errors.isEmpty() ? output.strip() : errors.getFirst()));
        }
    }

    /**
     * Removes each folder of {@code builds} but {@code kept} that nothing started on for a day and no run uses. A
     * folder another compile holds is skipped (it has no {@link #BUILT} yet while it compiles), and the folder's lock
     * is held while it goes, so no compile starts into it meanwhile.
     */
    private static void prune(Path builds, Path kept) {
        try (Stream<Path> each = Files.list(builds)) {
            Instant before = Instant.now().minus(KEPT);
            for (Path build : each.filter(path -> !path.equals(kept) && !IN_USE.containsKey(path)).toList()) {
                ReentrantLock lock = LOCKS.computeIfAbsent(build, any -> new ReentrantLock());
                if (!lock.tryLock()) continue;
                try {
                    Path built = build.resolve(BUILT);
                    if (!Files.isRegularFile(built)
                            || Files.getLastModifiedTime(built).toInstant().isBefore(before)) {
                        clear(build);
                    }
                } finally {
                    lock.unlock();
                }
            }
        } catch (IOException e) {
            // an old build stays; the next compile tries again
        }
    }

    private static Path folder(ProjectConfig config) {
        return config.compiledOutputPath().resolveSibling(FOLDER);
    }

    private static void clear(Path folder) throws IOException {
        if (!Files.isDirectory(folder)) return;
        try (Stream<Path> walk = Files.walk(folder)) {
            for (Path each : walk.sorted(Comparator.reverseOrder()).toList()) Files.delete(each);
        }
    }

    /** Each source's path, size and time, and the classpath: what a compile's classes follow from. */
    private static String stamp(List<String> sources, List<String> classpath) throws IOException {
        StringBuilder out = new StringBuilder(String.join(File.pathSeparator, classpath)).append('\n');
        for (String source : sources.stream().sorted().toList()) {
            Path file = Path.of(source);
            out.append(source).append(' ').append(Files.size(file)).append(' ')
                    .append(Files.getLastModifiedTime(file).toMillis()).append('\n');
        }
        return out.toString();
    }

    private static String hash(String text) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest, 0, 12);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
