// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.server;

import com.botmaker.cli.mcp.CoreProcess;
import com.botmaker.core.assist.McpConfig;
import com.botmaker.core.assist.McpEndpoint;
import com.botmaker.core.config.AppPaths;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.locks.ReentrantLock;

/**
 * How a client reaches the core: the one running, found by its {@link CoreFile} and proven by its hello, or a new one
 * it starts. Studio uses it, and phase 11's bridge speaks the same files. Two starters at once start one core: each
 * finds or starts under an operating-system lock on {@code core.lock} beside the file, so the second finds the
 * first's.
 *
 * <p>A core of another version is asked to quit when nothing uses it; a core in use is not, and the client is
 * refused with a sentence naming both versions. A checkout's core ({@code -SNAPSHOT}) serves a released client
 * instead, and a core that is ending is waited out before the next one starts.
 */
public final class CoreLauncher {

    public static final String START_LOCK = "core.lock";
    /** The MCP's own config, whose token guards the core too. */
    public static final String TOKEN_FILE = "mcp.json";
    /** The last core command a Studio ran, which the MCP bridge runs when no core answers ({@link #remember}). */
    public static final String COMMAND_FILE = "core-command.json";

    /** How long a start waits for the core it started, or an old core it asked to quit. */
    public static final Duration WAIT = Duration.ofSeconds(30);
    private static final Duration PAUSE = Duration.ofMillis(100);
    /** The version suffix of a core built from a checkout. */
    private static final String SNAPSHOT = "-SNAPSHOT";

    /** Where a core answers, and the token every request but the hello carries. */
    public record Address(int port, String token) {
        public URI uri(String path) {
            return URI.create("http://127.0.0.1:" + port + path);
        }

        @Override
        public String toString() {
            return "Address[port=" + port + "]";
        }
    }

    /** Starts a core for {@code dir}; it is found once its {@link CoreFile} names a port that answers. */
    @FunctionalInterface
    public interface Starter {
        void start(Path dir) throws IOException;

        /** Whether what {@link #start} started has ended already, so waiting for it to answer is pointless. */
        default boolean ended() {
            return false;
        }
    }

    /** A core of another version is in use, so this client cannot have one of its own. */
    public static final class Refused extends IOException {
        Refused(String sentence) {
            super(sentence);
        }
    }

    /** One start at a time in this process: the file lock alone throws for a second holder in the same JVM. */
    private static final ReentrantLock IN_PROCESS = new ReentrantLock();
    private static final ObjectMapper JSON = new ObjectMapper();
    /** The one client every request to a core goes through, channels too. */
    static final HttpClient HTTP =HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();

    private CoreLauncher() {}

    /**
     * The core of {@code version} for {@code dir} (the user's cache directory), started by {@code starter} when none
     * runs.
     *
     * @throws Refused     when a core of another version is in use
     * @throws IOException when the core started does not answer within {@link #WAIT}
     */
    public static Address connect(Path dir, String version, Starter starter) throws IOException {
        Files.createDirectories(dir);
        IN_PROCESS.lock();
        try (FileChannel file = FileChannel.open(dir.resolve(START_LOCK), StandardOpenOption.CREATE,
                StandardOpenOption.WRITE);
             FileLock ignored = file.lock()) {
            String token = token(dir);
            Optional<Address> running = running(dir, token, version);
            if (running.isPresent()) return running.get();
            starter.start(dir);
            return awaitStart(dir, token, version, starter);
        } finally {
            IN_PROCESS.unlock();
        }
    }

    /**
     * Starts {@link CoreMain} in a new process with this process's Java, classpath and module path (where
     * {@code javafx:run} puts JavaFX, which the plugin contract's signatures name), its output to a log.
     */
    public static Starter process() {
        return new Starter() {
            private volatile Process started;

            @Override
            public void start(Path dir) throws IOException {
                List<String> command = command(dir);
                remember(dir, command);
                ProcessBuilder builder = new ProcessBuilder(CoreProcess.snapshotted(command, dir));
                builder.redirectErrorStream(true);
                builder.redirectOutput(ProcessBuilder.Redirect.appendTo(dir.resolve("core.log").toFile()));
                builder.redirectInput(ProcessBuilder.Redirect.from(nullFile()));
                started = builder.start();
            }

            @Override
            public boolean ended() {
                Process process = started;
                return process != null && !process.isAlive();
            }
        };
    }

    /**
     * Saves {@code command} as {@link #COMMAND_FILE} in {@code dir}, {@code {"command": [...]}}: how {@code botmaker
     * mcp-bridge}, which cannot link the core, starts one with no Studio running (plan phase 11). A Studio that cannot
     * write it still starts its core.
     */
    static void remember(Path dir, List<String> command) {
        try {
            Path file = dir.resolve(COMMAND_FILE);
            if (!fromCheckout(command) && kept(file)) return;
            Path written = Files.createTempFile(dir, COMMAND_FILE, ".tmp");
            JSON.writeValue(written.toFile(), Map.of("command", command));
            Files.move(written, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            System.err.println("How to start BotMaker's core was not saved for the MCP bridge: " + e.getMessage());
        }
    }

    /**
     * Whether {@code file} holds a checkout's command whose every classpath entry still exists: on a PC with a
     * checkout, a released Studio's start never takes the bridge's core off the developer's jars (2026-11-30).
     */
    private static boolean kept(Path file) {
        try {
            if (!Files.isRegularFile(file)) return false;
            List<String> saved = new ArrayList<>();
            JSON.readTree(file.toFile()).path("command").forEach(each -> saved.add(each.asText()));
            return fromCheckout(saved) && classpath(saved).stream().allMatch(Files::exists);
        } catch (IOException | RuntimeException unreadable) {
            return false;
        }
    }

    /** A command whose {@code -cp} holds a class folder or a {@code -SNAPSHOT} jar: a checkout's build. */
    static boolean fromCheckout(List<String> command) {
        return classpath(command).stream().anyMatch(entry -> Files.isDirectory(entry)
                || entry.getFileName().toString().contains(SNAPSHOT));
    }

    private static List<Path> classpath(List<String> command) {
        int at = command.indexOf("-cp");
        if (at < 0 || at + 1 >= command.size()) return List.of();
        List<Path> out = new ArrayList<>();
        for (String entry : command.get(at + 1).split(File.pathSeparator)) {
            if (entry.isBlank()) continue;
            try {
                out.add(Path.of(entry));
            } catch (java.nio.file.InvalidPathException wildcard) {
                // A `lib/*` entry names no one file: it makes the command no checkout's.
            }
        }
        return out;
    }

    /** The core's command line: this Java, the native access the bot's capture needs, both paths, its cache dir. */
    static List<String> command(Path dir) {
        List<String> command = new ArrayList<>();
        command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
        command.add("--enable-native-access=ALL-UNNAMED");
        String modules = System.getProperty("jdk.module.path");
        if (modules != null && !modules.isBlank()) {
            command.addAll(List.of("--module-path", modules, "--add-modules", "ALL-MODULE-PATH"));
        }
        String sandbox = System.getProperty(AppPaths.HOME_PROPERTY);
        if (sandbox != null && !sandbox.isBlank()) command.add("-D" + AppPaths.HOME_PROPERTY + "=" + sandbox);
        command.addAll(List.of("-cp", System.getProperty("java.class.path"), CoreMain.class.getName(),
                CoreMain.DIR, dir.toString()));
        return command;
    }

    /**
     * The token in {@code dir}'s MCP config, saved first when none is saved (no file, an unreadable one, a blank
     * token), so the core reads the same one.
     */
    static String token(Path dir) {
        Path file = dir.resolve(TOKEN_FILE);
        return McpConfig.readSaved(file).orElseGet(() -> {
            McpConfig fresh = McpConfig.read(file);
            fresh.write(file);
            return fresh;
        }).token();
    }

    /**
     * The core the file names, when it answers as ours: of this version, else quit when unused. A core that is ending
     * is waited out, never passed over: one started beside it finds the MCP's port taken and serves where no MCP
     * client looks. A core built from a checkout ({@code -SNAPSHOT}) is used by a released client, never quit by it:
     * on a PC with a checkout the developer's core wins (2026-11-28, the user's call).
     */
    private static Optional<Address> running(Path dir, String token, String version) throws IOException {
        Optional<CoreFile> named = CoreFile.read(dir);
        if (named.isEmpty()) return Optional.empty();
        Address at = new Address(named.get().port(), token);
        Optional<CoreServer.Info> info = info(at);
        if (info.isEmpty()) return Optional.empty();
        if (info.get().ending()) {
            awaitGone(at, info.get().version());
            return Optional.empty();
        }
        if (info.get().version().equals(version) || winsOver(info.get().version(), version)) return Optional.of(at);
        if (info.get().clients() > 0 || info.get().busy()) {
            throw new Refused(inUse(info.get().version(), version));
        }
        quit(at, info.get(), version);
        return Optional.empty();
    }

    /** Whether a running core of {@code core} serves a client of {@code client}: a checkout's over a release's. */
    static boolean winsOver(String core, String client) {
        return core.endsWith(SNAPSHOT) && !client.endsWith(SNAPSHOT);
    }

    private static void quit(Address at, CoreServer.Info old, String version) throws IOException {
        int status = send(HttpRequest.newBuilder(at.uri(CoreServer.QUIT))
                .header("Authorization", "Bearer " + at.token())
                .POST(HttpRequest.BodyPublishers.noBody()));
        if (status == 409) {
            throw new Refused(inUse(old.version(), version));
        }
        awaitGone(at, old.version());
    }

    /** Until the core at {@code at} no longer answers: its port is free for the next one. */
    private static void awaitGone(Address at, String version) throws IOException {
        long until = System.nanoTime() + WAIT.toNanos();
        while (System.nanoTime() < until) {
            if (!proven(at)) return;
            pause();
        }
        throw new IOException("BotMaker's core " + version + " did not quit within " + WAIT.toSeconds() + " s.");
    }

    private static Address awaitStart(Path dir, String token, String version, Starter starter) throws IOException {
        long until = System.nanoTime() + WAIT.toNanos();
        while (System.nanoTime() < until) {
            if (starter.ended()) {
                throw new IOException("BotMaker's core stopped as it started; its log is " + dir.resolve("core.log")
                        + ".");
            }
            Optional<CoreFile> named = CoreFile.read(dir);
            if (named.isPresent() && named.get().version().equals(version)) {
                Address at = new Address(named.get().port(), token);
                if (info(at).filter(core -> !core.ending()).isPresent()) return at;
            }
            pause();
        }
        throw new IOException("BotMaker's core did not start within " + WAIT.toSeconds() + " s; its log is "
                + dir.resolve("core.log") + ".");
    }

    /** What the core at {@code at} is, once its hello proves it holds the token; empty when nothing ours answers. */
    static Optional<CoreServer.Info> info(Address at) {
        if (!proven(at)) return Optional.empty();
        try {
            HttpResponse<byte[]> response = HTTP.send(HttpRequest.newBuilder(at.uri(CoreServer.INFO))
                    .header("Authorization", "Bearer " + at.token()).GET().build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            if (response.statusCode() != 200) return Optional.empty();
            return Optional.of(JSON.readValue(response.body(), CoreServer.Info.class));
        } catch (IOException e) {
            return Optional.empty();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Optional.empty();
        }
    }

    /**
     * Whether the port answers the hello with the token's proof: what keeps the token from a process that took the
     * port after a core was killed.
     */
    private static boolean proven(Address at) {
        byte[] bytes = new byte[16];
        new SecureRandom().nextBytes(bytes);
        String nonce = HexFormat.of().formatHex(bytes);
        try {
            HttpResponse<String> response = HTTP.send(HttpRequest.newBuilder(
                    at.uri(McpEndpoint.HELLO + "?nonce=" + nonce)).GET().timeout(Duration.ofSeconds(2)).build(),
                    HttpResponse.BodyHandlers.ofString());
            return response.statusCode() == 200
                    && response.body().strip().equals(McpEndpoint.proof(at.token(), at.port(), nonce));
        } catch (IOException e) {
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private static int send(HttpRequest.Builder request) throws IOException {
        try {
            return HTTP.send(request.build(), HttpResponse.BodyHandlers.discarding()).statusCode();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted", e);
        }
    }

    private static void pause() throws IOException {
        try {
            Thread.sleep(PAUSE);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted", e);
        }
    }

    /** The sentence a client is refused with while a core of another version is in use, naming both. */
    static String inUse(String core, String client) {
        return "BotMaker's core " + core + " is still in use by another window or an assistant session, and this one "
                + "is " + client + ". Close the other BotMaker windows and end the assistant's session, or end the core "
                + "with `botmaker core quit --force`, then try again.";
    }

    private static File nullFile() {
        return new File(System.getProperty("os.name").startsWith("Windows") ? "NUL" : "/dev/null");
    }
}
